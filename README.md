# Secure company chat (working name: not decided yet)

End-to-end encrypted chat for companies. Aliases only (no phone numbers), a company code with an admin who approves members, messages that disappear after being read, and a "Delete chat" button that erases a whole conversation at once on this device and asks the other person's app to do the same (a request, not a guarantee).

Status: Phase 1 (local two-person test client) built and tested; see docs/PHASE1_RESULTS.md. It is a TEST CLIENT, NOT FOR REAL SECRETS. Design: hybrid post-quantum key exchange (ML-KEM-1024) and hybrid post-quantum signatures on identity bundles (ML-DSA-65, own layer, pending independent audit), on top of libsignal.

## Run
```
cd C:\Chat
npm ci
npm test                 (typecheck, all tests, relay tests, scans, pin and advisory checks)
node scripts/demo.mjs    (relay + two clients; prints two local URLs)
```
Manual browser checklist: docs/PHASE1_MANUAL_TESTS.md. Limits and threat model: docs/LIMITS.md, docs/THREAT_MODEL_PHASE1.md.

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
