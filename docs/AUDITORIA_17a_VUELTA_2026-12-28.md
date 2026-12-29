# Audit round 17 (2026-12-28): the app's own cryptography

Read: `SealedEnvelope.kt`, `KeyxCrypto.kt`, `HybridSign.kt`, `ManifestVerify.kt`, `MlDsa65.kt`,
`Rotation.kt`, `GroupRoster.kt` with `GroupWire.rosterSignedBytes`, `BundleWire.bundleSignedBytes`,
`CallMediaCrypto.kt`, every `calculateSignature` call, and the static bundle's key rotation in
`ChatSession`.

No findings. Nothing changed.

## What was checked

- Post-quantum envelope (ML-KEM-1024 + HKDF-SHA256 + AES-256-GCM):
  - a fresh KEM secret and a random 12-byte nonce per message; the header is both the HKDF info
    and the AAD;
  - the version-2 origin proof (ML-DSA-65) is bound to that envelope's own KEM ciphertext and to
    both uuids, so only the recipient could reuse it;
  - the receiver drops an envelope whose inner sender differs from the sealed sender, and (strict
    mode, on) drops a contact's message that arrives without the envelope, so stripping it does
    not work.
- Signatures with the identity key: every format starts with its own length-prefixed label, and
  ML-DSA uses its own FIPS 204 context per purpose. One signature cannot be replayed as another,
  nor as libsignal's prekey signatures (which sign a 33-byte key starting with 0x05).
  - Labels: bundle, roster v1/v2, key request, inbox login, rotation, update manifest.
- Group roster: members sorted, duplicates refused, v1 and v2 under different labels (a v2 roster
  cannot be downgraded to v1 and keep its signature).
- Bundles: both signatures are always computed before deciding; validity window, clock skew,
  pinning and anti-rollback are checked.
- Update manifest: Ed25519 AND ML-DSA-65 over the exact file bytes.
- AES-256-GCM-SIV for control blobs: libsignal's implementation, not our own.
- Call media key: HKDF-SHA256 over both random shares, with the call id as salt; identical shares
  refused.
- Prekeys: the signed prekey and the last-resort ML-KEM key rotate weekly. The old ones are
  deleted after a grace period, with `secure_delete` on.

## Note for later

`Rotation.kt` (a statement signed by both the old and new keys) exists and is tested but unused. It
fits the planned "move to a new phone" feature (docs/PLAN_PASAR_A_TELEFONO_NUEVO.md).
