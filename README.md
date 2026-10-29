# FCyber Chat (secure company chat, test client)

End-to-end encrypted chat for companies. Aliases only (no phone numbers), a company code with an admin who approves members, messages that disappear after being read, and a "Delete chat" button that erases a whole conversation at once on this device and asks the other person's app to do the same (a request, not a guarantee).

Status: Phase 1 (local two-person test client) and Phase 2 key-bundle hardening built and tested; see docs/PHASE1_RESULTS.md and docs/PHASE2_RESULTS.md. It is a TEST CLIENT, NOT FOR REAL SECRETS. Design: hybrid post-quantum key exchange (ML-KEM-1024) and hybrid post-quantum signatures on identity bundles (ML-DSA-65, own layer, pending independent audit), on top of libsignal.

## Features
- End-to-end encrypted messages (libsignal: PQXDH with ML-KEM-1024, double ratchet, sealed sender), aliases only
- Hybrid post-quantum signatures (ML-DSA-65, own layer) on identity bundles, with issue time and expiry, pinned identities and safety numbers
- Messages that disappear after being read (30 s) or after 3 h unopened; "Delete chat" button (local wipe plus a request to the other side)
- Phase 2: pools of 20 one-time EC prekeys and 20 one-time ML-KEM prekeys per user (configurable), issued one set per contact, never twice
- Phase 2: last-resort ML-KEM key used only when the pool is empty, signed prekey and last-resort key rotated on a schedule (default 7 days), automatic refill below 5
- Phase 2: the QR carries identity data and a request secret but no one-time key; per-contact limit, rate limit and a stranger budget stop pool draining
- Memory-only client and relay (no files, no logs); local web UI in English and Spanish

## Run
```
cd C:\Chat
npm ci
npm test                 (typecheck, all tests, relay tests, scans, pin and advisory checks)
node scripts/demo.mjs    (relay + two clients; prints two local URLs)
```
Manual browser checklist: docs/PHASE1_MANUAL_TESTS.md. Limits and threat model: docs/LIMITS.md, docs/THREAT_MODEL_PHASE1.md (includes the Phase 2 section).

## Layout
- packages/protocol: the only code that imports libsignal; hybrid signature layer, stores, sessions, sealed sender
- packages/client: local Node client (relay connection, disappearing rules, QR, UI server)
- packages/ui: static page (English first, ES/EN switch)
- packages/tools: test trust root for sealed sender
- relay: memory-only Python relay (no logs)
- scripts: tests and security tooling; spike: Phase 0 experiments (throwaway)

## Rules for this folder
- Lives outside OneDrive and outside the femscanner repo on purpose.
- No secrets in the code, ever. Keys and passwords go in configuration that is not committed. Commit by explicit path only. See docs/RULES_BUILDER.md.
- Never claim "unbreakable", "more secure than Signal" or "audited" without an independent audit.
