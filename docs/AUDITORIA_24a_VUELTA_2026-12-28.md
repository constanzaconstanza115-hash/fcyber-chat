# Audit round 24 (2026-12-28): the outgoing queue

Read: `ChatSession.deliver`, `flushInbox`, `flushOutbox`, the housekeeping loop, `OutboxStore`.

## Fixed (not published)

- The send loop read the WHOLE queue, every sealed blob of up to about 1.3 MB, much more often
  than needed:
  - once per recipient, to pick that recipient's rows;
  - once per housekeeping round, only to ask "is anything left?".
- A video to a 50-person group while offline is about 65 MB queued, loaded again and again (50
  times per flush). That is enough to run the app out of memory.
- Now `OutboxStore.forInbox` reads one recipient's rows, `inboxes()` reads only the inbox ids,
  and `isEmpty()` checks for one row. Order and behaviour are unchanged.

## Verified

- New device test `AuditQueriesTest` (4/4) on the emulator, against the real SQLCipher database.
  It also covers the queries added in rounds 16 (`own_cert`) and 18 (unopened usage, group counts),
  which had no test before.
- All 36 `:core:store` device tests and all 503 unit tests pass.

## Checked, fine

- The queue holds sealed ciphertext only. Rows older than 1 hour are deleted (the receiver would
  drop them anyway).
- Per-recipient order is kept. A retry reuses the same message id, so it is never a duplicate.
- A permanent refusal is reported instead of looking "sent".
