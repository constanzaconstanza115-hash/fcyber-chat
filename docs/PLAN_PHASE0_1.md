> **HISTORICAL (2026-12-11):** this file records an earlier phase (a desktop test client with a Python relay, before Tor, the Android app and the post-quantum envelope). It is kept as written and is NOT the current state. See `THREAT_MODEL.md` and `LIMITS.md`.

# FCyber Chat - Plan: Phase 0 (spike) and Phase 1 (2-person test client)

Author: planner (Opus), 2026-10-27. Reader: the builder model. Source of truth for decisions:
the owner's design notes (summarised in section 0). Closed decisions are NOT reopened here.
Everything marked UNVERIFIED was not checked by the planner and must be checked by the builder
before being relied on.

GATE: the owner said "do not build until I say 'empieza'". The builder starts Phase 0 only after
the owner gives that order in his own message. Phase 1 starts only after the Phase 0 decision
(section A.5) is written down and the owner has answered question G1 (or its default applies).

---------------------------------------------------------------------------------------------------

## 0. Fixed context (do not change)

- Product: B2B end-to-end encrypted chat. Company code, admin approves members, admin cannot read.
  Aliases only. Message disappears 30 s after it is opened (20 s optional), NO visible countdown,
  fixed notice "Messages are deleted shortly after they are read". Unopened messages expire after
  3 h. General chat + groups + direct chats. UI English first with ES/EN switch.
- Crypto: Signal protocol via libsignal (AGPLv3, source published). Never invent cryptography.
- Plan B (only if the owner/lawyer want closed source): vodozemac (Apache-2.0) + OpenMLS (MIT) +
  an ML-KEM library + paid audit.
- Marketing words that are FORBIDDEN anywhere (code, UI, docs, commits): "unbreakable",
  "more secure than Signal", "audited" (until an independent audit exists).
- UI reference: C:\Users\26jul\OneDrive\Desktop\Chat_mockup.png. Three screens: chat list
  (All / Groups / Direct filter; previews never show text: "New message - tap to open",
  "Opened", "Expired unread (3 h)"), conversation (yellow fixed notice, bubbles, reply quote,
  "1 message disappeared after being read" placeholder, "Expires in 3 h if not opened",
  QR button left of the input), QR message screen. Bottom tabs: Chats, Members, QR, Safety.
  Dark navy theme, yellow accent. Do NOT copy WhatsApp logo, name or exact green.

Facts verified by the planner today (2026-10-27):
- F1. @signalapp/libsignal-client 0.106.1 is the latest on npm. It is an ES module, ships native
  prebuilds for win32-x64/arm64, darwin, linux, has NO install script (its "build" script is only
  for building from source), and its dependencies are @signalapp/types, node-gyp-build, type-fest.
- F2. The Kyber public key from `KEMKeyPair.generate()` serialises to 1569 bytes, which is the
  ML-KEM-1024 / Kyber1024 size plus 1 type byte. So libsignal uses ML-KEM-1024, not the
  ML-KEM-768 written in the design. This is stronger, not weaker; nothing to change, but the
  docs/QR size math must use 1569 bytes.
- F3. libsignal identity keys are Curve25519 (33-byte serialised public key) with XEdDSA-style
  signatures. libsignal does NOT sign with ML-DSA. Post-quantum protection in libsignal is for
  confidentiality (PQXDH + its PQ ratchet), not for authentication. The design line
  "Ed25519 + ML-DSA signatures" is therefore not delivered by libsignal (see question G4).
- F4. The Node API does NOT expose raw ML-KEM encapsulate/decapsulate, so NIST ML-KEM test vectors
  cannot be run through the Node package. It DOES expose `hkdf()`, `Aes256GcmSiv`,
  `PrivateKey.agree()` (X25519), sign/verify, `Fingerprint` (safety numbers), sealed sender.
- F5. libsignal README build prerequisites: "Rust ... Clang, libclang, CMake, Make, protoc,
  Python (3.11+), and git". README does not mention WebAssembly, wasm or browsers.
  https://github.com/signalapp/libsignal
- F6. vodozemac README (Rust crate 0.11.1) mentions Olm, Megolm, SAS, MSC4108; no PQ, no
  JS/WASM package named in the README. https://github.com/matrix-org/vodozemac
- F7. npm @matrix-org/matrix-sdk-crypto-wasm 18.9.0, Apache-2.0 (contains vodozemac; Olm is a
  classical, non-PQ double ratchet).
- F8. OpenMLS on docs.rs lists wasm32-unknown-unknown as "unsupported, but built on CI";
  no official npm wasm package found. https://docs.rs/crate/openmls/0.9.0-rc.3
