# Audit round 18 (2026-12-28): making the app fall over

Question: can someone who is allowed to write to us (a contact or a group member) send so much
that the app runs out of memory or storage?

Read: the receive path in `ChatSession.handleDelivery`, `UnopenedStore`, `Disappear`, the size
caps in `InnerWire` and `GroupWire`, `handleRosterRecord`, `GroupStore`.

## Fixed (not published)

1. Unopened messages had no cap on the phone.
   - Every unopened message is kept in memory and in the encrypted database until it is opened
     or 1 hour old. The relay caps its own queue (64 MB per inbox), but the phone keeps emptying
     it, so a sender could keep going (photos and files up to 0.9 to 1.3 MB each).
   - Enough of that would exhaust the app's memory. Every restart loads the unopened rows back
     into memory, so the app would then crash again on each start until they expired.
   - Now at most 300 messages or 24 MB per chat, and 96 MB in total, may wait unopened. Past that a
     new message is not kept: it appears as "expired", so the owner sees that something arrived,
     and its bytes are wiped at once.
2. Groups had no cap.
   - Any contact could put us in any number of groups (each roster up to about 15 KB), filling
     the chat list and the database.
   - Now a new group from someone else is accepted only while that admin has fewer than 30 of our
     groups and we hold fewer than 200 in total. Our own groups and updates to groups we already
     have are not affected.

The app builds; all unit tests pass (498). The two new database counts are plain `COUNT`/`SUM`
queries. They are not covered by a unit test (the store's tests run on a device).

## Checked, fine

- Per-message caps: text 4,000 characters, photo and voice 900 KB, file and video 1.3 MB,
  receipts 32 ids, reactions 32 bytes; roster 50 members, 16 KB.
- Message requests: 20 at most, 7 days. Strangers without a live pass cannot send anything else.
- Photos are reduced before decoding (round 2).
