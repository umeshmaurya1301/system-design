# Lesson 6 — Serialization & Data Types (the complete scalar map)

> Goal: turn Lesson 5's decoding skill into a **complete map** of proto3's types —
> every scalar, its wire type, its Java mapping, its default value, and its size
> behavior — plus how `repeated` fields are **packed**, and how proto3 handles the
> "0 vs unset" presence problem. After this you can look at any `.proto` field and
> know exactly what it costs and how it lands in Java.

---

## 1. Theory — the proto3 scalar type table

Every scalar type maps to (a) a **wire type** from Lesson 5 (how it's framed on the
wire), (b) a **Java type** (what the generated getter returns), and (c) a **default
value** (what you get when the field is absent). Memorize the *shape* of this table,
not every cell:

| `.proto` type | Wire type | Java type | Default | Size behavior |
|---|---|---|---|---|
| `double` | I64 (1) | `double` | `0` | always 8 bytes |
| `float` | I32 (5) | `float` | `0` | always 4 bytes |
| `int32` | VARINT (0) | `int` | `0` | 1–5 bytes; **negatives = 10 bytes** |
| `int64` | VARINT (0) | `long` | `0` | 1–10 bytes; **negatives = 10 bytes** |
| `uint32` | VARINT (0) | `int`\* | `0` | 1–5 bytes (unsigned) |
| `uint64` | VARINT (0) | `long`\* | `0` | 1–10 bytes (unsigned) |
| `sint32` | VARINT (0) | `int` | `0` | ZigZag — small negatives stay small |
| `sint64` | VARINT (0) | `long` | `0` | ZigZag — small negatives stay small |
| `fixed32` | I32 (5) | `int`\* | `0` | **always 4 bytes** |
| `fixed64` | I64 (1) | `long`\* | `0` | **always 8 bytes** |
| `sfixed32` | I32 (5) | `int` | `0` | always 4 bytes (signed) |
| `sfixed64` | I64 (1) | `long` | `0` | always 8 bytes (signed) |
| `bool` | VARINT (0) | `boolean` | `false` | 1 byte |
| `string` | LEN (2) | `String` | `""` | length-prefixed UTF-8 |
| `bytes` | LEN (2) | `com.google.protobuf.ByteString` | empty | length-prefixed raw bytes |

\* **Java has no unsigned integers.** `uint32`/`fixed32` still map to `int`, and
`uint64`/`fixed64` to `long`; the *bits* are correct but you must interpret them as
unsigned yourself (e.g. `Integer.toUnsignedLong(...)`). This is a real footgun — the
type says "unsigned" but Java's `int` will *print* large values as negative.

### The three integer families (this is the whole "which int?" decision)

1. **Varint ints** (`int32/64`, `uint32/64`, `sint32/64`) — variable length; cheap for
   small magnitudes.
   - Use `int32/64` for values usually **≥ 0** and small.
   - Use `sint32/64` for values often **negative** (ZigZag, from Lesson 5).
   - Use `uint32/64` for genuinely non-negative counts where you want the full range.
2. **Fixed ints** (`fixed32/64`, `sfixed32/64`) — always 4/8 bytes.
   - Use when values are typically **large or random** (hashes, random IDs), where a
     varint would use its full length anyway *and* cost per-byte continuation handling.
3. **Floating point** (`float`, `double`) — always 4/8 bytes (IEEE-754), wire types
   I32/I64.

### string vs bytes

- `string` — **must be valid UTF-8** (protobuf validates it). Use for text.
- `bytes` — **arbitrary binary**, no validation. Use for images, hashes, encrypted
  blobs, serialized payloads. Java maps it to **`ByteString`** (an immutable byte
  sequence — do not confuse with `byte[]`; you convert via `.toByteArray()` /
  `ByteString.copyFrom(...)`).

Putting binary in a `string` field is a classic bug: non-UTF-8 bytes will fail or
corrupt. **Binary → `bytes`, always.**

---

## 2. Why does it exist? (why so many integer types?)

JSON has exactly one number type. protobuf has ~10 integer types on purpose: **it lets
you trade encoding cost against your data's real distribution.** The schema author, who
knows whether a field is "usually a small positive count" vs "a 64-bit random hash" vs
"often a small negative delta," picks the encoding that's cheapest for *that* shape. At
one message this is noise; at millions of RPCs/sec it's measurable bandwidth and CPU.

