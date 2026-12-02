// Owner 2026-12-01: self-hosted TURN for calls. The relay hands authenticated users short-lived
// TURN REST credentials that coturn (use-auth-secret) verifies with the shared secret.
import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { startTestServer, connect, rpc, authenticate, makeIdentity } from './kit.ts';
import { turnCredentials } from '../src/server.ts';

const CFG = { secret: 's3cret-shared-with-coturn', urls: ['turn:203.0.113.7:3478?transport=udp', 'turns:203.0.113.7:443?transport=tcp'] };

test('T1 turn credentials are coturn REST format and expire after ttl', () => {
  const now = 1_700_000_000_000;
  const c = turnCredentials({ ...CFG, ttlSec: 3600 }, now);
  const [exp, rnd] = c.user.split(':');
  assert.equal(Number(exp), now / 1000 + 3600);
  assert.match(rnd!, /^[0-9a-f]{16}$/);
  assert.equal(c.pass, crypto.createHmac('sha1', CFG.secret).update(c.user).digest('base64'));
  assert.notEqual(turnCredentials(CFG, now).user, turnCredentials(CFG, now).user, 'random part differs every time');
});

test('T2 turn needs auth, and no_turn when the server has none', async () => {
  const off = await startTestServer();
  try {
    const c = await connect(off.port);
    assert.deepEqual(await rpc(c, { t: 'turn' }), { t: 'error', reason: 'auth_required' });
    await authenticate(c, makeIdentity());
    assert.deepEqual(await rpc(c, { t: 'turn' }), { t: 'error', reason: 'no_turn' });
    c.close();
  } finally { off.close(); }
});

test('T3 an authenticated user gets the urls and fresh credentials; extra keys are refused', async () => {
  const on = await startTestServer({ turn: CFG });
  try {
    const c = await connect(on.port);
    await authenticate(c, makeIdentity());
    const r = await rpc(c, { t: 'turn' });
    assert.equal(r.t, 'turn');
    assert.equal(r.urls, CFG.urls.join(','));
    assert.equal(r.pass, crypto.createHmac('sha1', CFG.secret).update(String(r.user)).digest('base64'));
    assert.equal(r.ttl, 6 * 3600);
    assert.deepEqual(await rpc(c, { t: 'turn', x: 1 }), { t: 'error', reason: 'bad_message' });
    c.close();
  } finally { on.close(); }
});
