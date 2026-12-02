#!/usr/bin/env python3
"""
Evaluation of enSSP-J (paper: Section 3).

For every subject class, configuration and seed this script
  1. generates a JUnit 4 suite (enSSP-J in one of its modes, or EvoSuite),
  2. compiles it and runs it once under the JaCoCo agent (line and branch coverage of the
     class and its nested classes; number of tests run and failing),
  3. runs PIT mutation analysis (default mutators) on the class and its nested classes,
and appends one row per run to <out>/runs.csv. Every value is read from the tools' own
reports; nothing is estimated. Interrupted runs resume where they stopped.

Configurations
  enssp            enSSP-J: GA search + reduction (default settings)
  enssp-noreduce   enSSP-J: GA search, no reduction
  random           random search + the same reduction
  random-noreduce  random search, no reduction
  ssp              plain SSP: same exploration and state limit, no search, no reduction
  evosuite         EvoSuite 1.2.0, DynaMOSA defaults, with its runtime library
                   (use_separate_classloader=false so that PIT and JaCoCo see the classes)

Usage
  python3 experiments/run_experiments.py --tools experiments/tools \\
      --subjects experiments/subjects.csv --configs enssp,random,... --seeds 1-30 \\
      [--budget 30] [--bound 3] [--order-aware] [--jobs 2] [--out experiments/results/main]

Environment
  JAVA    java used to run enSSP-J and all measurements (default: java on PATH; the paper used 11)
  JAVA8   java 8, for EvoSuite generation only (EvoSuite 1.2.0 generates tests on Java 8)
"""
import argparse, concurrent.futures as cf, csv, glob, json, os, re, shutil, subprocess, sys, threading, time

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SUBJ = os.path.join(ROOT, "examples", "subjects")
JAR = os.path.join(ROOT, "target", "enssp-j-1.2.0.jar")
CONFIGS = ["enssp", "enssp-noreduce", "random", "random-noreduce", "ssp", "evosuite"]
FIELDS = ["subject", "group", "config", "seed", "budget", "bound", "orderAware",
          "genSeconds", "testsGenerated", "events", "targets", "targetsCoveredBySearch", "targetsCovered",
          "systemIds", "probedStates", "stateLimitReached", "partitions", "evaluations", "timeouts", "workerExits",
          "testsRun", "testsFailing", "lineCovered", "lineTotal", "branchCovered", "branchTotal",
          "mutants", "killed", "survived", "noCoverage", "timedOut", "detected", "mutationScore", "killedOfCovered"]
LOCK = threading.Lock()
# Classes measured for a subject (coverage and mutants). Defaults to the subject itself; subjects.csv may list
# the classes that implement it (column "measured", ';'-separated) when the subject class only declares constructors.
MEASURED = {}


def sh(cmd, cwd=None, timeout=None, env=None):
    p = subprocess.run(cmd, cwd=cwd, timeout=timeout, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                       text=True, errors="replace")
    return p.returncode, p.stdout, p.stderr


def java():
    return os.environ.get("JAVA", "java")


def javac():
    j = java()
    return j[:-4] + "javac" if j.endswith("java") else "javac"


def jars(tools, pattern):
    return sorted(glob.glob(os.path.join(tools, pattern)))


def seeds(spec):
    out = []
    for part in spec.split(","):
        if "-" in part:
            a, b = part.split("-")
            out += list(range(int(a), int(b) + 1))
        else:
            out.append(int(part))
    return out


def gen_enssp(cls, config, seed, a, work):
    mode = config.replace("-noreduce", "")
    cmd = [java(), "-jar", JAR, "--class", cls, "--cp", os.path.join(SUBJ, "classes"),
           "--out", os.path.join(work, "tests"), "--mode", mode, "--budget", str(a.budget), "--seed", str(seed),
           "--bound", str(a.bound), "--java", java()]
    if config.endswith("-noreduce"):
        cmd.append("--no-reduce")
    if a.order_aware:
        cmd.append("--order-aware")
    t0 = time.time()
    rc, out, err = sh(cmd, timeout=a.budget * 10 + 600)
    dt = time.time() - t0
    if rc != 0:
        raise RuntimeError("enSSP-J failed: " + (err or out)[-2000:])
    return cls + "_ESSP_Test", dt, json.loads(out)


