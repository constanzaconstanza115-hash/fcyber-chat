# FCyber Chat - Wire Specification, version "wire v2" (frozen)

Status: frozen on 2026-10-29 for the TypeScript reference implementation in `packages/protocol` and `packages/client`.
Companion files: `spec/vectors/*.json` (shared test vectors), `scripts/gen-vectors.ts` (generator), `docs/PRODUCTION_PLAN.md` (section B.1.2 asked for this document).
Audience: the Node implementation (reference) and the Android implementation (Kotlin, `:core:wire` and `:core:crypto`).

This document says what bytes go on the wire and which checks a receiver must make. It makes no claim about the security of the
design as a whole: the hybrid signature layer and the key-request channel are our own compositions, they have not been reviewed
by an independent party, and nothing here should be read as a promise of security.

Conventions: MUST / MUST NOT / SHOULD are used in the RFC 2119 sense. "Reject" means: the structure is treated as absent, no
partial result is used. Parsers return a value or "null"; they never throw to the caller on malformed input. Reason codes are
stable identifiers; tests on both platforms compare codes, never message text.

## 0. Versioning and change rule

* This is wire v2. The bundle JSON carries `"v":2`; QR, key request/answer and inner meta carry `"v":1` (their own format
  versions, unchanged by wire v2). The signed-byte domain strings carry `-v2` / `-v1` as listed below.
* Any change to a byte layout, a domain string, a size, a limit, a reason code or a check order needs (1) a new wire version
  number, (2) regenerated vectors, (3) a new revision of this file. Vectors may only be regenerated together with such a change.
* `spec/vectors/MANIFEST.txt` lists the SHA-256 of every vector file (over LF-normalised text). A test fails if a file changes
  without the manifest changing.

## W1 Primitives

| Name | Definition |
|---|---|
| b64u | base64url (RFC 4648 section 5 alphabet `A-Z a-z 0-9 - _`), NO padding. **Canonical only**: a decoder MUST re-encode its result and reject the input if the text differs (this rejects padding, wrong alphabet, non-zero trailing bits, whitespace). The empty string decodes to the empty byte string. |
| u32, u64 | unsigned big-endian integers of 4 / 8 bytes. An encoder MUST refuse (error, not wrap) a value that does not fit. In this protocol every u64 carries a value <= 2^53 - 1. |
| lp(x) | `u32(len(x)) || x` |
| str(s) | `lp(utf8(s))` (UTF-8, no normalisation, no terminator) |
| uuid | lower-case canonical text `^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$`. Upper case is rejected. The 36-byte text (not the 16 raw bytes) is what is signed and what libsignal receives as the address name. |
| SHA-256 | FIPS 180-4. `sha256(x)`. |
| alias | text, 1 to 32 UTF-16 code units (JavaScript `.length`; Android `String.length`), no Unicode category C* characters (control, format, surrogate, private use, unassigned), no U+2028 / U+2029, and `trim()` MUST NOT change it. |
| Integers in JSON | See section W1.1. |

Vectors: `primitives.json`.

### W1.1 JSON rules (apply to every JSON structure in this document)

1. Encoding is UTF-8 without BOM. Binary values are b64u strings.
2. **Exact key set** (spec issue 2, resolved): a structure has exactly the keys listed for it, no more and no fewer. Unknown keys
   are rejected, not ignored. This holds for the bundle, the QR payload, the key request, the key answer and the inner meta.
   (`parseBundle` additionally requires canonical form, W4.)
3. Numbers that name counters, ids, sizes or times MUST be non-negative integers `n` with `n <= 2^53 - 1` (the largest integer a
   JavaScript number holds exactly; `Number.isSafeInteger`). Kotlin MUST parse them as `Long` (not `Int`, not `Double`) and reject
   anything that is not an integer token or is above 2^53 - 1 (spec issue 7, resolved). Fields that are signed as u32 (`reg`, `dev`,
   `pk_id`, `spk_id`, `kpk_id`) are further limited to `n <= 2^32 - 1`. Times (`iat`, `exp`, `ts`, `sent`) are milliseconds since the Unix epoch.
