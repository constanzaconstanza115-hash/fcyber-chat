// Audit 27 (2026-12-28): the relay accepts connections from anyone (over Tor). No frame -- random
// text, binary, mutated valid frames, a valid login followed by garbage -- may throw out of the
// handlers or take the relay down. Fixed seed so a failure reproduces.
import test from 'node:test';
import assert from 'node:assert/strict';
import WebSocket from 'ws';
import { b64u } from '@chat/protocol';
import { parseClientFrame } from '../src/wire.ts';
import { startTestServer, connect, rpc, challengeOf, makeIdentity, recvJson } from './kit.ts';

const SERVER = 'fcyber-chat-relay-v2';

function rng(seed: number) {
  let s = seed >>> 0;
  return () => { s = (s * 1664525 + 1013904223) >>> 0; return s / 0x100000000; };
}
const r = rng(20261228);
const int = (n: number) => Math.floor(r() * n);
const ALPHA = '{}[]":,\\/ 0123456789.eE+-abcdefghijklmnopqrstuvwxyz_=\u0000‮😀';
const randText = (n: number) => Array.from({ length: n }, () => ALPHA[int(ALPHA.length)]).join('');
const randB64 = (n: number) => Buffer.from(Array.from({ length: n }, () => int(256))).toString('base64url');

const VALID = [
  { t: 'auth', ik: randB64(33), uuid: '00000000-0000-4000-8000-000000000000', sig: randB64(64) },
  { t: 'auth', ik: randB64(33), uuid: '00000000-0000-4000-8000-000000000000', sig: randB64(64), cv: 107, sc: randB64(300) },
  { t: 'auth', ik: randB64(33), uuid: '00000000-0000-4000-8000-000000000000', sig: randB64(64), pqk: randB64(1952), pqsig: randB64(3309) },
  { t: 'listen' }, { t: 'cert' }, { t: 'turn' },
  { t: 'put_bundle', bundle: randB64(500) }, { t: 'get_bundle', inbox: randB64(32) },
  { t: 'send', to: randB64(32), mid: randB64(16), body: randB64(200) }, { t: 'ack', mid: randB64(16) },
];
const WEIRD = [null, true, -1, 1e309, 2 ** 60, '', 'x'.repeat(5000), [], {}, { __proto__: { t: 'x' } }, '__proto__', NaN];

function mutateFrame(): string {
  const f: Record<string, unknown> = { ...VALID[int(VALID.length)] };
  const keys = Object.keys(f);
  switch (int(5)) {
    case 0: f[keys[int(keys.length)]] = WEIRD[int(WEIRD.length)]; break;
    case 1: delete f[keys[int(keys.length)]]; break;
    case 2: f[['__proto__', 'constructor', 'extra', 'cv', 'sc'][int(5)]] = WEIRD[int(WEIRD.length)]; break;
    case 3: { const k = keys[int(keys.length)]; if (typeof f[k] === 'string') f[k] = (f[k] as string).slice(0, int((f[k] as string).length)) + randText(int(4)); break; }
    default: f.t = ['auth', 'send', 'listen', 'hello', 'AUTH', ''][int(6)];
  }
  let s = JSON.stringify(f);
  if (r() < 0.2) s = s.slice(0, int(s.length)); // truncated JSON
  return s;
}

test('F1 parseClientFrame never throws on garbage', () => {
  for (let i = 0; i < 20000; i++) {
    const input: unknown = i % 3 === 0 ? randText(int(400)) : i % 3 === 1 ? mutateFrame() : WEIRD[int(WEIRD.length)];
    try { parseClientFrame(input); } catch (e) { assert.fail(`threw ${(e as Error).message} on ${String(input).slice(0, 200)}`); }
  }
  assert.equal(parseClientFrame('[' .repeat(100000)), null); // deep nesting
});

test('F2 the live relay survives garbage from anonymous and logged-in connections', async () => {
  const crashes: unknown[] = [];
  const onCrash = (e: unknown) => crashes.push(e);
  process.on('uncaughtException', onCrash);
  process.on('unhandledRejection', onCrash);
  const srv = await startTestServer();
  try {
    // Anonymous connections: 30 sockets x 30 frames (under the per-connection rate limit), text and binary.
    for (let k = 0; k < 30; k++) {
      const c = await connect(srv.port);
      for (let i = 0; i < 30; i++) {
        if (i % 7 === 0) c.send(Buffer.from(Array.from({ length: int(300) }, () => int(256))));
        else c.send(i % 2 ? mutateFrame() : randText(int(300)));
      }
      await new Promise((res) => setTimeout(res, 20));
      c.terminate();
    }
    // A properly logged-in account that then sends garbage (including a garbage sender cert at login).
    for (let k = 0; k < 10; k++) {
      const id = makeIdentity();
      const c = await connect(srv.port);
      const frame: Record<string, unknown> = { t: 'auth', ik: b64u(id.ik), uuid: id.uuid, sig: b64u(id.sign(SERVER, challengeOf(c))) };
      if (k % 2) frame.sc = randB64(1 + int(1500));
      const reply = await rpc(c, frame);
      assert.ok(reply.t === 'ok' || reply.t === 'error');
      for (let i = 0; i < 30; i++) c.send(mutateFrame());
      await new Promise((res) => setTimeout(res, 20));
      c.terminate();
    }
    await new Promise((res) => setTimeout(res, 200));
    // Still alive and still correct: a fresh account logs in and gets a certificate.
    const id = makeIdentity();
    const c = await connect(srv.port);
    const ok = await rpc(c, { t: 'auth', ik: b64u(id.ik), uuid: id.uuid, sig: b64u(id.sign(SERVER, challengeOf(c))) });
    assert.deepEqual(ok, { t: 'ok', for: 'auth' });
    const cert = await rpc(c, { t: 'cert' });
    assert.equal(cert.t, 'cert');
    c.close();
    assert.deepEqual(crashes, [], 'no uncaught exception or rejection');
  } finally {
    process.off('uncaughtException', onCrash);
    process.off('unhandledRejection', onCrash);
    srv.close();
  }
});
