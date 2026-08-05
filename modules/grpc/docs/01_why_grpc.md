# Lesson 1 — Why gRPC? (and why REST/JSON hurts for service-to-service)

> Goal of this lesson: understand the *engineering problem* gRPC was invented to
> solve, before you ever see a single line of protobuf. If you don't feel the
> pain, the solution will look like pointless ceremony.

---

## 1. Theory — what gRPC actually is

**gRPC** is a framework for calling a function that lives in *another process on
another machine* as if it were a local method call.

That idea has a name that predates gRPC by decades: **RPC — Remote Procedure Call.**
The dream of RPC: you write

```java
User u = userService.getUser(42);
```

and you *don't care* that `userService` is actually a program running in another
datacenter. The framework hides the network.

gRPC is Google's modern take on RPC. Three concrete technology choices define it:

1. **Protocol Buffers** (protobuf) — the language you use to *describe* your data
   and your service methods, and the binary format used on the wire.
2. **HTTP/2** — the transport protocol underneath (not HTTP/1.1).
3. **Generated code** — from your protobuf description, a compiler generates the
   client and server plumbing in your language (Java, Go, Python, etc.).

> **Name origin (verified):** gRPC came out of Google and was open-sourced in 2015.
> Internally Google had a system called **Stubby**; gRPC is the public evolution of
> that idea. "gRPC" is officially a recursive acronym ("gRPC Remote Procedure Calls").

You already know RPC in spirit — a Kafka `send()`, a JPA `repository.findById()`,
even a REST call via `RestTemplate`/`WebClient` — these all *feel* like local calls
but cross a boundary. gRPC is a framework built specifically to make the
**service-to-service** boundary fast, typed, and streaming-capable.

---

## 2. Why does it exist? (the engineering problem)

Picture a microservice system you'd actually build: `order-service` needs the
customer's details, so it calls `user-service`. In a REST/JSON world you do:

```
order-service ──HTTP/1.1 POST /users/42──▶ user-service
             ◀──── 200 OK  {"id":42,...} ──
```

This works. So what's the problem? Four of them, and they compound at scale.

### Problem 1 — JSON is expensive to produce and parse, on *every* call

Every internal call does this dance:

```
Java object ─(serialize)▶ JSON text ─(bytes)▶ network ─▶ JSON text ─(parse)▶ Java object
```

- JSON is **text**. The number `1000000` travels as 7 characters (7 bytes),
  plus the field name `"amount":` as *more* text. Field names are repeated in
  **every** message.
- Serializing to text and parsing text back is **CPU work**. At Google/Netflix
  scale — millions of internal calls per second — that CPU is real money and real latency.

For a *browser-facing* API, JSON's human-readability is worth it. For
**machine-to-machine** internal calls, no human ever reads the payload — you're
paying for readability nobody uses.

### Problem 2 — No real contract; the schema lives in tribal knowledge

With REST/JSON, what stops `order-service` from breaking when `user-service`
renames a field? Usually: nothing enforced by the compiler.

- The "contract" is a Swagger/OpenAPI doc that humans keep in sync by discipline.
- A typo `"emailAddress"` vs `"email"` fails **at runtime**, in production, as a
  `null`, not at compile time.
- Types are loose: is `"amount": 100` an int? A string? Cents or dollars? JSON
  won't tell you.

gRPC forces you to write the contract *first* in a `.proto` file, and both sides
generate code from it. A rename becomes a **compile error**, not a 2 a.m. page.

### Problem 3 — HTTP/1.1 can't multiplex; connections are a bottleneck

HTTP/1.1 sends **one request per connection at a time** (head-of-line blocking).
To do many concurrent internal calls you open many TCP connections or wait in
line. At high fan-out (one request triggering dozens of downstream calls) this is
painful. gRPC runs on **HTTP/2**, which multiplexes many concurrent calls over a
**single** long-lived connection. (Lessons 2–3 dissect exactly why.)

### Problem 4 — REST has no first-class *streaming*

In REST, a call is one request → one response. If `payment-service` wants to push
a *stream* of transaction updates to a client, you bolt on WebSockets, SSE, or
long-polling — separate tech, separate mental model. gRPC makes streaming a
**native RPC type** (server-streaming, client-streaming, bidirectional). Same
tooling, same generated stubs.

> **The one-line "why":** gRPC exists because for *internal, high-volume,
> strongly-typed, sometimes-streaming* service-to-service traffic, REST+JSON+HTTP/1.1
> pays a tax (CPU, bytes, connections, lost type-safety, no streaming) that you
> don't have to pay.

---

## 3. REST comparison (side by side)

```
        REST / JSON                         gRPC / Protobuf
        ───────────                         ───────────────
  POST /users/42                       rpc GetUser(GetUserRequest)
        │                                        │
   hand-written controller             .proto contract (source of truth)
        │                                        │
   JSON  {"id":42,"name":"Ann"}        binary protobuf  0x08 0x2A ...
   (text, self-describing, verbose)    (compact, schema-driven, opaque)
        │                                        │
   HTTP/1.1 (1 call per conn)          HTTP/2 (many calls, 1 conn, multiplexed)
        │                                        │
   parse JSON → POJO (runtime types)   deserialize → generated class (compile-time types)
        │                                        │
   Response body                       Response message + gRPC status code
```

