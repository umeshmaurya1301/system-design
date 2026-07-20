# 07 — Consistent Hashing in Distributed Systems

## Amazon Dynamo

Dynamo (2007 paper) is the most cited real-world application of consistent hashing.

**Topology:**
- Physical ring of 2^128 positions (MD5 hash space).
- Each node is assigned one or more "tokens" (positions on the ring).
- Originally: 1 token per node → uneven distribution. Later: multiple tokens = virtual nodes.
- Each node "owns" the arc from its predecessor token to its own token.

**Coordinator node:**
- When a client writes key K, the request goes to any node.
- That node determines the "preference list" (the N nodes responsible for K) using the ring.
- The receiving node becomes the "coordinator" — it forwards the write to all N nodes.
- The coordinator does NOT need to be the first node on the ring for K.

**Why the coordinator pattern matters:**
Without it, every client would need to know the ring topology and route directly. With
it, clients talk to any node (load-balanced) and that node handles the routing internally.

```
  Client → (any node, e.g., Node5)
             ↓
           Node5 looks up ring: key K → primary=Node2, replicas=[Node3, Node4]
             ↓
           Node5 forwards write to Node2, Node3, Node4
             ↓
           Node5 waits for W acks (quorum), returns to client
```

---

## Apache Cassandra

Cassandra uses consistent hashing internally but wraps it in a "token ring" abstraction
with significant enhancements.

**Murmur3 hash:** Cassandra uses Murmur3 (not MD5) for the ring — it has better
distribution properties and is faster. The token space is [-2^63, 2^63).

**vnodes by default:** Since Cassandra 1.2, each node is assigned 256 virtual tokens
by default. The ring has N_nodes × 256 entries. This ensures even distribution across
heterogeneous clusters.

**Data migration on topology change:**
- When a node joins, it announces its tokens.
- Cassandra's streaming protocol transfers the relevant data from existing nodes.
- The ring update and data transfer are coordinated — routing and storage stay consistent.

**Key difference from our infra-hashing implementation:**
- Cassandra manages data persistence; our ring just routes.
- Cassandra has a full replication and quorum protocol on top of the ring.
- Cassandra's "nodetool ring" command shows the current token ring in production.

---

## Redis Cluster

Redis Cluster uses "hash slots" — 16,384 fixed slots mapped to nodes. This is NOT
pure consistent hashing but shares the same core idea.

```
  hash(key) → slot (0 to 16383)
  slots 0-5460 → node1
  slots 5461-10922 → node2
  slots 10923-16383 → node3
```

**Node addition/removal:**
- Slots are migrated from one node to another — "slot migration."
- During migration, a key is available on either the old or new node.
- Clients receive MOVED or ASK redirects to find the right node.

**Why 16,384 slots?** A fixed slot space means you can represent the entire slot
assignment in a 16,384-bit bitmap (2 KB) — small enough to gossip between nodes on
every heartbeat.

**Vs. consistent hashing:** Redis Cluster's slot model is more operationally explicit
(you decide which node gets which slots) but less automatic than pure CH. It's
"consistent hashing with manual control."

---

## Memcached

libmemcached (the C client) implements consistent hashing client-side:
- Hash function: MD5 or Murmur (configurable)
- Virtual nodes: configurable, default varies by client version
- No server-side awareness — pure client-side routing

This is the purest form of consistent hashing: entirely in the client, no coordination.
The downside: if two client instances have stale node lists, they route differently.

---

## CDNs (Content Delivery Networks)

Akamai's 1997 paper co-invented consistent hashing specifically for CDN edge server selection:

```
  DNS query for "video.example.com" → Akamai DNS resolver
  Akamai maps user's IP to the best edge cluster
  Within that cluster, consistent hashing maps the content URL to a specific edge node
  That node caches the content — same URL always goes to the same node
```

**The CDN use case is different:** Adding an edge node is rare (planned capacity), so
the remapping benefit matters less. The main value is consistent routing for cache
effectiveness — the same URL always hitting the same node maximizes cache hit rate.

---

## How Netflix Uses It

Netflix's EVCache (distributed Memcached layer) uses consistent hashing to:
- Route cache reads/writes to the correct node per region
- Handle rolling restarts of cache nodes without full cache invalidation
- Support weighted nodes — some nodes are "warm" (pre-populated) while joining

The key Netflix insight: consistent hashing + warm-up protocol = zero-miss rolling
restarts. Before removing a node, they pre-copy its data to the next clockwise node.

---

> **Interview Tip:** Knowing that Dynamo and Cassandra both use consistent hashing
> but for different purposes is a differentiator:
> - Dynamo: ring for routing + preference list for replication + quorum for consistency
> - Cassandra: token ring + vnodes + streaming migration + tunable consistency
>
> If you can explain how Dynamo's coordinator pattern works, you're operating at
> SDE3 level. Most candidates can describe the ring; fewer understand why the
> coordinator decoupling matters.