- Small positive counters → `int32` (1 byte typical).
- Signed deltas → `sint32` (ZigZag keeps −3 at 1 byte).
- Random 64-bit IDs → `fixed64` (8 bytes flat, no varint overhead).
- Money/precise decimals → **not** `double` (floating error) — usually `int64` cents or
  a `string`/decimal message (design decision, not a type gimmick).

> **One-line why:** the type zoo exists so the *schema* encodes domain knowledge about
> each field's value distribution, and the wire format spends bytes only where the data
> actually needs them.

---

## 3. REST comparison — types & presence

```
JSON                                    proto3
────                                    ──────
one "number" type (double under hood)   int32/64, uint*, sint*, fixed*, float, double
  → 42, 42.0, 1e9 all "number"            → you choose exact encoding + width
"true"/false                            bool
"text"                                  string (UTF-8 validated)
base64 string for binary (bloat)        bytes (raw, no base64 tax)
null vs missing vs "" — ambiguous       default value; presence needs `optional`/wrapper
```

Two REST pain points protobuf changes:

- **Binary in JSON** must be **base64-encoded** (~33% size inflation) because JSON is
  text. protobuf's `bytes` carries raw binary with **zero** base64 tax.
- **Numeric precision:** JSON numbers are IEEE-754 doubles, so a 64-bit integer id can
  **lose precision** past 2⁵³. protobuf `int64`/`fixed64` are exact — one reason
  large-id systems prefer it.

---

## 4. Real-world analogy

Think of protobuf's integer types as **choosing the right envelope for what you're
mailing**:

- `int32` = a **stretchy envelope** that shrinks to fit small contents (small numbers →
  few bytes) but bulges awkwardly for odd shapes (negatives → 10 bytes).
- `sint32` = the stretchy envelope with a **fold trick** (ZigZag) so negatives also
  pack small.
- `fixed64` = a **rigid 8-slot box** — same size no matter what, ideal when the contents
  are always big anyway (a full-size hash), so you skip the "measure and fold" step.
- `string` vs `bytes` = **a letter (must be readable text)** vs **a parcel (any
  contents, no questions asked)**. Ship a gadget in a parcel, not folded into a letter.

---

## 5. Internal working — `repeated` and packed encoding

`repeated T x = N;` is protobuf's **list** (0..N elements). In Java it's a `List<T>`
(e.g. `List<Integer>`, accessed via `getScoresList()`, `getScoresCount()`,
`getScores(i)`).

The interesting part is **how repeated fields are serialized**, and proto3 has a smart
default:

### Packed (default for repeated scalar numeric fields)

For `repeated int32 scores = 5;` with values `[1, 2, 3]`, proto3 **packs** them: **one
tag, one length, then all values concatenated** — the field number is written **once**,
not per element.

```
repeated int32 scores = 5;  values [1,2,3]

  2A        tag: (5<<3)|2 = 0x2A → field 5, wire type 2 (LEN!)  ← note: LEN, not varint
  03        length = 3 bytes of packed payload
  01 02 03  the three varint values, concatenated

  Total: 2A 03 01 02 03  (5 bytes for 3 numbers)
```

Notice repeated scalar numerics use **wire type 2 (LEN)** even though `int32` is
normally varint — that's the packing container.

### Not packed (strings, bytes, and message elements)

Non-numeric repeated fields (`repeated string`, `repeated bytes`,
`repeated SomeMessage`) are **not** packed — each element gets its **own tag + value**,
with the field number **repeated**:

```
repeated string tags = 6;  values ["a","b"]

  32 01 61     tag (field 6, LEN), len 1, "a"
  32 01 62     tag (field 6, LEN), len 1, "b"   ← field number 6 appears AGAIN
```

The decoder collects consecutive same-numbered fields into the list. (You can force
`[packed=false]` on numerics for legacy interop, but the default is what you want.)

> Why packing matters: for a `repeated int32` of 1,000 elements, packing writes the tag
> **once** instead of 1,000 times — a large saving. It's automatic in proto3; just know
> it's happening.

---

## 6. Generated code — how types surface in Java (preview, full in Lesson 9)

For a message with these fields, the generated getters look like:

```java
int      getId();          // int32  id       → primitive int
long     getBalance();     // int64  balance   → primitive long
boolean  getActive();      // bool   active    → primitive boolean
String   getName();        // string name      → String
ByteString getAvatar();    // bytes  avatar    → ByteString (not byte[])
List<Integer> getScoresList();  int getScoresCount();  int getScores(int i);  // repeated int32
```

