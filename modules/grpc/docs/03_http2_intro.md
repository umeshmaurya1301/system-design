# Lesson 3 — Introduction to HTTP/2 (the transport gRPC is built on)

> Goal: understand HTTP/2's core mechanics — **binary framing, streams,
> multiplexing, HPACK, flow control** — and map each one directly onto the five
> HTTP/1.1 limits from Lesson 2, so you see exactly how gRPC gets its powers.
> Every gRPC feature (unary, streaming, deadlines, metadata) is HTTP/2 underneath.

---

## 1. Theory — what HTTP/2 actually is

HTTP/2 keeps the **same semantics** as HTTP/1.1 — methods (GET/POST), status codes
(200/404), headers, request/response — but **completely changes how bytes move on
the wire**. Three sentences capture it:

1. HTTP/2 is **binary**, not text: everything is split into **frames** (small,
   length-prefixed binary packets), not human-readable lines.
2. Frames belong to **streams**: a stream is an independent, bidirectional
   conversation identified by a numeric **stream ID**, living inside one TCP
   connection.
3. Many streams are **multiplexed** — their frames are interleaved — over a
   **single** TCP connection, and completed in **any order**.

> Verified history: HTTP/2 was standardized in **2015** (RFC 7540, later revised by
> RFC 9113). It grew out of Google's experimental protocol **SPDY**. gRPC — also from
> Google, same year — was designed to ride on it.

### The layer cake

```
HTTP/1.1:   [ request/response semantics ]  directly as text on  [ TCP ]

HTTP/2:     [ request/response semantics ]        ← same meaning
            [ HTTP/2 framing layer: FRAMES + STREAMS + HPACK ]   ← NEW
            [ TCP ]
```

The new middle layer is the whole point. Let's open it up.

### Frames — the atomic unit

Every byte in HTTP/2 travels inside a frame with a small header:
`length | type | flags | stream-id`. The important **frame types**:

| Frame | Purpose |
|---|---|
| `HEADERS` | Carries request/response headers (HPACK-compressed) for a stream |
| `DATA` | Carries the body/payload bytes for a stream |
| `SETTINGS` | Connection-level config exchanged at startup (e.g. max streams, window size) |
| `WINDOW_UPDATE` | Flow control — "you may send me N more bytes" |
| `RST_STREAM` | Cancel/abort a single stream (without killing the connection) |
| `PING` | Liveness/RTT check (this is what gRPC keep-alive uses) |
| `GOAWAY` | "I'm shutting this connection down, don't start new streams" |
| `PUSH_PROMISE` | Server push (see the honest caveat below) |

Mental model: an HTTP request in HTTP/2 = **one `HEADERS` frame** (the headers) +
**zero or more `DATA` frames** (the body), all tagged with the same stream ID.

### Streams — independent conversations sharing one pipe

A **stream** is a numbered, bidirectional sequence of frames. Rules that matter:

- Each request/response pair runs on its **own stream ID**.
- **Client-initiated streams use odd IDs, server-initiated use even IDs**; **stream 0
  is reserved** for connection-level control frames.
- Streams are **independent**: stream 3's frames don't block stream 5's. The receiver
  reassembles each stream by its ID.

### Multiplexing — the headline feature

Because frames carry a stream ID, the client can **interleave** frames from many
streams on one connection, and the server can respond **out of order**:

```
One TCP connection, frames interleaved on the wire (time ──▶):

  [S3 HEADERS][S5 HEADERS][S3 DATA][S7 HEADERS][S5 DATA(done)][S3 DATA(done)][S7 DATA]
       │           │                                  │              │
   request A   request B                          B finishes     A finishes
                                                   FIRST          second

  Receiver demultiplexes by stream-id → three concurrent, independently-completing calls.
```

This is the single biggest change from HTTP/1.1: **one connection now carries
hundreds of concurrent, independent requests**, each finishing whenever it's ready.

### HPACK — header compression

HTTP/2 compresses headers with **HPACK** (RFC 7541). Two mechanisms:

- A **static table** of ~61 common header name/value pairs (`:method: GET`,
  `:status: 200`, …) referenced by a small index number instead of full text.
- A **dynamic table**: headers you've *already sent* on this connection are remembered,
  so re-sending `authorization: Bearer <token>` becomes a **tiny index reference**
  instead of the full string. Plus Huffman coding for literals.

