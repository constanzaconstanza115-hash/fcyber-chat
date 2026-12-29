// Audit 2026-12-17: after a relay restart (memory-only store), the first key to use a uuid used to win,
// so anyone who knew a uuid could lock its owner out until the next restart. A sender certificate the
// relay issued before the restart now proves the older binding and takes the uuid back.
import test from 'node:test';
import assert from 'node:assert/strict';
import { createTrust, b64u } from '@chat/protocol';
import { startTestServer, connect, rpc, challengeOf, makeIdentity, type TestIdentity } from './kit.ts';

const SERVER = 'fcyber-chat-relay-v2';
const OK = { t: 'ok', for: 'auth' };
const FAIL = { t: 'error', reason: 'auth_failed' };

const open: { close: () => void }[] = [];
test.afterEach(() => { for (const c of open.splice(0)) try { c.close(); } catch { /* already closed */ } });

async function auth(port: number, id: TestIdentity, sc?: Buffer) {
  const c = await connect(port);
  open.push(c);
  const frame: Record<string, string> = { t: 'auth', ik: b64u(id.ik), uuid: id.uuid, sig: b64u(id.sign(SERVER, challengeOf(c))) };
  if (sc) frame.sc = b64u(sc);
  const r = await rpc(c, frame);
  return { c, r };
}

async function certOf(port: number, id: TestIdentity): Promise<Buffer> {
  const { c, r } = await auth(port, id);
  assert.deepEqual(r, OK);
  const cr = await rpc(c, { t: 'cert' });
  c.close();
  return Buffer.from(cr.cert as string, 'base64url');
}

test('BR1 a pre-restart certificate takes a squatted uuid back; the squatter loses certificate rights', async () => {
  const trust = createTrust();
  let now = 1_000_000_000_000;
  const before = await startTestServer({ trust, clock: () => now });
  const owner = makeIdentity();
  const cert = await certOf(before.port, owner);
  before.close();

  now += 60_000; // relay restarted a minute later: same trust root, empty memory
  const after = await startTestServer({ trust, clock: () => now });
  try {
    const squatter = makeIdentity(owner.uuid); // same uuid, different key
    const s = await auth(after.port, squatter);
    assert.deepEqual(s.r, OK, 'nothing bound yet, so the squatter gets in first');
    assert.deepEqual((await auth(after.port, owner)).r, FAIL, 'without proof the owner is locked out (old behaviour)');
    const o = await auth(after.port, owner, cert);
    assert.deepEqual(o.r, OK, 'the older certificate wins the uuid back');
    o.c.close();
    assert.deepEqual(await rpc(s.c, { t: 'cert' }), FAIL, 'the squatter can no longer get a certificate in that name');
    s.c.close();
    assert.deepEqual((await auth(after.port, squatter)).r, FAIL, 'and cannot authenticate as that uuid again');
  } finally { after.close(); }
});

test('BR2 a certificate does not help a different key, another uuid, or another relay', async () => {
  const trust = createTrust();
  const t = await startTestServer({ trust });
  const other = await startTestServer(); // different trust root
  try {
    const a = makeIdentity();
    const certA = await certOf(t.port, a);
    const b = makeIdentity(a.uuid);
    assert.deepEqual((await auth(t.port, b, certA)).r, FAIL, "someone else's certificate proves nothing for another key");
    const foreign = await certOf(other.port, a);
    const c = makeIdentity(a.uuid);
    assert.deepEqual((await auth(t.port, c, foreign)).r, FAIL, "another relay's certificate is ignored");
    assert.deepEqual((await auth(t.port, a, Buffer.from('garbage'))).r, OK, 'a bad certificate is ignored, normal auth still works');
  } finally { t.close(); other.close(); }
});

// Audit 16 (2026-12-28): the proof used to count only while the certificate was still valid (24 h),
// so a phone that was off for a day had nothing left to prove its older binding with.
test('BR3 an EXPIRED certificate still proves the older binding (up to 180 days), never a future or too-old one', async () => {
  const trust = createTrust();
  let now = 1_000_000_000_000;
  const DAY = 24 * 3600_000;
  const before = await startTestServer({ trust, clock: () => now });
  const owner = makeIdentity();
  const cert = await certOf(before.port, owner);
  before.close();

  now += 10 * DAY; // the phone was off for 10 days; the certificate expired 9 days ago; the relay restarted
  const after = await startTestServer({ trust, clock: () => now });
  try {
    const squatter = makeIdentity(owner.uuid);
    const s = await auth(after.port, squatter);
    assert.deepEqual(s.r, OK, 'the squatter claims the uuid first');
    const o = await auth(after.port, owner, cert);
    assert.deepEqual(o.r, OK, 'the expired but older certificate still wins the uuid back');
    o.c.close();
    s.c.close();
    assert.deepEqual((await auth(after.port, squatter)).r, FAIL, 'the squatter is out');
  } finally { after.close(); }

  now += 200 * DAY; // far past MAX_CERT_PROOF_AGE_MS
  const later = await startTestServer({ trust, clock: () => now });
  try {
    const squatter = makeIdentity(owner.uuid);
    assert.deepEqual((await auth(later.port, squatter)).r, OK);
    assert.deepEqual((await auth(later.port, owner, cert)).r, FAIL, 'a certificate older than 180 days proves nothing');
  } finally { later.close(); }

  // A certificate "issued" in the future (relay clock behind the issuer's) proves nothing either.
  let t0 = 2_000_000_000_000;
  const issuer = await startTestServer({ trust, clock: () => t0 });
  const owner2 = makeIdentity();
  const futureCert = await certOf(issuer.port, owner2);
  issuer.close();
  const behind = await startTestServer({ trust, clock: () => t0 - 3600_000 });
  try {
    assert.deepEqual((await auth(behind.port, makeIdentity(owner2.uuid))).r, OK);
    assert.deepEqual((await auth(behind.port, owner2, futureCert)).r, FAIL, 'a certificate from the future is ignored');
  } finally { behind.close(); }
});
