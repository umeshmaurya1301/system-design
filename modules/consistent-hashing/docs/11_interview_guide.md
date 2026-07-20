# 11 — Interview Guide

## The Problem Statement You'll Hear

- "Design a distributed cache system."
- "How would you shard a database across 50 servers?"
- "Design the load balancing layer for a stateless service."
- "How does Cassandra decide which node stores a given row?"

Consistent hashing is the answer to the routing/partitioning sub-problem in all of these.

---

## Step-by-Step Interview Approach

### Step 1: Clarify Requirements (2–3 minutes)
Don't skip this. See docs/02_requirements.md for the questions.

Key things to nail down:
- How many nodes? (affects whether distribution variance matters)
- How often do nodes change? (affects whether we optimize add/remove)
- Replication needed? (changes the design significantly)
- Weighted nodes? (requires weighted vnodes)

### Step 2: State the Problem (1 minute)
```
"The core problem is: given a cluster of N nodes, route each key to the same node
deterministically, and minimize reshuffling when N changes. Modulo hashing solves
the first goal but fails badly at the second — adding one node remaps ~(N-1)/N of
all keys. Consistent hashing solves both."
```

### Step 3: Introduce the Ring (3–4 minutes)

Draw this on the whiteboard:
```
  Ring: 0 to Long.MAX_VALUE (or 2^128 for 128-bit hash)

  Nodes placed by hashing their IDs:
    server1 → position X
    server2 → position Y
    server3 → position Z

  Key routing: hash(key) → walk clockwise → first node you hit.
```

Mention: TreeMap, ceilingEntry, wrap-around.

### Step 4: Show the Math (1 minute)
```
"With N nodes, adding one node claims ~1/N of the ring.
 Only the keys in that segment move. Everything else is stable.
 Compare: modulo remaps (N-1)/N ≈ 100% of keys. Consistent hashing: 1/N."
```

### Step 5: Introduce Virtual Nodes (2 minutes)
```
"Without virtual nodes, distribution depends on where N random hash values fall —
 potentially very skewed. Virtual nodes: each physical node gets V positions on the ring.
 With V=150, distribution converges to 1/N ±10% for most cluster sizes.
 Tradeoff: V × N more TreeMap entries, but that's trivially small memory."
```

### Step 6: Node Failure and Replication (2–3 minutes)
```
"The ring doesn't detect failures — that's service discovery's job.
 On failure, the failed node is removed from the ring; its keys migrate to the successor.
 With replication (N=3), data is already on the successor — no cold misses.
 Preference list = first N distinct physical nodes clockwise from the key's position."
```

### Step 7: Operational Concerns (1–2 minutes)
```
"All app servers must have the same ring state. Topology changes are broadcast via
 service discovery (ZooKeeper/etcd). There's a brief propagation window where
 different instances route the same key differently — acceptable for caches,
 requires coordination for databases."
```

---

## Common Mistakes Candidates Make

**1. Starting with implementation before requirements.**
The interviewer is testing judgment. Show that you know requirements shape the design.

**2. Forgetting virtual nodes.**
Saying "place each node on the ring" without mentioning virtual nodes shows a textbook
answer, not practical knowledge. Every real system uses vnodes.

**3. Confusing virtual nodes with data replicas.**
Virtual nodes are ring positions. Replicas are data copies. They are independent concepts.

**4. Not explaining the TreeMap choice.**
"I'll use a sorted data structure" is weak. "I need ceilingEntry for O(log N) clockwise
lookup — that's a TreeMap" is strong.

**5. Ignoring topology propagation.**
"Just update the ring" skips the hardest operational problem. How do all N app servers
update simultaneously? What happens during the gap?

**6. Claiming consistent hashing solves hot spots.**
It doesn't. If "user:justin_bieber" gets 10M QPS, it goes to one node regardless of how
beautiful your ring is. Say this before the interviewer asks.

---

## Questions the Interviewer Will Ask (and Strong Answers)

**Q: "What happens when a node goes down?"**
> "The failed node is removed from the ring via service discovery. Its keys route to
> its clockwise successor. With replication factor 3, those keys are already on the
> successor as a replica — so reads continue without misses. Without replication, there's
> a cold-miss period while the successor's cache warms from the database."

**Q: "How do you handle skewed distribution?"**
> "Virtual nodes. Each physical node has V positions on the ring instead of one. With
> V=150, distribution converges to 1/N ±10% by the law of large numbers. For weighted
> nodes, assign V proportional to node capacity."

**Q: "How is this different from sharding?"**
> "Sharding divides data into fixed partitions. Resharding requires full data migration.
> Consistent hashing is dynamic — adding a node claims 1/N of the ring with minimal
> migration. Most production systems use both: shards are routed to nodes via consistent hashing."

**Q: "What hash function would you use?"**
> "MD5 or MurmurHash3. Both give good distribution. MurmurHash is faster and designed
> for general use (not cryptographic). I wouldn't use SHA-256 for ring placement — overkill
> for non-security-sensitive distribution, and slower than needed."

**Q: "How do you prevent a stampede when a node comes back online?"**
> "Hinted handoff (Dynamo's approach): while the node is down, writes for it go to the
> next available node with a hint. When the node rejoins, the hint node delivers the
> buffered writes. The node re-enters service warm, not cold."

---

## SDE2 vs SDE3 Thinking

| SDE2 | SDE3 |
|------|------|
| Describes the ring and routing | Also explains WHY TreeMap, WHY virtual nodes |
| Says "add node to ring" | Explains topology propagation lag and its consequences |
| Knows about replication | Can explain preference list, quorum, sloppy quorum |
| "Consistent hashing is used in Dynamo" | Explains coordinator pattern, hinted handoff |
| Describes hot spot as a problem | Proposes L1 cache, key splitting, read replicas |
| Knows MD5 works | Explains when to use Murmur3, bounded load, jump hashing |

---

## Checklist Before You Finish

- [ ] Clarified scale, failure tolerance, replication requirements
- [ ] Explained the ring and clockwise routing with a diagram
- [ ] Explained the modulo vs consistent hashing comparison with numbers
- [ ] Mentioned virtual nodes and the distribution tradeoff
- [ ] Addressed node failure: detection, propagation, data recovery
- [ ] Mentioned replication if applicable (databases, not pure caching)
- [ ] Addressed hot spots (either proactively or in response to the question)
- [ ] Mentioned the topology propagation problem across app servers
- [ ] Stated what consistent hashing does NOT solve (hot keys, adversarial keys)