def gen_evosuite(cls, seed, a, work):
    java8 = os.environ.get("JAVA8")
    if not java8:
        raise RuntimeError("set JAVA8 to a Java 8 executable for EvoSuite")
    jhome = os.path.dirname(os.path.dirname(os.path.realpath(java8)))
    env = dict(os.environ, JAVA_HOME=jhome, PATH=os.path.join(jhome, "bin") + os.pathsep + os.environ.get("PATH", ""))
    cmd = [java8, "-jar", jars(a.tools, "evosuite-1.2.0.jar")[0], "-class", cls,
           "-projectCP", os.path.join(SUBJ, "classes"), "-seed", str(seed),
           "-Dsearch_budget=%d" % a.budget, "-Dstopping_condition=MaxTime",
           "-Dtest_dir=" + os.path.join(work, "tests"), "-Dreport_dir=" + os.path.join(work, "evo-report"),
           "-Duse_separate_classloader=false", "-Dshow_progress=false"]
    t0 = time.time()
    rc, out, err = sh(cmd, cwd=work, timeout=a.budget * 10 + 900, env=env)
    dt = time.time() - t0
    if not glob.glob(os.path.join(work, "tests", "**", "*_ESTest.java"), recursive=True):
        raise RuntimeError("EvoSuite produced no tests: " + (out + err)[-2000:])
    n = sum(open(f, encoding="utf-8").read().count("@Test")
            for f in glob.glob(os.path.join(work, "tests", "**", "*_ESTest.java"), recursive=True))
    return cls + "_ESTest", dt, {"tests": n}


