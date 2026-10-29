// Wire format of the hybrid prekey bundle: JSON (UTF-8), binary values base64url without padding.
// No protobuf in Phase 1 (avoids a protoc dependency). Parsing is strict: unknown shapes return null.
import type { Buf } from './types.ts';
import type { HybridBundle } from './hybrid.ts';

export const MAX_BUNDLE_BYTES = 32 * 1024;

export const b64u = (b: Uint8Array): string => Buffer.from(b).toString('base64url');
export function fromB64u(s: unknown, len?: number): Buf | null {
  if (typeof s !== 'string' || !/^[A-Za-z0-9_-]*$/.test(s)) return null;
  const b = Buffer.from(s, 'base64url');
  if (b.toString('base64url') !== s) return null; // reject non-canonical encodings
  if (len !== undefined && b.length !== len) return null;
  return b;
}

export function serializeBundle(b: HybridBundle): Buf {
  return Buffer.from(JSON.stringify({
    v: 2, reg: b.reg, dev: b.dev, uuid: b.uuid, ik: b64u(b.ik), pqik: b64u(b.pqik),
    pk_id: b.pkId, pk: b64u(b.pk), spk_id: b.spkId, spk: b64u(b.spk), spk_sig: b64u(b.spkSig),
    kpk_id: b.kpkId, kpk: b64u(b.kpk), kpk_sig: b64u(b.kpkSig),
    iat: b.iat, exp: b.exp, sig_c: b64u(b.sigC), sig_pq: b64u(b.sigPQ),
  }), 'utf8');
}

const isInt = (n: unknown): n is number => typeof n === 'number' && Number.isSafeInteger(n) && n >= 0;
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

/** Returns null for anything that is not exactly the expected shape. Does NOT verify signatures. */
export function parseBundle(bytes: Uint8Array): HybridBundle | null {
  try {
    if (!bytes || bytes.length === 0 || bytes.length > MAX_BUNDLE_BYTES) return null;
    const o = JSON.parse(Buffer.from(bytes).toString('utf8')) as Record<string, unknown>;
    if (o === null || typeof o !== 'object' || o.v !== 2) return null;
    const ik = fromB64u(o.ik, 33), pqik = fromB64u(o.pqik, 1952);
    const pk = fromB64u(o.pk), spk = fromB64u(o.spk), spkSig = fromB64u(o.spk_sig);
    const kpk = fromB64u(o.kpk), kpkSig = fromB64u(o.kpk_sig);
    const sigC = fromB64u(o.sig_c), sigPQ = fromB64u(o.sig_pq, 3309);
    if (!ik || !pqik || !pk || !spk || !spkSig || !kpk || !kpkSig || !sigC || !sigPQ) return null;
    if (!isInt(o.reg) || !isInt(o.dev) || typeof o.uuid !== 'string' || !UUID_RE.test(o.uuid)) return null;
    if ((pk.length === 0) !== (o.pk_id === 0)) return null; // no one-time EC prekey <=> id 0 (pool empty or last-resort bundle)
    if (!isInt(o.pk_id) || !isInt(o.spk_id) || !isInt(o.kpk_id) || !isInt(o.iat) || !isInt(o.exp)) return null;
    return {
      reg: o.reg, dev: o.dev, uuid: o.uuid, ik, pqik,
      pkId: o.pk_id, pk, spkId: o.spk_id, spk, spkSig, kpkId: o.kpk_id, kpk, kpkSig,
      iat: o.iat, exp: o.exp, sigC, sigPQ,
    };
  } catch { return null; }
}
