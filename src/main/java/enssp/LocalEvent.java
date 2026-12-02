package enssp;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;

/**
 * An event in the SSP sense: one invocation of an access program (a public method or
 * constructor of the module under test) with fixed concrete arguments. This reflective form
 * exists only inside the {@link Worker} process, the only place where code of the class under
 * test runs; the controller works with the metadata in {@link Event}.
 */
public final class LocalEvent {

    private final Executable exec;
    private final Object[] args;
    private final String signature;
    private final String key;
    private final Class<?>[] literalTypes;

    public LocalEvent(Executable exec, Object[] args) {
        this(exec, args, exec.getParameterTypes());
    }

    /** {@code literalTypes}: parameter types used to write the arguments as Java literals (see argsText). */
    public LocalEvent(Executable exec, Object[] args, Class<?>[] literalTypes) {
        this.literalTypes = literalTypes.clone();
        this.exec = exec;
        this.args = args.clone();
        this.signature = signatureOf(exec);
        this.key = signature + Arrays.deepToString(args);
        // A public method inherited from a non-public class (e.g. PatriciaTrie.put, declared in the
        // package-private AbstractPatriciaTrie) is callable from Java source but not through reflection
        // unless made accessible; without this every call would end in IllegalAccessException.
        if (!java.lang.reflect.Modifier.isPublic(exec.getDeclaringClass().getModifiers())) {
            try { exec.setAccessible(true); } catch (RuntimeException ignored) { /* module boundary */ }
        }
    }

    static String signatureOf(Executable e) {
        StringBuilder b = new StringBuilder(e instanceof Constructor ? "<init>" : e.getName()).append('(');
        Class<?>[] p = e.getParameterTypes();
        for (int i = 0; i < p.length; i++) {
            if (i > 0) b.append(',');
            b.append(p[i].getSimpleName());
        }
        return b.append(')').toString();
    }

    public boolean isConstructor() { return exec instanceof Constructor; }

    /** Access-program signature, e.g. {@code put(Object,Object)}. */
    public String signature() { return signature; }

    /** Signature plus concrete arguments; unique per event. */
    public String key() { return key; }

    public Class<?> returnType() {
        return exec instanceof Method ? ((Method) exec).getReturnType() : exec.getDeclaringClass();
    }

    public Executable executable() { return exec; }

    /** Invokes the event; checked and unchecked exceptions thrown by the module are rethrown unwrapped. */
    public Object invoke(Object target) throws Throwable {
        Object[] a = args;
        for (Object o : args) {
            if (o instanceof Recipe) {  // object arguments (--object-args): fresh objects for every call
                a = new Object[args.length];
                for (int i = 0; i < args.length; i++) a[i] = Recipe.value(args[i]);
                break;
            }
        }
        try {
            if (exec instanceof Constructor) return ((Constructor<?>) exec).newInstance(a);
            return ((Method) exec).invoke(target, a);
        } catch (InvocationTargetException ite) {
            throw ite.getCause();
        }
    }

    /** Java source for this call on variable {@code receiver} (ignored for constructors). */
    public String javaCall(String receiver) {
        StringBuilder b = new StringBuilder();
        if (exec instanceof Constructor) {
            b.append("new ").append(exec.getDeclaringClass().getCanonicalName());
        } else {
            b.append(receiver).append('.').append(exec.getName());
        }
        return b.append('(').append(argsText()).append(')').toString();
    }

    /** Java source of the argument list, without parentheses. */
    public String argsText() {
        StringBuilder b = new StringBuilder();
        Class<?>[] p = literalTypes;
        for (int i = 0; i < args.length; i++) {
            if (i > 0) b.append(", ");
            b.append(ArgumentPool.literal(args[i], p[i]));
        }
        return b.toString();
    }

    /** Metadata sent to the controller. */
    public Event describe(int index) {
        return new Event(index, isConstructor(), signature, key, exec.getName(),
            exec.getDeclaringClass().getCanonicalName(), argsText());
    }

    @Override
    public String toString() { return key; }
}
