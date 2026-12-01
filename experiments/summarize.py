#!/usr/bin/env python3
"""
Produces every table and figure of the paper's evaluation from the raw run files.

  python3 experiments/summarize.py --results experiments/results --out experiments/results/summary

Inputs (written by run_experiments.py and realfaults/run_realfaults.py):
  main/runs.csv         six configurations, 30 seeds, budget 30 s, bound 3
  bound2/, bound5/      enSSP-J with abstraction bound 2 and 5, 10 seeds
  order/                enSSP-J and random search with --order-aware, 30 seeds
  realfaults/runs.csv   real-fault case study
Outputs: table_*.csv and table_*.md (one per paper table), fig_mutation.png, stats.json.

Statistics: for every subject and metric, enSSP-J is compared with each other configuration by the
two-sided Mann-Whitney U test (runs are independent), p-values are adjusted with Holm's method
within each family (one subject x metric), and effect sizes are the Vargha-Delaney A12 with a
95% bootstrap confidence interval (2000 resamples, fixed seed).
"""
import argparse, csv, json, os, random, statistics
from collections import defaultdict

try:
    from scipy.stats import mannwhitneyu
except ImportError:  # pragma: no cover
    mannwhitneyu = None

CONFIGS = ["enssp", "enssp-noreduce", "random", "random-noreduce", "ssp", "evosuite"]
LABEL = {"enssp": "enSSP-J", "enssp-noreduce": "enSSP-J, no reduction", "random": "Random + reduction",
         "random-noreduce": "Random, no reduction", "ssp": "Plain SSP", "evosuite": "EvoSuite"}
SHORT = {"enssp": "E", "enssp-noreduce": "E-nr", "random": "R", "random-noreduce": "R-nr", "ssp": "S", "evosuite": "Evo"}


def load(path):
    return list(csv.DictReader(open(path))) if os.path.exists(path) else []


def num(x):
    try:
        return float(x)
    except (TypeError, ValueError):
        return None


def metric(r, m):
    if m == "line":
        return 100.0 * float(r["lineCovered"]) / float(r["lineTotal"]) if float(r["lineTotal"]) else None
    if m == "branch":
        return 100.0 * float(r["branchCovered"]) / float(r["branchTotal"]) if float(r["branchTotal"]) else None
    return num(r.get(m))


def a12(x, y):
    gt = sum(1 for a in x for b in y if a > b)
    eq = sum(1 for a in x for b in y if a == b)
    return (gt + 0.5 * eq) / (len(x) * len(y))


def a12_ci(x, y, n=2000, seed=1):
    rng = random.Random(seed)
    vals = sorted(a12([rng.choice(x) for _ in x], [rng.choice(y) for _ in y]) for _ in range(n))
    return vals[int(0.025 * n)], vals[int(0.975 * n) - 1]


def mwu(x, y):
    if mannwhitneyu is None or len(set(x) | set(y)) == 1:
        return 1.0
    return float(mannwhitneyu(x, y, alternative="two-sided").pvalue)


def holm(ps):
    order = sorted(range(len(ps)), key=lambda i: ps[i])
    adj, running = [0.0] * len(ps), 0.0
    for rank, i in enumerate(order):
        running = max(running, min(1.0, (len(ps) - rank) * ps[i]))
        adj[i] = running
    return adj


def q(v, nd=1):
    return "–" if v is None else ("%." + str(nd) + "f") % v


def med_iqr(v):
    if not v:
        return None, None
    s = sorted(v)
    qs = statistics.quantiles(s, n=4) if len(s) > 1 else [s[0], s[0], s[0]]
    return statistics.median(s), qs[2] - qs[0]


