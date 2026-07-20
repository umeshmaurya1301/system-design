# 01 — What is the CAP Theorem?

## Origin

- **Eric Brewer** first suggested it as an idea in 2000 (at the PODC conference).
- **Seth Gilbert and Nancy Lynch** (MIT) proved it properly in 2002.

The theorem says: a distributed data store can give you **at most two** of the three
guarantees below **at the same time** — never all three.

Stated the practical way (the form most people actually use):

> **In the presence of a network partition, a distributed system must choose between:**
> - **Consistency** — every read returns the most recent write, or an error, and
> - **Availability** — every request to a non-failing node receives a non-error response.

This is the same theorem, just framed around the moment that matters — a partition — since
that's when you're actually forced to pick.

---

## The three properties (in plain words)

Getting these definitions right is important, because most CAP confusion comes from vague
definitions.

### C — Consistency
Every read gets the **latest** written value (or an error). All nodes show the same,
up-to-date data. If you write a new value and then read, you always see the new value — no
matter which node you ask.

> ⚠️ This is **not** the "C" in **ACID**. ACID's C means a transaction keeps the database's
> rules/constraints valid. CAP's C means all copies agree on the newest value. Same letter,
> different meaning — interviewers love to catch people mixing these up.

### A — Availability
Every request to a node that is **up and running** gets a real answer (not an error, not a
timeout). The answer might be **old** — availability only promises you *get* an answer, not
that it's the freshest one.

> Notice the wording: a node that is *up*. If a node is actually down, that doesn't count as
> breaking availability. Availability is about the nodes that are still alive being willing
> to reply.

### P — Partition tolerance
The system keeps working even when the network **breaks or delays** messages between nodes
— for example, the cluster splits into two groups that can't talk to each other.

---

## The key point: "pick any 2 of 3" is misleading

The popular "choose 2 of 3" line makes it sound like all three are equal options you can
freely trade. They are not:

- **You can't choose to have zero partitions.** Any system running on more than one machine
  will hit network failures sooner or later. Partitions are just a fact of life, not a
  setting you can turn off.
- So for any real distributed system, **P is always on**, and the real choice is only
  between **CP** and **AP**.
- Giving up P ("CA") really just means *"a single machine"* or *"a system that pretends the
  network never breaks."* Such a system simply falls over — losing C, or A, or both — the
  first time a partition actually happens.

### The honest one-liner
> **When there's a partition, you must pick C or A. When there's no partition, you can have
> both.** — the second half is what PACELC explains (see doc 04).

---

## Mental model

```
              No partition                 During a partition
            ┌──────────────┐             ┌──────────────────────┐
            │  C and A both │             │  MUST pick one:      │
            │  achievable   │             │   C  (refuse/block)  │
            │               │             │   OR                 │
            │               │             │   A  (serve stale)   │
            └──────────────┘             └──────────────────────┘
```

A system's "CAP type" (CP or AP) only describes what it does in the **right-hand box** —
during a partition.
