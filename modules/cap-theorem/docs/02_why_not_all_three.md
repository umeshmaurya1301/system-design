# 02 — Why All Three Are Impossible Simultaneously

This is the heart of the theorem. The impossibility is not a "we haven't built it yet"
limitation — it's a **logical contradiction** during a partition. You can prove it with a
two-node thought experiment, and you can *feel* it with real-world examples.

---

## The proof-by-scenario (two nodes)

Take the smallest possible distributed system: two nodes, **N1** and **N2**, that
replicate a single value `x`. Initially both hold `x = v0`.

```
        ┌──────┐        replication link        ┌──────┐
        │  N1  │  <───────────────────────────> │  N2  │
        │ x=v0 │                                 │ x=v0 │
        └──────┘                                 └──────┘
```

Now the network **partitions** — the link between N1 and N2 goes down. They can't talk.
This is the "P" situation, and remember: you don't get to opt out of it happening.

```
        ┌──────┐          X  broken  X          ┌──────┐
        │  N1  │  <────────  ✂  ────────>        │  N2  │
        │ x=v0 │                                 │ x=v0 │
        └──────┘                                 └──────┘
```

**Step 1:** A client writes `x = v1` to **N1**. N1 updates locally but **cannot** propagate
to N2 (link is down). Now N1 has `v1`, N2 still has `v0`.

**Step 2:** Another client reads `x` from **N2**. N2 has exactly two choices:

| N2's choice | What it gives up |
|-------------|------------------|
| Return `v0` (the stale value it has) | ❌ Violates **Consistency** — it's not the latest write |
| Refuse to answer / block until it can sync with N1 | ❌ Violates **Availability** — a non-failing node gave no answer |

There is **no third option**. N2 cannot return `v1` because it has never seen `v1` — the
partition made that physically impossible. So during the partition you get **C or A, never
both**. That is the theorem. Add the fact that partitions are unavoidable, and you cannot
have C + A + P all holding at the same time.

> **The crux:** consistency requires communication (N2 must learn about N1's write), but a
> partition is *precisely the absence of communication*. You can't be both up-to-date and
> reachable when you're cut off from the source of truth.

---

## Real-world example 1 — The ATM / bank withdrawal

You're at an ATM. The network link between this ATM (or its regional cache) and the
central ledger goes down mid-transaction. You request $200.

- **Choose C (be a CP system):** the ATM refuses — "service temporarily unavailable" —
  because it can't confirm your true balance with the central ledger. Correct, but you
  walked away with no cash. **Availability sacrificed.**
- **Choose A (be an AP system):** the ATM dispenses the $200 using its last-known balance.
  Fast and available — but if you *also* withdrew $200 from another ATM on the other side
  of the partition, the bank just let you overdraw. **Consistency sacrificed.**

Real ATMs deliberately choose **A** with a **bounded risk**: they allow withdrawals up to
a small cap (e.g. $200–$400) while offline, because the bank decides a rare, capped
overdraft is cheaper than turning away every customer during a network blip. That is a
*business* CAP decision, made explicit.

---

## Real-world example 2 — Amazon shopping cart (the Dynamo story)

Amazon's Dynamo paper is the canonical AP design. Requirement: **"Add to Cart" must never
fail** — a rejected cart write is lost revenue and lost trust.

- During a partition, two replicas of your cart can diverge (you add item X on one side,
  the site adds a recommended item on the other).
- Dynamo chooses **A**: both writes succeed independently. Consistency is sacrificed
  temporarily.
- The divergence is reconciled **later** (eventual consistency + conflict resolution). The
  worst observable outcome is a **deleted item reappearing** in your cart — annoying, but
  far better than "we couldn't save your cart." Amazon judged that trade-off correct for
  a shopping cart.

Contrast: you would **never** design a bank ledger's *authoritative* balance this way — for
that you pick **C** (CP), because a resurrected/duplicated debit is unacceptable.

---

## Real-world example 3 — Leader election (ZooKeeper / etcd, a CP choice)

A cluster uses ZooKeeper/etcd to elect one leader. The network partitions the 5 nodes into
a group of 3 and a group of 2.

- **AP behavior (what they refuse to do):** let *each* side elect its own leader so both
  sides stay available. Result: **split-brain** — two leaders, two conflicting sources of
  truth, corrupted state on merge.
- **CP behavior (what they actually do):** only the **majority** side (3 nodes, a quorum)
  can elect a leader and make progress. The minority side (2 nodes) **refuses all writes**
  — it sacrifices **availability** on that side to guarantee there's never more than one
  leader. **Consistency preserved.**

This is why coordination systems are always CP: the entire point is a single agreed truth,
and being *wrong-but-available* defeats their purpose.

---

## Summary table

| System / scenario | Partition-time choice | What's sacrificed | Why that's the right call |
|-------------------|----------------------|-------------------|---------------------------|
| ATM withdrawal | A (dispense, capped) | Consistency | Turning away customers costs more than a rare capped overdraft |
| Shopping cart (Dynamo) | A | Consistency | A lost cart write is worse than a reappearing item |
| Bank ledger of record | C | Availability | A duplicated/lost debit is unacceptable |
| Leader election (etcd/ZK) | C | Availability (minority side) | Split-brain corrupts everything |

The takeaway: **there is no universally correct choice.** CAP forces you to ask *"what
does my data cost when it's wrong vs. when it's unreachable?"* — and answer per system.
