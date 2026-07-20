# Consistent Hashing — Study Module

SDE2/SDE3 level system-design study: docs, Java demos, and a live REST API.

---

## Navigation

| Step | File | What you learn |
|------|------|----------------|
| 1 | [docs/01_overview.md](docs/01_overview.md) | What it is, why it matters, real-world uses |
| 2 | [docs/02_requirements.md](docs/02_requirements.md) | How to open the problem in an interview |
| 3 | [docs/03_how_it_works.md](docs/03_how_it_works.md) | Ring algorithm with ASCII diagrams |
| 4 | [docs/04_virtual_nodes.md](docs/04_virtual_nodes.md) | Why vnodes, how many to use |
| 5 | [docs/05_code_walkthrough.md](docs/05_code_walkthrough.md) | Guided tour of the Java implementation |
| 6 | [docs/06_high_level_design.md](docs/06_high_level_design.md) | Where CH fits in a full system |
| 7 | [docs/07_distributed_design.md](docs/07_distributed_design.md) | Dynamo, Cassandra, Redis, CDNs |
| 8 | [docs/08_failure_handling.md](docs/08_failure_handling.md) | Node failure, hotspots |
| 9 | [docs/09_replication.md](docs/09_replication.md) | Preference lists, N replicas |
| 10 | [docs/10_advanced_topics.md](docs/10_advanced_topics.md) | Bounded load, jump hashing, rendezvous |
| 11 | [docs/11_interview_guide.md](docs/11_interview_guide.md) | Step-by-step interview approach |
| 12 | [docs/12_learning_roadmap.md](docs/12_learning_roadmap.md) | What to study and in what order |

---

## Infra-Core Changes

### What was added to Infra-Core (new module: `infra-hashing`)

Nothing in Infra-Core existed for consistent hashing prior to this module. The following
were added as a new `infra-hashing` Gradle subproject under `Infra-Core/modules/`:

| Class | Type | Purpose |
|-------|------|---------|
| `HashFunction` | Interface | Strategy: string key → long ring position |
| `Md5HashFunction` | Implementation | MD5-based ring placement (good distribution) |
| `HashRouter<T>` | Interface | Generic contract: getNode / addNode / removeNode |
| `VirtualNode<T>` | Model | One virtual replica of a physical node on the ring |
| `HashRing<T>` | Core class | Thread-safe TreeMap ring with R/W lock |
| `ConsistentHashRouter<T>` | Entry point | HashRouter impl wrapping HashRing |

**Why they belong in infra-core:**
- `HashRing` and `ConsistentHashRouter` are generic and have zero study-module-specific code.
- Any project (cache routing, DB sharding, CDN, A/B testing) can import `infra-hashing` and
  autowire a `ConsistentHashRouter<String>` via a `@Configuration` class.
- Package: `org.infra.hashing`

**Package:** `org.infra.hashing`

### What was NOT reused (nothing pre-existing)

The `infra-cryptography` module has a `StandardHashingService` with SHA-256/SHA-512, but
that interface returns `byte[]` for cryptographic purposes. It is unsuitable for ring
placement (needs `long`, not `byte[]`). A new `HashFunction` interface was created.

---

## Running the Demos

### Prerequisites

1. Publish infra-hashing to Maven local from `Infra-Core/`:
   ```
   cd Infra-Core
   ./gradlew clean build publishAllToMavenLocal
   ```

2. Run the Spring Boot app from `design-lab/`:
   ```
   cd design-lab
   ./gradlew :consistent-hashing:bootRun
   ```

All 5 CommandLineRunners execute on startup in order:
1. `BasicHashingDemo` — concept setup
2. `ModuloHashingProblem` — quantifies the modulo failure
3. `ConsistentHashingSolution` — same scenario with consistent hashing
4. `ConsistentHashingDemo` — ring walkthrough with real keys
5. `VirtualNodesDemo` — distribution with 1 vnode vs 150 vnodes

---

## Live REST Testing

The server starts on **port 8081** and stays up after the demos finish.

```bash
# Route a key
curl "http://localhost:8081/demo/hash?key=user:1001"

# List all nodes
curl "http://localhost:8081/demo/nodes"

# Replica list (primary + 2 replicas)
curl "http://localhost:8081/demo/replicas?key=user:1001&count=3"

# Key distribution across nodes
curl "http://localhost:8081/demo/distribution?sampleSize=1000"

# Add a node — see how many keys move
curl -X POST "http://localhost:8081/demo/addNode?node=server5:6379"

# Remove a node — see which keys migrate
curl -X DELETE "http://localhost:8081/demo/removeNode?node=server2:6379"
```
