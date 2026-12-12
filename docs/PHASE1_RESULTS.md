> **HISTORICAL (2026-12-11):** this file records an earlier phase (a desktop test client with a Python relay, before Tor, the Android app and the post-quantum envelope). It is kept as written and is NOT the current state. See `THREAT_MODEL.md` and `LIMITS.md`.

# FCyber Chat - PHASE 1 RESULTS (2-person local test client), 2026-10-28

Builder: Sonnet 5.5. Everything below was run on this PC (Windows 11, Node v24.15.0, npm 11.12.1, Python 3.14.4, websockets 15.0.1, OpenSSL 3.5.5 inside Node).
Wording: hybrid post-quantum key exchange (ML-KEM-1024, from libsignal) and hybrid post-quantum signatures on identity bundles (ML-DSA-65, our own layer, pending independent audit). No independent security review of anything here exists. The client is a TEST CLIENT, NOT FOR REAL SECRETS.

## How to run
```
cd C:\Chat
npm ci
npm test          (= node scripts/test-all.mjs)
node scripts/demo.mjs [--selftest]
```
Last runs: after a fresh `rm -rf node_modules; npm ci`, `npm test` was run repeatedly and ended `steps: 8, failed: 0, tests: 141, pass 141, fail 0, skipped 0, RESULT: ALL GREEN` (123 Node tests + 18 Python relay tests). One earlier run had a one-off failure of the demo self-test step (0.4 s, no output captured, not reproduced in 30+ further runs); the self-test now retries the relay start with a new port and `test-all` prints the exit status of a failing step. `npm test` takes about 35 s. The Phase 0 suites still pass on their own (`spike/libsignal_node`: 54 tests, 52 pass, 2 skipped by design; `noble_pq`: 4 pass, 1 skip).
The 8 steps: typecheck (tsc --noEmit, strict), node-tests, relay-tests, static-checks, secret-scan, pin-check, demo-selftest, advisory-check (npm registry; exit 3 = offline = warning only).
Commits are local only (no remote, no push); `git log` in C:\Chat lists them.

## Owner decisions applied
1. npm audit alerts (zod, uuid): FIXED with `overrides` in the root package.json (zod 4.6.7, uuid 13.0.2); the whole suite passes with them, `npm audit` reports 0 vulnerabilities, libsignal stays 0.106.1 (hash a45321b2...3350d17 unchanged after a fresh `npm ci`). Note: this makes the installed @signalapp/types run against newer zod/uuid than it was published with (its own declared versions are exact 4.3.6 / 13.0.0, so `npm ls` prints "invalid" for them; harmless but visible). Only libsignal's tests-by-us were run against this combination, not Signal's own test suite. ALERTS.txt updated with the resolution. Decision recorded in docs/PINS.md and docs/deps-snapshot.json.
2. NIST/RFC data downloaded into C:\Chat\spike\vectors only (see MANIFEST.txt for source commit and SHA-256): RFC 5869, 7748, 8452 texts and the ACVP-Server `internalProjection.json` files for ML-DSA keyGen/sigGen/sigVer and ML-KEM keyGen/encapDecap. Results in "M1" below. Fetch script for a fresh clone: `node scripts/fetch-vectors.mjs` (hash-checked; not part of `npm test`; the big JSON files are not committed).
3. Phase 1 done with the hybrid signature layer first, with timestamp and expiry, and the Fingerprint parameters verified.

## RFC fixtures typed from memory vs the real RFC text
Compared every hex value of Phase 0's `e0_vectors.test.mjs` with the downloaded RFC text (`spike/libsignal_node/e0b_rfc_text.test.mjs`, and again in `packages/protocol/test/vectors.test.ts`): HKDF TC1-3 OKM, X25519 (both private keys, both public keys, shared secret) and the two AES-256-GCM-SIV values all appear in the RFC text. MISMATCHES FOUND: none. In addition all 24 AES-256-GCM-SIV vectors of RFC 8452 Appendix C.2 (instead of the 2 typed in Phase 0) are now parsed out of the RFC text and checked against libsignal, with bit-flip and wrong AAD/nonce rejection for each.

