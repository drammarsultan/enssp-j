#!/usr/bin/env python3
"""
Real-fault case study (paper, Section 3.6), following the protocol of Shamshiri et al. (ASE 2015)
used with Defects4J:

  1. generate a suite for the fault's class on the FIXED version;
  2. run it three times on the fixed version; tests that fail in any of these runs are discarded
     (they would fail without the fault);
  3. run it on the BUGGY version; the fault is detected if a remaining test fails.

Inputs are the versions built by prepare.py. One row per (bug, configuration, seed) is appended
to <out>/runs.csv.

Configurations: enssp (default settings), enssp-objargs (--object-args), random (random search +
reduction), evosuite (EvoSuite 1.2.0 with its runtime, as in run_experiments.py).

Usage: run_realfaults.py --builds <prepare.py --out> --tools <tools> --bugs 1,2,... --seeds 1-10 --out <dir>
Environment: JAVA (java 11 for enSSP-J and test runs), JAVA8 (EvoSuite generation).
"""
import argparse, concurrent.futures as cf, threading, csv, glob, json, os, re, shutil, subprocess, sys, time

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
JAR = os.path.join(ROOT, "target", "enssp-j-1.2.0.jar")
FIELDS = ["bug", "class", "config", "seed", "budget", "genSeconds", "testsGenerated", "failingOnFixed",
          "testsKept", "failingOnBuggy", "detected", "detectingTests"]
CONCRETE = {"org.apache.commons.collections4.trie.AbstractPatriciaTrie": "org.apache.commons.collections4.trie.PatriciaTrie"}


def sh(cmd, cwd=None, timeout=None, env=None):
    p = subprocess.run(cmd, cwd=cwd, timeout=timeout, env=env, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                       text=True, errors="replace")
    return p.returncode, p.stdout, p.stderr


def java():
    return os.environ.get("JAVA", "java")


def javac():
    j = java()
    return j[:-4] + "javac" if j.endswith("java") else "javac"


def seeds(spec):
    out = []
    for part in spec.split(","):
        a, _, b = part.partition("-")
        out += list(range(int(a), int(b or a) + 1))
    return out


def failing(classpath, test_cls):
    """Names of the failing tests of one JUnit run."""
    rc, out, err = sh([java(), "-cp", classpath, "org.junit.runner.JUnitCore", test_cls], timeout=1800)
    if re.search(r"OK \(\d+ tests?\)", out):
        return set()
    names = set(re.findall(r"^\d+\) (\S+)\(", out, re.M))
    if not names and "Tests run" not in out:
        raise RuntimeError("could not run the tests: " + (out + err)[-1500:])
    return names


