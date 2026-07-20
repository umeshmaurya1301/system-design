# 05 — Interview Guide

How to use CAP in an SDE-2 design round without sounding like you memorized a flashcard.

---

## The mistakes that get you dinged

1. **Reciting "pick 2 of 3."** It signals shallow understanding. The moment you say it, a
   good interviewer asks "which 2, and why?" — and if you can't reframe to "P is
   mandatory, it's really C vs A," you've shown the gap.
2. **Conflating CAP-C with ACID-C.** They are different concepts. Know it cold.
3. **Calling something "CA."** For a distributed system, CA isn't a real option. Saying a
   design is "CA" tells the interviewer you think partitions are avoidable.
4. **Treating the choice as global.** CAP is per-dataset. A single system can be CP for one
   dataflow and AP for another.
5. **Stating a DB's category as absolute.** Say "Cassandra is *AP by default*, but tunable
   via consistency level" — not "Cassandra is AP."

---

## The framing that scores

When a design touches replication or multi-region, say something like:

> "This spans multiple nodes, so partitions are inevitable — P is not optional. The real
> question is what we do to *this specific data* during a partition. For [the ledger /
> inventory count / anything where wrong = money lost], I'll pick **consistency** and
> accept that the minority side is unavailable. For [the cart / feed / view count / likes],
> I'll pick **availability** and reconcile eventually, because a rejected write hurts more
> than a briefly-stale read."

Then, if you want to show depth, add the **PACELC** layer:

> "And even with no partition, there's a latency-vs-consistency cost: strong reads mean
> hitting a quorum and waiting. For the feed I'll serve from the nearest replica (low
> latency, eventual); for checkout I'll pay the quorum latency for correctness."

---

## Decision heuristic

Ask one question of each dataset: **"What does it cost when this data is WRONG vs. when
it's UNREACHABLE?"**

| If wrong is catastrophic (money, identity, inventory, coordination) | → choose **CP** |
| If unreachable is catastrophic (cart, session, feed, telemetry, likes) | → choose **AP** |

---

## Rapid-fire answers to expect

| Question | Crisp answer |
|----------|--------------|
| "Can you have all three?" | Not simultaneously *during a partition* — you must drop C or A. When there's no partition you can have both. |
| "Prove it." | Two nodes, link down, write to N1, read from N2 — N2 either returns stale (¬C) or refuses (¬A). No third option. |
| "Why is CA not real?" | You can't prevent partitions; a 'CA' system just breaks when one occurs. |
| "Is Postgres CA?" | Single-node, so no partition to tolerate. Add a synchronous cross-network replica and it becomes a CP/AP choice. |
| "What's beyond CAP?" | PACELC — adds the else-latency-vs-consistency trade-off for the normal (non-partitioned) case. |
| "Is availability the same as five-nines uptime?" | No. CAP-availability is an absolute per-request property; ops availability is statistical. A CP system can still be highly available in practice. |

---

## Related modules

- [consistent-hashing](../../consistent-hashing/README.md) — how data gets partitioned
  across nodes in the first place. CAP decisions apply to *each* partition/replica group
  that consistent hashing creates.
- Quorum tuning (`W + R > N`) is the practical dial between CP and AP — see doc 03.
