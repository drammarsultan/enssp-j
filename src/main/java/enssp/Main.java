package enssp;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.util.Random;

/** Command-line entry point. Run with {@code --help} for usage. */
public final class Main {

    static final String VERSION = "1.2.0";

    private static final String USAGE = String.join("\n",
        "enSSP-J " + VERSION + " - enhanced state-sensitivity partitioning test generator",
        "",
        "Usage: java -jar enssp-j.jar --class <fully.qualified.Name> [options]",
        "",
        "  --cp <path>            classpath of the class under test (':' or ';' separated)",
        "  --out <dir>            output directory for the test class and state model (default enssp-tests)",
        "  --mode <m>             enssp (GA, default) | random (random search) | ssp (plain SSP, no search)",
        "  --no-reduce            skip test-suite reduction (enssp and random modes)",
        "  --junit <4|5>          JUnit version of the generated tests (default 4)",
        "  --object-args          also build object-typed arguments (arrays, collections, objects via",
        "                         public constructors) and allow up to 5 parameters per access program",
        "  --order-aware          add a state variable for the iteration order of Map/Iterable classes",
        "  --budget <s>           total time budget in seconds (default 30)",
        "  --seed <n>             seed of the search (default 1)",
        "  --model-seed <n>       seed of argument sampling and observer detection (default 0)",
        "  --bound <n>            numeric abstraction bound (default 3)",
        "  --max-states <n>       maximum data states probed for sensitivity (default 150); states",
        "                         reached after the limit are not classified (see stateLimitReached)",
        "  --max-depth <n>        depth of the initial breadth-first exploration (default 5)",
        "  --max-length <n>       maximum events per sequence (default 20)",
        "  --population <n>       GA population size (default 50)",
        "  --immigrants <r>       fraction of random immigrants per generation (default 0.2)",
        "  --stagnation <n>       stop after n evaluations without a new target (default: off)",
        "  --timeout <ms>         time limit per sequence (default 2000)",
        "  --java <path>          JVM that runs the class under test (default: the running JVM)",
        "  --worker-heap <size>   maximum heap of that JVM, e.g. 512m (default 1g)",
        "  --suffix <s>           test class name suffix (default _ESSP_Test)",
        "  --model <file>         state-model JSON (default: <out>/<Class>_ESSP_model.json)",
        "  --report <file>        also write the JSON run report to a file");

    public static void main(String[] argv) throws Exception {
        Config cfg;
        try {
            cfg = parse(argv);
        } catch (IllegalArgumentException e) {
            System.err.println(e.getMessage());
            System.err.println();
            System.err.println(USAGE);
            System.exit(2);
            return;
        }
        // The class under test may print; keep enSSP-J's own stdout (the JSON report) clean.
        java.io.PrintStream out = System.out;
        System.setOut(new java.io.PrintStream(java.io.OutputStream.nullOutputStream()));
        Map<String, Object> report;
        try {
            report = run(cfg);
        } catch (IllegalArgumentException | IllegalStateException e) {
            System.setOut(out);
            System.err.println("enSSP-J: " + e.getMessage());
            System.exit(2);
            return;
        } finally {
            System.setOut(out);
        }
        out.println(toJson(report));
        System.exit(0);
    }

