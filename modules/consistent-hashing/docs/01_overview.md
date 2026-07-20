# 01 — Overview

## What is Consistent Hashing?

Consistent hashing is a technique for mapping keys to nodes in a way that minimizes
remapping when nodes are added or removed.

The name "consistent" means the routing is consistent across topology changes: when
you add node N+1 to a cluster, only approximately 1/(N+1) of keys need to move. With
plain modulo hashing, adding one node can remap 75–90% of keys.

The core insight: place both keys and nodes on a circular space (a "ring"), and route
each key to the first node clockwise from its position. Adding a node inserts it into
the ring — only the keys between the new node and its predecessor move.

---

## Why Plain Modulo Fails at Scale

Consider a cache cluster. You route requests by `node = hash(key) % N`.

```
Key "user:1001"  →  hash = 4782963  →  4782963 % 3 = 0  →  server0
Key "session:abc" →  hash = 9823441  →  9823441 % 3 = 1  →  server1
```

This works. Now add server3 (N goes from 3 to 4):

```
Key "user:1001"  →  4782963 % 4 = 3  →  server3  ← MOVED
Key "session:abc" → 9823441 % 4 = 1  →  server1  ← same
```

When N=3 → N=4, only `hash % 3 == hash % 4` keys stay. That is exactly 3/LCM(3,4) = 3/12
= 25% of keys. The other 75% are on the wrong server — they all hit the database on the
next request. This is a cache stampede.

**The problem is structural**, not a bug in your code. Modulo is not designed to be
stable across N changes.

> **Common Mistake:** Thinking you can mitigate modulo remapping with a "warm-up period"
> or lazy migration. You can't. The remapping is instant and total. Every in-flight request
> that hits a moved key gets a cache miss.

---

## The Core Idea

Instead of `hash(key) % N`, put keys and nodes on a 2^64 point circle:

```
                    0
           ┌────────┴────────┐
     Long.MIN               Long.MAX
           │                 │
           └────────┬────────┘
                 midpoint

  Nodes placed at hash(node_id) positions:
     server1 → position 1,200,000,000
     server2 → position 4,500,000,000
     server3 → position 8,900,000,000

  Key routed by walking clockwise to the next node:
     "user:1001" → hash = 3,100,000,000 → clockwise → server2 at 4,500,000,000
```

When server4 joins at position 6,200,000,000:
- Keys between 4,500,000,000 and 6,200,000,000 move from server3 → server4.
- All other keys are unaffected.

**Only ~1/N of keys move. The rest stay exactly where they are.**

---

## Real-World Deployments

| System | How it uses consistent hashing |
|--------|-------------------------------|
| Amazon Dynamo | Partition tokens on a ring; each node owns a ring segment |
| Apache Cassandra | Token-based ring; vnodes distribute tokens across nodes |
| Memcached (libmemcached) | Client-side consistent hashing for cache node selection |
| Redis Cluster | 16,384 hash slots mapped to nodes; not pure CH but same spirit |
| Akamai CDN | Edge server selection; pioneered consistent hashing in 1997 |
| Discord | Consistent hashing for voice server assignment |

---

## What Problem Does It Solve?

| Scenario | Modulo hashing | Consistent hashing |
|----------|---------------|-------------------|
| Add 1 node to 9-node cluster | ~90% of keys remap | ~10% of keys remap |
| Remove 1 node from 9-node cluster | ~89% of keys remap | ~11% of keys remap |
| Rolling restart (node down → up) | Every down/up reshuffles | Only that node's keys affected |
| Gradual scale-out | Cascading cache misses on each step | Linear, predictable migration |

The quantitative claim: when going from N to N+1 nodes, consistent hashing moves K/N+1
keys (minimum possible). Modulo hashing has no such guarantee and in practice moves much more.

---

## What It Does NOT Solve

- It doesn't guarantee even distribution of load. Without virtual nodes, one server might
  handle 40% of traffic, another 10%. (See docs/04_virtual_nodes.md.)
- It doesn't handle replication automatically. You need to layer replication on top.
  (See docs/09_replication.md.)
- It doesn't detect node failures. Something external must monitor nodes and call
  removeNode(). (See docs/08_failure_handling.md.)

---

> **Interview Tip:** When asked "design a distributed cache," consistent hashing is the
> answer to "how do you route requests to the right server." Don't just name it — explain
> the ring, explain virtual nodes, and explain what happens on node failure. That's the
> SDE2 → SDE3 gap.
