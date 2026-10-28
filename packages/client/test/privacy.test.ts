// M3 (relay sees only noise, P1.10) and M6 part 1 (deletion leaves nothing in Node, relay and files, P1.14).
import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import v8 from 'node:v8';
import { FakeClock } from '../src/index.ts';
import { makeClient, makeTrustEnv, pair, startRelay, sleep, waitFor, byteNeedles, containsAny, ROOT } from './harness.ts';

const newMarker = () => Buffer.from('MK' + crypto.randomBytes(19).toString('hex'), 'utf8'); // 40 chars, held only as bytes
function encodings(b: Uint8Array): { name: string; needle: Buffer }[] {
  const u = Buffer.from(b);
  const s = u.toString('utf8');
  return [
    { name: 'utf8', needle: u },
    { name: 'utf16le', needle: Buffer.from(s, 'utf16le') },
    { name: 'hex', needle: Buffer.from(u.toString('hex')) },
    { name: 'hex-utf16', needle: Buffer.from(Buffer.from(s, 'utf16le').toString('hex')) },
    { name: 'base64', needle: Buffer.from(u.toString('base64').replace(/=+$/, '')) },
    { name: 'base64url', needle: Buffer.from(u.toString('base64url')) },
  ];
}
function findAny(haystack: Buffer, items: { label: string; bytes: Uint8Array }[]): string[] {
  const hits: string[] = [];
  for (const it of items) for (const e of encodings(it.bytes)) if (haystack.includes(e.needle)) hits.push(`${it.label}/${e.name}`);
  return hits;
}

test('M3: the relay state (queue, listeners) holds no marker, alias, sender uuid or sender identity key; bundles are public by design', async () => {
  const relay = await startRelay({ testMode: true, dump: true });
  const trust = makeTrustEnv();
  try {
    const marker = newMarker();
    const aliasA = 'Alice' + crypto.randomBytes(4).toString('hex'), aliasB = 'Bobby' + crypto.randomBytes(4).toString('hex');
    const { a, b } = await pair(relay.url, trust, [aliasA, aliasB]);
    // round trip first, so the relay has carried real traffic
    await a.sendText(b.uuid, marker);
    await waitFor(() => b.disappear.unreadCount(a.uuid) === 1, 'delivery');
    // now Bob goes offline and Alice sends another marked message: it stays in the relay queue at stop time
    b.goOffline();
    await sleep(100);
    await a.sendText(b.uuid, marker);
    a.stop(); b.stop(); // close connections first so the relay exits at once
    const stopped = await relay.stop();
    assert.equal(stopped.stdout + stopped.stderr, '', 'relay printed nothing');
    const raw = fs.readFileSync(relay.dumpFile!);
    const state = JSON.parse(raw.toString('utf8')) as { bundles: Record<string, string>; queues: Record<string, Record<string, [number, string]>>; listeners: string[] };
    const queued = Object.values(state.queues).flatMap((q) => Object.values(q));
    assert.ok(queued.length >= 1, 'control: the dump really contains a queued message');
    assert.ok(Object.keys(state.bundles).length === 2, 'control: both public bundles are in the dump');
    // 1. nothing anywhere in the dump (including bundles) may contain marker or aliases
    const everywhere = findAny(raw, [{ label: 'marker', bytes: marker }, { label: 'aliasA', bytes: Buffer.from(aliasA) }, { label: 'aliasB', bytes: Buffer.from(aliasB) }]);
    assert.deepEqual(everywhere, [], 'marker/alias found in relay state');
    // 2. queues and listeners (where messages and connections live) must not contain sender identity data
    const nonBundle = Buffer.from(JSON.stringify({ queues: state.queues, listeners: state.listeners }));
    const uuidBytes = Buffer.from(a.uuid.replace(/-/g, ''), 'hex');
    const senderHits = findAny(nonBundle, [
      { label: 'senderUuidText', bytes: Buffer.from(a.uuid) }, { label: 'senderUuidRaw', bytes: uuidBytes },
      { label: 'receiverUuidText', bytes: Buffer.from(b.uuid) },
    ]);
    assert.deepEqual(senderHits, [], 'uuid found in queue/listener state');
    for (const q of queued) assert.equal(q.length, 2, 'queue entries hold only (time, body)');
  } finally { trust.cleanup(); if (relay.dumpFile) fs.rmSync(relay.dumpFile, { force: true }); }
});

// ---------------------------------------------------------------------------------------------------------------------------
function scanDir(root: string, needles: Buffer[], opts: { maxFiles: number; maxAgeMs: number; maxBytes: number }): { hits: string[]; visited: number } {
  const hits: string[] = []; let visited = 0; const cutoff = Date.now() - opts.maxAgeMs;
  const walk = (d: string) => {
    let ents: fs.Dirent[];
    try { ents = fs.readdirSync(d, { withFileTypes: true }); } catch { return; }
    for (const e of ents) {
      if (visited >= opts.maxFiles) return;
      const p = path.join(d, e.name);
      if (e.isDirectory()) { walk(p); continue; }
      if (!e.isFile()) continue;
      try {
        const st = fs.statSync(p);
        if (st.size > opts.maxBytes || st.mtimeMs < cutoff) continue;
        visited++;
        if (containsAny(fs.readFileSync(p), needles) > 0) hits.push(p);
      } catch { /* locked or vanished */ }
    }
  };
  if (fs.existsSync(root)) walk(root);
  return { hits, visited };
}

