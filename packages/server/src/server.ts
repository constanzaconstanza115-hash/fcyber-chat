// Protocol v2 relay (PRODUCTION_PLAN.md A7). Ported in spirit from relay/relay.py (the Phase 1
// reference implementation stays authoritative for the v1 behaviour until this passes the same
// test suite, ported here). Design rules, unchanged from v1 and still checked by this package's
// own no-logs test: no logs, no peer address ever read, nothing written to disk except through
// `Store` (ciphertext/bundles only, never an address), binds 127.0.0.1 only in `main()`.
import type { WebSocket, WebSocketServer } from 'ws';
import { WebSocketServer as WSS } from 'ws';
import { createHmac, randomBytes } from 'node:crypto';
import { createServer as createHttpsServer } from 'node:https';
import {
  createTrust, issueSenderCert, PublicKey, SenderCertificate, trustRootPub, type Trust, type ServerTrust,
} from '@chat/protocol';
// Audit 2026-12-26: a relay may run with only the root PUBLIC key (ServerTrust); see protocol/sealed.ts.
import type { Buf } from '@chat/protocol';
import { newChallenge, verifyAuth, verifyAuthPq, inboxIdOf } from './auth.ts';
import {
  parseClientFrame, encodeServerFrame, MAX_INBOXES, MAX_FRAME, MAX_BODY, WS_HARD_LIMIT,
  RATE_PER_SEC, RATE_BURST, MAX_BAD_GETS_PER_MIN, MAX_CONNECTIONS, SWEEP_INTERVAL_MS, type ClientFrame, type ServerFrame,
} from './wire.ts';
import { MemStore, type Store } from './store.ts';

/** Anonymous (never authenticated) connection with no request for this long is closed. */
export const UNAUTH_IDLE_MS = 6 * 60_000;
/** Audit 16: how old a sender certificate may be and still prove who held a uuid first (see certSince). */
export const MAX_CERT_PROOF_AGE_MS = 180 * 24 * 3600_000;

class Bucket {
  private tokens = RATE_BURST;
  private last: number;
  private readonly clock: () => number;
  constructor(clock: () => number) {
    this.clock = clock;
    this.last = clock();
  }
  take(): boolean {
    const now = this.clock();
    this.tokens = Math.min(RATE_BURST, this.tokens + (now - this.last) / 1000 * RATE_PER_SEC);
    this.last = now;
    if (this.tokens >= 1) { this.tokens -= 1; return true; }
    return false;
  }
}

class Conn {
  readonly ws: WebSocket;
  readonly challenge: Buf;
  authedInboxId: Buf | null = null;
  authedUuid: string | null = null;
  authedIk: Buf | null = null;
  readonly bucket: Bucket;
  badGets: number[] = [];
  constructor(ws: WebSocket, clock: () => number) {
    this.ws = ws;
    this.challenge = newChallenge();
    this.bucket = new Bucket(clock);
  }
}

export interface RelayOptions {
  clock?: () => number;
  store?: Store;
  serverName?: string;
  trust?: Trust | ServerTrust;
  certTtlMs?: number;
  /** When true, classical-only auth is refused for everyone (turn on once every app is >= v70). */
  requirePqAuth?: boolean;
  /** Owner 2026-12-02: refuse apps whose version code is lower than this (0 = off). */
  minClientVersion?: number;
  /** Self-hosted TURN for calls (owner 2026-12-01). Absent = the relay answers `turn` with `no_turn`. */
  turn?: TurnConfig;
  /** Most sockets open at once (default MAX_CONNECTIONS); tests lower it. */
  maxConnections?: number;
}

export interface TurnConfig {
  /** Shared with coturn's `static-auth-secret` (use-auth-secret / TURN REST API). */
  secret: string;
  /** e.g. turn:IP:3478?transport=udp, turn:IP:3478?transport=tcp, turns:IP:443?transport=tcp */
  urls: string[];
  /** Credential lifetime; default 6 h. */
  ttlSec?: number;
}

/**
 * TURN REST API credentials: username = "<expiry unix seconds>:<random>", password =
 * base64(HMAC-SHA1(secret, username)). coturn recomputes the HMAC and refuses an expired username.
 * The random part carries no identity -- the relay never tells coturn who asked.
 */
