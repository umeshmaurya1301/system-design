# 03 — How It Works

## The Hash Ring

The ring is a conceptual circle of 2^64 positions (Long.MIN_VALUE to Long.MAX_VALUE,
wrapping). Both keys and nodes are placed on this ring using the same hash function.

```
                          0 (wrap point)
                       ●
                 ┌─────┴─────┐
           315°  │           │  45°
                 │           │
       270° ─────┤   RING    ├───── 90°
                 │           │
           225°  │           │  135°
                 └─────┬─────┘
                       ●
                      180°

  Node positions (after hashing their IDs):
    server1 → ~45° position
    server2 → ~160° position
    server3 → ~260° position
    server4 → ~320° position
```

---

## Placing Nodes on the Ring

Each node is identified by a string (e.g., `"server1:6379"`). That string is hashed
to a long value, which becomes the node's position on the ring.

```
  hash("server1:6379") = 1,246,892,341  →  position ~10% around the ring
  hash("server2:6379") = 4,831,024,711  →  position ~40% around the ring
  hash("server3:6379") = 7,209,445,291  →  position ~62% around the ring
```

The ring is a `TreeMap<Long, VirtualNode<T>>` — positions as keys, nodes as values.
Sorted order is what enables O(log N) clockwise lookup.

---

## Routing a Key

To find which node owns a key:
1. Hash the key to a long position.
2. Call `TreeMap.ceilingEntry(position)` — finds the first node at or after that position.
3. If no node exists at or after (key is past the last node), wrap to `firstEntry()`.

```
  hash("user:1001") = 3,900,000,000

  Ring positions:  server1=1.2B  server2=4.8B  server3=7.2B

  ceilingEntry(3,900,000,000) → server2 at 4.8B
  → "user:1001" is owned by server2
```

```
  hash("cart:9999") = 8,500,000,000

  ceilingEntry(8,500,000,000) → null (nothing after 8.5B)
  → firstEntry() → server1 at 1.2B  (wrap around)
  → "cart:9999" is owned by server1
```

---

## Adding a Node

```
  Before: server1=1.2B  server2=4.8B  server3=7.2B

  Add server4 at hash("server4:6379") = 6,000,000,000

  After:  server1=1.2B  server2=4.8B  server4=6.0B  server3=7.2B

  Impact:
  - Keys between 4.8B and 6.0B were routed to server3 before.
  - After server4 joins, they route to server4.
  - Keys NOT in that range: unaffected. Zero remapping.
```

```
  Linear ring view (before):
  |──[S1:1.2B]──────[S2:4.8B]────────────[S3:7.2B]──────|
                     ↑ S2 owns from 1.2B to 4.8B   ↑ S3 owns from 4.8B to 7.2B

  After adding S4:
  |──[S1:1.2B]──────[S2:4.8B]──[S4:6.0B]──[S3:7.2B]──────|
                                  ↑ S4 claims the 4.8B–6.0B segment from S3
```

---

## Removing a Node

```
  Remove server2. Its segment (keys 1.2B to 4.8B) goes to the next clockwise node: server4.

  Before:  ...server1=1.2B  [server2=4.8B]  server4=6.0B...
  After:   ...server1=1.2B  server4=6.0B...

  Keys that were on server2 now route to server4.
  All other keys are unaffected.
```

If there's no data replication, those keys are cold misses until re-populated.
If there's replication (N=3), the data already lives on server4 as a replica —
no misses at all. This is why replication and consistent hashing are always
discussed together. (See docs/09_replication.md.)

---

## Key Remapping: Modulo vs Consistent Hashing

| Scenario | Modulo hashing | Consistent hashing |
|----------|---------------|-------------------|
| Add 1 node (3 → 4) | 75% of keys move | ~25% of keys move |
| Remove 1 node (4 → 3) | ~67% of keys move | ~25% of keys move |
| Add 1 node (9 → 10) | ~90% of keys move | ~10% of keys move |
| Replace 1 node (N → N) | ~67% of keys move | ~13% of keys move |

The consistent hashing numbers are approximately 1/N_new. They converge to that
bound as you increase virtual nodes.

---

## Why O(log N) and Not O(1)?

`ceilingEntry` in a TreeMap is O(log N) where N is the number of virtual nodes on the ring.
With 1,000 physical nodes × 150 vnodes = 150,000 entries, log₂(150,000) ≈ 17 comparisons.
That is negligible at < 1µs on any modern CPU.

An alternative: keep a sorted array and binary search. Same O(log N), but add/remove
becomes O(N) (shifting). TreeMap gives O(log N) for all operations.

---

> **Common Mistake:** Candidates sometimes say "I'll use a HashMap for O(1) lookup."
> You can't. Routing requires finding the nearest node clockwise from the key's hash —
> that's an ordered lookup, not an exact key lookup. HashMap doesn't support range queries.
> TreeMap or a sorted structure is required.

> **Interview Tip:** When you say "TreeMap" in an interview, explain WHY — "I need
> ceilingEntry(), which gives me the first key ≥ the target in O(log N). A HashMap
> cannot do ordered lookup." That single sentence shows data-structure awareness.
