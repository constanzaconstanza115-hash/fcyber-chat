// Client core: owns the libsignal account (memory only), talks to the relay, applies the disappearing rules.
// Plaintext is handled as bytes. Errors carry codes, never data.
import crypto from 'node:crypto';
import { EventEmitter } from 'node:events';
import {
  ChatError, IssuePolicy, KIND_REQ, KIND_RSP, PrekeyManager, PublicKey, REQ_MAX_AGE_MS, REQ_MAX_FUTURE_MS, SenderCertificate, addressOf, b64u,
  buildKeyAnswer, buildKeyRequest, createAccount, ctrlOpen, ctrlSeal, fromB64u, hybridSafetyNumber, isControl, pad, parseBundle, parseKeyAnswer,
  parseKeyRequest, seal, serializeBundle, startSession, unpad, unseal, verifyHybridBundle, wipeStores,
  type Account, type Buf, type HybridBundle, type PolicyConfig, type PoolConfig,
} from '@chat/protocol';
import { realClock, type Clock } from './clock.ts';
import { Disappear, type Preview, type ViewItem } from './disappear.ts';
import { RelayConn, RelayError, type Delivery } from './net.ts';
import { buildQr, checkBundleAgainstQr, parseQr, validAlias } from './qr.ts';

export const MAX_TEXT_CHARS = 4000;
export interface ClientOptions {
  alias: string;
  relayUrl: string;
  rootPublic: PublicKey;
  /** TEST shortcut (Phase 1): returns a serialized sender certificate for (uuid, identity key hex). */
  issueCert: (uuid: string, identityKeyHex: string) => Buf;
  clock?: Clock;
  ttlSeconds?: 20 | 30;
  lang?: 'en' | 'es';
  /** Phase 2: prekey pool sizes, thresholds and rotation (defaults: 20 + 20 one-time keys, refill below 5, rotation every 7 days). */
  pool?: Partial<PoolConfig>;
  /** Phase 2: who may take one-time keys and how fast (per contact limit, stranger limit, global stranger limit, reserve). */
  policy?: Partial<PolicyConfig>;
  /** how long the first send waits for the contact's own one-time keys before using the static (last-resort) bundle; default 4000 ms */
  keyRequestTimeoutMs?: number;
  /** period of the upkeep timer (refill, rotation, re-signing); default 60000 ms, 0 = no timer (tests call maintain()) */
  maintenanceMs?: number;
}
/** How the first message to a contact got its keys. */
export type KeyMode = 'one-time' | 'last-resort' | 'static';
export interface Contact {
  uuid: string; alias: string; inbox: Buf; ik: Buf; pqik: Buf; bundle: HybridBundle; lastIat: number; sessionStarted: boolean;
  /** QR secret for key requests (null when the QR had none) */ cs: Buf | null;
  /** set when the session was started from our side: which kind of bundle was used */ keyMode: KeyMode | null;
}
export interface ContactView { uuid: string; alias: string; preview: Preview; unread: number }

