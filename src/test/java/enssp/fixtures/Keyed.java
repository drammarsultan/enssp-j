package enssp.fixtures;

import java.util.HashMap;
import java.util.Map;

/** Fixture: a public class whose access programs are declared in a package-private generic superclass. */
public class Keyed<V> extends AbstractKeyed<String, V> {
}

abstract class AbstractKeyed<K, V> {
    private final Map<K, V> map = new HashMap<>();

    public V put(K key, V value) {
        if (!(key instanceof String)) throw new ClassCastException("keys are strings");
        return map.put(key, value);
    }

    public int size() { return map.size(); }
}
