# Audit round 20 (2026-12-28): the self-update

Read: `UpdateCheck.kt`, `UpdateInstaller.kt`, `TorHttp.kt`, `PqTunnelGate.acceptManifest`,
`ManifestVerify.kt` (round 17), the manifest file and the receiver in the manifest.

## Fixed (not published)

- Update downloads had no size cap.
  - The signed manifest vouches only for the APK's hash, and that is checked after the download.
  - Whoever controlled the distribution server (or its hosting) could stream endless data: the
    APK download would fill the phone's storage, and a huge `version.json` or `.sig` (read into
    memory) would crash the app. That would repeat on every check, every 2 hours.
  - Now `version.json` and `.sig` stop at 64 KB (today 0.4 KB and 4.5 KB), and the APK stops at
    150 MB (today about 30 MB). The partial file is deleted.
  - New test `TorHttpCapTest` (2/2). The app builds and its unit tests pass.

## Checked, fine

- Fetched only over the built-in Tor, never directly.
- The manifest must carry both signatures (Ed25519 and ML-DSA-65) from the release key pinned in
  the app. Otherwise it is ignored.
- An older signed manifest replayed later is refused: never below the installed version or the
  newest manifest already seen.
- The APK URL must be https. A hash in the signed manifest is required, otherwise nothing is
  installed. The download hash must match.
- Android itself refuses an APK signed with a different key, and refuses a downgrade.
- The installer's result receiver is not exported, and its PendingIntent is explicit.

## Limit known by design

A distribution server that just stops serving new manifests can hold phones on the current version
("freeze"). The app cannot tell this from "no new version". Accepted: it cannot install anything bad,
and the published repository shows the real latest version.
