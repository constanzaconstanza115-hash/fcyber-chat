> **HISTORICAL (2026-12-11):** this file records an earlier phase (a desktop test client with a Python relay, before Tor, the Android app and the post-quantum envelope). It is kept as written and is NOT the current state. See `THREAT_MODEL.md` and `LIMITS.md`.

# FCyber Chat - Threat model, Phase 1 (short and honest)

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

## Phase 2 additions: key bundles and one-time prekeys
Design in short: the QR and the bundle on the relay are the STATIC bundle (identity keys, signed prekey, last-resort ML-KEM key; no one-time key). A contact who scanned the QR asks the owner, over the relay, for its own bundle; the owner takes one one-time EC key and one one-time ML-KEM key out of its pool, signs a short-lived (1 h) hybrid bundle and sends it back. The request and the answer are encrypted with a key derived from a random 32-byte secret that is inside the QR (AES-256-GCM-SIV from libsignal; our own composition, not reviewed), so the relay sees opaque blobs. If the owner is offline, denies, or does not answer within 4 s, the sender uses the static bundle (last-resort key).

| Threat | Protection | Evidence |
|---|---|---|
| A stranger who reads the relay bundle (or sees the QR text without the secret) burns the one-time prekeys | The public bundle contains no one-time key; a first message built on it uses the last-resort key and consumes nothing from the pool | Q2, K4 |
| Two contacts receiving the same one-time keys | The pool hands out each key once (`issue()` removes it from the unissued list); a key is deleted from the store when the first message uses it | K2, K3, Q3 |
| One contact, or many made-up identities holding the QR secret, draining the pool | Per contact: 3 bundles per 24 h and one per 2 s. Strangers: 1 per identity per 24 h, 5 per hour in total, and never below a reserve of 5 EC keys. Beyond the limits the asker gets the static bundle | K12-K15, Q4, Q5 |
| Forged or replayed key requests, junk to the key channel | AEAD under the QR secret, requests signed by the asker's identity key and bound to the owner, 60 s freshness window, request ids remembered; failures are dropped without spending a key | K16, K17, Q6, Q7 |
| Replay of a first message (consumed one-time keys, or the last-resort key) | Consumed keys no longer exist; for the last-resort key the store refuses a second use of the same (key, signed prekey, base key) | K5, K6, Q6 |
| A signed prekey or last-resort key staying in use forever | Both are rotated (default every 7 days); the old ones are deleted after a 2 day grace period; the hybrid bundle is re-signed with a new iat/exp when half of its validity is gone and at each rotation | K9, K10, Q10 |
| Stale or rolled-back bundles | Unchanged hybrid rules (expiry, 7 day maximum lifetime, rollback check against the newest static bundle seen) | K10 |

Residual risks of the Phase 2 design (honest):
- A person who holds the QR secret and is NOT a contact can still take up to 5 sets per hour and 1 per identity per day; the reserve keeps the last 5 for contacts, and everything after that falls back to the last-resort key. The secret is a bearer secret: anyone who photographs the QR has it. Show the QR only in person.
- Sessions that start from the last-resort key (pool empty, owner offline, request denied or dropped by the relay) lack the one-time-key margin: the first messages depend on the signed prekey and the last-resort ML-KEM key until the ratchet moves on. The relay can force this fallback by dropping the request. It is not a loss of the ML-KEM part.
- If the owner is offline the first send waits for the timeout (4 s) before it falls back.
- The relay still sees who is asked, at the level of inbox ids and blob sizes (request about 0.3 KB, answer about 10 KB), but not identities.
- The pool, the policy and the key-request channel are our own code and composition; no independent review exists. Memory only: a restart loses the pool and the identity (as in Phase 1).
- A stranger who sends a first message built on the public static bundle still makes the receiver create a libsignal session record before the message is dropped as `unknown_sender`; the last-resort replay records also grow with such sessions. Only the relay rate limit bounds this; no cap is implemented.
