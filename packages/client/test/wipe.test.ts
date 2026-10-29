// "Delete chat": local wipe (memory, timers, views), remote wipe request, replay/forgery, 3 h state, heap check.
import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import v8 from 'node:v8';
import { FakeClock } from '../src/clock.ts';
import { Disappear } from '../src/disappear.ts';
import { RelayConn } from '../src/net.ts';
import type { ChatClient } from '../src/index.ts';
import { makeClient, makeTrustEnv, startRelay, text, waitFor, byteNeedles, containsAny } from './harness.ts';

const B = (s: string) => Buffer.from(s);

test('Disappear.wipePeer: erases sent, opened and unopened entries of ONE peer, zero-fills, cancels every timer, leaves nothing', () => {
  const c = new FakeClock(); const d = new Disappear(c);
  const sent = B('sent text'), sentQ = B('quote'), unopened = B('unopened text'), opened = B('opened text'), other = B('other peer');
  d.addOutgoing('p', 'o1', sent, sentQ);
  d.addIncoming('p', 'u1', unopened, null, 0);
  d.addIncoming('p', 'r1', opened, null, 0);
  d.open('r1');
  d.addIncoming('q', 'x1', other, null, 0);
  assert.equal(c.pending(), 4);
  assert.equal(d.wipePeer('p', false), 3);
  for (const b of [sent, sentQ, unopened, opened]) assert.ok(b.every((x) => x === 0), 'zero-filled');
  assert.ok(other.some((x) => x !== 0), 'other conversation untouched');
  assert.equal(c.pending(), 1, 'only the other peer timer is left');
  assert.deepEqual(d.view('p'), []);
  assert.equal(d.preview('p'), 'none');
  assert.equal(d.unreadCount('p'), 0);
  for (const m of ['o1', 'u1', 'r1']) assert.equal(d.has(m), false);
  assert.equal(d.preview('q'), 'new');
  c.advance(4 * 3600_000); // nothing may fire later and re-create a placeholder
  assert.deepEqual(d.view('p'), []);
  // the chat works normally afterwards
  d.addIncoming('p', 'n1', B('new'), null, 0);
  assert.equal(d.preview('p'), 'new');
});

test('Disappear.wipePeer by the other person leaves exactly one neutral line and the preview "wiped"', () => {
  const c = new FakeClock(); const d = new Disappear(c);
  d.addIncoming('p', 'u1', B('x'), null, 0);
  d.wipePeer('p', true);
  assert.deepEqual(d.view('p'), [{ kind: 'peerwiped' }]);
  assert.equal(d.preview('p'), 'wiped');
  d.wipePeer('p', true);
  assert.deepEqual(d.view('p'), [{ kind: 'peerwiped' }], 'a second wipe does not stack lines');
  d.addIncoming('p', 'u2', B('after'), null, 0);
  assert.equal(d.preview('p'), 'new');
});

async function setup() {
  const relay = await startRelay({ testMode: true, dump: true });
  const trust = makeTrustEnv();
  const clockA = new FakeClock(Date.now()), clockB = new FakeClock(Date.now());
  const a = makeClient(relay.url, trust, 'alice', { clock: clockA }), b = makeClient(relay.url, trust, 'bob', { clock: clockB });
  await a.start(); await b.start(); await a.addContact(b.myQr()); await b.addContact(a.myQr());
  return { relay, trust, a, b, clockA, clockB, done: async () => { a.stop(); b.stop(); await relay.stop(); trust.cleanup(); if (relay.dumpFile) fs.rmSync(relay.dumpFile, { force: true }); } };
}
const unread = (c: ChatClient, peer: string, n: number) => waitFor(() => c.disappear.unreadCount(peer) >= n, 'unread ' + n);

