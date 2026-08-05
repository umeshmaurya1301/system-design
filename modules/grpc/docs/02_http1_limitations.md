# Lesson 2 — HTTP/1.1 Limitations (why gRPC couldn't live here)

> Goal: understand *exactly* what HTTP/1.1 does on the wire, and where it breaks
> down for microservice traffic. gRPC deliberately runs on HTTP/2 — this lesson is
> the "before" picture that makes HTTP/2 (Lesson 3) feel inevitable.

---

## 1. Theory — what HTTP/1.1 actually is

HTTP/1.1 is a **text-based, request/response** protocol over a **TCP** connection.
One exchange looks like this on the wire (literally ASCII text):

```
GET /users/42 HTTP/1.1        ← request line
Host: user-service            ← headers (plain text, one per line)
Accept: application/json
User-Agent: order-service
                              ← blank line = end of headers
```
Server replies:
```
HTTP/1.1 200 OK
Content-Type: application/json
Content-Length: 47

{"id":42,"name":"Ann","email":"ann@x.com"}   ← body
```

Two facts to burn in:
1. **Everything is text you could read** (request line, headers, and — with JSON —
   the body). Human-friendly, byte-heavy.
2. The unit of work is **one request, then one response**, on a connection.

### The one improvement 1.1 made over 1.0: persistent connections

HTTP/1.0 opened a **fresh TCP connection per request** and closed it after the
response. Every call paid the TCP handshake cost (and TLS handshake, if HTTPS).

HTTP/1.1 added **persistent connections** (a.k.a. keep-alive) *by default*: the TCP
connection stays open and is **reused** for the next request. Good — but reused
**serially**, and that's where the trouble starts.

---

## 2. Why does it exist (and where it stops being enough)?

HTTP/1.1 (1997) was designed for **browsers loading web pages** — mostly a human
clicking, then a burst of requests for a page's assets. It was *never* designed for
a mesh of servers hammering each other millions of times a second. Its limits are:

### Limit A — One request in flight per connection (the core problem)

On a single HTTP/1.1 connection, you send a request and must **wait for its
response** before the next request can use that connection.

```
Connection C1 (HTTP/1.1), serial:

  send GET /users/42 ─────▶
                            (server working... 40ms)
  ◀───── 200 OK
  send GET /users/43 ─────▶     ← could not start until /42 came back
                            (server working... 40ms)
  ◀───── 200 OK
```

Two calls that could have run *concurrently* run *back to back*. Latency adds up.

### Limit B — Pipelining exists on paper, but is dead in practice

HTTP/1.1 *technically* allows **pipelining**: fire several requests without waiting,
and the server sends the responses back. Sounds like a fix — but:

- Responses **must come back in the exact order the requests were sent** (the
  protocol has no request IDs to match responses to requests).
- So if the **first** response is slow, every response queued behind it waits. This
  is **HTTP-level head-of-line (HOL) blocking**.
- Because of proxy bugs and this HOL issue, pipelining is **disabled by default in
  practically every browser and most clients**. Effectively: it doesn't exist.

```
Pipelined on one connection:
  send /slow, /fast1, /fast2  (all at once)
  responses MUST return in order:  [slow ....... ][fast1][fast2]
                                    ▲ fast1 and fast2 are DONE but can't be sent
                                      until slow finishes → head-of-line blocking
```

### Limit C — Clients paper over it with *many* connections

Because one connection = one in-flight request, clients open **multiple parallel
TCP connections** to get concurrency. Browsers cap this at roughly **6 connections
per host** (a well-known, widely-cited default). Consequences:

- Each connection = its own TCP (and TLS) handshake + its own congestion-control
  state + memory on both ends.
- In a **microservice mesh**, "6 per host × hundreds of hosts × hundreds of pods" is
  a lot of sockets and handshakes — pure overhead that does no useful work.

### Limit D — Headers are verbose and repeated, uncompressed

Every request re-sends its headers as **plain text**, in **full**, on **every**
request. `Host`, `User-Agent`, `Accept`, `Authorization: Bearer <big token>`,
tracing headers — all repeated verbatim each call. HTTP/1.1 has **no header
compression**. For chatty internal traffic with big auth/tracing headers, the
headers can dwarf a small body.

### Limit E — Strictly request/response; no native streaming

The server cannot send data unless the client asked first, and it's one response per
request. Long-lived server-push or bidirectional flows require **workarounds**:

- **Long-polling** — client re-requests repeatedly; wasteful.
- **Server-Sent Events (SSE)** — one-way server→client text stream.
- **WebSockets** — a *separate* protocol you upgrade the connection into.

Each is a different tool with a different programming model. There is no *uniform*
streaming primitive.

