"""P1.9 / M7: the relay keeps no logs, prints nothing, reads no peer address, creates no files."""
import asyncio
import hashlib
import json
import os
import re
import socket
import subprocess
import sys
import tempfile
import time
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
RELAY_DIR = os.path.abspath(os.path.join(HERE, ".."))
RELAY_PY = os.path.join(RELAY_DIR, "relay.py")
sys.path.insert(0, RELAY_DIR)
from websockets.asyncio.client import connect  # noqa: E402


def free_port():
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    p = s.getsockname()[1]
    s.close()
    return p


def listing():
    out = set()
    for root, dirs, files in os.walk(RELAY_DIR):
        for n in dirs + files:
            full = os.path.join(root, n)
            try:
                out.add((os.path.relpath(full, RELAY_DIR), os.path.getsize(full) if os.path.isfile(full) else -1))
            except OSError:
                pass
    return out


def env(**extra):
    e = {k: v for k, v in os.environ.items() if k not in ("CHAT_TEST_MODE",)}
    e["PYTHONDONTWRITEBYTECODE"] = "1"
    e.update(extra)
    return e


def wait_ready(port, proc, timeout=15):
    end = time.time() + timeout
    while time.time() < end:
        if proc.poll() is not None:
            raise RuntimeError("relay exited early")
        try:
            socket.create_connection(("127.0.0.1", port), 0.3).close()
            return
        except OSError:
            time.sleep(0.1)
    raise RuntimeError("relay did not start")


def b64u(b):
    import base64
    return base64.urlsafe_b64encode(b).rstrip(b"=").decode()


async def traffic(port, n=50):
    sec = b"\x07" * 32
    inbox = hashlib.sha256(sec).digest()
    async with connect(f"ws://127.0.0.1:{port}") as rx, connect(f"ws://127.0.0.1:{port}") as tx:
        await rx.send(json.dumps({"t": "listen", "secret": b64u(sec)}))
        await rx.recv()
        await tx.send(json.dumps({"t": "put_bundle", "secret": b64u(sec), "bundle": b64u(b"bundle")}))
        await tx.recv()
        for i in range(n):
            await asyncio.sleep(0.06)  # stay under the relay's 20 msg/s rate limit
            await tx.send(json.dumps({"t": "send", "to": b64u(inbox), "mid": b64u(i.to_bytes(16, "big")), "body": b64u(b"blob%d" % i)}))
            await tx.recv()
            d = json.loads(await rx.recv())
            await rx.send(json.dumps({"t": "ack", "mid": d["mid"]}))
            await rx.recv()
        await tx.send(b"\xff\xfe garbage")          # error paths must be silent too
        await tx.recv()
        await tx.send("{not json")
        await tx.recv()


class TestNoLogs(unittest.TestCase):
    def test_50_sends_leave_no_output_and_no_files(self):
        before = listing()
        port = free_port()
        with tempfile.TemporaryDirectory() as cwd:
            proc = subprocess.Popen([sys.executable, "-I", RELAY_PY], cwd=cwd, env=env(PORT=str(port)),
                                    stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            try:
                wait_ready(port, proc)
                asyncio.run(traffic(port, 50))
            finally:
                proc.terminate()
                try:
                    out, err = proc.communicate(timeout=10)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    out, err = proc.communicate()
            self.assertEqual(out, b"", "stdout must be empty")
            self.assertEqual(err, b"", "stderr must be empty")
            self.assertEqual(os.listdir(cwd), [], "no file created in the working directory")
        self.assertEqual(listing(), before, "no file created or changed in the relay folder")

    def test_test_only_dump_flag_refused_without_test_mode(self):
        with tempfile.TemporaryDirectory() as d:
            target = os.path.join(d, "dump.json")
            p = subprocess.run([sys.executable, "-I", RELAY_PY, "--dump-state-on-exit", target], env=env(PORT=str(free_port())),
                               stdin=subprocess.DEVNULL, capture_output=True, timeout=20)
            self.assertNotEqual(p.returncode, 0)
            self.assertEqual(p.stdout + p.stderr, b"")
            self.assertFalse(os.path.exists(target))

    def test_static_scan_of_relay_py(self):
        with open(RELAY_PY, encoding="utf8") as fh:
            src = fh.read()
        code = "\n".join(l for l in src.splitlines() if not l.strip().startswith("#"))
        for pat in (r"remote_address", r"\bprint\(", r"logging\.basicConfig", r"\bopen\(", r"\.getpeername", r"X-Forwarded", r"\bwriteFile", r"\bsyslog"):
            self.assertIsNone(re.search(pat, code), "forbidden pattern found in relay.py: " + pat)
        self.assertIn("127.0.0.1", src)
        self.assertNotIn("0.0.0.0", src)
        self.assertIn("NullHandler", src)
        self.assertIn("logging.disable", src)
        # the only file-writing code lives in testdump.py, imported only in test mode
        self.assertRegex(src, r"if dump is not None:\s*\n\s*sys\.path\.insert\(0, [^\n]*\n\s*from testdump import write_dump")
        self.assertRegex(src, r"if dump is not None and not test_mode:\s*\n\s*sys\.exit\(2\)")


if __name__ == "__main__":
    unittest.main()
