# CAP Theorem — Study Module

Design-only study module (no Java). Foundational distributed-systems theory that
underlies almost every "design a distributed X" interview: replication, quorums,
consistency models, and database choice all trace back to CAP.

> This module is **not** registered in `settings.gradle.kts` on purpose — there is no
> code to compile. It is pure markdown notes.

---

## Navigation

| Step | File | What you learn |
|------|------|----------------|
| 1 | [docs/01_what_is_cap.md](docs/01_what_is_cap.md) | The three properties, precise definitions, the common misreading |
| 2 | [docs/02_why_not_all_three.md](docs/02_why_not_all_three.md) | The proof-by-scenario + real-world examples (**the core ask**) |
| 3 | [docs/03_cp_ap_ca_databases.md](docs/03_cp_ap_ca_databases.md) | Where real databases land and why |
| 4 | [docs/04_pacelc_and_nuance.md](docs/04_pacelc_and_nuance.md) | PACELC — the honest, more complete model |
| 5 | [docs/05_interview_guide.md](docs/05_interview_guide.md) | How to deploy CAP in an interview without sounding like a flashcard |

---

## The one-paragraph version

In a distributed system you get **at most two** of Consistency, Availability, and
Partition tolerance. But that framing is misleading. Network partitions are **not
optional** — cables cut, packets drop, nodes GC-pause. So **P is a given** in any real
distributed system. The actual decision is: *when a partition happens, do you sacrifice
**C** (return an error / block) or **A** (return possibly-stale data)?* That's the whole
theorem in practice: **C vs A, chosen at partition time.**

---

## The 30-second definitions

- **C — Consistency (linearizability):** every read sees the most recent write, or an
  error. All nodes agree on a single, up-to-date value. (This is *not* the "C" in ACID.)
- **A — Availability:** every request to a *non-failing* node gets a non-error response —
  no guarantee it's the latest data.
- **P — Partition tolerance:** the system keeps working even when the network drops or
  delays messages between nodes arbitrarily.

---

## Why this matters for SDE-2

Every quorum/replication decision is a CAP decision in disguise:
- Set `W + R > N`? You're buying consistency at the cost of availability during failures.
- Cassandra `CL=ONE`? You picked availability and accepted stale reads.
- Use etcd/ZooKeeper for leader election? You picked CP — it will refuse to serve the
  minority side of a partition rather than elect two leaders.