## libsignal Fingerprint parameters
Result: iterations = 5200 is correct. libsignal's package contains no documentation of it, so it was verified empirically: `Fingerprint.new(5200, v, "+14152222222", keyA, "+14153333333", keyB)` with the two identity keys of Signal's published NumericFingerprintGenerator test vector produces exactly the 60 digits `300354477692869396892869876765458257569162576843440918079131` that I know from Signal's own unit test (both v1 and v2; the version argument changes only the scannable encoding, not the digits; 1024 iterations gives different digits). Caveat: the expected digits come from my memory of that test, but 60 digits cannot match by chance. Test H9. We use version 2.

## Tasks P1.1 - P1.20
| Task | Result | Evidence |
|---|---|---|
| Hybrid signature layer (first) | PASS | `packages/protocol/src/hybrid.ts`; tests K0-K3, H1-H9, F1-F7 (22 tests). Bundle now carries `iat`/`exp` inside the signed bytes (v2 encoding). Rejects: expired, issued more than 5 min in the future, lifetime over 7 days, exp <= iat, rollback to an older bundle than the newest seen for a pinned contact, any tampering with either signature or field (every byte of both signatures flipped: 0 accepted), swap-key attacks, downgrade (missing/empty/short signatures). Rotation statements also carry a timestamp (30 day maximum age). Gate `startSession` refuses before libsignal sees the bundle (F6). |
| P1.1 skeleton | PASS | workspaces, `.npmrc` (save-exact, ignore-scripts), tsconfig strict, `scripts/test-all.mjs` |
| P1.2 security tooling E1-E5 | PASS | `check-pins.mjs` (version, native hash, exact versions, requirements `==`, dependency snapshot) with tests that flip one hash character / add a fake entry; `advisory-check.mjs` + simulated advisory test (M9); `secret-scan.mjs` + hook (temp-repo test blocks a fake PEM key, other shapes covered); `static-checks.mjs` (no logging of key/secret/plaintext/text, libsignal import confined to protocol/src, no Node signing/encrypting); `RULES_BUILDER.md`. `git config core.hooksPath scripts/hooks` is set in this repo. |
| P1.3 vectors | PASS | `vectors.test.ts` (10), `nist-kat.test.ts` (5): see M1 |
| P1.4 stores | PASS | `stores.test.ts` (6): removePreKey, kyber one-time deletion, TOFU and changed-key refusal, pin/retrust, wipe zero-fills |
| P1.5 session | PASS | `session.test.ts` (11): T1-T9 ported (plus padding P1, P2). Note: `session.encrypt/decrypt` are used by tests only; the client uses sealed-sender encrypt/decrypt which performs the same libsignal encryption. |
| P1.6 sealed sender | PASS | `sealed.test.ts` (6): S1-S4, S2b |
| P1.7 make-trust | PASS | `packages/tools` (3 tests incl. CLI): issued cert validates, expired and other-root fail |
| P1.8 relay | PASS | `relay/relay.py`, `test_relay.py` (15 tests): listen/send/deliver/ack, ack by a different secret refused (item stays), replaced listener, bundles, 3 failed get_bundle per minute, 3 h expiry by fake clock, limits (too_big, queue_full at 500, busy at 1000 inboxes, token bucket 20/s burst 40), malformed input |
| P1.9 no logs (M7) | PASS | `test_no_logs.py` (3): 50 sends + error paths leave stdout and stderr empty and no file in the relay folder or working dir; static scan of relay.py finds no `remote_address`, `print(`, `basicConfig`, `open(`; `--dump-state-on-exit` refused without `CHAT_TEST_MODE=1` |
| P1.10 relay sees only noise (M3) | PASS | `privacy.test.ts`: see M3 |
| P1.11 client core | PASS | `core.test.ts` (10): 20 messages both ways through a real relay subprocess, session glare, quote, unicode, 4000 chars, unknown sender dropped, stale bundle refused, stop() wipes. FOUND AND FIXED A REAL BUG while stress-testing: when the contact wrote first and we then replied, the client created a second session from the contact's bundle instead of reusing the incoming one; about 40% of runs failed at the 5th round trip with `session not found`. Fixed (reuse an existing session); regression test added and a 40-round stress run (ordinary and glare starts, 12 round trips each) had 0 failures afterwards. |
| P1.12 QR (M8) | PASS | `qr.test.ts` (7): see M8 |
| P1.13 disappearing logic | PASS | `disappear.test.ts` (13) with an injected fake clock (own `FakeClock`, not node mock timers) |
| P1.14 deletion leaves nothing (M6 part 1) | PASS | `privacy.test.ts`: see M6 |
| P1.15 UI server | PASS | `ui-server.test.ts` (6): wrong token, wrong Host, wrong or missing Origin refused; CSP/headers; traversal and POST refused; full functional run through the UI socket |
| P1.16 UI | PASS with a caveat | `packages/ui` (index.html, app.js, styles.css, en.json, es.json); `ui.test.ts` (7): identical i18n keys and placeholders, mockup texts, `TEST CLIENT - NOT FOR REAL SECRETS`, no inline script/handler/external URL/storage API/timer, every id used by app.js exists, forbidden words nowhere. CAVEAT: `app.js` passes a syntax check and is exercised only through its socket protocol by the server tests; NOBODY HAS LOADED THE PAGE IN A REAL BROWSER YET (no browser automation approved, and I did not use the owner's browser). The manual checklist is the first real test of the screens. |
| P1.17 deletion in the browser (M6 part 2) | NOT RUN | `docs/PHASE1_MANUAL_TESTS.md` is written; it needs a human with a browser |
| P1.18 demo | PASS | `scripts/demo.mjs`; `--selftest` exchanges one message headless through a real relay and exits 0 (also a step of `npm test`). Normal mode was started once and printed both URLs. |
| P1.19 docs | PASS | `docs/LIMITS.md`, `docs/THREAT_MODEL_PHASE1.md` |
| P1.20 gate | PASS | `npm test` runs everything above; 3 consecutive green runs from a clean install |

## Mandatory tests M1-M9
| # | Result | Evidence |
|---|---|---|
| M1 NIST / spec vectors | PASS (with stated limits) | RFC 5869 TC1-3, RFC 7748 6.1, RFC 8452 C.2 (24 vectors) against libsignal, expected values taken from the real RFC text. NIST ACVP against `@noble/post-quantum` 0.7.1: ML-DSA-65 keyGen 25/25, sigGen 6 groups x 15 (pure, internal, external-mu; each deterministic and hedged) 90/90 plus HashML-DSA 10 of 30 (the other 20 use hashes that noble refuses or that I did not map, e.g. SHAKE, SHA-224; we do not use HashML-DSA), sigVer 15+15+15 = 45 plus 5 of 15 HashML-DSA (including every modified-signature rejection case); ML-KEM-1024 keyGen 25/25, encapsulation 25/25, decapsulation incl. implicit rejection 10/10, encapsulation-key check 10/10, decapsulation-key check 10/10. Total 255 vectors passed, 0 failed, 30 not applicable. LIMIT: the ML-KEM vectors test noble's ML-KEM, NOT the ML-KEM inside libsignal (the Node API does not expose it); that remains covered only indirectly (sessions work, T9 shows the ML-KEM part is required, key size matches) and by upstream's own Rust tests, which we did not run. The ML-DSA vectors test the exact library used by our layer. |
| M2 new key per message / no nonce reuse | PASS (proxy) | T6: 1000 encryptions of one plaintext, 1000 distinct ciphertexts, counters strictly increasing. libsignal does not expose message keys, so this is a proxy, not a proof. |
| M3 relay sees only meaningless data | PASS (data structures, not process memory) | `privacy.test.ts`: relay run in test mode with a queued message at exit; the dumped state (bundles, queue, listeners) contains no marker, no aliases (searched as UTF-8, UTF-16LE, hex, base64, base64url) and, in queue/listener state, no sender or receiver uuid; controls prove the dump holds a queued message and both bundles. Bundles legitimately contain the owner's uuid and public keys. This checks the relay's data structures, not a raw memory dump of the process. |
| M4 tamper and replay rejected | PASS | T4 (replay of whisper and prekey messages: DuplicatedMessage), T5 (every byte of a message x 3 bit patterns: 0 accepted; the session still works afterwards), relay: ack by a different secret refused, and the hybrid signature layer rejects every flipped signature byte |
| M5 forward secrecy | PASS (proxy) | T7: a snapshot taken before decryption can decrypt, a snapshot taken after cannot, and the stored state does not contain the plaintext. Not a proof. |
| M6 deleted, nothing left (part 1: Node, relay, disk, heap) | PASS | after open + 29.999 s the message exists, at 30 s it is gone; the Uint8Array handed out is all zeros; sender copy gone at 30 s; chat view shows only the placeholder; relay queue empty (dumped); 0 marker hits in `.profiles` (directory absent) and in 45 recently modified files of the OS temp folder; V8 heap snapshot (14 MB) has 0 hits for the marker in 9 encodings after deletion, with a positive control (a live string with the marker IS found). An unopened message expires at exactly 3 h and is zeroed. LIMIT: libsignal native memory is not covered by a V8 snapshot; strings in the browser cannot be zeroized (part 2 below). |
| M6 part 2 (browser) | NOT RUN | manual checklist only |
| M7 relay keeps no IP/time logs | PASS | see P1.9. The relay keeps the time a message entered the queue in RAM (needed for the 3 h expiry) and never reads peer addresses. |
| M8 QR key exchange | PASS | QR text < 400 characters even with a 32-character alias (307 in the test); a bundle with a different identity key, different ML-DSA key or different bundle hash is refused with a distinct code (`qr_ik_mismatch`, `qr_pq_mismatch`, `qr_hash_mismatch`); a forged QR through the real relay (attacker swaps the inbox, or the hash, or the pq hash) adds no contact; strict parsing; safety numbers are equal on both sides and differ for a third identity |
| M9 simulated advisory produces an alert | PASS | `scripts/test/advisory.test.mjs`: a fake report naming @signalapp/libsignal-client 0.106.1 writes the alerts file, prints a red banner and exits 2; an accepted advisory does not fail; a clean report is clean. The real `npm audit` is also run on every `npm test` (currently 0 vulnerabilities). |

## Deviations from the plan (all deliberate; none changes a closed decision)
- Inner plaintext is binary framed (`[u32 meta length][meta JSON without user text][text bytes][quote bytes]`, then padded to 160) instead of JSON with the text inside, so message text is never a JS string in Node (rule 3). Padding scheme as planned.
- The bundle wire format is JSON v2 with the hybrid fields (ML-DSA key, both signatures, iat/exp). QR carries the classical key, SHA-256 of the ML-DSA key and SHA-256 of the whole signed bundle.
- Relay: transport hard limit 128 KiB so that a too-big frame (> 64 KiB logical limit, > 48 KiB body) gets a `too_big` answer instead of a dropped connection (a 48 KiB body is 64 KiB in base64).
- Sessions are created at the first send, not when the QR is scanned, and an existing incoming session is always reused (bug fix above).
- `packages/protocol` is the only place that imports libsignal in `src`; tests may import it directly. Value types needed elsewhere are re-exported from `packages/protocol/src/reexport.ts`.
- `opened` read receipts (off by default in the plan) are not implemented.
- The client refuses a relay URL that is not on this PC.

## Open issues (honest list)
1. The UI has never been loaded in a real browser (see P1.16/P1.17). Run docs/PHASE1_MANUAL_TESTS.md before judging the screens. I did not use the owner's Chrome or any browser automation.
2. The hybrid layer is our own composition around libsignal and uses @noble/post-quantum, which says it has no independent audit; paid review needed before any claim. JS timing/side-channel behaviour was not assessed. The ML-DSA signature is not bound into the libsignal handshake; the session itself authenticates classically.
3. ML-KEM inside libsignal is still not tested by us directly (M1 limit above).
4. Only one one-time prekey and one one-time ML-KEM prekey per bundle; a stranger can burn them (documented in LIMITS.md). Phase 2 needs a pool plus a last-resort key. [ADDRESSED in Phase 2, see docs/PHASE2_RESULTS.md.]
5. Overrides run @signalapp/types against zod 4.6.7 / uuid 13.0.2 (exact versions it was not published with). All our tests pass, but this is a combination upstream does not test. Revisit when libsignal releases a version that fixes these dependencies itself, then delete the overrides.
6. Node v24.15.0 is below the 24.18.1 declared by @signalapp/types (npm warning). The dependency snapshot contains a platform-specific TypeScript binary (win32-x64), so `check-pins` on another OS needs `--update-snapshot` after review; the libsignal native hash is checked only for platforms listed in docs/PINS.md (win32-x64, win32-arm64, linux-x64).
7. NIST vector JSON files are not committed (size); `npm test` fails with a clear message if they are missing and `node scripts/fetch-vectors.mjs` restores them from the pinned ACVP-Server commit after a hash check. The RFC texts are committed.
8. HashML-DSA NIST cases that use SHAKE/SHA-224/other hashes were not run (not used by us).
9. `TEST CLIENT` runs on 127.0.0.1 only. Binding to the LAN for two real PCs needs the owner's approval (Windows Firewall prompt).
10. libsignal is AGPL-3.0-only; the lawyer has not answered; Plan B (closed source) would replace this stack.
11. Time-dependent behaviour (24 h bundle and sender-certificate validity, 3 h expiry) depends on the PC clock.
12. Old copy of `C:\Chat\ALERTS.txt` kept (gitignored) with a resolution note appended.

## Addendum: "Delete chat" button (2026-10-29)
What it does: a button in every conversation header (EN `Delete chat`, ES `Borrar chat`), one inline confirmation (`Delete everything now?` Yes / Cancel; no browser dialog), then at once: all messages of that conversation (sent, opened, unopened) are zero-filled and forgotten in the Node client, their timers cancelled, the history placeholders removed, the quote bar and draft in the page cleared. The chat row shows `No messages yet`. The contact and the libsignal session stay. Then a `wipe` control message is sent to the other side.

Wire format: the same binary inner frame as text messages (`[u32 meta length][meta JSON][text][quote]`, padded to 160), with `kind: "wipe"` and zero text/quote lengths (a `wipe` carrying any text or quote is rejected as `bad_inner`). It travels inside the sealed-sender channel, so it is authenticated like any message from a contact. The receiver wipes the conversation and shows `The other person deleted this chat` (ES `La otra persona borró este chat`); list preview `Chat deleted`.

Replay and forgery: no new mechanism; a replayed wipe blob is rejected by libsignal (duplicate message) and dropped as `unseal_failed`, so it cannot wipe newer messages; a forged blob or a wipe from a non-contact is dropped. Tested.

Relay (item 4): NOT implemented, deliberately. The relay protocol only lets the recipient `ack` its own inbox; the relay does not know who sent what, by design. Letting a sender delete queued items would need a new operation keyed on the message id as a bearer secret, and dropping individual queued ciphertexts breaks libsignal's counters (a skipped first/pre-key message can stall the other side's session). Instead, order does the work: a message queued before the wipe request is delivered before it and is wiped by it when the other app comes online. Nothing in the relay changed; its tests and the no-logs rule are untouched.

Other changes: all Spanish strings in `es.json` now carry accents (`Aún`, `pestaña`, `después`, `desapareció`, ...). A reply quote is now cleared by the page when the quoted message is gone (also after the normal 30 s deletion).

Tests added (11): Disappear.wipePeer unit tests (2), local + remote wipe with running timers and session survival, wipe in the 3 h state, wipe without session / unknown contact, replayed and forged wipe, wipe from a non-contact, heap + relay check after wipe (marker absent from the V8 heap on both sides, relay queue empty, relay silent), UI socket wipe (page receives empty chat, neutral preview, no old text; other page gets the neutral line), CSP unchanged, UI i18n/ids/accents/no dialogs. `npm test`: 152 tests, all green (was 141). NOT verified: the page itself in a real browser (see Test F in docs/PHASE1_MANUAL_TESTS.md).
