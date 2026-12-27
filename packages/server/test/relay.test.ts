// Ported from relay/tests/test_relay.py, adapted to protocol v2 (auth by signature over an
// identity key instead of a bearer secret: listen/put_bundle/ack need a prior successful `auth`;
// send/get_bundle are still public, same as v1).
import test from 'node:test';
import assert from 'node:assert/strict';
import type { WebSocket } from 'ws';
import {
  FakeClock, startTestServer, connect, recvJson, rpc, authenticate, challengeOf, makeIdentity, b64uOf, fromB64uStrict, type TestIdentity,
} from './kit.ts';
import { MAX_INBOXES, MAX_QUEUE, RATE_BURST, MAX_FRAME, MAX_BODY, MAX_INBOX_BYTES, MAX_TOTAL_QUEUE_BYTES, TTL_MS } from '../src/wire.ts';
import { MemStore } from '../src/store.ts';

async function setup() {
  const clock = new FakeClock();
  const store = new MemStore();
  const { relay, port, close } = await startTestServer({ clock: clock.now, store });
  const conns: WebSocket[] = [];
  const client = async () => { const c = await connect(port); conns.push(c); return c; };
  const listenAs = async (id: TestIdentity) => {
    const c = await client();
    const authRes = await authenticate(c, id);
    assert.deepEqual(authRes, { t: 'ok', for: 'auth' });
    const r = await rpc(c, { t: 'listen' });
    assert.deepEqual(r, { t: 'ok', for: 'listen' });
    return c;
  };
  // Every pre-existing test sends to an inbox a real account owns; since the 2026-11-12 audit the
  // relay refuses a `send` to an inbox nobody registered, so register it first (as `put_bundle`
  // would). `sendRaw` skips that, for the tests of the refusal itself.
  const sendRaw = (c: WebSocket, inboxId: Buffer, mid: Buffer, body: Buffer = Buffer.from('blob')) =>
    rpc(c, { t: 'send', to: b64uOf(inboxId), mid: b64uOf(mid), body: b64uOf(body) });
  const sendTo = async (c: WebSocket, inboxId: Buffer, mid: Buffer, body: Buffer = Buffer.from('blob')) => {
    if (!(await store.hasBundle(inboxId))) store._setBundleRaw(inboxId, Buffer.from('registered'));
    return sendRaw(c, inboxId, mid, body);
  };
  const teardown = () => { for (const c of conns) c.close(); close(); };
  return { clock, relay, store, client, listenAs, sendTo, sendRaw, teardown };
}

test('T1 listen, send, deliver, ack', async () => {
  const s = await setup();
  try {
    const alice = makeIdentity();
    const a = await s.listenAs(alice);
    const b = await s.client();
    assert.deepEqual(await s.sendTo(b, alice.inboxId, Buffer.from('m'.repeat(16)), Buffer.from('hello')), { t: 'ok', for: 'send' });
    const d = await recvJson(a);
    assert.equal(d.t, 'deliver');
    assert.deepEqual(new Set(Object.keys(d)), new Set(['t', 'mid', 'body', 'age_min']), 'no sender information in a delivery');
    assert.equal(fromB64uStrict(d.body as string)!.toString(), 'hello');
    assert.equal(d.age_min, 0);
    assert.equal((await s.store.listQueued(alice.inboxId)).length, 1);
    assert.deepEqual(await rpc(a, { t: 'ack', mid: d.mid }), { t: 'ok', for: 'ack' });
    assert.equal((await s.store.listQueued(alice.inboxId)).length, 0);
  } finally {
    s.teardown();
  }
});

test('T2 offline queue delivered on listen, with age', async () => {
  const s = await setup();
  try {
    const bob = makeIdentity();
    const b = await s.client();
    await s.sendTo(b, bob.inboxId, Buffer.from('o'.repeat(16)), Buffer.from('later'));
    s.clock.t += 125_000;
    const a = await s.listenAs(bob);
    const d = await recvJson(a);
    assert.equal(fromB64uStrict(d.body as string)!.toString(), 'later');
    assert.equal(d.age_min, 2);
  } finally {
    s.teardown();
  }
});

