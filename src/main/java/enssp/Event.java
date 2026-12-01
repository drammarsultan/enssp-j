package enssp;

/**
 * An event in the SSP sense, as the controller sees it: one invocation of an access program (a
 * public method or constructor of the module under test) with fixed concrete arguments. It
 * carries only metadata; the call itself is made by the {@link Worker} process, which holds the
 * reflective {@link LocalEvent} with the same index.
 */
public final class Event {

    private final int index;
    private final boolean constructor;
    private final String signature;
    private final String key;
    private final String name;
    private final String declaringClass;
    private final String argsText;
    private boolean observerCandidate;

    public Event(int index, boolean constructor, String signature, String key, String name,
                 String declaringClass, String argsText) {
        this.index = index;
        this.constructor = constructor;
        this.signature = signature;
        this.key = key;
        this.name = name;
        this.declaringClass = declaringClass;
        this.argsText = argsText;
    }

    /** Position in the worker's constructor list (constructors) or event list (methods). */
    public int index() { return index; }

    public boolean isConstructor() { return constructor; }

    /** Access-program signature, e.g. {@code put(Object,Object)}. */
    public String signature() { return signature; }

    /** Signature plus concrete arguments; unique per event. */
    public String key() { return key; }

    /** Java source for this call on variable {@code receiver} (ignored for constructors). */
    public String javaCall(String receiver) {
        return (constructor ? "new " + declaringClass : receiver + "." + name) + "(" + argsText + ")";
    }

    String name() { return name; }

    String declaringClass() { return declaringClass; }

    String argsText() { return argsText; }

    /** Zero-argument, non-void method: may turn out to be a pure observer. */
    boolean observerCandidate() { return observerCandidate; }

    Event observerCandidate(boolean c) { this.observerCandidate = c; return this; }

    @Override
    public String toString() { return key; }
}
