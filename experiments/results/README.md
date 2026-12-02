# Results of the evaluation (enSSP-J 1.2.0)

These are the raw per-run files and the summary tables and figure behind the paper's evaluation. The
summary can be regenerated with

    python3 experiments/summarize.py --results experiments/results --out experiments/results/summary

| Directory | Experiment | Produced by |
|---|---|---|
| `main/` | 15 classes x 6 configurations (enSSP-J, enSSP-J without reduction, random search with and without reduction: 30 seeds, or 10 for the two no-reduction ablations; plain SSP: 3 seeds, deterministic; EvoSuite 1.2.0: 30 seeds) | `run_experiments.py --seeds ...` |
| `bound2/`, `bound5/` | enSSP-J with abstraction bound 2 and 5 (bound 3 is in `main/`), 10 seeds | `run_experiments.py --configs enssp --bound 2|5 --seeds 1-10` |
| `order/` | order-aware abstraction on LRUMap, ListOrderedMap and DualLinkedHashBidiMap, 30 seeds | `run_experiments.py --configs enssp,random --order-aware` |
| `budget120/` | enSSP-J with a 120 s budget on Flat3Map and LRUMap (the two classes where it used the whole 30 s), 10 seeds | `run_experiments.py --configs enssp --budget 120 --only ...` |
| `realfaults/` | 16 Defects4J Commons Collections faults, 4 configurations, 10 seeds | `realfaults/run_realfaults.py` |
| `summary/` | tables (Markdown and CSV), `stats.json` (Mann-Whitney U with Holm correction, Vargha-Delaney A12 with bootstrap 95% CI), `fig_mutation.png` | `summarize.py` |

Set-up: Ubuntu 24.04 container, 2 CPUs, two runs in parallel; enSSP-J and the tests ran on OpenJDK 11,
EvoSuite generation on OpenJDK 8; search budget 30 s; PIT 1.17.0 (default mutators, `timeoutConst` 1000 ms),
JaCoCo 0.8.12.

Notes on the measurement, so that every row can be traced:

* Tests that fail on the unmodified class are disabled (`@Ignore`) before coverage and mutation analysis;
  `testsFailing` keeps how many were disabled (EvoSuite suites only).
* Three EvoSuite suites (TreeMap seed 13, CompositeSet seeds 11 and 12) ended PIT's coverage pass with a
  `StackOverflowError` (the whole class is one unit under EvoSuite's runner, so every mutant was reported as
  NO_COVERAGE). They were re-measured with `--remeasure-only ... --pit-jvm-args=-Xss16m`.
* PatriciaTrie only declares constructors; coverage and mutants are measured on PatriciaTrie and
  AbstractPatriciaTrie, which implements it (`measured` column of `subjects.csv`). Its enSSP-J rows were
  produced after the fix that keeps access programs inherited from non-public superclasses; the entries for
  PatriciaTrie in `main/failures.log`, and for fault 28 in `realfaults/failures.log`, are from the runs
  before that fix and were all re-run successfully.
* 66 enSSP-J and random-search runs of CircularFifoQueue and Flat3Map that had shared the CPU with an ad-hoc
  measurement were deleted and re-run.