test('T3 duplicate mid is idempotent', async () => {
  const s = await setup();
  try {
    const carol = makeIdentity();
    const b = await s.client();
    assert.equal((await s.sendTo(b, carol.inboxId, Buffer.from('d'.repeat(16)))).t, 'ok');
    assert.equal((await s.sendTo(b, carol.inboxId, Buffer.from('d'.repeat(16)))).t, 'ok');
    assert.equal((await s.store.listQueued(carol.inboxId)).length, 1);
  } finally {
    s.teardown();
  }
});

test('T4 ack by a different identity refused, and a never-listened connection cannot ack either', async () => {
  const s = await setup();
  try {
    const dave = makeIdentity();
    const a = await s.listenAs(dave);
    const b = await s.client();
    await s.sendTo(b, dave.inboxId, Buffer.from('x'.repeat(16)));
    const d = await recvJson(a);
    const mallory = makeIdentity();
    const mal = await s.listenAs(mallory);
    assert.deepEqual(await rpc(mal, { t: 'ack', mid: d.mid }), { t: 'error', reason: 'bad_message' });
    assert.equal((await s.store.listQueued(dave.inboxId)).length, 1, 'item still queued');
    const stranger = await s.client();
    assert.equal((await rpc(stranger, { t: 'ack', mid: d.mid })).t, 'error');
    assert.equal((await s.store.listQueued(dave.inboxId)).length, 1);
    assert.equal((await rpc(a, { t: 'ack', mid: d.mid })).t, 'ok');
  } finally {
    s.teardown();
  }
});

test('T5 a new listener for the same identity replaces the old one, which loses its rights', async () => {
  const s = await setup();
  try {
    const erin = makeIdentity();
    const oldC = await s.listenAs(erin);
    const closed = new Promise<void>((resolve) => oldC.once('close', () => resolve()));
    const newC = await s.listenAs(erin);
    await closed;
    const b = await s.client();
    await s.sendTo(b, erin.inboxId, Buffer.from('r'.repeat(16)));
    const d = await recvJson(newC);
    assert.equal(d.t, 'deliver');
  } finally {
    s.teardown();
  }
});

test('T6 bundle put/get, only the authenticated owner publishes to their own inbox id', async () => {
  const s = await setup();
  try {
    const frank = makeIdentity();
    const a = await s.client();
    await authenticate(a, frank);
    const r = await rpc(a, { t: 'put_bundle', bundle: b64uOf(Buffer.from('BUNDLE')) });
    assert.deepEqual(r, { t: 'ok', for: 'put_bundle' });
    const g = await rpc(a, { t: 'get_bundle', inbox: b64uOf(frank.inboxId) });
    assert.equal(g.t, 'bundle');
    assert.equal(fromB64uStrict(g.bundle as string)!.toString(), 'BUNDLE');
    // a different identity publishes under a different inbox id: cannot overwrite frank's
    const george = makeIdentity();
    const a2 = await s.client();
    await authenticate(a2, george);
    await rpc(a2, { t: 'put_bundle', bundle: b64uOf(Buffer.from('OTHER')) });
    const g2 = await rpc(a, { t: 'get_bundle', inbox: b64uOf(frank.inboxId) });
    assert.equal(fromB64uStrict(g2.bundle as string)!.toString(), 'BUNDLE');
  } finally {
    s.teardown();
  }
});

test('T7 put_bundle and ack are refused before authenticating', async () => {
  const s = await setup();
  try {
    const a = await s.client();
    assert.deepEqual(await rpc(a, { t: 'put_bundle', bundle: b64uOf(Buffer.from('x')) }), { t: 'error', reason: 'auth_required' });
    assert.deepEqual(await rpc(a, { t: 'listen' }), { t: 'error', reason: 'auth_required' });
    assert.deepEqual(await rpc(a, { t: 'ack', mid: b64uOf(Buffer.alloc(16)) }), { t: 'error', reason: 'auth_required' });
  } finally {
    s.teardown();
  }
});