| Dimension | REST / JSON | gRPC / Protobuf |
|---|---|---|
| Payload format | Text (JSON), human-readable | Binary (protobuf), compact/opaque |
| Contract | OpenAPI doc (by convention) | `.proto` file (enforced, generates code) |
| Type safety | Runtime (parse & pray) | Compile time (generated classes) |
| Transport | Usually HTTP/1.1 | HTTP/2 (multiplexed) |
| Streaming | Bolt-on (WebSocket/SSE) | Native (4 RPC modes) |
| Browser support | Native everywhere | Needs gRPC-Web proxy |
| Debuggability | `curl` + eyeballs | Needs tooling (`grpcurl`, reflection) |
| Best fit | Public / browser-facing APIs | Internal service-to-service |

**Trade-offs — gRPC is not free.** You give up: easy `curl` debugging, native
browser calls, and human-readable payloads. You buy: speed, smaller bytes,
enforced contracts, and streaming. **This is why big companies run both** —
REST at the public edge, gRPC between internal services.

---

## 4. Real-world analogy

**REST/JSON = mailing a handwritten letter.**
Every envelope re-writes the full address and salutation ("Dear ...,") in longhand.
Anyone can open it and read it (readable = great for debugging), but it's bulky and
slow to write and read, and there's no guarantee the recipient understands your
handwriting until they try.

**gRPC/Protobuf = a pre-printed customs form with numbered boxes.**
Both sender and receiver agreed on the form *in advance* (the `.proto`). Box 1 = ID,
Box 2 = name — so you don't write the labels, just the values. It's compact and
machine-scannable. The cost: you can't read it without the form's legend, and both
parties must hold the same form version.

**HTTP/2 multiplexing = a multi-lane highway vs. a one-lane road (HTTP/1.1).**
One-lane: cars (requests) queue single file. Multi-lane on one road (one TCP
connection): many cars travel at once without a new road per car.

---

## 5. Internal working (high-level preview)

You won't build this yet, but here's the journey a single call takes. We'll zoom
into each box in later lessons.

```
[order-service JVM]                                   [user-service JVM]

  userStub.getUser(req)        ← your code calls a generated STUB
        │
        ▼
  Protobuf serializer          ← turns the request object into compact BINARY
        │
        ▼
  ManagedChannel (HTTP/2)      ← long-lived connection, reused across calls
        │
        ▼
  HTTP/2 frames  ──────── network ────────▶  HTTP/2 frames
                                                    │
                                                    ▼
                                          Protobuf deserializer
                                                    │
                                                    ▼
                                          generated ServiceImplBase
                                                    │
                                                    ▼
                                          your business method → DB
                                                    │
                                          (response travels back the same way)
```

Key vocabulary seeded here (defined properly later): **Stub** (client-side proxy
object), **ManagedChannel** (the reusable HTTP/2 connection), **serializer /
deserializer** (protobuf ↔ Java object), **ServiceImplBase** (generated server base
class you extend).

---

## 6. Generated code — _N/A this lesson_

No protobuf compiled yet, so nothing is generated. This section becomes central
from the Code-Generation lesson onward, where every generated class
(`User.java`, `UserServiceGrpc.java`, builders, descriptors) is dissected.

---

## 7. Project code — _N/A this lesson_

Lesson 1 is deliberately code-free. The module's `build.gradle.kts` is minimal on
purpose (no protobuf plugin yet). We add real code, with full explanation, starting
at the protobuf lessons.

---

## 8. Folder structure (so far)

```
design-lab/modules/grpc/
├── build.gradle.kts     ← intentionally minimal; protobuf wiring added later
├── README.md            ← course syllabus & progress tracker
└── docs/
    └── 01_why_grpc.md   ← this lesson
```

Why this shape: it mirrors the sibling study modules (`consistent-hashing`,
`rate-limiter`) — docs drive the learning, code arrives when a lesson needs it.

---

## 9. Execution flow — the mental switch

```
REST mindset:   "I make an HTTP request to a URL and parse a response."
gRPC mindset:   "I call a METHOD on a typed stub; the network is an implementation detail."
```

The single most important shift: in gRPC you stop thinking in **URLs, verbs, and
JSON bodies** and start thinking in **service methods and typed messages**, defined
once in a `.proto` file that generates both sides.

---

## 10. Code walkthrough — _N/A this lesson_ (no code yet)

---

## 11. Experiments (do these before typing NEXT)

You don't need gRPC installed for these — they build intuition for the *problem*.

1. **Measure JSON's overhead.** Take a realistic object (say a `User` with id,
   name, email, 5 fields). Write it as JSON. Count the bytes. Now count how many of
   those bytes are field *names* and punctuation (`"`, `{`, `:`, `,`) vs. actual
   values. That wasted ratio is roughly what protobuf deletes.