    static Config parse(String[] a) {
        Config c = new Config();
        for (int i = 0; i < a.length; i++) {
            String k = a[i];
            if (k.equals("--help") || k.equals("-h")) { System.out.println(USAGE); System.exit(0); }
            if (k.equals("--no-reduce")) { c.reduce = false; continue; }
            if (k.equals("--object-args")) { c.objectArgs = true; c.maxParams = 5; continue; }
            if (k.equals("--order-aware")) { c.orderAware = true; continue; }
            if (i + 1 >= a.length) throw new IllegalArgumentException("Missing value for " + k);
            String v = a[++i];
            switch (k) {
                case "--class": c.className = v; break;
                case "--cp": c.classpath = v; break;
                case "--out": c.outDir = v; break;
                case "--mode": c.mode = v; break;
                case "--budget": c.budgetSeconds = Long.parseLong(v); break;
                case "--seed": c.seed = Long.parseLong(v); break;
                case "--model-seed": c.modelSeed = Long.parseLong(v); break;
                case "--junit": c.junit = Integer.parseInt(v); break;
                case "--timeout": c.timeoutMillis = Long.parseLong(v); break;
                case "--java": c.javaExecutable = v; break;
                case "--worker-heap": c.workerHeap = v; break;
                case "--model": c.modelFile = v; break;
                case "--bound": c.bound = Integer.parseInt(v); break;
                case "--max-states": c.maxStates = Integer.parseInt(v); break;
                case "--max-depth": c.maxDepth = Integer.parseInt(v); break;
                case "--max-length": c.maxLength = Integer.parseInt(v); break;
                case "--population": c.populationSize = Integer.parseInt(v); break;
                case "--immigrants": c.immigrantRate = Double.parseDouble(v); break;
                case "--stagnation": c.stagnation = Long.parseLong(v); break;
                case "--suffix": c.testSuffix = v; break;
                case "--report": c.reportFile = v; break;
                default: throw new IllegalArgumentException("Unknown option " + k);
            }
        }
        if (c.className == null) throw new IllegalArgumentException("--class is required");
        if (!c.mode.equals("enssp") && !c.mode.equals("random") && !c.mode.equals("ssp")) {
            throw new IllegalArgumentException("--mode must be enssp, random or ssp");
        }
        if (c.junit != 4 && c.junit != 5) throw new IllegalArgumentException("--junit must be 4 or 5");
        return c;
    }

