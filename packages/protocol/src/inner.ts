// Wire format of the inner plaintext (spec section W10): [u32 metaLen][meta JSON][text bytes][quote bytes], padded by pad().
// The meta JSON never contains user text; text and quote are raw UTF-8 bytes behind it. Parsing is strict (exact key set).
import type { Buf } from './types.ts';
import { fromB64u } from './bundle.ts';

export const MAX_TEXT_CHARS = 4000;
export const MAX_INNER_META = 1024;
/**
 * Owner decision 2026-11-09: view-once photos only (no persistent image message at all) -- the
 * client compresses to under this before encrypting; the server's own MAX_BODY
 * (packages/server/src/wire.ts) was raised with headroom over this same ceiling.
 */
export const MAX_IMAGE_BYTES = 900 * 1024;
/**
 * Owner decision 2026-11-09: voice notes are listen-once, same reasoning as photos -- capped at
 * MAX_VOICE_SECONDS of AAC audio, which at a realistic encoder bitrate lands far under this.
 */
export const MAX_VOICE_BYTES = 900 * 1024;
/**
 * Kept well under the SMALLER of the two selectable TTLs (20s/30s) with real margin, not equal
 * to it -- the deletion timer starts the instant a message is opened, not when playback
 * finishes, so a voice note as long as the TTL itself could get cut off by UI lag between
 * "opened" and "playback actually started". 15s leaves five full seconds of slack under 20s.
 */
export const MAX_VOICE_SECONDS = 15;
/** Wire v2 knows exactly these two languages (`lang` is informational for the receiver's UI). A new language needs a version bump. */
export type Lang = 'en' | 'es';
/**
 * `qmid` is NOT the message id of the quoted message. It is a fresh random id that only says "this message carries a quote":
 * the quote is self-contained, so the receiver learns nothing about which earlier message was quoted (spec issue 1).
 */
/**
 * `gid`/`gep` are the wire v3 group envelope (PRODUCTION_PLAN.md B.7): `gid` is the b64u of the
 * 16-byte group id, `gep` the group epoch. They appear together or not at all; a message with
 * neither is an ordinary 1:1 message and encodes byte-identically to wire v2. They are orthogonal
 * to `kind` (a group carries text/image/voice/wipe like a 1:1 chat). Membership is NOT checked
 * here -- a higher layer drops a group message whose sender or epoch is not in the admin-signed
 * roster; this layer only parses the bytes.
 */
export interface Meta { v: 1; mid: string; kind: 'text' | 'wipe' | 'image' | 'voice'; lang: Lang; sent: number; qmid: string | null; tl: number; ql: number; gid?: string; gep?: number }

const META_KEYS = ['v', 'mid', 'kind', 'lang', 'sent', 'qmid', 'tl', 'ql'];

export function encodeInner(meta: Meta, text: Uint8Array, quote: Uint8Array | null): Buf {
  // key order is fixed so that two implementations produce identical bytes; the group envelope,
  // when present, is appended after ql (additive -- a 1:1 message is byte-identical to wire v2).
  const g = meta.gid !== undefined ? { gid: meta.gid, gep: meta.gep } : {};
  const m = Buffer.from(JSON.stringify({ v: meta.v, mid: meta.mid, kind: meta.kind, lang: meta.lang, sent: meta.sent, qmid: meta.qmid, tl: meta.tl, ql: meta.ql, ...g }), 'utf8');
  const head = Buffer.alloc(4); head.writeUInt32BE(m.length);
  return Buffer.concat([head, m, text, quote ?? new Uint8Array(0)]);
}

export function decodeInner(buf: Uint8Array): { meta: Meta; text: Buf; quote: Buf | null } | null {
  try {
    if (buf.length < 5) return null;
    const b = Buffer.from(buf.buffer, buf.byteOffset, buf.length);
    const ml = b.readUInt32BE(0);
    if (ml < 2 || ml > MAX_INNER_META || 4 + ml > b.length) return null;
    const o = JSON.parse(b.subarray(4, 4 + ml).toString('utf8')) as Record<string, unknown>;
    if (o === null || typeof o !== 'object' || Array.isArray(o)) return null;
    const keys = Object.keys(o);
    // exact key set (spec issue 2); wire v3 (B.7) allows one optional group envelope: gid+gep,
    // present together or not at all. Any other extra key, or a lone gid/gep, is rejected.
    if (!META_KEYS.every((k) => keys.includes(k)) || !keys.every((k) => META_KEYS.includes(k) || k === 'gid' || k === 'gep')) return null;
    if (('gid' in o) !== ('gep' in o)) return null;
    const ints = (...ks: string[]) => ks.every((k) => typeof o[k] === 'number' && Number.isSafeInteger(o[k]) && (o[k] as number) >= 0);
    if (o.v !== 1 || (o.kind !== 'text' && o.kind !== 'wipe' && o.kind !== 'image' && o.kind !== 'voice') || !ints('sent', 'tl', 'ql') || (o.lang !== 'en' && o.lang !== 'es')) return null;
    if (!fromB64u(o.mid, 16) || (o.qmid !== null && !fromB64u(o.qmid, 16))) return null;
    if ('gid' in o && (!fromB64u(o.gid, 16) || !ints('gep'))) return null; // group id is 16 bytes; epoch is a safe non-negative integer
    const tl = o.tl as number, ql = o.ql as number;
    const maxTl = o.kind === 'image' ? MAX_IMAGE_BYTES : o.kind === 'voice' ? MAX_VOICE_BYTES : 4 * MAX_TEXT_CHARS;
    if (4 + ml + tl + ql !== b.length || tl > maxTl || ql > 4 * MAX_TEXT_CHARS) return null;
    if ((ql > 0) !== (o.qmid !== null)) return null;
    if (o.kind === 'wipe' && (tl !== 0 || ql !== 0 || o.qmid !== null)) return null; // a control message carries no user data
    if (o.kind === 'image' && (ql !== 0 || o.qmid !== null)) return null; // no quoting a photo
    if (o.kind === 'voice' && (ql !== 0 || o.qmid !== null)) return null; // no quoting a voice note
    const text = Buffer.from(b.subarray(4 + ml, 4 + ml + tl));
    const quote = ql > 0 ? Buffer.from(b.subarray(4 + ml + tl)) : null;
    return { meta: o as unknown as Meta, text, quote };
  } catch { return null; }
}