2. **Break a REST contract on paper.** Rename `email` → `emailAddress` in a
   producer's JSON but not the consumer. Ask: *when* does this fail? (Answer:
   runtime, in prod.) That's the failure gRPC moves to compile time.
3. **Count field-name repetition.** Imagine a 10,000-element array of that `User`.
   How many times does the string `"email"` appear on the wire in JSON? (10,000.)
   In protobuf? (Zero — fields are numbered, not named, on the wire.)
4. **List where you'd want streaming** in a system you know (live prices, logs,
   chat, progress bars) and note how you'd hack it today (WebSocket/SSE/poll).

---

## 12. Interview questions

**Beginner**

- *Q: What is gRPC in one sentence?* A framework for calling a method on a remote
  service as if it were local, using Protocol Buffers for the contract/serialization
  and HTTP/2 for transport, with client/server code generated from a `.proto` file.
- *Q: Name gRPC's two core technology choices.* Protocol Buffers (IDL + binary
  wire format) and HTTP/2 (transport).

**Intermediate**

- *Q: Why is gRPC usually preferred for internal service-to-service calls but not
  for public browser APIs?* Internally you get compact binary payloads, enforced
  typed contracts, HTTP/2 multiplexing, and native streaming — all valuable at high
  volume. Browsers can't speak raw gRPC (need a gRPC-Web proxy), payloads aren't
  human-readable, and `curl`-style debugging is harder, so the public edge often
  stays REST.
- *Q: Give two concrete costs of JSON that protobuf removes.* (1) Repeated,
  text-encoded field names in every message; (2) CPU cost of text serialization/parsing.

**Senior**

- *Q: A team says "we'll just gzip our JSON, that fixes the size argument." Rebut.*
  Compression shrinks bytes on the wire but adds CPU on both ends and does nothing
  for the *type-safety* and *contract-enforcement* problems, nor for HTTP/1.1
  head-of-line blocking, nor for native streaming. protobuf addresses size *and*
  those; gzip addresses only size, while adding CPU.
- *Q: When would you NOT choose gRPC?* Public/browser-facing APIs, when
  human-debuggability and broad tooling (curl, browser devtools) matter more than
  throughput; third-party integrations where partners expect REST; or trivially
  small/low-traffic services where the tooling overhead isn't worth it.

**Staff**

- *Q: You're designing a platform with 200 microservices. Argue for a gRPC-internal
  / REST-edge topology, and name the cross-cutting concerns you must now own.*
  Internal gRPC buys throughput, typed contracts (schema registry via `.proto`),
  multiplexing, and streaming; a REST/gRPC-Web gateway at the edge preserves browser
  and partner compatibility. New concerns you now own centrally: `.proto` versioning
  & backward/forward compatibility policy, a schema repo and codegen pipeline in CI,
  load balancing that understands HTTP/2 (L7, not L4, or client-side LB), deadlines &
  retries as defaults, mTLS between services, and observability (interceptors for
  tracing/metrics since you lost easy HTTP log readability).

---

## 13. Common mistakes (beginner traps this lesson pre-empts)

- **"gRPC is just REST with extra steps."** No — it changes the wire format
  (binary), the transport (HTTP/2), and the contract model (generated from `.proto`).
- **Trying to `curl` a gRPC endpoint.** It won't work like REST; you need
  `grpcurl` + reflection (later lesson). Beginners conclude "it's broken."
- **Using gRPC for a public browser API and being surprised browsers can't call it.**
  Browsers need gRPC-Web + a proxy.
- **Assuming gRPC is always faster.** For tiny, low-traffic, human-debugged
  endpoints the operational overhead can outweigh the wins. It's a *fit* decision.

---

## 14. Best practices (industry / Google guidance)

- **REST at the edge, gRPC between internal services** is the mainstream pattern.
- **The `.proto` is the source of truth** — design the contract first, generate both
  sides, never hand-edit generated code.
- **Adopt gRPC for the reasons that apply to you** (typing, streaming, throughput),
  not as cargo-cult. Name the specific pain you're removing.

---

## 15. Summary

- gRPC = modern RPC: call remote methods like local ones.
- Three pillars: **Protocol Buffers** (contract + binary wire format), **HTTP/2**
  (multiplexed transport), **code generation** (typed stubs both sides).
- It exists because REST/JSON/HTTP-1.1 taxes internal service-to-service traffic on
  four fronts: **payload size/CPU**, **weak/loose contracts**, **no multiplexing**,
  **no native streaming**.
- It's a trade-off, not a free win: you lose easy `curl`/browser/readability, you gain
  speed, typing, and streaming. Hence **REST-edge + gRPC-internal** in real systems.

---

**Next up (Lesson 2):** *HTTP/1.1 limitations* — we'll dissect head-of-line
blocking, connection-per-request, and why they specifically hurt microservice
fan-out, setting up why HTTP/2 exists.

Type **NEXT** to continue.