Net effect: the repeated, verbose headers that plagued HTTP/1.1 (Limit D) shrink to a
few bytes after the first send.

### Flow control — don't drown the receiver

HTTP/2 has **per-stream and per-connection flow control** via `WINDOW_UPDATE`
frames. Each side advertises a **window** (how many bytes it's willing to receive);
the sender must not exceed it and waits for `WINDOW_UPDATE` to send more. This lets a
slow consumer on one stream throttle *just that stream* without stalling others — and
it's exactly what makes **streaming RPCs** behave under backpressure (later lessons).

### Server push — the honest caveat

HTTP/2 defined **server push** (`PUSH_PROMISE`): the server proactively sends
resources the client didn't ask for. In practice it was hard to use well and has been
**effectively abandoned** — notably, **Chrome removed HTTP/2 push support**. **gRPC
does not use HTTP/2 server push** for its streaming. gRPC streaming is built on plain
`DATA` frames flowing over time on a normal stream — not on `PUSH_PROMISE`. Don't
conflate the two.

---

## 2. Why does it exist? — HTTP/2 answers Lesson 2 point-for-point

| Lesson-2 HTTP/1.1 limit | HTTP/2 mechanism that removes it |
|---|---|
| **A** — one in-flight request per connection | **Multiplexing**: many streams concurrently on one connection |
| **B** — pipelining HOL (in-order responses) | **Streams + stream IDs**: responses complete **out of order**, matched by ID |
| **C** — concurrency needs many connections | **One connection** carries hundreds of streams → far fewer sockets/handshakes |
| **D** — verbose, repeated, uncompressed headers | **HPACK**: static/dynamic tables + Huffman → repeats become tiny indices |
| **E** — no native streaming | **DATA frames over time + flow control**: a stream can carry an ongoing sequence in either/both directions |

That last row is the seed of gRPC's four RPC modes (unary, server-streaming,
client-streaming, bidirectional) — all just patterns of `DATA` frames on a stream.

### The one HOL problem HTTP/2 does *not* fix (senior-level nuance)

HTTP/2 removes head-of-line blocking **at the HTTP layer** (streams are independent).
But all streams still share **one TCP connection**, and TCP guarantees in-order byte
delivery. If a single TCP packet is **lost**, TCP stalls **all** streams until that
packet is retransmitted — **TCP-level head-of-line blocking**. HTTP/2 can't fix this
because the blocking is below it, in TCP. This is precisely why **HTTP/3** exists: it
runs over **QUIC (on UDP)**, giving each stream independent loss recovery. gRPC today
is overwhelmingly HTTP/2; know that HTTP/3 is the next step and *why*.

---

## 3. REST comparison — the same call, two transports

```
REST over HTTP/1.1                        gRPC over HTTP/2
──────────────────                        ────────────────
POST /users  (text request line)          :method POST + :path /user.UserService/GetUser
Header lines re-sent in full each call     HPACK: first call full, rest = index refs
JSON body as text                          protobuf binary in DATA frames
1 request occupies the connection          1 request = 1 stream; 100s share the connection
Responses strictly serial / in order       Responses complete out of order by stream ID
Streaming = SSE/WebSocket (separate)        Streaming = more DATA frames on the same stream
```

Note the gRPC path uses **pseudo-headers** like `:method`, `:path`, `:scheme`,
`:authority` — HTTP/2's binary replacements for the old text request line. A gRPC
method call becomes an HTTP/2 `POST` to a path like
`/<package>.<Service>/<Method>`, which you'll see for real when we generate code.

---

## 4. Real-world analogy

Continuing Lesson 2's bank:

- **HTTP/1.1** = one teller window, one customer at a time (open 6 windows for
  concurrency).
- **HTTP/2** = **one window with a teller who takes everyone's numbered tickets at
  once and works them in parallel**, handing back results in whatever order each
  finishes. The **ticket number = stream ID**. Nobody waits behind a slow customer
  (no HTTP-level HOL).
- **HPACK** = the teller memorizes your name and account after the first form, so
  later forms just say "same as before, customer #7" instead of rewriting everything.
- **Flow control** = if you can only *carry* 3 documents at a time, you tell the
  teller "give me 3, then I'll signal for more" — that signal is `WINDOW_UPDATE`.
