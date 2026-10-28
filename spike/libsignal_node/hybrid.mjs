// E4: hybrid signature layer AROUND libsignal (libsignal itself is not modified).
//   classical: libsignal identity key (Curve25519, XEdDSA-style signature)
//   post-quantum: ML-DSA-65 (FIPS 204) via @noble/post-quantum (MIT, no independent audit)
// A bundle / identity statement is accepted only if BOTH signatures verify over the SAME bytes.
// This composition is OUR design, not Signal's; it needs an independent audit before any claim.
import crypto from 'node:crypto';
import { ml_dsa65 } from '@noble/post-quantum/ml-dsa.js';
import { PublicKey, Fingerprint } from '@signalapp/libsignal-client';

export const PQ = ml_dsa65;
const ctx = (label) => Buffer.from(label, 'utf8'); // FIPS 204 context string = domain separation
export const CTX_BUNDLE = ctx('chat-v1/bundle');
export const CTX_ROTATE = ctx('chat-v1/identity-rotation');

export function newPqIdentity() {
  const seed = crypto.randomBytes(PQ.lengths.seed);
  const { secretKey, publicKey } = PQ.keygen(seed);
  seed.fill(0);
  return { secretKey: Buffer.from(secretKey), publicKey: Buffer.from(publicKey) };
}

// ---- canonical encoding (length-prefixed, domain separated) ----
const u32 = (n) => { const b = Buffer.alloc(4); b.writeUInt32BE(n >>> 0); return b; };
const lp = (b) => Buffer.concat([u32(b.length), Buffer.from(b)]);
const str = (s) => lp(Buffer.from(String(s), 'utf8'));
const num = (n) => u32(n);

export function bundleSignedBytes(f) {
  return Buffer.concat([
    str('CHAT-HYBRID-BUNDLE-v1'),
    num(f.reg), num(f.dev), str(f.uuid),
    lp(f.ik), lp(f.pqik),
    num(f.pkId), lp(f.pk),
    num(f.spkId), lp(f.spk), lp(f.spkSig),
    num(f.kpkId), lp(f.kpk), lp(f.kpkSig),
  ]);
}

// Build the wire bundle from a party (+ makeBundle parts) and its PQ identity.
export function signHybridBundle(party, parts, pq) {
  const f = {
    reg: party.registrationId, dev: 1, uuid: party.uuid,
    ik: Buffer.from(party.identity.publicKey.serialize()), pqik: pq.publicKey,
    pkId: parts.ids.pk, pk: Buffer.from(parts.pk.serialize()),
    spkId: parts.ids.spk, spk: Buffer.from(parts.spk.serialize()), spkSig: Buffer.from(parts.sig),
    kpkId: parts.ids.kpk, kpk: Buffer.from(parts.kpk.serialize()), kpkSig: Buffer.from(parts.ksig),
  };
  const m = bundleSignedBytes(f);
  return {
    ...f,
    sigC: Buffer.from(party.identity.privateKey.sign(m)),
    sigPQ: Buffer.from(PQ.sign(m, pq.secretKey, { context: CTX_BUNDLE })),
  };
}

const isBuf = (b, n) => Buffer.isBuffer(b) && (n === undefined || b.length === n);

// Returns {ok:true} or {ok:false, reason}. Never throws on malformed input.
// pinned = {ik, pqik} (both required once known): reject if either differs (no silent key change).
export function verifyHybridBundle(w, pinned = null) {
  try {
    if (!w || !isBuf(w.sigC) || !isBuf(w.sigPQ, PQ.lengths.signature)) return { ok: false, reason: 'missing_or_bad_signature' };
    if (!isBuf(w.pqik, PQ.lengths.publicKey)) return { ok: false, reason: 'bad_pq_key' };
    if (!isBuf(w.ik, 33)) return { ok: false, reason: 'bad_classical_key' };
    if (pinned && (!w.ik.equals(pinned.ik) || !w.pqik.equals(pinned.pqik))) return { ok: false, reason: 'identity_mismatch' };
    const m = bundleSignedBytes(w);
    const c = PublicKey.deserialize(w.ik).verify(m, w.sigC);
    const q = PQ.verify(w.sigPQ, m, w.pqik, { context: CTX_BUNDLE });
    // evaluate both before deciding (no early exit that leaks which one failed)
    if (!(c && q)) return { ok: false, reason: 'bad_signature' };
    return { ok: true };
  } catch {
    return { ok: false, reason: 'malformed' };
  }
}

// ---- identity-key change statement: old AND new keys (classical + PQ) all sign it ----
export function rotationSignedBytes(oldK, newK) {
  return Buffer.concat([str('CHAT-HYBRID-ROTATE-v1'), lp(oldK.ik), lp(oldK.pqik), lp(newK.ik), lp(newK.pqik)]);
}
export function signRotation(oldId, newId) {
  // id = {classical: IdentityKeyPair, pq: {secretKey, publicKey}}
  const oldK = { ik: Buffer.from(oldId.classical.publicKey.serialize()), pqik: oldId.pq.publicKey };
  const newK = { ik: Buffer.from(newId.classical.publicKey.serialize()), pqik: newId.pq.publicKey };
  const m = rotationSignedBytes(oldK, newK);
  const s = (id) => ({ c: Buffer.from(id.classical.privateKey.sign(m)), pq: Buffer.from(PQ.sign(m, id.pq.secretKey, { context: CTX_ROTATE })) });
  return { oldK, newK, oldSig: s(oldId), newSig: s(newId) };
}
export function verifyRotation(r, pinnedOld) {
  try {
    if (pinnedOld && (!r.oldK.ik.equals(pinnedOld.ik) || !r.oldK.pqik.equals(pinnedOld.pqik))) return { ok: false, reason: 'old_identity_mismatch' };
    const m = rotationSignedBytes(r.oldK, r.newK);
    const v = (k, sg) => PublicKey.deserialize(k.ik).verify(m, sg.c) & PQ.verify(sg.pq, m, k.pqik, { context: CTX_ROTATE });
    const a = v(r.oldK, r.oldSig), b = v(r.newK, r.newSig);
    return a && b ? { ok: true } : { ok: false, reason: 'bad_signature' };
  } catch { return { ok: false, reason: 'malformed' }; }
}

// ---- safety number that covers the ML-DSA public key too ----
// Classical part: libsignal Fingerprint (iterations 5200, version 2: values from memory of Signal's
// usage, UNVERIFIED against a primary source). PQ/hybrid part: our own SHA-256 digest over
// both parties' (id, classical key, SHA-256(pq key)), order-independent, shown as 30 digits.
export function hybridSafetyNumber(local, remote) {
  const fp = Fingerprint.new(5200, 2, Buffer.from(local.id), local.ik, Buffer.from(remote.id), remote.ik);
  const classical = fp.displayableFingerprint().toString();
  const side = (x) => Buffer.concat([lp(Buffer.from(x.id)), lp(x.ik.serialize()), lp(crypto.createHash('sha256').update(x.pqik).digest())]);
  const [a, b] = [side(local), side(remote)].sort(Buffer.compare);
  const d = crypto.createHash('sha256').update('CHAT-HYBRID-SAFETY-v1').update(a).update(b).digest();
  let digits = '';
  for (let i = 0; i < 6; i++) digits += String(d.readUIntBE(i * 5, 5) % 100000).padStart(5, '0') + (i < 5 ? ' ' : '');
  return { classical, hybrid: digits };
}