def measure(cls, test_cls, work, a, evosuite):
    tools = a.tools
    junit = [os.path.join(tools, "junit-4.13.2.jar"), os.path.join(tools, "hamcrest-core-1.3.jar")]
    extra = jars(tools, "evosuite-standalone-runtime-1.2.0.jar") if evosuite else []
    classes = os.path.join(SUBJ, "classes")
    tc = os.path.join(work, "tc")
    os.makedirs(tc, exist_ok=True)
    srcs = glob.glob(os.path.join(work, "tests", "**", "*.java"), recursive=True)
    rc, out, err = sh([javac(), "-nowarn", "-encoding", "UTF-8", "-cp", os.pathsep.join([classes] + junit + extra),
                       "-d", tc] + srcs)
    if rc != 0:
        raise RuntimeError("test compilation failed: " + err[-3000:])
    runcp = os.pathsep.join([classes, tc] + junit + extra)

    # One JUnit run under JaCoCo: coverage, tests run and failing tests.
    execf = os.path.join(work, "jacoco.exec")
    agent = os.path.join(tools, "lib", "jacocoagent.jar")
    tgt = MEASURED.get(cls, [cls])
    inc = ":".join(c + ":" + c + "$*" for c in tgt)
    rc, out, err = sh([java(), "-javaagent:%s=destfile=%s,includes=%s" % (agent, execf, inc),
                       "-cp", runcp, "org.junit.runner.JUnitCore", test_cls], timeout=1800)
    m = re.search(r"OK \((\d+) tests?\)", out)
    if m:
        run, failing = int(m.group(1)), 0
    else:
        m = re.search(r"Tests run: (\d+),\s+Failures: (\d+)", out)
        if not m:
            raise RuntimeError("could not read the JUnit result: " + (out + err)[-2000:])
        run, failing = int(m.group(1)), int(m.group(2))
    if failing:
        # Tests that fail on the unmodified class are not regression tests: disable them (@Ignore) and measure
        # the rest. PIT's skipFailingTests is not enough on its own: a test dying with StackOverflowError during
        # PIT's coverage phase makes every mutant NO_COVERAGE. testsFailing keeps the number disabled.
        names = set(re.findall(r"^\d+\) (\w+)\(", out, re.M))
        if names:
            for f in srcs:
                text = open(f, encoding="utf-8").read()
                for nm in names:
                    text = re.sub(r"(\n(\s*)(?:@Test[^\n]*\n\s*)?public void %s\s*\()" % re.escape(nm),
                                  lambda mm: "\n" + mm.group(2) + "@org.junit.Ignore" + mm.group(1), text, count=1)
                open(f, "w", encoding="utf-8").write(text)
            shutil.rmtree(tc, ignore_errors=True)
            os.makedirs(tc)
            rc, o2, e2 = sh([javac(), "-nowarn", "-encoding", "UTF-8", "-cp",
                             os.pathsep.join([classes] + junit + extra), "-d", tc] + srcs)
            if rc != 0:
                raise RuntimeError("test compilation failed after disabling failing tests: " + e2[-3000:])
            if os.path.exists(execf):
                os.remove(execf)
            sh([java(), "-javaagent:%s=destfile=%s,includes=%s" % (agent, execf, inc),
                "-cp", runcp, "org.junit.runner.JUnitCore", test_cls], timeout=1800)
    cf_args = []
    for c in tgt:
        base = os.path.join(classes, c.replace(".", os.sep))
        for f in [base + ".class"] + sorted(glob.glob(glob.escape(base) + "$*.class")):
            cf_args += ["--classfiles", f]
    csvf = os.path.join(work, "jacoco.csv")
    sh([java(), "-jar", os.path.join(tools, "lib", "jacococli.jar"), "report", execf] + cf_args + ["--csv", csvf])
    lc = lt = bc = bt = 0
    with open(csvf) as fh:
        for r in csv.DictReader(fh):
            lc += int(r["LINE_COVERED"]); lt += int(r["LINE_COVERED"]) + int(r["LINE_MISSED"])
            bc += int(r["BRANCH_COVERED"]); bt += int(r["BRANCH_COVERED"]) + int(r["BRANCH_MISSED"])
    res = {"testsRun": run, "testsFailing": failing, "lineCovered": lc, "lineTotal": lt,
           "branchCovered": bc, "branchTotal": bt}
    if a.no_pit:
        return res

    # PIT, default mutators; tests failing on the unmodified class are left out of the analysis (skipFailingTests).
    pitcp = [j for j in jars(tools, "*.jar") if "evosuite" not in j]
    rep = os.path.join(work, "pit")
    rc, out, err = sh([java(), "-cp", os.pathsep.join(pitcp + [classes, tc] + extra),
                       "org.pitest.mutationtest.commandline.MutationCoverageReport",
                       "--reportDir", rep, "--targetClasses", ",".join(c + "," + c + "$*" for c in tgt), "--targetTests", test_cls,
                       "--sourceDirs", os.path.join(SUBJ, "src"), "--outputFormats", "CSV",
                       "--timestampedReports=false", "--skipFailingTests=true", "--threads", "1",
                       "--timeoutConst", str(a.pit_timeout_const)]
                      + (["--jvmArgs=" + a.pit_jvm_args] if a.pit_jvm_args else []), timeout=7200)
    muts = os.path.join(rep, "mutations.csv")
    if not os.path.exists(muts):
        raise RuntimeError("PIT failed: " + (out + err)[-3000:])
    status = {}
    with open(muts) as fh:
        for row in csv.reader(fh):
            if len(row) >= 6:
                status[row[5]] = status.get(row[5], 0) + 1
    total = sum(status.values())
    detected = status.get("KILLED", 0) + status.get("TIMED_OUT", 0) + status.get("MEMORY_ERROR", 0)
    reached = total - status.get("NO_COVERAGE", 0)
    res.update({"mutants": total, "killed": status.get("KILLED", 0), "survived": status.get("SURVIVED", 0),
                "noCoverage": status.get("NO_COVERAGE", 0), "timedOut": status.get("TIMED_OUT", 0),
                "detected": detected,
                "mutationScore": round(100.0 * detected / total, 3) if total else "",
                "killedOfCovered": round(100.0 * detected / reached, 3) if reached else ""})
    return res