def write(out, name, header, rows, md_note=""):
    with open(os.path.join(out, name + ".csv"), "w", newline="") as fh:
        w = csv.writer(fh)
        w.writerow(header)
        w.writerows(rows)
    with open(os.path.join(out, name + ".md"), "w") as fh:
        if md_note:
            fh.write(md_note + "\n\n")
        fh.write("| " + " | ".join(header) + " |\n|" + "---|" * len(header) + "\n")
        for r in rows:
            fh.write("| " + " | ".join(str(c) for c in r) + " |\n")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--results", default="experiments/results")
    ap.add_argument("--out", default="experiments/results/summary")
    a = ap.parse_args()
    os.makedirs(a.out, exist_ok=True)
    rows = load(os.path.join(a.results, "main", "runs.csv"))
    by = defaultdict(list)
    subjects, groups = [], {}
    for r in rows:
        by[(r["subject"], r["config"])].append(r)
        if r["subject"] not in subjects:
            subjects.append(r["subject"])
            groups[r["subject"]] = r["group"]
    stats = {}

    def vals(s, c, m):
        return [v for v in (metric(r, m) for r in by.get((s, c), [])) if v is not None]

    # Table 1: subjects
    t1 = []
    for s in subjects:
        r0 = by[(s, "enssp")][0] if by.get((s, "enssp")) else rows[0]
        e = by.get((s, "enssp"), [])
        t1.append([s.split(".")[-1], groups[s], r0["lineTotal"], r0["branchTotal"], r0.get("mutants", ""),
                   q(statistics.median([float(x["systemIds"]) for x in e]), 0) if e else "",
                   q(statistics.median([float(x["targets"]) for x in e]), 0) if e else "",
                   sum(1 for x in e if x["stateLimitReached"] == "True")])
    write(a.out, "table_subjects", ["Class", "Set", "Lines", "Branches", "Mutants", "System IDs (median)",
                                     "Targets (median)", "Runs at state limit"], t1)

    # Table 2: effectiveness per subject and configuration, with tests against enSSP-J
    t2 = []
    for s in subjects:
        fam = {}
        for m in ["mutationScore", "line", "branch", "testsRun"]:
            others = [c for c in CONFIGS if c != "enssp" and vals(s, c, m) and vals(s, "enssp", m)]
            ps = [mwu(vals(s, "enssp", m), vals(s, c, m)) for c in others]
            for c, p in zip(others, holm(ps)):
                x, y = vals(s, "enssp", m), vals(s, c, m)
                lo, hi = a12_ci(x, y)
                fam[(m, c)] = {"p_holm": p, "A12": a12(x, y), "A12_lo": lo, "A12_hi": hi}
        stats[s] = {"%s|%s" % k: v for k, v in fam.items()}
        for c in CONFIGS:
            if not by.get((s, c)):
                continue
            ms, ms_iqr = med_iqr(vals(s, c, "mutationScore"))
            kc, _ = med_iqr(vals(s, c, "killedOfCovered"))
            ln, _ = med_iqr(vals(s, c, "line"))
            br, _ = med_iqr(vals(s, c, "branch"))
            tr, _ = med_iqr(vals(s, c, "testsRun"))
            gs, _ = med_iqr(vals(s, c, "genSeconds"))
            det, _ = med_iqr(vals(s, c, "detected"))
            fail = sum(int(r["testsFailing"]) for r in by[(s, c)])
            f = fam.get(("mutationScore", c))
            eff = "" if not f else "%.2f [%.2f, %.2f]%s" % (f["A12"], f["A12_lo"], f["A12_hi"], "*" if f["p_holm"] < 0.05 else "")
            t2.append([s.split(".")[-1], LABEL[c], len(by[(s, c)]), q(tr, 0), q(gs, 1), q(ln), q(br),
                       q(det, 0), "%s (%s)" % (q(ms), q(ms_iqr)), q(kc), fail, eff])
    write(a.out, "table_effectiveness",
          ["Class", "Configuration", "Runs", "Tests", "Time (s)", "Line %", "Branch %", "Mutants killed",
           "Mutation score % (IQR)", "Killed of reached %", "Failing tests (all runs)",
           "A12 enSSP-J vs this, MS [95% CI]"], t2,
          "Medians over runs. * = difference from enSSP-J significant (Mann-Whitney U, Holm-adjusted p < 0.05). "
          "A12 > 0.5: enSSP-J tends to score higher.")

    # Table 3: ablation of search and reduction (GA objective, size, mutation score)
    t3 = []
    for s in subjects:
        cells = [s.split(".")[-1]]
        for c in ["enssp-noreduce", "random-noreduce", "enssp", "random"]:
            tc, _ = med_iqr(vals(s, c, "targetsCoveredBySearch"))
            tr, _ = med_iqr(vals(s, c, "testsRun"))
            ms, _ = med_iqr(vals(s, c, "mutationScore"))
            cells.append("%s / %s / %s" % (q(tc, 0), q(tr, 0), q(ms)))
        for m in ["targetsCoveredBySearch", "testsRun", "mutationScore"]:
            x, y = vals(s, "enssp-noreduce", m), vals(s, "random-noreduce", m)
            if x and y:
                p = mwu(x, y)
                cells.append("%.2f%s" % (a12(x, y), "*" if p < 0.05 else ""))
            else:
                cells.append("")
        t3.append(cells)
    write(a.out, "table_ablation",
          ["Class", "GA, no red.", "Random, no red.", "GA + red.", "Random + red.",
           "A12 GA vs random: targets", "A12: tests", "A12: MS"], t3,
          "Cells: targets covered by the search / tests / mutation score %, medians. "
          "A12 columns compare GA and random search without reduction (* = Mann-Whitney U p < 0.05, unadjusted).")

    # Bound sensitivity and order awareness
    tb = []
    for b, d in [("2", "bound2"), ("3", "main"), ("5", "bound5")]:
        rr = [r for r in load(os.path.join(a.results, d, "runs.csv")) if r["config"] == "enssp"]
        if d == "main":
            rr = [r for r in rr if int(r["seed"]) <= 10]
        g = defaultdict(list)
        for r in rr:
            g[r["subject"]].append(r)
        for s in subjects:
            if g.get(s):
                tb.append([s.split(".")[-1], b, len(g[s]),
                           q(statistics.median([float(r["systemIds"]) for r in g[s]]), 0),
                           q(statistics.median([float(r["targets"]) for r in g[s]]), 0),
                           q(statistics.median([float(r["testsRun"]) for r in g[s]]), 0),
                           q(statistics.median([metric(r, "line") for r in g[s]])),
                           q(statistics.median([float(r["mutationScore"]) for r in g[s] if r["mutationScore"]]))])
    if tb:
        write(a.out, "table_bound", ["Class", "Bound", "Runs", "System IDs", "Targets", "Tests", "Line %", "Mutation score %"], tb,
              "enSSP-J with abstraction bound 2, 3 and 5 (seeds 1-10; bound 3 from the main experiment). Medians.")
    to = []
    order = load(os.path.join(a.results, "order", "runs.csv"))
    if order:
        g = defaultdict(list)
        for r in order:
            g[(r["subject"], r["config"])].append(r)
        for (s, c), rr in sorted(g.items()):
            base = vals(s, c, "mutationScore")
            oa = [float(r["mutationScore"]) for r in rr if r["mutationScore"]]
            to.append([s.split(".")[-1], LABEL[c], q(statistics.median(base)) if base else "–", q(statistics.median(oa)),
                       q(statistics.median([float(r["systemIds"]) for r in by[(s, c)]]), 0) if by.get((s, c)) else "–",
                       q(statistics.median([float(r["systemIds"]) for r in rr]), 0),
                       "%.2f%s" % (a12(oa, base), "*" if mwu(oa, base) < 0.05 else "") if base else ""])
        write(a.out, "table_order", ["Class", "Configuration", "MS default %", "MS order-aware %", "System IDs default",
                                     "System IDs order-aware", "A12 order-aware vs default"], to,
              "30 runs each; medians. * = Mann-Whitney U p < 0.05.")

    # Real faults
    rf = load(os.path.join(a.results, "realfaults", "runs.csv"))
    if rf:
        g = defaultdict(list)
        bugs, cls = [], {}
        for r in rf:
            g[(r["bug"], r["config"])].append(r)
            if r["bug"] not in bugs:
                bugs.append(r["bug"])
                cls[r["bug"]] = r["class"]
        cfgs = ["enssp", "enssp-objargs", "random", "evosuite"]
        trf = []
        for b in sorted(bugs, key=int):
            row = ["Collections-" + b, cls[b].split(".")[-1]]
            for c in cfgs:
                rr = g.get((b, c), [])
                row.append("%d/%d" % (sum(int(r["detected"]) for r in rr), len(rr)) if rr else "–")
            trf.append(row)
        tot = ["Detected at least once", ""]
        for c in cfgs:
            tot.append(str(sum(1 for b in bugs if any(int(r["detected"]) for r in g.get((b, c), [])))))
        trf.append(tot)
        write(a.out, "table_realfaults", ["Bug", "Class", "enSSP-J", "enSSP-J --object-args", "Random + reduction", "EvoSuite"], trf,
              "Runs (out of 10) in which the generated suite detects the fault.")

    with open(os.path.join(a.out, "stats.json"), "w") as fh:
        json.dump(stats, fh, indent=1)

    # Figure: mutation scores
    try:
        import matplotlib
        matplotlib.use("Agg")
        import matplotlib.pyplot as plt
        colors = {"enssp": "#1f5f99", "enssp-noreduce": "#6a9fd0", "random": "#6f6f6f", "random-noreduce": "#b3b3b3",
                  "ssp": "#c8a24a", "evosuite": "#b04a4a"}
        ncol = 5
        nrow = (len(subjects) + 1 + ncol - 1) // ncol
        fig, axes = plt.subplots(nrow, ncol, figsize=(7.2, 1.9 * nrow), squeeze=False)
        for i, s in enumerate(subjects):
            ax = axes[i // ncol][i % ncol]
            data, labels, cols = [], [], []
            for c in CONFIGS:
                v = vals(s, c, "mutationScore")
                if v:
                    data.append(v); labels.append(SHORT[c]); cols.append(colors[c])
            bp = ax.boxplot(data, widths=0.6, patch_artist=True, medianprops={"color": "black", "lw": 0.8},
                            flierprops={"markersize": 2})
            for patch, col in zip(bp["boxes"], cols):
                patch.set_facecolor(col)
            ax.set_xticks(range(1, len(labels) + 1))
            ax.set_xticklabels(labels, fontsize=5.5, rotation=90)
            ax.tick_params(axis="y", labelsize=6)
            ax.set_title(s.split(".")[-1] + (" (held-out)" if groups[s] == "heldout" else ""), fontsize=6.5)
            ax.grid(axis="y", alpha=0.3)
            if i % ncol == 0:
                ax.set_ylabel("Mutation score (%)", fontsize=6.5)
        for j in range(len(subjects), nrow * ncol):
            axes[j // ncol][j % ncol].axis("off")
        leg = axes[-1][-1]
        leg.text(0.0, 0.5, "\n".join("%s = %s" % (SHORT[c], LABEL[c]) for c in CONFIGS), fontsize=6, va="center",
                 transform=leg.transAxes)
        fig.tight_layout()
        fig.savefig(os.path.join(a.out, "fig_mutation.png"), dpi=300)
    except ImportError:
        pass
    print("written to", a.out)


if __name__ == "__main__":
    main()
