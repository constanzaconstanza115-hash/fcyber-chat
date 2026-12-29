# Audit rounds 26-28 (2026-12-28): download page, relay fuzzing, forensics

## Round 26: the download server (`distrib/server.mjs`, `add.html`)

Fixed (deployed only once the owner says yes):

- One request with a malformed escape (`GET /%E0%A4%A`) made `decodeURIComponent` throw inside
  the request handler. The whole Node process crashed (reproduced locally). Anyone could keep the
  download server down, and with it every app update.
- Now:
  - a bad escape or a NUL byte gets a 400;
  - the handler is wrapped so one bad request can never stop the server;
  - a file read error closes only that response.
- Tested locally:
  - normal files return 200 and the blocked region returns 451;
  - `/%E0%A4%A`, `/%` and `/a%00b` return 400;
  - `/../server.mjs`, `/..%2F..%2Fserver.mjs` and `/%2e%2e/package.json` return 404;
  - the server stayed up throughout.

Checked, fine:

- `add.html`: no scripts, forms, frames or external links. Its CSP allows only inline styles and
  data: images. The invite token travels in the URL fragment, which is never sent to the server.
- Security headers (HSTS, `default-src 'none'`, `X-Frame-Options`, `nosniff`, `no-referrer`) are
  sent on every response.

Note: `assetlinks.json` still lists two signing keys: the release key and this PC's debug key. The
debug key exists only on this PC, so it is harmless, but it could be removed.

## Round 27: garbage against the relay

New test `packages/server/test/fuzz.test.ts`:

- F1: 20,000 random, mutated or odd frames into `parseClientFrame`, plus a 100,000-deep JSON. It
  never throws.
- F2: a live relay gets:
  - 30 anonymous connections sending text, binary and mutated frames;
  - 10 real logins, some with a garbage sender certificate, each followed by garbage.

  No uncaught exception or rejection. Afterwards a fresh account logs in and gets a certificate.

No findings. Server suite: 240/240.

## Round 28: forensics on the emulator

Used a temporary x86_64 debug build (reverted afterwards), with a marked alias ("ZqForense7"). Ran
onboarding, then the QR screen (bundle published to the real relay over Tor), then the recent-apps
screen. With root on the emulator:

- App files: `chat.db` starts with random bytes (SQLCipher). Neither the marker (UTF-8 or
  UTF-16), the inbox id nor the identity key appear anywhere, raw or encoded.
  - Other files: `db_key.enc` (wrapped key), the Tor directory cache and guards, and `pq_flags.xml`
    (four feature flags only).
  - No `-wal` or `-journal` files.
- Logcat: no marker, link, inbox or onion address. The app's own lines are Tor progress (debug
  builds only).
- The whole `/data`, outside the app's folder: the marker is nowhere.
- Android's recent-apps screenshot of the app is blank (`FLAG_SECURE` works).

Limit: one emulator cannot exchange messages with itself, and the old TS test client cannot make
the post-quantum envelope the app requires. Message-level forensics (after a message is opened and
expires) still needs two phones.

Correction: the round 19 report said "the app never copies anything". The invite link is copied,
marked sensitive (2026-12-27). Report fixed.