// ---- inner plaintext: [u32 metaLen][meta JSON (no user text)][text bytes][quote bytes], then padded ----
interface Meta { v: 1; mid: string; kind: 'text' | 'wipe'; lang: 'en' | 'es'; sent: number; qmid: string | null; tl: number; ql: number }
function encodeInner(meta: Meta, text: Uint8Array, quote: Uint8Array | null): Buf {
  const m = Buffer.from(JSON.stringify(meta), 'utf8');
  const head = Buffer.alloc(4); head.writeUInt32BE(m.length);
  return Buffer.concat([head, m, text, quote ?? new Uint8Array(0)]);
}
function decodeInner(buf: Uint8Array): { meta: Meta; text: Buf; quote: Buf | null } | null {
  try {
    if (buf.length < 5) return null;
    const b = Buffer.from(buf.buffer, buf.byteOffset, buf.length);
    const ml = b.readUInt32BE(0);
    if (ml < 2 || ml > 1024 || 4 + ml > b.length) return null;
    const o = JSON.parse(b.subarray(4, 4 + ml).toString('utf8')) as Record<string, unknown>;
    const ints = (...ks: string[]) => ks.every((k) => typeof o[k] === 'number' && Number.isSafeInteger(o[k]) && (o[k] as number) >= 0);
    if (o.v !== 1 || (o.kind !== 'text' && o.kind !== 'wipe') || !ints('sent', 'tl', 'ql') || (o.lang !== 'en' && o.lang !== 'es')) return null;
    if (!fromB64u(o.mid, 16) || (o.qmid !== null && !fromB64u(o.qmid, 16))) return null;
    const tl = o.tl as number, ql = o.ql as number;
    if (4 + ml + tl + ql !== b.length || tl > 4 * MAX_TEXT_CHARS || ql > 4 * MAX_TEXT_CHARS) return null;
    if ((ql > 0) !== (o.qmid !== null)) return null;
    if (o.kind === 'wipe' && (tl !== 0 || ql !== 0 || o.qmid !== null)) return null; // a control message carries no user data
    const text = Buffer.from(b.subarray(4 + ml, 4 + ml + tl));
    const quote = ql > 0 ? Buffer.from(b.subarray(4 + ml + tl)) : null;
    return { meta: o as unknown as Meta, text, quote };
  } catch { return null; }
}
/** UTF-8 code points without creating a string. */
export function countChars(b: Uint8Array): number { let n = 0; for (const x of b) if ((x & 0xc0) !== 0x80) n++; return n; }

export class ChatClient extends EventEmitter {
  readonly opts: ClientOptions;
  readonly clock: Clock;
  readonly disappear: Disappear;
  private conn = new RelayConn();
  private account: Account | null = null;
  private secret: Buf | null = null;
  private inboxId: Buf | null = null;
  private cert: SenderCertificate | null = null;
  private keys: PrekeyManager | null = null;
  private readonly policy: IssuePolicy;
  private cs: Buf | null = null;
  private maintTimer: NodeJS.Timeout | null = null;
  private readonly pendingReq = new Map<string, { cs: Buf; resolve: (r: ReturnType<typeof parseKeyAnswer>) => void }>();
  private readonly seenReq: string[] = [];
  private readonly contacts = new Map<string, Contact>();
  private chain: Promise<void> = Promise.resolve();
  private stopped = false;
  private readonly epoch = new Map<string, number>(); // per contact: bumped by every wipe, so a send that was in flight cannot re-add a message afterwards
  lang: 'en' | 'es';

  constructor(opts: ClientOptions) {
    super();
    if (!validAlias(opts.alias)) throw new ChatError('bad_alias');
    this.opts = opts;
    this.clock = opts.clock ?? realClock;
    this.lang = opts.lang ?? 'en';
    this.disappear = new Disappear(this.clock, opts.ttlSeconds ?? 30);
    this.disappear.onChange = (peer) => this.emit('change', peer);
    this.policy = new IssuePolicy(opts.policy);
  }

  get uuid(): string { return this.acct().uuid; }
  private acct(): Account { if (!this.account) throw new ChatError('not_started'); return this.account; }
  private drop(code: string): void { this.emit('drop', code); }

  async start(): Promise<void> {
    const a = createAccount();
    this.account = a;
    this.secret = crypto.randomBytes(32);
    this.inboxId = crypto.createHash('sha256').update(this.secret).digest();
    this.cert = SenderCertificate.deserialize(this.opts.issueCert(a.uuid, Buffer.from(a.identity.classical.publicKey.serialize()).toString('hex')));
    this.cs = crypto.randomBytes(32);
    this.keys = new PrekeyManager(a, this.opts.pool);
    await this.keys.init(this.clock.now());
    this.conn.onDeliver = (d) => { this.chain = this.chain.then(() => this.handle(d)).catch(() => this.drop('internal')); };
    this.conn.onClose = () => { if (!this.stopped) this.emit('relay_closed'); };
    await this.conn.connect(this.opts.relayUrl);
    await this.conn.listen(this.secret);
    await this.conn.putBundle(this.secret, serializeBundle(this.keys.staticBundle()));
    const every = this.opts.maintenanceMs ?? 60_000;
    if (every > 0) { this.maintTimer = setInterval(() => { this.maintain().catch(() => this.drop('maintain_failed')); }, every); this.maintTimer.unref(); }
  }

