import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { IdentityKeyPair, processPreKeyBundle, PreKeyBundle, PublicKey, KEMPublicKey } from '@signalapp/libsignal-client';
import {
  PQ, newPqIdentity, signHybridBundle, verifyHybridBundle, signRotation, verifyRotation,
  hybridSafetyNumber, CTX_BUNDLE,
} from './hybrid.mjs';
import { makeParty, makeBundle } from './party.mjs';
import { send, recv } from './e1_common.mjs';

const b64u = (b) => Buffer.from(b).toString('base64url');
const jwk = (pub, seed) => ({ kty: 'AKP', alg: 'ML-DSA-65', pub: b64u(pub), ...(seed ? { priv: b64u(seed) } : {}) });

// ---------------- KAT-style checks ----------------
// Official NIST ACVP vectors could not be downloaded (no network, owner approval A4 not given):
// NOT RUN. Replacement evidence: cross-implementation interop against OpenSSL 3.5.x (a separate,
// independent C implementation shipped inside Node 24) in both directions, plus seed->key equality.
test('K0 parameter sizes match FIPS 204 ML-DSA-65', () => {
  assert.equal(PQ.lengths.publicKey, 1952);
  assert.equal(PQ.lengths.secretKey, 4032);
  assert.equal(PQ.lengths.signature, 3309);
  assert.equal(PQ.lengths.seed, 32);
  assert.equal(PQ.securityLevel, 192);
});

test('K1 deterministic keygen from seed: noble public key == OpenSSL public key for the same seed', () => {
  for (let i = 0; i < 5; i++) {
    const seed = crypto.randomBytes(32);
    const { publicKey } = PQ.keygen(seed);
    const k = crypto.createPrivateKey({ key: { kty: 'AKP', alg: 'ML-DSA-65', priv: b64u(seed), pub: b64u(publicKey) }, format: 'jwk' });
    const exported = crypto.createPublicKey(k).export({ format: 'jwk' });
    assert.equal(exported.pub, b64u(publicKey));
  }
  // fixed all-zero seed also agrees (reproducible case)
  const seed = Buffer.alloc(32);
  const { publicKey } = PQ.keygen(seed);
  const k = crypto.createPrivateKey({ key: { kty: 'AKP', alg: 'ML-DSA-65', priv: b64u(seed), pub: b64u(publicKey) }, format: 'jwk' });
  assert.equal(crypto.createPublicKey(k).export({ format: 'jwk' }).pub, b64u(publicKey));
  console.log('# K1 zero-seed ML-DSA-65 public key SHA-256 =', crypto.createHash('sha256').update(publicKey).digest('hex'));
});

test('K2 interop: noble signature verifies in OpenSSL; OpenSSL signature verifies in noble', () => {
  for (let i = 0; i < 5; i++) {
    const seed = crypto.randomBytes(32);
    const { secretKey, publicKey } = PQ.keygen(seed);
    const msg = crypto.randomBytes(1 + crypto.randomInt(500));
    const sslPriv = crypto.createPrivateKey({ key: jwk(publicKey, seed), format: 'jwk' });
    const sslPub = crypto.createPublicKey({ key: jwk(publicKey), format: 'jwk' });
    // noble -> OpenSSL
    const s1 = PQ.sign(msg, secretKey);
    assert.equal(s1.length, 3309);
    assert.equal(crypto.verify(null, msg, sslPub, s1), true);
    // OpenSSL -> noble
    const s2 = crypto.sign(null, msg, sslPriv);
    assert.equal(s2.length, 3309);
    assert.equal(PQ.verify(s2, msg, publicKey), true);
    // negative controls on both sides
    const bad = Buffer.from(msg); bad[0] ^= 1;
    assert.equal(crypto.verify(null, bad, sslPub, s1), false);
    assert.equal(PQ.verify(s2, bad, publicKey), false);
  }
});

test('K3 context separation: signature made with one context is rejected under another', () => {
  const { secretKey, publicKey } = PQ.keygen(crypto.randomBytes(32));
  const msg = Buffer.from('m');
  const s = PQ.sign(msg, secretKey, { context: Buffer.from('a') });
  assert.equal(PQ.verify(s, msg, publicKey, { context: Buffer.from('a') }), true);
  assert.equal(PQ.verify(s, msg, publicKey, { context: Buffer.from('b') }), false);
  assert.equal(PQ.verify(s, msg, publicKey), false);
});

// ---------------- hybrid bundle layer ----------------
async function bobWithBundle() {
  const bob = makeParty('bob');
  const pq = newPqIdentity();
  const { bundle, parts } = await makeBundle(bob);
  const w = signHybridBundle(bob, parts, pq);
  return { bob, pq, bundle, parts, w };
}
const clone = (w) => ({ ...w, ik: Buffer.from(w.ik), pqik: Buffer.from(w.pqik), pk: Buffer.from(w.pk), spk: Buffer.from(w.spk), spkSig: Buffer.from(w.spkSig),
  kpk: Buffer.from(w.kpk), kpkSig: Buffer.from(w.kpkSig), sigC: Buffer.from(w.sigC), sigPQ: Buffer.from(w.sigPQ) });

