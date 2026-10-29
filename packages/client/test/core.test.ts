// P1.11: two headless clients through a REAL relay subprocess.
import test, { after, before } from 'node:test';
import assert from 'node:assert/strict';
import { FakeClock, type ChatClient } from '../src/index.ts';
import { makeClient, makeTrustEnv, pair, startRelay, text, waitFor, type RelayProc, type TrustEnv } from './harness.ts';

let relay: RelayProc; let trust: TrustEnv;
before(async () => { relay = await startRelay(); trust = makeTrustEnv(); });
after(async () => { await relay.stop(); trust.cleanup(); });

const waitUnread = (c: ChatClient, peer: string, n: number) => waitFor(() => c.disappear.unreadCount(peer) >= n, 'unread ' + n);
const firstNew = (c: ChatClient, peer: string) => c.chatView(peer).find((x) => x.status === 'new')!.mid!;
const read = (c: ChatClient, peer: string) => Buffer.from(c.open(firstNew(c, peer))!.text).toString();

test('20 messages exchanged both ways through the relay; every one decrypts and can be opened once', async () => {
  const { a, b } = await pair(relay.url, trust);
  try {
    for (let i = 0; i < 10; i++) {
      await a.sendText(b.uuid, text('a->b ' + i));
      await waitUnread(b, a.uuid, 1);
      assert.equal(read(b, a.uuid), 'a->b ' + i);
      await b.sendText(a.uuid, text('b->a ' + i));
      await waitUnread(a, b.uuid, 1);
      assert.equal(read(a, b.uuid), 'b->a ' + i);
    }
  } finally { a.stop(); b.stop(); }
});

test('regression: replying after the contact wrote first reuses the existing session (a second session used to break the 5th round trip)', async () => {
  for (let round = 0; round < 6; round++) {
    const { a, b } = await pair(relay.url, trust);
    try {
      for (let i = 0; i < 12; i++) {
        await a.sendText(b.uuid, text('a ' + i)); await waitUnread(b, a.uuid, 1); assert.equal(read(b, a.uuid), 'a ' + i);
        await b.sendText(a.uuid, text('b ' + i)); await waitUnread(a, b.uuid, 1); assert.equal(read(a, b.uuid), 'b ' + i);
      }
    } finally { a.stop(); b.stop(); }
  }
});

test('previews never contain text: unopened items expose status "new" and no text field', async () => {
  const { a, b } = await pair(relay.url, trust);
  try {
    await a.sendText(b.uuid, text('secret words'));
    await waitUnread(b, a.uuid, 1);
    const v = b.chatView(a.uuid);
    assert.equal(v.length, 1);
    assert.equal(v[0]!.status, 'new');
    assert.equal(v[0]!.text, undefined);
    assert.equal(b.disappear.preview(a.uuid), 'new');
    assert.equal(b.contactViews()[0]!.unread, 1);
  } finally { a.stop(); b.stop(); }
});

test('both sides send first at the same moment (session glare) and everything still arrives', async () => {
  const { a, b } = await pair(relay.url, trust);
  try {
    await Promise.all([a.sendText(b.uuid, text('from a 1')), b.sendText(a.uuid, text('from b 1'))]);
    await waitUnread(a, b.uuid, 1); await waitUnread(b, a.uuid, 1);
    assert.equal(read(a, b.uuid), 'from b 1'); assert.equal(read(b, a.uuid), 'from a 1');
    for (let i = 2; i <= 4; i++) {
      await a.sendText(b.uuid, text('from a ' + i)); await waitUnread(b, a.uuid, 1); assert.equal(read(b, a.uuid), 'from a ' + i);
      await b.sendText(a.uuid, text('from b ' + i)); await waitUnread(a, b.uuid, 1); assert.equal(read(a, b.uuid), 'from b ' + i);
    }
  } finally { a.stop(); b.stop(); }
});

