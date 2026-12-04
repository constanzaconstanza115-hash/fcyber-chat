// Owner 2026-12-02: the relay can refuse outdated apps (MIN_CLIENT_VERSION).
import test from 'node:test';
import assert from 'node:assert/strict';
import { startTestServer, connect, rpc, challengeOf, makeIdentity } from './kit.ts';
import { b64u } from '@chat/protocol';

const SERVER = 'fcyber-chat-relay-v2';

async function auth(port: number, cv?: unknown) {
  const id = makeIdentity();
  const c = await connect(port);
  const nonce = challengeOf(c);
  const frame: Record<string, unknown> = { t: 'auth', ik: b64u(id.ik), uuid: id.uuid, sig: b64u(id.sign(SERVER, nonce)) };
  if (cv !== undefined) frame.cv = cv;
  const r = await rpc(c, frame as Record<string, string>);
  c.close();
  return r;
}

test('MV1 without a minimum, any app (with or without cv) gets in', async () => {
  const { port, close } = await startTestServer();
  try {
    assert.deepEqual(await auth(port), { t: 'ok', for: 'auth' });
    assert.deepEqual(await auth(port, 86), { t: 'ok', for: 'auth' });
  } finally { close(); }
});

test('MV2 with a minimum, older or silent apps are told "outdated"', async () => {
  const { port, close } = await startTestServer({ minClientVersion: 86 });
  try {
    assert.deepEqual(await auth(port), { t: 'error', reason: 'outdated' });
    assert.deepEqual(await auth(port, 85), { t: 'error', reason: 'outdated' });
    assert.deepEqual(await auth(port, 86), { t: 'ok', for: 'auth' });
    assert.deepEqual(await auth(port, 90), { t: 'ok', for: 'auth' });
  } finally { close(); }
});

test('MV3 a malformed cv is a bad frame, not a login', async () => {
  const { port, close } = await startTestServer({ minClientVersion: 1 });
  try {
    const r = await auth(port, '86');
    assert.notDeepEqual(r, { t: 'ok', for: 'auth' });
    const r2 = await auth(port, -1);
    assert.notDeepEqual(r2, { t: 'ok', for: 'auth' });
  } finally { close(); }
});