- **TCP HOL (the unfixed part)** = all tickets still ride the **same conveyor belt** to
  the back office; if the belt jams (lost TCP packet), *everyone's* work pauses until
  it's cleared — the reason a *different belt system* (QUIC/HTTP/3) was invented.

---

## 5. Internal working — two concurrent gRPC-style calls over HTTP/2

```
[client]                                                    [server]

 open ONE TCP connection + TLS (ALPN negotiates "h2")  ───▶  accept
 exchange SETTINGS frames (max streams, window sizes)  ◀──▶  exchange SETTINGS

 Call A: HEADERS(stream 3){ :method POST, :path /u.User/GetUser, ... } ─▶
 Call B: HEADERS(stream 5){ :method POST, :path /u.User/GetAddr, ... } ─▶
 Call A: DATA(stream 3){ protobuf request bytes }                      ─▶
 Call B: DATA(stream 5){ protobuf request bytes }                      ─▶
                                          server runs BOTH handlers concurrently
       ◀─ HEADERS(stream 5){ :status 200 }        ← B replies first (it was faster)
       ◀─ DATA(stream 5){ protobuf response }
       ◀─ HEADERS(stream 5){ grpc-status: 0 }     ← trailing headers = gRPC status
       ◀─ HEADERS(stream 3){ :status 200 }        ← A replies second
       ◀─ DATA(stream 3){ protobuf response }
       ◀─ HEADERS(stream 3){ grpc-status: 0 }
```

Three things to notice, which we'll build on for the rest of the course:
1. **One connection, two streams (3 and 5), interleaved and out-of-order** — Limit A/B/C gone.
2. The **request body is protobuf binary in `DATA` frames** — this is where Lessons 4+ plug in.
3. gRPC puts its result code (`grpc-status`) in **trailing HEADERS** at the *end* of a
   stream — a detail that only HTTP/2's framing makes clean. (HTTP status is always
   200 for a completed RPC; the *gRPC* status is separate. More in the Status Codes lesson.)

---

## 6. Generated code — _N/A this lesson_ (still transport theory).

## 7. Project code — _N/A this lesson_.

---

## 8. Folder structure (updated)

```
modules/grpc/
├── build.gradle.kts
├── README.md
└── docs/
    ├── 01_why_grpc.md
    ├── 02_http1_limitations.md
    └── 03_http2_intro.md         ← this lesson
```

---

## 9. Execution flow — HTTP/1.1 vs HTTP/2, one picture

```
HTTP/1.1 (single-lane tunnel, serial):
  req1 ▓▓▓▓ resp1
              req2 ▓▓▓▓ resp2
                        req3 ▓▓▓▓ resp3        time ──▶

HTTP/2 (one connection, many interleaved streams):
  S3 ▓▓░░▓▓ (done 2nd)
  S5 ░▓▓ (done 1st)
  S7 ░░▓▓▓▓ (done 3rd)                         time ──▶
  (frames interleaved on ONE connection; each stream finishes independently)
```

---

## 10. Code walkthrough — _N/A_ (no code yet).

---

## 11. Experiments (see HTTP/2 for real)

1. **Confirm h2 negotiation.** `curl -v --http2 https://www.google.com -o /dev/null`
   — look for `ALPN: server accepted h2` and `using HTTP/2` in the verbose output.
   (ALPN is the TLS extension that negotiates HTTP/2 vs 1.1.)
2. **Watch multiplexing in the browser.** Open DevTools → Network → add the
   **Protocol** column. On an `h2` site you'll see many requests marked `h2` sharing
   one connection, versus `http/1.1` opening several.
3. **Inspect frames.** In Wireshark, filter `http2`. You'll see `HEADERS`, `DATA`,
   `SETTINGS`, `WINDOW_UPDATE` frames, each with a **Stream Identifier** field — the
   stream IDs from this lesson, live on the wire.
4. **Reason about TCP HOL.** Ask yourself: with 100 streams on one HTTP/2 connection,
   what happens to the other 99 if one TCP segment is lost? (All pause until
   retransmit — the limit HTTP/3/QUIC removes.)

---

## 12. Interview questions

**Beginner**
- *Q: What's the fundamental change from HTTP/1.1 to HTTP/2?* HTTP/2 keeps the same
  semantics but changes the wire format: binary **frames** grouped into **streams**,
  **multiplexed** over one TCP connection, with **HPACK** header compression.
