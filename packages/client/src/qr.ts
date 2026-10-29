// In-person key verification: the QR text is "CHAT1:" + base64url(JSON). It carries the contact's alias, relay inbox id,
// classical identity key, SHA-256 of the ML-DSA public key and SHA-256 of the full signed bundle. The scanner fetches the bundle
// from the relay and refuses it unless every one of those matches (and the hybrid signatures and validity window verify).
import crypto from 'node:crypto';
import QRCode from 'qrcode';
import { b64u, fromB64u, bundleHash, type HybridBundle } from '@chat/protocol';

export const QR_PREFIX = 'CHAT1:';
export const MAX_ALIAS = 32;
// Phase 2: `bh` is the hash of the STATIC bundle (identity + signed prekey + last-resort key, no one-time keys). The optional `cs`
// is a random 32-byte secret that lets the scanner ask for a bundle with its own one-time keys (see packages/protocol/src/keyx.ts).
// The QR never contains, and showing it never burns, a one-time key.
export interface QrPayload { v: 1; alias: string; inbox: string; ik: string; ph: string; bh: string; cs?: string }

const BAD_ALIAS_CHARS = /[\p{C}\u2028\u2029]/u;
export function validAlias(a: unknown): a is string {
  return typeof a === 'string' && a.length >= 1 && a.length <= MAX_ALIAS && !BAD_ALIAS_CHARS.test(a) && a.trim() === a;
}

export function pqHash(pqik: Uint8Array): Buffer { return crypto.createHash('sha256').update(pqik).digest(); }

export function buildQr(alias: string, inboxId: Uint8Array, bundle: HybridBundle, secret?: Uint8Array): string {
  if (!validAlias(alias)) throw new Error('bad_alias');
  const p: QrPayload = { v: 1, alias, inbox: b64u(inboxId), ik: b64u(bundle.ik), ph: b64u(pqHash(bundle.pqik)), bh: b64u(bundleHash(bundle)) };
  if (secret) p.cs = b64u(secret);
  return QR_PREFIX + b64u(Buffer.from(JSON.stringify(p), 'utf8'));
}

/** Strict parse. Returns null for anything unexpected. */
export function parseQr(text: string): QrPayload | null {
  try {
    const t = String(text).trim();
    if (!t.startsWith(QR_PREFIX) || t.length > 1000) return null;
    const raw = fromB64u(t.slice(QR_PREFIX.length));
    if (!raw) return null;
    const o = JSON.parse(raw.toString('utf8')) as Record<string, unknown>;
    if (o === null || typeof o !== 'object' || o.v !== 1 || !validAlias(o.alias)) return null;
    if (Object.keys(o).length !== (o.cs === undefined ? 6 : 7)) return null;
    if (o.cs !== undefined && !fromB64u(o.cs, 32)) return null;
    if (!fromB64u(o.inbox, 32) || !fromB64u(o.ik, 33) || !fromB64u(o.ph, 32) || !fromB64u(o.bh, 32)) return null;
    const r: QrPayload = { v: 1, alias: o.alias, inbox: o.inbox as string, ik: o.ik as string, ph: o.ph as string, bh: o.bh as string };
    if (o.cs !== undefined) r.cs = o.cs as string;
    return r;
  } catch { return null; }
}

/** Returns null when the fetched bundle matches the QR, otherwise a reason code. */
export function checkBundleAgainstQr(q: QrPayload, b: HybridBundle): string | null {
  if (b64u(b.ik) !== q.ik) return 'qr_ik_mismatch';
  if (b64u(pqHash(b.pqik)) !== q.ph) return 'qr_pq_mismatch';
  if (b64u(bundleHash(b)) !== q.bh) return 'qr_hash_mismatch';
  return null;
}

export async function qrSvg(text: string): Promise<string> {
  return QRCode.toString(text, { type: 'svg', errorCorrectionLevel: 'L', margin: 2 });
}