test('H1 hybrid bundle verifies; pinned identity accepted', async () => {
  const { w } = await bobWithBundle();
  assert.deepEqual(verifyHybridBundle(w), { ok: true });
  assert.deepEqual(verifyHybridBundle(w, { ik: w.ik, pqik: w.pqik }), { ok: true });
});

test('H2 flip one bit in the classical signature => reject (every byte)', async () => {
  const { w } = await bobWithBundle();
  let accepted = 0;
  for (let i = 0; i < w.sigC.length; i++) { const x = clone(w); x.sigC[i] ^= 1; if (verifyHybridBundle(x).ok) accepted++; }
  assert.equal(accepted, 0);
});

test('H2b flip one bit in the ML-DSA signature => reject (every byte of 3309)', async () => {
  const { w } = await bobWithBundle();
  let accepted = 0;
  for (let i = 0; i < w.sigPQ.length; i++) { const x = clone(w); x.sigPQ[i] ^= 1 << (i % 8); if (verifyHybridBundle(x).ok) accepted++; }
  assert.equal(accepted, 0);
});

test('H3 tampering with any bundle field => reject', async () => {
  const { w } = await bobWithBundle();
  const flip = (k) => { const x = clone(w); x[k][x[k].length >> 1] ^= 1; return x; };
  for (const k of ['ik', 'pqik', 'pk', 'spk', 'spkSig', 'kpk', 'kpkSig']) {
    assert.equal(verifyHybridBundle(flip(k)).ok, false, 'field ' + k);
  }
  for (const [k, v] of [['reg', w.reg + 1], ['dev', 2], ['uuid', w.uuid.replace(/.$/, 'x')], ['pkId', 99], ['spkId', 99], ['kpkId', 99]]) {
    const x = clone(w); x[k] = v;
    assert.equal(verifyHybridBundle(x).ok, false, 'field ' + k);
  }
});

test('H4 swap-key attacks rejected', async () => {
  const victim = await bobWithBundle();
  const attacker = await bobWithBundle();
  // (a) victim bundle but attacker ML-DSA key substituted (attacker signs PQ part validly)
  let x = clone(victim.w); x.pqik = attacker.pq.publicKey;
  x.sigPQ = Buffer.from(PQ.sign(Buffer.from('anything'), attacker.pq.secretKey, { context: CTX_BUNDLE }));
  assert.equal(verifyHybridBundle(x).ok, false);
  // (b) victim bundle but attacker classical identity key substituted
  x = clone(victim.w); x.ik = attacker.w.ik; assert.equal(verifyHybridBundle(x).ok, false);
  // (c) mix and match: victim's bundle with attacker's PQ signature / attacker's classical signature
  x = clone(victim.w); x.sigPQ = Buffer.from(attacker.w.sigPQ); assert.equal(verifyHybridBundle(x).ok, false);
  x = clone(victim.w); x.sigC = Buffer.from(attacker.w.sigC); assert.equal(verifyHybridBundle(x).ok, false);
  // (d) attacker re-signs everything with its own keys: valid as a bundle, but refused against the pinned victim identity
  assert.deepEqual(verifyHybridBundle(attacker.w), { ok: true });
  assert.deepEqual(verifyHybridBundle(attacker.w, { ik: victim.w.ik, pqik: victim.w.pqik }), { ok: false, reason: 'identity_mismatch' });
  // (e) only the PQ key differs from the pinned pair
  const half = clone(victim.w); // same classical, different PQ identity re-signed by classical key of victim is impossible without victim classical sk
  assert.equal(verifyHybridBundle(half, { ik: victim.w.ik, pqik: attacker.pq.publicKey }).ok, false);
});

test('H5 downgrade / malformed: missing, empty, truncated or wrong-length signatures rejected', async () => {
  const { w } = await bobWithBundle();
  for (const mut of [
    (x) => { delete x.sigPQ; }, (x) => { x.sigPQ = Buffer.alloc(0); }, (x) => { x.sigPQ = x.sigPQ.subarray(0, 3308); },
    (x) => { x.sigPQ = Buffer.alloc(3309); }, (x) => { delete x.sigC; }, (x) => { x.sigC = Buffer.alloc(0); },
    (x) => { x.pqik = x.pqik.subarray(0, 100); }, (x) => { x.pqik = null; }, (x) => { x.ik = Buffer.alloc(33); },
  ]) { const x = clone(w); mut(x); assert.equal(verifyHybridBundle(x).ok, false); }
  assert.equal(verifyHybridBundle(null).ok, false);
  assert.equal(verifyHybridBundle({}).ok, false);
});

