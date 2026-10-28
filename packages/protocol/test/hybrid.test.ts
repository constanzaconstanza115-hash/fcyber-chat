// P1.3-first task: hybrid ML-DSA-65 + libsignal signature layer, freshness (timestamp/expiry), safety number.
import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { IdentityKeyPair, PublicKey, Fingerprint } from '@signalapp/libsignal-client';
import {
  PQ, CTX_BUNDLE, newPqIdentity, signHybridBundle, verifyHybridBundle, bundleSignedBytes, bundleHash, signRotation, verifyRotation,
  hybridSafetyNumber, createAccount, makeBundle, startSession, serializeBundle, parseBundle, ChatError,
  BUNDLE_DEFAULT_TTL_MS, BUNDLE_MAX_LIFETIME_MS, CLOCK_SKEW_MS, type HybridBundle, type HybridIdentity,
} from '../src/index.ts';
import { clone, bobWithBundle, send, recv } from './kit.ts';

const b64u = (b: Uint8Array) => Buffer.from(b).toString('base64url');
const jwk = (pub: Uint8Array, seed?: Uint8Array) => ({ kty: 'AKP', alg: 'ML-DSA-65', pub: b64u(pub), ...(seed ? { priv: b64u(seed) } : {}) });
const HOUR = 3600_000;

// ---------------- primitive checks ----------------
test('K0 parameter sizes match FIPS 204 ML-DSA-65', () => {
  assert.equal(PQ.lengths.publicKey, 1952);
  assert.equal(PQ.lengths.secretKey, 4032);
  assert.equal(PQ.lengths.signature, 3309);
  assert.equal(PQ.lengths.seed, 32);
});

test('K1/K2 interop with OpenSSL (independent implementation inside Node), both directions', () => {
  for (let i = 0; i < 3; i++) {
    const seed = crypto.randomBytes(32);
    const { secretKey, publicKey } = PQ.keygen(seed);
    const sslPriv = crypto.createPrivateKey({ key: jwk(publicKey, seed) as never, format: 'jwk' });
    const sslPub = crypto.createPublicKey({ key: jwk(publicKey) as never, format: 'jwk' });
    assert.equal(crypto.createPublicKey(sslPriv).export({ format: 'jwk' }).pub, b64u(publicKey));
    const msg = crypto.randomBytes(1 + crypto.randomInt(500));
    const s1 = PQ.sign(msg, secretKey);
    assert.equal(crypto.verify(null, msg, sslPub, s1), true);
    const s2 = crypto.sign(null, msg, sslPriv);
    assert.equal(PQ.verify(s2, msg, publicKey), true);
    const bad = Buffer.from(msg); bad[0] ^= 1;
    assert.equal(crypto.verify(null, bad, sslPub, s1), false);
    assert.equal(PQ.verify(s2, bad, publicKey), false);
  }
});

test('K3 context separation', () => {
  const { secretKey, publicKey } = PQ.keygen(crypto.randomBytes(32));
  const msg = Buffer.from('m');
  const s = PQ.sign(msg, secretKey, { context: Buffer.from('a') });
  assert.equal(PQ.verify(s, msg, publicKey, { context: Buffer.from('a') }), true);
  assert.equal(PQ.verify(s, msg, publicKey, { context: Buffer.from('b') }), false);
  assert.equal(PQ.verify(s, msg, publicKey), false);
});

// ---------------- hybrid bundle ----------------
test('H1 hybrid bundle verifies; pinned identity accepted', async () => {
  const { w } = await bobWithBundle();
  assert.deepEqual(verifyHybridBundle(w), { ok: true });
  assert.deepEqual(verifyHybridBundle(w, { pinned: { ik: w.ik, pqik: w.pqik } }), { ok: true });
});

test('H2 flip one bit in the classical signature => reject (every byte)', async () => {
  const { w } = await bobWithBundle();
  let accepted = 0;
  for (let i = 0; i < w.sigC.length; i++) { const x = clone(w); x.sigC[i]! ^= 1; if (verifyHybridBundle(x).ok) accepted++; }
  assert.equal(accepted, 0);
});

