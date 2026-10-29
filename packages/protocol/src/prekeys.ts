// Phase 2: prekey pools, last-resort ML-KEM key, signed-prekey rotation and issuing policy. Memory only.
//   * a pool of N one-time EC prekeys and N one-time ML-KEM-1024 prekeys (private halves live in the stores)
//   * a signed EC prekey and a LAST-RESORT ML-KEM key, rotated on a schedule; old ones are kept for a grace period
//   * issue(): every call takes DISTINCT one-time keys out of the pool and returns a fresh hybrid-signed bundle
//   * staticBundle(): identity + signed prekey + last-resort key and NO one-time EC key; it is what the relay serves to anyone, and
//     using it never consumes anything from the pool
// libsignal does the protocol crypto; the pool, the rotation and the policy are our own code (pending independent review).
import type { Buf } from './types.ts';
import {
  KEMKeyPair, KyberPreKeyRecord, PreKeyRecord, PrivateKey, SignedPreKeyRecord,
} from '@signalapp/libsignal-client';
import { BUNDLE_DEFAULT_TTL_MS, signHybridBundle, type HybridBundle } from './hybrid.ts';
import type { Account } from './session.ts';

const HOUR = 3600_000;
const DAY = 24 * HOUR;

export interface PoolConfig {
  /** one-time EC prekeys and one-time ML-KEM prekeys kept available, each */
  poolSize: number;
  /** below this many unissued keys of a kind, maintain() tops the pool up (0 = never refill; used by tests to reach an empty pool) */
  threshold: number;
  /** signed prekey and last-resort key are replaced this often */
  rotateMs: number;
  /** replaced keys stay usable this long so that first messages already on their way still decrypt */
  graceMs: number;
  /** validity of the static bundle (re-signed with a new iat/exp when half of it is gone) */
  staticTtlMs: number;
  /** validity of a bundle issued to one contact; unused one-time keys of an expired bundle are deleted */
  issuedTtlMs: number;
}
export const DEFAULT_POOL: PoolConfig = {
  poolSize: 20, threshold: 5, rotateMs: 7 * DAY, graceMs: 2 * DAY, staticTtlMs: BUNDLE_DEFAULT_TTL_MS, issuedTtlMs: HOUR,
};
export function poolConfig(c: Partial<PoolConfig> = {}): PoolConfig {
  const r = { ...DEFAULT_POOL, ...c };
  const posInt = (n: number) => Number.isSafeInteger(n) && n >= 1;
  if (!posInt(r.poolSize) || r.poolSize > 200 || !Number.isSafeInteger(r.threshold) || r.threshold < 0 || r.threshold > r.poolSize) throw new Error('bad_pool_config');
  if (!(r.rotateMs > 0) || !(r.graceMs >= 0) || !(r.staticTtlMs > 0) || !(r.issuedTtlMs > 0)) throw new Error('bad_pool_config');
  return r;
}

interface EcEntry { pub: Buf; issuedExp: number | null }
interface KemEntry { pub: Buf; sig: Buf; issuedExp: number | null }
interface Signed { id: number; createdAt: number; pub: Buf; sig: Buf }

export interface Issued { bundle: HybridBundle; oneTimeEc: boolean; oneTimeKem: boolean }
export interface PoolStats { ecAvailable: number; kemAvailable: number; ecIssued: number; kemIssued: number; consumed: number; rotations: number; resigns: number }

export class PrekeyManager {
  readonly cfg: PoolConfig;
  private readonly acct: Account;
  private ec = new Map<number, EcEntry>();
  private ecAvail: number[] = [];
  private kem = new Map<number, KemEntry>();
  private kemAvail: number[] = [];
  private spk!: Signed;
  private lr!: Signed;
  private retired: { kind: 'spk' | 'lr'; id: number; at: number }[] = [];
  private nextEc = 1;
  private nextKem = 1; // shared by one-time and last-resort ML-KEM keys: ids never collide
  private nextSpk = 1;
  private staticB!: HybridBundle;
  private consumed = 0;
  private rotations = 0;
  private resigns = 0;
  private wiped = false;

  constructor(account: Account, cfg: Partial<PoolConfig> = {}) {
    this.acct = account;
    this.cfg = poolConfig(cfg);
  }

  async init(now: number): Promise<void> {
    await this.newSigned(now);
    await this.fill(now);
    this.sign(now);
  }

  staticBundle(): HybridBundle { return this.staticB; }
  lastResortId(): number { return this.lr.id; }
  signedPrekeyId(): number { return this.spk.id; }
  signedPrekeyCreatedAt(): number { return this.spk.createdAt; }
  stats(): PoolStats {
    let ei = 0, ki = 0;
    for (const e of this.ec.values()) if (e.issuedExp !== null) ei++;
    for (const k of this.kem.values()) if (k.issuedExp !== null) ki++;
    return { ecAvailable: this.ecAvail.length, kemAvailable: this.kemAvail.length, ecIssued: ei, kemIssued: ki, consumed: this.consumed, rotations: this.rotations, resigns: this.resigns };
  }

