// M2 (key per message proxy, T6), M4 (tamper T5, replay T4), M5 (forward secrecy proxy T7), plus T1-T3, T8, T9 and padding.
import test from 'node:test';
import assert from 'node:assert/strict';
import { ErrorCode, SignalMessage } from '@signalapp/libsignal-client';
import { createAccount, makeBundle, startSession, encrypt, decrypt, pad, unpad, PAD_BLOCK, ChatError, type Account } from '../src/index.ts';
import { setup, handshake, send, recv } from './kit.ts';

test('T1 round trip both directions (PQXDH handshake with hybrid-verified bundle)', async () => {
  const { alice, bob } = await setup();
  const m1 = await send(alice, bob, 'hello bob');
  assert.equal(m1.type, 'prekey');
  assert.equal((await recv(bob, alice, m1)).toString(), 'hello bob');
  assert.equal(bob.stores.pre.has(1), false, 'one-time prekey removed');
  assert.equal(bob.stores.kyber.has(1), false, 'kyber prekey consumed');
  assert.equal(bob.stores.kyber.used.length, 1, 'markKyberPreKeyUsed called once');
  const r1 = await send(bob, alice, 'hello alice');
  assert.equal(r1.type, 'whisper');
  assert.equal((await recv(alice, bob, r1)).toString(), 'hello alice');
  const m2 = await send(alice, bob, 'second');
  assert.equal(m2.type, 'whisper');
  assert.equal((await recv(bob, alice, m2)).toString(), 'second');
});

test('T2 100 alternating + 50 in a row', async () => {
  const { alice, bob } = await handshake();
  for (let i = 0; i < 100; i++) {
    const [a, b] = i % 2 === 0 ? [alice, bob] : [bob, alice];
    const m = await send(a!, b!, 'msg' + i);
    assert.equal((await recv(b!, a!, m)).toString(), 'msg' + i);
  }
  for (let i = 0; i < 50; i++) {
    const m = await send(alice, bob, 'row' + i);
    assert.equal((await recv(bob, alice, m)).toString(), 'row' + i);
  }
});

test('T3 out of order delivery (5,3,1,2,4), before and after the handshake', async () => {
  const { alice, bob } = await setup();
  const ms = [];
  for (let i = 1; i <= 5; i++) ms.push(await send(alice, bob, 'm' + i));
  for (const i of [5, 3, 1, 2, 4]) assert.equal((await recv(bob, alice, ms[i - 1]!)).toString(), 'm' + i);
  await recv(alice, bob, await send(bob, alice, 'reply'));
  const ws = [];
  for (let i = 1; i <= 5; i++) ws.push(await send(alice, bob, 'w' + i));
  for (const i of [5, 3, 1, 2, 4]) assert.equal((await recv(bob, alice, ws[i - 1]!)).toString(), 'w' + i);
});

test('T4 (M4) replay rejected with DuplicatedMessage, for whisper and prekey messages', async () => {
  const { alice, bob } = await handshake();
  const m = await send(alice, bob, 'once');
  assert.equal((await recv(bob, alice, m)).toString(), 'once');
  await assert.rejects(() => recv(bob, alice, m), (e: { code?: number }) => e.code === ErrorCode.DuplicatedMessage);
  const c = await setup();
  const pm = await send(c.alice, c.bob, 'first');
  await recv(c.bob, c.alice, pm);
  await assert.rejects(() => recv(c.bob, c.alice, pm), (e: { code?: number }) => e.code === ErrorCode.DuplicatedMessage);
});

test('T5 (M4) tamper in version / header / body / MAC rejected; session still works; exhaustive bit flips', async () => {
  const { alice, bob } = await handshake();
  const text = 'x'.repeat(60);
  const posOf = (len: number): Record<string, number> => ({ version: 0, header: 3, body: Math.floor(len / 2), mac_first: len - 8, mac_last: len - 1 });
  for (const cls of ['version', 'header', 'body', 'mac_first', 'mac_last']) {
    const m = await send(alice, bob, text);
    assert.equal(m.type, 'whisper');
    const bad = Buffer.from(m.bytes); bad[posOf(m.bytes.length)[cls]!]! ^= 0x01;
    await assert.rejects(() => decrypt(bob, alice.uuid, m.type, bad), /./, 'tamper ' + cls + ' must throw');
    assert.equal((await recv(bob, alice, m)).toString(), text, 'session still works after ' + cls);
  }
  const m = await send(alice, bob, text);
  let accepted = 0;
  for (let pos = 0; pos < m.bytes.length; pos++) for (const bit of [0x01, 0x10, 0x80]) {
    const bad = Buffer.from(m.bytes); bad[pos]! ^= bit;
    try { await decrypt(bob, alice.uuid, m.type, bad); accepted++; } catch { /* expected */ }
  }
  assert.equal(accepted, 0, 'no tampered variant accepted');
  assert.equal((await recv(bob, alice, m)).toString(), text);
});

