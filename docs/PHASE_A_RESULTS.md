# Phase A results (PRODUCTION_PLAN.md A10)

Status: **partially done**. Scenarios that can run from this machine against the real deployed
server (2, 3) were automated and passed twice in a row. Scenarios that need a real Android
phone/device interaction (1, 4, 5) are **not yet run** -- see `docs/PHASE_A_MANUAL_TESTS.md` for
the checklist to use when a real device is available. Scenario 6 (server-side opaque state) is
covered for our own code by the existing automated test suite; the platform-level question the
task explicitly asks to "check and record" (whether Railway itself logs client IPs) was checked
and the honest answer is "inconclusive, not a clean no" -- see below.

## Versions and hashes (2026-11-08)

- Node: `v24.22.2` (matches `docs/PINS.md`'s existing pin).
- Docker base image: `node:24.22.2` (Debian-based, **not** `-alpine` -- see "Deployment design"
  below), digest `sha256:8fa96264f302f58bbb13aa7339c541547b56975766ce956c875da149452a3e40`.
- Built image config digest: `sha256:505d97050bc94c504a11ab77ec36e5f3fb58ee47ae86293ce5cc450e8d70b1a9`.
- Railway project `chat-server-staging` (`5c137a88-2382-44b2-86f9-9e2a07417c46`), service
  `chat-server` (`b703a7a7-341c-4f6f-a0e1-833d052097a3`), Postgres service `Postgres`.
- Public URL: `https://chat-server-production-6dc5.up.railway.app` (wss:// for the relay protocol).
- **Repo state note:** the working tree has substantial uncommitted work (all of `android/`, the
  new `packages/server/`, this doc's own prerequisites) on top of commit `193fded5` -- that hash
  does **not** reflect what was actually deployed and tested here. Flagged to the owner; not
  committed as part of this task since committing wasn't asked for.

## Deployment design (why it looks the way it does)

`packages/server/src/main.ts` is ported from `relay/relay.py` and has always bound `127.0.0.1`
only, by design, enforced by a static source scan (`no-logs.test.ts`: the file must contain
`127.0.0.1` and must **never** contain the literal text `0.0.0.0`, not even in a comment). A real
deployment still needs something listening on all interfaces, because Railway's edge only
reaches a container that does -- binding only loopback would make it unreachable. Rather than
weaken that invariant, A10 added a second, separate process:

- `packages/server/src/bridge.ts`: a plain TCP pass-through, binds `0.0.0.0:$PORT` (Railway's
  assigned port) and forwards raw bytes to `main.ts` on `127.0.0.1:$INTERNAL_PORT`. It never
  inspects, logs, or stores anything about a connection -- there is nothing in the file capable
  of doing so. Added to the same static scan's forbidden-pattern list, strengthening it rather
  than working around it.
- `packages/server/start.mjs`: the actual deployment entrypoint (`CMD` in the `Dockerfile`),
  spawns both `main.ts` (fixed internal port 8801) and `bridge.ts` (public `$PORT`, default 8800)
  as child processes.
- `main.ts` itself gained exactly one change: `DATABASE_URL`, if set, switches its store from
  `MemStore` (in-memory, what every local test still uses -- unchanged) to `PgStore` (already
  built in A7, never exercised locally since there's no local Postgres, exactly as A7 left it) --
  this is what makes scenario 3 (restart) actually mean something.
- Dockerfile is **not** Alpine: `@chat/protocol` (a regular, non-dev dependency of
  `@chat/server`) depends on `@signalapp/libsignal-client`, whose prebuilt native binary needs
  glibc and is loaded eagerly on import even though this server's own code never calls the
  hybrid-crypto functions that need it. Confirmed by a real local `docker run`: the Alpine image
  failed immediately with `ERR_DLOPEN_FAILED`; the Debian-based image starts clean. Verified
  locally (`docker build` + `docker run` + a real `ws` client through the published port) before
  ever pushing to Railway.
- `.dockerignore` keeps the build context to the ~460 KB `packages/` + lockfile/tsconfig --
  `android/` alone is ~3 GB of Gradle caches and would otherwise have to be uploaded on every
  build.

## What was actually run and verified

### Scenario 2 (Android <-> Node test client interop over WSS) -- subset run: Node <-> Node over the real deployment

Two freshly generated hybrid identities connect to the live `wss://chat-server-production-6dc5.up.railway.app`,
authenticate (challenge/signature handshake, protocol v2), one sends while the other is listening,
the `deliver` frame arrives with the exact body, and `ack` succeeds. Script:
`scripts/staging-smoke-test.mjs` (also usable for future re-runs, not a one-off).

**PASS, run twice** (once alone, once as part of the combined run below).

Not yet done: the Android half of this scenario (an actual phone/emulator talking to this same
URL through `:core:net`'s `RelayClient`) -- `:app` has no real network wiring yet (deliberately,
per A9's own notes: that wiring is A10's job, which is this task, but the Android-side wiring
itself wasn't part of what was asked to build before this result was written -- see "Not done"
below).

### Scenario 3 (server restart in the middle) -- PASS, run twice

`scripts/staging-smoke-test.mjs ... 3`: identity A sends a message to identity B while B is
offline (queued, not delivered); the real Railway deployment is restarted
(`railway redeploy -y --service chat-server`, not a local simulation); the script polls until the
service accepts connections again; identity B then connects, authenticates, and `listen`s --
the queued message is still there and is delivered with the exact original body. This is the
real proof the `PgStore` wiring above does something: an in-memory store would have lost it.

**PASS, run twice** (once alone, once as part of the combined run below).

### Scenario 6 (server-side: opaque-state dump has no marker/alias; process output empty)

- Our own code: already covered by the existing automated suite (`no-logs.test.ts`'s "static
  scan of the server source for forbidden patterns" and "the test-only dump flag is refused
  without CHAT_TEST_MODE" tests, both still passing, now also scanning `bridge.ts`).
- The real deployment's own log output: `railway logs --deployment` shows nothing beyond
  `Starting Container` -- consistent with "prints nothing, ever" (the silence itself is the
  expected, correct state for this design, not a sign something is broken).
- **Checked and recorded, as the task explicitly asked: whether Railway itself logs client
  IPs.** `railway logs --http` (platform-level, not our app) shows request timing and an opaque
  request ID, no IP, no path beyond the WS upgrade's `/`, no user-agent, in the default output.
  However, Railway's own documented filter syntax for these logs (`railway logs --help`) lists
  `@srcIp` and `@clientUa` as real, queryable fields on HTTP logs -- meaning the **platform**
  very likely retains the connecting IP at its edge (standard for any PaaS, needed for abuse
  prevention/rate limiting on their side), even though neither our application code nor the
  default CLI view ever shows it to us. Querying for a populated `@srcIp` value did not return
  a result in the time available, so this is **not a clean "no"** -- the honest record is: our
  own code never captures or logs a peer address (enforced by the static scan), but Railway's
  platform layer plausibly does, outside our code's control, which is true of essentially every
  hosting provider. Worth re-checking directly with Railway's support/docs before relying on this
  for anything the owner needs a stronger guarantee about.

## Not done (deliberately -- needs a real device, or wasn't asked for before this point)

- **Scenario 1** (Android <-> Android: QR exchange, safety numbers equal, 3 messages each way,
  open -> gone after 30s, unopened -> "Expired unread" after 3h on a fake-clock build, Delete
  chat both sides) -- needs two real devices (or a device + emulator) and the `:app`-level wiring
  of identity/storage/network/QR that A9 explicitly deferred. See
  `docs/PHASE_A_MANUAL_TESTS.md`.
- **Scenario 4** (airplane mode on the receiver for 10 min, then back) -- needs a real device.
- **Scenario 5** (screenshot attempt blocked; recent-apps thumbnail blank) -- `FLAG_SECURE` is
  already set in `MainActivity` (since A2) but has never been confirmed against a real screenshot
  attempt on a real device.
- Wiring `:app`'s `MainActivity` to the real `ChatStorage`/`RelayClient`/QR flow against this
  staging URL, so scenario 1 becomes possible at all.
- The TLS certificate Railway's domain uses is Railway's own, not pinned by the client (matches
  `B.3` point 5's explicit "don't pin it" decision from A8's own notes -- integrity comes from
  the end-to-end signatures, not the transport cert).

## Exit bar from the plan: "all scenarios pass twice in a row"

Not met yet for the full set (1, 4, 5 need the real device pass above). Met for the subset that
could run from here: scenarios 2 (Node-only subset) and 3, each passed twice.
