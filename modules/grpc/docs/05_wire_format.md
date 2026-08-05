# Lesson 5 — Messages, Field Numbers & the Wire Format

> Goal: stop taking "protobuf is compact binary" on faith. We open the encoding and
> decode `User{id=42, name="Ann"}` **byte by byte, by hand** — tags, wire types,
> varints — and learn why field numbers 1–15 are special, why absent fields cost
> zero bytes, and why renumbering a field is a breaking change. This is the lesson
> that makes every later compatibility rule obvious.

---

## 1. Theory — how a message becomes bytes

A protobuf message is just a **sequence of fields**, and each field is encoded as two
parts back to back:

```
   ┌──────┐ ┌───────────────┐
   │ TAG  │ │     VALUE      │   ... repeated for each field that is set
   └──────┘ └───────────────┘
```

- **TAG** = a single varint (usually one byte) that encodes **which field** this is
  and **what shape** its value has.
- **VALUE** = the field's data, encoded according to its **wire type**.

There is **no field name, no punctuation, no `{}`/`:`/`,`** on the wire. That's the
whole size win.

### The TAG: field number + wire type, packed together

The tag is computed as:

```
tag = (field_number << 3) | wire_type
```

Read that as: take the field number, shift it left 3 bits, and stuff the 3-bit wire
type into the low bits. So the **low 3 bits of the tag = wire type**, and the **rest =
field number**.

**Wire types** (the 3-bit code) — these are the only ones you need:

| Wire type | Name | Used by |
|---|---|---|
| `0` | VARINT | int32, int64, uint32, uint64, sint32, sint64, bool, enum |
| `1` | I64 (64-bit) | fixed64, sfixed64, double |
| `2` | LEN (length-delimited) | string, bytes, **embedded messages**, packed repeated |
| `5` | I32 (32-bit) | fixed32, sfixed32, float |

(Wire types `3`/`4` were "groups" — deprecated, ignore them.)

The decoder reads the tag, extracts the wire type from the low 3 bits, and *now knows
how to read the value* — even for a field number it has never seen. That last part is
the secret to forward compatibility (a decoder can **skip** unknown fields because the
wire type tells it how many bytes to skip).

### Varint — the variable-length integer encoding

Most numbers use **varint**: small numbers take few bytes, big numbers take more.
Rules:

- Numbers are split into **7-bit groups**, least-significant group first
  (little-endian group order).
- Each byte uses its **low 7 bits for data** and its **high bit (MSB) as a
  continuation flag**: MSB `1` = "more bytes follow", MSB `0` = "this is the last byte".

Example — encode **42**:
- `42` = `0b0101010`, which fits in 7 bits, so one group.
- One byte, MSB `0` (last): `0b00101010` = `0x2A`. Done. **42 → `2A`** (1 byte).

Example — encode **300**:
- `300` = `0b100101100`. Split into 7-bit groups from the LSB: `0101100` and `10`.
- First (low) byte gets continuation bit set: `1_0101100` = `0xAC`.
- Second (high) byte, last, MSB 0: `0000010` = `0x02`.
- **300 → `AC 02`** (2 bytes).

### LEN — length-delimited (strings, bytes, sub-messages)

For a `string`/`bytes`/embedded message, the value is: **a varint length, then that
many raw bytes.**

```
[ tag (wire type 2) ] [ length (varint) ] [ ...length bytes of payload... ]
```

`"Ann"` is 3 UTF-8 bytes (`41 6E 6E`), so it encodes as `03 41 6E 6E` after its tag.

---

## 2. Why does it exist? (design rationale)

- **Why tags instead of names?** Names are long and repetitive; a tag is ~1 byte and
  carries both the field id *and* enough type info to skip unknown fields. This is the
  core of both the **size win** and **forward compatibility**.
- **Why varint?** Real-world integers are usually small (IDs, counts, ages). Varint
  makes small numbers cost 1 byte instead of a fixed 4/8. You pay for magnitude only
  when you use it.
- **Why "absent = zero bytes"?** In proto3, a singular scalar equal to its default
  (`0`, `""`, `false`) is **not written at all**. The decoder fills the default when a
  field number is missing. Empty/default data is free — huge for sparse messages.
- **Why length-prefix strings/messages?** So the decoder can read or **skip** the whole
  value without parsing its contents — essential for handling unknown sub-fields.

> **One-line why:** the wire format is engineered so that *common* data (small
> integers, absent fields, few fields) is *cheap*, and so that a decoder can always
> parse or skip a field it doesn't recognize — buying size **and** evolvability at once.

