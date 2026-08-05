# Lesson 7 — gRPC vs REST, with working code

The first six lessons were theory. This one is the module's first **runnable** lesson: a single
Spring Boot app that stands up **both** a gRPC server and a REST server over the **same data
store**, then measures them against each other.

> **Why the same store matters.** If the gRPC path and the REST path read different data or do
> different work, any number you measure is meaningless. Both sides here read `UserStore` and do an
> equivalent amount of mapping at the edge, so what is left is the protocol and the encoding.

---

## 1. Run it

```bash
cd design-lab
./gradlew :grpc:bootRun
```

Two servers come up in one JVM:

| Server | Port | Protocol |
|--------|------|----------|
| Tomcat (`UserRestController`) | 8082 | REST/JSON over HTTP/1.1 |
| gRPC (`UserGrpcService`) | 9090 | protobuf over HTTP/2 |

Two runners then execute: `FourRpcTypesDemo`, then `RestVsGrpcComparison`. Both servers stay up
afterwards, so you can poke at the REST side by hand:

```bash
curl http://localhost:8082/api/users/1
curl "http://localhost:8082/api/users?plan=PRO&limit=5"
```

> **Toolchain note.** `design-lab/gradle.properties` pins the Gradle daemon to JDK 21. The machine
> default is JDK 25, and Gradle 8.13 refuses to run on it. Without that pin `./gradlew` fails
> before it does anything.

---

## 2. The contract is the source of truth

Everything starts from [`src/main/proto/user.proto`](../src/main/proto/user.proto). At build time
`protoc` turns it into Java under `build/generated/source/proto/main/`:

```
java/org/designlab/grpc/proto/User.java              <- message classes (immutable + builders)
java/org/designlab/grpc/proto/Plan.java              <- enum
grpc/org/designlab/grpc/proto/UserServiceGrpc.java   <- service base class + stubs
```

This is the structural difference from REST, and it is worth stating plainly in an interview:

- **REST**: the contract is a document (OpenAPI, a wiki page, a Slack thread). Nothing stops the
  server from renaming a field. The client discovers it in production.
- **gRPC**: the contract is a compiler input. `UserGrpcService` `@Override`s methods generated from
  the `.proto`. Change the RPC signature and the server **stops compiling**. Regenerate the client
  and it stops compiling too. The failure moves from runtime to build time.

### Field numbers vs field names

```proto
message User {
  int64  id   = 1;
  string name = 2;   // "2" is the identity on the wire. "name" is not transmitted at all.
}
```

Consequences you should be able to recite:

- Renaming `name` → `full_name` is **free and wire-compatible**. In JSON it breaks every client.
- Changing `= 2` to `= 7` is **breaking**, even though nothing else changed.
- Deleting a field means `reserved 2;` so nobody reuses the number later.

---

## 3. The four RPC types

The whole gRPC calling model is `stream` on the request side, the response side, both, or neither.

| # | Shape | `.proto` | REST equivalent |
|---|-------|----------|-----------------|
| 1 | Unary | `rpc GetUser (GetUserRequest) returns (User)` | `GET /api/users/{id}` — clean 1:1 |
| 2 | Server streaming | `returns (stream User)` | none clean; SSE or N paginated round trips |
| 3 | Client streaming | `(stream CreateUserRequest)` | one POST with the whole batch buffered |
| 4 | Bidirectional | `(stream ...) returns (stream ...)` | **none** — WebSocket territory |

Real output from `FourRpcTypesDemo`:

```
  1. UNARY
  got: id=3 name=user-3 plan=PLAN_FREE tags=[region:apac, tier:free]
  missing id -> status=NOT_FOUND desc="no user with id 9999"

  2. SERVER STREAMING
  streamed #1: user-1 (PLAN_PRO)
  streamed #2: user-4 (PLAN_PRO)
  streamed #3: user-7 (PLAN_PRO)
  streamed #4: user-10 (PLAN_PRO)
  stream closed after 4 message(s)

  3. CLIENT STREAMING
  sent record 1
  sent record 2
  sent record 3
  summary: created=3 ids=[26, 27, 28] requestBytesSeen=144

  4. BIDIRECTIONAL STREAMING
  -> [client] hello
  <- [server] ack #1 for: "hello"
  -> [client] how does multiplexing work?
  <- [server] ack #2 for: "how does multiplexing work?"
  -> [client] bye
  <- [server] ack #3 for: "bye"
  <- [server] closing after 3 message(s)
```

Note the interleaving in #4 — replies arrive while the client is still sending. That is two
independent streams multiplexed over one connection, and it is the pattern REST genuinely cannot
express.

### `StreamObserver`: the one API to understand

Every server method receives a `StreamObserver<T> responseObserver` with three calls:

- `onNext(v)` — emit one message (once for unary, N times for streaming)
- `onCompleted()` — close successfully. **Mandatory.** Forget it and the client hangs until its
  deadline fires.
- `onError(t)` — terminate with a status. Mutually exclusive with `onCompleted()`.