4. Producers MUST write integers as plain decimal tokens (`1234`, never `1234.0`, `1.234e3`, `+1`, `01`).
   Consumers: the bundle parser rejects any non-canonical token (W4). For the other structures a consumer written in JavaScript
   cannot tell `1.0` from `1`; a stricter consumer (Kotlin) MAY reject such tokens. Vectors therefore contain no such token outside the bundle.
5. Duplicate keys: the bundle parser rejects them (canonical form). For other structures the producer never emits them; a
   consumer SHOULD reject them if its JSON library can report them.
6. Strings that are compared as bytes (uuid, kind, lang, reasons) are compared exactly, case-sensitive.

## W2 Hybrid bundle: signed bytes

A "bundle" is a prekey bundle plus a validity window, signed twice (classical + post-quantum) over identical bytes.

```
M = str("CHAT-HYBRID-BUNDLE-v2")
    u32(reg) u32(dev) str(uuid)
    lp(ik) lp(pqik)
    u32(pkId) lp(pk)
    u32(spkId) lp(spk) lp(spkSig)
    u32(kpkId) lp(kpk) lp(kpkSig)
    u64(iat) u64(exp)
```

| Field | Meaning | Size / range |
|---|---|---|
| reg | libsignal registration id | u32 (the reference generates 1..16380) |
| dev | libsignal device id | u32 (always 1: one device per person) |
| uuid | account id | W1 uuid |
| ik | classical identity public key, libsignal serialization (type byte 0x05 + 32 bytes) | exactly 33 bytes |
| pqik | ML-DSA-65 public key | exactly 1952 bytes |
| pkId, pk | one-time EC prekey id and serialized public key (0x05 + 32) | pk is 33 bytes, or empty exactly when pkId = 0 (pool empty, or last-resort bundle) |
| spkId, spk, spkSig | signed EC prekey; `spkSig` = libsignal identity-key signature (`ik`) over the serialized `spk` (33 bytes) | spk 33, spkSig 64 |
| kpkId, kpk, kpkSig | ML-KEM-1024 prekey, serialized by libsignal (1 type byte + 1568 bytes); `kpkSig` = identity-key signature over the serialized `kpk` | kpk 1569, kpkSig 64 |
| iat, exp | issued-at and expiry, ms | safe integers; see W3 |

Signatures over M:

* `sigC`: libsignal identity-key signature (`PrivateKey.sign(M)`, XEdDSA-style, 64 bytes). Randomized.
* `sigPQ`: ML-DSA-65, FIPS 204, **pure mode** (not HashML-DSA), **hedged** (randomized), FIPS 204 context string = UTF-8 bytes of `chat-v1/bundle`, 3309 bytes. Randomized.

`spkSig` and `kpkSig` are not verified by the bundle verifier; they are verified by libsignal when the session is built
(`processPreKeyBundle`). Both are nevertheless covered by M.

Because signatures are randomized, two implementations never produce the same signature bytes. The interoperability
requirement is: every signature made by one implementation verifies on the other, and every modified signature or signed field is rejected.

## W3 Bundle verification (`verifyHybridBundle`)

Inputs: a parsed bundle, `now` (ms), optional pinned identity `{ik, pqik, lastIat?}`. Output: `ok` or one reason code. Checks run
in exactly this order and the first failure decides the reason:

1. Shape: `sigC` present; `sigPQ` present and 3309 bytes; else `missing_or_bad_signature`. `pqik` 1952 bytes else `bad_pq_key`.
   `ik` 33 bytes else `bad_classical_key`. `iat`, `exp` safe non-negative integers else `bad_validity_window`.
   `reg`, `dev`, `pkId`, `spkId`, `kpkId` fit u32 else `malformed`.
2. Pinned identity: if a pin exists, `ik` and `pqik` must both equal the pinned values, else `identity_mismatch`.
3. Window: `exp > iat` and `exp - iat <= 7 days` (604 800 000 ms), else `bad_validity_window`.
   `iat <= now + 5 min` (300 000 ms; equality accepted), else `not_yet_valid`.
   `exp > now` (equality = expired), else `expired`.
4. Rollback: if the pin has `lastIat` and `iat < lastIat` then `rollback` (equal is accepted).
5. Signatures: both are evaluated, neither short-circuits; `sigC` against `ik` over M, `sigPQ` against `pqik` over M with context `chat-v1/bundle`.
   If either fails: `bad_signature`.