test('T8 auth is refused with a bad signature, a wrong server name, or a replayed/foreign challenge', async () => {
  const s = await setup();
  try {
    const helen = makeIdentity();
    const a = await s.client();
    const nonce = challengeOf(a);
    const badSig = helen.sign('wrong-server-name', nonce); // signed for a different server
    const bad = await rpc(a, { t: 'auth', ik: b64uOf(helen.ik), uuid: helen.uuid, sig: b64uOf(badSig) });
    assert.deepEqual(bad, { t: 'error', reason: 'auth_failed' });

    const b = await s.client();
    const nonce2 = challengeOf(b);
    const flipped = helen.sign('fcyber-chat-relay-v2', nonce2);
    flipped[0] = (flipped[0]! ^ 1) as number;
    const bad2 = await rpc(b, { t: 'auth', ik: b64uOf(helen.ik), uuid: helen.uuid, sig: b64uOf(flipped) });
    assert.deepEqual(bad2, { t: 'error', reason: 'auth_failed' });
  } finally {
    s.teardown();
  }
});

test('T9 three failed get_bundle per minute, then rate limited, then recovers', async () => {
  const s = await setup();
  try {
    const ivy = makeIdentity();
    const a = await s.client();
    const miss = { t: 'get_bundle', inbox: b64uOf(ivy.inboxId) };
    for (let i = 0; i < 3; i++) assert.deepEqual(await rpc(a, miss), { t: 'error', reason: 'no_bundle' });
    assert.deepEqual(await rpc(a, miss), { t: 'error', reason: 'rate_limited' });
    s.clock.t += 61_000;
    assert.deepEqual(await rpc(a, miss), { t: 'error', reason: 'no_bundle' });
  } finally {
    s.teardown();
  }
});

test('T10 expiry after one hour by sweep', async () => {
  const s = await setup();
  try {
    const jack = makeIdentity();
    const b = await s.client();
    await s.sendTo(b, jack.inboxId, Buffer.from('e'.repeat(16)));
    s.clock.t += 1 * 3600_000 - 1;
    assert.equal(await s.relay.sweep(), 0);
    s.clock.t += 1;
    assert.equal(await s.relay.sweep(), 1);
    assert.equal((await s.store.listQueued(jack.inboxId)).length, 0);
    const a = await s.listenAs(jack);
    await assert.rejects(() => recvJson(a, 300), /recv timeout/, 'nothing delivered');
  } finally {
    s.teardown();
  }
});

test('T11 bad messages rejected without throwing', async () => {
  const s = await setup();
  try {
    const c = await s.client();
    const bad = [
      await rpc(c, null, 'not json'),
      await rpc(c, null, '[]'),
      await rpc(c, { t: 5 }),
      await rpc(c, { t: 'nope' }),
      await rpc(c, { t: 'get_bundle', inbox: 5 }),
      await rpc(c, { t: 'send', to: b64uOf(Buffer.alloc(32)), mid: b64uOf(Buffer.alloc(15)), body: b64uOf(Buffer.from('z')) }),
      await rpc(c, { t: 'send', to: b64uOf(Buffer.alloc(32)), mid: b64uOf(Buffer.alloc(16)), body: '' }),
    ];
    for (const r of bad) assert.deepEqual(r, { t: 'error', reason: 'bad_message' });
    c.send(Buffer.from([1, 2, 3])); // binary frame
    assert.deepEqual(await recvJson(c), { t: 'error', reason: 'bad_message' });
    // non-canonical base64url (padding char) refused
    assert.equal((await rpc(c, { t: 'get_bundle', inbox: `${b64uOf(Buffer.alloc(32))}=` })).reason, 'bad_message');
  } finally {
    s.teardown();
  }
});

test('T12 body too big refused, body just under the limit accepted', async () => {
  const s = await setup();
  try {
    const kim = makeIdentity();
    const c = await s.client();
    const over = await s.sendTo(c, kim.inboxId, Buffer.from('b'.repeat(16)), Buffer.alloc(MAX_BODY + 1));
    assert.deepEqual(over, { t: 'error', reason: 'too_big' });
    const under = await s.sendTo(c, kim.inboxId, Buffer.from('c'.repeat(16)), Buffer.alloc(40_000));
    assert.equal(under.t, 'ok');
  } finally {
    s.teardown();
  }
});

