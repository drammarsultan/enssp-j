#!/usr/bin/env python3
"""
Real-fault case study (paper, Section 3.6): builds the fixed and the buggy version of Apache
Commons Collections for selected Defects4J bugs.

For bug <id>, Defects4J gives the fixed revision of the Commons Collections git repository and a
patch (<id>.src.patch) that turns the fixed sources into the buggy ones; its compile-errors/*.diff
files make old revisions compile. This script reproduces that without the Defects4J framework:

  fixed = sources of revision.id.fixed (+ compile-error diff for that bug range)
  buggy = fixed + <id>.src.patch

and compiles both with Java 8 into <out>/<id>/{fixed,buggy}/classes.

Usage: prepare.py --d4j <defects4j checkout> --repo <commons-collections git clone> --out <dir> --bugs 1,6,...
"""
import argparse, csv, glob, os, re, shutil, subprocess, sys


def sh(cmd, cwd=None, check=True):
    p = subprocess.run(cmd, cwd=cwd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace")
    if check and p.returncode != 0:
        raise RuntimeError("%s failed:\n%s" % (" ".join(cmd), p.stdout[-3000:]))
    return p.stdout


def compile_tree(src, out, javac):
    files = glob.glob(os.path.join(src, "**", "*.java"), recursive=True)
    os.makedirs(out, exist_ok=True)
    listing = os.path.join(os.path.dirname(out), "sources.txt")
    with open(listing, "w") as fh:
        fh.write("\n".join(files))
    p = subprocess.run([javac, "-nowarn", "-encoding", "ISO-8859-1", "-source", "1.6", "-target", "1.6",
                        "-d", out, "@" + listing], stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, errors="replace")
    if p.returncode != 0:
        raise RuntimeError("compilation failed in %s:\n%s" % (src, p.stdout[-3000:]))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--d4j", required=True)
    ap.add_argument("--repo", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--bugs", required=True)
    ap.add_argument("--javac", default=os.environ.get("JAVAC8", "javac"))
    a = ap.parse_args()
    proj = os.path.join(a.d4j, "framework", "projects", "Collections")
    bugs = {r["bug.id"]: r for r in csv.DictReader(open(os.path.join(proj, "active-bugs.csv")))}
    layout = dict(l.strip().split(",", 1) for l in open(os.path.join(proj, "dir-layout.csv")) if l.strip())
    diffs = []
    for f in glob.glob(os.path.join(proj, "compile-errors", "compile-*-*.diff")):
        lo, hi = map(int, re.findall(r"compile-(\d+)-(\d+)\.diff", f)[0])
        diffs.append((lo, hi, f))
    for bid in a.bugs.split(","):
        b = bugs[bid]
        fixed_rev = b["revision.id.fixed"]
        src_dir = layout[fixed_rev].split(",")[0]
        base = os.path.join(a.out, bid)
        shutil.rmtree(base, ignore_errors=True)
        for v in ("fixed", "buggy"):
            os.makedirs(os.path.join(base, v))
        # export the fixed revision's sources
        tree = os.path.join(base, "tree")
        os.makedirs(tree)
        sh(["bash", "-c", "git -C '%s' archive %s %s | tar -x -C '%s'" % (a.repo, fixed_rev, src_dir, tree)])
        for lo, hi, f in diffs:
            if lo <= int(bid) <= hi:
                sh(["git", "apply", "--whitespace=nowarn", "--include=" + src_dir + "/*", f], cwd=tree)
        fixed_src = os.path.join(base, "fixed", "src")
        shutil.copytree(os.path.join(tree, src_dir), fixed_src)
        buggy_tree = os.path.join(base, "buggy-tree")
        shutil.copytree(tree, buggy_tree)
        sh(["git", "apply", "--whitespace=nowarn", os.path.join(proj, "patches", bid + ".src.patch")], cwd=buggy_tree)
        shutil.copytree(os.path.join(buggy_tree, src_dir), os.path.join(base, "buggy", "src"))
        shutil.rmtree(tree)
        shutil.rmtree(buggy_tree)
        for v in ("fixed", "buggy"):
            compile_tree(os.path.join(base, v, "src"), os.path.join(base, v, "classes"), a.javac)
        modified = open(os.path.join(proj, "modified_classes", bid + ".src")).read().split()
        with open(os.path.join(base, "info.txt"), "w") as fh:
            fh.write("bug=%s\nfixed=%s\nbuggy=%s\nreport=%s\nmodified=%s\n" % (
                bid, fixed_rev, b["revision.id.buggy"], b["report.id"], ",".join(modified)))
        print("prepared bug", bid, ",".join(modified), flush=True)


if __name__ == "__main__":
    main()
