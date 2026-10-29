// Phase 2: one-time keys issued per contact through a real relay: no burning by the QR or by strangers, pool, last-resort, refill, rotation.
import test, { after, before } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { KIND_REQ, buildKeyRequest, ctrlSeal, b64u, type Account } from '@chat/protocol';
import { FakeClock, RelayConn, parseQr, QR_PREFIX, type ChatClient, type Contact } from '../src/index.ts';
import { makeClient, makeTrustEnv, startRelay, sleep, text, waitFor, type RelayProc, type TrustEnv } from './harness.ts';

let relay: RelayProc; let trust: TrustEnv;
before(async () => { relay = await startRelay(); trust = makeTrustEnv(); });
after(async () => { await relay.stop(); trust.cleanup(); });

const H = 3600_000;
type Extra = Parameters<typeof makeClient>[3];
const mk = (alias: string, extra: Extra = {}) => makeClient(relay.url, trust, alias, { maintenanceMs: 0, ...extra });
async function started(alias: string, extra: Extra = {}) { const c = mk(alias, extra); await c.start(); return c; }
async function link(x: ChatClient, y: ChatClient) { await x.addContact(y.myQr()); await y.addContact(x.myQr()); }
const waitUnread = (c: ChatClient, peer: string, n = 1) => waitFor(() => c.disappear.unreadCount(peer) >= n, 'unread ' + n);
const readNew = (c: ChatClient, peer: string) => Buffer.from(c.open(c.chatView(peer).find((x) => x.status === 'new')!.mid!)!.text).toString();
async function say(from: ChatClient, to: ChatClient, s: string) {
  await from.sendText(to.uuid, text(s));
  await waitUnread(to, from.uuid);
  assert.equal(readNew(to, from.uuid), s);
}
const modeOf = (c: ChatClient, peer: ChatClient) => c.contact(peer.uuid)!.keyMode;
const drops = (c: ChatClient) => { const l: string[] = []; c.on('drop', (x: string) => l.push(x)); return l; };
const internals = (c: ChatClient) => c as unknown as { account: Account; inboxId: Buffer; conn: { send: (...a: unknown[]) => Promise<void> } };
const stop = (...cs: ChatClient[]) => cs.forEach((c) => c.stop());

test('Q1 the QR carries identity data and the key-request secret but no one-time key, and showing it burns nothing', async () => {
  const a = await started('alice');
  try {
    const s0 = a.poolStats();
    assert.deepEqual([s0.ecAvailable, s0.kemAvailable, s0.ecIssued, s0.kemIssued], [20, 20, 0, 0]);
    const first = a.myQr();
    for (let i = 0; i < 25; i++) a.myQr();
    assert.equal(a.myQr(), first, 'stable until the static bundle is re-signed');
    assert.ok(first.length < 450, 'length ' + first.length);
    assert.ok(parseQr(first)!.cs);
    assert.deepEqual(a.poolStats(), s0);
  } finally { stop(a); }
});

test('Q2 a stranger without the QR secret uses the public static bundle: nothing is taken from the pool, and the stranger session burns no one-time key', async () => {
  const a = await started('alice'), m = await started('mallory');
  const seen = drops(a);
  try {
    const p = parseQr(a.myQr())!;
    delete p.cs; // what anyone can get from the relay: the static bundle, but not the in-person secret
    await m.addContact(QR_PREFIX + b64u(Buffer.from(JSON.stringify(p))));
    const s0 = a.poolStats();
    for (let i = 0; i < 3; i++) await m.sendText(a.uuid, text('hi ' + i));
    await waitFor(() => seen.length >= 3, 'drops');
    assert.equal(modeOf(m, a), 'static');
    assert.ok(seen.every((x) => x === 'unknown_sender'));
    assert.deepEqual(a.poolStats(), s0, 'pool untouched');
    assert.equal(a.chatView(m.uuid).length, 0);
  } finally { stop(a, m); }
});

