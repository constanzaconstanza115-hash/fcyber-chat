> **HISTORICAL (2026-12-11):** this file records an earlier phase (a desktop test client with a Python relay, before Tor, the Android app and the post-quantum envelope). It is kept as written and is NOT the current state. See `THREAT_MODEL.md` and `LIMITS.md`.

# FCyber Chat - PHASE 0 RESULTS (spike), 2026-10-28

Builder: Sonnet 5.5. Everything here was run on this PC (Windows 11, Node v24.15.0, npm 11.12.1). Owner answers applied: G1 yes, G2 NO (no Rust, E2 not run), G3 ALERTS.txt, G4 NO (added ML-DSA-65 hybrid layer, E4), G5 NO.
Wording rule kept: no independent security review exists for any of this, and nothing here claims more than the tests show.

## Summary

| Experiment | Result |
|---|---|
| Setup / pin | PASS (libsignal exactly 0.106.1; SHA-256 recorded in docs/PINS.md) |
| E0 known-answer vectors | PASS (HKDF RFC 5869 x3, X25519 RFC 7748, AES-256-GCM-SIV RFC 8452 x2; ML-KEM KAT skipped by design) |
| E1 PQXDH session + sealed sender | PASS (T1-T9 and S1-S4 green, plus S2b) |
| E2 libsignal to WASM | NOT RUN (owner G2 = NO; per plan treated as FAIL in the table, which does not block row 1) |
| E3a matrix-sdk-crypto-wasm (Olm) | PASS (classical only, no post-quantum) |
| E3b @noble/post-quantum ML-KEM | PASS for round trip, sizes, and interop with OpenSSL; official NIST ACVP KAT NOT RUN |
| E3c OpenMLS | DESK ONLY, not verified (no web access allowed; only the planner's note F8 repeated) |
| E4 ML-DSA-65 hybrid signature layer | PASS on all own tests; official NIST ACVP KAT NOT RUN (replaced by interop vs OpenSSL 3.5.5) |

Decision table outcome: **PLAN A-LOCAL** (E0 PASS, E1 PASS, lawyer not answered). A-HYBRID does not apply (E2 not run). Plan B is not triggered. Phase 1 may start once the owner gives the go-ahead; Phase 1 needs the extra task "hybrid signature layer" (see Open issues).

## How to reproduce

```
cd C:\Chat\spike\libsignal_node ; npm ci ; npm test
cd C:\Chat\spike\browser_alt\matrix_crypto ; npm ci ; npm test
cd C:\Chat\spike\browser_alt\noble_pq ; npm ci ; npm test
node e1_report.mjs        (in libsignal_node: sizes and timings)
```
Final `npm test` in libsignal_node: `tests 40, pass 38, fail 0, skipped 2` (the 2 skips are the ML-KEM KAT in E0 and the ACVP ML-DSA KAT in E4; both are explicit `skip` entries with reasons). matrix_crypto: 1 pass. noble_pq: 4 pass, 1 skip (ACVP).

## Setup (A.0): PASS
- package.json: `"@signalapp/libsignal-client": "0.106.1"` (no caret), `"@noble/post-quantum": "0.7.1"`, `"type":"module"`, `"test":"node --test"`; `.npmrc` has `save-exact=true`, `ignore-scripts=true`.
- `npm ls @signalapp/libsignal-client` prints `0.106.1`; `import(...)` prints `ok`.
- win32-x64 prebuild SHA-256 `a45321b2983194d0e2436dd503aa886e44894bc0c780fc23416a82a5b3350d17`, same after `npm install` and `npm ci`. Details in docs/PINS.md.
- `npm audit` reports 4 findings, all in TRANSITIVE JS dependencies of @signalapp/types (zod 4.3.6 memory exhaustion, uuid 13.0.0 bounds check); nothing against the native libsignal code. Written to C:\Chat\ALERTS.txt (G3, gitignored). Not fixed (see Open issues).

## E0 known-answer vectors: PASS
File: spike/libsignal_node/e0_vectors.test.mjs. Command: `node --test e0_vectors.test.mjs` -> 10 pass, 1 skipped, 0 fail.
- HKDF-SHA256 RFC 5869 test cases 1, 2, 3 through libsignal `hkdf()` match byte for byte; salt=null equals empty salt. Fixtures also match Node's own `crypto.hkdfSync`.
- X25519 RFC 7748 section 6.1: both public keys and the shared secret (4a5d9d5b...1742) match in both directions; public key serialisation is 33 bytes starting with 0x05 (confirmed). Fixtures also match Node `crypto.diffieHellman`.
- AES-256-GCM-SIV RFC 8452 Appendix C.2: the 2 vectors included (empty plaintext -> tag 07f5f416...400f; 8-byte plaintext -> c2ef328e...df28) match exactly; decrypt round-trips; a flipped bit in the first byte or in the tag throws; wrong AAD or nonce throws.
- ML-KEM-1024: skipped (not exposed by the Node API; upstream Rust KATs not run by us).

HONEST LIMITS: no network was allowed, so the RFC hex values were typed from the builder's memory, not copied from the RFC text. They all matched the library exactly (a wrong memory would have produced a mismatch), and HKDF/X25519 were additionally cross-checked with Node's independent implementation. Only 2 of the RFC 8452 C.2 vectors were included. Please have a human compare the fixtures with the RFC text once.

## E1 PQXDH session with in-memory stores: PASS
Files: memstores.mjs, party.mjs, e1_common.mjs, e1_session.test.mjs, e1_sealed.test.mjs, e1_report.mjs. Command: `node --test e1_session.test.mjs e1_sealed.test.mjs` -> 14 pass, 0 fail.
- T1 round trip both ways: PreKey message first, Whisper after the reply; one-time prekey 1 removed; Kyber key consumed and `markKyberPreKeyUsed` called once. PASS
- T2 100 alternating + 50 in a row. PASS
- T3 out of order (5,3,1,2,4) both while still PreKey type and after the handshake. PASS
- T4 replay throws `ErrorCode.DuplicatedMessage` (Whisper and PreKey replays). PASS
- T5 tamper: version, header, body, first and last MAC byte each rejected and the next good message still decrypts; plus an exhaustive test of every byte x 3 bit patterns of one message: 0 accepted. PASS. (A first version of this test failed because of a test bug: positions were computed from a different message length. A probe over every byte and bit showed the library accepted no tampered variant. Fixed in the test.)
- T6 1000 encryptions of the same plaintext: 1000 distinct ciphertexts, counters strictly increasing. PASS (proxy only; libsignal does not expose message keys)
- T7 forward-secrecy proxy: control snapshot taken BEFORE decrypting can decrypt; snapshot taken AFTER cannot; stored state does not contain the plaintext. PASS (proves the old message key is gone from the state, not a security proof)
- T8 new identity for Bob: `processPreKeyBundle` throws `UntrustedIdentity` until the store explicitly re-trusts; then it works. PASS
- T9 PQ part really used: PreKey message is 1894 bytes for a 100-byte text; with Bob's Kyber key removed decryption throws and the one-time prekey is NOT burned; restoring the key decrypts the same message. PASS
- S1 trust root / server cert / sender cert validate (wrong root fails). S2 sealed-sender round trip returns the sender UUID, wrong trust root rejected; S2b works also as the very first (PreKey) message. S3 the blob contains neither the UUID (UTF-8 or 16 raw bytes), the plaintext, nor Alice's identity key. S4 expired certificate rejected at decrypt (control: same cert accepted at an earlier time). All PASS.

Sizes and timings (`node e1_report.mjs`, one run on this PC, not a benchmark):
- Bundle public parts: identity 33, one-time EC 33, signed EC 33 + sig 64, Kyber (ML-KEM-1024) 1569 + sig 64 -> about 1816 bytes with ids.
- PreKey message (100 B text) 1894 B; Whisper 168 B; sealed-sender blob 563 B.
- Whisper encrypt 0.12 ms, decrypt 0.21 ms; full handshake + first message + decrypt 1.7 ms.

NOTE for QR design: the Kyber key alone is 1569 B, so a QR cannot carry a full bundle; keep the planned QR with a SHA-256 hash of the bundle.

## E2: NOT RUN
Owner answered G2 = NO. No Rust, protoc, or libsignal clone was installed. libsignal remains Node-native only; there is no browser build. Per the plan this counts as FAIL in the table but the A-LOCAL row accepts "any".

## E3 browser alternatives
- E3a (spike/browser_alt/matrix_crypto, @matrix-org/matrix-sdk-crypto-wasm 18.9.0, Apache-2.0): PASS. Two `OlmMachine`s with fake ids `@a:local`/`@b:local`, requests shuttled by hand (fake /keys/query and /keys/claim responses built from the other machine's upload body), one to-device message encrypted with `Device.encryptToDeviceEvent` and decrypted by `receiveSyncChanges`. Took under an hour. The algorithm is `m.olm.v1.curve25519-aes-sha2`: classical only, NO post-quantum part, Matrix-shaped API (users, devices).
- E3b (spike/browser_alt/noble_pq, @noble/post-quantum 0.7.1, MIT): ML-KEM-768 and ML-KEM-1024 round trip OK; sizes OK (pk 1184/1568, ciphertext 1088/1568, secret 32); tampered ciphertext gives a different secret (implicit rejection); same 64-byte seed gives the same public key in noble and in OpenSSL 3.5.5; encapsulate in noble + decapsulate in OpenSSL and the reverse give equal shared secrets. The ML-KEM-1024 public key is 1568 B, consistent with libsignal's 1569 (1 type byte), which supports the plan's finding that libsignal uses ML-KEM-1024. Official NIST ACVP KATs: NOT RUN (download not approved).
- E3c OpenMLS: not checked. No documentation could be read (no network beyond npm). Keep the planner's note F8 as UNVERIFIED.

Conclusion: unchanged from the plan. In a browser there is today only classical Olm (E3a) or raw ML-KEM/ML-DSA primitives (E3b/E4) that we would have to glue into a protocol ourselves, which is new protocol code and needs an audit.

## E4 ML-DSA-65 hybrid signature layer (owner G4 = NO): PASS with caveats
Files: spike/libsignal_node/hybrid.mjs, e4_hybrid.test.mjs. Command: `node --test e4_hybrid.test.mjs` -> 14 pass, 1 skipped (official ACVP), 0 fail.

Design (wraps libsignal, never modifies it): each user has the libsignal classical identity key plus a second identity key ML-DSA-65. A bundle (registration id, device, uuid, both identity public keys, one-time/signed/Kyber prekeys with ids and their libsignal signatures) is encoded canonically (length-prefixed, versioned domain tag) into bytes M. `sigC` = libsignal identity-key signature over M, `sigPQ` = ML-DSA-65 signature over the same M with FIPS 204 context string `chat-v1/bundle`. The receiver accepts only if BOTH verify, and (when the contact is already known) only if both identity keys equal the pinned pair. Identity change statement: old and new keys (classical and ML-DSA) all four sign `old||new`. Safety number: libsignal `Fingerprint` (classical, iterations 5200 / version 2: UNVERIFIED values) plus our own 30-digit SHA-256 number over both parties' ids, classical keys and hashes of the ML-DSA keys.

Tests:
- K0 sizes: public key 1952, secret key 4032, signature 3309, seed 32. PASS
- K1 same seed -> same public key in noble and in OpenSSL 3.5.5 (random seeds and a zero seed). PASS
- K2 interop both directions (noble sig verified by OpenSSL; OpenSSL sig verified by noble), with negative controls. PASS
- K3 context separation. PASS
- H1 valid bundle, with and without pinned identity. PASS
- H2 flip a bit in every byte of the classical signature: 0 accepted. H2b same for every byte of the 3309-byte ML-DSA signature: 0 accepted (takes about 5 s). PASS
- H3 tampering with any field (keys, signatures, ids, uuid, registration id, device). PASS
- H4 swap-key attacks: substitute the ML-DSA key, substitute the classical key, mix-and-match signatures between two bundles, attacker re-signs with its own keys (valid bundle but refused against the pinned victim: `identity_mismatch`), pinned PQ key mismatch. All rejected. PASS
- H5 / H5b downgrade and malformed input: missing, empty, truncated, all-zero, wrong-length signatures or keys, null input, and a correct signature under a different ML-DSA context. All rejected without throwing. PASS
- H6 identity-change statement: flipping any of the 4 signatures, a statement for a different old identity, and a forged statement claiming the victim's old key are all rejected. PASS
- H7 integration: tampered bundle never reaches libsignal (gate throws `hybrid_verify_failed`); a verified bundle builds the libsignal PreKeyBundle and the PQXDH session works. PASS
- H8 safety number symmetric, differs for a third identity, and changes when ONLY the ML-DSA key changes (the classical number stays identical). PASS

Cost (one run, `node e1_report.mjs`): added per bundle = 1952 (public key) + 3309 (signature) = **5261 bytes** (bundle goes from about 1.8 KB to about 7.1 KB); ML-DSA keygen 1.5 ms, hybrid sign 5.7 ms, hybrid verify 1.6 ms (ML-DSA verify alone 1.5 ms). Secret key 4032 B. A QR cannot carry the ML-DSA key (1952 B); carry its SHA-256 (32 B) inside the existing bundle-hash design.

KAT status: official NIST ACVP vectors for ML-DSA were NOT RUN (download not approved). Replacement evidence is the independent cross-check with OpenSSL 3.5.5 (K1, K2); this is good evidence of agreement but is not the official test suite. @noble/post-quantum says in its own README that it has no independent security review yet. The fallback in the plan (liboqs/libcrux bindings) was not needed because nothing failed.

## Open issues (honest list)
1. Official ACVP KATs (ML-DSA-65, ML-KEM) not run; ML-KEM inside libsignal is not tested by us at all (only by size and by working sessions). Needs owner approval A4 or a human with network.
2. The hybrid layer protects the authenticity of bundles and identity changes at the directory/QR level. The libsignal session itself still authenticates with the classical identity key (PQXDH is post-quantum for confidentiality, not for authentication). The ML-DSA signature is not bound into the libsignal session handshake, and libsignal does not check it: the app must always run `verifyHybridBundle` first (H7 gate). Sealed-sender certificates are also classical only. Do not describe the whole system as quantum-safe authentication.
3. No freshness in the signed bundle (no timestamp/expiry/sequence number), so a stale but valid bundle can be replayed by a directory; add in Phase 1 design.
4. The composition is OUR design, not Signal's, and the ML-DSA library has no independent audit. Paid review needed before any security claim. JS timing/side-channel behaviour of @noble/post-quantum was not assessed.
5. Safety-number parameters for libsignal `Fingerprint` (5200, 2) are from memory, unverified.
6. `npm audit`: zod 4.3.6 and uuid 13.0.0 (transitive via @signalapp/types) have advisories; npm suggests a "fix" that would downgrade libsignal to 0.105.0 (not acceptable). Options (accept / `overrides` / wait) need an owner decision. See C:\Chat\ALERTS.txt. Exposure looks low (we never use uuid v3/v5/v6 with a buffer; zod only inside @signalapp/types) but this was not analysed deeply.
7. RFC fixtures typed from memory (see E0); one human comparison against the RFC text is recommended.
8. T6/T7 are proxies, not proofs. In-memory stores only; nothing here tests persistence.
9. E2 (WASM) and E3c (OpenMLS) not done; there is still no browser build of libsignal.
10. libsignal is AGPL-3.0-only; the lawyer has not answered, so the closed-source question (Plan B) is still open.

## Addendum 2026-10-28 (Phase 1 builder): Phase 0 open issues that Phase 1 closed
- Issue 1 (official KATs not run): ML-DSA-65 and ML-KEM-1024 NIST ACVP vectors now run against @noble/post-quantum, 255 vectors passed, 0 failed (docs/PHASE1_RESULTS.md, M1). ML-KEM inside libsignal is still not directly tested.
- Issue 3 (no freshness): bundles now carry a signed issue time and expiry; see PHASE1_RESULTS.md.
- Issue 5 (Fingerprint parameters): 5200 iterations verified against Signal's published test vector.
- Issue 6 (npm audit): zod and uuid fixed with npm overrides, libsignal still 0.106.1.
- Issue 7 (RFC fixtures from memory): compared with the real RFC text, no mismatch; all 24 RFC 8452 C.2 vectors are now used.
