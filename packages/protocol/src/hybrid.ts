// Hybrid post-quantum signature layer AROUND libsignal (libsignal itself is never modified).
//   classical: libsignal identity key (Curve25519, XEdDSA-style signature)
//   post-quantum: ML-DSA-65 (FIPS 204) via @noble/post-quantum (MIT; no independent audit)
// A bundle or identity-change statement is accepted only if BOTH signatures verify over the SAME bytes.
// Bundles carry a validity window (iat/exp, milliseconds since epoch) inside the signed bytes.
// This composition is our own design, not Signal's: own layer, pending independent audit.
import type { Buf } from './types.ts';
import crypto from 'node:crypto';
import { ml_dsa65 } from '@noble/post-quantum/ml-dsa.js';
import { Fingerprint, PublicKey, type IdentityKeyPair } from '@signalapp/libsignal-client';

export const PQ = ml_dsa65;
const ctx = (label: string) => Buffer.from(label, 'utf8'); // FIPS 204 context string = domain separation
export const CTX_BUNDLE = ctx('chat-v1/bundle');
export const CTX_ROTATE = ctx('chat-v1/identity-rotation');

/** Freshness policy. All values in milliseconds. */
export const BUNDLE_DEFAULT_TTL_MS = 24 * 3600_000; // what we sign by default
export const BUNDLE_MAX_LIFETIME_MS = 7 * 24 * 3600_000; // longest exp - iat we accept
export const CLOCK_SKEW_MS = 5 * 60_000; // iat may be at most this far in the future
export const ROTATION_MAX_AGE_MS = 30 * 24 * 3600_000;

/**
 * The 32-byte `seed` (FIPS 204 xi) is the ONLY value that has to be persisted: secretKey and publicKey are re-derived from it
 * (spec issue 3). `secretKey` is the 4032-byte expanded key, kept in memory for signing.
 */
export interface PqIdentity { seed: Buf; secretKey: Buf; publicKey: Buf }
export interface HybridIdentity { classical: IdentityKeyPair; pq: PqIdentity }

export function pqIdentityFromSeed(seed: Uint8Array): PqIdentity {
  if (seed.length !== PQ.lengths.seed) throw new Error('bad_pq_seed');
  const s = Buffer.from(seed);
  const { secretKey, publicKey } = PQ.keygen(s);
  return { seed: s, secretKey: Buffer.from(secretKey), publicKey: Buffer.from(publicKey) };
}
/** `seed` is for tests / restoring from storage; production code calls this without arguments. */
export function newPqIdentity(seed?: Uint8Array): PqIdentity {
  return pqIdentityFromSeed(seed ?? crypto.randomBytes(PQ.lengths.seed!));
}
/** Zeroises the secret material held by an identity (best effort in a garbage-collected runtime). */
export function wipePqIdentity(p: PqIdentity): void { p.seed.fill(0); p.secretKey.fill(0); }

// ---- canonical encoding (length-prefixed, domain separated) ----
// u32 / u64 are strict: a value that does not fit throws instead of wrapping around (spec issue 7).
const u32 = (n: number) => { if (!Number.isSafeInteger(n) || n < 0 || n > 0xffffffff) throw new RangeError('u32'); const b = Buffer.alloc(4); b.writeUInt32BE(n); return b; };
const u64 = (n: number) => { if (!Number.isSafeInteger(n) || n < 0) throw new RangeError('u64'); const b = Buffer.alloc(8); b.writeBigUInt64BE(BigInt(n)); return b; };
const lp = (b: Uint8Array) => Buffer.concat([u32(b.length), Buffer.from(b)]);
const str = (s: string) => lp(Buffer.from(String(s), 'utf8'));

export interface BundleFields {
  reg: number; dev: number; uuid: string;
  ik: Buf; pqik: Buf;
  pkId: number; pk: Buf;
  spkId: number; spk: Buf; spkSig: Buf;
  kpkId: number; kpk: Buf; kpkSig: Buf;
  iat: number; exp: number;
}
export interface HybridBundle extends BundleFields { sigC: Buf; sigPQ: Buf }

export function bundleSignedBytes(f: BundleFields): Buf {
  return Buffer.concat([
    str('CHAT-HYBRID-BUNDLE-v2'),
    u32(f.reg), u32(f.dev), str(f.uuid),
    lp(f.ik), lp(f.pqik),
    u32(f.pkId), lp(f.pk),
    u32(f.spkId), lp(f.spk), lp(f.spkSig),
    u32(f.kpkId), lp(f.kpk), lp(f.kpkSig),
    u64(f.iat), u64(f.exp),
  ]);
}

