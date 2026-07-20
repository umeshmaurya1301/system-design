# 02 — Requirements

## How to Open This Problem in an Interview

The interviewer says: "Design a consistent hashing system" or "Design the routing layer
for a distributed cache."

Do NOT immediately start drawing a ring. Ask questions first. Interviewers are testing
whether you know what matters before coding — that's the SDE2/SDE3 baseline.

---

## Clarifying Questions to Ask

```
"Before I design, I want to clarify a few things..."
```

**Scale:**
- How many nodes in the cluster? (10? 1,000?)
- How many keys total? (millions? billions?)
- What's the read/write ratio? (mostly reads = caching scenario)

**Operations:**
- Is node addition/removal frequent or rare? (affects how much we optimize add/remove)
- Do we need support for weighted nodes? (some servers have more capacity)
- Do we need replication? If yes, what replication factor?

**Consistency after topology change:**
- Is it acceptable for a key to miss once when a node joins?
- Or do we need zero-downtime migration with data pre-transfer?

**Hash function constraints:**
- Any preference for hash function? (MD5 is fine for distribution, SHA-256 for auditable)
- Are there adversarial keys? (an attacker crafting keys that all land on one node)

---

## Functional Requirements

State these upfront. The interviewer may add/remove some.

1. **Route(key) → node:** Given a key, return the node responsible for it.
2. **AddNode(node):** Add a node to the ring. Keys in its new segment migrate to it.
3. **RemoveNode(node):** Remove a node. Its keys migrate to the next clockwise node.
4. **GetReplicaNodes(key, N):** Return N distinct nodes for replication.
5. **Consistent routing:** Same key always returns the same node in a stable cluster.

---

## Non-Functional Requirements

| Requirement | Target | Why it matters |
|-------------|--------|----------------|
| getNode latency | < 1 ms | On the critical path of every request |
| addNode / removeNode | < 10 ms | Maintenance operation, not latency-critical |
| Thread safety | Required | Multiple threads route keys concurrently |
| Minimal remapping | ~1/N keys | The whole point of consistent hashing |
| Even distribution | Within 10% stddev | Prevents hot nodes |
| Memory | O(N × V) | N nodes × V virtual nodes; must fit in process memory |

---

## Assumptions to State Upfront

These are reasonable defaults. State them explicitly so the interviewer can correct them.

```
"I'll assume:
  - Nodes are identified by string IDs (e.g., 'server1:6379')
  - 150 virtual nodes per physical node (standard default)
  - MD5 as the hash function (good distribution, not security-critical)
  - The cluster has up to 1,000 physical nodes
  - Routing is in-process (the router runs in the same JVM as the client)
  - We do NOT need to persist the ring to disk — it's rebuilt on startup
  - Replication factor is configurable, default 3"
```

---

## What NOT to Assume

- **Don't assume nodes are homogeneous.** Real clusters mix large and small servers.
  The solution: weighted virtual nodes (assign more vnodes to larger servers).
- **Don't assume the ring is static.** Nodes fail and are added during normal operation.
- **Don't assume keys are uniformly distributed.** "Hot keys" (viral products, trending users)
  will concentrate load regardless of consistent hashing. (See docs/08_failure_handling.md.)

---

> **Interview Tip:** The act of asking requirements shows SDE3 thinking. An SDE2 often
> starts coding immediately and gets surprised by "what if a node has twice the capacity?"
> later. An SDE3 surfaces that upfront and designs for it from the start.
>
> A strong move: after listing requirements, say "The most important non-functional
> requirement here is even key distribution, because if one node gets 40% of traffic
> while others get 15%, the 40% node becomes a bottleneck that consistent hashing doesn't
> solve." That shows you understand the limits of the pattern.
