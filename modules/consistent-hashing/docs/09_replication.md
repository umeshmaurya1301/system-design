# 09 — Replication

## Replication Factor

The replication factor (N) is the number of distinct physical nodes that store a copy
of each key. In production systems this is typically N=3.

- N=1: No replication. Node failure = data loss. Never use in production.
- N=2: Tolerates 1 failure. Usually not enough — simultaneous failures happen.
- N=3: Tolerates 1 failure cleanly; 2 failures with degraded reads. Industry standard.
- N=5: Used in latency-sensitive systems where you always want a replica nearby.

---

## The Preference List

For a key K with replication factor N, the preference list is the ordered set of
the N first distinct physical nodes encountered when walking the ring clockwise from
hash(K).

```
  Ring: ...S1...S2...S3...S4...

  Key K hashes to position P, between S2 and S3.
  First clockwise node: S3 (primary)
  Second: S4 (replica 1)
  Third: S1 (replica 2, wrapping around)

  Preference list: [S3, S4, S1]
```

This is exactly what `HashRing.getReplicaNodes(key, 3)` returns. See
`ConsistentHashRouter.getReplicaNodes()`.

---

## Dynamo-Style Preference List

Amazon Dynamo adds two refinements to the basic preference list:

**1. Skip virtual nodes of the same physical node:**
With 150 vnodes per physical node, the next 150 clockwise positions after S3 might
all belong to S3. The preference list must skip them and find distinct physical nodes.

Our `HashRing.getReplicaNodes()` handles this with `LinkedHashSet<T>` which deduplicates
by physical node identity.

**2. Rack/zone awareness:**
Don't put all replicas on nodes in the same rack — a rack failure would take out all
copies. The real Dynamo extends the preference list to skip nodes in already-chosen racks.

```
  Preference list with rack awareness:
  hash(K) → S3 (rack-A), S4 (rack-A), S5 (rack-A) → SKIP S4, S5
  → [S3 (rack-A), S6 (rack-B), S2 (rack-C)]
```

The `infra-hashing` library does not implement rack awareness. If you need it, extend
`HashRing` to take a `Function<T, String> rackOf` and filter candidates.

---

## Writes with Replication: Quorum

With replication factor N, you need a write quorum W and read quorum R such that:
`R + W > N`. This guarantees at least one overlap between readers and writers.

Common configurations:

| N | W | R | Behavior |
|---|---|---|----------|
| 3 | 3 | 1 | Strong consistency. One failure blocks all writes. |
| 3 | 2 | 2 | Balanced. Tolerates 1 failure on either read or write. |
| 3 | 1 | 3 | High write availability, high read cost. |
| 3 | 1 | 1 | Eventual consistency only. Fast but may read stale data. |

Cassandra exposes this as `CONSISTENCY QUORUM`, `ONE`, `ALL` per query. Dynamo uses W/R
parameters per operation.

---

## Reads with Replication: Last-Write-Wins vs Read Repair

When you read key K with quorum R=2, two nodes respond. What if they have different
versions?

**Last-Write-Wins (LWW):**
Each write is timestamped. The most recent timestamp wins. Simple but clock skew can
cause newer writes to be silently discarded.

**Vector clocks (Dynamo):**
Each write carries a version vector. Conflicting versions are returned to the client
to resolve. More correct but pushes complexity to the application.

**Read repair:**
When a read sees inconsistency between replicas, it asynchronously updates the stale
replicas. The read still returns quickly, but consistency converges in the background.

---

## Handling Replica Failure During Writes: Sloppy Quorum

If one of the preference list nodes is down, should you fail the write?

Dynamo says no: use "sloppy quorum" — write to the next available nodes, even if they
aren't in the key's preference list. These nodes hold the data temporarily and deliver
it via hinted handoff when the original node recovers.

```
  Normal preference list for key K: [S3, S4, S5]
  S4 is down.
  Sloppy quorum writes to: [S3, S5, S6]  (S6 holds hint: this belongs to S4)
  When S4 recovers: S6 delivers S4's data.
```

This improves write availability at the cost of temporary inconsistency.

---

> **Interview Tip:** At SDE3, you're expected to know that replication and consistent
> hashing are inseparable in real databases. The ring routes; replicas survive failures.
>
> If you're asked about replication, the sequence to describe is:
> 1. Ring gives preference list of N nodes
> 2. Write to all N (or quorum W of N)
> 3. Return success after W acks
> 4. On read, contact R nodes, return highest version
> 5. On inconsistency: read repair or conflict resolution
>
> The classic exam question: "What's the minimum R+W to guarantee no stale reads?"
> Answer: R + W > N (e.g., N=3 requires R+W >= 4, e.g., R=2, W=2).
