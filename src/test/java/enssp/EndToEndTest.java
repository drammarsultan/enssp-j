package enssp;

import static org.junit.Assert.*;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.Test;
import org.junit.runner.JUnitCore;
import org.junit.runner.Result;

/** Runs every generation mode end to end on the fixture, compiles the emitted suite and runs it. */
public class EndToEndTest {

    @Test public void enssp() throws Exception { check("enssp", true); }
    @Test public void ensspWithoutReduction() throws Exception { check("enssp", false); }
    @Test public void random() throws Exception { check("random", true); }
    @Test public void ssp() throws Exception { check("ssp", true); }
    @Test public void randomWithoutReduction() throws Exception { check("random", false); }

    private void check(String mode, boolean reduce) throws Exception {
        Path out = Files.createTempDirectory("enssp-e2e");
        Config c = new Config();
        c.className = "enssp.fixtures.BoundedStack";
        c.classpath = "";
        c.outDir = out.toString();
        c.mode = mode;
        c.reduce = reduce;
        c.budgetSeconds = 5;
        c.seed = 7;
        Map<String, Object> r = Main.run(c);

        assertEquals(r.get("targets"), r.get("targetsCovered"));
        assertTrue((Integer) r.get("tests") > 0);
        Path test = Path.of((String) r.get("testFile"));
        assertTrue(Files.exists(test));

        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        String cp = System.getProperty("java.class.path");
        Path classes = Files.createTempDirectory("enssp-e2e-classes");
        int rc = javac.run(null, null, null, "-nowarn", "-cp", cp, "-d", classes.toString(), test.toString());
        assertEquals("generated suite must compile", 0, rc);

        try (URLClassLoader l = new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader())) {
            Class<?> tc = l.loadClass("enssp.fixtures.BoundedStack_ESSP_Test");
            Result res = new JUnitCore().run(tc);
            assertEquals("generated tests must pass on the class they were generated from: " + res.getFailures(), 0, res.getFailureCount());
            assertEquals(r.get("tests"), res.getRunCount());
        }
    }

    @Test
    public void reductionNeverLosesTargetsAndShrinksTheSuite() throws Exception {
        Config c = new Config();
        c.className = "enssp.fixtures.BoundedStack";
        c.outDir = Files.createTempDirectory("enssp-red").toString();
        c.budgetSeconds = 5;
        c.seed = 3;
        Map<String, Object> r = Main.run(c);
        assertEquals(r.get("targets"), r.get("targetsCovered"));
        assertTrue((Integer) r.get("eventsInSuite") <= (Integer) r.get("reductionEventsBefore"));
        assertTrue((Integer) r.get("tests") <= (Integer) r.get("reductionSequencesBefore"));
    }

    @Test
    public void rejectsClassesWithoutUsableConstructors() {
        Config c = new Config();
        c.className = "java.lang.Math";
        c.outDir = new File(System.getProperty("java.io.tmpdir"), "enssp-none").toString();
        try {
            Main.run(c);
            fail("expected IllegalArgumentException");
        } catch (Exception e) {
            assertTrue(e instanceof IllegalArgumentException);
        }
    }

    @Test
    public void writesTheStateModel() throws Exception {
        Config c = new Config();
        c.className = "enssp.fixtures.BoundedStack";
        c.outDir = Files.createTempDirectory("enssp-model").toString();
        c.budgetSeconds = 5;
        Map<String, Object> r = Main.run(c);
        String json = new String(Files.readAllBytes(Path.of((String) r.get("modelFile"))), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(json.contains("\"systemIds\""));
        assertTrue(json.contains("\"abstractState\""));
        assertTrue(json.contains("\"targets\""));
        assertTrue(json.contains("\"covered\": true"));
        assertEquals(Boolean.FALSE, r.get("stateLimitReached"));
    }

    @Test
    public void survivesAClassThatExitsAndHangs() throws Exception {
        Config c = new Config();
        c.className = "enssp.fixtures.Hazard";
        c.outDir = Files.createTempDirectory("enssp-hazard").toString();
        c.budgetSeconds = 8;
        Map<String, Object> r = Main.run(c);
        assertTrue((Integer) r.get("workerExits") > 0);
        assertTrue((Integer) r.get("tests") > 0);
    }

    /** Needs JUNIT5_JAR = junit-platform-console-standalone jar; skipped otherwise. */
    @Test
    public void junit5SuiteCompilesAndPasses() throws Exception {
        String jupiter = System.getenv("JUNIT5_JAR");
        org.junit.Assume.assumeTrue("JUNIT5_JAR not set", jupiter != null);
        Config c = new Config();
        c.className = "enssp.fixtures.BoundedStack";
        c.outDir = Files.createTempDirectory("enssp-j5").toString();
        c.budgetSeconds = 5;
        c.junit = 5;
        Map<String, Object> r = Main.run(c);
        Path test = Path.of((String) r.get("testFile"));
        String cp = System.getProperty("java.class.path") + File.pathSeparator + jupiter;
        Path classes = Files.createTempDirectory("enssp-j5-classes");
        int rc = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-nowarn", "-cp", cp, "-d", classes.toString(), test.toString());
        assertEquals("generated JUnit 5 suite must compile", 0, rc);
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-jar", jupiter,
            "--class-path", cp + File.pathSeparator + classes, "--select-class", "enssp.fixtures.BoundedStack_ESSP_Test",
            "--disable-banner", "--details=summary").redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals("JUnit 5 run failed:\n" + out, 0, p.waitFor());
        assertTrue(out, out.contains(r.get("tests") + " tests successful"));
    }
}
