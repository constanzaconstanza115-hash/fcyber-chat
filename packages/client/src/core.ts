// Client core: owns the libsignal account (memory only), talks to the relay, applies the disappearing rules.
// Plaintext is handled as bytes. Errors carry codes, never data.
import crypto from 'node:crypto';
import { EventEmitter } from 'node:events';
import {
  ChatError, PublicKey, SenderCertificate, addressOf, b64u, createAccount, fromB64u, hybridSafetyNumber, makeBundle, pad, parseBundle,
  seal, serializeBundle, startSession, unpad, unseal, verifyHybridBundle, wipeStores, type Account, type Buf, type HybridBundle,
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
}
export interface Contact {
  uuid: string; alias: string; inbox: Buf; ik: Buf; pqik: Buf; bundle: HybridBundle; lastIat: number; sessionStarted: boolean;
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
  private ownBundle: HybridBundle | null = null;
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
    this.ownBundle = await makeBundle(a, { now: this.clock.now() });
    this.conn.onDeliver = (d) => { this.chain = this.chain.then(() => this.handle(d)).catch(() => this.drop('internal')); };
    this.conn.onClose = () => { if (!this.stopped) this.emit('relay_closed'); };
    await this.conn.connect(this.opts.relayUrl);
    await this.conn.listen(this.secret);
    await this.conn.putBundle(this.secret, serializeBundle(this.ownBundle));
  }

  myQr(): string { this.acct(); return buildQr(this.opts.alias, this.inboxId!, this.ownBundle!); }
  ownBundleExpiresAt(): number { return this.ownBundle!.exp; }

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
    const c: Contact = existing ?? { uuid: b.uuid, alias: q.alias, inbox, ik: b.ik, pqik: b.pqik, bundle: b, lastIat: b.iat, sessionStarted: false };
    if (existing) { existing.bundle = b; existing.lastIat = b.iat; existing.alias = q.alias; }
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
      try { await startSession(a, c.bundle, { pinned: { ik: c.ik, pqik: c.pqik, lastIat: c.lastIat }, now: this.clock.now() }); }
      catch (e) { throw e instanceof ChatError ? e : new ChatError('session_failed'); }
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
    this.conn.close();
    this.disappear.wipe();
    if (this.account) wipeStores(this.account.stores);
    this.secret?.fill(0);
    this.contacts.clear();
  }
}

