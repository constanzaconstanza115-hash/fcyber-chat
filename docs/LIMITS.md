# FCyber Chat - Limits of Phase 1 (read this before trusting anything)

Phase 1 is a local test client for two people. It is labelled `TEST CLIENT - NOT FOR REAL SECRETS` in the UI and that label is meant literally. No independent security review of any part of this project exists.

## What the cryptography is
- Message encryption and sessions: libsignal 0.106.1 (Signal's own library, AGPL-3.0), PQXDH with ML-KEM-1024, double ratchet, sealed sender. Pinned to one exact version and checked by hash.
- Hybrid post-quantum signatures on identity bundles (ML-DSA-65 next to libsignal's classical signature): OUR OWN composition around libsignal, using the library @noble/post-quantum, pending independent audit. It was checked against the official NIST test vectors and against OpenSSL, but a correct primitive does not make our composition correct.
- The test trust root for sealed sender is a plain key file in `.profiles/_trust`. Anyone who can read that file can mint sender certificates.

## What is NOT post-quantum
- The libsignal session itself still authenticates with the classical identity key. The ML-DSA-65 signature is checked by our code before a bundle is used; libsignal does not know about it and it is not bound into the libsignal handshake.
- Sealed-sender certificates are classical only.
- So: confidentiality of message content uses a hybrid post-quantum key exchange; authentication inside a running session does not. Do not describe the whole system as quantum-safe.

## Identity and keys
- Everything is memory only. Restarting a client creates a new identity; the QR exchange must be redone. Nothing is written to disk, including messages, sessions and keys.
- One-time prekeys (Phase 2): every user keeps a pool of 20 one-time EC and 20 one-time ML-KEM-1024 prekeys and a last-resort ML-KEM key. A contact gets its own set on the first message; the QR and the public relay bundle contain no one-time key. Limits: someone who holds the in-person QR secret can still take a few sets (stranger budget: 1 per identity per day, 5 per hour in total, never below a reserve of 5); the last-resort key is shared by everyone who used it, so those sessions have less forward-secrecy margin until the ratchet advances. See docs/PHASE2_RESULTS.md.
- A bundle is valid for 24 hours; a client left running longer cannot add new contacts or start sessions with a stale contact bundle (it fails with `hybrid_verify_failed:expired`). The sender-certificate validity is also 24 hours.
- The QR carries a hash of the signed STATIC bundle (identity, signed prekey, last-resort key), so a QR is only valid for the static bundle that was current when it was shown (it is re-signed every 12 h and replaced at each rotation); show a fresh QR when scanning. This is intended (in-person exchange).

## Deletion
- Plaintext is kept as byte arrays in the Node process and zero-filled on deletion or expiry. Tests prove this for our own arrays, for the relay state, for files in the temp folder and in `.profiles`, and for a V8 heap snapshot.
- NOT covered: libsignal native memory (outside V8), the operating system's swap/hibernation files, copies made by the browser, the DOM and JavaScript strings (they cannot be zeroized), screenshots and screen recorders (cannot be blocked on desktop), and the clipboard (QR text only; message text is never copied by the app).
- The browser receives the text of an opened message once, as a JSON string over the local socket, and the page removes it from the DOM when told to. The page never learns when. A memory dump of the browser could find the text for some time.
- Unopened messages expire 3 hours after the relay first queued them (the relay reports the age; clients subtract it). Clock changes on the PC can move this.

## The relay
- Memory only, no database, no files, no logs, never reads the peer address, binds 127.0.0.1. Tested: 50 sends leave no output and no files.
- While running, the relay sees: inbox ids (SHA-256 of a secret, not a user id), sealed-sender blobs (it cannot tell who sent them), their sizes and times of arrival, public bundles (these contain the user's uuid and public keys by design) and, at the network level, the connecting IP address. The IP address is not logged by our code but a hosting provider or the operating system can see it. In Phase 1 the relay only runs on this PC.
- A relay operator who wanted to could withhold, delay or drop messages, or serve a stale bundle (stale bundles are rejected by their expiry and by the QR hash).
- The 3 failed `get_bundle` per minute limit is per connection, not per address (the relay does not look at addresses), so it slows guessing but cannot stop a determined attacker. Inbox ids are 256-bit hashes, so guessing is not realistic.
- `--dump-state-on-exit` is a test-only switch that the relay refuses unless `CHAT_TEST_MODE=1`.

## Not built yet (by design)
Groups, a general chat, company codes, admin approval, push notifications, attachments, persistent encrypted storage, a certificate service, rate limits per account, read receipts (the `opened` kind is defined in the plan but not sent), a browser-only version (libsignal has no browser build; E2 was not run), Android.

## Environment
- Node v24.15.0 is below the 24.18.1 that `@signalapp/types` declares; npm warns, everything works, upgrading Node is advisable.
- The Python relay uses websockets 15.0.1, which was already installed on this PC (not installed by us).
