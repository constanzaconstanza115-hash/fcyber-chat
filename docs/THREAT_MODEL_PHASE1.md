# Threat model, Phase 1 (short and honest)

Scope: two people, each running the local client on a PC they control, one relay process on the same PC (or, later, on a LAN with the owner's approval). Not for real secrets.

## What Phase 1 is meant to protect against
| Threat | Protection | Evidence |
|---|---|---|
| Someone reading the relay's memory or traffic after the fact | Messages are end-to-end encrypted with libsignal; the relay holds only sealed blobs and public bundles | M3 test: no marker, alias, sender uuid in relay state |
| The relay learning who sent a message | Sealed sender: no sender field on the wire | S1-S4, M3 |
| Tampering and replay on the wire | libsignal MAC and message counters | M4 (every byte of a message flipped with 3 bit patterns: none accepted; replay rejected) |
| A contact's key being swapped by the relay/directory (man in the middle) | In-person QR with SHA-256 of the signed bundle; hybrid (classical + ML-DSA-65) signature check; pinned identity; safety numbers | M8 tests, hybrid tests H1-H9, F1-F7 |
| Stale or replayed bundles | Signed validity window (iat/exp), clock skew limit, maximum lifetime, rollback check against the newest bundle seen | F1-F7 |
| A later quantum computer attacking recorded traffic (confidentiality) | PQXDH with ML-KEM-1024 hybridised with X25519 | T9 shows the ML-KEM part is required to decrypt a first message |
| A later quantum computer forging identity bundles | Second signature, ML-DSA-65, must also verify | H2b, H4 (our own layer, not independently reviewed) |
| Other websites or other local users talking to the UI | 127.0.0.1 only, random per-launch token (URL fragment), exact Host and Origin check, CSP, no CDN | ui-server tests |
| Messages left behind after reading | 30 s (or 20 s) deletion, 3 h expiry, zero-fill | M6 tests (Node, relay, files, V8 heap) and the manual browser checklist |
| Ending a conversation before the 30 s timer runs out | "Delete chat" button: at once wipes (zero-fill, timers cancelled, views emptied) every message of that conversation in the Node process and the page, keeps the contact and the session, and sends the other side a `wipe` request inside the normal sealed-sender channel | wipe tests (local, remote, 3 h state, heap) |
| A replayed or forged wipe request | It is an ordinary session message: sealed-sender certificate, libsignal MAC and message counters. A replay or forgery fails `unseal` (dropped as `unseal_failed`); a wipe from a non-contact is dropped | replay/forgery wipe tests |
| Secrets committed by mistake | pre-commit scan, `.gitignore`, pin check | E4 test |
| A known vulnerability in a pinned dependency | `npm audit` on every `npm test`, alert file | M9 test |

## What Phase 1 does NOT protect against
- Compromise of the PC (malware, an attacker with the user's rights, a debugger, a memory dump of the Node or browser process, swap or hibernation files). Zero-filling reduces exposure, it does not make a compromised machine safe.
- Anyone who can see the screen or capture it (shoulder surfing, screenshots, screen recorders).
- The other person keeping or copying the message (a photo of the screen, a copy-paste before it disappears). Disappearing messages are a convenience, not a guarantee.
- The relay operator blocking, delaying or dropping messages, and learning metadata: inbox ids, blob sizes, timing, the number of messages, which connection is attached to which inbox, and IP addresses at the network layer (not logged by our code).
- Traffic analysis by a network observer: blob sizes fall in a few classes because of 160-byte padding of the inner message, but the handshake message is large (about 1.9 KB) and visible as such.
- Authentication inside a session being post-quantum: it is classical (libsignal). A future quantum attacker with a quantum computer who records now and acts later could attack authentication only after the fact; they would need to be active during the session to impersonate.
- Denial of service against the relay (limits exist, but nothing is hardened for an open network).
- A malicious or compromised dependency: mitigated only by exact pins, lockfile, `npm ci`, a frozen dependency snapshot and hash of the native binary. Not eliminated.
- Flaws in our own composition (hybrid layer, QR scheme, inner message format, deletion logic): no independent review yet. A paid audit is required before any security claim.
- Real-user concerns that need a product, not a test client: account recovery, multiple devices, abuse handling, a certificate service, legal questions (AGPL-3.0 and the lawyer's answer are still open).

## Limits of "Delete chat" (honest)
- The remote part is a REQUEST. A modified client, or one that is switched off, ignores it; the other person's app may also be offline (the request then waits in the relay queue, up to 3 h, and is applied on arrival, in order after any message that was queued before it).
- It cannot erase screenshots, photos of the screen, recordings, or anything copied out of the app.
- The page (browser) cannot be zero-filled: JavaScript strings that were shown are only dropped for the garbage collector.
- The other person's app learns that you deleted the chat and when (one small control message); the relay sees one more opaque blob of the usual size class.
- The sender cannot pull back its own messages that are still queued at the relay: the relay protocol has no such operation, and adding one was judged unsafe for this phase (see PHASE1_RESULTS addendum).

## Assumptions
- The two people verify the QR/safety numbers in person (or through another channel the attacker cannot alter).
- The test trust root key file is kept private to this PC.
- The Node and Python runtimes and the operating system are not compromised.