def run(bug, cls, config, seed, a):
    base = os.path.join(a.builds, str(bug))
    fixed = os.path.join(base, "fixed", "classes")
    buggy = os.path.join(base, "buggy", "classes")
    work = os.path.join(a.out, "work", str(bug), config, str(seed))
    shutil.rmtree(work, ignore_errors=True)
    os.makedirs(work)
    tests = os.path.join(work, "tests")
    extra = []
    t0 = time.time()
    if config == "evosuite":
        java8 = os.environ["JAVA8"]
        jhome = os.path.dirname(os.path.dirname(os.path.realpath(java8)))
        env = dict(os.environ, JAVA_HOME=jhome, PATH=os.path.join(jhome, "bin") + os.pathsep + os.environ["PATH"])
        sh([java8, "-jar", os.path.join(a.tools, "evosuite-1.2.0.jar"), "-class", cls, "-projectCP", fixed,
            "-seed", str(seed), "-Dsearch_budget=%d" % a.budget, "-Dstopping_condition=MaxTime",
            "-Dtest_dir=" + tests, "-Duse_separate_classloader=false", "-Dshow_progress=false"],
           cwd=work, timeout=a.budget * 10 + 900, env=env)
        test_cls = cls + "_ESTest"
        extra = [os.path.join(a.tools, "evosuite-standalone-runtime-1.2.0.jar")]
    else:
        mode = "random" if config == "random" else "enssp"
        cmd = [java(), "-jar", JAR, "--class", cls, "--cp", fixed, "--out", tests, "--mode", mode,
               "--budget", str(a.budget), "--seed", str(seed), "--java", java()]
        if config == "enssp-objargs":
            cmd.append("--object-args")
        rc, out, err = sh(cmd, timeout=a.budget * 10 + 600)
        if rc != 0:
            raise RuntimeError("enSSP-J failed: " + (err or out)[-1500:])
        test_cls = cls + "_ESSP_Test"
    gen = time.time() - t0
    srcs = glob.glob(os.path.join(tests, "**", "*.java"), recursive=True)
    if not srcs:
        raise RuntimeError("no tests generated")
    junit = [os.path.join(a.tools, "junit-4.13.2.jar"), os.path.join(a.tools, "hamcrest-core-1.3.jar")]
    tc = os.path.join(work, "tc")
    os.makedirs(tc)
    rc, out, err = sh([javac(), "-nowarn", "-encoding", "UTF-8", "-cp", os.pathsep.join([fixed] + junit + extra),
                       "-d", tc] + srcs)
    if rc != 0:
        raise RuntimeError("test compilation failed: " + err[-1500:])
    n = sum(open(f, encoding="utf-8").read().count("@Test") for f in srcs)
    flaky = set()
    for _ in range(3):
        flaky |= failing(os.pathsep.join([tc, fixed] + junit + extra), test_cls)
    on_buggy = failing(os.pathsep.join([tc, buggy] + junit + extra), test_cls)
    detecting = sorted(on_buggy - flaky)
    if not a.keep:
        shutil.rmtree(tc, ignore_errors=True)
    return {"bug": bug, "class": cls, "config": config, "seed": seed, "budget": a.budget,
            "genSeconds": round(gen, 2), "testsGenerated": n, "failingOnFixed": len(flaky),
            "testsKept": n - len(flaky), "failingOnBuggy": len(on_buggy),
            "detected": int(bool(detecting)), "detectingTests": " ".join(detecting[:5])}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--builds", required=True)
    ap.add_argument("--tools", required=True)
    ap.add_argument("--bugs", required=True)
    ap.add_argument("--configs", default="enssp,enssp-objargs,random,evosuite")
    ap.add_argument("--seeds", default="1-10")
    ap.add_argument("--budget", type=int, default=30)
    ap.add_argument("--out", required=True)
    ap.add_argument("--keep", action="store_true")
    ap.add_argument("--jobs", type=int, default=1)
    a = ap.parse_args()
    for k in ("builds", "tools", "out"):
        setattr(a, k, os.path.abspath(getattr(a, k)))
    os.makedirs(a.out, exist_ok=True)
    path = os.path.join(a.out, "runs.csv")
    done = set()
    if os.path.exists(path):
        done = {(r["bug"], r["config"], r["seed"]) for r in csv.DictReader(open(path))}
    new = not os.path.exists(path)
    with open(path, "a", newline="") as fh:
        w = csv.DictWriter(fh, fieldnames=FIELDS)
        if new:
            w.writeheader()
        jobs = []
        for bug in a.bugs.split(","):
            info = dict(l.strip().split("=", 1) for l in open(os.path.join(a.builds, bug, "info.txt")) if "=" in l)
            cls = info["modified"].split(",")[0]
            cls = CONCRETE.get(cls, cls)
            jobs += [(bug, cls, config, seed) for config in a.configs.split(",") for seed in seeds(a.seeds)
                     if (bug, config, str(seed)) not in done]
        lock = threading.Lock()

        def one(job):
            bug, cls, config, seed = job
            try:
                row = run(bug, cls, config, seed, a)
            except Exception as e:
                with lock:
                    with open(os.path.join(a.out, "failures.log"), "a") as lf:
                        lf.write("%s %s %s %s\n" % (bug, config, seed, str(e).replace("\n", " ")[:2000]))
                print("FAILED", bug, config, seed, str(e)[:200], flush=True)
                return
            with lock:
                w.writerow(row)
                fh.flush()
            print(bug, cls.split(".")[-1], config, seed, "detected=%d kept=%d gen=%ss" % (
                row["detected"], row["testsKept"], row["genSeconds"]), flush=True)

        with cf.ThreadPoolExecutor(max_workers=a.jobs) as ex:
            list(ex.map(one, jobs))

if __name__ == "__main__":
    main()
