# Audit round 11 (2026-12-28): a hostile relay and a hostile contact

Question asked: if the relay were taken over, or a contact turned malicious, what could they do?
Read: `ChatSession.kt` (contacts, key changes, delivery, groups), `QrWire.kt`, `GroupStore.kt`,
`PendingStores.kt`, `Disappear.kt`, `SafetyNumber.kt`, `ConversationScreen.kt`.

## 1. HIGH (fixed, not published): any contact could take over a group

`handleRosterRecord` accepted a signed roster for a group we already held as long as its epoch was
not older. It checked that the roster was signed by its sender, but not that the sender was the
group's existing admin. Every member knows the group id. So any member who was also our contact
could send a roster naming themselves admin with a higher epoch, and it was saved. That let them:

- rename the group and change its member list on our phone;
- choose who OUR group messages fan out to (for example a second account of theirs);
- lock the real admin out for good with a very large epoch (the real admin's rosters and messages
  then look stale and are dropped);
- do this even to a group we created ourselves (we lose admin).

The app has no admin hand-over feature, so a group's admin never legitimately changes.
Fix: a roster from a different admin for a group we already hold is ignored
(`ChatSession.kt`, `handleRosterRecord`). The app compiles; the unit tests pass. A real check needs
3 phones (admin, member, attacker).

## 2. MEDIUM (fixed, not published; owner chose "with the QR"): no way to "confirm in person"

Fix: "Accept new key" is gone. The banner button is now "Scan their QR" and opens a scan screen.
`ChatSession.acceptNewKeyFromQr` accepts the key only if the bundle matches the scanned QR's
identity key and PQ key hash, belongs to that same contact, and is validly signed. If the QR still
shows the key we already trusted, the change notice was not from their phone: it is dismissed and
the old key is kept. Pasting their link (sent another way) works the same as scanning.

Original finding:

When a contact's security key changes, the banner says "confirm it in person before accepting".
The app has no screen to do that. `SafetyNumberScreen` (feature:safety) and `hybridSafetyNumber`
exist and are tested, but nothing opens them. "Accept new key" trusts whatever bundle the relay
serves for the new key. The relay also issues the sender certificates. So someone in control of
the relay can:

1. send a message as a contact using their own key, which triggers the banner;
2. serve a matching bundle;
3. read everything from then on, if the user taps Accept.

Options:

- show the safety number from the contact screen and from the banner;
- or accept a new key only by scanning the contact's QR again (the QR pins the key directly);
- the "move to a new phone" design (signed proof from the old key) removes the case for the
  honest phone change.

## 3. Checked, no findings

- Adding by QR: the bundle must carry the QR's own identity key and PQ key hash, and both
  signatures must be valid; the key is pinned in libsignal at scan time.
- Incoming key change: never accepted silently; messages stop until the owner decides.
- PQ envelope: the origin proof is checked against the pinned PQ key; strict mode drops a
  contact's message that arrives without it; the envelope sender must equal the sealed sender.
- Group messages: only from someone on the stored signed roster, at the current epoch, with the
  identity the admin signed; a group WIPE is dropped.
- Leave records: only the admin acts, and the leaver is taken from the session, not the body.
- Strangers: only through a live invitation pass; everything else is dropped.
- Disappearing messages: opened text lives only in memory. Unopened ones sit in the encrypted
  database until opened, "delete chat", or 1 hour (swept every minute and at start-up);
  `secure_delete` is on for every connection.
- Replays: duplicate `mid` is ignored; libsignal rejects reused message keys.

Small, not changed: the relay reports the message age, so it could make an unopened message
expire early. It could just as well drop it, so this gives it nothing new.
