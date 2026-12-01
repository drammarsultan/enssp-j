package enssp;

import static org.junit.Assert.*;

import enssp.fixtures.BoundedStack;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;

public class CoreTest {

    @Test
    public void bucketsAbstractNumbers() {
        assertEquals("<0", StateAbstraction.bucket(-4, 3));
        assertEquals("0", StateAbstraction.bucket(0, 3));
        assertEquals("2", StateAbstraction.bucket(2, 3));
        assertEquals(">=3", StateAbstraction.bucket(3, 3));
        assertEquals(">=3", StateAbstraction.bucket(99, 3));
    }

    @Test
    public void abstractsValuesByKind() {
        assertEquals("null", StateAbstraction.abstractValue(null, 3));
        assertEquals("true", StateAbstraction.abstractValue(true, 3));
        assertEquals("len1", StateAbstraction.abstractValue("a", 3));
        assertEquals("arr2", StateAbstraction.abstractValue(new int[2], 3));
        assertEquals("size>=3", StateAbstraction.abstractValue(Arrays.asList(1, 2, 3, 4), 3));
        assertEquals("obj", StateAbstraction.abstractValue(new Object(), 3));
    }

    @Test
    public void literalsSelectTheDeclaredOverload() {
        assertEquals("(java.lang.Object) 3", ArgumentPool.literal(3, Object.class));
        assertEquals("(-1)", ArgumentPool.literal(-1, int.class));
        assertEquals("(3L)", ArgumentPool.literal(3L, long.class));
        assertEquals("\"a\\\"b\"", ArgumentPool.literal("a\"b", String.class));
        assertEquals("'\\n'", ArgumentPool.rawLiteral('\n'));
    }

    @Test
    public void fingerprintDetectsStructuralChange() {
        BoundedStack s = new BoundedStack();
        long before = StateAbstraction.fingerprint(s);
        s.size();
        assertEquals(before, StateAbstraction.fingerprint(s));
        s.push(1);
        assertNotEquals(before, StateAbstraction.fingerprint(s));
    }

    private static SequenceExecutor executor(String cls) throws Exception {
        SequenceExecutor.WorkerSpec w = new SequenceExecutor.WorkerSpec();
        w.className = cls;
        w.maxArgCombos = 12;
        w.maxParams = 3;
        w.bound = 3;
        return new SequenceExecutor(w, 2000);
    }

    @Test
    public void alphabetFindsAccessProgramsAndObservers() throws Exception {
        try (SequenceExecutor ex = executor("enssp.fixtures.BoundedStack")) {
            EventAlphabet a = ex.alphabet();
            assertEquals(6, a.accessPrograms);      // push, pop, peek, isEmpty, isFull, size
            List<String> obs = a.observers.stream().map(Event::signature).sorted().collect(java.util.stream.Collectors.toList());
            assertEquals(Arrays.asList("isEmpty()", "isFull()", "peek()", "size()"), obs);
            // BoundedStack(int) rejects capacities <= 0; those constructor events are dropped.
            assertTrue(a.constructors.stream().noneMatch(e -> e.key().contains("[-1]") || e.key().contains("[0]")));
        }
    }

    @Test
    public void systemIdsAreStableAndRedundantStatesCounted() throws Exception {
        try (SequenceExecutor ex = executor("enssp.fixtures.BoundedStack")) {
            EventAlphabet a = ex.alphabet();
            Event ctor = a.constructors.stream().filter(e -> e.key().equals("<init>()[]")).findFirst().get();
            Event push1 = a.events.stream().filter(e -> e.key().equals("push(int)[1]")).findFirst().get();
            Event pop = a.events.stream().filter(e -> e.key().equals("pop()[]")).findFirst().get();
            SequenceExecutor.Trace t = ex.execute(Arrays.asList(ctor, push1, pop, push1));
            assertTrue(t.valid);
            int[] ids = t.stateIds();
            assertEquals(ids[0], ids[2]);           // push then pop returns to the empty state
            assertEquals(ids[1], ids[3]);
            assertEquals(2, Reducer.redundantStates(t));
            assertEquals("P|1", t.steps.get(1).oracle);  // pop() returned 1
            SequenceExecutor.Trace t2 = ex.execute(Arrays.asList(ctor, pop));
            assertEquals("ex:IllegalStateException|same", t2.steps.get(0).responseClass());
            assertEquals("X|java.lang.IllegalStateException", t2.steps.get(0).oracle);
        }
    }

    @Test
    public void workerSurvivesExitAndNonTermination() throws Exception {
        try (SequenceExecutor ex = executor("enssp.fixtures.Hazard")) {
            EventAlphabet a = ex.alphabet();
            Event ctor = a.constructors.get(0);
            Event inc = a.events.stream().filter(e -> e.key().equals("inc()[]")).findFirst().get();
            Event shutdown = a.events.stream().filter(e -> e.key().equals("shutdown()[]")).findFirst().get();
            Event spin = a.events.stream().filter(e -> e.key().equals("spin()[]")).findFirst().get();
            int exits0 = ex.workerExits(), timeouts0 = ex.timeouts();  // observer detection may already have hit both
            SequenceExecutor.Trace exit = ex.execute(Arrays.asList(ctor, inc, inc, shutdown));
            assertFalse(exit.valid);
            assertEquals("worker-exit", exit.failure);
            SequenceExecutor.Trace hang = ex.execute(Arrays.asList(ctor, inc, inc, inc, spin));
            assertFalse(hang.valid);
            assertEquals("timeout", hang.failure);
            assertTrue(ex.execute(Arrays.asList(ctor, inc, shutdown, spin)).valid);  // the restarted worker still works
            assertEquals(exits0 + 1, ex.workerExits());
            assertEquals(timeouts0 + 1, ex.timeouts());
        }
    }

    @Test
    public void orderPatternIsTheRankPatternOfTheIterationOrder() {
        java.util.LinkedHashMap<Integer, String> m = new java.util.LinkedHashMap<>();
        m.put(7, "a"); m.put(2, "b"); m.put(4, "c");
        assertEquals("201", StateAbstraction.orderPattern(m));
        assertEquals("012", StateAbstraction.orderPattern(Arrays.asList(-1, 0, 5)));
        assertEquals("-", StateAbstraction.orderPattern(new Object()));
    }
}
