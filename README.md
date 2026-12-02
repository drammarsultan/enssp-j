# enSSP-J

**enSSP-J** generates JUnit 4 or JUnit 5 test suites for *stateful* Java classes (containers,
buffers, caches, anything whose behaviour depends on its internal state) using **enhanced
state-sensitivity partitioning (enSSP)**. It is an implementation, for compiled Java classes, of
state-sensitivity partitioning (SSP; Baharom and Shukur) and its genetic-algorithm enhancement
(enSSP; Sultan et al.). Section *Relation to the published technique* below lists where it
differs from the published descriptions.

## How it works

1. **Access programs and events.** Public constructors and public instance methods of the class
   under test whose parameters the argument pool can supply (primitives, boxed types, strings,
   enums, and `Object`/`Comparable`/`Number`/`Serializable`, which receive boxed integers). Each
   access program is instantiated with values from the pool (`-1, 0, 1, 2, 3, 5`; `""`, `"a"`,
   `"b"`; both booleans; all enum constants), at most 12 argument tuples per access program.
   Public methods inherited from a non-public superclass count as access programs too, and a type
   parameter that the class fixes (e.g. `K = String` in `PatriciaTrie extends
   AbstractPatriciaTrie<String, V>`) receives values of that type.
   `equals`, `hashCode`, `toString`, `clone`, iterators, streams, `forEach` and `toArray` are
   excluded. With `--object-args`, arrays, collections and objects built through public
   constructors are supplied too.
2. **State variables.** Every instance field of the class under test, the result of every *pure
   observer*, the number of internal objects reachable from the instance (e.g. tree nodes), and
   shape variables of those objects (how many have a `null` reference field or a `true` boolean
   field, e.g. nodes without a left child). A zero-argument, non-void method is classified as a
   pure observer if, in 40 randomly reached states, calling it never changed the object's deep
   structure; this is a sampled check, not a proof of purity. Numbers are abstracted to the
   buckets `<0, 0, 1, …, bound−1, ≥bound` (bound 3 by default). With `--order-aware`, a further
   variable records the iteration order of the first four elements of a `Map` or `Iterable`.
3. **System IDs.** Every distinct combination of abstract state-variable values is a unique
   integer system ID.
4. **Sensitivity partitioning.** A breadth-first exploration (depth 5) probes every discovered
   state with every event and classifies each response by kind (void, a value, `null`, `true`,
   `false` or the exception type) and by whether the state changed. For each access program,
   states that respond identically to all of its events are *equally sensitive* to it and form
   one sensitivity class; states equally sensitive to every access program form an SSP
   partition. A **sensitivity target** is a triple (access program, sensitivity class, response
   class). States first reached during the search are probed on demand. At most `--max-states`
   states (default 150) are probed; states reached afterwards are not classified, and the report
   says whether the limit was reached.
5. **Search for event sequences.** A genetic algorithm evolves event sequences (tournament
   selection, cut-and-splice crossover, insert/delete/replace mutation, elitism, 20% random
   immigrants per generation). Fitness rewards targets not yet covered and system IDs not yet
   visited, and penalises redundant data states (revisited system IDs that add no target) and
   length. Every sequence that covers a new target joins the archive. The search stops when all
   known targets are covered or the budget is spent. `--mode random` replaces the GA by random
   sequences under the same budget, archive rule and stopping rule.
6. **Reduction.** State cycles (a segment that leaves a system ID and returns to it) are cut out,
   and whole sequences are removed by greedy set cover, in both cases only if every covered target
   stays covered; every candidate is re-executed. Reduction applies to the GA and random modes;
   `--no-reduce` turns it off.
7. **Test emission.** One test per sequence. Oracles are regression assertions observed on the
   class under test: returned primitives, boxed numbers, characters, booleans, strings and public
   enum constants are compared with the observed value; a returned `null` is asserted; for any
   other returned object only that it is non-null is asserted; void calls carry no assertion;
   expected exceptions are checked; and every observer is asserted at the end of the test.
   Comments give the system IDs before and after each event.

`--mode ssp` is plain SSP without search: the same exploration without a depth limit, up to the
same state limit and budget, and one test per sensitivity target (the shortest witness sequence
of the first state in which the target was observed, followed by its event); no reduction.

### Execution isolation

The class under test never runs in the enSSP-J process. It runs in a separate *worker* JVM
started in a scratch directory (deleted afterwards), with its own heap limit (`--worker-heap`,
default 1 GB) and with standard input and output detached. A sequence that takes longer than
`--timeout` (default 2 s), or during which the worker terminates (for example because the class
calls `System.exit` or runs out of memory), is abandoned and counted as invalid, and the worker is
restarted. **Not prevented:** files written outside the scratch directory, network access and
other side effects of the code under test. Run enSSP-J only on code you trust, or inside a
container or virtual machine.

### Randomness

Two seeds are kept apart: `--seed` drives only the search (GA or random search);
`--model-seed` (default 0) drives argument sampling, object arguments and observer detection.
Changing the search seed therefore never changes the event alphabet or the observers. Plain SSP
uses no search seed and is deterministic.

## Requirements

* JDK 11 or newer (tested on 11, 17, 21 and 25). enSSP-J has **no runtime dependencies**.
  Java 11 is the minimum because it is the oldest long-term-support release still widely
  deployed, and the worker process relies on `ProcessBuilder.Redirect.DISCARD` and
  `OutputStream.nullOutputStream()` (Java 9 and 11).