export function turnCredentials(cfg: TurnConfig, nowMs: number): { user: string; pass: string; ttl: number } {
  const ttl = cfg.ttlSec ?? 6 * 3600;
  const user = `${Math.floor(nowMs / 1000) + ttl}:${randomBytes(8).toString('hex')}`;
  const pass = createHmac('sha1', cfg.secret).update(user).digest('base64');
  return { user, pass, ttl };
}

export class Relay {
  /** Sockets open right now (for tests and the cap). */
  get connectionCount(): number { return this.openConnections; }
  readonly clock: () => number;
  readonly store: Store;
  readonly serverName: string;
  private readonly trust: Trust | ServerTrust;
  private readonly rootPub: PublicKey;
  private readonly certTtlMs: number;
  private readonly listeners = new Map<string, Conn>();
  private readonly requirePqAuth: boolean;
  private readonly minClientVersion: number;
  private readonly turn: TurnConfig | undefined;
  private readonly maxConnections: number;
  private openConnections = 0;
  // uuid -> ML-DSA-65 public key, pinned on the first successful hybrid auth (RAM only, like
  // everything else here). Once pinned, that account can ONLY log in with both signatures.
  private readonly pqPins = new Map<string, Buf>();

  constructor(opts: RelayOptions = {}) {
    this.clock = opts.clock ?? Date.now;
    this.store = opts.store ?? new MemStore();
    this.serverName = opts.serverName ?? 'fcyber-chat-relay-v2';
    this.trust = opts.trust ?? createTrust();
    this.rootPub = trustRootPub(this.trust);
    this.certTtlMs = opts.certTtlMs ?? 24 * 3600_000;
    this.requirePqAuth = opts.requirePqAuth ?? false;
    this.minClientVersion = opts.minClientVersion ?? 0;
    this.turn = opts.turn;
    this.maxConnections = opts.maxConnections ?? MAX_CONNECTIONS;
  }

  private key(b: Uint8Array): string {
    return Buffer.from(b).toString('hex');
  }

  private send(conn: Conn, f: ServerFrame): void {
    try {
      conn.ws.send(encodeServerFrame(f));
    } catch {
      // the socket may already be closing; nothing to do
    }
  }

  private deliverObj(mid: Buf, body: Buf, queuedAt: number): ServerFrame {
    const ageMin = Math.floor(Math.max(0, this.clock() - queuedAt) / 60_000);
    return { t: 'deliver', mid, body, age_min: ageMin };
  }

  async sweep(): Promise<number> {
    return this.store.sweep(this.clock());
  }

  async handle(conn: Conn, raw: unknown): Promise<void> {
    if (!conn.bucket.take()) return this.send(conn, { t: 'error', reason: 'rate_limited' });
    if (typeof raw === 'string' && raw.length > MAX_FRAME) return this.send(conn, { t: 'error', reason: 'too_big' });
    const f = parseClientFrame(raw);
    if (!f) return this.send(conn, { t: 'error', reason: 'bad_message' });
    switch (f.t) {
      case 'auth': return this.onAuth(conn, f);
      case 'listen': return this.onListen(conn);
      case 'put_bundle': return this.onPutBundle(conn, f);
      case 'get_bundle': return this.onGetBundle(conn, f);
      case 'send': return this.onSend(conn, f);
      case 'ack': return this.onAck(conn, f);
      case 'cert': return this.onCert(conn);
      case 'turn': return this.onTurn(conn);
    }
  }