6. Any exception while doing the above: `malformed`.

Policy defaults (not wire format, listed for parity): signed TTL of the static bundle 24 h; issued one-time bundle 1 h;
the static bundle is re-signed when half of its validity is gone (12 h); signed prekey and last-resort key rotate every 7 days with a 2-day grace.

Vectors: `bundle_v2.json` (`cases`).

## W4 Bundle JSON

UTF-8 JSON object, **canonical form only**: exactly these 18 keys in exactly this order, no whitespace, integers as plain tokens,
binary values as b64u:

```
{"v":2,"reg":..,"dev":..,"uuid":"..","ik":"..","pqik":"..","pk_id":..,"pk":"..","spk_id":..,"spk":"..","spk_sig":"..",
 "kpk_id":..,"kpk":"..","kpk_sig":"..","iat":..,"exp":..,"sig_c":"..","sig_pq":".."}
```

(shown wrapped; on the wire it is one line.) Maximum size 32 768 bytes (`MAX_BUNDLE_BYTES`); the empty document and anything larger are rejected.

`parseBundle` returns null when: size limits fail; the JSON is not an object; `v != 2`; the key set is not exactly the 18 above;
any b64u is non-canonical or has the wrong decoded size (ik 33, pqik 1952, pk 0 or 33, spk 33, spk_sig 64, kpk 1569, kpk_sig 64, sig_c 64, sig_pq 3309);
`uuid` is not W1 uuid; a numeric field is not a safe integer, or `reg`/`dev`/`pk_id`/`spk_id`/`kpk_id` exceeds u32;
`pk` is empty and `pk_id != 0`, or `pk` is non-empty and `pk_id = 0`; or **re-serializing the parsed fields does not reproduce the input bytes exactly**
(this rejects whitespace, different key order, duplicate keys, `1.0`, `1e3`, escapes that differ from the canonical writer).
`parseBundle` does not verify signatures.

Vectors: `bundle_v2.json`.

## W5 Bundle hash

```
bundleHash = SHA-256( M || lp(sigC) || lp(sigPQ) )
```

It covers the signed bytes and both signatures, so two different signings of the same fields have different hashes. It is
what the QR binds to (`bh`). It is computed from the fields, never from the JSON text.

## W6 Identity rotation statement

```
R = str("CHAT-HYBRID-ROTATE-v2") lp(old.ik) lp(old.pqik) lp(new.ik) lp(new.pqik) u64(iat)
```

Four signatures over R: old.ik (classical), old.pqik (ML-DSA-65), new.ik, new.pqik. ML-DSA context `chat-v1/identity-rotation`,
pure mode, hedged. A rotation has no JSON wire form in wire v2 (it is a record of seven values); when it is transported a
later wire version defines the container.

`verifyRotation(r, {pinnedOld, now})`, in order: `iat` safe non-negative integer else `bad_validity_window`; `iat <= now + 5 min` else `not_yet_valid`;
`now - iat <= 30 days` (2 592 000 000 ms) else `expired`; if `pinnedOld`, old.ik and old.pqik equal the pin else `old_identity_mismatch`;
all four signatures verify (old and new, classical and PQ, all evaluated) else `bad_signature`; exception: `malformed`.

Vectors: `rotation.json`.

## W7 Safety numbers

* Classical: libsignal `Fingerprint.new(iterations = 5200, version = 2, localId, localIk, remoteId, remoteIk).displayableFingerprint()` (60 digits).
  `localId` / `remoteId` are the **UTF-8 bytes of the lower-case uuid string** (36 bytes), `Ik` are the identity public keys (33-byte serialization).
  The value is symmetric in local/remote. The published upstream test vector for 5200 iterations is included in the vector file.
* Hybrid (our own construction): for each party `side = lp(id) || lp(ik serialization) || lp(SHA-256(pqik))`. Let `a, b` be the two
  `side` byte strings sorted ascending by unsigned lexicographic byte order (shorter prefix first). `d = SHA-256("CHAT-HYBRID-SAFETY-v1" || a || b)`
  (the label is raw ASCII, **not** length-prefixed). Six groups: for `i = 0..5`, `g_i = (big-endian unsigned integer of d[5i .. 5i+5)) mod 100000`, written as 5 digits with leading zeros, joined with single spaces.
  Because 2^40 > 10^5 the groups are very slightly non-uniform; this is accepted and frozen.