def one(job):
    cls, group, config, seed, a = job
    work = os.path.join(a.out, "work", cls, config, str(seed))
    shutil.rmtree(work, ignore_errors=True)
    os.makedirs(work)
    try:
        if config == "evosuite":
            test_cls, dt, rep = gen_evosuite(cls, seed, a, work)
        else:
            test_cls, dt, rep = gen_enssp(cls, config, seed, a, work)
        m = measure(cls, test_cls, work, a, config == "evosuite")
    except Exception as e:  # recorded, never silently dropped
        with LOCK:
            with open(os.path.join(a.out, "failures.log"), "a") as lf:
                lf.write("%s %s %s %s\n" % (cls, config, seed, str(e).replace("\n", " ")[:3000]))
        print("FAILED", cls, config, seed, str(e)[:300], file=sys.stderr, flush=True)
        return None
    finally:
        if not a.keep:
            for d in ("tc", "pit", "evo-report"):
                shutil.rmtree(os.path.join(work, d), ignore_errors=True)
    row = {"subject": cls, "group": group, "config": config, "seed": seed, "budget": a.budget,
           "bound": "" if config == "evosuite" else a.bound,
           "orderAware": "" if config == "evosuite" else a.order_aware,
           "genSeconds": round(dt, 2), "testsGenerated": rep.get("tests", "")}
    for k in ["targets", "targetsCoveredBySearch", "targetsCovered", "systemIds", "probedStates",
              "stateLimitReached", "partitions", "evaluations", "timeouts", "workerExits"]:
        row[k] = rep.get(k, "")
    row["events"] = rep.get("eventsInSuite", "")
    row.update(m)
    return row