  private async onAuth(conn: Conn, f: ClientFrame & { t: 'auth' }): Promise<void> {
    // An outdated app (or one too old to say its version) is told so, and nothing else happens.
    if (this.minClientVersion > 0 && (f.cv ?? 0) < this.minClientVersion) {
      return this.send(conn, { t: 'error', reason: 'outdated' });
    }
    if (!verifyAuth(this.serverName, f.uuid, f.ik, conn.challenge, f.sig)) {
      return this.send(conn, { t: 'error', reason: 'auth_failed' });
    }
    // Audit 2026-12-17: a sender certificate this relay issued for exactly (uuid, ik) proves the
    // binding existed since that certificate's issue time (survives a relay restart; see bindAccount).
    const provenSince = this.certSince(f.sc, f.uuid, f.ik);
    // Audit step 6: hybrid AND. A pinned account (or a strict server) needs the ML-DSA signature too.
    const pinned = this.pqPins.get(f.uuid);
    if (f.pqk && f.pqsig) {
      // A pin set by a younger claimant does not block a proven older owner (bindAccount decides below).
      if (pinned && !pinned.equals(f.pqk) && provenSince === undefined) return this.send(conn, { t: 'error', reason: 'auth_failed' });
      if (!verifyAuthPq(this.serverName, f.uuid, f.ik, f.pqk, conn.challenge, f.pqsig)) {
        return this.send(conn, { t: 'error', reason: 'auth_failed' });
      }
    } else if (pinned || this.requirePqAuth) {
      return this.send(conn, { t: 'error', reason: 'auth_failed' });
    }
    // Audit 2026-11-12: a valid signature only proves control of `ik`, not of `uuid` -- without
    // this, anyone could authenticate as somebody else's uuid with their own key and get a sender
    // certificate in that person's name. The first key to use a uuid owns it from then on.
    if (!(await this.store.bindAccount(f.uuid, f.ik, this.clock(), provenSince))) {
      return this.send(conn, { t: 'error', reason: 'auth_failed' });
    }
    if (f.pqk && (!pinned || !pinned.equals(f.pqk)) && (pinned || this.pqPins.size < MAX_INBOXES * 2)) this.pqPins.set(f.uuid, Buffer.from(f.pqk));
    conn.authedInboxId = inboxIdOf(f.ik);
    conn.authedUuid = f.uuid;
    conn.authedIk = f.ik;
    this.send(conn, { t: 'ok', for: 'auth' });
  }

  private async onListen(conn: Conn): Promise<void> {
    if (!conn.authedInboxId) return this.send(conn, { t: 'error', reason: 'auth_required' });
    const inboxId = conn.authedInboxId;
    if (!(await this.store.isKnownInbox(inboxId)) && (await this.store.knownInboxCount()) >= MAX_INBOXES) {
      return this.send(conn, { t: 'error', reason: 'busy' });
    }
    const k = this.key(inboxId);
    const old = this.listeners.get(k);
    if (old && old !== conn) {
      old.authedInboxId = null; // the replaced listener loses its rights, same as v1
      try { old.ws.close(4000); } catch { /* already closing */ }
    }
    this.listeners.set(k, conn);
    this.send(conn, { t: 'ok', for: 'listen' });
    for (const item of await this.store.listQueued(inboxId)) {
      this.send(conn, this.deliverObj(item.mid, item.body, item.queuedAt));
    }
  }

  private async onPutBundle(conn: Conn, f: ClientFrame & { t: 'put_bundle' }): Promise<void> {
    if (!conn.authedInboxId) return this.send(conn, { t: 'error', reason: 'auth_required' });
    if (f.bundle.length > 32 * 1024) return this.send(conn, { t: 'error', reason: 'too_big' });
    const r = await this.store.putBundle(conn.authedInboxId, f.bundle);
    this.send(conn, r === 'busy' ? { t: 'error', reason: 'busy' } : { t: 'ok', for: 'put_bundle' });
  }

  private async onGetBundle(conn: Conn, f: ClientFrame & { t: 'get_bundle' }): Promise<void> {
    const now = this.clock();
    conn.badGets = conn.badGets.filter((t) => now - t < 60_000);
    if (conn.badGets.length >= MAX_BAD_GETS_PER_MIN) return this.send(conn, { t: 'error', reason: 'rate_limited' });
    const bundle = await this.store.getBundle(f.inbox);
    if (!bundle) {
      conn.badGets.push(now);
      return this.send(conn, { t: 'error', reason: 'no_bundle' });
    }
    this.send(conn, { t: 'bundle', inbox: f.inbox, bundle });
  }