Vectors: `safety_numbers.json`.

## W8 QR payload

Text: `"CHAT1:"` (exact, case-sensitive) + b64u(UTF-8 JSON). Maximum 1000 characters after trimming surrounding whitespace (parsers trim first).

JSON object, producer key order `v, alias, inbox, ik, ph, bh, cs`; consumers accept any order but the key set must be exact: 6 keys, or 7 when `cs` is present.

| Key | Value |
|---|---|
| v | 1 (number) |
| alias | W1 alias |
| inbox | b64u of 32 bytes: relay inbox id (v1: SHA-256 of the inbox secret) |
| ik | b64u of 33 bytes: classical identity key |
| ph | b64u of `SHA-256(pqik)` (32 bytes) |
| bh | b64u of `bundleHash` (32 bytes) of the STATIC bundle (identity + signed prekey + last-resort key; no one-time keys) |
| cs | optional, b64u of 32 random bytes: the key-request secret (W9) |

Checking a fetched bundle against a QR (`checkBundleAgainstQr`), in this order: `b64u(b.ik) != ik` gives `qr_ik_mismatch`;
`b64u(SHA-256(b.pqik)) != ph` gives `qr_pq_mismatch`; `b64u(bundleHash(b)) != bh` gives `qr_hash_mismatch`; otherwise match.
A contact is accepted only if this passes and `verifyHybridBundle` (with any existing pin) passes; the client also refuses its own inbox (`qr_is_self`).

Vectors: `qr.json`.

## W9 Key-request channel

Purpose: a scanner asks the QR owner for a bundle containing the owner's one-time keys. Requests and answers travel as opaque relay messages.

```
ctrlKey = SHA-256( "CHAT-KEYX-KEY-v1" || cs )            raw ASCII label, not length-prefixed (frozen; see issue 5)
blob    = 0xCC || kind || nonce(12) || AES-256-GCM-SIV( key = ctrlKey, nonce, AAD = 0xCC||kind, plaintext = body ) ciphertext || tag(16)
```

`kind` 1 = request, 2 = answer. AES-256-GCM-SIV is RFC 8452 (libsignal `Aes256GcmSiv`). Nonce: 12 random bytes per blob (a fixed
nonce is only used to reproduce vectors, via an explicit parameter). Total blob size 30..40 960 bytes (`CTRL_MAX_BYTES` = 40 KiB).
`isControl(blob)` = length > 2 and first byte 0xCC (this is how a receiver tells a control blob from a sealed-sender message).
`open` returns null on: size outside 30..40 960, first byte != 0xCC, kind not in {1,2}, or authentication failure (any modified byte, wrong `cs`).