For **client** and **bidirectional** streaming the shape inverts: the server method *returns* a
`StreamObserver` that gRPC calls once per inbound message. Read
[`UserGrpcService.createUsers`](../src/main/java/org/designlab/grpc/server/UserGrpcService.java) —
the inversion is the part people get wrong first.

### Stub types

| Stub | Created by | Supports |
|------|-----------|----------|
| Blocking | `UserServiceGrpc.newBlockingStub(channel)` | unary (returns value), server streaming (returns `Iterator`) |
| Async | `UserServiceGrpc.newStub(channel)` | all four |
| Future | `UserServiceGrpc.newFutureStub(channel)` | unary only |

Blocking stubs cannot do client or bidirectional streaming, because those require writing while
also reading.

### `ManagedChannel` is not a socket

It is closer to a connection pool: expensive to create, thread-safe, shared, and meant to live for
the application's lifetime. It owns name resolution, load balancing, reconnect-with-backoff, and
HTTP/2 multiplexing. **Creating a channel per request is the most common gRPC performance bug** —
it is the one thing to check first when someone reports "gRPC is slow."

---

## 4. Measured: payload size

This is the portable, trustworthy result. Same logical record, both encodings:

```
  JSON     : 144 bytes
  protobuf : 68 bytes
  protobuf is 52.8% smaller (2.12x)
```

The JSON:

```json
{"id":3,"name":"user-3","email":"user3@designlab.example","plan":"FREE","tags":["region:apac","tier:free"],"createdAtEpochMillis":1750000000003}
```

The protobuf, byte for byte:

```
08 03 12 06 75 73 65 72 2d 33 1a 17 75 73 65 72 33 40 64 65 73 69 67 6e 6c 61 62 2e 65 78 61 6d
70 6c 65 20 01 2a 0b 72 65 67 69 6f 6e 3a 61 70 61 63 2a 09 74 69 65 72 3a 66 72 65 65 30 83 b8
83 a1 f7 32
```

Decode the first few bytes yourself — this is exactly the wire format from Lesson 5:

| Bytes | Meaning |
|-------|---------|
| `08` | tag: field 1 (`id`), wire type 0 (varint) → `(1 << 3) \| 0` |
| `03` | value `3` |
| `12` | tag: field 2 (`name`), wire type 2 (length-delimited) → `(2 << 3) \| 2` |
| `06` | length 6 |
| `75 73 65 72 2d 33` | `"user-3"` |
| `20 01` | field 4 (`plan`), varint `1` = `PLAN_FREE` |

Where the savings come from:

1. **No field names.** `"createdAtEpochMillis"` costs 22 bytes in *every* JSON message; in protobuf
   it is field number 6 in a single tag byte.
2. **Varint integers**, not decimal digit strings. `1750000000003` is 13 characters of JSON text
   versus 6 bytes of varint.
3. **No structural punctuation** — no `{`, `}`, `"`, `:`, `,`. The schema already tells both sides
   the shape, so the shape does not need transmitting.

The ~2x ratio is representative for small records with short field names. It **widens** with longer
field names and numeric-heavy payloads, and **narrows** for payloads dominated by long free-text
strings, since a string's bytes cost the same in both formats.

---

## 5. Measured: latency — and why you should not quote it

```
                    p50        p90        p99
  REST/JSON   2030.0 us  2718.7 us  4200.7 us
  gRPC        1400.4 us  2084.8 us  4111.7 us
```

gRPC came out ahead at p50 on this run. **Do not put this number in an interview answer**, for
three reasons the runner itself prints:

- **Loopback means ~0 network RTT** — which is exactly where gRPC's smaller payloads and HPACK
  header compression would earn their keep. This benchmark removes gRPC's main advantage.
- **500 iterations is not steady-state JVM measurement.** This is not JMH; there is no fork, no
  proper dead-code elimination guard.
- **Tomcat vs Netty threading differences** are folded into the delta, and those are server
  architecture, not protocol.

The defensible claim is **mechanistic, not numeric**: gRPC avoids per-call connection setup, keeps
one multiplexed HTTP/2 connection, does not re-send headers on every call, and parses binary rather
than text. Those properties predict a widening advantage as RTT and call volume grow. Say *that*,
and note you would measure the real thing with JMH across a real network.

---

## 6. Where each one actually wins

|  | REST/JSON | gRPC |
|--|-----------|------|
| Contract | OpenAPI, optional, drifts | `.proto`, compiler-enforced |
| Payload | JSON text, self-describing | protobuf binary, schema-driven |
| Transport | usually HTTP/1.1 | HTTP/2, always |
| Streaming | unary only (SSE/WS to fake it) | 4 shapes, native |
| Browser support | native, universal | needs grpc-web + a proxy |
| Human debuggable | `curl` + eyes | needs `grpcurl` + reflection |
| Cross-language clients | hand-written per language | generated from one `.proto` |
| Caching | mature HTTP cache stack | essentially none |
| Errors | HTTP status + ad-hoc body | typed status codes |
| Schema evolution | convention + discipline | field numbers, `reserved` |

**Rule of thumb:** gRPC for internal service-to-service, especially high-volume or streaming. REST
for public APIs, browser clients, and anywhere third parties integrate without your toolchain.

