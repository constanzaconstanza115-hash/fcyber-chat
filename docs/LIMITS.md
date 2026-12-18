# FCyber Chat - Limits (read this before trusting anything)

Status: Android app v96 (2026-12-17; privacy audit fixes of 2026-12-16 added below). This file replaces the Phase 1 version, which described only a two-person desktop test client and is no longer accurate. Everything below was checked against the code on 2026-12-11.

**No independent security review of any part of this project exists yet.** We are asking for one.

## What the cryptography is
- Message encryption and sessions: libsignal (Signal's own library, AGPL-3.0), PQXDH with ML-KEM-1024, double ratchet (with SPQR), sealed sender. Pinned to one exact version and checked by hash.
- Hybrid signatures on identity bundles and on group rosters: classical (Curve25519) AND ML-DSA-65 (FIPS 204), both must verify. This is OUR OWN composition around libsignal, not independently reviewed. The primitives were checked against official NIST test vectors; a correct primitive does not make our composition correct.
- Call media (voice and video) is end-to-end encrypted with a per-call key derived from the post-quantum 1:1 channel (see `CallMediaCrypto.kt`), on top of WebRTC's DTLS-SRTP, which is classical.

## What is NOT post-quantum
- Authentication inside a running libsignal session still uses the classical identity key. The ML-DSA-65 signature is checked by our code before a bundle is used; libsignal does not know about it.
- Sealed-sender certificates are classical only.
- Tor and WebRTC's DTLS are classical.
- So: confidentiality of message content uses a hybrid post-quantum key exchange; authentication inside a session and the transport do not. Do not describe the whole system as quantum-safe.

## What the server (relay) sees
- Memory only: no database, no files, no logs, our code never reads peer addresses (tests: `packages/server/test/no-logs.test.ts`). Undelivered messages are dropped after 1 hour.
- It sees: inbox ids (SHA-256 of a secret, not a user id), sealed-sender blobs (it cannot tell who sent them), their sizes and arrival times, and which inbox they are for. Key-request control blobs are encrypted with a key from the QR, but the relay can tell them apart from messages by their first byte.
- Public bundles (contain the user's uuid and public keys by design) are served by the relay. To obtain a sender certificate the client authenticates to the relay, so the relay learns the uuid and public identity key of each connected account.
- The relay holds the trust-root private key (`TRUST_ROOT_PRIV`) and issues sender certificates (24 h). Whoever controls the server can mint sender certificates. This is a trust assumption of the design today.
- A relay operator could withhold, delay or drop messages. Stale bundles are rejected by their expiry and the QR hash.
- Account binding (2026-12-17): the relay binds each uuid to the first identity key that uses it, in memory only. After a relay restart a phone proves its older binding with the sender certificate it already holds (valid 24 h), so someone who claims its uuid first cannot lock it out; a phone offline for more than 24 h across a restart has no such proof. At most 100,000 bindings are kept; the least recently used one (idle over a day) makes room.
- The update manifest is accepted only if it announces the app's own version or newer than any manifest already trusted, so an old signed manifest cannot be replayed to switch post-quantum settings off.
- Network level: the app connects through a Tor onion service we operate, so our server does not see client IP addresses (it only sees traffic coming from Tor).
- Calls go only through our own TURN relay (coturn, no logs, short-lived credentials, VPS in Finland). **The TURN relay sees the IP addresses of the participants while a call lasts** (the phones never see each other's IP). Per `self-host/turn/install-turn.sh` it writes no log (`log-file=/dev/null`), the system journal is RAM-only and there is no database, so nothing is kept after the call ends; the hosting provider's own network view is outside our control.
- Today the relay and Tor run on a home PC whose disk is NOT encrypted at rest. A real server is planned. An encrypted volume is planned, not done. The PC does receive Windows security updates; its page file is cleared at shutdown (since 2026-12-16).
- TURN VPS (2026-12-16): firewall logging off, rsyslog disabled, the system journal is RAM-only (max 1 day), old logs deleted.

## What the phone keeps
- Contacts, blocks, groups, message requests, settings and the outbox (sealed ciphertext only) are in a SQLCipher database whose key is wrapped by Android Keystore.
- Messages are held in memory only. They are deleted 20 or 30 seconds after being opened; unopened messages expire after 1 hour. Deleting a chat or leaving a group wipes its marks.
- Screenshots and screen recording are blocked (FLAG_SECURE); Android backups are disabled. A rooted phone, a camera pointed at the screen, or malware can still capture what is shown.
- NOT covered by our wiping: native memory of libsignal, the OS swap, copies made by other apps or the keyboard.
- Keyboard (v96): every text field asks the keyboard not to learn what is typed (IME_FLAG_NO_PERSONALIZED_LEARNING). Gboard honours it; other keyboards (for example Samsung's) may ignore it.
- Logs (v96): release builds write no call or Tor diagnostics to the Android log, and WebRTC's own log is silenced. Android itself still records app usage and notification history.
- Update checks and APK downloads (v96) go through Tor, so the download server does not see the phone's IP.
- The database key works only while the phone is unlocked: if the app restarts while the phone is locked, messages and calls wait until the next unlock. Calls that waited 1 minute or more do not ring.
- No Firebase, Google push or analytics SDK is used. The app only requests: internet, camera (QR), microphone (calls), foreground service.

## Features and their limits
- Delivery marks: "arrived" and "opened" ticks are sent to the sender (the other person learns when you opened a message).
- Groups: membership is a roster signed by the admin; every member can write to every member. Names are fixed when a member joins.
- Calls: 1:1 voice and video; group calls are VOICE ONLY, up to 8 people, full mesh through our TURN relay.
- Mandatory minimum app version and automatic update (fingerprint SHA-256 verified) are enforced by the relay.

## Post-quantum additions (enabled by the signed update manifest)
- Post-quantum envelope around sealed sender (ML-KEM-1024 + AES-256-GCM, `SealedEnvelope.kt`). Version 2 also carries an ML-DSA-65 proof of origin that signs the envelope only (header, KEM ciphertext, both uuids), never the message, so it authenticates the sender against a future quantum forger without making any text provable to a third party. Checked against the sender's pinned post-quantum key when we hold one (contacts); strangers and non-contact group members are accepted unverified. Receiving always works; sending is enabled when the manifest forces every phone to app v90+ (`min_version`). Hides who-writes-to-whom from a future quantum attacker who recorded traffic.
- Post-quantum relay transport (`PqTls.kt`, relay `createTlsWsServer`): standard TLS 1.3 with the hybrid X25519MLKEM768 group only, on a second onion port, key pinned in the app, inside Tor. Falls back to the plain port if unreachable. Built and tested on real phones, and switched OFF on purpose since 2026-12-11 (`"pq_tunnel": false` in the signed manifest) to gain sending speed: every anonymous request opens a new Tor connection, and the extra hybrid handshake roughly doubled the time to send a message. Reusing one connection would let the relay link a phone's sends to each other, so a faster version would use pre-opened single-use connections instead; not built.
- Update manifest signed with Ed25519 + ML-DSA-65 (both must verify; the app ignores an update announcement otherwise).
- Still classical after this: authentication inside a libsignal session, sender-certificate signatures, Tor's own layers, WebRTC DTLS (call content is protected by an extra post-quantum key).

The envelope is sent by apps at or above the manifest's `min_version` (90). Strict mode (`"pq_enforce"`: contacts must send verified envelopes and nothing falls back to a plain blob) is ON since 2026-12-11 and tested on two real phones: a message from a known contact that arrives without a verified envelope is dropped, and the owner gets a notification (at most one per 5 minutes, no name or content). The sender is not told, so a contact on an old app silently loses messages. Strangers and non-contact group members are not covered.

## Not built yet
Paid access and anonymous tokens, device-key registration and ban list, owner control panel, country blocking, a managed (non-home) server, encrypted disk on the server, group video calls, any independent audit, iOS.

## Known issues
- The Android app is signed with our own release key (not a debug key); the key fingerprint is pinned in our Digital Asset Links file.
- `docs/THREAT_MODEL.md` is the current threat model. `docs/THREAT_MODEL_PHASE1.md`, `docs/PHASE*_RESULTS.md` and `docs/PLAN_PHASE0_1.md` are historical records of earlier phases, marked as such at the top and kept as written.
