# Phase A manual tests (PRODUCTION_PLAN.md A10)

For the three scenarios that need a real device and can't be scripted from a PC. Run against
the staging deployment: `wss://chat-server-production-6dc5.up.railway.app`. Each scenario needs
to pass TWICE IN A ROW (the plan's own exit bar) before being marked done.

**Prerequisite not yet built:** `:app`'s `MainActivity` needs to actually use
`ChatStorage`/`RelayClient`/the QR screens together, pointed at the staging URL above, instead of
the in-memory placeholder state from A9. None of the scenarios below are runnable until that
wiring exists.

## Scenario 1: Android <-> Android

1. Install the app on two devices (or one real device + one emulator).
2. Device A shows its QR (My QR); device B scans it (Scan QR).
3. Both devices show the safety-number screen -- confirm the classical AND hybrid numbers are
   character-for-character identical on both screens.
4. Send 3 messages from A to B, 3 from B to A. Confirm each arrives, in order, with no visible
   countdown anywhere.
5. Open one received message, wait 30s (or 20s if that profile's TTL is set that way) -- confirm
   it becomes a "Gone" placeholder, not literally invisible/crashed.
6. On a build with a fake/advanceable clock, leave one message unopened past the 3h mark --
   confirm it becomes "Expired unread (3h)" without ever being opened.
7. On device A, use "Delete chat" -- confirm A's history is gone and B eventually sees the
   "chat deleted by the other person" marker.
8. Record pass/fail, date, and both devices' app version.

## Scenario 4: airplane mode

1. With an existing conversation between two devices, put the RECEIVING device in airplane mode.
2. From the other device, send 3 messages, spaced a few seconds apart, over about 10 minutes.
3. Take the receiving device out of airplane mode.
4. Confirm all 3 messages arrive, in the original send order, none silently dropped.
5. Record pass/fail, date, how long airplane mode was actually left on.

## Scenario 5: screenshot / recent-apps blocking

1. On any screen of the app, attempt a screenshot (hardware button combo or the OS screenshot
   gesture). Confirm the OS either refuses or the resulting image is blank/black.
2. Open the OS recent-apps / app-switcher view while the app is open. Confirm the app's preview
   thumbnail is blank, not a snapshot of real screen content.
3. Record pass/fail, device model, and Android version (FLAG_SECURE behavior has some OEM
   variance worth noting if it fails).

## Recording results

Append each run's outcome to `docs/PHASE_A_RESULTS.md` (date, device(s), app build, pass/fail,
anything unexpected) rather than only here -- that file is the one place meant to hold the
full A10 record across both the automated and manual halves.