    public static Map<String, Object> run(Config cfg) throws Exception {
        long t0 = System.currentTimeMillis();
        SequenceExecutor.WorkerSpec ws = new SequenceExecutor.WorkerSpec();
        ws.javaExecutable = cfg.javaExecutable;
        ws.className = cfg.className;
        ws.classpath = cfg.classpath;
        ws.modelSeed = cfg.modelSeed;
        ws.maxArgCombos = cfg.maxArgCombos;
        ws.maxParams = cfg.maxParams;
        ws.objectArgs = cfg.objectArgs;
        ws.bound = cfg.bound;
        ws.orderAware = cfg.orderAware;
        ws.heap = cfg.workerHeap;
        Random rng = new Random(cfg.seed);  // the search's own generator
        Map<String, Object> r = new LinkedHashMap<>();
        try (SequenceExecutor exec = new SequenceExecutor(ws, cfg.timeoutMillis)) {
            EventAlphabet alphabet = exec.alphabet();
            long deadline = t0 + cfg.budgetSeconds * 1000;
            SensitivityModel model = new SensitivityModel(exec, alphabet.events, cfg.maxStates);
            boolean ssp = cfg.mode.equals("ssp");
            // Plain SSP has no search to refine the model online, so it explores without a depth limit,
            // up to the same state limit and time budget as the other modes.
            model.explore(alphabet.constructors, ssp ? Integer.MAX_VALUE : cfg.maxDepth, deadline);
            long tExplore = System.currentTimeMillis();
            int targetsAfterExploration = model.targets().size();

            List<List<Event>> suite;
            Reducer.Stats red = null;
            long evaluations = 0;
            int generations = 0;
            int searchCovered = 0;
            if (ssp) {
                model.freeze();
                suite = Baselines.ssp(model, alphabet);
            } else {
                if (cfg.mode.equals("random")) {
                    long[] ev = {0};
                    suite = Baselines.randomSearch(exec, model, alphabet, rng, cfg, deadline, ev);
                    evaluations = ev[0];
                } else {
                    GeneticOptimizer ga = new GeneticOptimizer(exec, model, alphabet, rng, cfg);
                    suite = ga.run(deadline);
                    evaluations = ga.stats.evaluations;
                    generations = ga.stats.generations;
                }
                model.freeze();
                searchCovered = coveredBy(suite, exec, model).size();
                if (cfg.reduce) {
                    Reducer reducer = new Reducer(exec, model);
                    suite = reducer.reduce(suite);
                    red = reducer.stats;
                }
            }
            long tSearch = System.currentTimeMillis();

            Set<String> covered = new LinkedHashSet<>();
            int events = 0, redundant = 0, valid = 0;
            for (List<Event> s : suite) {
                SequenceExecutor.Trace t = exec.execute(s);
                if (!t.valid) continue;
                valid++;
                events += s.size() - 1;
                redundant += Reducer.redundantStates(t);
                covered.addAll(model.targetsOf(t));
            }
            String modeName = cfg.mode + (!ssp && !cfg.reduce ? "-noreduce" : "");
            String header = "Class " + alphabet.className + ", mode " + modeName
                + ", seed " + cfg.seed + ". " + valid + " tests, " + covered.size() + "/" + model.targets().size()
                + " sensitivity targets over " + model.partitions() + " partitions.";
            Path file = new JUnitWriter(alphabet, exec, cfg.junit).write(suite, Paths.get(cfg.outDir), cfg.testSuffix, header);
            Path modelPath = cfg.modelFile != null ? Paths.get(cfg.modelFile)
                : file.resolveSibling(alphabet.simpleName + cfg.testSuffix.replace("_Test", "") + "_model.json");
            if (modelPath.getParent() != null) Files.createDirectories(modelPath.getParent());
            Files.write(modelPath, model.toJson(exec, alphabet, covered).getBytes(StandardCharsets.UTF_8));

            r.put("tool", "enSSP-J " + VERSION);
            r.put("class", alphabet.className);
            r.put("mode", modeName);
            r.put("seed", cfg.seed);
            r.put("modelSeed", cfg.modelSeed);
            r.put("budgetSeconds", cfg.budgetSeconds);
            r.put("objectArgs", cfg.objectArgs);
            r.put("orderAware", cfg.orderAware);
            r.put("bound", cfg.bound);
            r.put("junit", cfg.junit);
            r.put("accessPrograms", alphabet.accessPrograms);
            r.put("constructorEvents", alphabet.constructors.size());
            r.put("events", alphabet.events.size());
            r.put("observers", alphabet.observers.size());
            r.put("systemIds", exec.stateCount());
            r.put("probedStates", model.probedStates());
            r.put("maxStates", cfg.maxStates);
            r.put("stateLimitReached", model.stateLimitReached());
            r.put("unprobedStates", model.unprobedStates(exec));
            r.put("partitions", model.partitions());
            r.put("sensitivityClasses", model.sensitivityClasses());
            r.put("targetsAfterExploration", targetsAfterExploration);
            r.put("targets", model.targets().size());
            r.put("targetsCoveredBySearch", ssp ? covered.size() : searchCovered);
            r.put("targetsCovered", covered.size());
            r.put("tests", valid);
            r.put("eventsInSuite", events);
            r.put("meanLength", valid == 0 ? 0 : Math.round(100.0 * events / valid) / 100.0);
            r.put("redundantStateVisits", redundant);
            r.put("evaluations", evaluations);
            r.put("generations", generations);
            if (red != null) {
                r.put("reductionSequencesBefore", red.sequencesBefore);
                r.put("reductionEventsBefore", red.eventsBefore);
                r.put("reductionRedundantBefore", red.redundantStatesBefore);
                r.put("reductionLoopsRemoved", red.loopsRemoved);
            }
            r.put("timeouts", exec.timeouts());
            r.put("workerExits", exec.workerExits());
            r.put("explorationMillis", tExplore - t0);
            r.put("searchMillis", tSearch - tExplore);
            r.put("totalMillis", System.currentTimeMillis() - t0);
            r.put("executions", exec.executions());
            r.put("testFile", file.toString());
            r.put("modelFile", modelPath.toString());
        }
        if (cfg.reportFile != null) {
            Path p = Paths.get(cfg.reportFile);
            if (p.getParent() != null) Files.createDirectories(p.getParent());
            Files.write(p, toJson(r).getBytes(StandardCharsets.UTF_8));
        }
        return r;
    }

    private static Set<String> coveredBy(List<List<Event>> suite, SequenceExecutor exec, SensitivityModel model) {
        Set<String> c = new LinkedHashSet<>();
        for (List<Event> s : suite) c.addAll(model.targetsOf(exec.execute(s)));
        return c;
    }

    static String toJson(Map<String, Object> m) {
        StringBuilder b = new StringBuilder("{\n");
        int i = 0;
        for (Map.Entry<String, Object> e : m.entrySet()) {
            b.append("  \"").append(e.getKey()).append("\": ");
            Object v = e.getValue();
            if (v instanceof Number || v instanceof Boolean) b.append(v);
            else b.append(ArgumentPool.stringLiteral(String.valueOf(v)));
            b.append(++i < m.size() ? ",\n" : "\n");
        }
        return b.append("}").toString();
    }
}
