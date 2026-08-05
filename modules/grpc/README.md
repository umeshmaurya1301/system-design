# gRPC — Hands-On Course (Beginner → Production)

A build-along course that teaches gRPC + Protocol Buffers from first principles,
always compared against the REST/JSON mental model. One lesson at a time.

> **How to use this:** read the current lesson, run/experiment, then continue to
> the next. Each lesson is self-contained and builds on the previous one.

---

## Module conventions (how this fits the repo)

- This is a single `design-lab` Gradle subproject: `modules/grpc/` (registered in
  `settings.gradle.kts` as `:grpc`). It matches the repo's **one-module-per-problem** rule.
- The multiple gRPC "services" (user / order / payment / client) from the course plan
  live **inside** this module as separate packages / source sets, introduced as we build
  them — **not** as six top-level design-lab modules.
- Lessons are persisted as docs under `docs/` so you can re-read them offline.

---

## Syllabus (learning order)

| # | Lesson | File | Status |
|---|--------|------|--------|
| 1 | Why gRPC? Problems with REST for service-to-service | [docs/01_why_grpc.md](docs/01_why_grpc.md) | ✅ |
| 2 | HTTP/1.1 limitations | [docs/02_http1_limitations.md](docs/02_http1_limitations.md) | ✅ |
| 3 | Introduction to HTTP/2 | [docs/03_http2_intro.md](docs/03_http2_intro.md) | ✅ |
| 4 | What is Protocol Buffers? | [docs/04_what_is_protobuf.md](docs/04_what_is_protobuf.md) | ✅ |
| 5 | Messages, field numbers, wire format | [docs/05_wire_format.md](docs/05_wire_format.md) | ✅ |
| 6 | Serialization & data types | [docs/06_data_types.md](docs/06_data_types.md) | ✅ |
| 7 | **gRPC vs REST — working code, all 4 RPC types, measured** | [docs/07_grpc_vs_rest_working_code.md](docs/07_grpc_vs_rest_working_code.md) | ✅ |
| 8 | Services & RPC definitions | covered at working depth in lesson 7 | 🟡 |
| 9 | Code generation + generated Java classes | covered at working depth in lesson 7 | 🟡 |
| 10 | ManagedChannel & stub types | covered at working depth in lesson 7 | 🟡 |
| 11 | Unary RPC | covered at working depth in lesson 7 | 🟡 |
| 12 | Server streaming | covered at working depth in lesson 7 | 🟡 |
| 13 | Client streaming | covered at working depth in lesson 7 | 🟡 |
| 14 | Bidirectional streaming | covered at working depth in lesson 7 | 🟡 |
| — | Enums, oneof, maps, nested messages | _(pending — only `enum` is covered so far)_ | ⏳ |
| 15 | Metadata, deadlines, status codes | _(pending — only status codes covered)_ | ⏳ |
| 16 | Interceptors | _(pending)_ | ⏳ |
| 17 | Auth, TLS, mTLS | _(pending)_ | ⏳ |
| 18 | Reflection & health checks | _(pending)_ | ⏳ |
| 19 | Retries, keep-alive, compression | _(pending)_ | ⏳ |
| 20 | Load balancing & production deployment | _(pending)_ | ⏳ |
| 21 | Performance tuning + end-to-end project | _(pending)_ | ⏳ |

Legend: ✅ done · 🟡 working knowledge delivered in lesson 7, deep-dive lesson still owed · ⏳ pending

> **Note on ordering.** Lesson 7 deliberately jumps ahead of the original plan. Rather than four
> more theory lessons before any code ran, it stands up a working gRPC server + REST twin and
> compares them. Topics 8–14 are therefore usable-but-not-exhausted: you can write all four RPC
> types now, but the dedicated lessons (backpressure, flow control, error propagation in streams,
> `oneof`/`map`/nested messages) are still owed.

Type **NEXT** in chat to unlock the following lesson.

---

## Quick start

```bash
cd design-lab
./gradlew :grpc:bootRun
```

Runs both servers in one JVM — REST/JSON on **8082**, gRPC on **9090** — then prints the four RPC
type demos and a measured REST-vs-gRPC comparison. Headline result: the same user record is
**144 bytes as JSON, 68 bytes as protobuf (2.12x smaller)**.

> The repo's `design-lab/gradle.properties` pins the Gradle daemon to JDK 21. The machine default
> is JDK 25 and Gradle 8.13 will not run on it.

---

## Prerequisites assumed

Strong: Java, Spring Boot, REST, JSON, JPA, Kafka, microservices, distributed systems.
New (this course teaches): protobuf, gRPC, HTTP/2 internals, streaming RPC, stubs, channels, code generation.