test('H2b flip one bit in the ML-DSA signature => reject (every byte of 3309)', async () => {
  const { w } = await bobWithBundle();
  let accepted = 0;
  for (let i = 0; i < w.sigPQ.length; i++) { const x = clone(w); x.sigPQ[i]! ^= 1 << (i % 8); if (verifyHybridBundle(x).ok) accepted++; }
  assert.equal(accepted, 0);
});

test('H3 tampering with any bundle field (including iat/exp) => reject', async () => {
  const { w } = await bobWithBundle();
  for (const k of ['ik', 'pqik', 'pk', 'spk', 'spkSig', 'kpk', 'kpkSig'] as const) {
    const x = clone(w); x[k][x[k].length >> 1]! ^= 1;
    assert.equal(verifyHybridBundle(x).ok, false, 'field ' + k);
  }
  const nums: [keyof HybridBundle, number | string][] = [['reg', w.reg + 1], ['dev', 2], ['uuid', w.uuid.replace(/.$/, 'x')], ['pkId', 99], ['spkId', 99], ['kpkId', 99], ['iat', w.iat + 1], ['exp', w.exp + 1], ['exp', w.exp - 1]];
  for (const [k, v] of nums) {
    const x = clone(w) as unknown as Record<string, unknown>; x[k] = v;
    assert.equal(verifyHybridBundle(x as unknown as HybridBundle).ok, false, 'field ' + k);
  }
});

test('H4 swap-key attacks rejected', async () => {
  const victim = await bobWithBundle();
  const attacker = await bobWithBundle();
  let x = clone(victim.w); x.pqik = attacker.w.pqik;
  assert.equal(verifyHybridBundle(x).ok, false);
  x = clone(victim.w); x.ik = attacker.w.ik; assert.equal(verifyHybridBundle(x).ok, false);
  x = clone(victim.w); x.sigPQ = Buffer.from(attacker.w.sigPQ); assert.equal(verifyHybridBundle(x).ok, false);
  x = clone(victim.w); x.sigC = Buffer.from(attacker.w.sigC); assert.equal(verifyHybridBundle(x).ok, false);
  // attacker re-signs everything with its own keys: a valid bundle, but refused against the pinned victim
  assert.deepEqual(verifyHybridBundle(attacker.w), { ok: true });
  assert.deepEqual(verifyHybridBundle(attacker.w, { pinned: { ik: victim.w.ik, pqik: victim.w.pqik } }), { ok: false, reason: 'identity_mismatch' });
  // only the PQ key differs from the pinned pair
  assert.equal(verifyHybridBundle(victim.w, { pinned: { ik: victim.w.ik, pqik: attacker.w.pqik } }).ok, false);
  // only the classical key differs from the pinned pair
  assert.equal(verifyHybridBundle(victim.w, { pinned: { ik: attacker.w.ik, pqik: victim.w.pqik } }).ok, false);
});

test('H5 downgrade / malformed: missing, empty, truncated or wrong-length signatures rejected, never throws', async () => {
  const { w } = await bobWithBundle();
  const muts: ((x: Record<string, unknown>) => void)[] = [
    (x) => { delete x.sigPQ; }, (x) => { x.sigPQ = Buffer.alloc(0); }, (x) => { x.sigPQ = (x.sigPQ as Buffer).subarray(0, 3308); },
    (x) => { x.sigPQ = Buffer.alloc(3309); }, (x) => { delete x.sigC; }, (x) => { x.sigC = Buffer.alloc(0); },
    (x) => { x.pqik = (x.pqik as Buffer).subarray(0, 100); }, (x) => { x.pqik = null; }, (x) => { x.ik = Buffer.alloc(33); },
    (x) => { x.iat = 'now'; }, (x) => { x.exp = NaN; }, (x) => { x.iat = -1; }, (x) => { x.exp = 1.5; },
  ];
  for (const mut of muts) { const x = clone(w) as unknown as Record<string, unknown>; mut(x); assert.equal(verifyHybridBundle(x as unknown as HybridBundle).ok, false); }
  assert.equal(verifyHybridBundle(null).ok, false);
  assert.equal(verifyHybridBundle({} as HybridBundle).ok, false);
});

