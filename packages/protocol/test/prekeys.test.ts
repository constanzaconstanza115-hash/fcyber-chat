// Phase 2: prekey pools, last-resort key, rotation, issuing policy, key-request channel.
import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import {
  IssuePolicy, PrekeyManager, addressOf, bundleHash, buildKeyAnswer, buildKeyRequest, createAccount, ctrlOpen, ctrlSeal, decrypt, encrypt,
  KIND_REQ, KIND_RSP, parseBundle, parseKeyAnswer, parseKeyRequest, serializeBundle, startSession, verifyHybridBundle,
  type Account, type HybridBundle,
} from '../src/index.ts';

const NOW = 1_800_000_000_000;
const H = 3600_000, D = 24 * H;

async function owner(cfg = {}, now = NOW) {
  const bob = createAccount();
  const mgr = new PrekeyManager(bob, cfg);
  await mgr.init(now);
  return { bob, mgr };
}
/** Alice (a fresh account) opens a session from `bundle` and sends the first message; Bob decrypts it. */
async function firstMessage(bob: Account, bundle: HybridBundle, now = NOW, text = 'hi') {
  const alice = createAccount();
  await startSession(alice, bundle, { now });
  const c = await encrypt(alice, bob.uuid, Buffer.from(text));
  return { alice, c, plain: () => decrypt(bob, alice.uuid, c.type, c.bytes) };
}

test('K1 default pool: 20 one-time EC + 20 one-time ML-KEM keys, a signed prekey and a last-resort key, memory only', async () => {
  const { bob, mgr } = await owner();
  const s = mgr.stats();
  assert.deepEqual([s.ecAvailable, s.kemAvailable], [20, 20]);
  assert.equal(bob.stores.pre.m.size, 20);
  assert.equal(bob.stores.kyber.m.size, 21, '20 one-time + 1 last-resort');
  assert.ok(bob.stores.kyber.lastResort.has(mgr.lastResortId()));
  const st = mgr.staticBundle();
  assert.equal(st.pk.length, 0, 'the static bundle has no one-time EC key');
  assert.equal(st.pkId, 0);
  assert.equal(st.kpkId, mgr.lastResortId());
  assert.deepEqual(verifyHybridBundle(st, { now: NOW }), { ok: true });
  assert.throws(() => new PrekeyManager(bob, { poolSize: 0 }));
  assert.throws(() => new PrekeyManager(bob, { poolSize: 5, threshold: 6 }));
});

test('K2 every issued bundle takes DISTINCT one-time keys; nothing is issued twice; the 21st falls back to the last-resort key', async () => {
  const { mgr } = await owner();
  const seenEc = new Set<string>(), seenKem = new Set<string>(), idsEc = new Set<number>(), idsKem = new Set<number>();
  for (let i = 0; i < 20; i++) {
    const { bundle, oneTimeEc, oneTimeKem } = mgr.issue(NOW);
    assert.ok(oneTimeEc && oneTimeKem);
    assert.deepEqual(verifyHybridBundle(bundle, { now: NOW }), { ok: true });
    assert.ok(!seenEc.has(bundle.pk.toString('hex')) && !seenKem.has(bundle.kpk.toString('hex')) && !idsEc.has(bundle.pkId) && !idsKem.has(bundle.kpkId));
    seenEc.add(bundle.pk.toString('hex')); seenKem.add(bundle.kpk.toString('hex')); idsEc.add(bundle.pkId); idsKem.add(bundle.kpkId);
    assert.notEqual(bundle.kpkId, mgr.lastResortId());
  }
  assert.equal(mgr.stats().ecAvailable, 0);
  for (let i = 0; i < 3; i++) {
    const { bundle, oneTimeEc, oneTimeKem } = mgr.issue(NOW);
    assert.ok(!oneTimeEc && !oneTimeKem);
    assert.equal(bundle.pk.length, 0);
    assert.equal(bundle.kpkId, mgr.lastResortId());
    assert.deepEqual(verifyHybridBundle(bundle, { now: NOW }), { ok: true });
  }
});