---

## 3. REST comparison — the same object, decoded both ways

```
JSON: {"id":42,"name":"Ann"}                Protobuf: 08 2A 12 03 41 6E 6E
──────────────────────────────              ─────────────────────────────
{           1 byte                          08   tag: field 1, wire type 0 (varint)
"id":       5 bytes (name+quotes+colon)     2A   value: 42
42          2 bytes                         12   tag: field 2, wire type 2 (LEN)
,"name":    8 bytes                         03   length: 3
"Ann"       5 bytes                         41 6E 6E   "Ann"
}           1 byte
─────                                       ─────
~22 bytes   (mostly names & punctuation)    7 bytes   (values + tiny tags only)
```

Every byte in the protobuf column is *load-bearing*: 5 of 7 bytes are actual values
(`2A`, `41 6E 6E`), 2 are tags. In JSON, most bytes are structural (`"`, `:`, `,`, and
the field-name text). **That is the compactness claim, made concrete.**

Note also: `email` was **never set**, so it contributes **zero** bytes to the protobuf.
In JSON you'd typically still see `"email":""` or `null`.

---

## 4. Real-world analogy

**Varint = writing a number in as few boxes as a form allows.** A form box for "age"
doesn't reserve 10 digits — you write `42` in two boxes and stop. Only a huge number
spills into more boxes.

**Tag = the numbered checkbox on the customs form (Lesson 4) plus a tiny symbol for
"what kind of thing follows."** The symbol (wire type) tells the scanner "a number
follows" vs "a length-then-text follows," so even a scanner that doesn't recognize box
#7 knows how much to skip past it.

**Absent = zero bytes = leaving a box blank costs no ink.** JSON, by contrast, insists
on writing "N/A" in every blank box.

---

## 5. Internal working — decode `User{id=42, name="Ann"}` by hand

The bytes on the wire are:

```
08 2A 12 03 41 6E 6E
```

Walk left to right, tag → value, repeat:

```
byte 08 ─ TAG
         0x08 = 0b00001000
         low 3 bits = 000 = wire type 0 (VARINT)
         rest       = 00001 = field number 1   → this is `id`
byte 2A ─ VALUE (varint, MSB 0 so single byte)
         0x2A = 42                              → id = 42  ✓

byte 12 ─ TAG
         0x12 = 0b00010010
         low 3 bits = 010 = wire type 2 (LEN)
         rest       = 00010 = field number 2   → this is `name`
byte 03 ─ LENGTH (varint) = 3                   → next 3 bytes are the string
bytes 41 6E 6E ─ VALUE = "Ann"                  → name = "Ann"  ✓

(end of bytes; `email` field 3 never appeared → email = "" default)
```

You just decoded a protobuf message with no library. The decoder in `User.parseFrom()`
does *exactly* this loop, dispatching each field number into the matching setter of the
generated class.

### Where serialization/deserialization actually happen (course-wide questions)

- **Serialize** happens in `message.toByteArray()` (or as gRPC writes the message into
  an HTTP/2 `DATA` frame) — on the **calling thread** that sends the message.
- **Deserialize** happens in `Message.parseFrom(bytes)` — on the thread that receives
  and dispatches the frame (a gRPC transport/executor thread; exact threading is the
  Stubs lesson).
- The **generated class holds the encoding rules** (from the schema). No reflection over
  field *names* is involved on the hot path — it's a tight switch on field *numbers*.

---

## 6. Field numbers — the rules that everything else depends on

### Why 1–15 are special

The tag is a varint. A one-byte varint holds 7 bits. The wire type eats the low 3 bits,
leaving **4 bits for the field number** in a single tag byte → field numbers **1–15
encode their tag in ONE byte**. Field numbers **16–2047** need **two** tag bytes, and so
on.

```
field 1,  wire type 2:  tag = (1<<3)|2  = 0x0A   → 1 byte
field 15, wire type 2:  tag = (15<<3)|2 = 0x7A   → 1 byte
field 16, wire type 2:  tag = (16<<3)|2 = 0x82 0x01 → 2 bytes
```

**Practice:** assign your **1–15** field numbers to the fields that appear **most often
/ in every message** (hot fields). Push rare fields to 16+. On a high-QPS message this
1-byte-vs-2-byte tag difference is real bytes saved per call.

### Legal range and reserved bands

- Field numbers run **1 to 536,870,911** (2²⁹−1).
- Numbers **19000–19999** are **reserved** for the protobuf implementation — you can't
  use them.

### Why renumbering / reusing a number breaks compatibility

