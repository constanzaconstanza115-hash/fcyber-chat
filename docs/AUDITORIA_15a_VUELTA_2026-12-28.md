# Audit round 15 (2026-12-28): network leaks

Question: does anything leave the phone outside Tor, apart from the call media that goes to our
own TURN server (documented)?

Read: every OkHttp/URL/socket use in `app`, `core` and `feature`; `TorHttp`, `UpdateCheck`,
`UpdateInstaller`, `RelayClient`, the relay client set-up in `ChatSession`, the ICE server set-up in
`ChatForegroundService`, `turn` in `packages/server`.

## Checked, fine

- Relay (logged-in and anonymous per-send connections, plain and PQ ports): only through embedded
  Tor to the .onion. If Tor could not be created, every relay client refuses all name lookups (fail
  closed: not even the system DNS lookup of the .onion name).
- Update check, signature and APK download: through Tor (`TorHttp`), https only, signed manifest,
  pinned hash.
- No WebView, no custom tabs, no link previews, no analytics or crash reporting, no other HTTP use.
- Calls: `IceTransportsType.RELAY`; the TURN URLs are IP addresses, so no DNS lookup.

## Fixed (not published): the relay chose which TURN server phones connect to

The TURN addresses come from the relay (`turn` frame). Phones reach the relay only through Tor, so
the relay never learns anyone's IP. But a phone connects to the TURN server directly during a call,
and the app accepted any `turn:`/`turns:` URL the relay sent. So whoever controlled the relay
could hand out the address of their own TURN server and collect the real IP of everyone who made
or answered a call. That would undo the reason for running the relay behind Tor.

Fix: `TurnPin.kt`. Only URLs whose host matches the pinned host are kept; anything else is
dropped, so calls fail closed instead of going to an unknown server. The host is pinned as a
SHA-256, so this public repository does not list the address. This only keeps it out of plain
sight: an IPv4 hash can be found by trying all addresses, and every phone on a call sees the IP
anyway. Tests: `TurnPinTest` (3).

Moving TURN to a new address now needs an app update that adds the new hash first.