/** Everything that is signed plus both signatures: this is what the QR / directory hash covers. */
export function bundleHash(b: HybridBundle): Buf {
  return crypto.createHash('sha256').update(bundleSignedBytes(b)).update(lp(b.sigC)).update(lp(b.sigPQ)).digest();
}

export interface PrekeyParts {
  ids: { pk: number; spk: number; kpk: number };
  pk: Uint8Array; // serialized public keys
  spk: Uint8Array; spkSig: Uint8Array;
  kpk: Uint8Array; kpkSig: Uint8Array;
}

export interface SignOpts { now?: number; ttlMs?: number; reg: number; dev?: number; uuid: string }

export function signHybridBundle(id: HybridIdentity, parts: PrekeyParts, o: SignOpts): HybridBundle {
  const now = o.now ?? Date.now();
  const f: BundleFields = {
    reg: o.reg, dev: o.dev ?? 1, uuid: o.uuid,
    ik: Buffer.from(id.classical.publicKey.serialize()), pqik: id.pq.publicKey,
    pkId: parts.ids.pk, pk: Buffer.from(parts.pk),
    spkId: parts.ids.spk, spk: Buffer.from(parts.spk), spkSig: Buffer.from(parts.spkSig),
    kpkId: parts.ids.kpk, kpk: Buffer.from(parts.kpk), kpkSig: Buffer.from(parts.kpkSig),
    iat: now, exp: now + (o.ttlMs ?? BUNDLE_DEFAULT_TTL_MS),
  };
  const m = bundleSignedBytes(f);
  return {
    ...f,
    sigC: Buffer.from(id.classical.privateKey.sign(m)),
    sigPQ: Buffer.from(PQ.sign(m, id.pq.secretKey, { context: CTX_BUNDLE })),
  };
}

const isBuf = (b: unknown, n?: number): b is Buf => Buffer.isBuffer(b) && (n === undefined || b.length === n);
const isU32 = (n: unknown) => typeof n === 'number' && Number.isSafeInteger(n) && n >= 0 && n <= 0xffffffff;
const isInt = (n: unknown) => typeof n === 'number' && Number.isSafeInteger(n) && n >= 0;

export interface Pinned { ik: Buf; pqik: Buf; lastIat?: number }
export interface VerifyOpts {
  pinned?: Pinned | null;
  now?: number;
  skewMs?: number;
  maxLifetimeMs?: number;
}
export type VerifyResult = { ok: true } | { ok: false; reason: string };

/** Never throws on malformed input. Checks, in this order: shape, pinned identity, validity window, both signatures. */
export function verifyHybridBundle(w: HybridBundle | null | undefined, o: VerifyOpts = {}): VerifyResult {
  try {
    const now = o.now ?? Date.now();
    const skew = o.skewMs ?? CLOCK_SKEW_MS;
    const maxLife = o.maxLifetimeMs ?? BUNDLE_MAX_LIFETIME_MS;
    if (!w || !isBuf(w.sigC) || !isBuf(w.sigPQ, PQ.lengths.signature)) return { ok: false, reason: 'missing_or_bad_signature' };
    if (!isBuf(w.pqik, PQ.lengths.publicKey)) return { ok: false, reason: 'bad_pq_key' };
    if (!isBuf(w.ik, 33)) return { ok: false, reason: 'bad_classical_key' };
    if (!isInt(w.iat) || !isInt(w.exp)) return { ok: false, reason: 'bad_validity_window' };
    if (![w.reg, w.dev, w.pkId, w.spkId, w.kpkId].every(isU32)) return { ok: false, reason: 'malformed' };
    if (o.pinned && (!w.ik.equals(o.pinned.ik) || !w.pqik.equals(o.pinned.pqik))) return { ok: false, reason: 'identity_mismatch' };
    if (w.exp <= w.iat || w.exp - w.iat > maxLife) return { ok: false, reason: 'bad_validity_window' };
    if (w.iat > now + skew) return { ok: false, reason: 'not_yet_valid' };
    if (w.exp <= now) return { ok: false, reason: 'expired' };
    if (o.pinned?.lastIat !== undefined && w.iat < o.pinned.lastIat) return { ok: false, reason: 'rollback' };
    const m = bundleSignedBytes(w);
    // evaluate both before deciding (no early exit that leaks which one failed)
    const c = PublicKey.deserialize(w.ik).verify(m, w.sigC);
    const q = PQ.verify(w.sigPQ, m, w.pqik, { context: CTX_BUNDLE });
    if (!(c && q)) return { ok: false, reason: 'bad_signature' };
    return { ok: true };
  } catch {
    return { ok: false, reason: 'malformed' };
  }
}