test('local wipe + remote wipe: sent, opened (30 s timer running) and unopened messages vanish on both sides, timers cancelled, session survives', async () => {
  const s = await setup();
  try {
    const { a, b, clockA, clockB } = s;
    const drops: string[] = []; a.on('drop', (c) => drops.push(c)); b.on('drop', (c) => drops.push(c));
    await a.sendText(b.uuid, text('a1 opened by bob'));
    await a.sendText(b.uuid, text('a2 unopened'));
    await unread(b, a.uuid, 2);
    const bobOpened = b.open(b.chatView(a.uuid)[0]!.mid!)!;             // bob's 30 s timer is running
    const held = bobOpened.text;
    await b.sendText(a.uuid, text('b1 to alice'));
    await unread(a, b.uuid, 1);                                          // alice has: 2 sent (timers), 1 unopened
    assert.ok(clockA.pending() >= 3 && clockB.pending() >= 3, 'control: timers are running');
    const aliceHeld = a.disappear.textOf(a.chatView(b.uuid)[0]!.mid!)!;
    assert.ok(aliceHeld.some((x) => x !== 0));

    const r = await a.wipeChat(b.uuid);
    assert.deepEqual(r, { requested: true });
    // local: at once, no waiting
    assert.equal(a.disappear.size(), 0);
    assert.equal(clockA.pending(), 0, 'alice timers cancelled');
    assert.deepEqual(a.chatView(b.uuid), []);
    assert.equal(a.contactViews()[0]!.preview, 'none');
    assert.equal(a.contactViews()[0]!.unread, 0);
    assert.ok(aliceHeld.every((x) => x === 0));
    assert.ok(a.contact(b.uuid), 'the contact stays');
    // remote
    await waitFor(() => b.disappear.size() === 0, 'bob wiped');
    assert.equal(clockB.pending(), 0, 'bob timers cancelled');
    assert.ok(held.every((x) => x === 0), 'the array bob had opened is zero-filled');
    assert.deepEqual(b.chatView(a.uuid), [{ kind: 'peerwiped' }]);
    assert.equal(b.contactViews()[0]!.preview, 'wiped');
    clockA.advance(4 * 3600_000); clockB.advance(4 * 3600_000);
    assert.deepEqual(a.chatView(b.uuid), []);
    assert.deepEqual(b.chatView(a.uuid), [{ kind: 'peerwiped' }], 'no stale timer produced a "disappeared/expired" line');
    // the cryptographic session still works in both directions
    await b.sendText(a.uuid, text('still here'));
    await unread(a, b.uuid, 1);
    assert.equal(Buffer.from(a.open(a.chatView(b.uuid)[0]!.mid!)!.text).toString(), 'still here');
    await a.sendText(b.uuid, text('and me'));
    await unread(b, a.uuid, 1);
    assert.deepEqual(drops, [], 'nothing was dropped or reported as an error');
  } finally { await s.done(); }
});

test('wipe while a message is still unopened and in its 3 h state: nothing expires or reappears later', async () => {
  const s = await setup();
  try {
    const { a, b, clockB } = s;
    await a.sendText(b.uuid, text('waiting'));
    await unread(b, a.uuid, 1);
    clockB.advance(2 * 3600_000 + 59 * 60_000);
    assert.equal(b.disappear.preview(a.uuid), 'new');
    await b.wipeChat(a.uuid);
    assert.equal(clockB.pending(), 0);
    assert.equal(b.disappear.preview(a.uuid), 'none');
    clockB.advance(3600_000);
    assert.deepEqual(b.chatView(a.uuid), []);
    await waitFor(() => a.disappear.size() === 0 && a.chatView(b.uuid).some((x) => x.kind === 'peerwiped'), 'alice wiped by bob');
  } finally { await s.done(); }
});

test('wipe with no session yet: local only, no error, nothing sent; unknown contact is refused', async () => {
  const s = await setup();
  try {
    const r = await s.a.wipeChat(s.b.uuid);
    assert.deepEqual(r, { requested: false });
    await assert.rejects(s.a.wipeChat('00000000-0000-4000-8000-000000000000'), /unknown_contact/);
  } finally { await s.done(); }
});