  /** The QR shows the STATIC bundle hash (no one-time keys) and the key-request secret. Showing it burns nothing. */
  myQr(): string { this.acct(); return buildQr(this.opts.alias, this.inboxId!, this.keys!.staticBundle(), this.cs!); }
  ownBundleExpiresAt(): number { return this.keys!.staticBundle().exp; }
  /** Pool counters (no key material). */
  poolStats() { this.acct(); return this.keys!.stats(); }

  /**
   * Upkeep: delete expired issued keys, rotate the signed prekey + last-resort key when due, re-sign the static bundle when half of its
   * validity is gone, refill the pool below the threshold, and upload the static bundle to the relay if it changed.
   */
  async maintain(): Promise<{ rotated: boolean; resigned: boolean; replenished: number }> {
    this.acct();
    const before = this.keys!.staticBundle();
    const r = await this.keys!.maintain(this.clock.now());
    const cur = this.keys!.staticBundle();
    if (cur !== before && !this.stopped) {
      try { await this.conn.putBundle(this.secret!, serializeBundle(cur)); } catch { /* relay gone: the next run retries */ }
    }
    return r;
  }

  // ---- contacts ----------------------------------------------------------------------------
  async addContact(qrText: string): Promise<ContactView> {
    const a = this.acct();
    const q = parseQr(qrText);
    if (!q) throw new ChatError('bad_qr');
    const inbox = fromB64u(q.inbox, 32)!;
    if (inbox.equals(this.inboxId!)) throw new ChatError('qr_is_self');
    let bytes: Buf;
    try { bytes = await this.conn.getBundle(inbox); } catch (e) { throw new ChatError(e instanceof RelayError ? 'relay_' + e.code : 'relay_error'); }
    const b = parseBundle(bytes);
    if (!b) throw new ChatError('bad_bundle');
    const mismatch = checkBundleAgainstQr(q, b);
    if (mismatch) throw new ChatError(mismatch);
    const existing = this.contacts.get(b.uuid);
    const v = verifyHybridBundle(b, { now: this.clock.now(), pinned: existing ? { ik: existing.ik, pqik: existing.pqik, lastIat: existing.lastIat } : null });
    if (!v.ok) throw new ChatError('hybrid_verify_failed:' + v.reason);
    if (b.uuid === a.uuid) throw new ChatError('qr_is_self');
    a.stores.identity.pin(addressOf(b.uuid), PublicKey.deserialize(b.ik));
    const cs = q.cs ? fromB64u(q.cs, 32) : null;
    const c: Contact = existing ?? { uuid: b.uuid, alias: q.alias, inbox, ik: b.ik, pqik: b.pqik, bundle: b, lastIat: b.iat, sessionStarted: false, cs, keyMode: null };
    if (existing) { existing.bundle = b; existing.lastIat = b.iat; existing.alias = q.alias; existing.cs = cs ?? existing.cs; }
    this.contacts.set(c.uuid, c);
    this.emit('change', null);
    return this.contactView(c);
  }

  private contactView(c: Contact): ContactView {
    return { uuid: c.uuid, alias: c.alias, preview: this.disappear.preview(c.uuid), unread: this.disappear.unreadCount(c.uuid) };
  }
  contactViews(): ContactView[] { return [...this.contacts.values()].map((c) => this.contactView(c)); }
  contact(uuid: string): Contact | undefined { return this.contacts.get(uuid); }

