"""TEST ONLY. Writes the relay's RAM state to a file so the tests can search it for markers.
Imported by relay.py only when CHAT_TEST_MODE=1 and --dump-state-on-exit is given. Never used otherwise."""
import json
import pathlib


def write_dump(relay, path):
    state = {
        "bundles": {k.hex(): v.hex() for k, v in relay.bundles.items()},
        "queues": {k.hex(): {m.hex(): [t, b.hex()] for m, (t, b) in q.items()} for k, q in relay.queues.items()},
        "listeners": [k.hex() for k in relay.listeners],
    }
    pathlib.Path(path).write_text(json.dumps(state), encoding="utf-8")
