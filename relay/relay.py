"""Memory-only relay for the Phase 1 test client.

Design rules (checked by relay/tests):
  * RAM only: no files, no database, nothing is written anywhere.
  * No logs: no output of any kind, no peer address is ever read, no timestamps are stored except the
    queue-entry time needed for the 3 hour expiry.
  * The relay sees only: inbox ids (SHA-256 of a secret), opaque sealed-sender blobs, public bundles.
  * Binds 127.0.0.1 only.
Protocol: JSON text frames, binary values base64url without padding. See docs/PLAN_PHASE0_1.md section C.1.
"""
import asyncio
import base64
import collections
import hashlib
import json
import logging
import os
import sys
import time

from websockets.asyncio.server import serve

# --- silence everything (belt and braces) ------------------------------------------------------
logging.disable(logging.CRITICAL)
_silent = logging.getLogger("chat-relay-silent")
_silent.handlers = [logging.NullHandler()]
_silent.propagate = False
_silent.disabled = True
logging.getLogger("websockets").handlers = [logging.NullHandler()]
logging.getLogger("websockets").propagate = False

# --- limits ---------------------------------------------------------------------------------------
MAX_FRAME = 64 * 1024        # logical limit on a text frame (characters)
WS_HARD_LIMIT = 128 * 1024   # transport limit; between the two we answer too_big instead of dropping the connection
MAX_BODY = 48 * 1024
MAX_BUNDLE = 32 * 1024
MAX_QUEUE = 500
MAX_INBOXES = 1000
RATE_PER_SEC = 20
RATE_BURST = 40
MAX_BAD_GETS_PER_MIN = 3
TTL_SECONDS = 3 * 3600
SWEEP_SECONDS = 60


def b64u(b: bytes) -> str:
    return base64.urlsafe_b64encode(b).rstrip(b"=").decode("ascii")


def unb64u(s, length=None):
    """Strict base64url decode. Returns bytes or None."""
    if not isinstance(s, str) or len(s) > 100_000:
        return None
    try:
        b = base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))
    except Exception:
        return None
    if b64u(b) != s:  # reject non-canonical encodings
        return None
    if length is not None and len(b) != length:
        return None
    return b


class Bucket:
    def __init__(self, clock):
        self.clock = clock
        self.tokens = float(RATE_BURST)
        self.last = clock()

    def take(self) -> bool:
        now = self.clock()
        self.tokens = min(float(RATE_BURST), self.tokens + (now - self.last) * RATE_PER_SEC)
        self.last = now
        if self.tokens >= 1.0:
            self.tokens -= 1.0
            return True
        return False


class Conn:
    """Per-connection state. Holds NO address information."""

    def __init__(self, ws, clock):
        self.ws = ws
        self.my_id = None
        self.bucket = Bucket(clock)
        self.bad_gets = collections.deque()