  safetyNumber(uuid: string): { classical: string; hybrid: string } {
    const a = this.acct();
    const c = this.contacts.get(uuid);
    if (!c) throw new ChatError('unknown_contact');
    return hybridSafetyNumber(
      { id: Buffer.from(a.uuid), ik: a.identity.classical.publicKey, pqik: a.identity.pq.publicKey },
      { id: Buffer.from(c.uuid), ik: PublicKey.deserialize(c.ik), pqik: c.pqik });
  }

  // ---- sending -----------------------------------------------------------------------------
  /** `text` is copied; the caller keeps ownership of its own array. */
  async sendText(peerUuid: string, text: Uint8Array, quoteMid: string | null = null): Promise<string> {
    const a = this.acct();
    const c = this.contacts.get(peerUuid);
    if (!c) throw new ChatError('unknown_contact');
    if (text.length === 0 || countChars(text) > MAX_TEXT_CHARS) throw new ChatError('bad_text_length');
    if (!c.sessionStarted && !a.stores.session.has(addressOf(c.uuid))) {
      // only when there is no session yet: if the contact wrote first we already have one and must reuse it
      try {
        const { bundle, mode } = await this.bundleForFirstMessage(c);
        await startSession(a, bundle, { pinned: { ik: c.ik, pqik: c.pqik, lastIat: c.lastIat }, now: this.clock.now() });
        c.keyMode = mode;
      } catch (e) { throw e instanceof ChatError ? e : new ChatError('session_failed'); }
    }
    c.sessionStarted = true;
    const ep = this.epoch.get(c.uuid) ?? 0;
    const mid = crypto.randomBytes(16);
    const qSrc = quoteMid ? this.disappear.textOf(quoteMid) : null;
    const quote = qSrc ? Buffer.from(qSrc) : null;
    const meta: Meta = { v: 1, mid: b64u(mid), kind: 'text', lang: this.lang, sent: this.clock.now(), qmid: quote ? b64u(crypto.randomBytes(16)) : null, tl: text.length, ql: quote?.length ?? 0 };
    const inner = encodeInner(meta, text, quote);
    const padded = pad(inner);
    inner.fill(0);
    let blob: Uint8Array;
    try { blob = await seal(a, c.uuid, this.cert!, padded); } finally { padded.fill(0); }
    try { await this.conn.send(c.inbox, crypto.randomBytes(16), blob); } catch (e) { throw new ChatError(e instanceof RelayError ? 'relay_' + e.code : 'relay_error'); }
    if ((this.epoch.get(c.uuid) ?? 0) === ep) this.disappear.addOutgoing(c.uuid, b64u(mid), Buffer.from(text), quote ? Buffer.from(quote) : null);
    quote?.fill(0);
    return b64u(mid);
  }

  // ---- receiving ---------------------------------------------------------------------------
  private async handle(d: Delivery): Promise<void> {
    const a = this.acct();
    try {
      if (isControl(d.body)) { await this.handleControl(d.body); return; }
      let u;
      try { u = await unseal(a, d.body, this.opts.rootPublic, this.clock.now()); } catch { this.drop('unseal_failed'); return; }
      const c = this.contacts.get(u.senderUuid);
      if (!c) { u.message.fill(0); this.drop('unknown_sender'); return; }
      let inner: Buf;
      try { inner = unpad(u.message); } catch { this.drop('bad_padding'); return; } finally { u.message.fill(0); }
      const m = decodeInner(inner);
      inner.fill(0);
      if (!m) { this.drop('bad_inner'); return; }
      if (m.meta.kind === 'wipe') { this.disappear.wipePeer(c.uuid, true); return; }
      this.disappear.addIncoming(c.uuid, m.meta.mid, m.text, m.quote, d.ageMin);
    } finally {
      try { await this.conn.ack(d.mid); } catch { /* relay gone: nothing to do */ }
    }
  }