test('Q3 each contact is handed different one-time keys, the first message consumes them, and the QR secret is not needed twice', async () => {
  const a = await started('alice');
  const ev: { ec: number; kem: number; oneTime: boolean }[] = [];
  a.on('keys_issued', (e) => ev.push(e));
  const others = [await started('b'), await started('c'), await started('d')];
  try {
    for (const o of others) await link(a, o);
    for (const o of others) await say(o, a, 'first from ' + o.opts.alias);
    assert.equal(ev.length, 3);
    assert.equal(new Set(ev.map((e) => e.ec)).size, 3);
    assert.equal(new Set(ev.map((e) => e.kem)).size, 3);
    assert.ok(ev.every((e) => e.oneTime));
    for (const o of others) assert.equal(modeOf(o, a), 'one-time');
    await a.maintain();
    const s = a.poolStats();
    assert.deepEqual([s.consumed, s.ecIssued, s.kemIssued, s.ecAvailable, s.kemAvailable], [6, 0, 0, 17, 17]);
    // replies work, and later messages need no keys at all
    for (const o of others) { await say(a, o, 'reply to ' + o.opts.alias); await say(o, a, 'second from ' + o.opts.alias); }
    assert.equal(ev.length, 3, 'no further issuing');
  } finally { stop(a, ...others); }
});

test('Q4 drain attempt by 12 strangers who hold the QR secret: at most 5 bundles with one-time keys, the rest get the static bundle, the pool stays nearly full', async () => {
  const a = await started('alice');
  const issued: unknown[] = [];
  a.on('keys_issued', (e) => issued.push(e));
  const seen = drops(a);
  const strangers: ChatClient[] = [];
  try {
    for (let i = 0; i < 12; i++) {
      const s = await started('s' + i, { pool: { poolSize: 2, threshold: 0 } });
      strangers.push(s);
      await s.addContact(a.myQr());
      await s.sendText(a.uuid, text('hello'));
    }
    const modes = strangers.map((s) => modeOf(s, a));
    assert.equal(modes.filter((m) => m === 'one-time').length, 5);
    assert.equal(modes.filter((m) => m === 'static').length, 7);
    assert.equal(issued.length, 5);
    await waitFor(() => seen.filter((x) => x === 'unknown_sender').length === 12, 'all dropped');
    await a.maintain();
    assert.ok(a.poolStats().ecAvailable >= 15);
  } finally { stop(a, ...strangers); }
});

test('Q5 a contact asking again and again gets 3 bundles, never faster than one per 2 s, and cannot drain the pool', async () => {
  const a = await started('alice'), b = await started('bob');
  try {
    await link(a, b);
    const c = b.contact(a.uuid) as Contact;
    const ask = () => (b as unknown as { requestKeys(c: Contact): Promise<{ pkId: number } | null> }).requestKeys(c);
    const first = await ask();
    assert.ok(first, 'first request is granted');
    assert.equal(await ask(), null, 'second one in the same instant: too fast');
    let granted = 1;
    const ids = new Set([first!.pkId]);
    for (let i = 0; i < 12; i++) {
      (a.clock as FakeClock).advance(3000); (b.clock as FakeClock).advance(3000);
      const r = await ask();
      if (r) { granted++; ids.add(r.pkId); }
    }
    assert.equal(granted, 3);
    assert.equal(ids.size, 3, 'all different');
    assert.equal(a.poolStats().ecIssued, 3);
    assert.equal(a.poolStats().ecAvailable, 17);
  } finally { stop(a, b); }
});