---

## 3. REST comparison — where each limit bites REST/JSON

You've felt these as a REST developer, maybe without naming them:

| HTTP/1.1 limit | How it shows up in a REST microservice |
|---|---|
| A — one in-flight/conn | `order-service` needs 5 downstream calls → they serialize or you juggle a connection pool + thread pool |
| B — no real pipelining | You can't safely batch calls on one socket; ordering constraint makes it useless |
| C — many connections | Connection pools (`RestTemplate`/`WebClient`/Feign) sized per host; socket churn under load |
| D — repeated headers | Every REST call re-sends `Authorization`, `traceparent`, etc. as text |
| E — no streaming | "Stream me live order updates" → you reach for SSE/WebSocket, outside your REST stack |

```
order-service needs: getUser, getAddress, getCart, getPricing, getInventory

HTTP/1.1 reality on ONE connection:      HTTP/1.1 workaround (connection pool):
  getUser    ──▶ ◀── (40ms)                open 5 TCP conns, 5 handshakes,
  getAddress ──▶ ◀── (40ms)                5 threads block on I/O
  getCart    ──▶ ◀── (40ms)                → concurrency bought with sockets+threads
  ...  = 200ms serial
```

Hold this thought: gRPC needs to do **massive concurrent fan-out over few
connections, with streaming, and small headers.** HTTP/1.1 can give none of those
cleanly. That's the setup for HTTP/2.

---

## 4. Real-world analogy

**HTTP/1.1 = a single-window bank counter with a strict queue rule.**
- You (a request) walk up, the teller serves you, you leave, next person steps up
  (persistent connection: the *counter* stays, customers reuse it one at a time).
- **Pipelining** = letting 3 people hand in forms at once — *but* the teller must
  return results **in the order the forms were received** (Limit B). If form #1 needs
  a manager's signature (slow), forms #2 and #3 are done but can't be handed back
  until #1 clears. Everyone behind the slow one waits (head-of-line blocking).
- **Many connections** = the bank opens 6 separate windows so 6 people are served at
  once (Limit C) — but each window needs its own teller, its own space, its own setup.

HTTP/2 (next lesson) = **one window, but the teller can juggle everyone's requests
simultaneously and hand back results in any order as they finish.**

---

## 5. Internal working — one HTTP/1.1 call, step by step

```
[order-service]                                       [user-service]

 1. (maybe) TCP 3-way handshake  ─── SYN/SYN-ACK/ACK ───▶   (skipped if conn reused)
 2. (HTTPS) TLS handshake        ─── certs/keys ───────▶    (skipped if conn reused)
 3. Build request TEXT:
    "GET /users/42 HTTP/1.1\r\nHost:...\r\n\r\n"
 4. Write bytes to socket        ──────────────────────▶    read bytes off socket
 5.                                                          parse request text
 6.                                                          run controller → DB
 7.                                                          serialize JSON body
 8.  read response bytes         ◀──────────────────────    write "HTTP/1.1 200 OK..."
 9. parse status + headers + body
10. connection stays open (keep-alive) → but is now FREE only for the NEXT request
```

The critical line is **step 10**: the connection is a **serial resource**. Between
step 4 and step 8 that connection can carry **no other request**. Concurrency has to
come from *more connections* (step 1–2 repeated), which is exactly the overhead
HTTP/2 attacks.

---

## 6. Generated code — _N/A this lesson_ (still no protobuf).

## 7. Project code — _N/A this lesson_ (transport-theory lesson).

---

## 8. Folder structure (updated)

```
modules/grpc/
├── build.gradle.kts
├── README.md
└── docs/
    ├── 01_why_grpc.md
    └── 02_http1_limitations.md   ← this lesson
```

---

## 9. Execution flow — the one diagram to remember

```
HTTP/1.1, single connection = a single-lane tunnel:

  req1 ▓▓▓▓ resp1
              req2 ▓▓▓▓ resp2
                        req3 ▓▓▓▓ resp3      time ────▶
  (nothing overlaps; the tunnel holds one car at a time)
```

Every arrow is forced to wait for the previous round-trip. Multiply by a
fan-out of downstream calls and you get avoidable tail latency.

---

## 10. Code walkthrough — _N/A_ (no code this lesson).

---

## 11. Experiments (make the limits visible)

1. **See the raw text protocol.** Against any plain-HTTP service, run:
   `curl -v http://<host>/path` — the `> ` lines are the exact request text, the
   `< ` lines the response headers. Notice headers are repeated on every call.
2. **See connection reuse (keep-alive).** `curl -v http://host/a http://host/b` to
   the *same* host — curl reports `Re-using existing connection` on the second URL.
   That's Limit A's silver lining (persistent conn) — but still serial.
