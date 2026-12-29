# Audit round 25 (2026-12-28): poison messages

Question: can a deliberately malformed message make a parser throw? A throw means the message is
not acknowledged, comes back on every connection, and is processed again and again.

Read: the receive loop in `ChatSession` (acknowledges only when `handleDelivery` says done; any
throw is caught), `InnerWire.decodeInner` (checks per kind), and every parser in `:core:wire`.

No findings. Nothing in the app's code changed.

## Added: a fuzz test

`FuzzDecodersTest` (2 tests, fixed seed) runs all 15 parsers that read bytes or text from another
phone or from the relay:

- InnerWire, GroupWire (roster and leave), FileWire, IntroWire, CallWire, GroupCallWire,
  BundleWire, and KeyxWire (envelope, request, answer);
- QrWire, RelayWire, RelayWireV2 and FlatJson.

Each gets about 4,000 to 5,000 inputs: random bytes or text, plus mutations of valid encodings
(flipped bytes, truncation, trailing junk, huge length fields). The text parsers also get a JSON
nested 100,000 deep. None threw.

## Also

- A message that throws after decryption is not lost and does not loop forever. On redelivery,
  libsignal reports it as already used, and it is then acknowledged and dropped.
- Totals after rounds 13 to 25: 505 app unit tests, 36 store device tests (round 24) and 238
  server tests, all passing.