test('K3 one-time keys are single use: removed from the stores after the first message; bookkeeping notices', async () => {
  const { bob, mgr } = await owner({ poolSize: 6, threshold: 2 });
  const i1 = mgr.issue(NOW), i2 = mgr.issue(NOW);
  assert.ok(bob.stores.pre.has(i1.bundle.pkId) && bob.stores.kyber.has(i1.bundle.kpkId));
  const m1 = await firstMessage(bob, i1.bundle);
  assert.equal(Buffer.from(await m1.plain()).toString(), 'hi');
  assert.ok(!bob.stores.pre.has(i1.bundle.pkId), 'EC one-time key gone');
  assert.ok(!bob.stores.kyber.has(i1.bundle.kpkId), 'ML-KEM one-time key gone');
  assert.ok(bob.stores.pre.has(i2.bundle.pkId), 'the other issued key is untouched');
  const r = await mgr.maintain(NOW + 1000);
  assert.equal(mgr.stats().consumed, 2, 'one EC + one ML-KEM consumed');
  assert.equal(mgr.stats().ecIssued, 1);
  assert.equal(r.expired, 0);
  // a second initiator that holds the SAME bundle (the old one-bundle-for-everyone situation) cannot use it any more
  const alice2 = createAccount();
  await startSession(alice2, i1.bundle, { now: NOW });
  const c2 = await encrypt(alice2, bob.uuid, Buffer.from('second'));
  await assert.rejects(decrypt(bob, alice2.uuid, c2.type, c2.bytes));
});

test('K4 empty pool: the last-resort key keeps sessions working both ways, is not deleted, and every first message is accepted only once', async () => {
  const { bob, mgr } = await owner({ poolSize: 2, threshold: 0 });
  mgr.issue(NOW); mgr.issue(NOW); // pool now empty
  const lrId = mgr.lastResortId();
  const firsts = [];
  for (let i = 0; i < 3; i++) {
    const { bundle, oneTimeKem } = mgr.issue(NOW);
    assert.ok(!oneTimeKem);
    const m = await firstMessage(bob, bundle, NOW, 'lr' + i);
    assert.equal(Buffer.from(await m.plain()).toString(), 'lr' + i);
    // the session works in the other direction too
    const back = await encrypt(bob, m.alice.uuid, Buffer.from('reply'));
    assert.equal(Buffer.from(await decrypt(m.alice, bob.uuid, back.type, back.bytes)).toString(), 'reply');
    firsts.push(m);
  }
  assert.ok(bob.stores.kyber.has(lrId), 'last-resort key stays');
  // replay of an already accepted first message, even after the session record is gone (the replay record is the (key, signed prekey, base key) triple)
  for (const m of firsts) {
    bob.stores.session.m.clear();
    await assert.rejects(m.plain());
  }
});

test('K5 replayed first message that used a consumed one-time prekey is rejected (same session and with the session record gone)', async () => {
  const { bob, mgr } = await owner();
  const { bundle } = mgr.issue(NOW);
  const m = await firstMessage(bob, bundle);
  assert.equal(m.c.type, 'prekey');
  assert.equal(Buffer.from(await m.plain()).toString(), 'hi');
  await assert.rejects(m.plain(), 'replay inside the live session');
  bob.stores.session.m.clear(); // an attacker who also made Bob forget the session still gets nothing: the one-time keys are gone
  await assert.rejects(m.plain(), 'replay after the session record is gone');
  assert.equal(bob.stores.session.has(addressOf(m.alice.uuid)), false);
});

test('K6 last-resort replay record: the same (key, signed prekey, base key) is refused, a different base key is fine', async () => {
  const { bob, mgr } = await owner({ poolSize: 1, threshold: 0 });
  const st = mgr.staticBundle();
  const a1 = await firstMessage(bob, st, NOW, 'one');
  assert.equal(Buffer.from(await a1.plain()).toString(), 'one');
  bob.stores.session.m.clear();
  await assert.rejects(a1.plain());
  const a2 = await firstMessage(bob, st, NOW, 'two'); // same static bundle, new initiator = new base key
  assert.equal(Buffer.from(await a2.plain()).toString(), 'two');
});