  // ---- generation ------------------------------------------------------------------------
  private async newSigned(now: number): Promise<void> {
    const a = this.acct;
    const idPriv = a.identity.classical.privateKey;
    const spkId = this.nextSpk++;
    const spk = PrivateKey.generate();
    const spkSig = Buffer.from(idPriv.sign(spk.getPublicKey().serialize()));
    await a.stores.signed.saveSignedPreKey(spkId, SignedPreKeyRecord.new(spkId, now, spk.getPublicKey(), spk, spkSig));
    const lrId = this.nextKem++;
    const kp = KEMKeyPair.generate();
    const lrSig = Buffer.from(idPriv.sign(kp.getPublicKey().serialize()));
    a.stores.kyber.lastResort.add(lrId);
    await a.stores.kyber.saveKyberPreKey(lrId, KyberPreKeyRecord.new(lrId, now, kp, lrSig));
    this.spk = { id: spkId, createdAt: now, pub: Buffer.from(spk.getPublicKey().serialize()), sig: spkSig };
    this.lr = { id: lrId, createdAt: now, pub: Buffer.from(kp.getPublicKey().serialize()), sig: lrSig };
  }

  private async fill(now: number): Promise<void> {
    const a = this.acct;
    const idPriv = a.identity.classical.privateKey;
    while (this.ecAvail.length < this.cfg.poolSize) {
      const id = this.nextEc++;
      const k = PrivateKey.generate();
      await a.stores.pre.savePreKey(id, PreKeyRecord.new(id, k.getPublicKey(), k));
      this.ec.set(id, { pub: Buffer.from(k.getPublicKey().serialize()), issuedExp: null });
      this.ecAvail.push(id);
    }
    while (this.kemAvail.length < this.cfg.poolSize) {
      const id = this.nextKem++;
      const kp = KEMKeyPair.generate();
      const sig = Buffer.from(idPriv.sign(kp.getPublicKey().serialize()));
      await a.stores.kyber.saveKyberPreKey(id, KyberPreKeyRecord.new(id, now, kp, sig));
      this.kem.set(id, { pub: Buffer.from(kp.getPublicKey().serialize()), sig, issuedExp: null });
      this.kemAvail.push(id);
    }
  }

  private sign(now: number): void {
    this.staticB = signHybridBundle(this.acct.identity, {
      ids: { pk: 0, spk: this.spk.id, kpk: this.lr.id }, pk: new Uint8Array(0),
      spk: this.spk.pub, spkSig: this.spk.sig, kpk: this.lr.pub, kpkSig: this.lr.sig,
    }, { now, ttlMs: this.cfg.staticTtlMs, reg: this.acct.registrationId, uuid: this.acct.uuid });
  }

  // ---- issuing ----------------------------------------------------------------------------
  /**
   * A fresh hybrid-signed bundle for ONE contact. Takes the oldest unissued one-time EC key and one-time ML-KEM key; when the EC pool is
   * empty the bundle has no one-time EC key, when the ML-KEM pool is empty it carries the last-resort key. Nothing is ever issued twice.
   */
  issue(now: number): Issued {
    if (this.wiped) throw new Error('wiped');
    const exp = now + this.cfg.issuedTtlMs;
    const ecId = this.ecAvail.shift();
    const kemId = this.kemAvail.shift();
    const ecE = ecId !== undefined ? this.ec.get(ecId)! : null;
    const kemE = kemId !== undefined ? this.kem.get(kemId)! : null;
    if (ecE) ecE.issuedExp = exp;
    if (kemE) kemE.issuedExp = exp;
    const bundle = signHybridBundle(this.acct.identity, {
      ids: { pk: ecId ?? 0, spk: this.spk.id, kpk: kemId ?? this.lr.id },
      pk: ecE ? ecE.pub : new Uint8Array(0),
      spk: this.spk.pub, spkSig: this.spk.sig,
      kpk: kemE ? kemE.pub : this.lr.pub, kpkSig: kemE ? kemE.sig : this.lr.sig,
    }, { now, ttlMs: this.cfg.issuedTtlMs, reg: this.acct.registrationId, uuid: this.acct.uuid });
    return { bundle, oneTimeEc: !!ecE, oneTimeKem: !!kemE };
  }

