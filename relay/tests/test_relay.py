"""P1.8 relay behaviour tests (unittest + asyncio, server started in-process on a free port, fake clock)."""
import asyncio
import hashlib
import json
import os
import sys
import unittest

sys.path.insert(0, os.path.join(os.path.dirname(__file__), ".."))
import relay as R  # noqa: E402
from websockets.asyncio.client import connect  # noqa: E402


class FakeClock:
    def __init__(self):
        self.t = 1000.0

    def __call__(self):
        return self.t


def secret(n):
    return bytes([n]) * 32


def inbox(sec):
    return hashlib.sha256(sec).digest()


class Base(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.clock = FakeClock()
        self.relay = R.Relay(clock=self.clock)
        ready = asyncio.get_running_loop().create_future()
        self.task = asyncio.create_task(R.run(self.relay, "127.0.0.1", 0, ready))
        self.port = await ready
        self.conns = []

    async def asyncTearDown(self):
        for c in self.conns:
            await c.close()
        self.task.cancel()
        try:
            await self.task
        except asyncio.CancelledError:
            pass

    async def client(self):
        c = await connect(f"ws://127.0.0.1:{self.port}", max_size=None)
        self.conns.append(c)
        return c

    @staticmethod
    async def rpc(c, obj, raw=None):
        await c.send(raw if raw is not None else json.dumps(obj))
        return json.loads(await asyncio.wait_for(c.recv(), 5))

    @staticmethod
    async def recv(c):
        return json.loads(await asyncio.wait_for(c.recv(), 5))

    async def listen(self, sec):
        c = await self.client()
        r = await self.rpc(c, {"t": "listen", "secret": R.b64u(sec)})
        self.assertEqual(r, {"t": "ok", "for": "listen"})
        return c

    async def send_to(self, c, sec_owner, mid, body=b"blob"):
        return await self.rpc(c, {"t": "send", "to": R.b64u(inbox(sec_owner)), "mid": R.b64u(mid), "body": R.b64u(body)})


class TestFlow(Base):
    async def test_listen_send_deliver_ack(self):
        a = await self.listen(secret(1))
        b = await self.client()
        self.assertEqual(await self.send_to(b, secret(1), b"m" * 16, b"hello"), {"t": "ok", "for": "send"})
        d = await self.recv(a)
        self.assertEqual(d["t"], "deliver")
        self.assertEqual(set(d), {"t", "mid", "body", "age_min"}, "no sender information in a delivery")
        self.assertEqual(R.unb64u(d["body"]), b"hello")
        self.assertEqual(d["age_min"], 0)
        self.assertEqual(len(self.relay.queues[inbox(secret(1))]), 1)
        self.assertEqual(await self.rpc(a, {"t": "ack", "mid": d["mid"]}), {"t": "ok", "for": "ack"})
        self.assertNotIn(inbox(secret(1)), self.relay.queues)

    async def test_offline_queue_delivered_on_listen_with_age(self):
        b = await self.client()
        await self.send_to(b, secret(2), b"o" * 16, b"later")
        self.clock.t += 125
        a = await self.listen(secret(2))
        d = await self.recv(a)
        self.assertEqual(R.unb64u(d["body"]), b"later")
        self.assertEqual(d["age_min"], 2)

    async def test_duplicate_mid_is_idempotent(self):
        b = await self.client()
        self.assertEqual((await self.send_to(b, secret(3), b"d" * 16))["t"], "ok")
        self.assertEqual((await self.send_to(b, secret(3), b"d" * 16))["t"], "ok")
        self.assertEqual(len(self.relay.queues[inbox(secret(3))]), 1)

    async def test_ack_by_different_secret_refused_and_item_stays(self):
        a = await self.listen(secret(4))
        b = await self.client()
        await self.send_to(b, secret(4), b"x" * 16)
        d = await self.recv(a)
        mallory = await self.listen(secret(99))
        r = await self.rpc(mallory, {"t": "ack", "mid": d["mid"]})
        self.assertEqual(r, {"t": "error", "reason": "bad_message"})
        self.assertEqual(len(self.relay.queues[inbox(secret(4))]), 1, "item still queued")
        # a connection that never listened cannot ack either
        stranger = await self.client()
        self.assertEqual((await self.rpc(stranger, {"t": "ack", "mid": d["mid"]}))["t"], "error")
        self.assertEqual(len(self.relay.queues[inbox(secret(4))]), 1)
        self.assertEqual((await self.rpc(a, {"t": "ack", "mid": d["mid"]}))["t"], "ok")

    async def test_new_listener_replaces_old_and_old_loses_rights(self):
        old = await self.listen(secret(5))
        new = await self.listen(secret(5))
        with self.assertRaises(Exception):
            await asyncio.wait_for(old.recv(), 5)  # closed by the relay
        b = await self.client()
        await self.send_to(b, secret(5), b"r" * 16)
        d = await self.recv(new)
        self.assertEqual(d["t"], "deliver")

    async def test_bundle_put_get_and_only_secret_holder_publishes(self):
        a = await self.client()
        r = await self.rpc(a, {"t": "put_bundle", "secret": R.b64u(secret(6)), "bundle": R.b64u(b"BUNDLE")})
        self.assertEqual(r, {"t": "ok", "for": "put_bundle"})
        g = await self.rpc(a, {"t": "get_bundle", "inbox": R.b64u(inbox(secret(6)))})
        self.assertEqual(g["t"], "bundle")
        self.assertEqual(R.unb64u(g["bundle"]), b"BUNDLE")
        # a different secret publishes under a different inbox id: cannot overwrite
        await self.rpc(a, {"t": "put_bundle", "secret": R.b64u(secret(7)), "bundle": R.b64u(b"OTHER")})
        g = await self.rpc(a, {"t": "get_bundle", "inbox": R.b64u(inbox(secret(6)))})
        self.assertEqual(R.unb64u(g["bundle"]), b"BUNDLE")

    async def test_three_failed_get_bundle_per_minute(self):
        a = await self.client()
        miss = {"t": "get_bundle", "inbox": R.b64u(inbox(secret(8)))}
        for _ in range(3):
            self.assertEqual(await self.rpc(a, miss), {"t": "error", "reason": "no_bundle"})
        self.assertEqual(await self.rpc(a, miss), {"t": "error", "reason": "rate_limited"})
        self.clock.t += 61
        self.assertEqual(await self.rpc(a, miss), {"t": "error", "reason": "no_bundle"})

    async def test_expiry_after_three_hours_by_sweep(self):
        b = await self.client()
        await self.send_to(b, secret(9), b"e" * 16)
        self.clock.t += 3 * 3600 - 1
        self.assertEqual(self.relay.sweep(), 0)
        self.clock.t += 1
        self.assertEqual(self.relay.sweep(), 1)
        self.assertNotIn(inbox(secret(9)), self.relay.queues)
        a = await self.listen(secret(9))
        with self.assertRaises(asyncio.TimeoutError):
            await asyncio.wait_for(a.recv(), 0.3)  # nothing delivered


class TestLimits(Base):
    async def test_bad_messages(self):
        c = await self.client()
        bad = [
            await self.rpc(c, None, raw="not json"),
            await self.rpc(c, None, raw="[]"),
            await self.rpc(c, {"t": 5}),
            await self.rpc(c, {"t": "nope"}),
            await self.rpc(c, {"t": "listen", "secret": "!!!"}),
            await self.rpc(c, {"t": "listen", "secret": R.b64u(b"short")}),
            await self.rpc(c, {"t": "send", "to": R.b64u(b"x" * 32), "mid": R.b64u(b"y" * 15), "body": R.b64u(b"z")}),
            await self.rpc(c, {"t": "send", "to": R.b64u(b"x" * 32), "mid": R.b64u(b"y" * 16), "body": ""}),
            await self.rpc(c, {"t": "get_bundle", "inbox": 5}),
        ]
        for r in bad:
            self.assertEqual(r, {"t": "error", "reason": "bad_message"})
        await c.send(b"binary")
        self.assertEqual(await self.recv(c), {"t": "error", "reason": "bad_message"})
        # non-canonical base64url (padding char) refused
        self.assertEqual((await self.rpc(c, {"t": "listen", "secret": R.b64u(secret(1)) + "="}))["reason"], "bad_message")

    async def test_body_too_big(self):
        c = await self.client()
        r = await self.send_to(c, secret(1), b"b" * 16, b"x" * (R.MAX_BODY + 1))
        self.assertEqual(r, {"t": "error", "reason": "too_big"})
        r = await self.send_to(c, secret(1), b"c" * 16, b"x" * 40_000)
        self.assertEqual(r["t"], "ok")

    async def test_queue_full(self):
        # use several connections so the per-connection rate limit does not interfere
        full = None
        i = 0
        while full is None:
            c = await self.client()
            for _ in range(R.RATE_BURST):
                i += 1
                r = await self.send_to(c, secret(10), i.to_bytes(16, "big"))
                if r.get("reason") == "queue_full":
                    full = r
                    break
        self.assertEqual(full, {"t": "error", "reason": "queue_full"})
        self.assertEqual(len(self.relay.queues[inbox(secret(10))]), R.MAX_QUEUE)

    async def test_inbox_limit_busy(self):
        for k in range(R.MAX_INBOXES):
            self.relay.bundles[k.to_bytes(32, "big")] = b"x"
        c = await self.client()
        r = await self.rpc(c, {"t": "put_bundle", "secret": R.b64u(secret(11)), "bundle": R.b64u(b"y")})
        self.assertEqual(r, {"t": "error", "reason": "busy"})
        r = await self.rpc(c, {"t": "listen", "secret": R.b64u(secret(11))})
        self.assertEqual(r, {"t": "error", "reason": "busy"})
        # an existing inbox is still served
        r = await self.rpc(c, {"t": "send", "to": R.b64u((0).to_bytes(32, "big")), "mid": R.b64u(b"m" * 16), "body": R.b64u(b"z")})
        self.assertEqual(r["t"], "ok")

    async def test_rate_limit_token_bucket(self):
        c = await self.client()
        results = [await self.rpc(c, {"t": "nope"}) for _ in range(R.RATE_BURST + 5)]
        reasons = [r.get("reason") for r in results]
        self.assertEqual(reasons[:R.RATE_BURST], ["bad_message"] * R.RATE_BURST)
        self.assertEqual(reasons[R.RATE_BURST:], ["rate_limited"] * 5)
        self.clock.t += 5  # refill (capped at the burst)
        self.assertEqual((await self.rpc(c, {"t": "nope"}))["reason"], "bad_message")

    async def test_oversize_frame(self):
        c = await self.client()
        r = await self.rpc(c, None, raw=json.dumps({"t": "send", "pad": "x" * (R.MAX_FRAME + 10)}))
        self.assertEqual(r, {"t": "error", "reason": "too_big"})


class TestHelpers(unittest.TestCase):
    def test_b64u_strict(self):
        self.assertEqual(R.unb64u(R.b64u(b"abc")), b"abc")
        for bad in ["a", "abc=", "ab cd", "+/+/", None, 5, "A" * 200_000]:
            self.assertIsNone(R.unb64u(bad))
        self.assertIsNone(R.unb64u(R.b64u(b"abc"), 4))


if __name__ == "__main__":
    unittest.main()