test('K7 replenishment: below the threshold the pool is refilled to its size; new keys have new ids', async () => {
  const { bob, mgr } = await owner({ poolSize: 10, threshold: 4 });
  const first = new Set<number>();
  for (let i = 0; i < 6; i++) first.add(mgr.issue(NOW).bundle.pkId);
  assert.equal((await mgr.maintain(NOW)).replenished, 0, '4 left, not below 4');
  first.add(mgr.issue(NOW).bundle.pkId);
  const r = await mgr.maintain(NOW);
  assert.equal(r.replenished, 14, '3 + 3 left, refilled to 10 + 10');
  const s = mgr.stats();
  assert.deepEqual([s.ecAvailable, s.kemAvailable], [10, 10]);
  for (let i = 0; i < 10; i++) assert.ok(!first.has(mgr.issue(NOW).bundle.pkId), 'no id is ever reused');
  assert.ok(bob.stores.pre.m.size >= 10);
});

test('K8 issued keys that are never used are deleted when their bundle has expired', async () => {
  const { bob, mgr } = await owner({ poolSize: 5, threshold: 1, issuedTtlMs: H });
  const { bundle } = mgr.issue(NOW);
  assert.ok(bob.stores.pre.has(bundle.pkId));
  await mgr.maintain(NOW + H - 1);
  assert.ok(bob.stores.pre.has(bundle.pkId));
  const r = await mgr.maintain(NOW + H);
  assert.equal(r.expired, 2);
  assert.ok(!bob.stores.pre.has(bundle.pkId) && !bob.stores.kyber.has(bundle.kpkId));
  assert.equal(mgr.stats().ecIssued, 0);
});

test('K9 rotation: new signed prekey + last-resort key, re-signed bundle with a new iat/exp, old keys kept for the grace period then deleted', async () => {
  const { bob, mgr } = await owner({ rotateMs: 7 * D, graceMs: 2 * D, issuedTtlMs: 2 * D });
  const old = mgr.staticBundle();
  let r = await mgr.maintain(NOW + 6 * D);
  assert.equal(r.rotated, false);
  assert.equal(r.resigned, true, 'half of the 24 h validity is gone: re-signed with the same keys');
  const mid = mgr.staticBundle();
  const oldIssued = mgr.issue(NOW + 6 * D).bundle; // issued just before the rotation, built on the old signed prekey
  assert.equal(mid.spkId, old.spkId);
  assert.ok(mid.iat > old.iat && mid.exp > old.exp);
  const t = NOW + 7 * D;
  r = await mgr.maintain(t);
  assert.equal(r.rotated, true);
  const nu = mgr.staticBundle();
  assert.notEqual(nu.spkId, old.spkId); assert.notEqual(nu.kpkId, old.kpkId);
  assert.notDeepEqual(nu.spk, old.spk); assert.notDeepEqual(nu.kpk, old.kpk);
  assert.equal(nu.iat, t); assert.equal(nu.exp, t + 24 * H);
  assert.deepEqual(verifyHybridBundle(nu, { now: t, pinned: { ik: old.ik, pqik: old.pqik, lastIat: mid.iat } }), { ok: true });
  assert.equal(mgr.stats().rotations, 1);
  // grace: the old signed prekey still decrypts a first message that was prepared against the old bundle
  assert.ok(bob.stores.signed.has(old.spkId) && bob.stores.kyber.has(old.kpkId));
  const m = await firstMessage(bob, oldIssued, NOW + 6 * D);
  assert.equal(Buffer.from(await m.plain()).toString(), 'hi');
  // after the grace period the old keys are gone
  await mgr.maintain(t + 2 * D);
  assert.ok(!bob.stores.signed.has(old.spkId) && !bob.stores.kyber.has(old.kpkId));
  assert.ok(bob.stores.signed.has(nu.spkId) && bob.stores.kyber.has(nu.kpkId));
  // the new last-resort key works
  const m2 = await firstMessage(bob, mgr.staticBundle(), t + 2 * D, 'after rotation');
  assert.equal(Buffer.from(await m2.plain()).toString(), 'after rotation');
});