test('H5b wrong-context ML-DSA signature over the right bytes is refused', async () => {
  const bob = makeParty('bob'); const pq = newPqIdentity();
  const { parts } = await makeBundle(bob);
  const w = signHybridBundle(bob, parts, pq);
  const { bundleSignedBytes } = await import('./hybrid.mjs');
  const m = bundleSignedBytes(w);
  const x = clone(w);
  x.sigPQ = Buffer.from(PQ.sign(m, pq.secretKey, { context: Buffer.from('other-context') }));
  assert.equal(verifyHybridBundle(x).ok, false);
  x.sigPQ = Buffer.from(PQ.sign(m, pq.secretKey, { context: CTX_BUNDLE }));
  assert.equal(verifyHybridBundle(x).ok, true);
});

test('H6 identity-key change statement needs all four signatures', () => {
  const mk = () => ({ classical: IdentityKeyPair.generate(), pq: newPqIdentity() });
  const oldId = mk(), newId = mk();
  const r = signRotation(oldId, newId);
  const pinnedOld = { ik: r.oldK.ik, pqik: r.oldK.pqik };
  assert.deepEqual(verifyRotation(r, pinnedOld), { ok: true });
  const cl = () => ({ ...r, oldSig: { c: Buffer.from(r.oldSig.c), pq: Buffer.from(r.oldSig.pq) }, newSig: { c: Buffer.from(r.newSig.c), pq: Buffer.from(r.newSig.pq) } });
  for (const [who, part] of [['oldSig', 'c'], ['oldSig', 'pq'], ['newSig', 'c'], ['newSig', 'pq']]) {
    const x = cl(); x[who][part][5] ^= 1;
    assert.equal(verifyRotation(x, pinnedOld).ok, false, who + '.' + part);
  }
  // statement from a different old identity does not match the pinned one
  const other = signRotation(mk(), newId);
  assert.equal(verifyRotation(other, pinnedOld).ok, false);
  // attacker cannot rotate a victim: signs with own old keys only
  const atk = mk();
  const forged = signRotation(atk, newId);
  forged.oldK = r.oldK; // claim to be the victim's old key
  assert.equal(verifyRotation(forged, pinnedOld).ok, false);
});

test('H7 integration: verified hybrid bundle -> libsignal PQXDH session works; tampered bundle never reaches libsignal', async () => {
  const alice = makeParty('alice');
  const { bob, bundle, w } = await bobWithBundle();
  // transport: wire object, rebuild libsignal bundle from the verified fields
  const wire = clone(w);
  const gate = (x) => {
    const v = verifyHybridBundle(x);
    if (!v.ok) throw new Error('hybrid_verify_failed:' + v.reason);
    return PreKeyBundle.new(x.reg, x.dev, x.pkId, PublicKey.deserialize(x.pk), x.spkId, PublicKey.deserialize(x.spk), x.spkSig,
      PublicKey.deserialize(x.ik), x.kpkId, KEMPublicKey.deserialize(x.kpk), x.kpkSig);
  };
  const tampered = clone(w); tampered.spk[3] ^= 1;
  assert.throws(() => gate(tampered), /hybrid_verify_failed/);
  const lsBundle = gate(wire);
  await processPreKeyBundle(lsBundle, bob.address, alice.address, alice.stores.session, alice.stores.identity);
  const m = await send(alice, bob, 'hybrid ok');
  assert.equal((await recv(bob, alice, m)).toString(), 'hybrid ok');
  void bundle;
});

test('H8 safety number covers the ML-DSA public key', () => {
  const A = { id: 'alice-id', cl: IdentityKeyPair.generate(), pq: newPqIdentity() };
  const B = { id: 'bob-id', cl: IdentityKeyPair.generate(), pq: newPqIdentity() };
  const C = { id: 'carol-id', cl: IdentityKeyPair.generate(), pq: newPqIdentity() };
  const view = (l, r, rpq = r.pq.publicKey) => hybridSafetyNumber({ id: l.id, ik: l.cl.publicKey, pqik: l.pq.publicKey }, { id: r.id, ik: r.cl.publicKey, pqik: rpq });
  const ab = view(A, B), ba = view(B, A);
  assert.equal(ab.hybrid, ba.hybrid, 'symmetric');
  assert.equal(ab.classical, ba.classical, 'classical part symmetric');
  assert.notEqual(view(A, C).hybrid, ab.hybrid, 'third identity differs');
  // same classical keys, different ML-DSA key => classical number identical, hybrid number differs
  const swapped = view(A, B, newPqIdentity().publicKey);
  assert.equal(swapped.classical, ab.classical);
  assert.notEqual(swapped.hybrid, ab.hybrid, 'PQ key change is visible in hybrid safety number');
  assert.match(ab.hybrid, /^\d{5}( \d{5}){5}$/);
});

test('K-ACVP official NIST ACVP ML-DSA-65 vectors', { skip: 'NOT RUN: needs download from usnistgov/ACVP-Server (owner approval A4 not given, no network). Replaced by K1-K2 interop against OpenSSL 3.5.5.' }, () => {});
