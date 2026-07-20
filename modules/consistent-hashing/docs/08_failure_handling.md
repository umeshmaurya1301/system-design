# 08 — Failure Handling

## Node Failure Detection

The consistent hash ring is a routing mechanism, not a monitoring system. It does not
detect failures. Something external must:
1. Detect that a node is down.
2. Call `router.removeNode(failedNode)`.

**Detection mechanisms:**
- **Health checks:** App servers ping each node every N seconds. Failure threshold triggers removal.
- **Service discovery:** ZooKeeper/etcd/Consul watches node health; pushes deregistration events.
- **Circuit breaker:** After K consecutive failures to a node, mark it down and re-route.

**The propagation race:**
After a failure is detected, there's a window where some app servers have removed the node
and some haven't. During this window, the same key may route to different nodes across
instances. For caches: acceptable (some extra misses). For partitioned databases: requires
careful handling.

---

## What Happens to Data When a Node Goes Down

**Without replication (cache):**
```
  Node2 goes down.
  Keys owned by Node2 now route to Node3 (its clockwise successor).
  Node3 has none of Node2's data → cache misses for all of Node2's keys.
  Those misses hit the database → elevated DB load until Node3's cache warms.
```

The impact is bounded to Node2's segment — ~1/N of total traffic, not all of it.
This is far better than modulo, where any node failure reshuffles everything.

**With replication (N=3):**
```
  Node2 goes down.
  Keys owned by Node2 were already stored on Node3 and Node4 as replicas.
  New primary is Node3. Node4 is now the second replica.
  Zero data loss. Reads and writes continue without interruption.
```

This is why databases using consistent hashing (Dynamo, Cassandra) always combine it
with replication. The ring handles routing; replication handles fault tolerance.

---

## Node Rejoins After Failure

When a failed node comes back:
1. It's readmitted to the ring.
2. ~1/N of keys reroute back to it.
3. If data was written to its successor during the outage, those writes may not be
   on the rejoined node — "hinted handoff" fills this gap (Dynamo's approach).

**Hinted handoff (Dynamo style):**
While Node2 is down, writes intended for Node2 are stored on Node3 with a "hint"
that they belong to Node2. When Node2 rejoins, Node3 delivers the hints. Node2
becomes consistent without a full data transfer.

---

## Hot Spot Problem

Consistent hashing distributes keys evenly across nodes, but it does NOT distribute
load evenly if some keys receive disproportionately more traffic.

```
  Example: A viral tweet generates millions of requests for key "tweet:12345".
  That key maps to a single node — let's call it Node2.
  Node2 gets millions of QPS. Other nodes get baseline traffic.
  Result: Node2 is a hot spot regardless of consistent hashing.
```

**Mitigation strategies:**

1. **Local in-process cache (L1 cache):**
   Before hitting the distributed cache, check an in-process LRU cache.
   Hot keys get absorbed by all app servers locally. Only cold keys hit the ring.

2. **Key splitting:**
   Store a hot key across multiple nodes as `tweet:12345#0`, `tweet:12345#1`, ..., `tweet:12345#9`.
   Route randomly to one of the 10 shards on read. Merge on aggregation.

3. **Read replicas beyond the ring:**
   Detect hot keys via access counting, spin up extra in-memory replicas, route reads
   to any of the replicas for that key. (Cassandra's speculative execution is similar.)

4. **Client-side caching:**
   HTTP ETag / If-None-Match at the client level — hot keys may never even reach the cache tier.

> **Common Mistake:** Thinking consistent hashing solves hot spots. It distributes keys
> uniformly but not traffic uniformly. A key that gets 10M QPS still hits one node.
> The ring routes the key deterministically — that's the problem for hot keys.

---

## Cascading Failure Risk

If Node2 fails and its load transfers to Node3, and Node3 was already at 60% capacity,
Node3 may fail under the combined load — cascading to Node4, and so on.

**Mitigation:**
- Run nodes at <50% capacity to absorb neighbor failure without cascading.
- Use load shedding or backpressure at each node.
- Monitor per-node load alongside ring state — don't add a node if its successor is hot.

---

> **Interview Tip:** Failure handling separates SDE2 from SDE3 answers. An SDE2 says
> "just remove the failed node from the ring." An SDE3 asks:
> 1. Who detects the failure and how fast?
> 2. What's the propagation lag across app servers?
> 3. What happens to in-flight requests during the window?
> 4. How does the node safely rejoin without data inconsistency?
> 5. Is there a cascading failure risk if the neighbor is already loaded?
>
> You don't need perfect answers to all five. Raising them shows you know what
> you don't know — which is the actual SDE3 differentiator.
