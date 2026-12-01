// Audit step 6 (2026-12-01): hybrid inbox auth -- classical XEdDSA AND ML-DSA-65, pinned per account.
import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { startTestServer, connect, rpc, challengeOf, makeIdentity, type TestIdentity } from './kit.ts';
import { authSignedBytesPq, verifyAuthPq } from '../src/auth.ts';
import { b64u } from '@chat/protocol';

const SERVER = 'fcyber-chat-relay-v2';

function pqKey() {
  const kp = crypto.generateKeyPairSync('ml-dsa-65');
  const raw = kp.publicKey.export({ format: 'der', type: 'spki' }).subarray(22);
  return { raw: Buffer.from(raw), priv: kp.privateKey };
}

async function hybridAuth(port: number, id: TestIdentity, pq: ReturnType<typeof pqKey>, opts: { tamper?: boolean; omitPq?: boolean } = {}) {
  const c = await connect(port);
  const nonce = challengeOf(c);
  const sig = id.sign(SERVER, nonce);
  const frame: Record<string, string> = { t: 'auth', ik: b64u(id.ik), uuid: id.uuid, sig: b64u(sig) };
  if (!opts.omitPq) {
    const pqsig = Buffer.from(crypto.sign(null, authSignedBytesPq(SERVER, id.uuid, id.ik, pq.raw, nonce), pq.priv));
    if (opts.tamper) pqsig[10] ^= 1;
    frame.pqk = b64u(pq.raw);
    frame.pqsig = b64u(pqsig);
  }
  const r = await rpc(c, frame);
  c.close();
  return r;
}

const OK = { t: 'ok', for: 'auth' };
const FAIL = { t: 'error', reason: 'auth_failed' };

test('PQ1 hybrid auth succeeds; afterwards classical-only is refused for that account', async () => {
  const { port, close } = await startTestServer();
  try {
    const id = makeIdentity(); const pq = pqKey();
    assert.deepEqual(await hybridAuth(port, id, pq), OK);
    assert.deepEqual(await hybridAuth(port, id, pq, { omitPq: true }), FAIL, 'pinned: classical alone no longer enough');
    assert.deepEqual(await hybridAuth(port, id, pq), OK, 'still works with both');
  } finally { close(); }
});

test('PQ2 a different ML-DSA key or a bad ML-DSA signature is refused', async () => {
  const { port, close } = await startTestServer();
  try {
    const id = makeIdentity(); const pq = pqKey();
    assert.deepEqual(await hybridAuth(port, id, pq, { tamper: true }), FAIL);
    assert.deepEqual(await hybridAuth(port, id, pq), OK);
    assert.deepEqual(await hybridAuth(port, id, pqKey()), FAIL, 'a quantum forger brings its own pq key: refused once pinned');
  } finally { close(); }
});

test('PQ3 legacy classical-only still works for unpinned accounts, unless the server is strict', async () => {
  const lax = await startTestServer();
  try {
    assert.deepEqual(await hybridAuth(lax.port, makeIdentity(), pqKey(), { omitPq: true }), OK);
  } finally { lax.close(); }
  const strict = await startTestServer({ requirePqAuth: true });
  try {
    assert.deepEqual(await hybridAuth(strict.port, makeIdentity(), pqKey(), { omitPq: true }), FAIL);
    assert.deepEqual(await hybridAuth(strict.port, makeIdentity(), pqKey()), OK);
  } finally { strict.close(); }
});

test('PQ4 the ML-DSA signature is bound to ik, uuid, server name and challenge', () => {
  const id = makeIdentity(); const pq = pqKey(); const ch = crypto.randomBytes(32);
  const s = crypto.sign(null, authSignedBytesPq(SERVER, id.uuid, id.ik, pq.raw, ch), pq.priv);
  assert.ok(verifyAuthPq(SERVER, id.uuid, id.ik, pq.raw, ch, s));
  assert.ok(!verifyAuthPq('other-server', id.uuid, id.ik, pq.raw, ch, s));
  assert.ok(!verifyAuthPq(SERVER, crypto.randomUUID(), id.ik, pq.raw, ch, s));
  assert.ok(!verifyAuthPq(SERVER, id.uuid, makeIdentity().ik, pq.raw, ch, s));
  assert.ok(!verifyAuthPq(SERVER, id.uuid, id.ik, pq.raw, crypto.randomBytes(32), s));
  assert.ok(!verifyAuthPq(SERVER, id.uuid, id.ik, Buffer.alloc(10), ch, s), 'garbage key: false, no throw');
});

test('PQ5 cross-implementation: a BouncyCastle (phone) signature verifies on the server (spec/vectors/inbox_auth_pq.json)', async () => {
  const fs = await import('node:fs');
  const path = await import('node:path');
  const v = JSON.parse(fs.readFileSync(path.join(import.meta.dirname, '..', '..', '..', 'spec', 'vectors', 'inbox_auth_pq.json'), 'utf8'));
  const h = (x: string) => Buffer.from(x, 'hex');
  assert.ok(verifyAuthPq(v.server_name, v.uuid, h(v.ik_hex), h(v.pqk_hex), h(v.challenge_hex), h(v.pqsig_hex)));
  const flipped = h(v.pqsig_hex); flipped[0] ^= 1;
  assert.ok(!verifyAuthPq(v.server_name, v.uuid, h(v.ik_hex), h(v.pqk_hex), h(v.challenge_hex), flipped));
});