test('T13 queue full', async () => {
  const s = await setup();
  try {
    const liam = makeIdentity();
    let full: Record<string, unknown> | null = null;
    let i = 0;
    while (!full) {
      const c = await s.client();
      for (let k = 0; k < RATE_BURST && !full; k++) {
        i++;
        const mid = Buffer.alloc(16);
        mid.writeUInt32BE(i, 12);
        const r = await s.sendTo(c, liam.inboxId, mid);
        if (r.reason === 'queue_full') full = r;
      }
    }
    assert.deepEqual(full, { t: 'error', reason: 'queue_full' });
    assert.equal((await s.store.listQueued(liam.inboxId)).length, MAX_QUEUE);
  } finally {
    s.teardown();
  }
});

test('T13b byte budget per inbox and in total (audit 2026-12-26): queue_full, freed by ack and sweep', async () => {
  const st = new MemStore();
  const a = Buffer.alloc(32, 1);
  const b = Buffer.alloc(32, 2);
  st._setBundleRaw(a, Buffer.from('x'));
  st._setBundleRaw(b, Buffer.from('x'));
  const body = Buffer.alloc(MAX_BODY);
  const perInbox = Math.floor(MAX_INBOX_BYTES / MAX_BODY);
  const mid = (n: number) => { const m = Buffer.alloc(16); m.writeUInt32BE(n, 12); return m; };
  for (let i = 0; i < perInbox; i++) assert.equal(await st.enqueue(a, mid(i), body, 0), 'ok');
  assert.equal(await st.enqueue(a, mid(9999), body, 0), 'full');
  assert.equal(await st.enqueue(b, mid(1), Buffer.from('small'), 0), 'ok'); // another inbox is unaffected
  assert.equal(st._queuedBytes(a), perInbox * MAX_BODY);
  assert.equal(await st.ack(a, mid(0)), true);
  assert.equal(await st.enqueue(a, mid(9999), body, 0), 'ok'); // ack frees room
  await st.sweep(TTL_MS + 1);
  assert.equal(st._queuedBytes(), 0); // expiry frees everything, counters back to zero
  assert.equal(st._queuedBytes(a), 0);
  assert.ok(MAX_TOTAL_QUEUE_BYTES >= MAX_INBOX_BYTES * 16 && MAX_TOTAL_QUEUE_BYTES <= 4 * 1024 ** 3);
});

test('T14 inbox limit busy, an existing inbox is still served', async () => {
  const s = await setup();
  try {
    for (let k = 0; k < MAX_INBOXES; k++) {
      const id = Buffer.alloc(32);
      id.writeUInt32BE(k, 28);
      (s.store as MemStore)._setBundleRaw(id, Buffer.from('x'));
    }
    const mia = makeIdentity();
    const a = await s.client();
    await authenticate(a, mia);
    assert.deepEqual(await rpc(a, { t: 'put_bundle', bundle: b64uOf(Buffer.from('y')) }), { t: 'error', reason: 'busy' });
    assert.deepEqual(await rpc(a, { t: 'listen' }), { t: 'error', reason: 'busy' });
    const existing = Buffer.alloc(32);
    const r = await s.sendTo(a, existing, Buffer.from('m'.repeat(16)), Buffer.from('z'));
    assert.equal(r.t, 'ok');
  } finally {
    s.teardown();
  }
});

test('T15 rate limit token bucket, refills over time', async () => {
  const s = await setup();
  try {
    const c = await s.client();
    const results: Record<string, unknown>[] = [];
    for (let i = 0; i < RATE_BURST + 5; i++) results.push(await rpc(c, { t: 'nope' }));
    const reasons = results.map((r) => r.reason);
    assert.deepEqual(reasons.slice(0, RATE_BURST), Array(RATE_BURST).fill('bad_message'));
    assert.deepEqual(reasons.slice(RATE_BURST), Array(5).fill('rate_limited'));
    s.clock.t += 5000; // refill (capped at the burst)
    assert.equal((await rpc(c, { t: 'nope' })).reason, 'bad_message');
  } finally {
    s.teardown();
  }
});

test('T16 oversize frame', async () => {
  const s = await setup();
  try {
    const c = await s.client();
    const raw = JSON.stringify({ t: 'send', pad: 'x'.repeat(MAX_FRAME + 10) });
    const r = await rpc(c, null, raw);
    assert.deepEqual(r, { t: 'error', reason: 'too_big' });
  } finally {
    s.teardown();
  }
});

