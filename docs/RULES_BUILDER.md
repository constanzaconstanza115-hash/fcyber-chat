# FCyber Chat - Builder rules

1. Never log, print, or put in an error message: keys, secrets, tokens, plaintext, aliases, inbox secrets, or session records. Errors carry codes, not data. (Checked by `scripts/static-checks.mjs`; a reviewed exception needs `// log-ok` on the line.)
2. Never commit secrets, profiles, heap snapshots, toolchains, or node_modules. Commit by explicit path, never `git add -A` / `git add .`. The repo-local pre-commit hook (`git config core.hooksPath scripts/hooks`) runs `scripts/secret-scan.mjs`.
3. Zeroize what the language allows: `Uint8Array.fill(0)` / `Buffer.fill(0)` on our own buffers after use; keep plaintext as bytes, not strings, in Node; call `wipe()` on stores at shutdown. Do not claim zeroization for JS strings, the DOM, or libsignal native memory.
4. No new dependency without adding it to `docs/PINS.md` (version, license, reason) and refreshing `docs/deps-snapshot.json` after review. Allowed licenses without asking: MIT, Apache-2.0, BSD, ISC, AGPL-3.0 (libsignal). Anything else: ask.
5. Use only libsignal for protocol crypto in Phase 1 (plus the ML-DSA-65 signature layer in `packages/protocol/src/hybrid.ts`, which is our own composition and has not been independently reviewed). No other hand-written crypto. Node `crypto` only for randomness and hashes.
6. Never use the forbidden marketing words (see README). Say: "hybrid post-quantum key exchange (ML-KEM-1024) and hybrid post-quantum signatures on identity bundles (ML-DSA-65), own layer, pending independent audit".
7. Every task ships with its test; a phase is done only when `npm test` is fully green.
8. No git remote, no push, no deploy, no network except the npm registry (and the approved NIST/RFC download, which is a separate script that is not part of `npm test`).
