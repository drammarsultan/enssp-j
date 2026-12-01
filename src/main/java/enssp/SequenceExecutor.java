package enssp;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

/**
 * Executes event sequences on fresh instances of the module under test and records, for every
 * event, its abstract response and the system IDs of the data states before and after it.
 *
 * <p>The class under test never runs in this process. Sequences are executed by a {@link Worker}
 * JVM started in a scratch working directory; if a sequence does not finish within the time limit,
 * or the worker terminates (for example because the class under test called
 * {@code System.exit}), the worker is killed and restarted, and the sequence is reported as
 * invalid. Side effects outside the scratch directory (files written elsewhere, network access)
 * are not prevented.</p>
 */
public final class SequenceExecutor implements AutoCloseable {

    /** Result of one event within a sequence. */
    public static final class Step {
        public final Event event;
        public final int pre;
        public final int post;
        /** Abstract response: {@code void}, {@code ret:<abstract value>} or {@code ex:<exception>}. */
        public final String response;
        /** Outcome kind: void, value, null, true, false or ex:<exception>. */
        public final String kind;
        /** Regression oracle observed for this call (see {@link Worker#oracle}). */
        public final String oracle;

        Step(Event event, int pre, int post, String response, String kind, String oracle) {
            this.event = event; this.pre = pre; this.post = post;
            this.response = response; this.kind = kind; this.oracle = oracle;
        }

        /**
         * Response class used for sensitivity: the kind of outcome (void, a value, null, true,
         * false, or the exception type) plus whether the data state changed. Concrete returned
         * values are deliberately not part of the class: they are data, not behaviour.
         */
        public String responseClass() { return kind + (pre == post ? "|same" : "|changed"); }
    }

    /** Result of executing a whole sequence. */
    public static final class Trace {
        public final List<Event> sequence;
        public final boolean valid;
        public final int initialState;
        public final List<Step> steps;
        /** Oracles of the observers in the final state, when requested; otherwise empty. */
        public final List<String> observerOracles;
        public final String failure;

        Trace(List<Event> sequence, boolean valid, int initialState, List<Step> steps, List<String> observerOracles, String failure) {
            this.sequence = sequence; this.valid = valid; this.initialState = initialState;
            this.steps = steps; this.observerOracles = observerOracles; this.failure = failure;
        }

        /** System IDs visited: index 0 is the state after construction, index i the state after event i. */
        public int[] stateIds() {
            int[] ids = new int[steps.size() + 1];
            ids[0] = initialState;
            for (int i = 0; i < steps.size(); i++) ids[i + 1] = steps.get(i).post;
            return ids;
        }

        public int finalState() { return steps.isEmpty() ? initialState : steps.get(steps.size() - 1).post; }
    }

    /** How to start the worker. */
    public static final class WorkerSpec {
        public String javaExecutable;
        public String className;
        public String classpath = "";
        public long modelSeed;
        public int maxArgCombos;
        public int maxParams;
        public boolean objectArgs;
        public int bound;
        public boolean orderAware;
        public String heap = "1g";
    }

    private final WorkerSpec spec;
    private final long timeoutMillis;
    private final Map<String, Integer> systemIds = new HashMap<>();
    private final List<String> states = new ArrayList<>();
    private final Path scratch;
    private EventAlphabet alphabet;
    private List<Integer> observerIndex;   // decided once by observer detection; resent after every restart
    private Process process;
    private DataOutputStream toWorker;
    private DataInputStream fromWorker;
    private ExecutorService reader;
    private long executions;
    private long eventsExecuted;
    private int timeouts;
    private int workerExits;

    public SequenceExecutor(WorkerSpec spec, long timeoutMillis) throws IOException {
        this.spec = spec;
        this.timeoutMillis = timeoutMillis;
        this.scratch = Files.createTempDirectory("enssp-worker");
        start();
        detectObservers();
    }

    public EventAlphabet alphabet() { return alphabet; }