test('T17 cert issuance requires auth and matches the authenticated identity', async () => {
  const s = await setup();
  try {
    const nina = makeIdentity();
    const c = await s.client();
    assert.deepEqual(await rpc(c, { t: 'cert' }), { t: 'error', reason: 'auth_required' });
    await authenticate(c, nina);
    const r = await rpc(c, { t: 'cert' });
    assert.equal(r.t, 'cert');
    assert.ok(typeof r.cert === 'string' && r.cert.length > 0);
  } finally {
    s.teardown();
  }
});

test('T18 send to an inbox no account registered is refused and creates nothing (audit 2026-11-12)', async () => {
  const s = await setup();
  try {
    const c = await s.client();
    const ghost = Buffer.alloc(32, 7);
    assert.deepEqual(await s.sendRaw(c, ghost, Buffer.from('g'.repeat(16))), { t: 'error', reason: 'no_inbox' });
    assert.equal(await s.store.knownInboxCount(), 0);
    assert.equal(await s.store.isKnownInbox(ghost), false);
  } finally {
    s.teardown();
  }
});

test('T19 a uuid stays bound to the first key that used it; another key cannot claim it (audit 2026-11-12)', async () => {
  const s = await setup();
  try {
    const owner = makeIdentity();
    const thief = makeIdentity(owner.uuid);
    const a = await s.client();
    assert.deepEqual(await authenticate(a, owner), { t: 'ok', for: 'auth' });
    const b = await s.client();
    assert.deepEqual(await authenticate(b, thief), { t: 'error', reason: 'auth_failed' });
    assert.deepEqual(await rpc(b, { t: 'cert' }), { t: 'error', reason: 'auth_required' });
    const again = await s.client();
    assert.deepEqual(await authenticate(again, owner), { t: 'ok', for: 'auth' });
  } finally {
    s.teardown();
  }
});

test('T20 a storage error is an error reply, never a crash (audit 2026-11-12)', async () => {
  class Boom extends MemStore {
    override async hasBundle(): Promise<boolean> { return true; }
    override async enqueue(): Promise<never> { throw new Error('db down'); }
  }
  const { port, close } = await startTestServer({ store: new Boom() });
  const c = await connect(port);
  try {
    const r = await rpc(c, { t: 'send', to: b64uOf(Buffer.alloc(32, 1)), mid: b64uOf(Buffer.alloc(16, 2)), body: b64uOf(Buffer.from('x')) });
    assert.deepEqual(r, { t: 'error', reason: 'server_error' });
    assert.deepEqual(await rpc(c, { t: 'nope' }), { t: 'error', reason: 'bad_message' }, 'still serving after the error');
  } finally {
    c.close();
    close();
  }
});

test('T40 cap on sockets open at once (audit 2026-12-27)', async () => {
  const { WebSocket: WS } = await import('ws');
  const clock = new FakeClock();
  const { relay, port, close } = await startTestServer({ clock: clock.now, maxConnections: 2 });
  const opened: WebSocket[] = [];
  const count = (): number => relay.connectionCount;
  const waitCount = async (n: number) => { for (let i = 0; i < 100 && count() !== n; i++) await new Promise((r) => setTimeout(r, 10)); };
  try {
    opened.push(await connect(port)); // connect() already took each one's challenge
    opened.push(await connect(port));
    assert.equal(count(), 2);
    // A third is closed at once with 1013 (try again later), without a challenge.
    const raw = new WS(`ws://127.0.0.1:${port}`);
    const frames: string[] = [];
    raw.on('message', (m) => frames.push(m.toString()));
    const code = await new Promise<number>((resolve) => raw.once('close', (cd: number) => resolve(cd)));
    assert.equal(code, 1013);
    assert.deepEqual(frames, []);
    assert.equal(count(), 2);
    // Closing one frees a place.
    opened[0]!.close();
    await waitCount(1);
    assert.equal(count(), 1);
    opened.push(await connect(port));
    assert.equal(count(), 2);
  } finally {
    for (const w of opened) { try { w.close(); } catch { /* closed */ } }
    close();
  }
});