test('H5b wrong-context ML-DSA signature over the right bytes is refused', async () => {
  const { w } = await bobWithBundle();
  const bob = createAccount();
  const w2 = await makeBundle(bob);
  const m = bundleSignedBytes(w2);
  const x = clone(w2);
  x.sigPQ = Buffer.from(PQ.sign(m, bob.identity.pq.secretKey, { context: Buffer.from('other-context') }));
  assert.equal(verifyHybridBundle(x).ok, false);
  x.sigPQ = Buffer.from(PQ.sign(m, bob.identity.pq.secretKey, { context: CTX_BUNDLE }));
  assert.equal(verifyHybridBundle(x).ok, true);
  void w;
});

// ---------------- freshness: timestamp and expiry ----------------
test('F1 default window: iat = now, exp = now + 24 h; accepted inside, rejected after expiry', async () => {
  const t0 = 1_800_000_000_000;
  const { w } = await bobWithBundle(t0);
  assert.equal(w.iat, t0);
  assert.equal(w.exp, t0 + BUNDLE_DEFAULT_TTL_MS);
  assert.deepEqual(verifyHybridBundle(w, { now: t0 }), { ok: true });
  assert.deepEqual(verifyHybridBundle(w, { now: t0 + 12 * HOUR }), { ok: true });
  assert.deepEqual(verifyHybridBundle(w, { now: w.exp - 1 }), { ok: true });
  assert.deepEqual(verifyHybridBundle(w, { now: w.exp }), { ok: false, reason: 'expired' });
  assert.deepEqual(verifyHybridBundle(w, { now: w.exp + 7 * 24 * HOUR }), { ok: false, reason: 'expired' });
});

test('F2 bundle from the future is refused (beyond the 5 min clock-skew allowance)', async () => {
  const t0 = 1_800_000_000_000;
  const { w } = await bobWithBundle(t0);
  assert.deepEqual(verifyHybridBundle(w, { now: t0 - CLOCK_SKEW_MS }), { ok: true }, 'exactly at the allowance');
  assert.deepEqual(verifyHybridBundle(w, { now: t0 - CLOCK_SKEW_MS - 1 }), { ok: false, reason: 'not_yet_valid' });
  assert.deepEqual(verifyHybridBundle(w, { now: t0 - 3 * HOUR }), { ok: false, reason: 'not_yet_valid' });
});

test('F3 absurdly long validity (exp - iat > 7 days) and inverted windows are refused even with valid signatures', async () => {
  const t0 = 1_800_000_000_000;
  const a = createAccount();
  const long = await makeBundle(a, { now: t0, ttlMs: BUNDLE_MAX_LIFETIME_MS + 1 });
  assert.deepEqual(verifyHybridBundle(long, { now: t0 + 1 }), { ok: false, reason: 'bad_validity_window' });
  const edge = await makeBundle(createAccount(), { now: t0, ttlMs: BUNDLE_MAX_LIFETIME_MS });
  assert.deepEqual(verifyHybridBundle(edge, { now: t0 + 1 }), { ok: true });
  const zero = await makeBundle(createAccount(), { now: t0, ttlMs: 0 });
  assert.deepEqual(verifyHybridBundle(zero, { now: t0 }), { ok: false, reason: 'bad_validity_window' });
  const neg = await makeBundle(createAccount(), { now: t0, ttlMs: -HOUR });
  assert.deepEqual(verifyHybridBundle(neg, { now: t0 }), { ok: false, reason: 'bad_validity_window' });
});

test('F4 an attacker cannot extend or move the window without breaking BOTH signatures', async () => {
  const t0 = 1_800_000_000_000;
  const { w } = await bobWithBundle(t0);
  const later = t0 + 3 * 24 * HOUR; // the real bundle expired long ago
  const x = clone(w); x.exp = later + HOUR; x.iat = later;
  assert.deepEqual(verifyHybridBundle(x, { now: later }), { ok: false, reason: 'bad_signature' });
  // also with only one of the two signatures re-made by an attacker who owns neither key: still false
  const y = clone(w); y.exp += HOUR;
  assert.equal(verifyHybridBundle(y, { now: t0 }).ok, false);
});

