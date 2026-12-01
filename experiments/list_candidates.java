// Lists candidate held-out subjects (rule step 1). Usage: java list_candidates.java commons-collections4-4.4.jar
import java.io.*; import java.lang.reflect.*; import java.net.*; import java.util.*; import java.util.jar.*;
public class list_candidates {
  public static void main(String[] a) throws Exception {
    File jar = new File(a[0]); URLClassLoader cl = new URLClassLoader(new URL[]{jar.toURI().toURL()});
    Set<String> pk = new HashSet<>(Arrays.asList("bag","bidimap","list","map","multiset","queue","set","multimap","trie"));
    try (JarFile jf = new JarFile(jar)) { for (JarEntry e : Collections.list(jf.entries())) {
      String n = e.getName(); if (!n.endsWith(".class") || n.contains("$")) continue;
      String cn = n.replace('/', '.').replace(".class", ""); String[] p = cn.split("\\.");
      if (p.length != 6 || !pk.contains(p[4])) continue;
      Class<?> c = Class.forName(cn, false, cl); int m = c.getModifiers();
      if (!Modifier.isPublic(m) || Modifier.isAbstract(m) || c.isInterface()) continue;
      try { Constructor<?> k = c.getConstructor(); System.out.println(cn); } catch (NoSuchMethodException x) {}
    }}
  }
}
