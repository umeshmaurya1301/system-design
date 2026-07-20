# 06 — High-Level Design

## Where Consistent Hashing Fits

Consistent hashing is a routing mechanism, not a storage system. It sits between the
client (application server) and the cluster (cache nodes or database partitions).

```
  ┌─────────────────────────────────────────────────────────────────┐
  │                        Application Server                        │
  │                                                                  │
  │   ┌──────────────────────────────────────────────────────────┐  │
  │   │          ConsistentHashRouter (in-process)               │  │
  │   │                                                          │  │
  │   │   ring: TreeMap<Long, VirtualNode<String>>               │  │
  │   │                                                          │  │
  │   │   getNode("user:1001") → "cache3:6379"                   │  │
  │   └──────────────────────────────────────────────────────────┘  │
  │                       │                                          │
  └───────────────────────┼──────────────────────────────────────────┘
                          │ TCP
              ┌───────────┼───────────────────────┐
              │           │                       │
         ┌────▼────┐ ┌────▼────┐           ┌──────▼──────┐
         │  cache1  │ │  cache3  │   ...     │   cacheN    │
         └─────────┘ └─────────┘           └─────────────┘
```

The router runs in the application server's process. There is no central routing server
that could be a bottleneck. This is the key architectural property: O(log N) routing
without any network call.

---

## Request Flow Walkthrough

```
Client → App Server:  GET /user/1001/profile

App Server:
  1. key = "user:1001"
  2. router.getNode(key) → "cache3:6379"   [O(log N), ~1µs]
  3. Jedis.get("cache3:6379", key)
     a. HIT  → return cached profile
     b. MISS → fetch from DB, store in cache3, return

  4. (On node add/remove: router.addNode() / router.removeNode()
       is called — typically triggered by service discovery events)
```

---

## Full System ASCII Diagram

```
  ┌─────────────────────────────────────────────────────────────────────┐
  │                         Load Balancer                                │
  └──────────┬───────────────────────────┬────────────────────────────┘
             │                           │
  ┌──────────▼───────┐       ┌───────────▼──────────┐
  │  App Server 1    │       │   App Server 2         │
  │                  │       │                        │
  │  ┌────────────┐  │       │  ┌────────────┐        │
  │  │  CH Router │  │       │  │  CH Router │        │
  │  └─────┬──────┘  │       │  └──────┬─────┘        │
  └────────┼──────────┘       └──────────┼──────────────┘
           │                             │
           │   (same routing decision    │
           │    for same key — both      │
           │    routers have same ring)  │
           │                             │
      ┌────▼──────────────────────────────▼──────┐
      │         Cache / DB Partition Cluster      │
      │                                           │
      │  ┌──────┐  ┌──────┐  ┌──────┐  ┌──────┐  │
      │  │ N1   │  │ N2   │  │ N3   │  │ N4   │  │
      │  └──────┘  └──────┘  └──────┘  └──────┘  │
      └───────────────────────────────────────────┘
```

**Critical property:** All app server instances must have the same ring state.
When a node is added or removed, ALL app servers must update their ring simultaneously.
This is typically handled by a configuration service (ZooKeeper, etcd, Consul) that
pushes topology changes to all consumers.

---

## With vs Without Consistent Hashing

**Without consistent hashing (e.g., modulo):**
```
  Cluster: [N1, N2, N3]
  Scale out: Add N4 → 75% of keys remap → cache stampede → DB overload
  Scale in: Remove N3 → 67% of keys remap → same problem
  Rolling restart: Every node restart reshuffles data
```

**With consistent hashing:**
```
  Cluster: [N1, N2, N3]
  Scale out: Add N4 → ~25% of keys remap → smooth migration
  Scale in: Remove N3 → ~25% of keys move to neighbor → predictable
  Rolling restart: Only the restarting node's keys miss → bounded impact
```

---

## Propagating Ring Changes Across App Servers

This is a subtle operational problem that interviews rarely probe at SDE2 but will
at SDE3:

**Problem:** App server 1 updates its ring (adds N4). App server 2 hasn't updated yet.
For the same key "user:1001", server 1 routes to N4 but server 2 routes to N3.
During the propagation window, the same key goes to two different cache nodes depending
on which app server handles the request.

**Solutions:**
1. **Two-phase ring update (like Dynamo):** Announce → wait → commit. All servers
   acknowledge the change before any server switches routing.
2. **Short propagation window acceptance:** Accept that during the 100ms window some
   requests hit the wrong node. They get a cache miss but no data corruption (for caches).
3. **Sticky routing during migration:** Temporarily check both old and new nodes.

For caching use cases, option 2 is usually acceptable. For databases where the moved
partition must be data-migrated, option 1 is required.

---

> **Interview Tip:** When drawing this system, always show the ring as an in-process
> component inside each app server — not as a separate service. Interviewers sometimes
> ask "won't the router be a bottleneck?" The answer is "no, it runs in-process with
> no network call — it's just a TreeMap lookup."
>
> Then follow up with the harder question they're implicitly asking: "How do all
> app servers stay in sync when the topology changes?" That's the real complexity here,
> and it's SDE3 territory.