test('F5 rollback: a pinned contact refuses an older (stale but unexpired) bundle than the newest it has seen', async () => {
  const t0 = 1_800_000_000_000;
  const bob = createAccount();
  const old = await makeBundle(bob, { now: t0, ids: { pk: 1, spk: 1, kpk: 1 } });
  const fresh = await makeBundle(bob, { now: t0 + HOUR, ids: { pk: 2, spk: 2, kpk: 2 } });
  const pinned = { ik: fresh.ik, pqik: fresh.pqik, lastIat: fresh.iat };
  assert.deepEqual(verifyHybridBundle(fresh, { now: t0 + HOUR, pinned }), { ok: true });
  assert.deepEqual(verifyHybridBundle(old, { now: t0 + HOUR, pinned }), { ok: false, reason: 'rollback' });
  assert.deepEqual(verifyHybridBundle(old, { now: t0 + HOUR, pinned: { ik: old.ik, pqik: old.pqik } }), { ok: true }, 'without lastIat the older one is fine');
});

test('F6 startSession (the gate) rejects stale, future and tampered bundles before libsignal sees them; fresh one works', async () => {
  const t0 = 1_800_000_000_000;
  const alice = createAccount();
  const { w } = await bobWithBundle(t0);
  await assert.rejects(() => startSession(alice, w, { now: w.exp + 1 }), (e: unknown) => e instanceof ChatError && e.code === 'hybrid_verify_failed:expired');
  await assert.rejects(() => startSession(alice, w, { now: t0 - 2 * HOUR }), (e: unknown) => e instanceof ChatError && e.code === 'hybrid_verify_failed:not_yet_valid');
  assert.equal(alice.stores.session.m.size, 0, 'no session was created');
  const bad = clone(w); bad.spk[3]! ^= 1;
  await assert.rejects(() => startSession(alice, bad, { now: t0 }), /hybrid_verify_failed/);
  assert.equal(alice.stores.session.m.size, 0);
  await startSession(alice, w, { now: t0 });
  assert.equal(alice.stores.session.m.size, 1);
});

test('F7 rotation statement carries a timestamp: stale and future ones refused', () => {
  const t0 = 1_800_000_000_000;
  const mk = (): HybridIdentity => ({ classical: IdentityKeyPair.generate(), pq: newPqIdentity() });
  const oldId = mk(), newId = mk();
  const r = signRotation(oldId, newId, t0);
  assert.deepEqual(verifyRotation(r, { now: t0 }), { ok: true });
  assert.deepEqual(verifyRotation(r, { now: t0 + 31 * 24 * HOUR }), { ok: false, reason: 'expired' });
  assert.deepEqual(verifyRotation(r, { now: t0 - HOUR }), { ok: false, reason: 'not_yet_valid' });
  const moved = { ...r, iat: r.iat + 1000 };
  assert.deepEqual(verifyRotation(moved, { now: t0 + 2000 }), { ok: false, reason: 'bad_signature' });
});

// ---------------- identity change statement ----------------
test('H6 identity-key change statement needs all four signatures', () => {
  const mk = (): HybridIdentity => ({ classical: IdentityKeyPair.generate(), pq: newPqIdentity() });
  const oldId = mk(), newId = mk();
  const r = signRotation(oldId, newId);
  const pinnedOld = { ik: r.oldK.ik, pqik: r.oldK.pqik };
  assert.deepEqual(verifyRotation(r, { pinnedOld }), { ok: true });
  const cl = () => ({ ...r, oldSig: { c: Buffer.from(r.oldSig.c), pq: Buffer.from(r.oldSig.pq) }, newSig: { c: Buffer.from(r.newSig.c), pq: Buffer.from(r.newSig.pq) } });
  for (const [who, part] of [['oldSig', 'c'], ['oldSig', 'pq'], ['newSig', 'c'], ['newSig', 'pq']] as const) {
    const x = cl(); x[who][part][5]! ^= 1;
    assert.equal(verifyRotation(x, { pinnedOld }).ok, false, who + '.' + part);
  }
  assert.equal(verifyRotation(signRotation(mk(), newId), { pinnedOld }).ok, false);
  const forged = signRotation(mk(), newId);
  forged.oldK = r.oldK; // claim to be the victim's old key
  assert.equal(verifyRotation(forged, { pinnedOld }).ok, false);
});

// ---------------- integration ----------------
test('H7 verified hybrid bundle -> PQXDH session works end to end', async () => {
  const alice = createAccount();
  const { bob, w } = await bobWithBundle();
  await startSession(alice, w);
  const m = await send(alice, bob, 'hybrid ok');
  assert.equal(m.type, 'prekey');
  assert.equal((await recv(bob, alice, m)).toString(), 'hybrid ok');
});