Key points to hold:
- Scalars return **Java primitives** (so a missing `int32` returns `0`, not `null` — you
  cannot tell "unset" from "zero" for a plain scalar).
- `bytes` returns **`ByteString`**, an immutable wrapper — convert with `.toByteArray()`.
- `repeated` gives an **unmodifiable `List`** plus `...Count()` and indexed `...(i)`
  accessors.
- Message-typed fields (a field whose type is another message) additionally get a
  **`hasFoo()`** presence check and return `null`-like default instances — covered when
  we do nested messages (Lesson 7).

---

## 7. Project code — the presence problem ("0 vs unset") and how to solve it

Lesson 5 noted proto3 omits default-valued scalars, so a plain `int32 age = 1;` **cannot
distinguish `age = 0` from "age was never set."** Sometimes that matters (is the price
genuinely $0, or unknown?). Three tools, in order of preference:

```proto
message Product {
  // 1) The `optional` keyword (proto3) — adds explicit presence tracking.
  //    Generates hasPrice()/clearPrice(); "unset" is now distinguishable from 0.
  optional int32 price = 1;

  // 2) A wrapper well-known type — a MESSAGE around a scalar, so absence = message unset.
  //    google.protobuf.Int32Value / StringValue / BoolValue, etc.
  //    (Requires: import "google/protobuf/wrappers.proto";)
  google.protobuf.Int32Value discount = 2;

  // 3) A oneof or a sentinel — situational (oneof covered in Lesson 7).
}
```

Guidance: prefer **`optional`** (simplest, native) when you just need presence on a
scalar; use **wrapper types** mainly for interop with APIs/JSON that expect nullable
scalars. Don't reach for magic sentinels (`-1` means "unset") — that's the JSON-era hack
protobuf lets you avoid.

Still docs-only; the compiling build lands in Lesson 9.

---

## 8. Folder structure — unchanged

No new files this lesson. Same `user.proto` from Lesson 4 is our running example;
`src/main/proto/…` and the build wiring arrive in Lesson 9.

```
modules/grpc/
├── docs/06_data_types.md   ← this lesson
└── (proto + build wiring: Lesson 9)
```

---

## 9. Execution flow — choosing a type is choosing an encoding path

```
       your field's real value distribution
                     │
        ┌────────────┼───────────────┬───────────────────┐
        ▼            ▼               ▼                   ▼
   small ≥0      often < 0     large/random         text / binary
   int32/64      sint32/64     fixed32/64           string / bytes
        │            │               │                   │
     varint       varint+ZigZag   flat 4/8 bytes     LEN (len+payload)
   (1–5 bytes)   (small neg cheap)  (no varint cost)  (UTF-8 vs raw)
```

Every arrow is a **byte-cost consequence** of the type you wrote in the `.proto`. That's
the practical payoff of Lessons 5–6: the schema is also a performance decision.

---

## 10. Code walkthrough — read §5 and §7 line by line

§5's packed vs unpacked byte breakdowns and §7's presence example are the walkthrough.
If you can explain *why* `repeated int32` uses wire type 2 and `repeated string` repeats
its tag, you've got it.

---

## 11. Experiments

1. **Predict packed bytes.** Encode `repeated int32 scores = 5;` = `[1,2,3]` → expect
   `2A 03 01 02 03`. Now `[300]` → tag `2A`, length `02`, value `AC 02` → `2A 02 AC 02`.
2. **Predict unpacked bytes.** Encode `repeated string tags = 6;` = `["a","b"]` → expect
   `32 01 61 32 01 62` (field number repeats).
3. **Base64 vs bytes.** Take a 300-byte binary blob. In JSON it's base64 (~400 chars).
   In protobuf `bytes` it's 300 bytes + a few for tag/length. Compute the ~33% you saved.
4. **The unsigned footgun.** Reason: a `uint32` holding `4_000_000_000` maps to a Java
   `int` — what does `getX()` *print*? (A negative number, because Java `int` is signed;
   use `Integer.toUnsignedLong`.)
5. **Presence.** Give `int32 age = 1;` vs `optional int32 age = 1;`. For a person with
   unknown age, which lets you tell "unknown" from "0 years old"? (The `optional` one,
   via `hasAge()`.)

---

## 12. Interview questions

