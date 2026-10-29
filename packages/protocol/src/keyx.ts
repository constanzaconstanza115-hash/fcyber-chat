// Phase 2: the key-request channel. A contact asks the owner for a bundle with its own one-time keys.
// The QR carries a random 32-byte secret `cs` (in person only). Requests and answers are encrypted with AES-256-GCM-SIV
// (libsignal) under a key derived from `cs`, so the relay sees opaque blobs and cannot link requester and owner.
// Whoever holds `cs` can ask; the owner's policy decides how many keys each asker gets. This is our own composition
// (not Signal's), pending independent review. Wire: [0xCC][kind][12-byte nonce][ciphertext+tag]; kind 1 = request, 2 = answer.
import type { Buf } from './types.ts';
import crypto from 'node:crypto';
import { Aes256GcmSiv, PublicKey } from '@signalapp/libsignal-client';
import { b64u, fromB64u, parseBundle, serializeBundle } from './bundle.ts';
import type { HybridBundle } from './hybrid.ts';
import type { Account } from './session.ts';

export const CTRL_MAGIC = 0xcc;
export const KIND_REQ = 1;
export const KIND_RSP = 2;
export const CTRL_MAX_BYTES = 40 * 1024;
export const REQ_MAX_AGE_MS = 60_000;     // an older request is ignored: the asker has stopped waiting
export const REQ_MAX_FUTURE_MS = 5 * 60_000;
const MAX_CTRL = CTRL_MAX_BYTES;

export const isControl = (blob: Uint8Array): boolean => blob.length > 2 && blob[0] === CTRL_MAGIC;

const ctrlKey = (cs: Uint8Array): Buf => crypto.createHash('sha256').update('CHAT-KEYX-KEY-v1').update(cs).digest();

/** `nonce` exists only so that conformance vectors can be reproduced; production callers never pass it (AES-GCM-SIV is nonce-misuse resistant, but still). */
export function ctrlSeal(cs: Uint8Array, kind: number, body: Uint8Array, nonce: Uint8Array = crypto.randomBytes(12)): Buf {
  if (nonce.length !== 12) throw new Error('bad_nonce');
  const head = Buffer.from([CTRL_MAGIC, kind]);
  const ct = Aes256GcmSiv.new(ctrlKey(cs)).encrypt(Buffer.from(body), Buffer.from(nonce), head);
  return Buffer.concat([head, Buffer.from(nonce), Buffer.from(ct)]);
}
/** Returns null for anything that does not authenticate under `cs`. */
export function ctrlOpen(cs: Uint8Array, blob: Uint8Array): { kind: number; body: Buf } | null {
  try {
    if (blob.length < 2 + 12 + 16 || blob.length > MAX_CTRL || blob[0] !== CTRL_MAGIC) return null;
    const b = Buffer.from(blob);
    const kind = b[1]!;
    if (kind !== KIND_REQ && kind !== KIND_RSP) return null;
    const pt = Aes256GcmSiv.new(ctrlKey(cs)).decrypt(b.subarray(14), b.subarray(2, 14), b.subarray(0, 2));
    return { kind, body: Buffer.from(pt) };
  } catch { return null; }
}

// ---- request ----------------------------------------------------------------------------------
export interface KeyRequest { rid: Buf; ts: number; uuid: string; ik: Buf; reply: Buf }
const u32 = (n: number) => { const b = Buffer.alloc(4); b.writeUInt32BE(n >>> 0); return b; };
const lp = (b: Uint8Array) => Buffer.concat([u32(b.length), Buffer.from(b)]);
export function keyRequestSignedBytes(ownerIk: Uint8Array, r: KeyRequest): Buf {
  const ts = Buffer.alloc(8); ts.writeBigUInt64BE(BigInt(r.ts)); // r.ts is a non-negative safe integer (checked by the parser / builder)
  return Buffer.concat([lp(Buffer.from('CHAT-KEYREQ-v1')), lp(ownerIk), lp(r.rid), ts, lp(Buffer.from(r.uuid)), lp(r.ik), lp(r.reply)]);
}
/** The asker proves it controls the identity key it names, so one contact cannot burn another contact's allowance. */
export function buildKeyRequest(a: Account, ownerIk: Uint8Array, replyInbox: Uint8Array, now: number): { rid: Buf; body: Buf } {
  const r: KeyRequest = { rid: crypto.randomBytes(16), ts: now, uuid: a.uuid, ik: Buffer.from(a.identity.classical.publicKey.serialize()), reply: Buffer.from(replyInbox) };
  const sig = a.identity.classical.privateKey.sign(keyRequestSignedBytes(ownerIk, r));
  return { rid: r.rid, body: Buffer.from(JSON.stringify({ v: 1, rid: b64u(r.rid), ts: r.ts, uuid: r.uuid, ik: b64u(r.ik), reply: b64u(r.reply), sig: b64u(sig) })) };
}
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
export function parseKeyRequest(body: Uint8Array, ownerIk: Uint8Array): KeyRequest | null {
  try {
    const o = JSON.parse(Buffer.from(body).toString('utf8')) as Record<string, unknown>;
    if (o === null || typeof o !== 'object' || Array.isArray(o) || o.v !== 1 || Object.keys(o).length !== 7) return null;
    const rid = fromB64u(o.rid, 16), ik = fromB64u(o.ik, 33), reply = fromB64u(o.reply, 32), sig = fromB64u(o.sig);
    if (!rid || !ik || !reply || !sig || typeof o.uuid !== 'string' || !UUID_RE.test(o.uuid)) return null;
    if (typeof o.ts !== 'number' || !Number.isSafeInteger(o.ts) || o.ts < 0) return null;
    const r: KeyRequest = { rid, ts: o.ts, uuid: o.uuid, ik, reply };
    if (!PublicKey.deserialize(ik).verify(keyRequestSignedBytes(ownerIk, r), sig)) return null;
    return r;
  } catch { return null; }
}

// ---- answer -----------------------------------------------------------------------------------
export type KeyAnswer = { rid: Buf; ok: true; bundle: HybridBundle } | { rid: Buf; ok: false; reason: string };
export function buildKeyAnswer(rid: Uint8Array, r: { bundle: HybridBundle } | { reason: string }): Buf {
  return Buffer.from(JSON.stringify('bundle' in r
    ? { v: 1, rid: b64u(rid), ok: true, bundle: b64u(serializeBundle(r.bundle)) }
    : { v: 1, rid: b64u(rid), ok: false, reason: r.reason.slice(0, 40) }));
}
export function parseKeyAnswer(body: Uint8Array): KeyAnswer | null {
  try {
    const o = JSON.parse(Buffer.from(body).toString('utf8')) as Record<string, unknown>;
    if (o === null || typeof o !== 'object' || Array.isArray(o) || o.v !== 1 || Object.keys(o).length !== 4) return null; // exact key set (spec issue 2)
    const rid = fromB64u(o.rid, 16);
    if (!rid) return null;
    if (o.ok === true) { const b = fromB64u(o.bundle); const bundle = b ? parseBundle(b) : null; return bundle ? { rid, ok: true, bundle } : null; }
    if (o.ok === false && typeof o.reason === 'string') return { rid, ok: false, reason: o.reason.slice(0, 40) };
    return null;
  } catch { return null; }
}