- F9. npm @noble/post-quantum 0.7.1, MIT, implements FIPS-203 ML-KEM; no independent audit report
  found by the planner (only the maintainer's own "auditable" wording). https://jsr.io/@noble/post-quantum
- F10. A third party reported a `getrandom` version conflict when compiling the libsignal protocol
  crate with wasm-pack (thread outcome not seen).
  https://users.rust-lang.org/t/getrandom-version-conflict-error-building-a-wasm/132355
- F11. Local machine: Python 3.14.4 with websockets 15.0.1 already installed globally; npm
  `ws` 8.22.0 and `qrcode` 1.5.4 (MIT) available on npm.
- F12. C:\Chat\spike\libsignal_node\package.json currently says "^0.106.1" (a range). Must be
  pinned exactly (task E1).

---------------------------------------------------------------------------------------------------

## A. PHASE 0: spike (about 1 week)

All spike code lives under C:\Chat\spike\ and is throwaway: it is never imported by Phase 1 code.
Test runner everywhere: Node's built-in `node --test` (no extra dependency). Each experiment ends
by appending its result (PASS/FAIL, numbers, notes) to C:\Chat\docs\PHASE0_RESULTS.md.

### A.0 Setup (0.5 day)

0.1 Pin libsignal: edit C:\Chat\spike\libsignal_node\package.json, set
    `"@signalapp/libsignal-client": "0.106.1"` (no caret), `"type": "module"`, and
    `"scripts": {"test": "node --test"}`. Add C:\Chat\spike\libsignal_node\.npmrc with
    `save-exact=true` and `ignore-scripts=true`. Run `npm ci` inside that folder.
    Test: `node -e "import('@signalapp/libsignal-client').then(()=>console.log('ok'))"` prints ok,
    and `npm ls @signalapp/libsignal-client` shows exactly 0.106.1.
0.2 Record SHA-256 of
    node_modules/@signalapp/libsignal-client/prebuilds/win32-x64/*.node in
    C:\Chat\docs\PINS.md (version + hash + date). This hash is checked again in Phase 1 (E2).

### A.1 Experiment E0: known-answer vectors for the primitives libsignal exposes (0.5 day)

Files: C:\Chat\spike\libsignal_node\e0_vectors.test.mjs
1. HKDF-SHA256: RFC 5869 Appendix A test cases 1-3 through `hkdf(len, ikm, info, salt)`.
   The builder types the hex values in from the RFC text as fixtures (no network download
   allowed; if it does not have the RFC text, ask the owner to paste it from
   https://www.rfc-editor.org/rfc/rfc5869, rfc7748, rfc8452). Note the argument order in index.d.ts:
   `hkdf(outputLength, keyMaterial, label, salt)`.
2. X25519: RFC 7748 section 6.1 (Alice/Bob private keys, public keys, shared secret).
   `PrivateKey.deserialize(32 raw bytes)`, `PublicKey.deserialize(0x05 || 32 raw bytes)`
   (UNVERIFIED that 0x05 is the required prefix: confirm by checking that
   `PrivateKey.generate().getPublicKey().serialize()[0] === 5`), then `priv.agree(pub)`.
3. AES-256-GCM-SIV: RFC 8452 Appendix C.2 (AES-256 cases), `Aes256GcmSiv.new(key).encrypt(pt,
   nonce, aad)` must equal ciphertext||tag; decrypt must round-trip; a 1-bit flip must throw.
4. ML-KEM-1024: NOT testable via Node (F4). Write a skipped test with the reason
   `"ML-KEM KAT not exposed by Node API; covered by upstream Rust tests (UNVERIFIED by us);
   run in E2 if Rust is approved"`.
PASS: tests 1-3 all match byte-for-byte. FAIL: any mismatch -> stop and report (do not "fix").

### A.2 Experiment E1: full PQXDH session in Node with in-memory stores (1.5 days)

Files:
- C:\Chat\spike\libsignal_node\memstores.mjs: classes extending the abstract classes from
  index.d.ts, each backed by a `Map` keyed by `address.toString()` or numeric id, storing
  `record.serialize()` bytes and returning `X.deserialize(bytes)`:
  `MemSessionStore extends SessionStore` (saveSession, getSession, getExistingSessions),
  `MemIdentityStore extends IdentityKeyStore` (getIdentityKey, getLocalRegistrationId,
  saveIdentity -> returns IdentityChange.NewOrUnchanged / ReplacedExisting, isTrustedIdentity
  -> trust-on-first-use but return false if a DIFFERENT key was saved before, getIdentity),
  `MemPreKeyStore extends PreKeyStore` (removePreKey must really delete),
  `MemSignedPreKeyStore extends SignedPreKeyStore`,
  `MemKyberPreKeyStore extends KyberPreKeyStore` (markKyberPreKeyUsed records the
  (id, signedPreKeyId, baseKey) tuple and deletes one-time Kyber keys).
- C:\Chat\spike\libsignal_node\party.mjs: `makeParty(name)` returning
  {identity, registrationId, address, stores} and `makeBundle(party)`.
- C:\Chat\spike\libsignal_node\e1_session.test.mjs
- C:\Chat\spike\libsignal_node\e1_sealed.test.mjs
- C:\Chat\spike\libsignal_node\e1_report.mjs (prints sizes and timings)

Exact call sequence (builder: confirm every signature in dist/index.d.ts, ProtocolTypes.d.ts,
EcKeys.d.ts, KemKeys.d.ts, Address.d.ts before writing):
1. Per party: `IdentityKeyPair.generate()`; registrationId = random integer 1..16380;
   `ProtocolAddress.new(crypto.randomUUID(), 1)`.
2. Bob prekeys:
   - one-time EC: `pk = PrivateKey.generate(); PreKeyRecord.new(1, pk.getPublicKey(), pk)`
   - signed EC: `spk = PrivateKey.generate(); sig = identity.privateKey.sign(
     spk.getPublicKey().serialize()); SignedPreKeyRecord.new(1, Date.now(), spk.getPublicKey(),
     spk, sig)`
   - Kyber: `kp = KEMKeyPair.generate(); ksig = identity.privateKey.sign(
     kp.getPublicKey().serialize()); KyberPreKeyRecord.new(1, Date.now(), kp, ksig)`
   - save all three in Bob's stores.
   - bundle: `PreKeyBundle.new(regId, 1, 1, pk.getPublicKey(), 1, spk.getPublicKey(), sig,
     identity.publicKey, 1, kp.getPublicKey(), ksig)`
3. Alice: `processPreKeyBundle(bundle, bobAddr, aliceAddr, aSession, aIdentity)`.
4. Alice: `ct = await signalEncrypt(bytes, bobAddr, aliceAddr, aSession, aIdentity)`;
   assert `ct.type() === CiphertextMessageType.PreKey`.
5. Bob: `signalDecryptPreKey(PreKeySignalMessage.deserialize(ct.serialize()), aliceAddr, bobAddr,
   bSession, bIdentity, bPreKey, bSigned, bKyber)`; assert plaintext equal; assert Bob's one-time
   prekey 1 was removed and Kyber key marked used.
6. Bob replies with `signalEncrypt` -> type `Whisper`; Alice `signalDecrypt(
   SignalMessage.deserialize(...))`.
Tests in e1_session.test.mjs (each is one `test()`):
- T1 round trip both directions (steps 1-6).
- T2 100 alternating messages + 50 in a row from one side: all decrypt.
- T3 out of order: Alice sends m1..m5, Bob decrypts 5,3,1,2,4: all succeed.
- T4 replay: decrypting the same ciphertext twice -> second call throws with
  `err.code === ErrorCode.DuplicatedMessage`.
- T5 tamper: flip one byte in each position class (header, body, MAC = last 8 bytes) -> throws;
  session still works for the next good message.
- T6 uniqueness proxy: encrypt the same plaintext 1000 times; all `serialize()` outputs distinct
  and `SignalMessage.counter()` strictly increasing. (Proxy for "new key per message": libsignal
  does not expose message keys.)
- T7 forward-secrecy proxy: after Bob decrypts m1, copy Bob's session record bytes; build a fresh
  store from that copy; decrypting m1 again from the copy fails. Document that this only shows the
  old message key is gone from state, it is not a proof.
- T8 identity change: give Bob a new identity and new bundle; `processPreKeyBundle` or encrypt
  must be refused (UntrustedIdentity) by Alice's store until the app explicitly re-trusts.
- T9 PQ present: the PreKey message is rejected if Bob's Kyber store has no key with that id
  (shows the Kyber part is actually used).
Tests in e1_sealed.test.mjs:
- S1 trust root `PrivateKey.generate()`; `ServerCertificate.new(1, serverKey.getPublicKey(),
  trustRoot)`; `SenderCertificate.new(aliceUuid, null, 1, aliceIdentity.publicKey,
  Date.now()+86400000, serverCert, serverKey)`.
- S2 `sealedSenderEncryptMessage(bytes, bobAddr, senderCert, aSession, aIdentity)` then
  `sealedSenderDecryptMessage(blob, trustRoot.getPublicKey(), Date.now(), null, bobUuid, 1,
  ...bob stores)`; result.senderUuid() === aliceUuid; plaintext equal.
- S3 the sealed blob does not contain aliceUuid bytes (as UTF-8 or 16 raw bytes) anywhere.
- S4 an expired sender certificate is rejected.
e1_report.mjs prints: bundle serialized sizes (sum of all public parts), PreKey message size,
Whisper message size for a 100-byte plaintext, sealed blob size, ms per encrypt/decrypt.
PASS: all T and S tests green. FAIL: any red test that is not a builder bug -> record and go to A.5.

### A.3 Experiment E2: can libsignal be compiled to WebAssembly? (time-boxed, NEEDS APPROVAL)

Honest estimate: getting `libsignal-protocol` (Rust crate only, not the networking crates) to
COMPILE for `wasm32-unknown-unknown` is 0.5-3 days; making it USABLE from a browser (own
wasm-bindgen wrapper for about 20 functions, plus async store traits bridged to JS promises) is
1-3 more weeks, and must be redone on every libsignal upgrade because the API is unsupported
and changes without notice. Signal does not ship or support this. Even if it works, nobody else
maintains it; it becomes our fork.
Likely blockers (UNVERIFIED): `getrandom` needs its wasm "js" backend (F10); `build.rs` with
prost needs `protoc`; any crate with C or assembly (BoringSSL is in the networking crates; the
protocol crate may avoid it); `curve25519-dalek` / `libcrux` SIMD backends on wasm; async traits.
Requires owner approval (section F) for: Rust toolchain, protoc, `git clone` of libsignal.
Time-box: 2 working days total after the toolchain is installed. Stop rules, any one ends E2 as FAIL:
- (a) `cargo build -p libsignal-protocol --target wasm32-unknown-unknown` still fails after 4 h.
- (b) more than 3 upstream crates need `[patch]` entries or source edits.
- (c) any C/C++ code must be cross-compiled to wasm (needs clang/emscripten: not approved).
- (d) the 2-day box runs out.
Files (only if approved): C:\Chat\spike\wasm_libsignal\ with `libsignal-src\` (clone, gitignored),
`wrapper\Cargo.toml`, `wrapper\src\lib.rs` (wasm-bindgen exports: generate identity, make bundle,
process bundle, encrypt, decrypt, with stores kept INSIDE Rust in memory to avoid async bridging),
`wrapper\www\index.html` + `test.mjs` that loads the wasm in Node (wasm-pack `--target nodejs`)
and repeats T1, T3, T4 from E1.
Bonus if Rust is approved: run `cargo test -p libsignal-protocol` natively in libsignal-src
(this covers the ML-KEM upstream KATs that E0 could not) and `cargo audit` there.
PASS: T1, T3, T4 pass from wasm in Node AND the same .wasm loads in Chrome (manual check by
opening www\index.html via `npx http-server` bound to 127.0.0.1). FAIL: otherwise.
If the owner does not approve: E2 = "NOT RUN", treated as FAIL in the decision table.

### A.4 Experiment E3: what runs in a browser today (1.5 days)

E3a. @matrix-org/matrix-sdk-crypto-wasm 18.9.0 (Apache-2.0).
Files: C:\Chat\spike\browser_alt\matrix_crypto\package.json (pinned 18.9.0),
`e3a_olm.test.mjs`. Builder reads its index.d.ts. Goal: two `OlmMachine` instances (fake user ids
`@a:local`, `@b:local`), feed each machine's outgoing key-upload / key-claim requests to the other
by hand (no Matrix server), establish an Olm session and exchange one to-device encrypted message.
UNVERIFIED: that this can be done without a homeserver in under 1 day; time-box 1 day.
PASS: one message decrypts on the other side. Record: no post-quantum part (F6/F7), API is
Matrix-shaped (user ids, devices, rooms).
E3b. @noble/post-quantum 0.7.1 (MIT): `e3b_mlkem.test.mjs` in
C:\Chat\spike\browser_alt\noble_pq\: keygen/encapsulate/decapsulate round trip for ML-KEM-768 and
1024, sizes. NIST ACVP vector files must be downloaded from GitHub (usnistgov/ACVP-Server):
needs owner approval; without it, mark KAT as NOT RUN. This is a primitive only: combining it
with Olm ourselves would mean implementing PQXDH-like glue = new protocol code = needs audit.
E3c. OpenMLS: desk check only (no Rust unless E2 approved). Record F8. UNVERIFIED: whether the
OpenMLS libcrux provider offers an X-Wing (PQ hybrid) ciphersuite; check docs.rs text only.
Conclusion expected (to be confirmed by E3): NO library runs a post-quantum double-ratchet session
in a browser today without us writing protocol glue. The nearest is classical Olm (E3a).

### A.5 Decision table (fill in at the end of Phase 0, in PHASE0_RESULTS.md)

| E0 | E1 | E2 (wasm) | E3a | Lawyer says | Result |
|----|----|-----------|-----|-------------|--------|
| PASS | PASS | any | any | open source OK or not yet answered | PLAN A-LOCAL (recommended): libsignal in Node; Phase 1 = local Node client + browser UI on 127.0.0.1 (section B). Android later with libsignal's Java/Kotlin binding. |
| PASS | PASS | PASS and owner wants a real web URL | any | open source OK | PLAN A-HYBRID: same as A-LOCAL for Phase 1; our wasm build kept as an experiment for a later web client, labelled "not the secure version". Not used in Phase 1. |
| any | FAIL | any | PASS | any | PLAN B-SPIKE: stop, report to owner. Olm via matrix crypto in browser is possible but classical (no PQ) and needs a new design round. |
| any | any | any | any | must be closed source | PLAN B: vodozemac + OpenMLS + ML-KEM + paid audit. New planning round required; Phase 1 below does NOT apply. |
| FAIL | any | any | any | any | STOP: a vector mismatch means the install or the test is wrong. Report, do not continue. |

---------------------------------------------------------------------------------------------------

## B. ARCHITECTURE DECISION for "web prototype first"

Recommendation: a LOCAL NODE CLIENT with a browser UI (option "thin web UI over a local Node
crypto bridge"), not a hosted web page.
- Each participant runs `node packages/client/src/main.ts --profile alice --port 7101` on their
  own PC. That process holds libsignal (native, the real library) and all keys. The UI is plain
  HTML/JS served by that same process at http://127.0.0.1:7101 and opened in the normal browser.
- Why: it uses the real libsignal now (decision 5 kept), it looks and feels like the web
  prototype (decision 3 kept in spirit), the browser never sees keys, and the "server could send
  malicious JS" problem disappears because the JS is local. It is the same shape Signal Desktop
  uses (native libsignal under a web UI), so the client core can later be wrapped in Electron
  or reused for tests of the Android app. No wasm fork to maintain.
- Cost: people must run a program instead of opening a link; it is a test client, labelled
  "TEST CLIENT - NOT FOR REAL SECRETS" in the UI header. The promised secure version is still
  Android (decision 3 unchanged on that point).
- This DOES change part of decision 3: there will be no public web page that customers open.
  Owner question G1 (Spanish) is in section G.

---------------------------------------------------------------------------------------------------

## C. PHASE 1: 2-person test client (each task <= half a day, do them in this order)

Language: TypeScript run directly by Node 24 (type stripping; only erasable syntax: no `enum`,
no `namespace`, no constructor parameter properties). Type check with `npx tsc --noEmit`.
Relay: Python 3.14 + websockets 15.0.1 (already installed, reused idea from
C:\Juegos\dinosaurios\server\relay_server.py, which is read-only for us).

### C.1 Wire formats

Relay protocol (JSON text frames over WebSocket, all binary values base64url without padding):
Client -> relay
- `{"t":"listen","secret":<32B>}` start receiving for inbox `id = SHA-256(secret)`. Only the
  holder of the secret can read or ack an inbox. One listener per inbox; a new one replaces the old.
- `{"t":"put_bundle","secret":<32B>,"bundle":<bytes>}` store the prekey bundle for `id` (RAM only).
- `{"t":"get_bundle","inbox":<32B id>}` -> bundle or `error no_bundle`.
- `{"t":"send","to":<32B id>,"mid":<16B random>,"body":<sealed sender blob>}` no sender field.
- `{"t":"ack","mid":<16B>}` delete a delivered item from the queue.
Relay -> client
- `{"t":"ok","for":"listen|put_bundle|send"}`, `{"t":"bundle","inbox":..,"bundle":..}`,
  `{"t":"deliver","mid":..,"body":..,"age_min":<int, minutes in queue, rounded down>}`,
  `{"t":"error","reason":"bad_message|rate_limited|too_big|queue_full|no_bundle|busy"}`.
Limits: frame <= 64 KiB, body <= 48 KiB, queue <= 500 items per inbox, max 1000 inboxes,
token bucket 20 msg/s burst 40 per connection, 3 failed `get_bundle` per minute.

Bundle bytes (our container, protobuf NOT used in Phase 1 to avoid a protoc dependency):
JSON `{"v":1,"reg":int,"dev":1,"uuid":str,"ik":b64,"pk_id":int,"pk":b64,"spk_id":int,"spk":b64,
"spk_sig":b64,"kpk_id":int,"kpk":b64,"kpk_sig":b64}` encoded UTF-8.

In-person QR (key verification, mandatory test "QR de llaves"): QR text
`CHAT1:` + base64url(JSON `{"v":1,"alias":str,"inbox":b64,"ik":b64,"bh":b64 SHA-256(bundle)}`),
about 200 bytes. The scanner fetches the bundle from the relay and refuses it unless its SHA-256
equals `bh` and its `ik` equals the QR `ik`. Safety number: `Fingerprint.new(5200, 2, ...)`
(UNVERIFIED parameters: copy what libsignal's own tests or docs use; record the source) shown on
the Safety tab for manual comparison. For testing on one PC, the QR text can be copied and pasted.

Inner plaintext (inside the libsignal ciphertext, never visible to the relay):
`{"v":1,"mid":b64 16B,"kind":"text"|"opened","lang":"en"|"es","text":str,
"quote":{"mid":b64,"text":str}|null,"sent":int ms}` then padded: append 0x80 then 0x00 bytes up
to the next multiple of 160 bytes (the ISO/IEC 7816-4 style padding Signal uses; unpad strips
trailing zeros then one 0x80; reject if missing). Max text 4000 characters. "opened" receipts are
OFF by default (design: read marks optional).

### C.2 Disappearing rules (client side, the relay only enforces the 3 h queue limit)

- On arrival: decrypt immediately (keeps the ratchet in order), keep plaintext ONLY in the Node
  process as a `Uint8Array` in `pending: Map<mid, {bytes, expiresAt}>`, where
  `expiresAt = now + 3h - age_min*60000`. The UI gets only "New message - tap to open".
- Unopened past `expiresAt`: zero-fill the bytes (`bytes.fill(0)`), delete the entry, show
  "Expired unread (3 h)". Relay also drops queue items older than 3 h (sweep every 60 s).
- Tap to open: Node sends the text to the UI once, sets `deleteAt = now + 30 s` (20 s if the
  profile setting `ttlSeconds` is 20; only 20 or 30 accepted). NO countdown in the UI.
  At `deleteAt`: Node zero-fills and deletes; UI removes the bubble and its quote, inserts
  "1 message disappeared after being read" (counter merges consecutive ones).
- Reply quote: the quote text travels inside the reply and is deleted with the reply's own timer.
- Sender's own copy (builder default, owner may change): shown, then deleted 30 s after sending.
- Fixed notice at the top of every chat: "Messages are deleted shortly after they are read."
- Nothing about messages is ever written to disk in Phase 1. Sessions and identity are also
  memory-only (restart = new identity, redo QR). Persistent encrypted storage is Phase 3.
- Honest limit (write in docs/LIMITS.md): JS strings in the browser DOM cannot be zeroized; we
  drop all references and remove the node, but a memory dump of the browser could still find text
  for some time. Screenshots cannot be blocked on desktop.

### C.3 Tasks (numbered, in order; "Test" = what must pass before the next task)

P1.1 Repo skeleton (section D). Root package.json with workspaces, .npmrc, tsconfig.json,
     scripts\test-all.mjs that runs everything below. Test: `npm ci` and `npm test` succeed with
     zero tests.
P1.2 Security tooling first: tasks E1-E5 of section E. Test: as listed there.
P1.3 packages/protocol: move the E0 vectors into packages/protocol/test/vectors.test.ts.
     Test: mandatory test M1 (NIST/spec vectors) passes.
P1.4 packages/protocol/src/stores.ts: in-memory stores (from spike memstores, rewritten in TS,
     with `wipe()` that clears every Map). Test: unit tests for each store incl. removePreKey and
     isTrustedIdentity refusing a changed key.
P1.5 packages/protocol/src/session.ts: `createIdentity()`, `makeBundle()`, `serializeBundle()`,
     `parseBundle()`, `startSession(bundle)`, `encrypt(toAddr, bytes)`, `decrypt(fromAddr, blob)`,
     `pad()`/`unpad()`. This is the ONLY module that imports libsignal. Test: port E1 T1-T9 ->
     mandatory M2 (new key per message / no nonce reuse proxy = T6), M4 (tamper = T5, replay = T4),
     M5 (forward secrecy proxy = T7). Padding tests incl. bad padding rejected.
P1.6 packages/protocol/src/sealed.ts: trust root, server cert, sender cert, seal/unseal.
     Test: port S1-S4.
P1.7 packages/tools/src/make-trust.ts: writes a TEST trust root + server cert into
     C:\Chat\.profiles\_trust\ (gitignored) and issues a sender certificate for a profile uuid
     (`node packages/tools/src/make-trust.ts issue --uuid <uuid>`). Phase 1 shortcut, clearly
     marked: in Phase 2 a certificate service replaces it. Test: issued cert validates with
     `validate(trustRootPub, now)`; expired one does not.
P1.8 relay/relay.py: rooms replaced by inboxes; RAM dicts only (`bundles`, `queues`, `listeners`);
     no files, no database, no `print` of anything about a client; logging fully silenced
     (`logging.getLogger("websockets").handlers=[logging.NullHandler()]`, `propagate=False`, pass a
     silent logger to `websockets.serve`); never read `ws.remote_address`; bind 127.0.0.1 only;
     limits from C.1; 3 h sweep; `PORT` env var default 8800. Test file relay/tests/test_relay.py
     (unittest + asyncio, starts the server in-process on a free port): listen/send/deliver/ack,
     ack by a different secret refused, limits return the right errors, queue item older than 3 h
     (inject a fake clock) is dropped.
P1.9 Relay no-logs test (mandatory M7): relay/tests/test_no_logs.py starts relay.py as a
     subprocess, does 50 sends, stops it, asserts stdout+stderr are empty; plus a static test that
     greps relay.py for `remote_address`, `print(`, `logging.basicConfig`, `open(` and fails if
     found. Also assert no file was created in the relay folder during the run.
P1.10 Relay sees only noise (mandatory M3): relay/tests/test_opaque.py is driven from Node:
     scripts/opaque-check.mjs runs two headless clients (P1.11 code) that exchange a message
     containing a unique 40-char marker and both aliases; a test-only relay flag
     `--dump-state-on-exit <file in OS temp dir>` writes the RAM state; the test asserts the
     marker, the aliases and the sender uuid appear nowhere in the dump (UTF-8, UTF-16, base64,
     hex). Flag must be refused unless `CHAT_TEST_MODE=1`. Limit (document it): this checks the
     relay's data structures, not a raw process memory dump.
P1.11 packages/client/src/net.ts + core.ts: connect to relay, listen with own inbox secret
     (random 32 B per run), publish bundle, `addContactFromQr(text)` (fetch bundle, verify `bh` and
     `ik`), `send(contact, text, quote?)`, receive -> pending map (C.2). Headless mode
     `--headless` for tests. Test: two headless clients in one test process exchange 20 messages
     both ways through a real relay subprocess.
P1.12 QR key exchange (mandatory M8): packages/client/src/qr.ts build/parse the `CHAT1:` text;
     render QR SVG with npm `qrcode` 1.5.4 (pinned). Tests: round trip; a bundle with a different
     `ik` or wrong hash is refused with a clear error; the QR text length is < 400 chars;
     fingerprint strings match on both sides and differ when a third identity is used.
P1.13 packages/client/src/disappear.ts: pure logic of C.2 with an injected clock. Tests with
     `node:test` mock timers: unopened expires at 3 h minus age; opened deletes at exactly 30 s
     (and 20 s when set); no timer value is ever sent to the UI; quote removed with its reply;
     consecutive deletions merge into one placeholder; sender copy deleted at 30 s.
P1.14 Deletion leaves nothing (mandatory M6, part 1: Node and relay): after open + 30 s (fake clock),
     the pending map has no entry, the original Uint8Array is all zeros (test keeps a reference),
     the relay queue has no item (it was acked), and a recursive scan of C:\Chat\.profiles\ and the
     OS temp dir finds no marker. Also scan the Node heap: `v8.writeHeapSnapshot()` to the OS temp
     dir, search for the marker, then delete the snapshot. UNVERIFIED: libsignal native memory is not
     covered by a V8 heap snapshot; document this limit.
P1.15 packages/client/src/ui-server.ts: serve packages/ui/ static files and a local WebSocket
     at 127.0.0.1 only. Per-launch random 32-byte token passed in the URL fragment
     (`http://127.0.0.1:7101/#t=...`), required as the first WebSocket message; reject requests
     whose Host is not `127.0.0.1:<port>` or whose Origin differs (stops other websites and DNS
     rebinding). Headers: strict CSP `default-src 'self'; connect-src ws://127.0.0.1:<port>`,
     no inline script, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`, `Cache-Control:
     no-store`. Tests: wrong token, wrong Host, wrong Origin all refused.
P1.16 packages/ui: index.html, app.js, styles.css, i18n/en.json, i18n/es.json. Screens from the
     mockup: chat list (only Direct chats work in Phase 1; General and Groups shown as
     "Coming in Phase 2"), conversation with fixed notice, reply quote, placeholder, QR tab
     (show my QR, paste/scan contact QR, safety number), language switch EN/ES (English default).
     Header label "TEST CLIENT - NOT FOR REAL SECRETS". No framework, no CDN, no external fonts.
     Test: a node test loads both JSON files and asserts identical key sets; a static test fails if
     any UI or doc file contains a forbidden marketing word (section 0).
P1.17 Deletion leaves nothing (mandatory M6, part 2: browser). Manual checklist in
     docs/PHASE1_MANUAL_TESTS.md: open message, wait 30 s, confirm bubble gone, DevTools Elements
     search for the marker finds nothing, Application tab shows no localStorage/IndexedDB/cache
     entries. Optional automated version with Playwright only if the owner approves (G5).
P1.18 End-to-end script scripts/demo.mjs: starts relay + two clients (alice 7101, bob 7102), prints
     the two URLs. Test: `node scripts/demo.mjs --selftest` exchanges one message headless and exits 0.
P1.19 docs/LIMITS.md and docs/THREAT_MODEL_PHASE1.md (short, honest): what Phase 1 protects
     and what it does not (local PC compromise, browser memory, screenshots, relay sees inbox ids,
     sizes and timing while running, IP visible at the network level even though not logged).
P1.20 Phase gate: `npm test` runs every test above + secret scan + pin check + advisory check;
     all green -> write PHASE1_RESULTS.md with versions, hashes, test count, date.

### C.4 Mandatory Phase 1 tests (from the design) mapped to tasks

| # | Design test | Task(s) |
|---|-------------|---------|
| M1 | NIST/spec vectors | P1.3 (HKDF RFC 5869, X25519 RFC 7748, AES-GCM-SIV RFC 8452; ML-KEM KAT only via Rust if E2 approved, else recorded as upstream-covered UNVERIFIED) |
| M2 | Different key per message, no repeated nonce | P1.5 (T6 proxy) |
| M3 | Server sees only meaningless data (DB and memory) | P1.10 (no DB exists; RAM state dump) |
| M4 | Tampering and replay rejected | P1.5 (T4, T5), P1.8 (ack by wrong secret) |
| M5 | Forward secrecy | P1.5 (T7 proxy) |
| M6 | Deleted at 20-30 s, no text or key in device/memory/server | P1.13, P1.14, P1.17 |
| M7 | Server keeps no IP/time logs | P1.9 |
| M8 | QR key exchange | P1.12 |
| M9 | Continuous: simulated advisory produces an alert | E3 |

---------------------------------------------------------------------------------------------------

## D. REPOSITORY LAYOUT (C:\Chat)

```
C:\Chat
  README.md              (exists)
  .gitignore             (exists; add: .profiles/, .toolchain/, spike/wasm_libsignal/libsignal-src/,
                          *.heapsnapshot, ALERTS.txt, __pycache__/, .venv/)
  .npmrc                 save-exact=true, ignore-scripts=true, audit=true, fund=false
  package.json           private, "type":"module", workspaces: packages/*, scripts: test, typecheck,
                          audit, scan
  package-lock.json      committed; installs only with `npm ci`
  tsconfig.json          strict, noEmit, allowImportingTsExtensions, module nodenext
  docs\                  PLAN_PHASE0_1.md, PINS.md, PHASE0_RESULTS.md, PHASE1_RESULTS.md,
                         LIMITS.md, THREAT_MODEL_PHASE1.md, PHASE1_MANUAL_TESTS.md, RULES_BUILDER.md
  spike\                 Phase 0 only, never imported by packages\
    libsignal_node\  wasm_libsignal\ (if approved)  browser_alt\
  packages\
    protocol\            only place that imports @signalapp/libsignal-client
    client\              local Node client (net, core, disappear, qr, ui-server, main)
    ui\                  static HTML/CSS/JS + i18n
    tools\               make-trust (test certificates)
  relay\                 relay.py, tests\ (Python unittest), requirements.txt (websockets==15.0.1)
  scripts\               test-all.mjs, check-pins.mjs, secret-scan.mjs, advisory-check.mjs,
                         opaque-check.mjs, demo.mjs, hooks\pre-commit
  .profiles\             runtime, gitignored (test trust root only)
  .toolchain\            Rust/protoc if approved, gitignored
```
Reasons: npm because Node and npm are already installed and libsignal ships for Node; TypeScript
for type safety with no build step (Node 24); the cryptographic core is libsignal, written in
Rust (memory-safe), so we write no crypto in a memory-unsafe language; the relay is Python because
the proven pattern and the websockets package already exist, and keeping libsignal out of the
relay keeps it small (whether that matters for AGPL is the lawyer's call, not ours).
Local test commands (no CI):
- Phase 0: `cd C:\Chat\spike\libsignal_node; npm test` (and `npm test` in each browser_alt
  subfolder; E2 commands listed in A.3).
- Phase 1: `cd C:\Chat; npm ci; npm test` (runs `node scripts/test-all.mjs`: typecheck,
  `node --test "packages/**/test/*.test.ts"`, `python -m unittest discover -s relay/tests`,
  secret scan, pin check, advisory check). Manual: docs/PHASE1_MANUAL_TESTS.md.

---------------------------------------------------------------------------------------------------

## E. SECURITY ENGINEERING TASKS (start in Phase 0 setup, finish in P1.2)

E1. Pinning. Exact versions only (`save-exact`), lockfile committed, `npm ci` only.
    scripts/check-pins.mjs fails if: the installed libsignal version != docs/PINS.md, the
    win32-x64 prebuild SHA-256 != PINS.md, any dependency in any package.json uses ^ ~ * or a
    range, or relay/requirements.txt lacks `==`. Test: change PINS.md hash by one character in a
    temp copy -> script exits 1.
E2. Prebuild integrity: also compare `npm ls --all --json` output against a committed snapshot
    (docs/deps-snapshot.json) so a new transitive dependency is noticed. Test: add a fake entry to
    a temp copy of the snapshot -> mismatch reported.
E3. Advisory monitoring: scripts/advisory-check.mjs runs `npm audit --json` (network to the npm
    registry only), plus `cargo audit` in spike/wasm_libsignal if Rust is approved. Any advisory
    that matches a pinned package writes C:\Chat\ALERTS.txt (gitignored), prints a red banner,
    exits 2. `--fixture <file>` reads a fake audit JSON instead of calling npm.
    Simulated-alert test (mandatory M9): scripts/test/advisory.test.mjs feeds
    scripts/test/fixtures/fake-libsignal-advisory.json (an advisory naming
    @signalapp/libsignal-client 0.106.1) and asserts ALERTS.txt is written and exit code is 2.
    Also manual for the owner (no code): GitHub "Watch > Custom > Security alerts" on
    signalapp/libsignal. SMS/e-mail delivery of alerts (like the AI-spend SMS) is NOT built until
    the owner answers G3; it must not reuse or touch anything in femscanner.
E4. Secret scanning before every commit: scripts/secret-scan.mjs scans staged files
    (`git diff --cached --name-only`) for: PEM headers ("BEGIN ... PRIVATE KEY"), `sk_live_`,
    `sk_test_`, `AKIA[0-9A-Z]{16}`, `ghp_`, `xox[bp]-`, Twilio `AC[0-9a-f]{32}`, any 43/44-char
    base64 value next to words key|secret|private|token, files under .profiles/ or .toolchain/,
    files > 1 MB. scripts/hooks/pre-commit runs it; the builder installs it with
    `git config core.hooksPath scripts/hooks` (repo-local setting). Test: in a temp git repo
    under the OS temp dir, stage a file with a fake PEM private key -> commit is blocked; a clean
    file commits.
E5. docs/RULES_BUILDER.md with the rule list below; scripts/test-all.mjs includes a static check
    that fails on `console.log` / `print` of variables named *key*, *secret*, *plaintext*, *text*
    inside packages/protocol, packages/client and relay (allow-list by comment `// log-ok`).
Builder rules (copy into RULES_BUILDER.md):
1. Never log, print, or put in an error message: keys, secrets, tokens, plaintext, aliases,
   inbox secrets, or session records. Errors carry codes, not data.
2. Never commit secrets, profiles, heap snapshots, toolchains, or node_modules. Commit by explicit
   path, never `git add -A` / `git add .`.
3. Zeroize what the language allows: `Uint8Array.fill(0)` / `Buffer.fill(0)` on our own buffers
   after use; keep plaintext as bytes, not strings, in Node; call `wipe()` on stores at shutdown.
   Do not claim zeroization for JS strings, the DOM, or libsignal native memory.
4. No new dependency without adding it to PINS.md with version, license and reason; licenses
   allowed without asking: MIT, Apache-2.0, BSD, ISC, AGPL-3.0 (libsignal). Anything else: ask.
5. Use only libsignal for protocol crypto in Phase 1. No hand-written crypto. Node's `crypto`
   only for randomBytes and SHA-256.
6. Never write the forbidden marketing words (section 0).
7. Every task ships with its test; a phase is done only when `npm test` is fully green.

---------------------------------------------------------------------------------------------------

## F. WHAT THE BUILDER MUST NOT DO

1. No deployments, no hosting, no domains, no `git push`, no new remotes. Local commits only, by
   explicit path, with the attribution line required by the session.
2. Never touch, read for edits, or commit in C:\Users\26jul\OneDrive\femscanner. Never edit
   C:\Juegos\dinosaurios (read relay_server.py only).
3. Network: only `npm ci` / `npm install` from registry.npmjs.org and (only after E2 approval)
   crates.io. No other network calls, no telemetry, no external CDNs in the UI.
4. No installs outside C:\Chat and the npm user cache. No global npm installs. No pip installs
   (websockets 15.0.1 is already installed; if it is missing, ask).
5. Servers bind 127.0.0.1 only. Binding to the LAN (two real PCs) needs owner approval because
   Windows Firewall will prompt.
6. Do not use real company names, real people, or real messages in tests or fixtures.

Steps that need the owner's explicit approval (ask, then wait):
- A1. Rust toolchain for E2, installed INSIDE C:\Chat so nothing else on the PC changes. The owner
  runs in PowerShell (UNVERIFIED that the gnu host needs no Visual Studio Build Tools; if rustup
  asks for them, stop and ask again):
  ```
  $env:RUSTUP_HOME="C:\Chat\.toolchain\rustup"; $env:CARGO_HOME="C:\Chat\.toolchain\cargo"
  Invoke-WebRequest https://win.rustup.rs/x86_64 -OutFile C:\Chat\.toolchain\rustup-init.exe
  C:\Chat\.toolchain\rustup-init.exe -y --no-modify-path --profile minimal --default-host x86_64-pc-windows-gnu
  C:\Chat\.toolchain\cargo\bin\rustup.exe target add wasm32-unknown-unknown
  C:\Chat\.toolchain\cargo\bin\cargo.exe install wasm-pack --locked
  C:\Chat\.toolchain\cargo\bin\cargo.exe install cargo-audit --locked
  ```
- A2. protoc for E2: download the Windows zip from https://github.com/protocolbuffers/protobuf/releases
  into C:\Chat\.toolchain\protoc (version to be chosen and pinned at that time).
- A3. `git clone --depth 1 --branch v0.106.1 https://github.com/signalapp/libsignal.git
  C:\Chat\spike\wasm_libsignal\libsignal-src` (UNVERIFIED that the tag is named exactly v0.106.1).
- A4. Downloading NIST ACVP ML-KEM vector files (E3b).
- A5. Playwright and its browser download (outside C:\Chat, ~hundreds of MB) for automated UI tests.
- A6. Any SMS/e-mail alert service (G3), any LAN binding, any license other than rule 4.

---------------------------------------------------------------------------------------------------

## G. OPEN QUESTIONS FOR THE OWNER (simple Spanish; default applies if no answer)

G1. Libsignal no funciona dentro de una página web normal. Propongo que el "prototipo web" sea un
    programa que corre en tu PC y se ve en el navegador (no una página que los clientes abren
    por internet). Así usamos libsignal de verdad desde el día uno. Android sigue siendo la
    versión segura. Esto cambia un poco la decisión 3. ¿Estás de acuerdo?
    Recomendado por defecto: SÍ.
G2. ¿Me das permiso para instalar Rust y protoc DENTRO de C:\Chat (no toca nada más de la PC) y
    bajar el código de libsignal de GitHub, para probar 2 días si libsignal se puede llevar al
    navegador? Recomendado por defecto: NO por ahora; esa prueba se marca "no hecha" y no frena nada.
G3. Cuando salga una falla de seguridad en libsignal, ¿quieres el aviso por SMS/correo (como el aviso
    de gasto de IA) o por ahora basta un archivo ALERTS.txt y un aviso rojo al correr las pruebas?
    Recomendado por defecto: archivo + aviso rojo ahora; SMS más adelante.
G4. Libsignal usa ML-KEM-1024 (más fuerte que el 768 del diseño) pero NO firma con ML-DSA: la
    protección post-cuántica cubre el secreto de los mensajes, no la firma de identidad. ¿Aceptas
    eso para las Fases 0-2 sin tocar la criptografía de libsignal?
    Recomendado por defecto: SÍ, aceptar; no agregar cripto propia. Se dice así, sin exagerar.
G5. ¿Permites bajar Playwright (un navegador automático, varios cientos de MB fuera de C:\Chat)
    para probar solo el borrado en pantalla? Recomendado por defecto: NO; se prueba a mano con una
    lista de pasos.

---------------------------------------------------------------------------------------------------

## H. Top risks (for the owner's summary)

1. libsignal outside Signal is unsupported and its API changes without notice: pinning +
   tests + advisory checks reduce but do not remove the maintenance load.
2. No browser build of libsignal exists; a wasm build would be our own fork (E2).
3. Desktop/browser limits: DOM strings cannot be wiped, screenshots cannot be blocked; Phase 1
   is a test client, not the secure product.
4. Sealed sender in Phase 1 uses a locally made test trust root; a real certificate service and
   abuse controls are Phase 2 work.
5. The lawyer has not answered yet; a "must be closed source" answer replaces Phase 1 with Plan B.

---

## ADDENDUM 2026-10-28 - Owner decision on G4 (overrides the default)

G1 = YES (local Node client viewed in browser). G2 = NO (no Rust). G3 = ALERTS.txt + red warning now. G5 = NO (manual checklist).
**G4 = NO: the owner wants post-quantum SIGNATURES from the start (ML-DSA), not only ML-KEM.**

libsignal 0.106.1 signs with classical keys only. So we add a SEPARATE hybrid layer AROUND libsignal (never modifying it):
- Each user has a second identity key: ML-DSA-65 (FIPS 204). The libsignal identity (classical) stays as is.
- Every prekey bundle, and every identity-key change, carries BOTH signatures: the classical one from libsignal and an ML-DSA one over the same bundle bytes. The receiver accepts only if BOTH verify (hybrid: breaking one is not enough).
- Safety number / QR fingerprint must include the ML-DSA public key hash.
- Library candidate: @noble/post-quantum (MIT, no independent audit found). Must pass official NIST ACVP/KAT vectors. Alternative if it fails: liboqs or libcrux bindings.
- New experiment E4 in Phase 0: sign/verify bundles, tamper tests (flip a bit in either signature => reject), swap-key test, KAT vectors, timing/size cost (ML-DSA-65 signature ~3309 bytes, public key 1952 bytes).
- Phase 1 gets a task P1.x "hybrid signature layer" before the relay tasks. Wording rule: say "hybrid post-quantum key exchange (ML-KEM-1024) and hybrid post-quantum signatures (ML-DSA-65, our own layer, pending independent audit)". Never "unbreakable" / "audited".
- Risk: the composition is OUR design, not Signal's. It needs the paid audit before any claim.