**Beginner**
- *Q: What does a missing `int32` field return in generated Java?* Its default, `0` —
  and for a plain (non-`optional`) scalar you **cannot** distinguish that from a value of 0.
- *Q: Which Java type does `bytes` map to?* `com.google.protobuf.ByteString` (immutable),
  not `byte[]`.

**Intermediate**
- *Q: Why are there so many integer types?* To match encoding cost to the field's value
  distribution — `int32` for small positives, `sint32` for signed, `fixed64` for
  large/random — saving bytes/CPU at scale.
- *Q: How does proto3 encode `repeated int32`?* **Packed** by default: one tag (wire type
  2/LEN), one length, then all values concatenated — the field number is written once.

**Senior**
- *Q: A field holds 64-bit IDs sent through a JSON gateway and precision is lost. Explain
  and fix.* JSON numbers are IEEE-754 doubles, exact only to 2⁵³, so a large `int64` id
  rounds. Fixes: serialize the id as a **string** at the JSON boundary (protobuf JSON
  mapping does this for 64-bit ints by default), or keep it in `bytes`/`fixed64`
  internally and only stringify at the edge.
- *Q: When is `fixed64` better than `int64`?* When values are typically large or
  uniformly random (hashes, snowflake IDs): varint would use ~9–10 bytes anyway, so a
  flat 8-byte `fixed64` is smaller and cheaper to encode/decode.

**Staff**
- *Q: Design the money field for a payments service in protobuf and defend it.* Never
  `double` (binary floating point can't represent 0.10 exactly → rounding drift in
  ledgers). Options: `int64` minor units (cents) with a separate `string currency_code`,
  or a dedicated `Money` message (integer units + nanos + currency, mirroring Google's
  `google.type.Money`). Defend: exact integer arithmetic, explicit currency, no locale
  ambiguity, and it survives JSON gateways (int64 → string) without precision loss.
  Document the unit in the `.proto` so every consumer agrees.

---

## 13. Common mistakes

- **Storing money in `double`/`float`.** Rounding errors accumulate; use integer minor
  units or a `Money` message.
- **Putting binary in `string`.** Non-UTF-8 bytes corrupt or throw; use `bytes`.
- **Forgetting Java has no unsigned ints.** `uint32`/`fixed32` print as negative for
  large values; interpret with `Integer.toUnsignedLong`/`Long.toUnsignedString`.
- **Assuming a `0`/`""`/`false` means "set to that."** For plain scalars it's
  indistinguishable from unset; use `optional` when presence matters.
- **Expecting `repeated` numeric fields to look like individual fields on the wire.**
  They're packed into one LEN field — surprising if you `--decode_raw` and expect
  repeated tags.

## 14. Best practices

- **Pick integer types by value distribution** (`int32`/`sint32`/`fixed*`), not by habit.
- **`bytes` for binary, `string` for text** — never mix.
- **Model money/precise decimals as integers or a dedicated message**, never floats.
- **Use `optional` for scalar presence**; reserve wrapper types for nullable-scalar
  interop.
- **Let repeated numerics stay packed** (the default); don't set `[packed=false]` without
  a legacy reason.
- **Document units/semantics in the `.proto`** (comments) — the schema is the contract
  humans read.

## 15. Summary

- proto3 scalars map to a fixed **(wire type, Java type, default)** triple — memorize the
  table's *shape*, especially: scalars return Java **primitives** (missing = `0`/`""`/
  `false`), `bytes` → **`ByteString`**, and Java has **no unsigned ints**.
- The **integer zoo** exists to match encoding cost to value distribution: `int32`
  (small ≥0), `sint32` (signed, ZigZag), `fixed32/64` (large/random), plus `float`/
  `double` (fixed IEEE-754).
- **`bytes` beats base64-in-JSON** (no ~33% tax) and **`int64`/`fixed64` beat JSON
  numbers** for exactness past 2⁵³.
- **`repeated` numerics are packed by default** (one tag + length + concatenated values,
  wire type 2); strings/bytes/messages are **not** packed (tag repeats per element).
- The **presence problem** (0 vs unset) is solved with **`optional`** (preferred) or
  **wrapper types** — not magic sentinels.

---

**Next up (Lesson 7):** *Enums, oneof, maps & nested messages* — the composite building
blocks. Why enums must have a `0` value, how `oneof` models "exactly one of these," how
`map<k,v>` is really sugar over repeated entries, and how nested/embedded messages encode
(and why they use wire type 2, just like strings).

Type **NEXT** to continue.
