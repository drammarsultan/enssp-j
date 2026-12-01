package enssp.fixtures;

/**
 * Fixture for execution isolation: a counter whose access programs include one that terminates
 * the JVM and one that never returns. enSSP-J must survive both and still produce a suite.
 */
public class Hazard {
    private int n;

    public void inc() { n++; }

    public int get() { return n; }

    /** Terminates the JVM once the counter has reached 2. */
    public void shutdown() {
        if (n >= 2) System.exit(7);
    }

    /** Never returns once the counter is 3 or more. */
    public void spin() {
        while (n >= 3) {
            Thread.onSpinWait();
        }
    }
}
