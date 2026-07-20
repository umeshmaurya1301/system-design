# 05 — Code Walkthrough

## What Lives Where

| File | Package | Purpose |
|------|---------|---------|
| `HashFunction.java` | `org.infra.hashing` | Strategy interface: key → long |
| `Md5HashFunction.java` | `org.infra.hashing` | MD5-based implementation |
| `HashRouter.java` | `org.infra.hashing` | Public contract: getNode/addNode/removeNode |
| `VirtualNode.java` | `org.infra.hashing` | One ring position for one physical node |
| `HashRing.java` | `org.infra.hashing` | Core algorithm: TreeMap ring + ReadWriteLock |
| `ConsistentHashRouter.java` | `org.infra.hashing` | Entry point wrapping HashRing |
| `ConsistentHashingApplication.java` | `org.designlab.consistenthashing` | Spring Boot entry point |
| `BasicHashingDemo.java` | `...demo` | Concept walkthrough (no infra-hashing) |
| `ConsistentHashingDemo.java` | `...demo` | Ring walkthrough with real keys |
| `VirtualNodesDemo.java` | `...demo` | Distribution comparison |
| `ModuloHashingProblem.java` | `...comparison` | Quantified modulo failure |
| `ConsistentHashingSolution.java` | `...comparison` | Same scenario, consistent hashing |
| `HashDemoController.java` | `...controller` | REST API for live exploration |

All infra-hashing files are in:
`Infra-Core/modules/infra-hashing/src/main/java/org/infra/hashing/`

---

## HashFunction — The Pluggable Strategy

```java
// HashFunction.java
@FunctionalInterface
public interface HashFunction {
    long hash(String key);
}
```

A `@FunctionalInterface` means any lambda is a valid implementation:
```java
// Using MD5 (default)
HashFunction md5 = new Md5HashFunction();

// Using Java's built-in hashCode (weaker distribution, but works)
HashFunction javaHash = key -> (long) key.hashCode();

// Using a custom function (e.g., for testing with predictable positions)
HashFunction fixed = key -> key.equals("node1") ? 100L : 500L;
```

**Why MD5 and not SHA-256?** Both give good distribution. MD5 is faster and its
cryptographic weaknesses (collision resistance) are irrelevant for ring placement.
The `infra-cryptography` module's `StandardHashingService` returns `byte[]` — it was
not reused here because `HashFunction` needs `long`, not `byte[]`.

---

## VirtualNode — The Ring Entry

```java
// VirtualNode.java
public VirtualNode(T physicalNode, int replicaIndex, HashFunction hashFunction) {
    this.physicalNode = physicalNode;
    this.replicaIndex = replicaIndex;
    this.hashValue = hashFunction.hash(physicalNode.toString() + "#" + replicaIndex);
}
```

Key design decision: the hash key is `node.toString() + "#" + replicaIndex`. This
formula is used identically in both `addNode` and `removeNode`:

```java
// In HashRing.addNode — creates the VirtualNode to get its position:
VirtualNode<T> vNode = new VirtualNode<>(node, i, hashFunction);
ring.put(vNode.getHashValue(), vNode);

// In HashRing.removeNode — re-creates to derive the same hash:
VirtualNode<T> vNode = new VirtualNode<>(node, i, hashFunction);
ring.remove(vNode.getHashValue());
```

This is critical: if the formula differs between add and remove, you create ghost entries
(orphaned vnodes that never get cleaned up, causing routing errors).

---

## HashRing — The Core Algorithm

### Data Structure

```java
// The ring is a sorted map: position → virtual node
private final TreeMap<Long, VirtualNode<T>> ring = new TreeMap<>();
```

`TreeMap` gives:
- O(log N) insertion and removal
- O(log N) `ceilingEntry(hash)` — finds the next node clockwise
- O(1) `firstEntry()` — for the wrap-around case

### Thread Safety Model

```java
private final ReadWriteLock lock = new ReentrantReadWriteLock();

// Multiple concurrent getNode() calls are OK — they share the read lock.
public T getNode(String key) {
    lock.readLock().lock();
    try { /* ... */ }
    finally { lock.readLock().unlock(); }
}

// addNode and removeNode are exclusive — no reads or writes can run concurrently.
public void addNode(T node) {
    lock.writeLock().lock();
    try { /* ... */ }
    finally { lock.writeLock().unlock(); }
}
```

Why `ReadWriteLock` and not `synchronized`? Reads (routing) dominate in production.
`synchronized` would serialize all reads behind writes. `ReadWriteLock` lets N threads
read simultaneously; only writes are exclusive.

### The Routing Logic

```java
public T getNode(String key) {
    long hash = hashFunction.hash(key);

    // ceilingEntry: O(log N), finds first entry with key >= hash.
    Map.Entry<Long, VirtualNode<T>> entry = ring.ceilingEntry(hash);

    if (entry == null) {
        // Key is past the last node on the ring — wrap around.
        entry = ring.firstEntry();
    }
    return entry.getValue().getPhysicalNode();
}
```

### The Replica List Logic

```java
public List<T> getReplicaNodes(String key, int count) {
    LinkedHashSet<T> result = new LinkedHashSet<>();

    // Walk clockwise from key position, collecting distinct physical nodes.
    for (VirtualNode<T> vNode : ring.tailMap(hash, true).values()) {
        result.add(vNode.getPhysicalNode());   // Set deduplicates vnodes of same physical node
        if (result.size() == count) return;
    }

    // Wrap around the ring start if we haven't collected enough nodes.
    for (VirtualNode<T> vNode : ring.headMap(hash, false).values()) {
        result.add(vNode.getPhysicalNode());
        if (result.size() == count) return;
    }
}
```

`LinkedHashSet` preserves insertion order (primary first) while deduplicating.

---

## ConsistentHashRouter — The Public API

```java
// Usage pattern:
ConsistentHashRouter<String> router = new ConsistentHashRouter<>(
    new Md5HashFunction(),
    150,
    List.of("server1:6379", "server2:6379", "server3:6379")
);

router.getNode("user:1001");             // route
router.getReplicaNodes("user:1001", 3); // primary + 2 replicas
router.addNode("server4:6379");         // scale out
router.removeNode("server1:6379");      // decommission
router.getNodes();                      // current physical nodes
router.virtualNodeCount();              // total vnode entries on ring
```

`ConsistentHashRouter` is deliberately NOT annotated `@Component` or `@Service`
because it's generic (`<T>`). Spring can't inject generic types without a concrete
type. Create it in a `@Configuration` class if you need autowiring:

```java
@Bean
public ConsistentHashRouter<String> cacheRouter() {
    return new ConsistentHashRouter<>(new Md5HashFunction(), 150, clusterNodes);
}
```

---

> **Interview Tip:** Walking through this code in an interview is more impressive than
> just describing the algorithm. If asked to code consistent hashing, start with:
> 1. `HashRouter<T>` interface (shows you think in contracts)
> 2. `TreeMap<Long, VirtualNode>` ring structure (shows data structure choice)
> 3. `ceilingEntry` + wrap-around (shows the core operation)
> 4. `ReadWriteLock` (shows production awareness)
>
> You don't need to write all 200 lines. These four points in 10 minutes is SDE3 coding.