test('a replayed (old) wipe is rejected like any replayed message and does NOT wipe newer messages; a forged blob is rejected too', async () => {
  const s = await setup();
  try {
    const { a, b } = s;
    const sentBlobs: Uint8Array[] = [];
    const conn = (a as unknown as { conn: RelayConn }).conn;
    const orig = conn.send.bind(conn);
    conn.send = (to, mid, body) => { sentBlobs.push(Buffer.from(body)); return orig(to, mid, body); };
    await a.sendText(b.uuid, text('before'));
    await unread(b, a.uuid, 1);
    await a.wipeChat(b.uuid);
    const wipeBlob = sentBlobs[sentBlobs.length - 1]!;
    await waitFor(() => b.chatView(a.uuid).some((x) => x.kind === 'peerwiped'), 'first wipe applied');
    const drops: string[] = []; b.on('drop', (c) => drops.push(c));
    // a newer message arrives after the wipe
    await a.sendText(b.uuid, text('newer'));
    await unread(b, a.uuid, 1);
    // an attacker (or the relay) replays the old wipe blob, and also sends garbage
    const evil = new RelayConn();
    await evil.connect(s.relay.url);
    const inbox = a.contact(b.uuid)!.inbox;
    await evil.send(inbox, crypto.randomBytes(16), wipeBlob);
    await evil.send(inbox, crypto.randomBytes(16), crypto.randomBytes(wipeBlob.length));
    await waitFor(() => drops.length >= 2, 'both rejected');
    await b.idle();
    assert.deepEqual(drops, ['unseal_failed', 'unseal_failed']);
    assert.equal(b.disappear.unreadCount(a.uuid), 1, 'the newer message survived');
    assert.equal(b.chatView(a.uuid).filter((x) => x.kind === 'msg').length, 1);
    evil.close();
  } finally { await s.done(); }
});

test('a wipe from someone who is not a contact is dropped and wipes nothing', async () => {
  const s = await setup();
  try {
    const { a, b, relay, trust } = s;
    const c = makeClient(relay.url, trust, 'carol');
    await c.start(); await c.addContact(b.myQr()); // carol knows bob; bob does not know carol
    await a.sendText(b.uuid, text('keep me'));
    await unread(b, a.uuid, 1);
    const drops: string[] = []; b.on('drop', (x) => drops.push(x));
    await c.sendText(b.uuid, text('hi'));
    await waitFor(() => drops.length >= 1, 'message from a stranger dropped'); // 'unknown_sender' or 'unseal_failed' (one-time prekeys are single use, see LIMITS)
    await c.wipeChat(b.uuid);
    await waitFor(() => drops.length >= 2, 'wipe from a stranger dropped');
    assert.equal(b.disappear.unreadCount(a.uuid), 1);
    c.stop();
  } finally { await s.done(); }
});

test('heap and relay: after "Delete chat" the marker is not in the V8 heap on either side, the relay queue is empty and printed nothing', async () => {
  const s = await setup();
  try {
    const { a, b } = s;
    const marker = Buffer.from('MK' + crypto.randomBytes(19).toString('hex'), 'utf8');
    await a.sendText(b.uuid, marker);
    await unread(b, a.uuid, 1);
    b.open(b.chatView(a.uuid)[0]!.mid!);
    await b.sendText(a.uuid, marker);
    await unread(a, b.uuid, 1);
    a.open(a.chatView(b.uuid).find((x) => x.status === 'new')!.mid!);
    await a.wipeChat(b.uuid);
    await waitFor(() => b.disappear.size() === 0, 'bob wiped');
    await a.idle(); await b.idle();
    const needles = byteNeedles(marker);
    const snapshot = (): Buffer => { const f = v8.writeHeapSnapshot(path.join(os.tmpdir(), `chat-heap-wipe-${process.pid}-${Date.now()}.heapsnapshot`)); try { return fs.readFileSync(f); } finally { fs.rmSync(f, { force: true }); } };
    let control: string | null = marker.toString('utf8');
    assert.ok(containsAny(snapshot(), needles) > 0, 'positive control');
    control = null; void control;
    assert.equal(containsAny(snapshot(), needles), 0, 'marker found in heap after Delete chat');
    a.stop(); b.stop();
    const stopped = await s.relay.stop();
    assert.equal(stopped.stdout + stopped.stderr, '');
    const st = JSON.parse(fs.readFileSync(s.relay.dumpFile!, 'utf8')) as { queues: Record<string, unknown> };
    assert.deepEqual(st.queues, {}, 'relay queue empty (the wipe request itself was acked)');
  } finally { s.trust.cleanup(); if (s.relay.dumpFile) fs.rmSync(s.relay.dumpFile, { force: true }); }
});
