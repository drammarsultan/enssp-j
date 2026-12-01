# Evaluation of enSSP-J

Everything in the paper's evaluation (Section 3) is produced by the scripts in this directory
from the tagged release v1.2.0. The raw per-run files used in the paper are in `results/`.

## Setup

* JDK 11 (enSSP-J, all test runs, JaCoCo and PIT) and JDK 8 (EvoSuite 1.2.0 generation only).
* Python 3 with SciPy and Matplotlib (for `summarize.py`).
* On Linux distributions whose Java 8 enables the GNOME accessibility bridge, comment out the
  `assistive_technologies=` line in `$JAVA8_HOME/jre/lib/accessibility.properties` (or
  `/etc/java-8-openjdk/accessibility.properties`); otherwise EvoSuite's generated scaffolding fails
  to initialise Swing and EvoSuite discards all tests.

```sh
../build.sh
sh ../examples/subjects/build-subjects.sh      # subject classes (downloads Commons Collections 4.4)
sh setup-tools.sh                              # PIT 1.17.0, JaCoCo 0.8.12, JUnit 4.13.2, EvoSuite 1.2.0
export JAVA=/path/to/jdk11/bin/java JAVA8=/path/to/jdk8/bin/java
```

## Subjects (`subjects.csv`)

Seven *development* classes, used while enSSP-J was being designed, and eight *held-out* classes
that were never run before the design was frozen. The held-out classes were drawn by a rule fixed
in advance (`select_heldout.py`): public, concrete, top-level container classes of Apache Commons
Collections 4.4 with a public no-argument constructor, excluding the development classes and three
classes whose behaviour depends on time or garbage collection, sampled with a fixed seed.
`list_candidates.java` lists the candidates from the release jar.

## Main experiment (paper Tables 2-3, Fig. 2)

```sh
python3 run_experiments.py --tools tools --seeds 1-30 --jobs 2 --out results/main
```

Six configurations (`enssp`, `enssp-noreduce`, `random`, `random-noreduce`, `ssp`, `evosuite`),
30 seeds, 30 s budget, abstraction bound 3. For each run the script generates the suite, runs it
once under JaCoCo (line and branch coverage of the class and its nested classes; tests run and
failing) and runs PIT with its default mutators on the class and its nested classes. EvoSuite
runs with its runtime library and `use_separate_classloader=false`. One row per run is appended
to `runs.csv`; an interrupted run resumes. Failures are logged in `failures.log`.

## Secondary experiments

```sh
python3 run_experiments.py --tools tools --configs enssp --seeds 1-10 --bound 2 --jobs 2 --out results/bound2
python3 run_experiments.py --tools tools --configs enssp --seeds 1-10 --bound 5 --jobs 2 --out results/bound5
python3 run_experiments.py --tools tools --configs enssp,random --seeds 1-30 --order-aware --jobs 2 \
  --only org.apache.commons.collections4.map.LRUMap,org.apache.commons.collections4.map.ListOrderedMap,org.apache.commons.collections4.bidimap.DualLinkedHashBidiMap \
  --out results/order
```

## Real-fault case study (`realfaults/`)

Uses the Apache Commons Collections bugs of Defects4J whose faulty class is a container class that
enSSP-J can instantiate (16 of 28; the five SetUniqueList bugs are excluded because the class has
no public constructor, and seven bugs are in utility, value or decorator classes).

```sh
git clone https://github.com/rjust/defects4j.git
git clone https://github.com/apache/commons-collections.git
python3 realfaults/prepare.py --d4j defects4j --repo commons-collections --out builds \
  --bugs 1,2,4,6,7,8,9,10,12,13,14,18,20,22,27,28 --javac /path/to/jdk8/bin/javac
python3 realfaults/run_realfaults.py --builds builds --tools tools \
  --bugs 1,2,4,6,7,8,9,10,12,13,14,18,20,22,27,28 --seeds 1-10 --out results/realfaults
```

## Tables and figures

```sh
python3 summarize.py --results results --out results/summary
```

writes every table of the paper (`table_*.csv`/`.md`), `fig_mutation.png` and `stats.json`
(Mann-Whitney U with Holm correction, Vargha-Delaney A12 with bootstrap confidence intervals).
