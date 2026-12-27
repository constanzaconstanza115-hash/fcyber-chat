// Storage abstraction (PRODUCTION_PLAN.md A7/B.3 point 3): the bundle directory and the
// undelivered-ciphertext queue, behind an interface so unit tests run against `MemStore` (no
// Postgres install needed to build or test this package) and only the real deployment uses
// `PgStore` (pgStore.ts) against Railway's Postgres. Ciphertext/bundle bytes only; no sender
// address is ever part of this interface.
import type { Buf } from '@chat/protocol';
import { MAX_ACCOUNTS, MAX_INBOXES, MAX_INBOX_BYTES, MAX_QUEUE, MAX_TOTAL_QUEUE_BYTES, TTL_MS } from './wire.ts';

export type EnqueueResult = 'ok' | 'duplicate' | 'full' | 'busy';
export interface QueuedItem { mid: Buf; body: Buf; queuedAt: number }

export interface Store {
  putBundle(inboxId: Uint8Array, bundle: Uint8Array): Promise<'ok' | 'busy'>;
  getBundle(inboxId: Uint8Array): Promise<Buf | null>;
  enqueue(inboxId: Uint8Array, mid: Uint8Array, body: Uint8Array, now: number): Promise<EnqueueResult>;
  /** Returns true if the item existed (and was deleted). */
  ack(inboxId: Uint8Array, mid: Uint8Array): Promise<boolean>;
  listQueued(inboxId: Uint8Array): Promise<QueuedItem[]>;
  /** Deletes anything older than TTL_SECONDS as of `now`; returns the count dropped. */
  sweep(now: number): Promise<number>;
  isKnownInbox(inboxId: Uint8Array): Promise<boolean>;
  knownInboxCount(): Promise<number>;
  /** True if this inbox has published a bundle (i.e. a real, authenticated account owns it). */
  hasBundle(inboxId: Uint8Array): Promise<boolean>;
  /**
   * Audit 2026-11-12 (impersonation): binds an account uuid to the first identity key that ever
   * authenticated with it. Returns false if the uuid is already bound to a DIFFERENT key. No new
   * information: every published bundle already carries the same (uuid, ik) pair.
   */
  bindAccount(uuid: string, ik: Uint8Array, now: number, provenSince?: number): Promise<boolean>;
  /** The key a uuid is bound to right now (null if none) -- re-checked before issuing a certificate. */
  boundKey(uuid: string): Promise<Buf | null>;
}

export class MemStore implements Store {
  private bundles = new Map<string, Buf>();
  private queues = new Map<string, Map<string, { body: Buf; queuedAt: number }>>();
  // Audit 2026-12-26: bytes queued per inbox and in total (see MAX_INBOX_BYTES in wire.ts).
  private queueBytes = new Map<string, number>();
  private totalBytes = 0;
  // since = when this binding is known to have started: the issue time of a certificate the client
  // showed back, else the moment it was first seen here. lastSeen drives eviction when the map is full.
  private accounts = new Map<string, { ik: Buf; since: number; lastSeen: number }>();

  async hasBundle(inboxId: Uint8Array): Promise<boolean> {
    return this.bundles.has(this.key(inboxId));
  }

  /**
   * Audit 2026-12-17: this map lives in memory only, so after a relay restart the first key to use a
   * uuid used to win -- whoever knew someone's uuid could claim it first and lock that person out until
   * the next restart. Now a key that proves an OLDER binding ([provenSince], from a certificate this
   * relay issued before the restart) replaces a younger one. Still nothing is written to disk.
   */
  async bindAccount(uuid: string, ik: Uint8Array, now: number, provenSince?: number): Promise<boolean> {
    const key = Buffer.from(ik);
    const old = this.accounts.get(uuid);
    if (old) {
      if (old.ik.equals(key)) {
        old.lastSeen = now;
        if (provenSince !== undefined && provenSince < old.since) old.since = provenSince;
        return true;
      }
      if (provenSince === undefined || provenSince >= old.since) return false;
      this.accounts.set(uuid, { ik: key, since: provenSince, lastSeen: now });
      return true;
    }
    if (this.accounts.size >= MAX_ACCOUNTS && !this.evictOne(now)) return false;
    this.accounts.set(uuid, { ik: key, since: provenSince ?? now, lastSeen: now });
    return true;
  }

  async boundKey(uuid: string): Promise<Buf | null> {
    return this.accounts.get(uuid)?.ik ?? null;
  }

  /** Full map: drop the binding unused the longest, if it has been idle at least a day (else refuse). */
  private evictOne(now: number): boolean {
    let victim: string | null = null;
    let oldest = Infinity;
    for (const [u, a] of this.accounts) if (a.lastSeen < oldest) { oldest = a.lastSeen; victim = u; }
    if (victim === null || now - oldest < 24 * 3600_000) return false;
    this.accounts.delete(victim);
    return true;
  }

