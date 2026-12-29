# Audit round 23 (2026-12-28): messages that delete themselves

Read: `Disappear.kt` (add, open, openVoice, finishVoice, remove, view, preview, wipe), and in
`ChatSession` openMessage / openMediaMessage / openVoiceMessage, restoreUnopened, the 60-second
sweep, and the round-18 cap path.

No findings. Nothing changed.

## What was checked

- An unopened message's content is never handed to the screen. The list, the preview and the
  unread count only say "new". The text is returned once, when the user taps it.
- Opening a message deletes its database row at once. From then on it lives only in memory until
  its timer runs out (voice notes: when playback ends, with a backstop).
- On removal the bytes are zero-filled and the entry is replaced by "deleted" or "expired".
  Repeated markers are merged, so the list does not grow without end.
- Unopened rows older than 1 hour are deleted at start-up and every 60 seconds while running.
- The round-18 cap path ("too much waiting") shows the message as expired and zero-fills its bytes
  at once.
- Read receipts ("seen") are sent only in 1:1 chats, never in groups.

## Known limit (by design)

The decoded text and photos become Kotlin `String` and `Bitmap` objects on screen. The JVM cannot
zero those: they stay in the app's memory until the garbage collector reuses it. Messages vanish
from the screen and the database on time; a memory dump of the running app taken in that window
could still find them.
