# Phase 1 manual tests (P1.17, M6 part 2: the browser)

These steps are manual because no browser automation was approved (G5 = NO). They check what the Node tests cannot: that the page itself keeps nothing.
Use a normal Chrome or Edge window. Mark each line PASS or FAIL and write the date. Results are NOT recorded yet: nobody has run this checklist.

## Setup
1. In PowerShell: `cd C:\Chat ; npm ci ; node scripts/demo.mjs`
2. Two lines are printed: `alice: open http://127.0.0.1:7101/#t=...` and `bob: open http://127.0.0.1:7102/#t=...`. Open each in its own browser window (copy the whole line including the `#t=` part).
3. The red bar `TEST CLIENT - NOT FOR REAL SECRETS` must be visible in both windows.
4. In Alice's window: tab QR, press Copy. In Bob's window: tab QR, paste into "Add a contact", press Add. Do the same in the other direction. Both lists now show the other person (tab Chats).
5. Tab Safety: choose the contact. The two long numbers must be identical in both windows. (Real use: compare them in person.)

## Test A: opening, then deletion at 30 seconds
1. Alice types a unique marker, for example `zzmarker-4812-qwerty`, and sends it.
2. Bob's chat list shows `New message - tap to open` (NOT the text). Open the conversation: the bubble says `New message - tap to open` and `Expires in 3 h if not opened`. The marker is not visible anywhere.
3. Bob taps the bubble: the marker appears. Start a stopwatch.
4. There must be NO countdown, timer or progress bar anywhere. (PASS/FAIL)
5. After about 30 seconds the bubble disappears and the line `1 message disappeared after being read` appears. (PASS/FAIL)
6. Alice's own copy of the message also disappears about 30 seconds after she sent it. (PASS/FAIL)
7. Send three messages quickly, open all three, wait: they merge into one line `3 messages disappeared after being read`. (PASS/FAIL)

## Test B: nothing left in the browser (Bob's window, after step A5)
1. Press F12, tab Elements, press Ctrl+F and search for the marker. Expected: 0 results. (PASS/FAIL)
2. Tab Application: Local storage, Session storage, IndexedDB, Cookies, Cache storage, Service workers for `127.0.0.1:7102`: all empty. (PASS/FAIL)
3. Tab Network: filter WS, click the socket, tab Messages: the marker must not be present in any later message after deletion (it is present only in the single message that delivered it to the page while it was open). Note what you see. (PASS/FAIL)
4. Reload the page (F5) with the original `#t=` URL: the contacts are still listed (they live in the Node process, not in the page), but no old message text is shown. (PASS/FAIL)

## Test C: 3 hour expiry (optional, long)
1. Alice sends a message; Bob does NOT open it.
2. After 3 hours Bob's list shows `Expired unread (3 h)`. (PASS/FAIL)
   Shortcut for a developer: this rule is covered by the automated test with a fake clock; this manual step only confirms the wording.

## Test D: language
1. Press `ES`: every label changes to Spanish, the red bar stays in English, the notice reads `Los mensajes se borran poco despues de leerse.` Press `EN` to return. (PASS/FAIL)

## Test E: refusals
1. Open `http://127.0.0.1:7101/` WITHOUT the `#t=` part: the page loads but shows nothing and the socket is closed (no data). (PASS/FAIL)
2. Paste a damaged QR text: a clear message appears, no contact is added. (PASS/FAIL)

## Known limits of these tests
Text that was displayed lived in JavaScript strings and in the page DOM. We remove the node and drop references, but a memory dump of the browser, a screenshot, or a screen recorder could still capture it. Windows may also keep pixels in the video memory for a while. This is why Phase 1 is a test client.

## Results, run 2026-10-28 (Chrome, driven by Claude through the page DOM; screens not judged visually beyond one screenshot)
- Setup 1-5: PASS (red bar visible; QR exchange both ways; classical and hybrid safety numbers identical in both windows).
- Test A: PASS for 2-7 as far as checked: marker absent from Bob's page until opened; bubble showed the "tap to open / expires in 3 h" texts; marker visible only after the tap; disappeared 30 s after opening (polled every 2 s: present until 28 s, gone at 30 s); no timer/progress element in the DOM. Alice's own copy was gone when checked (exact 30 s not timed). The 3-message merge line was NOT tested.
- Test B: PASS for 1, 2, 4 (nothing in the DOM; localStorage, sessionStorage, IndexedDB, Cache storage, service workers and cookies all empty). B3 (WebSocket frame inspection in DevTools) NOT done.
- Test C (3 h expiry): NOT run.
- Test D: PASS after fix. BUG FOUND: the page showed raw keys (tap_open, preview_new, no_contacts...) and the ES/EN button did nothing, because the Content-Security-Policy had `connect-src ws://...` only, which blocked fetch() of /i18n/*.json. Fixed by adding 'self' to connect-src (packages/client/src/ui-server.ts and its test). The automated tests could not see it (no browser).
- Test E: PASS (no token: no alias and no contacts shown; damaged QR text: "That QR text is not valid." and no contact added).
- Observations: Spanish strings have no accents (by design so far); reloading with the same #t= URL needs a real reload (hash-only change does not reload the page).
