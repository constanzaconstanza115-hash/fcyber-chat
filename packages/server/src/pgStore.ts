// Real Postgres-backed `Store` (PRODUCTION_PLAN.md A7/B.3 point 3), used only on a real
// deployment (Railway staging/production) -- NOT exercised by this package's local test suite,
// which runs against `MemStore` instead (no local Postgres install; the builder was told not to
// install anything without asking, and an in-memory implementation plus a real-Postgres-only
// deployment path was the plan's own suggested way around that). Every query is parameterised;
// ciphertext/bundle bytes only, never a sender address.
import pg from 'pg';
import type { Buf } from '@chat/protocol';
import { MAX_INBOXES, MAX_QUEUE, TTL_MS } from './wire.ts';
import type { EnqueueResult, QueuedItem, Store } from './store.ts';

export const SCHEMA_SQL = `
CREATE TABLE IF NOT EXISTS bundles (
  inbox_id BYTEA PRIMARY KEY,
  bundle BYTEA NOT NULL
);
CREATE TABLE IF NOT EXISTS queue (
  inbox_id BYTEA NOT NULL,
  mid BYTEA NOT NULL,
  body BYTEA NOT NULL,
  queued_at BIGINT NOT NULL,
  PRIMARY KEY (inbox_id, mid)
);
CREATE INDEX IF NOT EXISTS queue_queued_at_idx ON queue (queued_at);
CREATE TABLE IF NOT EXISTS accounts (
  uuid TEXT PRIMARY KEY,
  ik BYTEA NOT NULL
);
`;

export class PgStore implements Store {
  private readonly pool: pg.Pool;
  constructor(pool: pg.Pool) {
    this.pool = pool;
  }

  static async connect(connectionString: string): Promise<PgStore> {
    const pool = new pg.Pool({ connectionString });
    // An idle client losing its connection emits 'error' on the pool; with no listener Node
    // treats that as an uncaught exception and the whole relay exits (audit 2026-11-12).
    pool.on('error', () => {});
    await pool.query(SCHEMA_SQL);
    return new PgStore(pool);
  }

  async close(): Promise<void> {
    await this.pool.end();
  }

  async isKnownInbox(inboxId: Uint8Array): Promise<boolean> {
    const r = await this.pool.query(
      'SELECT 1 FROM bundles WHERE inbox_id = $1 UNION SELECT 1 FROM queue WHERE inbox_id = $1 LIMIT 1',
      [inboxId],
    );
    return r.rowCount! > 0;
  }

  async knownInboxCount(): Promise<number> {
    const r = await this.pool.query(
      'SELECT COUNT(*) AS n FROM (SELECT inbox_id FROM bundles UNION SELECT inbox_id FROM queue) t',
    );
    return Number(r.rows[0].n);
  }

  async hasBundle(inboxId: Uint8Array): Promise<boolean> {
    const r = await this.pool.query('SELECT 1 FROM bundles WHERE inbox_id = $1', [inboxId]);
    return r.rowCount! > 0;
  }

  // Postgres keeps bindings across restarts, so the restart race fixed in MemStore does not apply.
  async bindAccount(uuid: string, ik: Uint8Array, _now: number, _provenSince?: number): Promise<boolean> {
    await this.pool.query('INSERT INTO accounts (uuid, ik) VALUES ($1, $2) ON CONFLICT (uuid) DO NOTHING', [uuid, ik]);
    const r = await this.pool.query('SELECT ik FROM accounts WHERE uuid = $1', [uuid]);
    const bound: Buf | undefined = r.rows[0]?.ik;
    return !!bound && Buffer.from(bound).equals(Buffer.from(ik));
  }

  async boundKey(uuid: string): Promise<Buf | null> {
    const r = await this.pool.query('SELECT ik FROM accounts WHERE uuid = $1', [uuid]);
    return r.rows[0]?.ik ? Buffer.from(r.rows[0].ik) : null;
  }

  async putBundle(inboxId: Uint8Array, bundle: Uint8Array): Promise<'ok' | 'busy'> {
    if (!(await this.isKnownInbox(inboxId)) && (await this.knownInboxCount()) >= MAX_INBOXES) return 'busy';
    await this.pool.query(
      'INSERT INTO bundles (inbox_id, bundle) VALUES ($1, $2) ON CONFLICT (inbox_id) DO UPDATE SET bundle = EXCLUDED.bundle',
      [inboxId, bundle],
    );
    return 'ok';
  }

  async getBundle(inboxId: Uint8Array): Promise<Buf | null> {
    const r = await this.pool.query('SELECT bundle FROM bundles WHERE inbox_id = $1', [inboxId]);
    return r.rows[0]?.bundle ?? null;
  }

  async enqueue(inboxId: Uint8Array, mid: Uint8Array, body: Uint8Array, now: number): Promise<EnqueueResult> {
    if (!(await this.isKnownInbox(inboxId)) && (await this.knownInboxCount()) >= MAX_INBOXES) return 'busy';
    const existing = await this.pool.query('SELECT 1 FROM queue WHERE inbox_id = $1 AND mid = $2', [inboxId, mid]);
    if (existing.rowCount! > 0) return 'duplicate';
    const count = await this.pool.query('SELECT COUNT(*) AS n FROM queue WHERE inbox_id = $1', [inboxId]);
    if (Number(count.rows[0].n) >= MAX_QUEUE) return 'full';
    // ON CONFLICT: two sends of the same mid racing past the SELECT above used to raise a
    // unique-violation error, which crashed the relay (audit 2026-11-12). Now the loser is just
    // a 'duplicate', same as the sequential case.
    const r = await this.pool.query(
      'INSERT INTO queue (inbox_id, mid, body, queued_at) VALUES ($1, $2, $3, $4) ON CONFLICT (inbox_id, mid) DO NOTHING',
      [inboxId, mid, body, now],
    );
    return r.rowCount! > 0 ? 'ok' : 'duplicate';
  }

  async ack(inboxId: Uint8Array, mid: Uint8Array): Promise<boolean> {
    const r = await this.pool.query('DELETE FROM queue WHERE inbox_id = $1 AND mid = $2', [inboxId, mid]);
    return r.rowCount! > 0;
  }

  async listQueued(inboxId: Uint8Array): Promise<QueuedItem[]> {
    const r = await this.pool.query('SELECT mid, body, queued_at FROM queue WHERE inbox_id = $1 ORDER BY queued_at', [inboxId]);
    return r.rows.map((row: { mid: Buf; body: Buf; queued_at: string }) => ({ mid: row.mid, body: row.body, queuedAt: Number(row.queued_at) }));
  }

  async sweep(now: number): Promise<number> {
    const r = await this.pool.query('DELETE FROM queue WHERE queued_at <= $1', [now - TTL_MS]);
    return r.rowCount ?? 0;
  }
}
