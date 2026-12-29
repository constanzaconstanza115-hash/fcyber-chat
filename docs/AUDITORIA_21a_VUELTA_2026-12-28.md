# Audit round 21 (2026-12-28): the database safe

Read: `ChatStorage.kt`, `DbKeyManager.kt`, `ChatDatabase.kt`, `ChatForegroundService.openSessionWhenUnlocked`,
the exception classes inside the SQLCipher native library, and the device tests `KeyResetTest` and
`PersistenceTest`.

## Fixed (not published): temporary errors wiped everything

If the database could not be opened, the app deleted it and started from zero: a new identity, no
contacts, no groups. That is right when the key really is lost. But it did this for ANY error:

- In the Keystore: the wrapping key refuses to work while the phone is locked. The service checks
  "unlocked?" first, but the phone can lock in between. A busy Keystore right after boot, or a file
  read error, also counted.
- In SQLite: a full disk, a locked file, an I/O error, or a failed schema migration.

Each of those deleted the account for good. Every contact then saw a key change and had to scan
the QR again.

Now:

- A reset happens only when the key or the file is really gone or broken:
  - the Keystore entry is missing or permanently invalidated;
  - the wrapped key fails authentication, is truncated or has the wrong length;
  - the key-file is missing;
  - SQLCipher says "not a database" (wrong key) or "corrupt".
- Any other error is thrown. The service waits and tries again with the data intact (it already
  retried with backoff, but the error never reached it).
- A reset also deletes the old `-wal` / `-shm` / `-journal` files, not only the main file.

Verified on the emulator: all 32 `:core:store` device tests pass, including the three
"key lost / corrupt / missing" reset tests and the schema migrations. Unit tests pass.

## Checked, fine

- SQLCipher key: 32 random bytes, wrapped with an AES-256-GCM Keystore key (StrongBox if present,
  locked-phone protection when the phone has a lock screen). Never stored in the clear.
- The ML-DSA identity is stored as its 32-byte seed. The expanded key exists only in memory.
- `secure_delete` is on, and no backups (round 19).

## Note for the owner

`Opened.wasReset` is never shown in the app. After a real reset (Android lost or invalidated the
key), the user just sees an empty app with a new
identity and no explanation. A one-line notice could be added. Not done: it is a product decision.
