# 03 — Where Real Databases Land

Mapping the theory to systems you'll actually name in an interview. **Caveat up front:**
most modern databases are **tunable** — the category is the *default* or *typical* posture,
not an immutable law. Cassandra can be made more consistent; MongoDB can be made more
available. Always say "by default" or "in this configuration."

---

## CP — sacrifice availability to stay consistent

During a partition, the minority (or an out-of-sync replica) **refuses to serve** rather
than return stale data.

| System | Notes |
|--------|-------|
| **ZooKeeper**, **etcd** | Consensus (ZAB / Raft). Majority quorum makes progress; minority blocks. Purpose-built CP. |
| **HBase** | Single region-server owns a region; if it's unreachable, that region is unavailable until reassigned. |
| **MongoDB** (default) | Single primary per replica set. With `majority` write concern, minority partitions can't accept writes. CP. |
| **Google Spanner** | Strong (external) consistency via Paxos + TrueTime. Formally CP — sacrifices availability on the minority side. Google markets it as "effectively CA" *only* because their private network makes partitions extremely rare — that's an operational claim, not a CAP loophole. |
| **Redis** (with WAIT / Redis Cluster majority) | Can be pushed toward CP; default async replication is weaker (see below). |

---

## AP — sacrifice consistency to stay available

During a partition, **every** reachable replica keeps answering, possibly with stale data;
divergence is reconciled later (eventual consistency).

| System | Notes |
|--------|-------|
| **Cassandra** | Tunable consistency. At `CL=ONE`/low quorum it's AP: any live node answers. Uses hinted handoff + read-repair + anti-entropy to converge. |
| **DynamoDB** | Descendant of the Dynamo design; highly available, eventually consistent by default (optional strongly-consistent reads trade some availability). |
| **Riak**, **Voldemort** | Direct Dynamo lineage. Vector clocks / CRDTs for conflict resolution. |
| **CouchDB** | Multi-master replication, eventual consistency, conflict flags. |
| **Cassandra/Dynamo default cart-style workloads** | "Always writable" is the design goal. |

---

## CA — the misleading corner

"CA" means *consistent and available, but not partition tolerant.* In a genuinely
distributed system this is **not achievable**, because you can't prevent partitions.

- A **single-node RDBMS** (PostgreSQL / MySQL on one box) is often labeled CA — but only
  because with one node there's no network to partition. The instant you add a synchronous
  replica across a network, partitions become possible and you're forced back into CP/AP.
- Classic distributed setups that *claim* CA (e.g. two-phase commit across a LAN) don't
  magically avoid the theorem — they simply **stop working (lose A) or corrupt (lose C)**
  when a partition finally occurs. They didn't beat CAP; they just weren't tested by a
  partition yet.

> **Interview-safe statement:** "CA isn't a real option for a distributed system, because
> partitions are unavoidable. The meaningful choice is CP vs AP."

---

## Tunability: quorums are the CAP dial

For a system with N replicas, write quorum W, read quorum R:

- **`W + R > N`** → guarantees a read overlaps the latest write → **strong consistency**,
  but a partition that drops you below quorum → **unavailable** (leaning CP).
- **`W + R ≤ N`** (e.g. `W=1, R=1`) → any single node can serve → **highly available**,
  but reads can be stale (leaning AP).

Same database, same code — you slide between CP and AP by turning the quorum knob per
query. This is why "is Cassandra AP or CP?" has no single answer: it depends on the
consistency level you request.
