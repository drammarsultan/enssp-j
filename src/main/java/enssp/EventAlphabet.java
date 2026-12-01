package enssp;

import java.util.List;

/**
 * The event alphabet of the class under test as the controller sees it: constructor events,
 * method events and pure observers. It is built by the {@link Worker}, which is the only process
 * that runs code of the class under test, and transferred as metadata.
 */
public final class EventAlphabet {

    public final String className;
    public final String canonicalName;
    public final String packageName;
    public final String simpleName;
    public final int accessPrograms;
    public final List<Event> constructors;
    public final List<Event> events;
    public final List<Event> observers;

    EventAlphabet withObservers(List<Event> obs) {
        return new EventAlphabet(className, canonicalName, packageName, simpleName, accessPrograms, constructors, events,
            java.util.Collections.unmodifiableList(obs));
    }

    EventAlphabet(String className, String canonicalName, String packageName, String simpleName, int accessPrograms,
                  List<Event> constructors, List<Event> events, List<Event> observers) {
        this.className = className;
        this.canonicalName = canonicalName;
        this.packageName = packageName;
        this.simpleName = simpleName;
        this.accessPrograms = accessPrograms;
        this.constructors = constructors;
        this.events = events;
        this.observers = observers;
    }

    /** Fingerprint used to check that a restarted worker built exactly the same alphabet. */
    String fingerprint() {
        StringBuilder b = new StringBuilder();
        for (Event e : constructors) b.append(e.key()).append('\n');
        for (Event e : events) b.append(e.key()).append('\n');
        return b.toString();
    }
}
