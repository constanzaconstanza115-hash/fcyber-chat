# Audit round 19 (2026-12-28): what is left on the phone outside the app

Read: AndroidManifest (backup, exported components, FileProvider), data_extraction_rules,
every `Log.*` call, WebRtcLogs, the notifications, the clipboard and keyboard handling, and all
temp files in the cache directory.

## Fixed (not published)

- A photo taken with the camera and then cancelled (or a failed shot) left its `camera-*.jpg`,
  possibly partly written, in the app's cache until the next app start. It is now deleted at once.
  The app builds and its unit tests pass.

## Checked, fine

- Backups: `allowBackup=false`, and both the cloud backup and device-to-device transfer exclude
  everything.
- Logs: only two debug-only log helpers (CallManager and TorManager, gated on `BuildConfig.DEBUG`).
  WebRTC's internal log is set to `LS_NONE`.
- Notifications: generic text only ("Tienes un mensaje nuevo", "Llamada grupal entrante"). No
  name and no content.
- Clipboard: the only thing copied is the invite link ("Copiar link"), marked sensitive so the
  preview shows dots and keyboards do not keep it (2026-12-27). Corrected in round 28: this line
  first said "never copies anything", because the search missed the `feature/qr` module.
- Keyboard: `IME_FLAG_NO_PERSONALIZED_LEARNING` everywhere (the keyboard does not learn or sync).
- Screen: `FLAG_SECURE` and hidden overlays (round 14).
- Exported components: only the launcher and the invite links. The FileProvider is not exported
  and gives access one file at a time.
- Temp files (camera, video recording, voice, playback, shared document, update): deleted after
  use and swept on every start. The shared document is also deleted after 5 minutes (round 13).

## Not under the app's control

Some camera apps also save their own copy of a photo or video to the gallery even when told to
write it somewhere else. The app cannot prevent this. A user who needs no copy at all should check
their camera app's settings.
