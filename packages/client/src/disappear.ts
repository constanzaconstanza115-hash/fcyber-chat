// Disappearing-message rules (docs/PLAN_PHASE0_1.md C.2). Pure logic with an injected clock.
//  - Plaintext is kept ONLY as Uint8Array inside this object, never written anywhere.
//  - Unopened: expires 3 h after the relay first queued it (arrival time minus the relay-reported age).
//  - Opened: deleted exactly ttl seconds (30, or 20 if the profile says so) after opening. No countdown is exposed.
//  - Own sent copy: deleted ttl seconds after sending.
//  - Deletion zero-fills the bytes, drops every reference, and leaves a placeholder; consecutive ones merge.
import type { Clock } from './clock.ts';

export const UNOPENED_TTL_MS = 3 * 3600_000;
export type Dir = 'in' | 'out';

interface Entry {
  mid: string; peer: string; dir: Dir;
  text: Uint8Array; quote: Uint8Array | null;
  state: 'unopened' | 'opened' | 'sent';
  opened: boolean; // text already handed to the UI by open()
  timer: unknown;
}
export type LogItem = { kind: 'msg'; mid: string } | { kind: 'gone'; count: number } | { kind: 'expired'; count: number } | { kind: 'peerwiped' };
export interface ViewItem {
  kind: 'msg' | 'gone' | 'expired' | 'peerwiped';
  mid?: string; dir?: Dir; status?: 'new' | 'opened' | 'sent';
  count?: number;
  text?: Uint8Array; quote?: Uint8Array | null; // present only while an opened/sent message is alive; NEVER for unopened ones
}
export type Preview = 'none' | 'new' | 'opened' | 'expired' | 'wiped';

export class Disappear {
  private readonly clock: Clock;
  private ttlMs: number;
  private readonly entries = new Map<string, Entry>();
  private readonly logs = new Map<string, LogItem[]>();
  onChange: (peer: string) => void = () => {};

  constructor(clock: Clock, ttlSeconds: 20 | 30 = 30) {
    this.clock = clock;
    this.ttlMs = ttlSeconds * 1000;
  }
  ttlSeconds(): number { return this.ttlMs / 1000; }
  setTtl(seconds: number): void {
    if (seconds !== 20 && seconds !== 30) throw new Error('bad_ttl');
    this.ttlMs = seconds * 1000;
  }
  private log(peer: string): LogItem[] { let l = this.logs.get(peer); if (!l) { l = []; this.logs.set(peer, l); } return l; }

  /** Takes ownership of `text` and `quote` (they are zero-filled on deletion; the caller must not keep copies). */
  addIncoming(peer: string, mid: string, text: Uint8Array, quote: Uint8Array | null, ageMin: number): void {
    if (this.entries.has(mid)) { text.fill(0); quote?.fill(0); return; }
    const remaining = UNOPENED_TTL_MS - Math.max(0, ageMin) * 60_000;
    const e: Entry = { mid, peer, dir: 'in', text, quote, state: 'unopened', opened: false, timer: null };
    this.entries.set(mid, e);
    this.log(peer).push({ kind: 'msg', mid });
    if (remaining <= 0) { this.remove(e, 'expired'); return; }
    e.timer = this.clock.setTimeout(() => this.remove(e, 'expired'), remaining);
    this.onChange(peer);
  }

  addOutgoing(peer: string, mid: string, text: Uint8Array, quote: Uint8Array | null): void {
    const e: Entry = { mid, peer, dir: 'out', text, quote, state: 'sent', opened: true, timer: null };
    this.entries.set(mid, e);
    this.log(peer).push({ kind: 'msg', mid });
    e.timer = this.clock.setTimeout(() => this.remove(e, 'gone'), this.ttlMs);
    this.onChange(peer);
  }

  /** Hands the text to the caller ONCE and starts the deletion timer. Returns null if unknown, expired, own, or already opened. */
  open(mid: string): { text: Uint8Array; quote: Uint8Array | null; peer: string } | null {
    const e = this.entries.get(mid);
    if (!e || e.dir !== 'in' || e.opened) return null;
    e.opened = true;
    e.state = 'opened';
    this.clock.clearTimeout(e.timer);
    e.timer = this.clock.setTimeout(() => this.remove(e, 'gone'), this.ttlMs);
    this.onChange(e.peer);
    return { text: e.text, quote: e.quote, peer: e.peer };
  }

  /** Alive text for a reply quote (opened or own messages only). */
  textOf(mid: string): Uint8Array | null {
    const e = this.entries.get(mid);
    return e && (e.opened || e.dir === 'out') ? e.text : null;
  }

  private remove(e: Entry, kind: 'gone' | 'expired'): void {
    this.clock.clearTimeout(e.timer);
    e.text.fill(0);
    e.quote?.fill(0);
    this.entries.delete(e.mid);
    const l = this.log(e.peer);
    const i = l.findIndex((x) => x.kind === 'msg' && x.mid === e.mid);
    if (i >= 0) {
      const prev = l[i - 1], next = l[i + 1];
      l[i] = { kind, count: 1 };
      if (next && next.kind === kind) { (l[i] as { count: number }).count += (next as { count: number }).count; l.splice(i + 1, 1); }
      if (prev && prev.kind === kind) { (prev as { count: number }).count += (l[i] as { count: number }).count; l.splice(i, 1); }
    }
    this.onChange(e.peer);
  }

  view(peer: string): ViewItem[] {
    return this.log(peer).map((x): ViewItem => {
      if (x.kind === 'peerwiped') return { kind: 'peerwiped' };
      if (x.kind !== 'msg') return { kind: x.kind, count: x.count };
      const e = this.entries.get(x.mid)!;
      if (e.state === 'unopened') return { kind: 'msg', mid: e.mid, dir: 'in', status: 'new' };
      return { kind: 'msg', mid: e.mid, dir: e.dir, status: e.state === 'sent' ? 'sent' : 'opened', text: e.text, quote: e.quote };
    });
  }
  preview(peer: string): Preview {
    const l = this.log(peer);
    if (l.length === 0) return 'none';
    if (l.some((x) => x.kind === 'msg' && this.entries.get(x.mid)?.state === 'unopened')) return 'new';
    const last = l[l.length - 1]!;
    return last.kind === 'expired' ? 'expired' : last.kind === 'peerwiped' ? 'wiped' : 'opened';
  }
  unreadCount(peer: string): number {
    return this.log(peer).filter((x) => x.kind === 'msg' && this.entries.get(x.mid)?.state === 'unopened').length;
  }
  has(mid: string): boolean { return this.entries.has(mid); }
  size(): number { return this.entries.size; }

  /**
   * "Delete chat": zero-fills and forgets every message of one conversation (sent, opened, unopened), cancels their timers and
   * drops the history of placeholders. With `byPeer` the only thing left is one neutral line saying the other person deleted it.
   * Returns how many messages were erased.
   */
  wipePeer(peer: string, byPeer: boolean): number {
    let n = 0;
    for (const e of [...this.entries.values()]) {
      if (e.peer !== peer) continue;
      this.clock.clearTimeout(e.timer);
      e.timer = null;
      e.text.fill(0); e.quote?.fill(0);
      this.entries.delete(e.mid);
      n++;
    }
    if (byPeer) this.logs.set(peer, [{ kind: 'peerwiped' }]); else this.logs.delete(peer);
    this.onChange(peer);
    return n;
  }

  /** Shutdown: zero everything. */
  wipe(): void {
    for (const e of this.entries.values()) { this.clock.clearTimeout(e.timer); e.text.fill(0); e.quote?.fill(0); }
    this.entries.clear();
    this.logs.clear();
  }
}
