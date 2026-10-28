// Injected clock so the disappearing rules can be tested without waiting.
export interface Clock {
  now(): number;
  setTimeout(fn: () => void, ms: number): unknown;
  clearTimeout(h: unknown): void;
}

export const realClock: Clock = {
  now: () => Date.now(),
  setTimeout: (fn, ms) => { const h = setTimeout(fn, ms); h.unref?.(); return h; },
  clearTimeout: (h) => clearTimeout(h as NodeJS.Timeout),
};

/** Manual clock: time only moves with advance(); due timers fire in order. */
export class FakeClock implements Clock {
  private t: number;
  private seq = 0;
  private timers = new Map<number, { at: number; fn: () => void }>();
  constructor(start = 1_800_000_000_000) { this.t = start; }
  now(): number { return this.t; }
  setTimeout(fn: () => void, ms: number): unknown { const id = ++this.seq; this.timers.set(id, { at: this.t + Math.max(0, ms), fn }); return id; }
  clearTimeout(h: unknown): void { this.timers.delete(h as number); }
  pending(): number { return this.timers.size; }
  advance(ms: number): void {
    const target = this.t + ms;
    for (;;) {
      let nextId = -1, nextAt = Infinity;
      for (const [id, tm] of this.timers) if (tm.at <= target && (tm.at < nextAt || (tm.at === nextAt && id < nextId))) { nextId = id; nextAt = tm.at; }
      if (nextId < 0) break;
      const tm = this.timers.get(nextId)!;
      this.timers.delete(nextId);
      this.t = Math.max(this.t, tm.at);
      tm.fn();
    }
    this.t = target;
  }
}