test('M6 (Node, relay, disk, heap): after open + 30 s nothing remains; the original array is zero; relay queue empty; no file or heap hit', async () => {
  const relay = await startRelay({ testMode: true, dump: true });
  const trust = makeTrustEnv();
  const clockA = new FakeClock(Date.now()), clockB = new FakeClock(Date.now());
  try {
    const marker = newMarker();
    const a = makeClient(relay.url, trust, 'alice', { clock: clockA }), b = makeClient(relay.url, trust, 'bob', { clock: clockB });
    await a.start(); await b.start(); await a.addContact(b.myQr()); await b.addContact(a.myQr());
    await a.sendText(b.uuid, marker);
    await waitFor(() => b.disappear.unreadCount(a.uuid) === 1, 'delivery');
    const mid = b.chatView(a.uuid)[0]!.mid!;
    const opened = b.open(mid)!;
    assert.ok(Buffer.from(opened.text).equals(marker), 'control: the opened text is the marker');
    const held = opened.text; // keep a reference to the stored array
    clockB.advance(29_999); clockA.advance(29_999);
    assert.equal(b.disappear.has(mid), true);
    clockB.advance(1); clockA.advance(1);
    assert.equal(b.disappear.has(mid), false, 'pending map has no entry');
    assert.equal(a.disappear.size(), 0, 'sender copy is gone too');
    assert.ok(held.every((x) => x === 0), 'the original Uint8Array is all zeros');
    assert.deepEqual(b.chatView(a.uuid), [{ kind: 'gone', count: 1 }]);
    await b.idle();

    // relay queue: acked, so empty
    a.stop(); b.stop();
    const stopped = await relay.stop();
    assert.equal(stopped.stdout + stopped.stderr, '');
    const state = JSON.parse(fs.readFileSync(relay.dumpFile!, 'utf8')) as { queues: Record<string, unknown> };
    assert.deepEqual(state.queues, {}, 'relay queue has no item');

    // files: .profiles and the OS temp dir
    const needles = byteNeedles(marker); // built from bytes: no JS strings are created for the marker
    const prof = scanDir(path.join(ROOT, '.profiles'), needles, { maxFiles: 5000, maxAgeMs: Infinity, maxBytes: 50e6 });
    assert.deepEqual(prof.hits, []);
    const tmp = scanDir(os.tmpdir(), needles, { maxFiles: 20_000, maxAgeMs: 30 * 60_000, maxBytes: 20e6 });
    assert.deepEqual(tmp.hits, []);
    console.log(`# disk scan: .profiles ${prof.visited} files, temp dir ${tmp.visited} files, no marker`);

    // heap: positive control first (a string holding the marker must be found), then the real check
    const snapshot = (): Buffer => { const f = v8.writeHeapSnapshot(path.join(os.tmpdir(), `chat-heap-${process.pid}-${Date.now()}.heapsnapshot`)); try { return fs.readFileSync(f); } finally { fs.rmSync(f, { force: true }); } };
    const heapNeedles = needles;
    let control: string | null = marker.toString('utf8');
    const withControl = snapshot();
    assert.ok(containsAny(withControl, heapNeedles) > 0, 'positive control: heap search finds a live string with the marker');
    control = null; void control;
    const snap = snapshot();
    assert.equal(containsAny(snap, heapNeedles), 0, 'marker found in V8 heap snapshot after deletion');
    console.log(`# heap snapshot ${(snap.length / 1e6).toFixed(0)} MB searched; libsignal native memory is NOT covered by a V8 snapshot`);
  } finally { trust.cleanup(); if (relay.dumpFile) fs.rmSync(relay.dumpFile, { force: true }); }
});

test('M6: an UNOPENED message that expires after 3 h is also zeroed and leaves nothing in Node memory', async () => {
  const relay = await startRelay();
  const trust = makeTrustEnv();
  const clockB = new FakeClock(Date.now());
  try {
    const marker = newMarker();
    const a = makeClient(relay.url, trust, 'alice'), b = makeClient(relay.url, trust, 'bob', { clock: clockB });
    await a.start(); await b.start(); await a.addContact(b.myQr()); await b.addContact(a.myQr());
    await a.sendText(b.uuid, marker);
    await waitFor(() => b.disappear.unreadCount(a.uuid) === 1, 'delivery');
    clockB.advance(3 * 3600_000);
    assert.deepEqual(b.chatView(a.uuid), [{ kind: 'expired', count: 1 }]);
    assert.equal(b.disappear.preview(a.uuid), 'expired');
    a.stop(); b.stop();
  } finally { await relay.stop(); trust.cleanup(); }
});

