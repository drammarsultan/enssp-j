package enssp;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * The worker process: the only place where code of the class under test runs.
 *
 * <p>The controller ({@link SequenceExecutor}) starts it as a separate JVM in a scratch working
 * directory and talks to it over standard input and output ({@link Protocol}). The worker builds
 * the event alphabet, then executes the event sequences it is sent and returns, for every event,
 * the abstract data state after it, the abstract response and the oracle observed. If the class
 * under test calls {@code System.exit}, runs out of memory or never returns, only this process is
 * affected: the controller kills and restarts it and records the sequence as invalid.</p>
 */
public final class Worker {

    private final Class<?> cut;
    private final LocalAlphabet alphabet;
    private final int bound;
    private final boolean orderAware;
    private List<LocalEvent> observers = new ArrayList<>();
    private StateAbstraction abstraction;

    private Worker(Class<?> cut, LocalAlphabet alphabet, int bound, boolean orderAware) {
        this.cut = cut;
        this.alphabet = alphabet;
        this.bound = bound;
        this.orderAware = orderAware;
        this.abstraction = new StateAbstraction(cut, observers, bound, true, orderAware);
    }

    public static void main(String[] argv) throws Exception {
        DataInputStream in = new DataInputStream(new BufferedInputStream(new FileInputStream(FileDescriptor.in)));
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(FileDescriptor.out)));
        // The class under test must not write into, or read from, the protocol channel.
        System.setOut(new PrintStream(OutputStream.nullOutputStream()));
        System.setIn(new ByteArrayInputStream(new byte[0]));

        String className = Protocol.readString(in);
        String classpath = Protocol.readString(in);
        long modelSeed = in.readLong();
        int maxArgCombos = in.readInt();
        int maxParams = in.readInt();
        boolean objectArgs = in.readBoolean();
        int bound = in.readInt();
        boolean orderAware = in.readBoolean();

        Worker w;
        try {
            List<URL> urls = new ArrayList<>();
            for (String p : classpath.split(File.pathSeparator)) if (!p.isEmpty()) urls.add(new File(p).toURI().toURL());
            ClassLoader loader = new URLClassLoader(urls.toArray(new URL[0]), Worker.class.getClassLoader());
            Class<?> cut = Class.forName(className, true, loader);
            Random modelRng = new Random(modelSeed);
            ArgumentPool pool = ArgumentPool.defaults();
            if (objectArgs) pool.enableObjects(new ObjectBuilder(pool, modelSeed));
            LocalAlphabet a = LocalAlphabet.build(cut, pool, maxArgCombos, maxParams, modelRng, false);
            w = new Worker(cut, a, bound, orderAware);
            out.writeBoolean(true);
            Protocol.writeString(out, cut.getName());
            Protocol.writeString(out, cut.getCanonicalName());
            Protocol.writeString(out, cut.getPackage() == null ? "" : cut.getPackage().getName());
            Protocol.writeString(out, cut.getSimpleName());
            out.writeInt(a.accessPrograms);
            out.writeInt(a.constructors.size());
            for (int i = 0; i < a.constructors.size(); i++) Protocol.writeEvent(out, a.constructors.get(i).describe(i));
            out.writeInt(a.events.size());
            for (int i = 0; i < a.events.size(); i++) {
                Protocol.writeEvent(out, a.events.get(i).describe(i).observerCandidate(LocalAlphabet.observerCandidate(a.events.get(i))));
            }
            out.flush();
        } catch (Throwable t) {
            out.writeBoolean(false);
            String msg = t instanceof IllegalArgumentException ? t.getMessage()
                : t instanceof ClassNotFoundException ? "class not found: " + t.getMessage()
                : t.toString();
            Protocol.writeString(out, msg);
            out.flush();
            return;
        }

        while (true) {
            int cmd;
            try { cmd = in.readInt(); } catch (EOFException eof) { return; }
            if (cmd == Protocol.SET_OBSERVERS) {
                List<LocalEvent> obs = new ArrayList<>();
                for (int i = 0, n = in.readInt(); i < n; i++) obs.add(w.alphabet.events.get(in.readInt()));
                w.observers = obs;
                w.abstraction = new StateAbstraction(w.cut, obs, w.bound, true, w.orderAware);
                continue;
            }
            if (cmd == Protocol.PURITY) {
                int ctor = in.readInt();
                int[] idx = new int[in.readInt()];
                for (int i = 0; i < idx.length; i++) idx[i] = in.readInt();
                int[] cand = new int[in.readInt()];
                for (int i = 0; i < cand.length; i++) cand[i] = in.readInt();
                boolean fatal = w.purity(ctor, idx, cand, out);
                out.flush();
                if (fatal) System.exit(3);
                continue;
            }
            if (cmd != Protocol.EXEC) return;
            int ctor = in.readInt();
            int n = in.readInt();
            int[] idx = new int[n];
            for (int i = 0; i < n; i++) idx[i] = in.readInt();
            boolean wantObservers = in.readBoolean();
            boolean fatal = w.execute(ctor, idx, wantObservers, out);
            out.flush();
            if (fatal) {
                // The JVM may be in a bad state (e.g. after OutOfMemoryError); let the controller restart it.
                System.exit(3);
            }
        }
    }

    /**
     * Observer detection, one sample: reaches a state with the given sequence (exceptions are
     * ignored) and reports which candidates changed the deep structure of the object when called.
     * Replies {@code -1} if the constructor failed.
     */
    private boolean purity(int ctorIndex, int[] eventIndex, int[] candidates, DataOutputStream out) throws IOException {
        Object obj;
        try {
            obj = alphabet.constructors.get(ctorIndex).invoke(null);
            for (int i : eventIndex) {
                try { alphabet.events.get(i).invoke(obj); } catch (VirtualMachineError e) { throw e; } catch (Throwable ignored) { /* exceptional outcome */ }
            }
        } catch (VirtualMachineError fatal) {
            out.writeInt(-1);
            return true;
        } catch (Throwable t) {
            out.writeInt(-1);
            return false;
        }
        List<Integer> impure = new ArrayList<>();
        for (int c : candidates) {
            long before = StateAbstraction.fingerprint(obj);
            try {
                alphabet.events.get(c).invoke(obj);
            } catch (VirtualMachineError fatal) {
                out.writeInt(-1);
                return true;
            } catch (Throwable ignored) { /* an exceptional outcome is still observable */ }
            if (StateAbstraction.fingerprint(obj) != before) impure.add(c);
        }
        out.writeInt(impure.size());
        for (int c : impure) out.writeInt(c);
        return false;
    }

    /** Executes one sequence and writes the reply; returns true after a fatal error. */
    private boolean execute(int ctorIndex, int[] eventIndex, boolean wantObservers, DataOutputStream out) throws IOException {
        Object obj;
        try {
            obj = alphabet.constructors.get(ctorIndex).invoke(null);
        } catch (Throwable t) {
            out.writeBoolean(false);
            Protocol.writeString(out, "constructor:" + t);
            out.writeBoolean(false);
            out.writeInt(0);
            out.writeBoolean(false);
            return t instanceof VirtualMachineError;
        }
        List<String[]> steps = new ArrayList<>(eventIndex.length);
        String initial = abstraction.abstractState(obj);
        String failure = null;
        for (int i : eventIndex) {
            LocalEvent e = alphabet.events.get(i);
            Object value = null;
            Throwable thrown = null;
            try {
                value = e.invoke(obj);
            } catch (VirtualMachineError fatal) {
                failure = "fatal:" + fatal.getClass().getSimpleName();
                break;
            } catch (Throwable t) {
                thrown = t;
            }
            Class<?> rt = e.returnType();
            String response = thrown != null ? "ex:" + thrown.getClass().getSimpleName()
                : rt == void.class ? "void" : "ret:" + StateAbstraction.abstractValue(value, bound);
            String kind = thrown != null ? response
                : rt == void.class ? "void"
                : value == null ? "null"
                : value instanceof Boolean ? value.toString() : "value";
            steps.add(new String[] {abstraction.abstractState(obj), response, kind, oracle(rt, value, thrown)});
        }
        out.writeBoolean(failure == null);
        Protocol.writeString(out, failure == null ? "" : failure);
        out.writeBoolean(true);
        Protocol.writeString(out, initial);
        out.writeInt(steps.size());
        for (String[] s : steps) for (String x : s) Protocol.writeString(out, x);
        boolean sendObs = wantObservers && failure == null;
        out.writeBoolean(sendObs);
        if (sendObs) {
            out.writeInt(observers.size());
            for (LocalEvent o : observers) {
                Object v = null;
                Throwable th = null;
                try { v = o.invoke(obj); } catch (Throwable x) { th = x; }
                Protocol.writeString(out, oracle(o.returnType(), v, th));
            }
        }
        return failure != null;
    }

    /**
     * Regression oracle for one observed outcome, rendered later by {@link JUnitWriter}:
     * {@code V} (no assertion: void), {@code T}/{@code F} (boolean), {@code P|lit} (other
     * primitive), {@code D|lit} (floating point, with tolerance), {@code O|lit} (boxed value,
     * string or enum, compared with equals), {@code N} (null), {@code NN} (other object: only
     * non-null is asserted) or {@code X|ExceptionClass}.
     */
    static String oracle(Class<?> rt, Object value, Throwable thrown) {
        if (thrown != null) return "X|" + accessibleName(thrown.getClass());
        if (rt == void.class) return "V";
        if (rt == boolean.class) return (Boolean) value ? "T" : "F";
        if (rt == double.class) return "D|" + ArgumentPool.doubleLiteral((Double) value);
        if (rt == float.class) return "D|" + ArgumentPool.floatLiteral((Float) value);
        if (rt.isPrimitive()) return "P|" + ArgumentPool.rawLiteral(value);
        if (value == null) return "N";
        if (value instanceof String || value instanceof Character || value instanceof Boolean) {
            return "O|" + ArgumentPool.rawLiteral(value);
        }
        if (value instanceof Integer || value instanceof Long || value instanceof Short || value instanceof Byte) {
            return "O|" + value.getClass().getSimpleName() + ".valueOf(" + ArgumentPool.rawLiteral(value) + ")";
        }
        if (value instanceof Enum && Modifier.isPublic(((Enum<?>) value).getDeclaringClass().getModifiers())) {
            return "O|" + ArgumentPool.rawLiteral(value);
        }
        return "NN";
    }

    /** Nearest public, canonically named class in the exception's hierarchy. */
    static String accessibleName(Class<?> c) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            if (Modifier.isPublic(k.getModifiers()) && k.getCanonicalName() != null) return k.getCanonicalName();
        }
        return "Throwable";
    }
}