test('T6 (M2) uniqueness proxy: 1000 encryptions of the same plaintext all distinct, counters strictly increasing', async () => {
  const { alice, bob } = await handshake();
  const seen = new Set<string>(); let last = -1;
  for (let i = 0; i < 1000; i++) {
    const ct = await encrypt(alice, bob.uuid, Buffer.from('same plaintext'));
    assert.equal(ct.type, 'whisper');
    seen.add(ct.bytes.toString('base64'));
    const c = SignalMessage.deserialize(ct.bytes).counter();
    assert.ok(c > last, 'counter strictly increasing');
    last = c;
  }
  assert.equal(seen.size, 1000);
});

test('T7 (M5) forward-secrecy proxy: state after decrypt cannot decrypt the old message again', async () => {
  const { alice, bob } = await handshake();
  const m = await send(alice, bob, 'secret-m1');
  const before = bob.stores.session.rawBytes(alice.address)!;
  assert.equal((await recv(bob, alice, m)).toString(), 'secret-m1');
  const after = bob.stores.session.rawBytes(alice.address)!;
  const cloneBob = (bytes: Buffer): Account => {
    const c = createAccount({ identity: bob.identity.classical, uuid: bob.uuid });
    c.stores.session.setRaw(alice.address, bytes);
    c.stores.identity.retrust(alice.address, alice.identity.classical.publicKey);
    return c;
  };
  assert.equal((await recv(cloneBob(before), alice, m)).toString(), 'secret-m1', 'control: snapshot before decrypting can decrypt');
  await assert.rejects(() => recv(cloneBob(after), alice, m));
  assert.equal(after.includes(Buffer.from('secret-m1')), false);
  // Honest note: this only shows the old message key is gone from the stored state; it is not a proof.
});

test('T8 identity change refused until explicitly re-trusted', async () => {
  const { alice, bob } = await handshake();
  const bob2 = createAccount({ uuid: bob.uuid });
  const bundle = await makeBundle(bob2);
  await assert.rejects(() => startSession(alice, bundle), (e: { code?: number }) => e.code === ErrorCode.UntrustedIdentity);
  alice.stores.identity.retrust(bob.address, bob2.identity.classical.publicKey);
  await startSession(alice, bundle);
  const m = await send(alice, bob2, 'to new identity');
  assert.equal((await recv(bob2, alice, m)).toString(), 'to new identity');
});

test('T9 PQ part is really used: PreKey message rejected if the ML-KEM key is missing, one-time prekey not burned', async () => {
  const { alice, bob } = await setup();
  const m = await send(alice, bob, 'needs kyber');
  assert.equal(m.type, 'prekey');
  assert.ok(m.bytes.length > 1500, 'PreKey message carries an ML-KEM ciphertext (size ' + m.bytes.length + ')');
  const saved = new Map(bob.stores.kyber.m);
  bob.stores.kyber.m.clear();
  await assert.rejects(() => recv(bob, alice, m));
  assert.equal(bob.stores.pre.has(1), true, 'failed decrypt did not burn the one-time prekey');
  for (const [k, v] of saved) bob.stores.kyber.m.set(k, v);
  assert.equal((await recv(bob, alice, m)).toString(), 'needs kyber');
});

test('P1 padding: multiple of 160, round trip, marker rules', () => {
  for (const n of [0, 1, 100, 158, 159, 160, 161, 319, 320, 4000]) {
    const p = pad(Buffer.alloc(n, 0x41));
    assert.equal(p.length % PAD_BLOCK, 0);
    assert.ok(p.length >= n + 1 && p.length < n + 1 + PAD_BLOCK);
    assert.deepEqual(unpad(p), Buffer.alloc(n, 0x41));
  }
  assert.equal(pad(Buffer.alloc(159)).length, 160);
  assert.equal(pad(Buffer.alloc(160)).length, 320);
  // plaintext that itself ends with 0x00 or 0x80 survives
  assert.deepEqual(unpad(pad(Buffer.from([1, 0, 0]))), Buffer.from([1, 0, 0]));
  assert.deepEqual(unpad(pad(Buffer.from([0x80]))), Buffer.from([0x80]));
});

test('P2 bad padding rejected: no marker, all zero, empty, wrong block size, junk after marker', () => {
  const bad = [Buffer.alloc(160), Buffer.alloc(0), Buffer.alloc(160, 0x41), Buffer.alloc(159, 0), Buffer.concat([Buffer.from([0x80]), Buffer.alloc(100)]),
    (() => { const b = Buffer.alloc(160); b[10] = 0x80; b[11] = 0x01; return b; })()];
  for (const b of bad) assert.throws(() => unpad(b), (e: unknown) => e instanceof ChatError && e.code === 'bad_padding');
});