  // ---- Phase 2: one-time keys per contact ---------------------------------------------------
  /** Our side of the first contact: ask the owner for a bundle with its own one-time keys; fall back to the static (last-resort) bundle. */
  private async bundleForFirstMessage(c: Contact): Promise<{ bundle: HybridBundle; mode: KeyMode }> {
    if (c.cs) {
      const ib = await this.requestKeys(c);
      if (ib) return { bundle: ib, mode: ib.pk.length > 0 ? 'one-time' : 'last-resort' };
    }
    const now = this.clock.now();
    if (c.bundle.exp - now < 5 * 60_000) { // the bundle seen at scan time is (almost) stale: fetch the current static one
      let bytes: Buf;
      try { bytes = await this.conn.getBundle(c.inbox); } catch (e) { throw new ChatError(e instanceof RelayError ? 'relay_' + e.code : 'relay_error'); }
      const b = parseBundle(bytes);
      if (!b || b.uuid !== c.uuid) throw new ChatError('bad_bundle');
      const v = verifyHybridBundle(b, { now, pinned: { ik: c.ik, pqik: c.pqik, lastIat: c.lastIat } });
      if (!v.ok) throw new ChatError('hybrid_verify_failed:' + v.reason);
      c.bundle = b; c.lastIat = b.iat;
    }
    return { bundle: c.bundle, mode: 'static' };
  }

  private async requestKeys(c: Contact): Promise<HybridBundle | null> {
    const a = this.acct();
    const now = this.clock.now();
    const { rid, body } = buildKeyRequest(a, c.ik, this.inboxId!, now);
    const key = b64u(rid);
    let timer: NodeJS.Timeout | undefined;
    const answer = new Promise<ReturnType<typeof parseKeyAnswer>>((resolve) => {
      this.pendingReq.set(key, { cs: c.cs!, resolve });
      timer = setTimeout(() => resolve(null), this.opts.keyRequestTimeoutMs ?? 4000);
    });
    try {
      try { await this.conn.send(c.inbox, crypto.randomBytes(16), ctrlSeal(c.cs!, KIND_REQ, body)); } catch { return null; }
      const ans = await answer;
      if (!ans || !ans.ok || ans.bundle.uuid !== c.uuid) return null;
      const v = verifyHybridBundle(ans.bundle, { now: this.clock.now(), pinned: { ik: c.ik, pqik: c.pqik, lastIat: c.lastIat } });
      return v.ok ? ans.bundle : null; // anything that does not verify is ignored and the static bundle is used instead
    } finally { clearTimeout(timer); this.pendingReq.delete(key); }
  }

  private async handleControl(blob: Buf): Promise<void> {
    for (const [k, p] of this.pendingReq) { // an answer to one of our requests?
      const o = ctrlOpen(p.cs, blob);
      if (!o) continue;
      const ans = o.kind === KIND_RSP ? parseKeyAnswer(o.body) : null;
      if (ans && b64u(ans.rid) === k) p.resolve(ans); else this.drop('ctrl_bad');
      return;
    }
    const o = this.cs ? ctrlOpen(this.cs, blob) : null;
    if (o && o.kind === KIND_REQ) { await this.serveKeyRequest(o.body); return; }
    this.drop('ctrl_bad'); // wrong secret, tampered, or an answer nobody is waiting for any more
  }

