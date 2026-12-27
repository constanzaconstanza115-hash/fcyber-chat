// Protocol v2 relay wire frames (PRODUCTION_PLAN.md A7/B.3). JSON text frames, binary values
// base64url without padding -- same style as the Phase 1 relay (relay/relay.py), extended with a
// challenge/signature inbox-auth handshake that replaces the old bearer-secret model (B.3 point 1)
// and a sender-certificate issuance frame (A7). The Python relay stays the reference for the v1
// (secret-based) behaviour this ports; this file is the v2 shape only.
import { b64u, fromB64u } from '@chat/protocol';
import type { Buf } from '@chat/protocol';

// Owner decision 2026-11-09: view-once encrypted photos reuse this same `send`/`body` path (no
// separate CDN/blob store -- consistent with the rest of this project's no-third-party design).
// A client compresses to ~900 KB before encrypting (see MAX_IMAGE_BYTES in InnerWire.kt), and the
// libsignal + sealed-sender wrapping adds only a small, roughly fixed overhead on top of that --
// these limits just need enough headroom over that ceiling, not room for an uncompressed photo.
export const MAX_FRAME = 2200 * 1024; // logical limit on a text frame (characters) -- base64 body + JSON overhead
export const WS_HARD_LIMIT = 2560 * 1024; // transport limit
export const MAX_BODY = 1536 * 1024;
export const MAX_BUNDLE = 32 * 1024;
export const MAX_QUEUE = 500;
// Audit 2026-12-26 (2nd round): MAX_QUEUE alone let one inbox hold 500 x MAX_BODY (~750 MB) in RAM,
// and anyone can register a few accounts and fill them anonymously -- a dozen would exhaust the
// server's memory and crash the relay, losing every queued message. A byte budget per inbox and a
// global one turn that into a polite `queue_full` instead. 64 MB is ~40 maximum-size photos waiting
// for one offline person, far above real use within the one-hour TTL.
export const MAX_INBOX_BYTES = 64 * 1024 * 1024;
export const MAX_TOTAL_QUEUE_BYTES = 2 * 1024 * 1024 * 1024;
// Audit 2026-11-12: was 1000, which was also the hard cap on registered users. A `send` can no
// longer create an inbox (only an authenticated `put_bundle`/`listen` can), so this is now just a
// resource ceiling, not something an anonymous sender can exhaust.
export const MAX_INBOXES = 50_000;
// Audit 2026-12-17: cap on uuid -> key bindings held in memory (each costs one auth; unbounded before).
export const MAX_ACCOUNTS = MAX_INBOXES * 2;
// Largest sender certificate accepted back in `auth` (libsignal's are ~250-400 bytes).
export const MAX_SENDER_CERT = 2048;
export const RATE_PER_SEC = 20;
export const RATE_BURST = 40;
/** Audit 2026-12-27: open sockets at once (any kind). Past it a new one is closed right away (1013 = try later). */
export const MAX_CONNECTIONS = 5_000;
export const MAX_BAD_GETS_PER_MIN = 3;
export const TTL_MS = 1 * 3600_000; // all clocks in this package are epoch milliseconds (Date.now()), not seconds
export const SWEEP_INTERVAL_MS = 60_000;
export const AUTH_CHALLENGE_BYTES = 32;

export const AUTH_CTX = 'CHAT-INBOX-AUTH-v2';
// Audit step 6 (2026-12-01): optional ML-DSA-65 co-signature on inbox auth, so a future quantum
// attacker who can forge the classical XEdDSA signature still cannot log in as an inbox.
export const AUTH_PQ_CTX = 'CHAT-INBOX-AUTH-PQ-v1';
export const ML_DSA_65_PUB_LEN = 1952;
export const ML_DSA_65_SIG_LEN = 3309;

// ---- client -> server frames ----
export type ClientFrame =
  | { t: 'auth'; ik: Buf; uuid: string; sig: Buf; pqk?: Buf; pqsig?: Buf; cv?: number; sc?: Buf }
  | { t: 'listen' }
  | { t: 'put_bundle'; bundle: Buf }
  | { t: 'get_bundle'; inbox: Buf }
  | { t: 'send'; to: Buf; mid: Buf; body: Buf }
  | { t: 'ack'; mid: Buf }
  | { t: 'cert' }
  | { t: 'turn' };

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

/**
 * Returns null for anything that is not exactly the expected shape (never throws). Does NOT
 * check the overall frame length against `MAX_FRAME` -- that is a distinct error (`too_big`, not
 * `bad_message`) and must be checked by the caller BEFORE calling this, same as relay/relay.py.
 */