- *Q: What is a stream?* An independent, bidirectional, numbered sequence of frames
  within one connection; each request/response runs on its own stream ID.

**Intermediate**
- *Q: How does HTTP/2 fix head-of-line blocking that pipelining had?* Frames carry a
  stream ID, so responses are matched by ID and may complete **out of order** —
  a slow stream no longer blocks others at the HTTP layer.
- *Q: What does HPACK do and why does it matter for gRPC?* Compresses headers via
  static/dynamic tables + Huffman, so repeated headers (auth, tracing) cost a few
  bytes after the first send — important for chatty internal calls with fat headers.

**Senior**
- *Q: HTTP/2 multiplexes, so why can one lost packet still hurt all streams?*
  Because all streams share **one TCP** connection and TCP delivers bytes in order; a
  lost segment stalls the whole connection until retransmission — **TCP-level** HOL,
  below HTTP/2. HTTP/3 over QUIC gives per-stream loss recovery to fix it.
- *Q: Does gRPC use HTTP/2 server push?* No. gRPC streaming is ordinary `DATA` frames
  flowing over time on a normal stream; HTTP/2 `PUSH_PROMISE` is a separate,
  largely-abandoned feature (Chrome removed it) and isn't how gRPC streams work.

**Staff**
- *Q: You're choosing between many HTTP/2 connections vs. one per service pair for a
  high-throughput mesh. Discuss.* One connection maximizes HPACK dynamic-table reuse
  and minimizes handshakes, but concentrates TCP-HOL risk and can hit a single
  connection's `SETTINGS_MAX_CONCURRENT_STREAMS` cap and per-connection flow-control
  window; it can also pin all traffic to one backend behind an L4 LB (HTTP/2 needs L7
  or client-side LB to spread streams — a later lesson). A small pool of connections
  balances multiplexing benefits against HOL blast radius and load spreading. The
  right answer is workload-specific and measured, not dogmatic.

---

## 13. Common mistakes

- **Thinking HTTP/2 removes *all* head-of-line blocking.** It removes HTTP-layer HOL;
  **TCP-layer HOL remains** (fixed only by HTTP/3/QUIC).
- **Believing gRPC streaming = HTTP/2 server push.** It doesn't; streaming is DATA
  frames on a normal stream. Push is unrelated and mostly dead.
- **Assuming HTTP/2 is always faster than HTTP/1.1.** On a single small request with
  no concurrency, gains are marginal; the wins come with concurrency, fan-out, and
  header-heavy traffic.
- **Forgetting HTTP/2 still needs L7-aware load balancing.** A dumb L4 balancer pins
  one long-lived HTTP/2 connection to one backend, defeating load spreading.

## 14. Best practices

- **Reuse a long-lived HTTP/2 connection** (gRPC's `ManagedChannel` does this) to
  amortize handshakes and warm the HPACK dynamic table.
- **Tune `SETTINGS_MAX_CONCURRENT_STREAMS` and flow-control windows** for your
  concurrency/throughput (defaults can bottleneck high-fan-out or large-message workloads).
- **Use L7 / client-side load balancing** for HTTP/2 so streams spread across backends.
- **Prefer TLS+ALPN (`h2`)** in production; cleartext `h2c` exists but is mainly for
  trusted internal hops.

## 15. Summary

- HTTP/2 = same HTTP semantics, new **binary framing** layer: **frames** grouped into
  **streams**, **multiplexed** over one TCP connection, headers compressed with **HPACK**,
  with per-stream/connection **flow control**.
- It removes HTTP/1.1 limits point-for-point: multiplexing (A), out-of-order streams
  (B), one connection for hundreds of calls (C), HPACK (D), and DATA-frames-over-time
  streaming (E) — the foundation of gRPC's four RPC modes.
- It does **not** remove **TCP-level** head-of-line blocking (shared TCP connection) —
  that's HTTP/3/QUIC's job.
- gRPC maps each RPC to one HTTP/2 stream, sends protobuf in `DATA` frames, and returns
  its status in **trailing HEADERS** — details we now have the vocabulary to build on.

---

**Next up (Lesson 4):** *What is Protocol Buffers?* — finally the payload. Why a
schema-first binary format exists, how it compares to JSON, and the `.proto` file as
the single source of truth that generates code for both sides.

Type **NEXT** to continue.