test('K10 hybrid signature layer after rotation: both signatures verify, stale and rolled-back bundles are rejected, tampering is rejected', async () => {
  const { mgr } = await owner({ rotateMs: 7 * D });
  const old = mgr.staticBundle();
  await mgr.maintain(NOW + 7 * D);
  const nu = mgr.staticBundle();
  const pinned = { ik: nu.ik, pqik: nu.pqik, lastIat: nu.iat };
  assert.deepEqual(verifyHybridBundle(nu, { now: NOW + 7 * D, pinned }), { ok: true });
  assert.deepEqual(verifyHybridBundle(old, { now: NOW + 7 * D, pinned }), { ok: false, reason: 'expired' }, 'old bundle is stale');
  assert.deepEqual(verifyHybridBundle(old, { now: NOW + H, pinned }), { ok: false, reason: 'rollback' }, 'not yet expired but older than the newest seen');
  assert.deepEqual(verifyHybridBundle(nu, { now: NOW + 7 * D + 24 * H }), { ok: false, reason: 'expired' });
  for (const field of ['sigC', 'sigPQ'] as const) {
    const bad = { ...nu, [field]: Buffer.from(nu[field]) } as HybridBundle;
    bad[field][5]! ^= 1;
    assert.equal(verifyHybridBundle(bad, { now: NOW + 7 * D }).ok, false);
  }
  // swapping in the old signed prekey under the new signatures is detected
  assert.equal(verifyHybridBundle({ ...nu, spk: old.spk, spkSig: old.spkSig, spkId: old.spkId }, { now: NOW + 7 * D }).ok, false);
  // the hash that the QR carries changes with the re-signing
  assert.notDeepEqual(bundleHash(old), bundleHash(nu));
});

test('K11 bundle wire format: a bundle without a one-time EC key round-trips; id and key must agree', async () => {
  const { mgr } = await owner();
  const st = mgr.staticBundle();
  const back = parseBundle(serializeBundle(st))!;
  assert.ok(back && back.pk.length === 0 && back.pkId === 0);
  assert.deepEqual(verifyHybridBundle(back, { now: NOW }), { ok: true });
  const j = JSON.parse(serializeBundle(st).toString()) as Record<string, unknown>;
  j.pk_id = 7;
  assert.equal(parseBundle(Buffer.from(JSON.stringify(j))), null, 'empty key with a non-zero id');
  const full = JSON.parse(serializeBundle(mgr.issue(NOW).bundle).toString()) as Record<string, unknown>;
  full.pk_id = 0;
  assert.equal(parseBundle(Buffer.from(JSON.stringify(full))), null, 'key present with id 0');
});

// ---- issuing policy ------------------------------------------------------------------------------------------------
test('K12 policy: a contact gets at most 3 bundles per day, and not faster than one per 2 s', () => {
  const p = new IssuePolicy();
  let granted = 0;
  for (let i = 0; i < 50; i++) { // 50 attempts, 3 s apart
    const t = NOW + i * 3000;
    if (p.check('c1', true, t, 20).ok) { p.record('c1', true, t); granted++; }
  }
  assert.equal(granted, 3);
  assert.deepEqual(p.check('c1', true, NOW + 3000 * 50, 20), { ok: false, reason: 'contact_limit' });
  assert.equal(p.check('c1', true, NOW + D + 1, 20).ok, true, 'the window slides');
  const q = new IssuePolicy();
  q.record('x', true, NOW);
  assert.deepEqual(q.check('x', true, NOW + 500, 20), { ok: false, reason: 'too_fast' });
  assert.equal(q.check('x', true, NOW + 2000, 20).ok, true);
});

test('K13 policy: strangers get 1 per identity, 5 per hour in total, and can never take the pool below the reserve', () => {
  const p = new IssuePolicy();
  let granted = 0;
  for (let i = 0; i < 100; i++) { // 100 different made-up identities in one minute
    const t = NOW + i * 100;
    if (p.check('s' + i, false, t, 20).ok) { p.record('s' + i, false, t); granted++; }
  }
  assert.equal(granted, 5);
  assert.deepEqual(p.check('s200', false, NOW + 10_000, 20), { ok: false, reason: 'stranger_global_limit' });
  assert.equal(p.check('s201', false, NOW + H + 1000, 20).ok, true, 'next hour');
  assert.deepEqual(p.check('s0', false, NOW + H + 1000, 20), { ok: false, reason: 'stranger_limit' }, 'the same identity again within a day');
  const r = new IssuePolicy();
  assert.deepEqual(r.check('z', false, NOW, 5), { ok: false, reason: 'pool_reserved' });
  assert.equal(r.check('z', false, NOW, 6).ok, true);
  assert.equal(r.check('z', true, NOW, 0).ok, true, 'a contact may still use the reserve');
});

