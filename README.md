# Secure company chat (working name: not decided yet)

End-to-end encrypted chat for companies. Aliases only (no phone numbers), a company code with an
admin who approves members, messages that disappear after being read.

Status: Phase 0 (spike). The design and decisions are kept in the author's notes; this file only
describes what is in this folder.

Rules for this folder
- Lives outside OneDrive and outside the femscanner repo on purpose.
- No secrets in the code, ever. Keys and passwords go in configuration that is not committed.
- Never claim "unbreakable", "more secure than Signal" or "audited" without an independent audit.