* JUnit 4.13+ (default output) or JUnit Jupiter 5 (`--junit 5`) on the test classpath of the
  project that will run the generated tests. Generated tests compile with Java 8 or newer.

## Build

```sh
mvn package            # or, without Maven:
./build.sh
```

Both produce `target/enssp-j-1.2.0.jar`.

## Usage

```sh
java -jar target/enssp-j-1.2.0.jar --class com.example.MyQueue --cp path/to/classes --out src/test/java
```

| Option | Default | Meaning |
|---|---|---|
| `--class` | (required) | Fully qualified name of the class under test (public, concrete) |
| `--cp` | empty | Classpath of the class under test (`:` or `;` separated) |
| `--out` | `enssp-tests` | Output directory for the test class and the state model |
| `--mode` | `enssp` | `enssp` (GA), `random` (random search) or `ssp` (plain SSP) |
| `--no-reduce` | off | Skip reduction (enssp and random modes) |
| `--junit` | 4 | JUnit version of the generated tests: 4 or 5 |
| `--object-args` | off | Also build array, collection and object arguments; up to 5 parameters |
| `--order-aware` | off | Add the iteration-order state variable |
| `--budget` | 30 | Total time budget in seconds |
| `--seed` | 1 | Seed of the search |
| `--model-seed` | 0 | Seed of argument sampling and observer detection |
| `--bound` | 3 | Numeric abstraction bound |
| `--max-states` | 150 | Maximum states probed for sensitivity |
| `--max-depth` | 5 | Depth of the initial breadth-first exploration |
| `--max-length` | 20 | Maximum events per sequence |
| `--population` | 50 | GA population size |
| `--immigrants` | 0.2 | Fraction of each generation replaced by random sequences |
| `--stagnation` | off | Stop after *n* evaluations without a new target |
| `--timeout` | 2000 | Time limit per sequence, in milliseconds |
| `--java` | running JVM | Java executable for the worker process |
| `--worker-heap` | 1g | Maximum heap of the worker process |
| `--suffix` | `_ESSP_Test` | Test class name suffix |
| `--model` | next to the test | Path of the state-model JSON |
| `--report` | none | Also write the run report to a file |

### Outputs

* `<Class>_ESSP_Test.java`: the test class.
* `<Class>_ESSP_model.json`: the **state model**: every system ID with its abstract state, its
  partition and its sensitivity class for each access program; the partitions with their
  representative states; every sensitivity target with whether the suite covers it and the
  first sequence that exercised it; and the events, with the observers marked.
* A **run report** (JSON) on standard output: sizes of the alphabet and the model, whether the
  state limit was reached, targets covered by the search and by the final suite, suite size,
  reduction statistics, time-outs and worker restarts, and timings. Output printed by the class
  under test does not reach it.

Example (abridged) for the bundled binary search tree:

```sh
./build.sh && sh examples/subjects/build-subjects.sh
java -jar target/enssp-j-1.2.0.jar --class sequences.BinTree --cp examples/subjects/classes --out /tmp/t
```

```json
{
  "tool": "enSSP-J 1.2.0",
  "class": "sequences.BinTree",
  "mode": "enssp",
  "accessPrograms": 3,
  "events": 18,
  "systemIds": 10,
  "stateLimitReached": false,
  "partitions": 10,
  "sensitivityClasses": 29,
  "targets": 58,
  "targetsCoveredBySearch": 58,
  "targetsCovered": 58,
  "tests": 13,
  ...
}
```

## Relation to the published technique

* SSP was defined on documented modules whose state variables, access programs and expected
  results come from the module's documentation. enSSP-J derives state variables and access
  programs from the compiled class by reflection, and its oracles are regression oracles
  observed on the class, not expected results from a specification.
* The published enSSP fitness rewards coverage of distinct sensitive states and penalises
  redundant ones. enSSP-J keeps that idea but defines coverage by sensitivity targets (above) and
  adds a reward for unvisited system IDs and random immigrants; both were added while developing
  the tool.
* Sensitivity is computed per access program from observed responses rather than from
  documented conditions.

## Tests

```sh
mvn test                                              # or
JUNIT_CP=junit-4.13.2.jar:hamcrest-core-1.3.jar ./test.sh
```

The end-to-end tests run every mode on a fixture class, compile the generated suite with
`javax.tools` and run it; check that the tool survives a class that calls `System.exit` and one
that never returns; and, if `JUNIT5_JAR` points to the JUnit console launcher, compile and run a
generated JUnit 5 suite. The continuous-integration workflow runs them on Java 11, 17, 21 and 25.

## Reproducing the paper's evaluation

See [`experiments/README.md`](experiments/README.md).

## Limitations

* Only public, concrete classes with a public constructor whose parameters the argument pool
  supports (with `--object-args`: also arrays, collections and constructible objects). Static
  factory methods are not used, and methods of returned objects (views, iterators) are never
  called.
* Oracles are regression oracles: they detect changes in behaviour, not violations of a
  specification, and returned objects other than simple values are only checked for non-null.
* Abstraction is fixed-bound: states that differ only beyond the bound, or in data order (unless
  `--order-aware`), share a system ID, so reduction may remove sequences that differ only in such
  details.
* Observer purity is inferred from a sample of executions.
* See *Execution isolation* for side effects that are not contained.

## Licence

MIT (see `LICENSE`). The example subjects are third-party code under Apache-2.0; see
`examples/subjects/NOTICE`.

## Citing

See `CITATION.cff`.