class Relay:
    def __init__(self, clock=time.monotonic):
        self.clock = clock
        self.bundles = {}    # inbox id (32 B) -> bundle bytes
        self.queues = {}     # inbox id -> OrderedDict[mid(16 B)] = (enqueued_at, body bytes)
        self.listeners = {}  # inbox id -> Conn

    # ---- helpers -----------------------------------------------------------------------------
    def _inbox_count(self):
        return len(set(self.bundles) | set(self.queues) | set(self.listeners))

    def _known(self, inbox_id):
        return inbox_id in self.bundles or inbox_id in self.queues or inbox_id in self.listeners

    @staticmethod
    async def _send(conn, obj):
        try:
            await conn.ws.send(json.dumps(obj, separators=(",", ":")))
        except Exception:
            pass

    def _deliver_obj(self, mid, item):
        enq, body = item
        age = int(max(0.0, self.clock() - enq) // 60)
        return {"t": "deliver", "mid": b64u(mid), "body": b64u(body), "age_min": age}

    # ---- expiry ------------------------------------------------------------------------------
    def sweep(self):
        """Drop queue items older than 3 hours. Returns the number dropped."""
        now = self.clock()
        dropped = 0
        for inbox_id in list(self.queues):
            q = self.queues[inbox_id]
            for mid in [m for m, (enq, _b) in q.items() if now - enq >= TTL_SECONDS]:
                del q[mid]
                dropped += 1
            if not q:
                del self.queues[inbox_id]
        return dropped

    # ---- message handling --------------------------------------------------------------------
    async def handle(self, conn, raw):
        if not conn.bucket.take():
            return await self._send(conn, {"t": "error", "reason": "rate_limited"})
        if not isinstance(raw, str):
            return await self._send(conn, {"t": "error", "reason": "bad_message"})
        if len(raw) > MAX_FRAME:
            return await self._send(conn, {"t": "error", "reason": "too_big"})
        try:
            msg = json.loads(raw)
        except Exception:
            return await self._send(conn, {"t": "error", "reason": "bad_message"})
        if not isinstance(msg, dict) or not isinstance(msg.get("t"), str):
            return await self._send(conn, {"t": "error", "reason": "bad_message"})
        handler = {
            "listen": self._listen, "put_bundle": self._put_bundle, "get_bundle": self._get_bundle,
            "send": self._send_msg, "ack": self._ack,
        }.get(msg["t"])
        if handler is None:
            return await self._send(conn, {"t": "error", "reason": "bad_message"})
        await handler(conn, msg)

    async def _listen(self, conn, msg):
        secret = unb64u(msg.get("secret"), 32)
        if secret is None:
            return await self._send(conn, {"t": "error", "reason": "bad_message"})
        inbox_id = hashlib.sha256(secret).digest()
        if not self._known(inbox_id) and self._inbox_count() >= MAX_INBOXES:
            return await self._send(conn, {"t": "error", "reason": "busy"})
        old = self.listeners.get(inbox_id)
        if old is not None and old is not conn:
            old.my_id = None  # the replaced listener loses its rights
            try:
                await old.ws.close(code=4000)
            except Exception:
                pass
        conn.my_id = inbox_id
        self.listeners[inbox_id] = conn
        await self._send(conn, {"t": "ok", "for": "listen"})
        for mid, item in list(self.queues.get(inbox_id, {}).items()):
            await self._send(conn, self._deliver_obj(mid, item))

    async def _put_bundle(self, conn, msg):
        secret = unb64u(msg.get("secret"), 32)
        bundle = unb64u(msg.get("bundle"))
        if secret is None or bundle is None or len(bundle) == 0:
            return await self._send(conn, {"t": "error", "reason": "bad_message"})
        if len(bundle) > MAX_BUNDLE:
            return await self._send(conn, {"t": "error", "reason": "too_big"})
        inbox_id = hashlib.sha256(secret).digest()
        if not self._known(inbox_id) and self._inbox_count() >= MAX_INBOXES:
            return await self._send(conn, {"t": "error", "reason": "busy"})
        self.bundles[inbox_id] = bundle
        await self._send(conn, {"t": "ok", "for": "put_bundle"})

    async def _get_bundle(self, conn, msg):
        inbox_id = unb64u(msg.get("inbox"), 32)
        if inbox_id is None:
            return await self._send(conn, {"t": "error", "reason": "bad_message"})
        now = self.clock()
        while conn.bad_gets and now - conn.bad_gets[0] >= 60:
            conn.bad_gets.popleft()
        if len(conn.bad_gets) >= MAX_BAD_GETS_PER_MIN:
            return await self._send(conn, {"t": "error", "reason": "rate_limited"})
        bundle = self.bundles.get(inbox_id)
        if bundle is None:
            conn.bad_gets.append(now)
            return await self._send(conn, {"t": "error", "reason": "no_bundle"})
        await self._send(conn, {"t": "bundle", "inbox": b64u(inbox_id), "bundle": b64u(bundle)})

    async def _send_msg(self, conn, msg):
        to = unb64u(msg.get("to"), 32)
        mid = unb64u(msg.get("mid"), 16)
        body = unb64u(msg.get("body"))
        if to is None or mid is None or body is None or len(body) == 0:
            return await self._send(conn, {"t": "error", "reason": "bad_message"})
        if len(body) > MAX_BODY:
            return await self._send(conn, {"t": "error", "reason": "too_big"})
        if not self._known(to) and self._inbox_count() >= MAX_INBOXES:
            return await self._send(conn, {"t": "error", "reason": "busy"})
        q = self.queues.setdefault(to, collections.OrderedDict())
        if mid in q:  # duplicate mid: idempotent
            return await self._send(conn, {"t": "ok", "for": "send"})
        if len(q) >= MAX_QUEUE:
            return await self._send(conn, {"t": "error", "reason": "queue_full"})
        item = (self.clock(), body)
        q[mid] = item
        await self._send(conn, {"t": "ok", "for": "send"})
        target = self.listeners.get(to)
        if target is not None:
            await self._send(target, self._deliver_obj(mid, item))

    async def _ack(self, conn, msg):
        mid = unb64u(msg.get("mid"), 16)
        if mid is None or conn.my_id is None:
            return await self._send(conn, {"t": "error", "reason": "bad_message"})
        q = self.queues.get(conn.my_id)  # a connection can only ack its OWN inbox
        if q is None or mid not in q:
            return await self._send(conn, {"t": "error", "reason": "bad_message"})
        del q[mid]
        if not q:
            del self.queues[conn.my_id]
        await self._send(conn, {"t": "ok", "for": "ack"})

    # ---- connection lifecycle ----------------------------------------------------------------
    async def connection(self, ws):
        conn = Conn(ws, self.clock)
        try:
            async for raw in ws:
                await self.handle(conn, raw)
        except Exception:
            pass
        finally:
            if conn.my_id is not None and self.listeners.get(conn.my_id) is conn:
                del self.listeners[conn.my_id]

    def wipe(self):
        self.bundles.clear()
        self.queues.clear()
        self.listeners.clear()


async def sweeper(relay):
    while True:
        await asyncio.sleep(SWEEP_SECONDS)
        relay.sweep()


async def run(relay, host, port, ready=None):
    async with serve(relay.connection, host, port, max_size=WS_HARD_LIMIT, logger=_silent,
                     ping_interval=None, compression=None) as server:
        if ready is not None:
            ready.set_result(server.sockets[0].getsockname()[1])
        task = asyncio.create_task(sweeper(relay))
        try:
            await server.serve_forever()
        finally:
            task.cancel()


def _parse_args(argv):
    dump = None
    if "--dump-state-on-exit" in argv:
        i = argv.index("--dump-state-on-exit")
        dump = argv[i + 1] if i + 1 < len(argv) else None
    return dump


def main():
    dump = _parse_args(sys.argv[1:])
    test_mode = os.environ.get("CHAT_TEST_MODE") == "1"
    if dump is not None and not test_mode:
        sys.exit(2)  # flag refused unless CHAT_TEST_MODE=1 (silent: the relay prints nothing)
    port = int(os.environ.get("PORT", "8800"))
    relay = Relay()

    async def go():
        stop = asyncio.Event()
        if test_mode:
            async def watch_stdin():  # test harness closes our stdin to request a clean exit
                await asyncio.to_thread(sys.stdin.buffer.read)
                stop.set()
            asyncio.create_task(watch_stdin())
        srv = asyncio.create_task(run(relay, "127.0.0.1", port))
        if test_mode:
            await stop.wait()
            srv.cancel()
            if dump is not None:
                sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
                from testdump import write_dump  # test-only module, never imported otherwise
                write_dump(relay, dump)
        else:
            await srv

    try:
        asyncio.run(go())
    except (KeyboardInterrupt, asyncio.CancelledError):
        pass


if __name__ == "__main__":
    main()