// ---- identity-key change statement: old AND new keys (classical + PQ) all sign it, with a timestamp ----
export interface KeyPair2 { ik: Buf; pqik: Buf }
export interface RotationSig { c: Buf; pq: Buf }
export interface Rotation { oldK: KeyPair2; newK: KeyPair2; iat: number; oldSig: RotationSig; newSig: RotationSig }

export function rotationSignedBytes(oldK: KeyPair2, newK: KeyPair2, iat: number): Buf {
  return Buffer.concat([str('CHAT-HYBRID-ROTATE-v2'), lp(oldK.ik), lp(oldK.pqik), lp(newK.ik), lp(newK.pqik), u64(iat)]);
}
export function signRotation(oldId: HybridIdentity, newId: HybridIdentity, now: number = Date.now()): Rotation {
  const oldK = { ik: Buffer.from(oldId.classical.publicKey.serialize()), pqik: oldId.pq.publicKey };
  const newK = { ik: Buffer.from(newId.classical.publicKey.serialize()), pqik: newId.pq.publicKey };
  const m = rotationSignedBytes(oldK, newK, now);
  const s = (id: HybridIdentity): RotationSig => ({ c: Buffer.from(id.classical.privateKey.sign(m)), pq: Buffer.from(PQ.sign(m, id.pq.secretKey, { context: CTX_ROTATE })) });
  return { oldK, newK, iat: now, oldSig: s(oldId), newSig: s(newId) };
}
export function verifyRotation(r: Rotation, o: { pinnedOld?: KeyPair2 | null; now?: number; skewMs?: number; maxAgeMs?: number } = {}): VerifyResult {
  try {
    const now = o.now ?? Date.now();
    if (!isInt(r.iat)) return { ok: false, reason: 'bad_validity_window' };
    if (r.iat > now + (o.skewMs ?? CLOCK_SKEW_MS)) return { ok: false, reason: 'not_yet_valid' };
    if (now - r.iat > (o.maxAgeMs ?? ROTATION_MAX_AGE_MS)) return { ok: false, reason: 'expired' };
    if (o.pinnedOld && (!r.oldK.ik.equals(o.pinnedOld.ik) || !r.oldK.pqik.equals(o.pinnedOld.pqik))) return { ok: false, reason: 'old_identity_mismatch' };
    const m = rotationSignedBytes(r.oldK, r.newK, r.iat);
    const v = (k: KeyPair2, sg: RotationSig) => {
      const a = PublicKey.deserialize(k.ik).verify(m, sg.c);
      const b = PQ.verify(sg.pq, m, k.pqik, { context: CTX_ROTATE });
      return a && b;
    };
    const a = v(r.oldK, r.oldSig);
    const b = v(r.newK, r.newSig);
    return a && b ? { ok: true } : { ok: false, reason: 'bad_signature' };
  } catch { return { ok: false, reason: 'malformed' }; }
}

// ---- safety number that covers the ML-DSA public key too ----
// Classical part: libsignal Fingerprint, iterations 5200 (checked against a published upstream test
// vector, see docs/PHASE1_RESULTS.md), version 2. Hybrid part: our own SHA-256 digest over both
// parties' (id, classical key, SHA-256(pq key)), order-independent, shown as 30 digits in 6 groups.
export interface PartyKeys { id: Uint8Array; ik: PublicKey; pqik: Uint8Array }
export const FINGERPRINT_ITERATIONS = 5200;
export const FINGERPRINT_VERSION = 2;
export function hybridSafetyNumber(local: PartyKeys, remote: PartyKeys): { classical: string; hybrid: string } {
  const fp = Fingerprint.new(FINGERPRINT_ITERATIONS, FINGERPRINT_VERSION, Buffer.from(local.id), local.ik, Buffer.from(remote.id), remote.ik);
  const classical = fp.displayableFingerprint().toString();
  const side = (x: PartyKeys) => Buffer.concat([lp(x.id), lp(x.ik.serialize()), lp(crypto.createHash('sha256').update(x.pqik).digest())]);
  const [a, b] = [side(local), side(remote)].sort(Buffer.compare);
  const d = crypto.createHash('sha256').update('CHAT-HYBRID-SAFETY-v1').update(a!).update(b!).digest();
  const groups: string[] = [];
  for (let i = 0; i < 6; i++) groups.push(String(d.readUIntBE(i * 5, 5) % 100000).padStart(5, '0'));
  return { classical, hybrid: groups.join(' ') };
}