  private key(b: Uint8Array): string {
    return Buffer.from(b).toString('hex');
  }

  private knownCount(): number {
    return new Set([...this.bundles.keys(), ...this.queues.keys()]).size;
  }

  async isKnownInbox(inboxId: Uint8Array): Promise<boolean> {
    const k = this.key(inboxId);
    return this.bundles.has(k) || this.queues.has(k);
  }

  async knownInboxCount(): Promise<number> {
    return this.knownCount();
  }

  async putBundle(inboxId: Uint8Array, bundle: Uint8Array): Promise<'ok' | 'busy'> {
    const k = this.key(inboxId);
    if (!(await this.isKnownInbox(inboxId)) && this.knownCount() >= MAX_INBOXES) return 'busy';
    this.bundles.set(k, Buffer.from(bundle));
    return 'ok';
  }

  async getBundle(inboxId: Uint8Array): Promise<Buf | null> {
    return this.bundles.get(this.key(inboxId)) ?? null;
  }

  async enqueue(inboxId: Uint8Array, mid: Uint8Array, body: Uint8Array, now: number): Promise<EnqueueResult> {
    const k = this.key(inboxId);
    if (!(await this.isKnownInbox(inboxId)) && this.knownCount() >= MAX_INBOXES) return 'busy';
    let q = this.queues.get(k);
    if (!q) { q = new Map(); this.queues.set(k, q); }
    const mk = this.key(mid);
    if (q.has(mk)) return 'duplicate';
    const used = this.queueBytes.get(k) ?? 0;
    if (q.size >= MAX_QUEUE || used + body.length > MAX_INBOX_BYTES || this.totalBytes + body.length > MAX_TOTAL_QUEUE_BYTES) {
      if (q.size === 0) this.queues.delete(k);
      return 'full';
    }
    q.set(mk, { body: Buffer.from(body), queuedAt: now });
    this.queueBytes.set(k, used + body.length);
    this.totalBytes += body.length;
    return 'ok';
  }

  /** Bookkeeping for one removed item; drops the per-inbox counter when the queue empties. */
  private released(k: string, n: number, emptied: boolean): void {
    this.totalBytes = Math.max(0, this.totalBytes - n);
    if (emptied) this.queueBytes.delete(k);
    else this.queueBytes.set(k, Math.max(0, (this.queueBytes.get(k) ?? 0) - n));
  }

  /** TEST ONLY: bytes currently queued (total, or for one inbox). */
  _queuedBytes(inboxId?: Uint8Array): number {
    return inboxId ? (this.queueBytes.get(this.key(inboxId)) ?? 0) : this.totalBytes;
  }

  async ack(inboxId: Uint8Array, mid: Uint8Array): Promise<boolean> {
    const k = this.key(inboxId);
    const q = this.queues.get(k);
    if (!q) return false;
    const mk = this.key(mid);
    const item = q.get(mk);
    if (!item) return false;
    q.delete(mk);
    if (q.size === 0) this.queues.delete(k);
    this.released(k, item.body.length, q.size === 0);
    return true;
  }

  async listQueued(inboxId: Uint8Array): Promise<QueuedItem[]> {
    const q = this.queues.get(this.key(inboxId));
    if (!q) return [];
    return [...q.entries()].map(([mk, v]) => ({ mid: Buffer.from(mk, 'hex'), body: v.body, queuedAt: v.queuedAt }));
  }

  async sweep(now: number): Promise<number> {
    let dropped = 0;
    for (const [k, q] of [...this.queues]) {
      for (const [mk, v] of [...q]) {
        if (now - v.queuedAt >= TTL_MS) { q.delete(mk); dropped++; this.released(k, v.body.length, q.size === 0); }
      }
      if (q.size === 0) { this.queues.delete(k); this.queueBytes.delete(k); }
    }
    return dropped;
  }

  /** Test-only helper mirroring relay.py's `relay.bundles[k] = b"x"` inbox-limit test setup. */
  _setBundleRaw(inboxId: Uint8Array, bundle: Uint8Array): void {
    this.bundles.set(this.key(inboxId), Buffer.from(bundle));
  }

  /** TEST ONLY (ported from relay/testdump.py): dumps RAM state for `test_static_scan`-style assertions. Never called in production. */
  dumpState(): unknown {
    return {
      bundles: Object.fromEntries([...this.bundles].map(([k, v]) => [k, v.toString('hex')])),
      queues: Object.fromEntries(
        [...this.queues].map(([k, q]) => [k, Object.fromEntries([...q].map(([mk, v]) => [mk, [v.queuedAt, v.body.toString('hex')]]))]),
      ),
    };
  }
}
