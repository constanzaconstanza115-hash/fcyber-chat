# Audit round 14 (2026-12-28): what can leak from the screen

Read: `MainActivity` and `CallActivity` window setup, `NoKeyboardLearning`, the Compose dialogs,
the notifications in `ChatForegroundService`, `AndroidManifest.xml`.

## Checked, fine

- Screenshots, screen recording and the recent-apps thumbnail: `FLAG_SECURE` on the main window
  and on the call screen, set before any content. Compose dialogs and popups inherit it (no
  `securePolicy` override anywhere; no non-Compose dialogs).
- Keyboard: every text field asks for incognito (`IME_FLAG_NO_PERSONALIZED_LEARNING`) through
  `NoKeyboardLearning` around the whole UI, so Gboard and Samsung Keyboard do not learn or sync
  what is typed.
- Lock screen: notifications say only "you have a new message" or "incoming group call"; the
  chat list never shows over the lock screen (only the call screen does).
- Toasts: two, both fixed text with no message content.

## Fixed (not published)

Apps allowed to "draw over other apps" could lay a window over the chat or the call screen. They
cannot read the chat, but they can cover it with a fake layer, or leave a button exposed under
misleading text so the user taps something they did not mean to (decline/answer, block, the scan
button for a new key). Now both windows call `setHideOverlayWindows(true)` (permission
`HIDE_OVERLAY_WINDOWS`, normal, granted at install): Android hides those overlays while the chat or
a call is on screen. System and accessibility windows are not affected.

Side effect: screen-filter or "chat head" apps disappear while FCyber Chat is in front.