    private void start() throws IOException {
        String java = spec.javaExecutable != null ? spec.javaExecutable
            : Paths.get(System.getProperty("java.home"), "bin", "java").toString();
        List<String> cmd = new ArrayList<>();
        cmd.add(java);
        cmd.add("-Xmx" + spec.heap);
        cmd.add("-Xss4m");
        cmd.add("-XX:+UseSerialGC");
        cmd.add("-Djava.awt.headless=true");
        cmd.add("-Djava.io.tmpdir=" + scratch);
        cmd.add("-cp");
        cmd.add(absoluteClasspath(System.getProperty("java.class.path")));
        cmd.add(Worker.class.getName());
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(scratch.toFile())
            .redirectError(ProcessBuilder.Redirect.DISCARD);
        process = pb.start();
        toWorker = new DataOutputStream(new BufferedOutputStream(process.getOutputStream()));
        fromWorker = new DataInputStream(new BufferedInputStream(process.getInputStream()));
        reader = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "enssp-worker-reader");
            t.setDaemon(true);
            return t;
        });
        Protocol.writeString(toWorker, spec.className);
        Protocol.writeString(toWorker, absoluteClasspath(spec.classpath));
        toWorker.writeLong(spec.modelSeed);
        toWorker.writeInt(spec.maxArgCombos);
        toWorker.writeInt(spec.maxParams);
        toWorker.writeBoolean(spec.objectArgs);
        toWorker.writeInt(spec.bound);
        toWorker.writeBoolean(spec.orderAware);
        toWorker.flush();
        EventAlphabet a;
        try {
            a = readAlphabet();
        } catch (IOException e) {
            int code = waitForExit();
            kill();
            throw new IllegalStateException("the worker process terminated while loading " + spec.className
                + (code == Integer.MIN_VALUE ? "" : " (exit code " + code + ")")
                + "; the class or its static initialiser may call System.exit or fail to load");
        }
        if (alphabet == null) {
            alphabet = a;
        } else if (!alphabet.fingerprint().equals(a.fingerprint())) {
            kill();
            throw new IllegalStateException("a restarted worker built a different event alphabet; the class under test is not deterministic enough to restart");
        }
        if (observerIndex != null) {
            toWorker.writeInt(Protocol.SET_OBSERVERS);
            toWorker.writeInt(observerIndex.size());
            for (int i : observerIndex) toWorker.writeInt(i);
            toWorker.flush();
        }
    }

    /**
     * A zero-argument, non-void access program is a pure observer if, over a sample of states
     * reached by random sequences, calling it never changes the deep structure of the object.
     * The sample is drawn with the model seed, not the search seed. Detection runs through the
     * worker, so a call that terminates the JVM only loses that sample.
     */
    private void detectObservers() {
        List<Event> candidates = new ArrayList<>();
        for (Event e : alphabet.events) if (e.observerCandidate()) candidates.add(e);
        java.util.Set<Integer> impure = new java.util.HashSet<>();
        java.util.Random rng = new java.util.Random(spec.modelSeed ^ 0x0B5E7E5L);
        for (int sample = 0; sample < 40 && impure.size() < candidates.size(); sample++) {
            int ctor = rng.nextInt(alphabet.constructors.size());
            int[] seq = new int[rng.nextInt(8)];
            for (int i = 0; i < seq.length; i++) seq[i] = rng.nextInt(alphabet.events.size());
            List<Integer> open = new ArrayList<>();
            for (Event c : candidates) if (!impure.contains(c.index())) open.add(c.index());
            int[] reply = exchange(out -> {
                out.writeInt(Protocol.PURITY);
                out.writeInt(ctor);
                out.writeInt(seq.length);
                for (int i : seq) out.writeInt(i);
                out.writeInt(open.size());
                for (int i : open) out.writeInt(i);
            }, in -> {
                int n = in.readInt();
                if (n < 0) return new int[0];
                int[] r = new int[n];
                for (int i = 0; i < n; i++) r[i] = in.readInt();
                return r;
            });
            if (reply != null) for (int i : reply) impure.add(i);
        }
        List<Event> observers = new ArrayList<>();
        observerIndex = new ArrayList<>();
        for (Event c : candidates) {
            if (!impure.contains(c.index())) {
                observers.add(c);
                observerIndex.add(c.index());
            }
        }
        alphabet = alphabet.withObservers(observers);
        try {
            toWorker.writeInt(Protocol.SET_OBSERVERS);
            toWorker.writeInt(observerIndex.size());
            for (int i : observerIndex) toWorker.writeInt(i);
            toWorker.flush();
        } catch (IOException e) {
            workerExits++;
            restart();
        }
    }

    private interface Writer { void write(DataOutputStream out) throws IOException; }

    private interface Reader<T> { T read(DataInputStream in) throws IOException; }

    /** One request and its reply, with the time limit; null if the worker timed out or terminated (it is restarted). */
    private <T> T exchange(Writer w, Reader<T> r) {
        try {
            w.write(toWorker);
            toWorker.flush();
        } catch (IOException e) {
            workerExits++;
            restart();
            return null;
        }
        DataInputStream in = fromWorker;
        Future<T> f = reader.submit(() -> r.read(in));
        try {
            return f.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException te) {
            timeouts++;
            restart();
        } catch (ExecutionException ee) {
            workerExits++;
            restart();
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            restart();
        }
        return null;
    }

    private EventAlphabet readAlphabet() throws IOException {
        DataInputStream in = fromWorker;
        if (!in.readBoolean()) {
            String msg = Protocol.readString(in);
            kill();
            throw new IllegalArgumentException(msg);
        }
        String name = Protocol.readString(in);
        String canonical = Protocol.readString(in);
        String pkg = Protocol.readString(in);
        String simple = Protocol.readString(in);
        int accessPrograms = in.readInt();
        List<Event> ctors = new ArrayList<>();
        for (int i = 0, n = in.readInt(); i < n; i++) ctors.add(Protocol.readEvent(in, i));
        List<Event> events = new ArrayList<>();
        for (int i = 0, n = in.readInt(); i < n; i++) events.add(Protocol.readEvent(in, i));
        return new EventAlphabet(name, canonical, pkg, simple, accessPrograms,
            Collections.unmodifiableList(ctors), Collections.unmodifiableList(events), Collections.emptyList());
    }

    private int waitForExit() {
        try {
            if (process.waitFor(2, TimeUnit.SECONDS)) return process.exitValue();
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
        return Integer.MIN_VALUE;
    }

    private void kill() {
        if (reader != null) reader.shutdownNow();
        if (process != null) {
            process.destroyForcibly();
            try { process.waitFor(5, TimeUnit.SECONDS); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
        }
    }

    private void restart() {
        kill();
        try {
            start();
        } catch (IOException e) {
            throw new IllegalStateException("could not restart the worker process: " + e.getMessage(), e);
        }
    }

    static String absoluteClasspath(String cp) {
        List<String> out = new ArrayList<>();
        for (String p : cp.split(File.pathSeparator)) if (!p.isEmpty()) out.add(new File(p).getAbsolutePath());
        return String.join(File.pathSeparator, out);
    }

    /** Unique system ID of an abstract state (enSSP's integer encoding of state-variable combinations). */
    public synchronized int systemId(String abstractState) {
        Integer id = systemIds.get(abstractState);
        if (id == null) {
            id = states.size();
            systemIds.put(abstractState, id);
            states.add(abstractState);
        }
        return id;
    }

    /** The abstract state that a system ID encodes. */
    public synchronized String describe(int systemId) { return states.get(systemId); }

    public synchronized int stateCount() { return states.size(); }

    public long executions() { return executions; }

    public long eventsExecuted() { return eventsExecuted; }

    /** Sequences abandoned because they exceeded the time limit. */
    public int timeouts() { return timeouts; }

    /** Sequences during which the worker process terminated (e.g. System.exit or a fatal error). */
    public int workerExits() { return workerExits; }

    public Trace execute(List<Event> seq) { return execute(seq, false); }

    /** Executes a sequence; with {@code observers}, also returns the observers' oracles in the final state. */
    public Trace execute(List<Event> seq, boolean observers) {
        if (seq.isEmpty() || !seq.get(0).isConstructor()) throw new IllegalArgumentException("sequence must start with a constructor");
        executions++;
        eventsExecuted += seq.size();
        int before = timeouts;
        Trace t = exchange(out -> {
            out.writeInt(Protocol.EXEC);
            out.writeInt(seq.get(0).index());
            out.writeInt(seq.size() - 1);
            for (int i = 1; i < seq.size(); i++) out.writeInt(seq.get(i).index());
            out.writeBoolean(observers);
        }, in -> readTrace(in, seq));
        if (t == null) return invalid(seq, timeouts > before ? "timeout" : "worker-exit");
        if (!t.valid && t.failure.startsWith("fatal:")) {
            workerExits++;
            restart();
        }
        return t;
    }

    private static Trace invalid(List<Event> seq, String why) {
        return new Trace(seq, false, -1, Collections.emptyList(), Collections.emptyList(), why);
    }

    private Trace readTrace(DataInputStream in, List<Event> seq) throws IOException {
        boolean valid = in.readBoolean();
        String failure = Protocol.readString(in);
        boolean constructed = in.readBoolean();
        String initial = constructed ? Protocol.readString(in) : null;
        int n = in.readInt();
        List<String[]> raw = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            raw.add(new String[] {Protocol.readString(in), Protocol.readString(in), Protocol.readString(in), Protocol.readString(in)});
        }
        List<String> obs = new ArrayList<>();
        if (in.readBoolean()) for (int i = 0, m = in.readInt(); i < m; i++) obs.add(Protocol.readString(in));
        if (!constructed) return new Trace(seq, false, -1, Collections.emptyList(), Collections.emptyList(), failure);
        int initialId = systemId(initial);
        List<Step> steps = new ArrayList<>(n);
        int pre = initialId;
        for (int i = 0; i < n; i++) {
            String[] s = raw.get(i);
            int post = systemId(s[0]);
            steps.add(new Step(seq.get(i + 1), pre, post, s[1], s[2], s[3]));
            pre = post;
        }
        return new Trace(seq, valid, initialId, steps, obs, valid ? null : failure);
    }

    @Override
    public void close() {
        try {
            if (process != null && process.isAlive()) {
                toWorker.writeInt(Protocol.QUIT);
                toWorker.flush();
                process.waitFor(2, TimeUnit.SECONDS);
            }
        } catch (IOException | InterruptedException ignored) {
            // killed below
        }
        kill();
        try (Stream<Path> walk = Files.walk(scratch)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException ignored) {
            // best effort
        }
    }
}
