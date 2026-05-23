# Rate Limiter — SDE2/SDE3 Study Module

Structured learning resource for the rate-limiter system-design question. Markdown docs walk the theory; Java files under `src/main/java/` are working reference implementations.

> **No sugar-coating policy applies here.** The docs flag wrong patterns, name the trade-offs that hurt the user's preferred choice, and cite only what is publicly documented. Claims about specific company implementations are linked or labelled "common industry pattern, not company-confirmed." If you spot a hallucinated detail, that's a bug — file it.

## Layout

```
modules/rate-limiter/
├── README.md          ← you are here
├── build.gradle.kts   ← depends on org.infra:infra-redis (Jedis)
├── docs/              ← 12 markdown docs, read in order
│   ├── 01_overview.md
│   ├── 02_requirements.md
│   ├── 03_algorithms.md
│   ├── 04_algorithms_code.md
│   ├── 05_high_level_design.md
│   ├── 06_distributed_design.md
│   ├── 07_failure_handling.md
│   ├── 08_api_design.md
│   ├── 09_rule_storage.md
│   ├── 10_advanced_topics.md
│   ├── 11_interview_guide.md
│   └── 12_learning_roadmap.md
└── src/main/java/org/designlab/ratelimiter/
    ├── model/
    │   ├── RateLimiter.java            ← common interface
    │   ├── RateLimitRule.java          ← rule config (immutable, builder)
    │   ├── RateLimitResult.java        ← limiter decision
    │   └── RateLimitResponse.java      ← HTTP-shaped wire format (429 + headers)
    ├── algorithms/                     ← in-memory (single-instance) impls
    │   ├── FixedWindowRateLimiter.java
    │   ├── SlidingWindowLogRateLimiter.java
    │   ├── SlidingWindowCounterRateLimiter.java
    │   ├── TokenBucketRateLimiter.java
    │   └── LeakyBucketRateLimiter.java
    └── distributed/                    ← Redis-backed (multi-instance) impls
        ├── RedisRateLimiter.java       ← naive INCR + EXPIRE (with the race)
        ├── RedisAtomicRateLimiter.java ← Lua-script sliding-window-log (correct)
        └── HybridRateLimiter.java      ← local negative-cache + Redis
```

## How to read

| Goal | Read |
|---|---|
| I have an interview tomorrow | [11_interview_guide.md](docs/11_interview_guide.md) → [03_algorithms.md](docs/03_algorithms.md) → walk the Java files |
| Starting from scratch | docs in order: 01 → 12 |
| Just want the algorithms | [03_algorithms.md](docs/03_algorithms.md) + the `algorithms/` directory |
| Just the distributed/Redis part | [06_distributed_design.md](docs/06_distributed_design.md) + the `distributed/` directory |
| Building a real one at work | 01, 02, 06, 07, 09 — skip the interview-specific chapters |

## Reading the Java code

Every file follows the same convention:

1. **Class-level javadoc** — mechanics, pros, cons, when to use, thread-safety notes.
2. **A `WRONG approach` block** on the critical method — shows the naive implementation and *why it's broken* (race condition, missing TTL, etc.).
3. **The correct implementation** below it.
4. **Inline Redis commands** as comments above each Jedis call, so you can map Java → Redis without context-switching.

If you read only one file, read [`distributed/RedisAtomicRateLimiter.java`](src/main/java/org/designlab/ratelimiter/distributed/RedisAtomicRateLimiter.java) — it captures the atomicity story that the interview turns on.

## Building

```bash
# From design-lab/ root (NOT the workspace root):
./gradlew :rate-limiter:compileJava
```

If you see `Could not find org.infra:infra-redis:1.0.0`, you haven't published Infra-Core to your local Maven repo yet. From `Infra-Core/` (not here):

```bash
./gradlew clean build publishToMavenLocal
```

Then retry the compile.

## What's NOT here

These were deliberately omitted to keep the focus on system-design learning:

- **No tests.** The code is for reading, not running in CI. If you want to play with behaviour, write a quick `main()` against a local Redis (`docker run -p 6379:6379 redis`).
- **No Spring annotations.** Plain Java. Spring is available transitively (via Infra-Core's parent build) but unused here — the value is reading the algorithm, not the framework.
- **No production polish.** No metrics, no structured logging, no graceful shutdown. Real implementations would have all of these — they'd obscure the algorithm.
- **No `JedisClientFactory` wrapper in infra-redis.** Module just exposes Jedis. A wrapper goes in when a second module needs Redis too.

## Cross-references

Reading this module in isolation works, but it's part of the broader `design-lab` workspace. See:
- Workspace-level `CLAUDE.md` — rules and conventions.
- `Infra-Core/modules/infra-redis/README.md` — the Jedis library this module consumes.
