package enssp;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Identifies the access programs of the module under test and instantiates them as events.
 * Also detects pure observers, which become additional state variables.
 */
public final class LocalAlphabet {

    private static final Set<String> EXCLUDED = new HashSet<>(Arrays.asList(
        "equals", "hashCode", "toString", "clone", "finalize", "getClass", "notify", "notifyAll", "wait",
        "iterator", "listIterator", "spliterator", "stream", "parallelStream", "forEach", "toArray"));

    public final List<LocalEvent> constructors;
    public final List<LocalEvent> events;
    public final List<LocalEvent> observers;   // empty when built without observer detection
    public final int accessPrograms;

    private LocalAlphabet(List<LocalEvent> constructors, List<LocalEvent> events, List<LocalEvent> observers, int accessPrograms) {
        this.constructors = constructors;
        this.events = events;
        this.observers = observers;
        this.accessPrograms = accessPrograms;
    }

    public static LocalAlphabet build(Class<?> cut, ArgumentPool pool, int maxArgCombos, Random rng) {
        return build(cut, pool, maxArgCombos, 3, rng);
    }

    /** @param maxParams access programs with more parameters are skipped (3 in 1.0.0) */
    public static LocalAlphabet build(Class<?> cut, ArgumentPool pool, int maxArgCombos, int maxParams, Random rng) {
        return build(cut, pool, maxArgCombos, maxParams, rng, true);
    }

    /**
     * @param detect detect observers here, in this process. The worker passes false: the
     *               controller runs observer detection through it, so that a call that terminates
     *               the JVM during detection costs a restart, not the whole run.
     */
    public static LocalAlphabet build(Class<?> cut, ArgumentPool pool, int maxArgCombos, int maxParams, Random rng, boolean detect) {
        if (cut.isInterface() || Modifier.isAbstract(cut.getModifiers())) {
            throw new IllegalArgumentException(cut.getName() + " is abstract; enSSP-J needs a concrete class");
        }
        List<Constructor<?>> ctors = new ArrayList<>(Arrays.asList(cut.getConstructors()));
        ctors.sort(Comparator.comparing(Constructor::toGenericString));
        List<LocalEvent> ctorEvents = new ArrayList<>();
        for (Constructor<?> c : ctors) {
            if (!supported(cut, c, pool)) continue;
            for (LocalEvent e : instantiate(cut, c, pool, maxArgCombos, rng)) {
                try { e.invoke(null); ctorEvents.add(e); } catch (Throwable ignored) { /* rejects these arguments */ }
            }
        }
        if (ctorEvents.isEmpty()) {
            throw new IllegalArgumentException(cut.getName() + " has no public constructor with supported parameter types");
        }

        List<Method> methods = new ArrayList<>();
        for (Method m : cut.getMethods()) {
            if (Modifier.isStatic(m.getModifiers())) continue;
            if ((m.isBridge() || m.isSynthetic()) && !visibilityBridge(cut, m)) continue;
            if (m.getDeclaringClass() == Object.class || EXCLUDED.contains(m.getName())) continue;
            if (!supported(cut, m, pool) || m.getParameterCount() > maxParams) continue;
            methods.add(m);
        }
        methods.sort(Comparator.comparing(Method::toGenericString));

        List<LocalEvent> events = new ArrayList<>();
        for (Method m : methods) events.addAll(instantiate(cut, m, pool, maxArgCombos, rng));
        if (events.isEmpty()) {
            throw new IllegalArgumentException(cut.getName() + " has no public instance method with supported parameter types");
        }

        List<LocalEvent> observers = detect ? detectObservers(ctorEvents, events, methods, rng) : new ArrayList<>();
        return new LocalAlphabet(ctorEvents, events, observers, methods.size());
    }

    /**
     * javac adds a public bridge to a public class for each public method it inherits from a non-public
     * superclass (e.g. PatriciaTrie.put, declared in the package-private AbstractPatriciaTrie). Such a bridge
     * is the class's own access program and is kept; generic and covariant-return bridges are not.
     */
    static boolean visibilityBridge(Class<?> cut, Method m) {
        if (!m.isBridge() || m.getDeclaringClass() != cut) return false;
        for (Class<?> c = cut.getSuperclass(); c != null; c = c.getSuperclass()) {
            if (Modifier.isPublic(c.getModifiers())) continue;
            try {
                Method s = c.getDeclaredMethod(m.getName(), m.getParameterTypes());
                if (Modifier.isPublic(s.getModifiers()) && !s.isBridge()) return true;
            } catch (NoSuchMethodException ignored) { /* not declared here */ }
        }
        return false;
    }

    private static boolean supported(Class<?> cut, Executable e, ArgumentPool pool) {
        Class<?>[] p = parameterTypes(cut, e);
        java.lang.reflect.Type[] g = genericTypes(cut, e);
        for (int i = 0; i < p.length; i++) if (!pool.supports(p[i], g[i])) return false;
        return true;
    }

    /**
     * Generic parameter types aligned with getParameterTypes(). For a visibility bridge they are taken from the
     * bridged method; a type variable bound by the class under test's superclass chain to a concrete class (for
     * PatriciaTrie, K = String in AbstractPatriciaTrie&lt;String, V&gt;) is replaced by that class.
     */
    static java.lang.reflect.Type[] genericTypes(Class<?> cut, Executable e) {
        Executable src = e;
        if (e instanceof Method && visibilityBridge(cut, (Method) e)) {
            for (Class<?> c = cut.getSuperclass(); c != null && src == e; c = c.getSuperclass()) {
                try { src = c.getDeclaredMethod(e.getName(), e.getParameterTypes()); } catch (NoSuchMethodException ignored) { }
            }
        }
        java.lang.reflect.Type[] g = src.getGenericParameterTypes();
        if (g.length != e.getParameterCount()) return e.getParameterTypes();
        java.lang.reflect.Type[] out = g.clone();
        for (int i = 0; i < out.length; i++) {
            if (out[i] instanceof java.lang.reflect.TypeVariable) {
                java.lang.reflect.Type r = resolve(cut, (java.lang.reflect.TypeVariable<?>) out[i]);
                if (r instanceof Class) out[i] = r;
            }
        }
        return out;
    }

