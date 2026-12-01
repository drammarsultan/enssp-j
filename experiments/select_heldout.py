#!/usr/bin/env python3
"""
Selects the held-out subjects (paper, Section 3.2). The rule was fixed before any held-out class
was run:
  1. candidates: public, concrete, top-level classes of Apache Commons Collections 4.4 in the
     container packages bag, bidimap, list, map, multimap, multiset, queue, set and trie that
     have a public no-argument constructor;
  2. exclude the four Commons Collections classes used while developing enSSP-J;
  3. exclude classes whose behaviour depends on wall-clock time or garbage collection
     (PassiveExpiringMap, ReferenceMap, ReferenceIdentityMap), since results would not repeat;
  4. draw 8 of the remaining classes with Python's random.Random(2026).sample.
Step 1 is computed with list_candidates.java against the release jar; its output, 31 classes,
is listed below so the draw can be repeated without Java.
"""
import random

CANDIDATES = """
bag.HashBag bag.TreeBag bidimap.DualHashBidiMap bidimap.DualLinkedHashBidiMap bidimap.DualTreeBidiMap
bidimap.TreeBidiMap list.CursorableLinkedList list.GrowthList list.NodeCachingLinkedList list.TreeList
map.CaseInsensitiveMap map.CompositeMap map.Flat3Map map.HashedMap map.LRUMap map.LinkedMap
map.ListOrderedMap map.MultiKeyMap map.MultiValueMap map.PassiveExpiringMap map.ReferenceIdentityMap
map.ReferenceMap map.SingletonMap map.StaticBucketMap multimap.ArrayListValuedHashMap
multimap.HashSetValuedHashMap multiset.HashMultiSet queue.CircularFifoQueue set.CompositeSet
set.ListOrderedSet trie.PatriciaTrie
""".split()
DEVELOPMENT = {"list.TreeList", "map.Flat3Map", "map.LRUMap", "queue.CircularFifoQueue"}
NONDETERMINISTIC = {"map.PassiveExpiringMap", "map.ReferenceMap", "map.ReferenceIdentityMap"}

pool = sorted(c for c in CANDIDATES if c not in DEVELOPMENT and c not in NONDETERMINISTIC)
for c in sorted(random.Random(2026).sample(pool, 8)):
    print("org.apache.commons.collections4." + c)