export function parseClientFrame(raw: unknown): ClientFrame | null {
  if (typeof raw !== 'string') return null;
  let msg: unknown;
  try {
    msg = JSON.parse(raw);
  } catch {
    return null;
  }
  if (msg === null || typeof msg !== 'object' || Array.isArray(msg)) return null;
  const o = msg as Record<string, unknown>;
  if (typeof o.t !== 'string') return null;
  switch (o.t) {
    case 'auth': {
      // Owner 2026-12-02: an optional `cv` (the app's version code) lets the relay refuse outdated
      // apps (MIN_CLIENT_VERSION). 4 = classical only (apps < v70), 6 = hybrid; +1 each with `cv`.
      let n = Object.keys(o).length;
      let cv: number | undefined;
      if ('cv' in o) {
        if (typeof o.cv !== 'number' || !Number.isSafeInteger(o.cv) || o.cv < 0 || o.cv > 1_000_000_000) return null;
        cv = o.cv;
        n -= 1;
      }
      // Audit 2026-12-17: optional `sc` = the sender certificate this relay issued earlier, shown back
      // after a relay restart to prove the uuid was already this key's (see Relay.onAuth).
      let sc: Buf | undefined;
      if ('sc' in o) {
        const b = typeof o.sc === 'string' && o.sc.length <= Math.ceil(MAX_SENDER_CERT * 4 / 3) ? fromB64u(o.sc) : null;
        if (!b || b.length === 0 || b.length > MAX_SENDER_CERT) return null;
        sc = b;
        n -= 1;
      }
      if (n !== 4 && n !== 6) return null;
      const ik = fromB64u(o.ik, 33);
      const sig = fromB64u(o.sig, 64);
      if (!ik || !sig || typeof o.uuid !== 'string' || !UUID_RE.test(o.uuid)) return null;
      const extra = { ...(cv === undefined ? {} : { cv }), ...(sc === undefined ? {} : { sc }) };
      if (n === 4) return { t: 'auth', ik, uuid: o.uuid, sig, ...extra };
      const pqk = fromB64u(o.pqk, ML_DSA_65_PUB_LEN);
      const pqsig = fromB64u(o.pqsig, ML_DSA_65_SIG_LEN);
      if (!pqk || !pqsig) return null;
      return { t: 'auth', ik, uuid: o.uuid, sig, pqk, pqsig, ...extra };
    }
    case 'listen':
    case 'cert':
    case 'turn':
      return Object.keys(o).length === 1 ? ({ t: o.t } as ClientFrame) : null;
    case 'put_bundle': {
      if (Object.keys(o).length !== 2) return null;
      const bundle = fromB64u(o.bundle);
      if (!bundle || bundle.length === 0) return null;
      return { t: 'put_bundle', bundle };
    }
    case 'get_bundle': {
      if (Object.keys(o).length !== 2) return null;
      const inbox = fromB64u(o.inbox, 32);
      if (!inbox) return null;
      return { t: 'get_bundle', inbox };
    }
    case 'send': {
      if (Object.keys(o).length !== 4) return null;
      const to = fromB64u(o.to, 32);
      const mid = fromB64u(o.mid, 16);
      const body = fromB64u(o.body);
      if (!to || !mid || !body || body.length === 0) return null;
      return { t: 'send', to, mid, body };
    }
    case 'ack': {
      if (Object.keys(o).length !== 2) return null;
      const mid = fromB64u(o.mid, 16);
      if (!mid) return null;
      return { t: 'ack', mid };
    }
    default:
      return null;
  }
}

// ---- server -> client frames ----
export type ServerFrame =
  | { t: 'challenge'; nonce: Buf }
  | { t: 'ok'; for: string }
  | { t: 'error'; reason: string }
  | { t: 'bundle'; inbox: Buf; bundle: Buf }
  | { t: 'deliver'; mid: Buf; body: Buf; age_min: number }
  | { t: 'cert'; cert: Buf }
  // Owner 2026-12-01: the self-hosted TURN relay for calls. `urls` is comma-separated; `user`/`pass`
  // are short-lived TURN REST credentials (HMAC of the expiry with the secret shared with coturn).
  | { t: 'turn'; urls: string; user: string; pass: string; ttl: number };

export function encodeServerFrame(f: ServerFrame): string {
  switch (f.t) {
    case 'challenge':
      return JSON.stringify({ t: 'challenge', nonce: b64u(f.nonce) });
    case 'ok':
      return JSON.stringify({ t: 'ok', for: f.for });
    case 'error':
      return JSON.stringify({ t: 'error', reason: f.reason });
    case 'bundle':
      return JSON.stringify({ t: 'bundle', inbox: b64u(f.inbox), bundle: b64u(f.bundle) });
    case 'deliver':
      return JSON.stringify({ t: 'deliver', mid: b64u(f.mid), body: b64u(f.body), age_min: f.age_min });
    case 'cert':
      return JSON.stringify({ t: 'cert', cert: b64u(f.cert) });
    case 'turn':
      return JSON.stringify({ t: 'turn', urls: f.urls, user: f.user, pass: f.pass, ttl: f.ttl });
  }
}