**Request body** (JSON, exactly 7 keys): `v` 1, `rid` b64u 16 bytes (random request id), `ts` ms, `uuid` (asker, W1), `ik` b64u 33 (asker identity key),
`reply` b64u 32 (asker's inbox id), `sig` b64u (libsignal signature by `ik`, 64 bytes) over

```
Q = lp("CHAT-KEYREQ-v1") lp(ownerIk) lp(rid) u64(ts) lp(utf8(uuid)) lp(ik) lp(reply)
```

`ownerIk` is the 33-byte identity key of the QR owner, so a request cannot be replayed to another owner. The asker proves it holds `ik`.
The sign check is mandatory; a request with a wrong signature, wrong key set, wrong sizes, a non-lower-case uuid or a negative `ts` is rejected.
Receiver policy (not wire format): ignore if `now - ts > 60 s` (`REQ_MAX_AGE_MS`) or `ts - now > 5 min` (`REQ_MAX_FUTURE_MS`); ignore a `rid` seen before
(remember at least the last 2000); ignore requests from the owner's own uuid; the issuing limits in `prekeys.ts` (`DEFAULT_POLICY`) decide whether keys are given.

**Answer body** (JSON, exactly 4 keys): `{"v":1,"rid":b64u16,"ok":true,"bundle":b64u(bundle JSON bytes)}` or `{"v":1,"rid":b64u16,"ok":false,"reason":"<=40 chars"}`.
A reason longer than 40 characters is truncated to 40 on write and on read. In the `ok:true` case the inner `bundle` MUST pass `parseBundle`; otherwise the whole answer is null.
The answer's `rid` MUST equal the pending request's `rid`. The asker then runs `verifyHybridBundle` with the contact's pin and requires `bundle.uuid` = the contact's uuid.
Reason strings used today: `identity_mismatch`, `too_fast`, `contact_limit`, `stranger_limit`, `stranger_global_limit`, `pool_reserved`.

Vectors: `keyx.json`.

## W10 Inner plaintext, padding

Application message before sealing:

```
inner  = u32(metaLen) || meta || text || quote          meta = UTF-8 JSON, 2 <= metaLen <= 1024
padded = inner || 0x80 || 0x00*  up to the next multiple of 160 bytes
```

`pad` always appends at least the 0x80 byte; a plain length of 159 still fits in one block (159 + marker = 160), while 160 gains a whole extra block (to 320).
`unpad` strips trailing 0x00 bytes, then requires exactly one 0x80 byte, and requires the total length to be a multiple of 160; otherwise error `bad_padding`. An all-zero input is rejected.

`meta` JSON, exactly 8 keys, written in this order: `{"v":1,"mid":b64u16,"kind":"text"|"wipe","lang":"en"|"es","sent":ms,"qmid":b64u16|null,"tl":n,"ql":n}`.

* `mid`: 16 random bytes, the message id of this message (unrelated to the relay message id).
* `kind`: `text` is a chat message; `wipe` is a request to delete the conversation on the receiving device ("Delete chat"). A `wipe` has `tl = 0`, `ql = 0`, `qmid = null`.
* `lang` (issue 4, resolved): exactly `en` or `es` in wire v2; anything else is rejected. It is the sender's UI language and has no effect on parsing. A new language needs a new wire version.
* `tl`, `ql`: byte lengths of `text` and `quote`; `4 + metaLen + tl + ql` MUST equal the length of `inner` exactly (no trailing bytes). Each is at most 16 000 (4 bytes x 4000 characters).
  Senders limit text to 4000 Unicode code points and non-empty. Receivers check only the byte bounds.
* `qmid` (issue 1, resolved): **not the id of the quoted message.** It is a fresh random 16-byte id generated per message that merely marks "this message carries a quote". The quote text is copied into the message (self-contained),
  so the receiver learns nothing linking the reply to an earlier message id. `qmid != null` iff `ql > 0`. Receivers MUST NOT interpret `qmid` as a reference.
* `text`, `quote`: raw UTF-8 bytes, not JSON-escaped. The decoder does not validate UTF-8; the UI layer does.

`decodeInner` returns null on any violation: length < 5; metaLen outside 2..1024 or beyond the buffer; JSON not an object; key set not exact; `v != 1`; `kind`/`lang` outside the lists;
`sent`, `tl`, `ql` not safe non-negative integers; `mid`/`qmid` not b64u of 16 bytes; length equation or bounds fail; quote/qmid consistency fails; a `wipe` carrying data.

Vectors: `inner.json`.

### W10.1 Wire v3 group envelope (added after the v2 freeze; PRODUCTION_PLAN B.7)

A group message (client-side fan-out over the 1:1 sessions, B.7) is an ordinary message whose `meta` carries one extra, optional envelope: two keys `gid` and `gep`, **appended after `ql`** in the fixed key order. They are present together or not at all; a message with neither is an ordinary 1:1 message whose bytes are **identical to wire v2** (the addition is strictly additive, exactly like the `image`/`voice` kinds). The implementations keep this format flat (`gid`,`gep` as two scalar keys, not a nested `g` object) because every wire structure here is a flat `{string: scalar}` JSON (`FlatJson` / `JSON.parse`); the B.7 shorthand `g:{id,epoch}` is realised as these two keys.

* `gid`: b64u of exactly 16 bytes — the group id (the raw 16 bytes are what the admin signs in the roster, W-group / `GroupWire`).
* `gep`: the group epoch, a safe non-negative integer.

The envelope is **orthogonal to `kind`**: a group carries `text`/`image`/`voice`/`wipe` under the same rules as a 1:1 chat. This layer does **not** check membership — a higher layer drops a group message whose sender or epoch is not in the current admin-signed member list (B.7). `decodeInner` additionally returns null when: exactly one of `gid`/`gep` is present; any key other than the eight meta keys plus `gid`/`gep` appears; `gid` is not b64u of 16 bytes; or `gep` is not a safe non-negative integer. The meta key order is therefore `v, mid, kind, lang, sent, qmid, tl, ql` and then, when present, `gid, gep`.

Vectors: `inner.json` (`valid` includes group text, group epoch 0, group+quote, group image; `invalid` covers a lone `gid`/`gep`, a 15-byte id, a non-canonical id, a negative or fractional epoch, and an extra key beside the envelope).

## W11 Sealed sender and sessions

All session cryptography is libsignal 0.106.1 (Node `@signalapp/libsignal-client` 0.106.1; Android `org.signal:libsignal-android:0.106.1`, to be confirmed byte-compatible by the interop harness). This document does not restate libsignal formats.

* Session setup: PQXDH through `processPreKeyBundle` with a bundle that first passed W3. Addresses are `(uuid, deviceId = 1)`.
* Each chat message: `padded` (W10) is passed to `sealedSenderEncryptMessage` with the sender's `SenderCertificate`; the result is the relay `body`.
* Trust: a trust root key signs a server certificate (id 1), which signs sender certificates `(uuid, no e164, deviceId 1, identity public key, expiry)`. Certificates are issued with a 24 h validity.
  The receiver calls `sealedSenderDecryptMessage` with the trust-root public key and its own `now`. A message from an unknown sender uuid is dropped after decryption.
* Distinguishing blob types on the relay: first byte 0xCC = key-request control blob (W9); anything else is a sealed-sender message.

These parts are covered by interop tests (Node to Android through a relay), not by static vectors, because libsignal's own ciphertexts are randomized and stateful.

## W12 Relay protocol v1 (as implemented by `relay/relay.py`)

WebSocket text frames, one JSON object per frame, binary values b64u, the field `t` names the frame. The relay answers every client frame with exactly one frame, in order; deliveries may be interleaved.

Client frames: `listen {secret(32)}`, `put_bundle {secret(32), bundle}`, `get_bundle {inbox(32)}`, `send {to(32), mid(16), body}`, `ack {mid(16)}`.
`inbox id = SHA-256(secret)`. Server frames: `ok {for}`, `error {reason}`, `bundle {inbox, bundle}`, `deliver {mid, body, age_min}` (`age_min` = whole minutes since queued).
Reasons: `bad_message`, `too_big`, `rate_limited`, `busy`, `no_bundle`, `queue_full`. Limits: frame 65 536 characters, body 49 152 bytes, bundle 32 768 bytes, queue 500 per inbox, 1000 inboxes,
20 requests/s with burst 40, 3 failed `get_bundle` per minute per connection, queue time-to-live 3 h (sweep every 60 s). A duplicate `mid` for the same inbox is accepted idempotently.
`listen` from a second connection replaces the first (the old one is closed with code 4000). `ack` only works for the connection's own inbox.

Known weakness frozen in v1: the inbox secret travels inside `listen` and `put_bundle` frames (a bearer secret). Behind a TLS-terminating proxy that secret is visible to the proxy
operator (spec issue 6). Production protocol v2 replaces it with a challenge-signature authentication (PRODUCTION_PLAN section B.3, item 1); that is NOT part of wire v2 and not implemented yet.
Until then the v1 relay is for the test client only.

Vectors: `relay_v1.json` (example frames, limits; the limits are checked against `relay.py` by a test).

## Spec issues found in the TypeScript code and their resolution

| # | Issue | Resolution | Test |
|---|---|---|---|
| 1 | `qmid` is a fresh random id, not the quoted message id | Kept. Documented in W10 as opaque; quote is self-contained, which leaks less. | `S1` |
| 2 | `parseBundle` ignored unknown keys; QR and key-request were strict | Exact key set everywhere (W1.1 rule 2): bundle (and canonical form), key answer, inner meta now strict like QR and request. Bundle field sizes are also fixed (spk, spk_sig, kpk, kpk_sig, sig_c, pk). | `S2`, `V3`, `V7`, `Q1` |
| 3 | ML-DSA private key kept as the 4032-byte expanded key | `PqIdentity` now carries the 32-byte `seed`; `pqIdentityFromSeed(seed)` rebuilds the key pair; the seed is the only value a store must persist; `wipePqIdentity` zeroises. The client wipes it on `stop()`. Persisting the seed in a database is Android work (not done here). | `S3`, `V2`, `V8` |
| 4 | `lang` only `en`/`es` | Frozen as exactly `en` or `es` in wire v2. | `S4`, `V7` |
| 5 | `ctrlKey` uses plain SHA-256, not HKDF | Frozen as SHA-256 with a fixed label for wire v2 (input is a random 256-bit secret). HKDF would be a wire v3 change, not both. | `S5`, `V6` |
| 6 | Inbox bearer secret in frames | Documented as a v1 limitation (W12). Replacement is protocol v2 (server work), not part of this freeze. | none (design) |
| 7 | JSON integer handling | W1.1 rules 3-5. u32 fields are range-checked in parser, verifier and encoder (the encoder used to wrap silently); canonical-only bundle JSON rejects `1.0`, `1e3`. | `S7`, `V3` |

## Using the vectors

All files are JSON, UTF-8, in `spec/vectors/`. Byte strings are lower-case hex unless a key says `_utf8` or the value is a wire string. `now` values are fixed so results do not depend on the clock.

| File | Content | What an implementation must do |
|---|---|---|
| `primitives.json` | b64u valid/invalid, u32/u64/lp/str encodings, uuid and alias lists | reproduce encodings; accept/reject lists |
| `bundle_v2.json` | fixed identity (classical private key, ML-DSA seed), bundle fields, signed bytes, bundle hash, JSON, and 60+ parse/verify cases | rebuild signed bytes, hash and JSON from the fields; verify the stored signatures; match every case outcome |
| `rotation.json` | rotation signed bytes + record with 4 signatures + cases | rebuild R; match every case |
| `safety_numbers.json` | inputs and expected classical + hybrid numbers, upstream libsignal vector | reproduce exactly |
| `qr.json` | QR text for the `main` bundle, valid/invalid lists, bundle checks | rebuild the text; parse/reject; reason codes |
| `keyx.json` | ctrlKey, sealed blobs with fixed nonce, tamper cases, request/answer cases | reproduce blobs; open/reject; parse cases |
| `inner.json` | inner encodings, padding, invalid cases | reproduce `inner_hex` and `padded_hex`; reject invalid |
| `mldsa_cross.json` | seed to public key, signatures to verify (with context cases), optional deterministic signature | same public key from the seed; verify results; optional exact deterministic signature |
| `relay_v1.json` | example frames and limits | build/parse frames; use the limits |

Rules for signatures: **randomized signatures are verify-only** (classical `sigC`, request signatures, ML-DSA). No implementation is asked to reproduce them. Everything else above is deterministic and must match byte for byte.

The Node implementation passes all vectors in `packages/protocol/test/wire-vectors.test.ts` and `packages/client/test/wire-vectors-qr.test.ts` (run by `npm test`).
Regenerating: `node scripts/gen-vectors.ts --force` (replaces every signature; commit all files together with the manifest and only together with a spec revision).

An Android implementation must, before it is allowed near a network: pass every file above in a JVM unit test (`:conformance`), additionally run the NIST ACVP ML-DSA files already in `spike/vectors` against Bouncy Castle, and
produce its own signed bundles/rotations/requests that the TypeScript side verifies (PRODUCTION_PLAN B.1.3).

## What this specification does not cover

* Group messaging: the inner-frame group envelope is now W10.1 (`gid`/`gep`). The membership records and admin roster signatures (PRODUCTION_PLAN B.5, B.7) live in `:core:crypto`/`:core:store` and are not yet restated here.
* The production relay protocol v2 (challenge-signature auth, membership gate, persistence): server work.
* Local storage formats, the push channel, and UI behaviour (disappearing timers: 30 s / 20 s after opening, 3 h unopened).
* Any claim of independent review. None has been done.
