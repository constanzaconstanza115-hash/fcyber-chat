# FCyber Chat - Threat model (current: Android app v96, server on Tor)

Status: written 2026-12-11 against the code in this repository. It replaces `THREAT_MODEL_PHASE1.md`, which described a two-person desktop test client and is kept only as history.

**No independent security review of any part of this project exists yet.** Read `LIMITS.md` together with this file; where they differ, `LIMITS.md` is the shorter, authoritative list of what is and is not claimed.

## System in one paragraph
Android phones talk to one relay that we operate. The relay is a Node process (`packages/server`) that keeps everything in memory (no database, no files, no logs). The phones reach it only through a Tor onion service. Messages are end-to-end encrypted with libsignal (PQXDH with ML-KEM-1024, double ratchet with SPQR) and sent with sealed sender. Voice and video calls use WebRTC through our own TURN relay (coturn, no logs, VPS in Finland), with an extra per-call media key derived from the post-quantum channel. Updates are announced in a manifest signed with Ed25519 and ML-DSA-65.

## Who we defend against, and how

| Adversary | What they can do | What stops or limits it |
|---|---|---|
| Someone who records network traffic today and has a quantum computer later | Read recorded content | Content keys come from a hybrid exchange (X25519 + ML-KEM-1024). The built hybrid TLS 1.3 link inside Tor (X25519MLKEM768, `pq_tunnel`) is built and tested but deliberately switched off to gain sending speed (it roughly doubled send time). Tor's own layers are classical. |
| A network observer on the phone's side | See that the phone uses Tor | Tor hides the relay address and our server never sees the phone's IP. Tor itself can be blocked or fingerprinted. |
| The relay operator (us, or whoever takes the server) | Delay, drop or withhold messages; see inbox ids, blob sizes and arrival times; learn the uuid and public key of each connected account; **mint sender certificates** because the relay holds the trust-root key | Cannot read content (end-to-end keys never reach it). Cannot tell who sent a sealed message. Messages older than 1 hour are dropped. Minting certificates is a trust assumption of today's design, not a defended property. |
| Someone who steals the server machine | Take the trust root, the onion identity and the relay TLS key | Does not give message content. Rotation procedure in `self-host/windows/ROTACION-LLAVES.md`. The disk is not encrypted today (no TPM); a new server with an encrypted volume is planned. |
| Someone who forges a contact's key (man in the middle) | Swap a bundle | In-person QR carries a hash of the signed bundle; the bundle needs a valid classical AND ML-DSA-65 signature; keys are pinned; safety numbers can be compared. |
| A future quantum forger | Impersonate a sender to a known contact | From v90, each message envelope carries an ML-DSA-65 proof of origin over the envelope only (never the message), checked against the sender's pinned post-quantum key. Strangers and non-contact group members are not covered. Strict mode (`pq_enforce`) is ON since 2026-12-11: envelope-less messages from known contacts are dropped (the owner is notified) and sending never falls back to a plain blob. |
| The other person | Keep, photograph or copy a message | Not preventable. Deletion 20 or 30 seconds after opening is a convenience. The envelope proof signs no message text, so nothing a person sent is provable to a third party. |
| Someone with the unlocked phone, malware or root | Read what is shown, keyboard copies, native memory | Out of scope. We block screenshots (FLAG_SECURE) and backups, keep messages in memory only, and store contacts in SQLCipher with a Keystore-wrapped key. |
| A person who tampers with an update | Push a fake APK | The manifest must verify with both signatures against pinned keys, the APK hash is checked, and Android only installs updates signed with our release key. |
| TURN operator or someone on the TURN server | See participants' IP addresses while a call lasts | The TURN relay keeps no log and no database, the VPS keeps no firewall or system logs on disk, but it sees IPs during the call. Calls are not routed through Tor, so the mobile carrier also sees call timing and the TURN address. Call media is end-to-end encrypted. |
| The update download server (Railway) | See who checks for updates | From v96 update checks and downloads go through Tor. |

## What an observer of the relay sees
Inbox ids (a hash of a secret), sealed blobs, their size and time, the uuid and public key of connected accounts, and the first byte that separates key-request control blobs from messages. See `WIRE_SPEC.md`.

## Not post-quantum
Authentication inside a libsignal session, sender-certificate signatures, Tor's layers and WebRTC's DTLS are classical. Do not call the whole system quantum-safe.

## Own composition that nobody has reviewed
Hybrid identity signature, the post-quantum envelope and its proof of origin, the key-request channel, the manifest scheme, the TLS-in-Tor layer (standard TLS 1.3, but our client and pinning code), and the deletion logic. Primitives were tested with official vectors where they exist; a correct primitive does not make a composition correct.

## Other known gaps
- A single home server today, with no backup and no encrypted disk (Windows 10 Home, still receiving security updates; page file cleared at shutdown). Migration to a managed machine is planned.
- Denial of service against the relay is limited by simple rate limits only.
- No reproducible builds; no independent audit; no iOS client.
- Dependencies (Tor client, Bouncy Castle, noble ML-DSA) are young or unreviewed. See `PINS.md` for how they are pinned.

## Assumptions
- Contacts verify each other's QR or safety number in person.
- The release signing key and the manifest signing key stay private. They live outside git and need an offline backup.
- The phone and its operating system are not compromised.