    /** Parameter classes; a type variable resolved to a concrete class (see genericTypes) replaces its erasure. */
    static Class<?>[] parameterTypes(Class<?> cut, Executable e) {
        Class<?>[] p = e.getParameterTypes().clone();
        java.lang.reflect.Type[] g = genericTypes(cut, e);
        for (int i = 0; i < p.length; i++) {
            if (g[i] instanceof Class && p[i].isAssignableFrom((Class<?>) g[i])) p[i] = (Class<?>) g[i];
        }
        return p;
    }

    /** Resolves a type variable of a superclass through the generic superclass chain of {@code cut}. */
    private static java.lang.reflect.Type resolve(Class<?> cut, java.lang.reflect.TypeVariable<?> v) {
        java.util.Map<java.lang.reflect.TypeVariable<?>, java.lang.reflect.Type> map = new java.util.HashMap<>();
        for (Class<?> c = cut; c != null && c.getSuperclass() != null; c = c.getSuperclass()) {
            java.lang.reflect.Type gs = c.getGenericSuperclass();
            if (!(gs instanceof java.lang.reflect.ParameterizedType)) continue;
            java.lang.reflect.Type[] args = ((java.lang.reflect.ParameterizedType) gs).getActualTypeArguments();
            java.lang.reflect.TypeVariable<?>[] vars = c.getSuperclass().getTypeParameters();
            for (int i = 0; i < vars.length && i < args.length; i++) map.put(vars[i], args[i]);
        }
        java.lang.reflect.Type t = v;
        for (int guard = 0; t instanceof java.lang.reflect.TypeVariable && map.containsKey(t) && guard < 32; guard++) t = map.get(t);
        return t;
    }

    /** All argument combinations, or a seeded random sample of {@code max} of them. */
    private static List<LocalEvent> instantiate(Class<?> cut, Executable e, ArgumentPool pool, int max, Random rng) {
        Class<?>[] p = parameterTypes(cut, e);
        java.lang.reflect.Type[] g = genericTypes(cut, e);
        List<List<Object>> domains = new ArrayList<>();
        long total = 1;
        for (int k = 0; k < p.length; k++) {
            List<Object> d = pool.valuesFor(p[k], g[k]);
            domains.add(d);
            total *= d.size();
        }
        List<LocalEvent> out = new ArrayList<>();
        if (total <= max) {
            int[] idx = new int[p.length];
            for (long n = 0; n < total; n++) {
                Object[] args = new Object[p.length];
                for (int i = 0; i < p.length; i++) args[i] = domains.get(i).get(idx[i]);
                out.add(new LocalEvent(e, args, p));
                for (int i = p.length - 1; i >= 0; i--) {
                    if (++idx[i] < domains.get(i).size()) break;
                    idx[i] = 0;
                }
            }
        } else {
            Set<String> seen = new HashSet<>();
            int attempts = 0;
            while (out.size() < max && attempts++ < max * 20) {
                Object[] args = new Object[p.length];
                for (int i = 0; i < p.length; i++) args[i] = domains.get(i).get(rng.nextInt(domains.get(i).size()));
                if (seen.add(Arrays.deepToString(args))) out.add(new LocalEvent(e, args, p));
            }
        }
        return out;
    }

    /** Zero-argument, non-void method events: the candidates for observers. */
    public static boolean observerCandidate(LocalEvent e) {
        java.lang.reflect.Executable x = e.executable();
        return x instanceof Method && x.getParameterCount() == 0 && ((Method) x).getReturnType() != void.class;
    }

    /**
     * In-process observer detection (used only when the alphabet is built outside the worker):
     * a candidate is an observer if, over a sample of randomly reached states, calling it never
     * changes the deep structure of the object.
     */
    private static List<LocalEvent> detectObservers(List<LocalEvent> ctors, List<LocalEvent> events, List<Method> methods, Random rng) {
        List<LocalEvent> candidates = new ArrayList<>();
        for (LocalEvent e : events) {
            Method m = (Method) e.executable();
            if (m.getParameterCount() == 0 && m.getReturnType() != void.class) candidates.add(e);
        }
        Set<LocalEvent> impure = new HashSet<>();
        for (int sample = 0; sample < 40 && impure.size() < candidates.size(); sample++) {
            Object obj;
            try {
                obj = ctors.get(rng.nextInt(ctors.size())).invoke(null);
                int len = rng.nextInt(8);
                for (int i = 0; i < len; i++) {
                    try { events.get(rng.nextInt(events.size())).invoke(obj); } catch (Throwable ignored) { /* exceptional outcome */ }
                }
            } catch (Throwable t) {
                continue;
            }
            for (LocalEvent c : candidates) {
                if (impure.contains(c)) continue;
                long before = StateAbstraction.fingerprint(obj);
                try { c.invoke(obj); } catch (Throwable ignored) { /* exceptional outcome is still observable */ }
                if (StateAbstraction.fingerprint(obj) != before) impure.add(c);
            }
        }
        List<LocalEvent> observers = new ArrayList<>();
        for (LocalEvent c : candidates) if (!impure.contains(c)) observers.add(c);
        return observers;
    }
}
