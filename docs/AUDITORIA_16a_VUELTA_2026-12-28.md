# Audit round 16 (2026-12-28): the relay from the inside

Read: `packages/server/src/server.ts`, `auth.ts`, `store.ts`, `wire.ts` (limits), the relay
client's `auth` frame and the sender-certificate handling in `ChatSession`.

## Checked, fine

- Login: a fresh 32-byte challenge per connection; the signature covers a domain tag, the server
  name, the uuid and the key (and an ML-DSA-65 co-signature when the account has one), so it
  cannot be replayed or moved to another account.
- Bundles: stored under SHA-256 of the logged-in key, so nobody can replace someone else's. 32 KB
  cap. Lookups of unknown inboxes are rate limited (no enumeration).
- Inbox: only its logged-in owner can listen or acknowledge (delete) messages. A new listener for
  the same inbox replaces the old one.
- Anonymous sends: only to an inbox that published a bundle or is listening; per-inbox and global
  byte caps, 1 hour expiry; a duplicate message id is ignored.
- Sender certificates and TURN credentials: only for the logged-in account.
- Connections: total cap, idle unauthenticated sockets closed, per-connection rate limit, a
  failing request never takes the relay down.

## Fixed (not deployed or published): someone could lock a person out of their own inbox

The relay remembers "this uuid belongs to this key" in memory only. After a relay restart, or
after the account table filled up and dropped bindings idle for a day, the first key to log in
with a uuid got it. A uuid is known to every contact and to anyone holding the person's QR or
link. So someone could claim it first. The real owner's login then failed (no messages until the
next restart), and the squatter could get certificates in their name (contacts would see a
key-change warning, now accepted only by QR).

The only defence was a sender certificate presented at login, and it counted only while still
valid (24 hours). The app kept it in memory only, so a phone that was off for a day, or whose app
restarted, had nothing to show.

Fix, in two parts:

- Relay (`server.ts`, `certSince`): a certificate this relay issued now proves the binding as of
  its issue time even after it expires (checked as of that time), for up to 180 days. A squatter
  can never hold a certificate older than its own claim, so the owner's older one wins.
  Test BR3. Full suite: 238/238.
- App: the latest certificate is saved in the encrypted database (new table `own_cert`,
  schema VERSION 12; not secret, every sent message already carries it) and sent at login even if
  expired. Unit tests pass; `SchemaTest` lists the new table.

The app part works with the old relay too (it just ignores an expired certificate). The relay part
needs the Dell updated.