  // ---- upkeep -----------------------------------------------------------------------------
  /** Call from a timer (and after issuing). Order: forget consumed keys, delete expired issued keys, retire old signed keys, rotate, re-sign, refill. */
  async maintain(now: number): Promise<{ rotated: boolean; resigned: boolean; replenished: number; expired: number }> {
    if (this.wiped) return { rotated: false, resigned: false, replenished: 0, expired: 0 };
    const st = this.acct.stores;
    let expired = 0;
    for (const [id, e] of [...this.ec]) {
      if (e.issuedExp === null) continue;
      if (!st.pre.has(id)) { this.ec.delete(id); this.consumed++; continue; }              // used by a first message: libsignal removed it
      if (now >= e.issuedExp) { await st.pre.removePreKey(id); this.ec.delete(id); expired++; } // issued but never used and the bundle is stale
    }
    for (const [id, k] of [...this.kem]) {
      if (k.issuedExp === null) continue;
      if (!st.kyber.has(id)) { this.kem.delete(id); this.consumed++; continue; }
      if (now >= k.issuedExp) { st.kyber.remove(id); this.kem.delete(id); expired++; }
    }
    for (const r of [...this.retired]) {
      if (now < r.at) continue;
      if (r.kind === 'spk') st.signed.remove(r.id); else st.kyber.remove(r.id);
      this.retired.splice(this.retired.indexOf(r), 1);
    }
    let rotated = false;
    if (now - this.spk.createdAt >= this.cfg.rotateMs) {
      const oldSpk = this.spk.id, oldLr = this.lr.id;
      await this.newSigned(now);
      this.retired.push({ kind: 'spk', id: oldSpk, at: now + this.cfg.graceMs }, { kind: 'lr', id: oldLr, at: now + this.cfg.graceMs });
      this.rotations++;
      rotated = true;
    }
    let resigned = false;
    if (rotated || now >= this.staticB.iat + this.cfg.staticTtlMs / 2) { this.sign(now); this.resigns++; resigned = true; }
    let replenished = 0;
    if (this.ecAvail.length < this.cfg.threshold || this.kemAvail.length < this.cfg.threshold) {
      const had = this.ecAvail.length + this.kemAvail.length;
      await this.fill(now);
      replenished = this.ecAvail.length + this.kemAvail.length - had;
    }
    return { rotated, resigned, replenished, expired };
  }

  wipe(): void { this.wiped = true; this.ec.clear(); this.kem.clear(); this.ecAvail = []; this.kemAvail = []; this.retired = []; }
}

// ---------------------------------------------------------------------------------------------
// Issuing policy: who may take one-time keys, and how fast. Pure logic with an injected clock.
// A CONTACT is an identity whose keys we scanned in person. Anyone else who presents the QR secret is a STRANGER.
export interface PolicyConfig {
  contactMax: number; contactWindowMs: number; contactMinGapMs: number;
  strangerMax: number; strangerWindowMs: number;
  strangerGlobalMax: number; strangerGlobalWindowMs: number;
  /** strangers may not take the pool below this many unissued EC keys (kept for contacts) */
  reserve: number;
  maxTracked: number;
}
export const DEFAULT_POLICY: PolicyConfig = {
  contactMax: 3, contactWindowMs: DAY, contactMinGapMs: 2000,
  strangerMax: 1, strangerWindowMs: DAY,
  strangerGlobalMax: 5, strangerGlobalWindowMs: HOUR,
  reserve: 5, maxTracked: 1000,
};
export type PolicyResult = { ok: true } | { ok: false; reason: 'too_fast' | 'contact_limit' | 'stranger_limit' | 'stranger_global_limit' | 'pool_reserved' };

export class IssuePolicy {
  readonly cfg: PolicyConfig;
  private per = new Map<string, number[]>();
  private globalStranger: number[] = [];
  constructor(cfg: Partial<PolicyConfig> = {}) { this.cfg = { ...DEFAULT_POLICY, ...cfg }; }

  private recent(id: string, now: number, windowMs: number): number[] {
    const l = (this.per.get(id) ?? []).filter((t) => now - t < windowMs);
    return l;
  }
  /** Does not change state; call record() when the keys were really issued. */
  check(id: string, isContact: boolean, now: number, ecAvailable: number): PolicyResult {
    const c = this.cfg;
    const mine = this.recent(id, now, isContact ? c.contactWindowMs : c.strangerWindowMs);
    if (isContact) {
      if (mine.length && now - mine[mine.length - 1]! < c.contactMinGapMs) return { ok: false, reason: 'too_fast' };
      if (mine.length >= c.contactMax) return { ok: false, reason: 'contact_limit' };
      return { ok: true };
    }
    if (mine.length >= c.strangerMax) return { ok: false, reason: 'stranger_limit' };
    this.globalStranger = this.globalStranger.filter((t) => now - t < c.strangerGlobalWindowMs);
    if (this.globalStranger.length >= c.strangerGlobalMax) return { ok: false, reason: 'stranger_global_limit' };
    if (ecAvailable <= c.reserve) return { ok: false, reason: 'pool_reserved' };
    return { ok: true };
  }
  record(id: string, isContact: boolean, now: number): void {
    const l = this.recent(id, now, Math.max(this.cfg.contactWindowMs, this.cfg.strangerWindowMs));
    l.push(now);
    this.per.set(id, l);
    if (!isContact) this.globalStranger.push(now);
    if (this.per.size > this.cfg.maxTracked) { // bounded memory: forget the oldest-touched identities
      const drop = [...this.per.entries()].sort((x, y) => (x[1][x[1].length - 1] ?? 0) - (y[1][y[1].length - 1] ?? 0)).slice(0, this.per.size - this.cfg.maxTracked);
      for (const [k] of drop) this.per.delete(k);
    }
  }
}
