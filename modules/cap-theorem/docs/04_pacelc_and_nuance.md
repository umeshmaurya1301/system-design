# 04 — PACELC: The More Honest Model

CAP only tells you what happens **during a partition**. But partitions are rare. What about
the 99.9% of the time when the network is fine? CAP says nothing — yet systems *still* make
a consistency trade-off then, because keeping replicas in sync costs **latency**.

**PACELC** (Daniel Abadi, 2010) fills that gap.

---

## The PACELC statement

> **If** there is a **P**artition, trade off **A**vailability vs **C**onsistency;
> **E**lse (normal operation), trade off **L**atency vs **C**onsistency.

Read as: **P** A/C **E** L/C.

The second clause is the everyday one: to guarantee a read sees the latest write, you must
contact enough replicas (a quorum, or the leader) and wait for them — that's **latency**.
If you'll accept stale reads, you can answer from the nearest/fastest replica — **low
latency**. This trade-off exists *even with a perfectly healthy network.*

---

## Classifying systems with PACELC

| System | Partition (PA/PC) | Normal (EL/EC) | Shorthand |
|--------|-------------------|----------------|-----------|
| **Dynamo / Cassandra** (default) | PA (stay available) | EL (favor low latency) | **PA/EL** |
| **MongoDB** (default) | PC (stay consistent) | EC (favor consistency) | **PC/EC** |
| **Spanner** | PC | EC (pays latency for strong consistency) | **PC/EC** |
| **PNUTS** (Yahoo) | PC | EL (available-ish but latency-optimized) | **PC/EL** |

PA/EL vs PC/EC captures the real personality of a datastore far better than "AP vs CP,"
because it describes behavior when things are *normal*, not just when they're broken.

---

## Nuances interviewers probe

### 1. Consistency is a spectrum, not a bit
CAP's "C" is **linearizability** — the strongest model. Between that and "eventual" there
are useful middle grounds:
- **Causal consistency** — operations that are causally related are seen in order.
- **Read-your-writes** — you always see your own updates (session guarantee).
- **Monotonic reads** — you never see time go backwards.
- **Bounded staleness** — stale, but by at most T seconds / K versions.

Many "AP" systems offer these session guarantees, which cover most user-facing needs
without full linearizability.

### 2. Availability in CAP is binary and absolute
CAP-availability means *every* request to *every* non-failing node succeeds. That's a
theoretical extreme. Real "high availability" (five-nines) is a *statistical* property and
is not the same thing — a system can be "highly available" in the ops sense while being CP
in the CAP sense.

### 3. "P" isn't only cable cuts
A partition, formally, is *any* failure to deliver messages in time. A long GC pause, an
overloaded node, or a slow disk can make a healthy node *look* partitioned to its peers.
This is why partitions are far more common than people assume — and why "just assume the
network is reliable" is a fallacy (see: the Fallacies of Distributed Computing).

### 4. CAP is about a single data object
The proof reasons about one register. Real systems mix postures: a bank might run the
**ledger** as CP but the **"recently viewed" list** as AP. CAP is a per-dataflow decision,
not one global switch for the whole architecture.