  private async onSend(conn: Conn, f: ClientFrame & { t: 'send' }): Promise<void> {
    if (f.body.length > MAX_BODY) return this.send(conn, { t: 'error', reason: 'too_big' });
    // Audit 2026-11-12: an anonymous `send` used to create a brand-new inbox for any 32 random
    // bytes, so a stranger could fill MAX_INBOXES and lock out real sign-ups. Only an inbox that a
    // real account registered (bundle published) or is listening on right now can receive.
    if (!this.listeners.has(this.key(f.to)) && !(await this.store.hasBundle(f.to))) {
      return this.send(conn, { t: 'error', reason: 'no_inbox' });
    }
    const r = await this.store.enqueue(f.to, f.mid, f.body, this.clock());
    if (r === 'busy') return this.send(conn, { t: 'error', reason: 'busy' });
    if (r === 'full') return this.send(conn, { t: 'error', reason: 'queue_full' });
    this.send(conn, { t: 'ok', for: 'send' }); // 'ok' for both 'ok' and 'duplicate' -- idempotent, same as v1
    const target = this.listeners.get(this.key(f.to));
    if (target) {
      const items = await this.store.listQueued(f.to);
      const item = items.find((i) => i.mid.equals(f.mid));
      if (item) this.send(target, this.deliverObj(item.mid, item.body, item.queuedAt));
    }
  }

  private async onAck(conn: Conn, f: ClientFrame & { t: 'ack' }): Promise<void> {
    if (!conn.authedInboxId) return this.send(conn, { t: 'error', reason: 'auth_required' });
    const existed = await this.store.ack(conn.authedInboxId, f.mid);
    this.send(conn, existed ? { t: 'ok', for: 'ack' } : { t: 'error', reason: 'bad_message' });
  }

  /**
   * Issue time of [sc] if it is a certificate THIS relay issued for exactly (uuid, ik); else undefined.
   *
   * Audit 16 (2026-12-28): it used to count only while still valid (24 h). A phone that was off for a
   * day, or whose app restarted, then had no proof left, so after a relay restart -- or after the
   * account table filled up and evicted bindings idle for a day -- anyone who knew its uuid (every
   * contact, anyone with its QR or link) could claim the uuid first and lock it out of its own inbox.
   * The certificate only has to prove the binding EXISTED at its issue time, which stays true after it
   * expires, so an expired one now counts too (checked as of its issue time), up to MAX_CERT_PROOF_AGE_MS.
   * A squatter can never hold a certificate older than its own claim, so the real owner's older one wins.
   */
  private certSince(sc: Buf | undefined, uuid: string, ik: Buf): number | undefined {
    if (!sc) return undefined;
    try {
      const c = SenderCertificate.deserialize(sc);
      const now = this.clock();
      const issued = Number(c.expiration()) - this.certTtlMs;
      if (issued > now || now - issued > MAX_CERT_PROOF_AGE_MS) return undefined;
      if (!c.validate(this.rootPub, issued)) return undefined;
      if (c.senderUuid() !== uuid || !Buffer.from(c.key().serialize()).equals(Buffer.from(ik))) return undefined;
      return issued;
    } catch {
      return undefined;
    }
  }

  private async onCert(conn: Conn): Promise<void> {
    if (!conn.authedInboxId || !conn.authedUuid || !conn.authedIk) return this.send(conn, { t: 'error', reason: 'auth_required' });
    // Audit 2026-12-17: the binding may have been taken over by a proven older owner since this
    // connection authenticated; never issue a certificate for a uuid this key no longer owns.
    const bound = await this.store.boundKey(conn.authedUuid);
    if (!bound || !bound.equals(Buffer.from(conn.authedIk))) return this.send(conn, { t: 'error', reason: 'auth_failed' });
    const cert = issueSenderCert(this.trust, conn.authedUuid, PublicKey.deserialize(conn.authedIk), this.clock() + this.certTtlMs);
    this.send(conn, { t: 'cert', cert: Buffer.from(cert.serialize()) });
  }