### Be honest about gRPC's costs

An answer that only lists gRPC's advantages reads as inexperience. The real ones:

- **Browsers cannot speak gRPC natively.** grpc-web plus a proxy (Envoy) is a genuine operational
  tax. A public API is almost always REST.
- **Debuggability drops.** You cannot `curl` it or read a packet capture with your eyes. You need
  `grpcurl` and server reflection enabled.
- **HTTP caching is gone.** No CDN, no `ETag`, no intermediary caching. If your read path leans on
  HTTP caching, gRPC removes that lever.
- **L7 load balancers need work.** HTTP/2 multiplexes many calls onto one long-lived connection, so
  connection-level balancing pins traffic to one backend. You need a gRPC-aware proxy or
  client-side load balancing.
- **Build complexity.** A codegen step in every consuming language, plus `.proto` distribution and
  versioning.

---

## 7. Interview questions

**Q: Why is gRPC faster than REST?**
Two separate mechanisms, and say which you mean. *Encoding:* protobuf is binary and schema-driven,
roughly 2x smaller here with no field names or punctuation, and cheaper to parse than JSON.
*Transport:* HTTP/2 gives one multiplexed connection with no per-call handshake and HPACK header
compression, versus HTTP/1.1 re-sending headers per request. Then add the honest caveat: on
loopback the gap is small; the advantage scales with RTT and call volume.

**Q: When would you NOT use gRPC?**
Public APIs, browser clients, anything needing HTTP caching or CDN, and teams where the codegen
step is not worth it. See the cost list above.

**Q: What happens if the client and server have different `.proto` versions?**
Unknown fields are preserved, not rejected. Unknown enum values decode as `UNRECOGNIZED` rather
than failing. So adding a field is safe in both directions. What breaks: changing a field's number,
changing its type incompatibly, or reusing a deleted number — which is what `reserved` prevents.

**Q: Why does proto3 make you write `PLAN_UNSPECIFIED = 0`?**
proto3 scalar and enum fields have no "absent" state on the wire; unset decodes as the zero value.
If `0` meant `FREE` you could never distinguish "on the free plan" from "sender never set this."
The explicit zero sentinel keeps that distinction available.

**Q: What is a `ManagedChannel` and how many should you have?**
A connection pool abstraction with name resolution, load balancing, and reconnection — not a
socket. One per target service, for the app's lifetime. Per-request channels are a classic bug.

---

## 8. Files in this lesson

```
modules/grpc/
├── build.gradle.kts                        protobuf plugin + grpc deps, versions explained
├── src/main/proto/user.proto               THE CONTRACT — 4 RPC types, enum, field numbers
└── src/main/java/org/designlab/grpc/
    ├── GrpcVsRestApplication.java          entry point; ManagedChannel + RestTemplate beans
    ├── store/
    │   ├── PlanTier.java                   domain enum (deliberately not the proto enum)
    │   ├── UserRecord.java                 transport-neutral record
    │   └── UserStore.java                  shared, deterministically seeded
    ├── rest/
    │   ├── UserDto.java, CreateUserDto.java, BulkCreateSummaryDto.java
    │   └── UserRestController.java         the REST control group
    ├── server/
    │   ├── UserGrpcService.java            all 4 RPC types implemented
    │   └── GrpcServerLifecycle.java        starts/stops the gRPC server with the context
    └── client/
        ├── FourRpcTypesDemo.java           exercises all 4 shapes
        └── RestVsGrpcComparison.java       measured size + latency, with caveats
```

---

## 9. Experiments

1. **Break the contract.** Change `name = 2` to `name = 7` in `user.proto`, rebuild, and watch the
   payload change. Then change only the *name* to `full_name` and confirm the bytes are identical.
2. **Delete `onCompleted()`** from `getUser` and see the client hang — then add a deadline
   (`blockingStub.withDeadlineAfter(1, TimeUnit.SECONDS)`) and watch it fail cleanly with
   `DEADLINE_EXCEEDED`.
3. **Make the payload text-heavy.** Give each user a 500-character bio and re-run. The 2.12x ratio
   should shrink — long strings cost the same in both encodings.
4. **Stream more.** Raise the `ListUsers` limit to all 25 users and compare against fetching the
   same 25 via `GET /api/users`.
5. **Kill the server mid-chat** and observe which `StreamObserver` callback fires on the client.

---

## 10. Summary

- The `.proto` is a **compiler input**, not documentation. Contract violations become build errors.
- Field **numbers** are wire identity; field **names** are free to change.
- Four RPC shapes; REST natively expresses one. Bidirectional streaming has no REST analogue.
- `StreamObserver` is the whole server API — and it **inverts** for client/bidi streaming.
- `ManagedChannel` is a long-lived pool, one per target service.
- Measured here: **144 bytes JSON vs 68 bytes protobuf, 2.12x smaller.** Trust that ratio.
- Measured latency on loopback is **not** evidence. Argue the mechanism instead.
- gRPC's costs are real: no browsers, no HTTP caching, harder debugging, L7 LB complexity.
