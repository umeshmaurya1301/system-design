# 12 — Learning Roadmap

## What to Study and When

### Phase 1: Must-Know (SDE2 baseline)

Read in this order:
1. `docs/01_overview.md` — understand the problem before the solution
2. `docs/03_how_it_works.md` — the ring algorithm; be able to draw it
3. `docs/04_virtual_nodes.md` — distribution without vnodes is broken
4. `docs/05_code_walkthrough.md` — understand why TreeMap, why ReadWriteLock
5. Run the demos: `./gradlew :consistent-hashing:bootRun`

After phase 1, you can answer: "Explain consistent hashing in 5 minutes."

### Phase 2: Good-to-Know (SDE3 conversations)

5. `docs/06_high_level_design.md` — system architecture, topology propagation
6. `docs/08_failure_handling.md` — node failure and the propagation gap
7. `docs/09_replication.md` — preference list, quorum, hinted handoff
8. `docs/07_distributed_design.md` — Dynamo coordinator pattern, Cassandra tokens

After phase 2, you can answer: "Design Dynamo's routing layer."

### Phase 3: Advanced (Depth questions, senior roles)

9. `docs/10_advanced_topics.md` — bounded load, jump hashing, rendezvous
10. Read the Dynamo paper (see resources below) — the original source
11. `docs/11_interview_guide.md` — practice the structured answer

---

## Must-Know vs Good-to-Know

| Topic | Level | Why |
|-------|-------|-----|
| Ring concept and routing | Must | Asked in every distributed systems interview |
| Virtual nodes | Must | Without this, distribution is broken — shows you know practice |
| Modulo vs consistent hashing comparison | Must | The 1/N vs (N-1)/N remapping numbers |
| TreeMap and why | Must | Shows data structure reasoning |
| Node failure behavior | Must | Interviewers always ask "what if a node dies?" |
| Topology propagation | Good-to-know | SDE3 territory but sets you apart |
| Replication + quorum | Good-to-know | Required for database partitioning questions |
| Hinted handoff | Good-to-know | Dynamo-specific but impressive |
| Bounded load CH | Advanced | Google's extension; rarely asked but shows depth |
| Jump consistent hashing | Advanced | Mostly a trivia/depth question |
| Rendezvous hashing | Advanced | Alternatives comparison; sometimes asked |

---

## Primary Resources

**Papers (read in this order):**
1. **Amazon Dynamo paper (2007):** "Dynamo: Amazon's Highly Available Key-value Store" (SOSP 2007).
   Sections 4.1–4.3 cover consistent hashing, vnodes, and replication.
   Free: search "Dynamo Amazon SOSP 2007 PDF"

2. **Consistent Hashing original paper (1997):** "Consistent Hashing and Random Trees"
   by Karger et al. The theoretical foundation.
   Free: search "Consistent hashing Karger 1997 PDF"

3. **Jump Consistent Hashing (2014):** "A Fast, Minimal Memory, Consistent Hash Algorithm"
   by Lamping and Veach. Very readable, 4 pages.
   Free: search "Jump Consistent Hash Lamping Veach arxiv"

**Documentation:**
- Cassandra token ring: docs.datastax.com (search "cassandra consistent hashing token ring")
- Redis Cluster specification: redis.io/topics/cluster-spec

---

## Real Open-Source Implementations to Read

| Project | What to read | Why |
|---------|-------------|-----|
| HashRing (infra-hashing) | `HashRing.java`, `ConsistentHashRouter.java` | Our implementation — know every line |
| Jedis cluster | `JedisCluster.java`, `JedisClusterCRC16.java` | Redis slot hashing in Java |
| libmemcached | `continuum.c` | C implementation, close to the theory |
| Guava's `Hashing` | `ConsistentHashFunction.java` | Jump consistent hashing in Java |
| Apache Cassandra | `Murmur3Partitioner.java`, `StorageService.java` | Production token ring |

---

## Practice Problems (After Reading All Docs)

1. **Implement a basic ring from scratch:** `TreeMap<Long, String>`, `ceilingEntry`, wrap-around.
   Time yourself: 20 minutes is SDE2 level. 10 minutes with ReadWriteLock is SDE3.

2. **Implement `getReplicaNodes`:** Return N distinct physical nodes walking clockwise.
   Edge case: what if N > number of physical nodes?

3. **Simulate failure detection:** Add a `markDown(node)` operation that removes the node
   from routing but does NOT remove it from the physical node list (for re-admission).

4. **Add weighted vnodes:** `addNode(node, weight)` where weight controls virtual node count.

5. **Measure distribution:** Run `VirtualNodesDemo` with different vnode counts. Plot
   standard deviation. At what point does adding more vnodes give diminishing returns?

6. **Design question:** "Design the routing layer for a distributed session store that
   handles 1 million QPS, must tolerate 2 simultaneous node failures, and supports
   zero-downtime rolling restarts." Write a 2-page design doc.

---

> **Final Note:** Consistent hashing is a building block, not a complete system.
> The real interview challenge is composing it with replication, failure detection,
> and topology management to build something that actually works in production.
> The ring is the easy part. The distributed systems reasoning around it is the hard part.
