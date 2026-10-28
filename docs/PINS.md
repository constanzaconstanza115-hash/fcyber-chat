# PINS (Phase 0, 2026-10-28)

Rule: exact versions only (`save-exact=true`, `ignore-scripts=true` in each spike `.npmrc`), lockfiles committed, install with `npm ci`.

| Package | Version | License | Reason | Where |
|---|---|---|---|---|
| @signalapp/libsignal-client | 0.106.1 | AGPL-3.0-only | Signal protocol (PQXDH, ML-KEM-1024, sealed sender) | spike/libsignal_node |
| @noble/post-quantum | 0.7.1 | MIT | ML-DSA-65 signatures (E4), ML-KEM test (E3b). No independent security review yet (stated in its own README) | spike/libsignal_node, spike/browser_alt/noble_pq |
| @noble/ciphers, @noble/curves, @noble/hashes | 2.4.0 | MIT | dependencies of @noble/post-quantum | transitive |
| @matrix-org/matrix-sdk-crypto-wasm | 18.9.0 | Apache-2.0 | E3a only (classical Olm in browser/WASM); not for use in the product | spike/browser_alt/matrix_crypto |

libsignal transitive deps (from lockfile): @signalapp/types 0.3.0, node-gyp-build 4.8.4, type-fest 5.10.0, buffer, base64-js, ieee754, semver 7.7.4, tagged-tag, uuid 13.0.0, zod 4.3.6 (see ALERTS.txt: advisories on uuid and zod).

## Native binary checksums (SHA-256), libsignal-client 0.106.1, recorded 2026-10-28

Tarball integrity (package-lock): sha512-RHbZPGOxky4z0Bh4dtK+G9lgQTY3rnWxeCk8cav061ajpfImupFyM44vm17Pn8R/BCZpFMTb2fVBuu1aEXjrKg==

| Prebuild | SHA-256 |
|---|---|
| win32-x64 (the one used on this PC) | a45321b2983194d0e2436dd503aa886e44894bc0c780fc23416a82a5b3350d17 |
| win32-arm64 | e1b4c2ea34d1b2696d2df4f958db02ca3f460668926f7d51c863732ccecdf2f6 |
| linux-x64 | b25060927607718f32cd99faf017e6f9fe2fbb63794de744a6d7d9d134cd7247 |

Path: `node_modules/@signalapp/libsignal-client/prebuilds/win32-x64/@signalapp+libsignal-client.node`.
The hash was identical after a fresh `npm install` and after `npm ci` (reproducible install). Note: this proves the file did not change between installs; it does NOT prove the binary matches Signal's source (no reproducible-build check was done).

Other runtime facts: Node v24.15.0, npm 11.12.1, OpenSSL 3.5.5 (inside Node; used as independent cross-check for ML-DSA/ML-KEM).