  private async onTurn(conn: Conn): Promise<void> {
    if (!conn.authedInboxId) return this.send(conn, { t: 'error', reason: 'auth_required' });
    if (!this.turn) return this.send(conn, { t: 'error', reason: 'no_turn' });
    const c = turnCredentials(this.turn, this.clock());
    this.send(conn, { t: 'turn', urls: this.turn.urls.join(','), user: c.user, pass: c.pass, ttl: c.ttl });
  }

  async connection(ws: WebSocket): Promise<void> {
    // Audit 2026-12-27: there was no limit on sockets open at once. Each costs memory and a file
    // handle, and over the onion anyone can open thousands (each one sending a little now and then
    // to dodge the idle timeout). Past the cap a new socket is closed before any work is done.
    if (this.openConnections >= this.maxConnections) {
      try { ws.close(1013); } catch { /* already closing */ }
      return;
    }
    this.openConnections++;
    let counted = true;
    const conn = new Conn(ws, this.clock);
    this.send(conn, { t: 'challenge', nonce: conn.challenge });
    // Audit 2026-12-26: an anonymous connection that never authenticates used to stay open forever, so
    // anyone could pile up idle sockets until the relay ran out of memory/file handles. Now it is closed
    // after UNAUTH_IDLE_MS without a request. Longer than the app's warm-connection max age (4 min), so
    // a connection the app opened ahead of time is never cut while it waits for the user to send.
    let idle: NodeJS.Timeout | null = null;
    const armIdle = () => {
      if (idle) clearTimeout(idle);
      idle = conn.authedInboxId ? null : setTimeout(() => {
        if (conn.authedInboxId) return; // logged in meanwhile: an authenticated connection is never cut here
        try { ws.close(1000); } catch { /* already closing */ }
      }, UNAUTH_IDLE_MS);
      idle?.unref?.();
    };
    armIdle();
    ws.on('message', (data, isBinary) => {
      armIdle();
      // Audit 2026-11-12: a rejected promise here (e.g. a database error) used to be an
      // unhandled rejection, which makes Node exit -- one bad request took the relay down for
      // everyone. Now it is just an error reply on that one connection.
      this.handle(conn, isBinary ? null : data.toString('utf8')).catch(() => {
        this.send(conn, { t: 'error', reason: 'server_error' });
      });
    });
    ws.on('close', () => {
      if (counted) { counted = false; this.openConnections--; }
      if (idle) clearTimeout(idle);
      const k = conn.authedInboxId ? this.key(conn.authedInboxId) : null;
      if (k && this.listeners.get(k) === conn) this.listeners.delete(k);
    });
  }
}

export function startSweeper(relay: Relay): NodeJS.Timeout {
  return setInterval(() => { relay.sweep().catch(() => {}); }, SWEEP_INTERVAL_MS);
}

export function createWsServer(relay: Relay, host: string, port: number): WebSocketServer {
  const wss = new WSS({ host, port, maxPayload: WS_HARD_LIMIT });
  wss.on('connection', (ws) => { void relay.connection(ws); });
  return wss;
}

/**
 * Post-quantum transport (owner 2026-12-11): the SAME relay protocol over TLS 1.3 whose key exchange
 * is the standard hybrid X25519MLKEM768 and NOTHING else. A client that cannot offer that group
 * fails the handshake (it never silently falls back to a classical TLS key exchange); it simply uses
 * the plain `createWsServer` port as before. Loopback only, like every listener of this process: it
 * sits behind the Tor hidden service, which adds its own (classical) layer, so a recording of the Tor
 * traffic cannot later reveal the relay-protocol content. Self-signed certificate; clients pin its
 * public key. Standard TLS only: no protocol of ours.
 */
export function createTlsWsServer(relay: Relay, port: number, key: string | Buffer, cert: string | Buffer): WebSocketServer {
  const https = createHttpsServer({ key, cert, minVersion: 'TLSv1.3', maxVersion: 'TLSv1.3', ecdhCurve: 'X25519MLKEM768' });
  const wss = new WSS({ server: https, maxPayload: WS_HARD_LIMIT });
  wss.on('connection', (ws) => { void relay.connection(ws); });
  https.listen(port, '127.0.0.1');
  wss.on('close', () => { https.close(); });
  return wss;
}
