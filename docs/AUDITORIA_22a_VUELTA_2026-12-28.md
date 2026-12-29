# Audit round 22 (2026-12-28): text that comes from other people

Read: `Primitives.cleanForeignAlias` / `isValidAlias` / `isAcceptableReaction`, `GroupWire.decodeRosterRecord`,
`handleRosterRecord`, `createGroup`, `renameGroup`, `CreateGroupScreen`, `FileWire.safeName`, and
every place a URL is opened.

## Fixed (not published)

- A group's name and its members' names were shown exactly as the admin signed them.
  - No cap on length (up to the 16 KB record) and line breaks allowed.
  - Invisible and direction-reversing characters (U+200B, U+202E, ...) allowed: a group could pose
    as another group or as a notice, and a member's name could pose as a contact.
  - The admin's own phone did not limit the name either.
- Now:
  - Received: the name is cleaned with the same filter as contact names, capped at 48 characters,
    and replaced by "Grupo" if nothing is left. Members' names go through `cleanForeignAlias`.
    Only the admin ever re-signs a roster (from its own copy), so storing cleaned text never breaks
    a signature check.
  - Sent: create and rename clean the name the same way.
  - Line breaks and tabs become spaces before cleaning (the new test caught words being glued).
- New test `GroupNameCleanTest` (3/3). Full build and all 503 unit tests pass.

## Checked, fine

- Contact names from an introduction or request: `cleanForeignAlias` (round of 2026-12-26).
- Reactions: emoji only (2026-12-27).
- File names: path separators and control characters removed, 80 characters; the type is decided
  from the cleaned extension (2026-12-26).
- Links: messages never turn URLs into clickable links. The only URL the app opens is its own
  support page, from the menu.

## Minor, left as is

`cleanForeignAlias` drops a line break instead of turning it into a space ("Ana\nMaria" becomes
"AnaMaria"). Cosmetic, and the receiver can rename the contact.