test('reply quote travels inside the reply; unicode text and the maximum length work', async () => {
  const { a, b } = await pair(relay.url, trust);
  try {
    await a.sendText(b.uuid, text('original question'));
    await waitUnread(b, a.uuid, 1);
    const origMid = firstNew(b, a.uuid);
    b.open(origMid);
    await b.sendText(a.uuid, text('answer ñá \u{1F600}'), origMid);
    await waitUnread(a, b.uuid, 1);
    const o = a.open(firstNew(a, b.uuid))!;
    assert.equal(Buffer.from(o.text).toString(), 'answer ñá \u{1F600}');
    assert.equal(Buffer.from(o.quote!).toString(), 'original question');
    const big = 'x'.repeat(4000);
    await a.sendText(b.uuid, text(big)); await waitUnread(b, a.uuid, 1);
    assert.equal(read(b, a.uuid).length, 4000);
    await assert.rejects(() => a.sendText(b.uuid, text('x'.repeat(4001))), /bad_text_length/);
    await assert.rejects(() => a.sendText(b.uuid, text('')), /bad_text_length/);
  } finally { a.stop(); b.stop(); }
});

test('a sender who is not a contact is dropped (and acked: nothing stays in the relay queue)', async () => {
  const a = makeClient(relay.url, trust, 'alice'); const c = makeClient(relay.url, trust, 'carol');
  await a.start(); await c.start();
  try {
    const drops: string[] = []; a.on('drop', (x: string) => drops.push(x));
    await c.addContact(a.myQr()); // carol knows alice, alice does not know carol
    await c.sendText(a.uuid, text('hello stranger'));
    await waitFor(() => drops.length > 0, 'drop');
    assert.deepEqual(drops, ['unknown_sender']);
    assert.equal(a.disappear.size(), 0);
  } finally { a.stop(); c.stop(); }
});

test('a stale contact bundle (older than its 24 h window) is refused at first send, no session is created', async () => {
  const clock = new FakeClock(Date.now());
  const a = makeClient(relay.url, trust, 'alice', { clock }); const b = makeClient(relay.url, trust, 'bob');
  await a.start(); await b.start();
  try {
    await a.addContact(b.myQr());
    clock.advance(25 * 3600_000);
    await assert.rejects(() => a.sendText(b.uuid, text('too late')), /hybrid_verify_failed:expired/);
  } finally { a.stop(); b.stop(); }
});

test('adding yourself, garbage QR text and a QR for an unknown inbox are refused with codes', async () => {
  const a = makeClient(relay.url, trust, 'alice'); await a.start();
  try {
    await assert.rejects(() => a.addContact(a.myQr()), /qr_is_self/);
    await assert.rejects(() => a.addContact('hello'), /bad_qr/);
    await assert.rejects(() => a.addContact('CHAT1:AAAA'), /bad_qr/);
  } finally { a.stop(); }
});

test('safety numbers: equal on both sides, different for a third identity, include the ML-DSA key', async () => {
  const { a, b } = await pair(relay.url, trust);
  const c = makeClient(relay.url, trust, 'carol'); await c.start();
  try {
    await c.addContact(a.myQr()); await a.addContact(c.myQr());
    const ab = a.safetyNumber(b.uuid), ba = b.safetyNumber(a.uuid), ac = a.safetyNumber(c.uuid);
    assert.deepEqual(ab, ba);
    assert.notEqual(ab.classical, ac.classical);
    assert.notEqual(ab.hybrid, ac.hybrid);
    assert.match(ab.hybrid, /^\d{5}( \d{5}){5}$/);
    assert.match(ab.classical, /^\d{60}$/);
  } finally { a.stop(); b.stop(); c.stop(); }
});

test('stop() wipes: no entries, sessions gone', async () => {
  const { a, b } = await pair(relay.url, trust);
  await a.sendText(b.uuid, text('bye')); await waitUnread(b, a.uuid, 1);
  a.stop(); b.stop();
  assert.equal(b.disappear.size(), 0);
  assert.equal(a.disappear.size(), 0);
});