test('Q6 junk, forged and replayed key requests change nothing', async () => {
  const a = await started('alice'), b = await started('bob');
  const seen = drops(a);
  const issued: unknown[] = []; a.on('keys_issued', (e) => issued.push(e));
  const evil = new RelayConn();
  try {
    await link(a, b);
    // record what b sends so that the key request can be replayed later
    const sent: Buffer[] = [];
    const bi = internals(b);
    const orig = bi.conn.send.bind(bi.conn);
    bi.conn.send = (to, mid, body) => { sent.push(Buffer.from(body as Uint8Array)); return orig(to, mid, body); };
    await say(b, a, 'real first message');
    assert.equal(issued.length, 1);
    const req = sent.find((x) => x[0] === 0xcc)!, sealed = sent.find((x) => x[0] !== 0xcc)!;
    assert.ok(req && sealed);
    await evil.connect(relay.url);
    const send = async (body: Uint8Array) => { try { await evil.send(b.contact(a.uuid)!.inbox, crypto.randomBytes(16), body); } catch { /* relay rate limit is fine */ } };
    const before = a.poolStats();
    await send(req);                                   // replay of the real request
    await send(sealed);                                // replay of the real first message
    for (let i = 0; i < 30; i++) await send(Buffer.concat([Buffer.from([0xcc, 1]), crypto.randomBytes(80 + i)]));   // junk
    for (let i = 0; i < 10; i++) await send(ctrlSeal(crypto.randomBytes(32), KIND_REQ, Buffer.from('{"v":1}')));    // wrong secret
    await waitFor(() => seen.length >= 42 || seen.includes('ctrl_replay'), 'drops');
    await sleep(300);
    assert.ok(seen.includes('ctrl_replay'));
    assert.ok(seen.includes('unseal_failed'), 'replayed first message');
    assert.equal(issued.length, 1);
    const after_ = a.poolStats();
    assert.deepEqual([after_.ecAvailable, after_.kemAvailable, after_.ecIssued], [before.ecAvailable, before.kemAvailable, before.ecIssued]);
    assert.equal(a.chatView(b.uuid).filter((x) => x.status === 'new').length, 0, 'nothing new appeared');
  } finally { evil.close(); stop(a, b); }
});

test('Q7 a request that is already too old is ignored without spending keys; an owner who is offline makes the asker use the static bundle', async () => {
  const a = await started('alice'), b = await started('bob', { keyRequestTimeoutMs: 400 });
  const seen = drops(a);
  const evil = new RelayConn();
  try {
    await link(a, b);
    const cs = b.contact(a.uuid)!.cs!;
    const bi = internals(b);
    const stale = buildKeyRequest(bi.account, b.contact(a.uuid)!.ik, bi.inboxId, a.clock.now() - 120_000);
    await evil.connect(relay.url);
    await evil.send(b.contact(a.uuid)!.inbox, crypto.randomBytes(16), ctrlSeal(cs, KIND_REQ, stale.body));
    await waitFor(() => seen.includes('ctrl_stale'), 'stale drop');
    assert.equal(a.poolStats().ecIssued, 0);
    a.goOffline();
    await sleep(100);
    await b.sendText(a.uuid, text('anyone there?'));
    assert.equal(modeOf(b, a), 'static');
  } finally { evil.close(); stop(a, b); }
});

test('Q8 empty pool: later contacts get the last-resort key, sessions work both ways, the pool stays empty without refill', async () => {
  const a = await started('alice', { pool: { poolSize: 2, threshold: 0 } });
  const others = [await started('b'), await started('c'), await started('d'), await started('e')];
  try {
    for (const o of others) await link(a, o);
    for (const o of others) await say(o, a, 'hello from ' + o.opts.alias);
    assert.deepEqual(others.map((o) => modeOf(o, a)), ['one-time', 'one-time', 'last-resort', 'last-resort']);
    for (const o of others) { await say(a, o, 'back to ' + o.opts.alias); await say(o, a, 'and again'); }
    await a.maintain();
    assert.equal(a.poolStats().ecAvailable, 0);
  } finally { stop(a, ...others); }
});

