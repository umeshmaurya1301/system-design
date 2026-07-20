# 04 — Virtual Nodes

## The Distribution Problem Without Virtual Nodes

With one position per physical node, the ring has N points. The distribution of keys
to nodes depends entirely on where those N hash values happen to fall.

```
  3 nodes, 1 position each (example):

  |──[S1: 10%]──────────────────────[S2: 80%]──[S3: 95%]──|

  S1 owns: 95% to 10% (wrapping) = 15% of ring
  S2 owns: 10% to 80% = 70% of ring
  S3 owns: 80% to 95% = 15% of ring

  Result: S2 handles 70% of all traffic. S1 and S3 handle 15% each.
  S2 will be the bottleneck. You've built an unbalanced system.
```

The bad distribution isn't a fluke — it's expected. Three random hashes will rarely
be evenly spaced around a ring. You get 50%+ probability of one node owning >50% of
the ring with only 3 nodes.

---

## How Virtual Nodes Fix This

Each physical node is mapped to V positions on the ring (virtual nodes). Each virtual
node owns a small arc, and the arcs are spread around the ring.

```
  3 physical nodes, 4 virtual nodes each (simplified):

  S1's positions:   10%,  47%,  63%,  88%
  S2's positions:   22%,  35%,  74%,  95%
  S3's positions:    5%,  29%,  55%,  82%

  Ring layout:
  |──[S3:5%]─[S1:10%]─[S2:22%]─[S3:29%]─[S2:35%]─[S1:47%]─[S3:55%]─[S1:63%]─
  ──[S2:74%]─[S3:82%]─[S1:88%]─[S2:95%]──|

  Each node owns 4 arcs, scattered across the ring.
  With more virtual nodes, the owned fraction converges to 1/N for each node.
```

---

## How Virtual Nodes Are Placed

The position of virtual node #i for physical node P is:

```
  hash(P.toString() + "#" + i)
```

For `server1:6379` with 150 virtual nodes:
```
  hash("server1:6379#0") → position A
  hash("server1:6379#1") → position B
  ...
  hash("server1:6379#149") → position Z
```

These 150 positions are inserted into the TreeMap. When a key is routed, it's assigned
to the physical node behind whichever virtual node it hits.

---

## How Many Virtual Nodes?

**Default recommendation: 150 per physical node.** This comes from Cassandra and other
production systems, and the reasoning is:

- At 150 vnodes, the standard deviation of key distribution is within ~10% of ideal.
- Below 50 vnodes, you get noticeably skewed distribution.
- Above 300 vnodes, distribution improves only marginally.

| Vnodes per node | StdDev (3-node cluster) | Memory (10-node cluster) |
|----------------|------------------------|--------------------------|
| 1 | Very high (>50%) | 10 TreeMap entries |
| 10 | High (~25%) | 100 entries |
| 50 | Moderate (~15%) | 500 entries |
| 150 | Low (~5-8%) | 1,500 entries |
| 500 | Very low (~3%) | 5,000 entries |

Run `VirtualNodesDemo` to see actual numbers with 5,000 keys.

---

## Weighted Virtual Nodes

To handle heterogeneous hardware (some nodes have 2× the capacity), assign more virtual
nodes to larger nodes:

```
  server1 (8 GB RAM) → 100 virtual nodes
  server2 (8 GB RAM) → 100 virtual nodes
  server3 (16 GB RAM) → 200 virtual nodes  ← twice as many

  server3 will own ~50% of the ring, server1 and server2 ~25% each.
```

This is how Cassandra lets you mix node sizes. The `infra-hashing` library doesn't
implement this directly, but you could add `addNode(node, weight)` that loops
`weight * BASE_VNODES` times.

---

## Tradeoffs

| More virtual nodes | Fewer virtual nodes |
|--------------------|---------------------|
| Better key balance | Higher stddev, potential hot nodes |
| Slower addNode (more insertions) | Faster addNode |
| More memory | Less memory |
| More remapping precision | Less precise (but still far better than modulo) |

**The memory argument is weak:** even 1,000 nodes × 150 vnodes = 150,000 TreeMap entries.
At ~48 bytes per entry (Long key + VirtualNode object), that's ~7 MB. Not a concern.

**The addNode performance argument:** 150 TreeMap insertions takes ~microseconds.
Even 500 vnodes × addNode still completes in < 1ms. Don't prematurely optimize this.

---

> **Interview Tip:** When the interviewer asks "how do you ensure even distribution?",
> the answer is virtual nodes. Do NOT just say "virtual nodes" — explain the mechanism:
> "Each physical node occupies V positions on the ring. With enough positions, the law
> of large numbers gives each node approximately 1/N of the key space."
>
> Then add the tradeoff: "More virtual nodes = better distribution but more memory and
> slower topology changes. 150 is the standard default from Cassandra."

> **Common Mistake:** Candidates describe virtual nodes as "copies" of data. They are
> NOT copies of data — they are copies of the node's position on the ring. Data is not
> duplicated by virtual nodes; that's the job of replication (docs/09_replication.md).
