# FCyber Chat — self-hosted relay over Tor (.onion)

This runs the chat **relay** (the server the app connects to) as a **Tor onion service**, so:

- It needs **no inbound ports / no port-forwarding** — works even behind T-Mobile Home, which
  blocks all inbound. Tor makes only *outbound* connections.
- **No IP / no metadata leaves to a third party**: clients reach it *through* Tor at a `.onion`
  address; nobody in the middle sees who connects or from where. This is the privacy that the
  **paid tier** sells.
- It is **not** a Tor relay and **not** an exit node — only our own hidden service — so the
  exit-node legal risk does not apply.

Message **content** was already end-to-end encrypted before Tor; Tor adds **metadata/IP** privacy
on top (who talks to whom, when, and from where).

## Run it

From this folder (`self-host/`). The relay image `fcyber-relay` is built from the repo-root
Dockerfile; `docker compose` builds both it and the Tor image.

```
docker compose up -d --build
```

Wait ~30–60 s for Tor to bootstrap and publish the service, then read your address:

```
docker compose exec tor cat /var/lib/tor/onion/relay/hostname
```

That prints something like `abcd...xyz.onion` — **that is your relay's address.** It stays the
same across restarts (the keys live in the `onion` Docker volume).

Other commands:

```
docker compose logs -f tor      # watch Tor bootstrap ("Bootstrapped 100% (done)")
docker compose logs -f relay    # watch the relay
docker compose down             # stop (keeps the .onion; `down -v` would DELETE it)
```

## Trust keys (do this for the real/Dell server, not needed for a first test)

Without stable trust keys the relay generates a random trust on every boot, which makes clients
**reject messages after any restart**. Generate them once and put them in a `.env` file next to
`docker-compose.yml`:

```
# generate the three values (run in the repo root, where scripts/gen-trust.mjs lives)
node scripts/gen-trust.mjs
```

Create `self-host/.env` with the printed values (never commit it):

```
TRUST_ROOT_PRIV=...
TRUST_SERVER_PRIV=...
TRUST_SERVER_CERT=...
```

Then `docker compose up -d` again. `.env` is already covered by the repo `.gitignore` patterns for
secrets — keep it off git.

## Moving to the Dell (the permanent home)

Same files, same two commands, on the Dell (Win10 + Docker, or any Linux box). Copy this
`self-host/` folder and the repo so `fcyber-relay` can build, run `docker compose up -d --build`,
and read the `.onion`. Keep the Dell on and online for the relay to stay reachable.

## Next: the app

The Android app has to reach this `.onion` **through Tor** (embedded Tor, owner's choice). That is
the app-side work, separate from this folder. Until that lands, the `.onion` here is ready and
waiting.