test('H7b wire format round trip, strict parsing, hash covers signatures', async () => {
  const { w } = await bobWithBundle();
  const bytes = serializeBundle(w);
  const back = parseBundle(bytes);
  assert.ok(back);
  assert.deepEqual(verifyHybridBundle(back), { ok: true });
  assert.ok(bundleHash(back).equals(bundleHash(w)));
  const x = clone(w); x.sigC[0]! ^= 1;
  assert.ok(!bundleHash(x).equals(bundleHash(w)));
  const bad = ['', '{}', 'null', '[]', '{"v":1}', 'not json', JSON.stringify({ ...JSON.parse(bytes.toString()), uuid: 'nope' }),
    JSON.stringify({ ...JSON.parse(bytes.toString()), iat: '1' }), JSON.stringify({ ...JSON.parse(bytes.toString()), sig_pq: 'AAAA' })];
  for (const s of bad) assert.equal(parseBundle(Buffer.from(s)), null, s.slice(0, 30));
  assert.equal(parseBundle(Buffer.alloc(40_000, 0x20)), null);
  // non-canonical base64url (extra padding char) refused
  assert.equal(parseBundle(Buffer.from(bytes.toString().replace(/"ik":"([^"]+)"/, '"ik":"$1="'))), null);
});

// ---------------- safety number ----------------
test('H8 safety number covers the ML-DSA public key', () => {
  const mk = (id: string) => ({ id, cl: IdentityKeyPair.generate(), pq: newPqIdentity() });
  const A = mk('alice-id'), B = mk('bob-id'), C = mk('carol-id');
  const view = (l: ReturnType<typeof mk>, r: ReturnType<typeof mk>, rpq: Uint8Array = r.pq.publicKey) =>
    hybridSafetyNumber({ id: Buffer.from(l.id), ik: l.cl.publicKey, pqik: l.pq.publicKey }, { id: Buffer.from(r.id), ik: r.cl.publicKey, pqik: rpq });
  const ab = view(A, B), ba = view(B, A);
  assert.equal(ab.hybrid, ba.hybrid);
  assert.equal(ab.classical, ba.classical);
  assert.notEqual(view(A, C).hybrid, ab.hybrid);
  const swapped = view(A, B, newPqIdentity().publicKey);
  assert.equal(swapped.classical, ab.classical);
  assert.notEqual(swapped.hybrid, ab.hybrid, 'PQ key change is visible in the hybrid safety number');
  assert.match(ab.hybrid, /^\d{5}( \d{5}){5}$/);
});

test('H9 libsignal Fingerprint parameters (5200 iterations) reproduce the published upstream test vector', () => {
  // Source: Signal NumericFingerprintGenerator unit test vector (identity keys and e164 identifiers below),
  // expected 60-digit displayable string. Matching it proves iterations=5200 is what upstream uses; the
  // version argument (1 or 2) changes only the scannable encoding, not the digits.
  const A = PublicKey.deserialize(Buffer.from('0506863bc66d02b40d27b8d49ca7c09e9239236f9d7d25d6fcca5ce13c7064d868', 'hex'));
  const B = PublicKey.deserialize(Buffer.from('05f781b6fb32fed9ba1cf2de978d4d5da28dc34046ae814402b5c0dbd96fda907b', 'hex'));
  const expected = '300354477692869396892869876765458257569162576843440918079131';
  for (const version of [1, 2]) {
    const f = Fingerprint.new(5200, version, Buffer.from('+14152222222'), A, Buffer.from('+14153333333'), B);
    assert.equal(f.displayableFingerprint().toString(), expected, 'version ' + version);
    const g = Fingerprint.new(5200, version, Buffer.from('+14153333333'), B, Buffer.from('+14152222222'), A);
    assert.equal(g.displayableFingerprint().toString(), expected, 'symmetric');
    assert.equal(f.scannableFingerprint().compare(g.scannableFingerprint()), true);
  }
  const other = Fingerprint.new(1024, 2, Buffer.from('+14152222222'), A, Buffer.from('+14153333333'), B).displayableFingerprint().toString();
  assert.notEqual(other, expected, 'a different iteration count gives different digits');
});