def remeasure(a, runs):
    """Re-measures existing runs on their kept generated suites; generation fields are kept."""
    rows = list(csv.DictReader(open(runs)))
    keep = []
    if a.remeasure_only:  # e.g. rbt.TreeMap:evosuite:13
        sel = set(tuple(x.split(":")) for x in a.remeasure_only.split(","))
        keep = [r for r in rows if (r["subject"], r["config"], r["seed"]) not in sel]
        rows = [r for r in rows if r not in keep]
    elif a.remeasure_failing:  # only runs with tests failing on the original class
        keep = [r for r in rows if not (r["testsFailing"] and int(r["testsFailing"]) > 0)]
        rows = [r for r in rows if r not in keep]

    def redo(r):
        work = os.path.join(a.out, "work", r["subject"], r["config"], r["seed"])
        evo = r["config"] == "evosuite"
        test_cls = r["subject"] + ("_ESTest" if evo else "_ESSP_Test")
        try:
            shutil.rmtree(os.path.join(work, "tc"), ignore_errors=True)
            m = measure(r["subject"], test_cls, work, a, evo)
        except Exception as e:
            print("REMEASURE FAILED", r["subject"], r["config"], r["seed"], str(e)[:300], file=sys.stderr, flush=True)
            return None
        finally:
            for d in ("tc", "pit"):
                shutil.rmtree(os.path.join(work, d), ignore_errors=True)
        r.update({k: m.get(k, "") for k in m})
        print("remeasured", r["subject"].split(".")[-1], r["config"], r["seed"], "MS=%s" % r["mutationScore"], flush=True)
        return r

    with cf.ThreadPoolExecutor(max_workers=a.jobs) as ex:
        out = keep + [r for r in ex.map(redo, rows) if r is not None]
    tmp = runs + ".remeasured"
    with open(tmp, "w", newline="") as fh:
        w = csv.DictWriter(fh, fieldnames=FIELDS)
        w.writeheader()
        for r in out:
            w.writerow({k: r.get(k, "") for k in FIELDS})
    os.replace(runs, runs + (".before-remeasure-only" if a.remeasure_only else
                             ".before-remeasure-failing" if a.remeasure_failing else ".before-remeasure"))
    os.replace(tmp, runs)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--tools", required=True)
    ap.add_argument("--subjects", default=os.path.join(ROOT, "experiments", "subjects.csv"))
    ap.add_argument("--only", default="", help="comma-separated subset of subject classes")
    ap.add_argument("--group", default="", help="dev or heldout: only subjects of that group")
    ap.add_argument("--configs", default=",".join(CONFIGS))
    ap.add_argument("--seeds", default="1-30")
    ap.add_argument("--budget", type=int, default=30)
    ap.add_argument("--bound", type=int, default=3)
    ap.add_argument("--order-aware", action="store_true")
    ap.add_argument("--no-pit", action="store_true", help="coverage only")
    ap.add_argument("--jobs", type=int, default=1)
    ap.add_argument("--out", default=os.path.join(ROOT, "experiments", "results", "main"))
    ap.add_argument("--keep", action="store_true", help="keep compiled tests and PIT reports")
    ap.add_argument("--pit-timeout-const", type=int, default=1000,
                    help="PIT timeoutConst in ms (a mutant times out after 1.25 x normal time + this); default 1000")
    ap.add_argument("--remeasure", action="store_true",
                    help="re-run the measurements (JUnit, JaCoCo, PIT) on the kept suites of the runs already in runs.csv")
    ap.add_argument("--remeasure-failing", action="store_true",
                    help="like --remeasure, but only for runs whose suites had tests failing on the original class")
    ap.add_argument("--remeasure-only", default="", help="subject:config:seed,... to re-measure")
    ap.add_argument("--pit-jvm-args", default="", help="JVM arguments for PIT's minion, e.g. -Xss16m")
    a = ap.parse_args()
    a.remeasure = a.remeasure or a.remeasure_failing or bool(a.remeasure_only)
    a.tools = os.path.abspath(a.tools)
    a.out = os.path.abspath(a.out)
    os.makedirs(a.out, exist_ok=True)
    subjects = []
    with open(a.subjects) as fh:
        for r in csv.DictReader(fh):
            if r.get("measured"):
                MEASURED[r["class"]] = r["measured"].split(";")
            if a.only and r["class"] not in a.only.split(","):
                continue
            if a.group and r["group"] != a.group:
                continue
            subjects.append((r["class"], r["group"]))
    runs = os.path.join(a.out, "runs.csv")
    if a.remeasure:
        remeasure(a, runs)
        return
    done = set()
    if os.path.exists(runs):
        with open(runs) as fh:
            for r in csv.DictReader(fh):
                done.add((r["subject"], r["config"], r["seed"]))
    jobs = [(c, g, k, s, a) for c, g in subjects for k in a.configs.split(",") for s in seeds(a.seeds)
            if (c, k, str(s)) not in done]
    print("%d runs to do" % len(jobs), flush=True)
    new = not os.path.exists(runs)
    with open(runs, "a", newline="") as fh:
        w = csv.DictWriter(fh, fieldnames=FIELDS)
        if new:
            w.writeheader()
        with cf.ThreadPoolExecutor(max_workers=a.jobs) as ex:
            for row in ex.map(one, jobs):
                if row is None:
                    continue
                with LOCK:
                    w.writerow(row)
                    fh.flush()
                print(row["subject"].split(".")[-1], row["config"], row["seed"],
                      "MS=%s line=%s/%s tests=%s gen=%ss" % (row.get("mutationScore"), row["lineCovered"],
                                                            row["lineTotal"], row["testsRun"], row["genSeconds"]),
                      flush=True)


if __name__ == "__main__":
    main()