The number **is** the field's identity on the wire. If v1 encoded `name` as field 2 and
v2 renames the *number* so that field 2 now means `email`, then old bytes tagged `2`
("Ann") get parsed into `email` by the new reader — **silent data corruption**, no error.
Hence:

- **Renaming** a field (name only, same number) = **safe** (names aren't on the wire).
- **Renumbering** an existing field = **breaking**.
- **Deleting** a field and later **reusing its number** for something else = **breaking**
  (old data on the wire collides). Use the **`reserved`** keyword to tomb-stone retired
  numbers/names so nobody reuses them:

```proto
message User {
  reserved 2, 5 to 7;          // these NUMBERS may never be reused
  reserved "name", "old_addr"; // these NAMES may never be reused
  int32 id = 1;
  string email = 3;
}
```

The full backward/forward compatibility treatment is its own lesson; this is the
byte-level *reason* those rules exist.

---

## 7. Project code — signed ints & the ZigZag gotcha (still illustrative)

One trap worth seeing now. `int32`/`int64` are varints — great for positives, **bad for
negatives**: a negative `int32` is treated as a huge unsigned number and always encodes
as **10 bytes**. If a field is frequently negative, use **`sint32`/`sint64`**, which
apply **ZigZag** encoding so small-magnitude negatives stay small:

```
ZigZag maps:  0→0, -1→1, 1→2, -2→3, 2→4, ...   (interleaves +/- around zero)

int32  value = -1  →  varint of 0xFFFFFFFF FFFFFFFF... → 10 bytes  ✗
sint32 value = -1  →  ZigZag(-1)=1 → varint 0x01       → 1 byte    ✓
```

So `int32` vs `sint32` is a *performance/size* choice driven by your data's sign, not a
correctness one. `fixed32`/`fixed64` (wire types 5/1) are the opposite trade: always
4/8 bytes regardless of magnitude — better when values are typically **large** (e.g.
hashes, random IDs) where varint would use its full length anyway.

We're still illustrating in docs; the compiling build arrives in Lesson 9.

---

## 8. Folder structure — unchanged this lesson

No new files; this is byte-level theory on the `user.proto` from Lesson 4. Structure
still:

```
modules/grpc/
├── build.gradle.kts
├── docs/05_wire_format.md   ← this lesson
└── (src/main/proto/… arrives in Lesson 9)
```

---

## 9. Execution flow — the encode/decode loop

```
ENCODE (toByteArray)                     DECODE (parseFrom)
─────────────────────                    ──────────────────
for each SET field:                      while bytes remain:
  write TAG (num<<3 | wiretype)            read TAG varint
  write VALUE per wire type                 → field number + wire type
(skip fields equal to default)             read VALUE per wire type
                                           if field number known → set it
                                           else → SKIP (wire type says how far)
```

The `else → SKIP` branch is why a new field added by a producer doesn't crash an old
consumer: it reads the tag, sees an unknown field number, uses the wire type to skip the
right number of bytes, and moves on. Keep this in mind for the compatibility lesson.

---

## 10. Code walkthrough — see the hand-decode in §5

§5 *is* the walkthrough: every byte of `08 2A 12 03 41 6E 6E` explained. If you can
reproduce that decode from memory, you understand the protobuf wire format better than
most engineers who use gRPC daily.

---

## 11. Experiments (prove the bytes yourself)

1. **Hand-encode a new value.** Encode `User{id=300, name="Al"}`. Work it out:
   `id` tag `08`, then varint of 300 = `AC 02`; `name` tag `12`, length `02`, `"Al"` =
   `41 6C`. Result: `08 AC 02 12 02 41 6C` (7 bytes). Check your reasoning against §1.
2. **Prove absent = free.** Encode `User{id=42}` with no name/email. You should get just
   `08 2A` (2 bytes). Now do `User{id=0}` — proto3 omits the default, so you get **0
   bytes** (an empty message).
3. **Feel the 1–15 boundary.** Compute the tag for a field numbered 15 vs 16 (see §6).
   Confirm one is a single byte (`≤ 0x7F`) and the other needs two.
4. **See the negative-int trap.** Reason out why `int32 x = -1` is 10 bytes but
   `sint32 x = -1` is 1 byte, using ZigZag from §7.
5. **(When protoc is wired, Lesson 9)** Serialize a real `User` and hex-dump
   `user.toByteArray()` — you'll see exactly these bytes. Also try
   `protoc --decode_raw < payload.bin` to have protoc print field numbers + wire types
   for arbitrary bytes.

---

## 12. Interview questions

**Beginner**
- *Q: What are the two parts of an encoded protobuf field?* A **tag** (field number +
  wire type, as a varint) followed by the **value** encoded per its wire type.
- *Q: Do field names appear on the wire?* No — only field **numbers** (inside the tag).

**Intermediate**
- *Q: How is a tag computed and decoded?* `tag = (field_number << 3) | wire_type`; the
  decoder reads the low 3 bits as the wire type and the rest as the field number.
- *Q: Why do field numbers 1–15 matter?* Their tag fits in **one byte** (4 bits of field
  number after the 3-bit wire type); 16+ needs two bytes. Assign 1–15 to the most
  frequent fields to save bytes at scale.

**Senior**
- *Q: Why can an old consumer safely read a message that a newer producer added a field
  to?* Each field is self-delimiting via its wire type, so the decoder can **skip** an
  unknown field number by the exact byte count the wire type implies — no crash, no
  misparse. (Unknown fields may even be retained.)
- *Q: When would you choose `sint32` over `int32`, and `fixed64` over `int64`?* `sint32`
  (ZigZag) when values are often **negative** and small-magnitude (avoids the 10-byte
  varint for negatives); `fixed64` when values are typically **large/random** (hashes,
  IDs) where varint would use its full 8–10 bytes anyway and the fixed width is cheaper
  to encode/decode.

**Staff**
- *Q: A team keeps hitting subtle data-corruption bugs after schema edits. Diagnose the
  likely root cause and the guardrails you'd mandate.* Almost certainly **reused or
  renumbered field numbers** — because the number is the wire identity, reusing a
  retired number makes old bytes deserialize into the wrong field silently (no error).
  Guardrails: mandate **`reserved`** for every removed field number *and* name; forbid
  changing existing numbers; require additive-only changes; enforce it in CI with a
  schema-diff/linter (e.g. Buf breaking-change detection). The wire format has no runtime
  safety net for this, so the safety must live in process/tooling.

---

## 13. Common mistakes

- **Renumbering a field to "clean up" the schema.** It silently reinterprets old data —
  never do it; renaming is fine, renumbering is not.
- **Reusing a deleted field's number** for a new meaning. Same corruption; use
  `reserved` to prevent it.
- **Using `int32` for values that are often negative.** Negatives balloon to 10 bytes;
  use `sint32`/`sint64`.
- **Assuming absent fields cost something.** In proto3, default-valued singular scalars
  are omitted entirely — and you therefore **can't distinguish "0" from "unset"** for a
  plain scalar (use the `optional` keyword or a wrapper if you need presence — later lesson).
- **Thinking wire-order matters.** Fields may be serialized in any order; the decoder
  keys on field numbers, not position.

## 14. Best practices

- **Reserve 1–15 for your hottest fields**; push rarely-set fields to 16+.
- **Choose integer types by data shape**: `int32/64` for usually-small non-negative,
  `sint32/64` for signed, `fixed32/64` for large/random values.
- **Never reuse or renumber**; always `reserved` removed numbers **and** names.
- **Don't rely on field order** or on absence-vs-zero for plain scalars.
- **Prefer additive schema changes** so old and new peers keep interoperating (the
  wire format is designed for exactly this).

## 15. Summary

- A protobuf message = a flat sequence of **`tag, value`** pairs; no names, no
  punctuation on the wire.
- **`tag = (field_number << 3) | wire_type`**; the low 3 bits are the wire type
  (0=varint, 1=64-bit, 2=length-delimited, 5=32-bit), letting a decoder skip unknown
  fields.
- **Varints** encode small numbers in few bytes (7 data bits/byte, MSB = continuation);
  **LEN** fields are length-prefixed.
- We hand-decoded `User{id=42,name="Ann"}` = `08 2A 12 03 41 6E 6E` (7 bytes) — most
  bytes are real values, and an unset `email` cost **0** bytes.
- **Field numbers 1–15 get one-byte tags** (assign hot fields there); the number is the
  **wire identity**, so renaming is safe but **renumbering/reusing is breaking** — the
  byte-level reason for `reserved` and additive-only evolution.
- Integer type choice (`int32` vs `sint32` vs `fixed*`) is a size/perf decision driven
  by whether values are small, signed, or large.

---

**Next up (Lesson 6):** *Serialization & data types* — the full proto3 scalar type table
(all int flavors, float/double, bool, string, bytes), their wire types and default
values, and how `repeated` fields are packed. We turn today's decoding skill into a
complete map of "which type costs what."

Type **NEXT** to continue.