test('K14 policy: memory is bounded', () => {
  const p = new IssuePolicy({ maxTracked: 50, strangerGlobalMax: 100000 });
  for (let i = 0; i < 500; i++) p.record('s' + i, false, NOW + i);
  assert.ok((p as unknown as { per: Map<string, number[]> }).per.size <= 50);
});

test('K15 drain attempt against the manager through the policy: 500 requests from 100 identities take at most 5 + 3 bundles', async () => {
  const { mgr } = await owner();
  const p = new IssuePolicy();
  let t = NOW, taken = 0;
  for (let i = 0; i < 500; i++) {
    t += 200;
    const id = 'id' + (i % 100), contact = i % 100 === 0;
    if (p.check(id, contact, t, mgr.stats().ecAvailable).ok) { p.record(id, contact, t); mgr.issue(t); taken++; }
  }
  assert.ok(taken <= 8, 'taken ' + taken);
  assert.ok(mgr.stats().ecAvailable >= 12);
});

// ---- key request channel --------------------------------------------------------------------------------------------
test('K16 control channel: round trip, wrong secret, wrong kind and every flipped byte are rejected', () => {
  const cs = crypto.randomBytes(32);
  const blob = ctrlSeal(cs, KIND_REQ, Buffer.from('hello'));
  assert.equal(ctrlOpen(cs, blob)!.body.toString(), 'hello');
  assert.equal(ctrlOpen(crypto.randomBytes(32), blob), null);
  for (let i = 0; i < blob.length; i++) { const b = Buffer.from(blob); b[i]! ^= 0x01; assert.equal(ctrlOpen(cs, b), null, 'byte ' + i); }
  assert.equal(ctrlOpen(cs, blob.subarray(0, blob.length - 1)), null);
  assert.equal(ctrlOpen(cs, Buffer.alloc(0)), null);
  assert.notDeepEqual(ctrlSeal(cs, KIND_REQ, Buffer.from('hello')), blob, 'fresh nonce each time');
});

test('K17 key request: signed by the asker, bound to the owner; forged, altered or re-targeted requests fail', () => {
  const alice = createAccount(), bob = createAccount(), carol = createAccount();
  const bobIk = bob.identity.classical.publicKey.serialize();
  const reply = crypto.randomBytes(32);
  const { rid, body } = buildKeyRequest(alice, bobIk, reply, NOW);
  const r = parseKeyRequest(body, bobIk)!;
  assert.ok(r && r.uuid === alice.uuid && r.rid.equals(rid) && r.reply.equals(reply) && r.ts === NOW);
  assert.equal(parseKeyRequest(body, carol.identity.classical.publicKey.serialize()), null, 'a request for Bob is not valid at Carol');
  const j = JSON.parse(body.toString()) as Record<string, unknown>;
  assert.equal(parseKeyRequest(Buffer.from(JSON.stringify({ ...j, uuid: carol.uuid })), bobIk), null, 'claiming to be Carol');
  assert.equal(parseKeyRequest(Buffer.from(JSON.stringify({ ...j, ts: NOW + 1 })), bobIk), null);
  assert.equal(parseKeyRequest(Buffer.from(JSON.stringify({ ...j, extra: 1 })), bobIk), null);
  assert.equal(parseKeyRequest(Buffer.from('not json'), bobIk), null);
});

test('K18 key answer: bundle answer and refusal round trip', async () => {
  const { mgr } = await owner();
  const rid = crypto.randomBytes(16);
  const { bundle } = mgr.issue(NOW);
  const a = parseKeyAnswer(buildKeyAnswer(rid, { bundle }))!;
  assert.ok(a.ok && a.rid.equals(rid) && a.bundle.pkId === bundle.pkId);
  const d = parseKeyAnswer(buildKeyAnswer(rid, { reason: 'contact_limit' }))!;
  assert.deepEqual([d.ok, !d.ok && d.reason], [false, 'contact_limit']);
  assert.equal(parseKeyAnswer(Buffer.from('{}')), null);
  assert.equal(KIND_RSP, 2);
});