3. **Feel head-of-line blocking.** Make an endpoint that sleeps 2s (`/slow`) and one
   that's instant (`/fast`). With HTTP/1.1 pipelining you'd see `/fast` wait behind
   `/slow`; since pipelining is disabled, observe instead that a *single* connection
   can only do one at a time — you need parallel connections for `/fast` to not wait.
4. **Count header bytes.** Add a realistic `Authorization: Bearer <JWT>` +
   `traceparent` header to a request with a 20-byte body. Compare header bytes vs.
   body bytes. On chatty internal calls, headers often dominate.

---

## 12. Interview questions

**Beginner**
- *Q: What did HTTP/1.1 improve over HTTP/1.0?* Persistent (keep-alive) connections
  by default — the TCP connection is reused across requests instead of one-per-request.
- *Q: On one HTTP/1.1 connection, how many requests can be in flight at once?*
  Effectively one; the next must wait for the current response.

**Intermediate**
- *Q: What is HTTP-level head-of-line blocking in HTTP/1.1?* With pipelining,
  responses must return in request order (no IDs to match them); a slow first response
  blocks all responses queued behind it — even ones already computed.
- *Q: Why do browsers open ~6 connections per host?* To get concurrency despite one
  in-flight request per connection; ~6 is the long-standing default cap per origin.

**Senior**
- *Q: Why isn't HTTP/1.1 pipelining a real solution to concurrency?* The strict
  in-order response rule reintroduces head-of-line blocking, and proxy/server bugs
  made it unreliable, so clients disable it. You gain little and risk correctness.
- *Q: In a microservice mesh, why is "just open more connections" costly?* Each
  connection carries its own TCP + TLS handshake, congestion-control state, and memory
  on both ends; multiplied across a large mesh it's significant overhead doing no
  application work, plus handshake latency on cold connections.

**Staff**
- *Q: You must cut p99 latency for a service doing high fan-out to 8 downstreams over
  HTTP/1.1. Enumerate the levers and their ceilings.* Levers: (a) connection pooling
  for parallelism — ceiling: socket/handshake overhead and pool tuning per host;
  (b) request coalescing/batch endpoints — ceiling: bespoke APIs, coupling;
  (c) caching — ceiling: staleness/consistency; (d) async I/O to stop threads blocking
  — ceiling: still one in-flight per connection, so you need many connections.
  The *structural* fix is a multiplexed transport (HTTP/2): many concurrent streams on
  one connection with per-stream framing, which removes limits A–D at the source — the
  reason gRPC standardized on it.

---

## 13. Common mistakes

- **Believing pipelining fixes HTTP/1.1 concurrency.** It doesn't — in-order
  responses reintroduce HOL blocking, and it's disabled almost everywhere.
- **Thinking keep-alive gives concurrency.** Keep-alive gives *reuse* (skip
  handshakes), not *parallelism* — the connection is still serial.
- **Ignoring header overhead** because "the body is small." On internal calls with
  fat auth/tracing headers, uncompressed repeated headers can be the bulk of bytes.
- **Assuming more connections is free scaling.** Sockets, handshakes, and CC state
  cost real CPU/memory/latency.

---

## 14. Best practices (within HTTP/1.1, and the honest limit)

- **Reuse connections** (keep-alive / pooled clients like `WebClient`, pooled Feign)
  to avoid per-request handshakes.
- **Right-size connection pools per host** — too few serializes, too many wastes
  sockets.
- **Batch or coalesce** chatty call patterns where you can.
- But recognize the ceiling: these are *mitigations*. The concurrency, streaming, and
  header-overhead problems are **structural** to HTTP/1.1 — solved properly only by
  moving transport (HTTP/2), which is exactly what gRPC does.

---

## 15. Summary

- HTTP/1.1 is **text-based, request/response**, one exchange at a time per connection.
- Its one win over 1.0 is **persistent connections** (reuse, not parallelism).
- Five structural limits: **(A)** one in-flight request per connection, **(B)**
  pipelining is dead (in-order responses → HOL blocking), **(C)** concurrency faked
  with many connections (handshake/socket overhead), **(D)** verbose *uncompressed*
  repeated headers, **(E)** no native streaming (only SSE/WebSocket/long-poll hacks).
- For a microservice mesh needing concurrent fan-out, streaming, and lean headers,
  these are dealbreakers — which is precisely why gRPC is built on **HTTP/2**.

---

**Next up (Lesson 3):** *Introduction to HTTP/2* — streams, frames, multiplexing,
HPACK header compression, and server push, mapped one-to-one onto the five limits
above so you see exactly how each is removed.

Type **NEXT** to continue.