  private async serveKeyRequest(body: Buf): Promise<void> {
    const a = this.acct();
    const now = this.clock.now();
    const r = parseKeyRequest(body, a.identity.classical.publicKey.serialize());
    if (!r || r.uuid === a.uuid) { this.drop('ctrl_bad'); return; }
    if (now - r.ts > REQ_MAX_AGE_MS || r.ts - now > REQ_MAX_FUTURE_MS) { this.drop('ctrl_stale'); return; } // asker stopped waiting: do not waste keys
    const rk = b64u(r.rid);
    if (this.seenReq.includes(rk)) { this.drop('ctrl_replay'); return; }
    this.seenReq.push(rk);
    if (this.seenReq.length > 2000) this.seenReq.shift();
    const known = this.contacts.get(r.uuid);
    let out: Buf;
    if (known && !known.ik.equals(r.ik)) out = buildKeyAnswer(r.rid, { reason: 'identity_mismatch' });
    else {
      const chk = this.policy.check(r.uuid, !!known, now, this.keys!.stats().ecAvailable);
      if (!chk.ok) out = buildKeyAnswer(r.rid, { reason: chk.reason });
      else {
        const iss = this.keys!.issue(now);
        this.policy.record(r.uuid, !!known, now);
        out = buildKeyAnswer(r.rid, { bundle: iss.bundle });
        this.emit('keys_issued', { ec: iss.bundle.pkId, kem: iss.bundle.kpkId, oneTime: iss.oneTimeEc && iss.oneTimeKem }); // ids only, no key material
      }
    }
    try { await this.conn.send(r.reply, crypto.randomBytes(16), ctrlSeal(this.cs!, KIND_RSP, out)); } catch { /* asker will time out and use the static bundle */ }
    await this.maintain().catch(() => this.drop('maintain_failed'));
  }

  private bump(uuid: string): void { this.epoch.set(uuid, (this.epoch.get(uuid) ?? 0) + 1); }

  // ---- delete chat -------------------------------------------------------------------------
  /**
   * Erases every message of one conversation on this device at once (sent, opened, unopened, timers), then asks the other
   * side to do the same. The local wipe happens first and cannot fail; the request is best effort and is only a REQUEST.
   * The contact and the cryptographic session stay. Returns whether the request was handed to the relay.
   */
  async wipeChat(peerUuid: string): Promise<{ requested: boolean }> {
    const a = this.acct();
    const c = this.contacts.get(peerUuid);
    if (!c) throw new ChatError('unknown_contact');
    this.disappear.wipePeer(c.uuid, false);
    this.bump(c.uuid);
    if (!c.sessionStarted && !a.stores.session.has(addressOf(c.uuid))) return { requested: false }; // nothing was ever exchanged
    const meta: Meta = { v: 1, mid: b64u(crypto.randomBytes(16)), kind: 'wipe', lang: this.lang, sent: this.clock.now(), qmid: null, tl: 0, ql: 0 };
    const inner = encodeInner(meta, new Uint8Array(0), null);
    const padded = pad(inner);
    inner.fill(0);
    try {
      const blob = await seal(a, c.uuid, this.cert!, padded);
      await this.conn.send(c.inbox, crypto.randomBytes(16), blob);
      return { requested: true };
    } catch { return { requested: false }; } finally { padded.fill(0); }
  }

  /** Waits until every delivery received so far has been processed (tests). */
  async idle(): Promise<void> { let p; do { p = this.chain; await p; } while (p !== this.chain); }

  // ---- reading -----------------------------------------------------------------------------
  open(mid: string): { text: Uint8Array; quote: Uint8Array | null; peer: string } | null { return this.disappear.open(mid); }
  chatView(uuid: string): ViewItem[] { return this.disappear.view(uuid); }
  setTtl(s: number): void { this.disappear.setTtl(s); }

  /** Drops the relay connection but keeps all state (tests: simulate being offline). */
  goOffline(): void { this.stopped = true; this.conn.close(); }

  stop(): void {
    this.stopped = true;
    if (this.maintTimer) clearInterval(this.maintTimer);
    for (const p of this.pendingReq.values()) p.resolve(null);
    this.keys?.wipe();
    this.cs?.fill(0);
    this.conn.close();
    this.disappear.wipe();
    if (this.account) wipeStores(this.account.stores);
    this.secret?.fill(0);
    this.contacts.clear();
  }
}

