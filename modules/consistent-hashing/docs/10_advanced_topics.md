# 10 — Advanced Topics

## Bounded Load Consistent Hashing (Google, 2017)

**Problem:** Consistent hashing distributes keys uniformly, but with virtual nodes there
is still variance. A single node might handle 30% more keys than average due to hash
placement. In a tightly capacity-planned system, this variance causes overload.

**Google's solution:** Add a load bound. Route a key to the first clockwise node that
is below its load threshold (average load × ε, where ε is a slack factor, e.g., 1.25).

```
  Algorithm:
  1. Compute key's clockwise successor as normal.
  2. If that node is above threshold (load > average * ε): skip it.
  3. Try the next clockwise node. Repeat.
  4. Route to the first node below threshold.
```

**Trade-off:** Bounded load slightly violates the "same key always goes to the same node"
guarantee. Under high load, a key can temporarily route to a different node. This is
acceptable for stateless routing (request distribution) but not for data storage.

**Where it's used:** Google's Maglev load balancer, consistent hashing proxy pools for
stateless backends (e.g., rendering workers, computation jobs).

---

## Jump Consistent Hashing (Google, 2014)

Standard consistent hashing uses a ring + TreeMap. Jump consistent hashing is an
entirely different algorithm that achieves the same minimal-remapping property with
O(ln N) time and O(1) memory.

```java
// The entire algorithm in ~10 lines:
long jumpHash(long key, int numBuckets) {
    long b = -1, j = 0;
    while (j < numBuckets) {
        b = j;
        key = key * 2862933555777941757L + 1;
        j = (long) ((b + 1) * ((1L << 31) / ((double)((key >> 33) + 1))));
    }
    return b;
}
```

**Properties:**
- O(1) memory (no TreeMap, no virtual nodes)
- O(ln N) computation per lookup
- Nodes are integers 0..N-1 (not arbitrary strings)
- Nodes can ONLY be added or removed from the END of the range (no removal from the middle)

**Limitation:** Because nodes must be added/removed from the end, jump hashing doesn't
support arbitrary node membership changes. Node 5 leaving a 10-node cluster doesn't work;
you can only shrink from 10 to 9 by removing the last node.

**When to use:** Batch jobs, analytics sharding where you control the node numbering and
the cluster grows/shrinks at the ends. NOT for cache clusters where any node can fail.

---

## Rendezvous Hashing (Highest Random Weight)

Also called HRW hashing. For each key, compute `hash(key + node_id)` for every node and
route to the node with the highest score.

```
  Route "user:1001":
    hash("user:1001" + "server1") = 8,432,991
    hash("user:1001" + "server2") = 2,134,882
    hash("user:1001" + "server3") = 9,871,023  ← highest → route to server3
```

**Properties:**
- O(N) per lookup (must score all nodes)
- O(N) memory for node list
- Minimal remapping on node add/remove (same theoretical property as consistent hashing)
- Simpler to implement — no ring, no TreeMap

**Comparison with consistent hashing:**

| | Consistent Hashing | Rendezvous Hashing |
|--|-------------------|-------------------|
| Lookup time | O(log N) | O(N) |
| Memory | O(N × V) | O(N) |
| Implementation | Complex (ring, vnodes) | Simple (score each node) |
| Node removal | O(V log N) | O(1) |
| Distribution | Configurable via vnodes | Inherently uniform |

**When to use rendezvous:** Small clusters (N < 100) where O(N) lookup is fine, and you
want simplicity. For large clusters, consistent hashing is better.

---

## Consistent Hashing vs Sharding

These are often confused. They are not the same thing.

**Sharding:** Dividing data into fixed partitions (shards) and assigning shards to nodes.
```
  shard_id = hash(key) % NUM_SHARDS  (e.g., 1024 shards)
  node = shard_assignment_table[shard_id]
```
Resharding (changing NUM_SHARDS) is a full data migration. Consistent hashing is used
within a sharded system to route to the right node for a given shard.

**Consistent hashing:** Dynamic routing that minimizes remapping when the node count changes.
It's a routing algorithm, not a partition scheme.

In practice, most production systems use both:
- Cassandra: vnodes are essentially 256 shards per physical node, routed via consistent hashing.
- Redis Cluster: 16,384 fixed slots (sharding) with manual assignment (not purely CH).

---

## When NOT to Use Consistent Hashing

1. **Small clusters (< 5 nodes):** Distribution variance with virtual nodes is still noticeable.
   For 2–3 nodes, manual assignment is simpler and more predictable.

2. **Data locality requirements:** If adjacent keys (e.g., user's messages) must be co-located
   on the same node, consistent hashing routes keys independently. Range-based sharding
   (all user:1000-1999 go to node A) gives better locality.

3. **Frequently changing cluster topology:** If nodes join/leave constantly (e.g., spot instances
   that live for 10 minutes), the constant ring updates and data migrations may outweigh the
   remapping benefit. Stateless routing (round-robin) may be more appropriate.

4. **Strict partition ownership:** If you need to guarantee that exactly one node owns a key
   (for distributed locking, write coordination), consistent hashing's eventual propagation
   of topology changes can create brief windows where two nodes both believe they own a key.

---

> **Interview Tip:** Mentioning bounded load consistent hashing or jump hashing is an
> SDE3 differentiator. You don't need to code it — explaining what problem each solves
> and when you'd choose it over the standard ring is enough.
>
> Most important point to articulate: consistent hashing, jump hashing, and rendezvous
> hashing all solve the same core problem (minimal remapping). They differ in memory,
> lookup time, and the constraints on node membership changes.
