# Changelog

## 1.2.0 — 2026-12-04

Changes made for the revision of the SoftwareX manuscript (SOFTX-D-26-01371). The version
described and evaluated in the revised manuscript is 1.2.0.

* **Execution isolation.** The class under test runs only in a separate worker JVM, started in a
  scratch directory with its own heap limit. A sequence that exceeds the time limit, or during
  which the worker terminates (`System.exit`, fatal error), is abandoned and the worker restarted.
  Observer detection also runs through the worker. New options `--timeout` (default now 2000 ms,
  including the round trip to the worker), `--java`, `--worker-heap`.
* **State model export.** Every run writes `<Class>_ESSP_model.json`: system IDs with abstract
  states, partitions, per-access-program sensitivity classes, targets with coverage and first
  witness sequences (`--model` to choose the path). The run report gains `stateLimitReached`,
  `unprobedStates`, `targetsCoveredBySearch`, `timeouts` and `workerExits`.
* **Baselines.** Reduction now applies to random search as well as to the GA (`--no-reduce`
  turns it off for both). Plain SSP (`--mode ssp`) explores without a depth limit up to the same
  state limit and budget as the other modes.
* **Model frozen after search.** Reduction and the final measurements no longer refine the model,
  so `targets` is the set of targets the search worked with.
* **Seeds.** `--seed` drives only the search; the new `--model-seed` (default 0) drives argument
  sampling, object arguments and observer detection. Results for a given `--seed` differ from 1.1.0.
* **JUnit 5.** `--junit 5` writes JUnit Jupiter tests (`assertThrows` for expected exceptions).
* **Order-aware abstraction.** `--order-aware` adds the iteration order of `Map` and `Iterable`
  instances as a state variable.
* **Inherited access programs.** Public methods that a public class inherits from a non-public
  superclass (javac's visibility bridges, e.g. `PatriciaTrie.put` declared in the package-private
  `AbstractPatriciaTrie`) were dropped with the other bridge methods; they are now access programs,
  and type parameters fixed by the class (`K = String`) receive values of that type.
* Expected-exception checks in JUnit 4 output catch `Throwable` and test the type, so that a checked
  exception the method does not declare no longer makes the test fail to compile.
* Continuous integration on Java 11, 17, 21 and 25; new tests for isolation, the state model,
  inherited access programs and JUnit 5 output.
* The evaluation scripts (`experiments/`) regenerate every table and figure of the paper; the raw
  results are in `experiments/results/`.

## 1.1.0

* New, opt-in `--object-args`: builds object-typed arguments (arrays, collections with the
  generic element type, and objects through public constructors, up to two levels of nesting),
  and allows access programs with up to five parameters instead of three. Arguments are
  re-created for every call and written inline in the generated tests (`Recipe`, `ObjectBuilder`).
* Without `--object-args`, behaviour is unchanged: for the same seed and budget, 1.1.0 writes
  the same tests as 1.0.0 (checked on the bundled TreeMap and BinTree subjects in all three modes).
* New unit tests: `ObjectArgsTest`.

## 1.0.0

* First release.
