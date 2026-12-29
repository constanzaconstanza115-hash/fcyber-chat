# Audit round 13 (2026-12-28): strangers, invitation links, temporary files

Read: `ChatSession.handleIntro` and `acceptRequest`, `MessageRequestStore`, the delivery loop,
`VoiceRecorder`, the media viewers in `ConversationScreen`, the cache clean-up in
`ChatForegroundService`, "open with" in `MainActivity`, and certificate issuing in
`packages/server/src/server.ts`.

## Checked, fine

- Invitation link:
  - The pass lives in the URL fragment, so it never reaches a server.
  - It is single use and expires.
  - Deliveries are handled one at a time, so two people cannot use the same pass at once.
  - The stranger's intro is end-to-end sealed, so the relay cannot read or reuse the pass.
- Message requests: one row per sender, name and time only, never content; at most 20, for 7 days.
- Sender certificates: the relay issues one only for the uuid and key the connection
  authenticated with.
- Temporary plaintext files: camera photos, voice recording and playback, recorded video, video
  playback and the update APK are deleted when done and again on every start of the service.

## Fixed (not published)

A document opened "with another app" is written to the cache as `share-<name>`. That copy was
deleted only when the viewer in the chat was closed, or when the service restarted. If the user
went straight to the other app and never came back, a disappearing document stayed on disk in
plaintext, possibly for days. Now it is also deleted after 5 minutes, the same backstop the
opened message has in memory (`MainActivity`, "open with").

Known limit: if the same document is reopened within those 5 minutes, the earlier timer can remove
the new copy while the other app still uses it; reopening it again works.