test('Q9 automatic replenishment: the pool is topped up after contacts used keys, without ever reusing ids', async () => {
  const a = await started('alice', { pool: { poolSize: 4, threshold: 2 } });
  const ids: number[] = [];
  a.on('keys_issued', (e) => ids.push(e.ec));
  const others = [await started('b'), await started('c'), await started('d')];
  try {
    for (const o of others) await link(a, o);
    for (const o of others) await say(o, a, 'hi');
    const s = a.poolStats();
    assert.deepEqual([s.ecAvailable, s.kemAvailable], [4, 4], '1 left < 2: refilled to 4');
    const more = await started('f');
    others.push(more);
    await link(a, more);
    await say(more, a, 'hi');
    assert.equal(new Set(ids).size, ids.length);
    assert.equal(ids.length, 4);
    assert.equal(modeOf(more, a), 'one-time');
  } finally { stop(a, ...others); }
});

test('Q10 rotation: after the rotation period the signed prekey and last-resort key change, the relay gets the new signed bundle, old and new contacts keep working', async () => {
  const a = await started('alice', { pool: { rotateMs: 2 * H, graceMs: H } });
  const b = await started('bob');
  try {
    await link(a, b);
    await say(b, a, 'before');
    await say(a, b, 'before back');
    const oldIat = b.contact(a.uuid)!.bundle.iat;
    for (const c of [a, b]) (c.clock as FakeClock).advance(3 * H);
    const r = await a.maintain();
    assert.ok(r.rotated && r.resigned);
    assert.equal(a.poolStats().rotations, 1);
    const c = await started('carol', { clock: new FakeClock(Date.now() + 3 * H) });
    try {
      await c.addContact(a.myQr());
      await a.addContact(c.myQr());
      assert.ok(c.contact(a.uuid)!.bundle.iat > oldIat, 'the relay serves the new, re-signed bundle');
      await say(c, a, 'new contact after rotation');
      assert.equal(modeOf(c, a), 'one-time');
      await say(a, c, 'ok');
    } finally { stop(c); }
    await say(b, a, 'old session still fine');
    await say(a, b, 'yes');
  } finally { stop(a, b); }
});

test('Q11 40-round stress, four clients, all pairs, tiny pools (1 + 1, no refill): every message arrives, one-time and last-resort sessions mix, nothing is dropped', async () => {
  const names = ['w', 'x', 'y', 'z'];
  const cs: ChatClient[] = [];
  const allDrops: string[] = [];
  try {
    for (const n of names) { const c = await started(n, { pool: { poolSize: 1, threshold: 0 } }); c.on('drop', (d: string) => allDrops.push(d)); cs.push(c); }
    for (let i = 0; i < cs.length; i++) for (let j = i + 1; j < cs.length; j++) await link(cs[i]!, cs[j]!);
    const pairs: [number, number][] = [];
    for (let i = 0; i < 4; i++) for (let j = 0; j < 4; j++) if (i !== j) pairs.push([i, j]);
    let seed = 12345;
    const rnd = (n: number) => { seed = (seed * 1103515245 + 12345) & 0x7fffffff; return seed % n; };
    for (let k = pairs.length - 1; k > 0; k--) { const j = rnd(k + 1); [pairs[k], pairs[j]] = [pairs[j]!, pairs[k]!]; }
    for (let r = 0; r < 40; r++) {
      const [i, j] = r < 12 ? pairs[r]! : pairs[rnd(12)]!;
      await say(cs[i]!, cs[j]!, `round ${r} ${i}->${j} ` + 'x'.repeat(rnd(300)));
    }
    const modes = new Set<string>();
    for (const x of cs) for (const y of cs) if (x !== y && modeOf(x, y)) modes.add(modeOf(x, y)!);
    assert.ok(modes.has('one-time') && modes.has('last-resort'), [...modes].join());
    assert.ok(!modes.has('static'));
    assert.deepEqual(allDrops, []);
  } finally { stop(...cs); }
});
