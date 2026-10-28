import test from 'node:test';
import assert from 'node:assert/strict';
import { CiphertextMessageType, ErrorCode, SignalMessage, processPreKeyBundle } from '@signalapp/libsignal-client';
import { setup, handshake, send, recv, enc, dec } from './e1_common.mjs';
import { makeParty, makeBundle } from './party.mjs';

const T = CiphertextMessageType;

test('T1 round trip both directions (PQXDH handshake)', async () => {
  const { alice, bob } = await setup();
  const m1 = await send(alice, bob, 'hello bob');
  assert.equal(m1.type, T.PreKey);
  assert.equal((await recv(bob, alice, m1)).toString(), 'hello bob');
  assert.equal(bob.stores.pre.has(1), false, 'one-time prekey removed');
  assert.equal(bob.stores.kyber.has(1), false, 'kyber prekey consumed');
  assert.equal(bob.stores.kyber.used.length, 1, 'markKyberPreKeyUsed called once');
  const r1 = await send(bob, alice, 'hello alice');
  assert.equal(r1.type, T.Whisper);
  assert.equal((await recv(alice, bob, r1)).toString(), 'hello alice');
  const m2 = await send(alice, bob, 'second');
  assert.equal(m2.type, T.Whisper);
  assert.equal((await recv(bob, alice, m2)).toString(), 'second');
});

test('T2 100 alternating + 50 in a row', async () => {
  const { alice, bob } = await handshake();
  for (let i = 0; i < 100; i++) {
    const [a, b] = i % 2 === 0 ? [alice, bob] : [bob, alice];
    const m = await send(a, b, 'msg' + i);
    assert.equal((await recv(b, a, m)).toString(), 'msg' + i);
  }
  for (let i = 0; i < 50; i++) {
    const m = await send(alice, bob, 'row' + i);
    assert.equal((await recv(bob, alice, m)).toString(), 'row' + i);
  }
});

test('T3 out of order delivery (5,3,1,2,4)', async () => {
  const { alice, bob } = await setup();
  const ms = [];
  for (let i = 1; i <= 5; i++) ms.push(await send(alice, bob, 'm' + i));
  for (const i of [5, 3, 1, 2, 4]) assert.equal((await recv(bob, alice, ms[i - 1])).toString(), 'm' + i);
  // again after the handshake is complete (Whisper messages)
  await recv(alice, bob, await send(bob, alice, 'reply'));
  const ws = [];
  for (let i = 1; i <= 5; i++) ws.push(await send(alice, bob, 'w' + i));
  for (const i of [5, 3, 1, 2, 4]) assert.equal((await recv(bob, alice, ws[i - 1])).toString(), 'w' + i);
});

test('T4 replay rejected with DuplicatedMessage', async () => {
  const { alice, bob } = await handshake();
  const m = await send(alice, bob, 'once');
  assert.equal((await recv(bob, alice, m)).toString(), 'once');
  await assert.rejects(() => recv(bob, alice, m), (e) => e.code === ErrorCode.DuplicatedMessage);
  // PreKey-type replay too
  const c = await setup();
  const pm = await send(c.alice, c.bob, 'first');
  await recv(c.bob, c.alice, pm);
  await assert.rejects(() => recv(c.bob, c.alice, pm), (e) => e.code === ErrorCode.DuplicatedMessage);
});

test('T5 tamper in version / header / body / MAC rejected; session still works', async () => {
  const { alice, bob } = await handshake();
  const text = 'x'.repeat(60); // same length every time so positions are comparable
  const posOf = (len) => ({ version: 0, header: 3, body: Math.floor(len / 2), mac_first: len - 8, mac_last: len - 1 });
  for (const cls of ['version', 'header', 'body', 'mac_first', 'mac_last']) {
    const m = await send(alice, bob, text);
    assert.equal(m.type, T.Whisper);
    const bad = Buffer.from(m.bytes); bad[posOf(m.bytes.length)[cls]] ^= 0x01;
    await assert.rejects(() => dec(bob, alice, m.type, bad), undefined, 'tamper ' + cls + ' must throw');
    assert.equal((await recv(bob, alice, m)).toString(), text, 'session still works after ' + cls);
  }
  // exhaustive: every single-bit flip of one message is rejected
  const m = await send(alice, bob, text);
  let accepted = 0;
  for (let pos = 0; pos < m.bytes.length; pos++) for (const bit of [0x01, 0x10, 0x80]) {
    const bad = Buffer.from(m.bytes); bad[pos] ^= bit;
    try { await dec(bob, alice, m.type, bad); accepted++; } catch { /* expected */ }
  }
  assert.equal(accepted, 0, 'no tampered variant accepted');
  assert.equal((await recv(bob, alice, m)).toString(), text);
});

test('T6 uniqueness proxy: 1000 encryptions of the same plaintext all distinct, counters strictly increasing', async () => {
  const { alice, bob } = await handshake();
  const seen = new Set(); let last = -1;
  for (let i = 0; i < 1000; i++) {
    const ct = await enc(alice, bob, 'same plaintext');
    assert.equal(ct.type(), T.Whisper);
    const bytes = Buffer.from(ct.serialize());
    seen.add(bytes.toString('base64'));
    const c = SignalMessage.deserialize(bytes).counter();
    assert.ok(c > last, 'counter strictly increasing');
    last = c;
  }
  assert.equal(seen.size, 1000);
});

test('T7 forward-secrecy proxy: state after decrypt cannot decrypt the old message again', async () => {
  const { alice, bob } = await handshake();
  const m = await send(alice, bob, 'secret-m1');
  const before = bob.stores.session.rawBytes(alice.address);
  assert.equal((await recv(bob, alice, m)).toString(), 'secret-m1');
  const after = bob.stores.session.rawBytes(alice.address);
  const clone = (bytes) => {
    const c = makeParty('clone', { identity: bob.identity, address: bob.address, registrationId: bob.registrationId });
    c.stores.session.setRaw(alice.address, bytes);
    c.stores.identity.retrust(alice.address, alice.identity.publicKey);
    return c;
  };
  // control: snapshot taken BEFORE decrypting can decrypt, so the test is meaningful
  assert.equal((await recv(clone(before), alice, m)).toString(), 'secret-m1');
  // snapshot AFTER decrypting cannot
  await assert.rejects(() => recv(clone(after), alice, m));
  assert.equal(after.includes(Buffer.from('secret-m1')), false);
  // Honest note: this only shows the old message key is gone from state; it is not a proof.
});

test('T8 identity change refused until explicitly re-trusted', async () => {
  const { alice, bob } = await handshake();
  const bob2 = makeParty('bob2', { address: bob.address });
  const { bundle } = await makeBundle(bob2);
  await assert.rejects(
    () => processPreKeyBundle(bundle, bob.address, alice.address, alice.stores.session, alice.stores.identity),
    (e) => e.code === ErrorCode.UntrustedIdentity);
  alice.stores.identity.retrust(bob.address, bob2.identity.publicKey);
  await processPreKeyBundle(bundle, bob.address, alice.address, alice.stores.session, alice.stores.identity);
  const m = await send(alice, bob2, 'to new identity');
  assert.equal((await recv(bob2, alice, m)).toString(), 'to new identity');
});

test('T9 PQ part is really used: PreKey message rejected if the Kyber key is missing', async () => {
  const { alice, bob } = await setup();
  const m = await send(alice, bob, 'needs kyber');
  assert.equal(m.type, T.PreKey);
  assert.ok(m.bytes.length > 1500, 'PreKey message carries a Kyber ciphertext (size ' + m.bytes.length + ')');
  const saved = new Map(bob.stores.kyber.m);
  bob.stores.kyber.m.clear();
  await assert.rejects(() => recv(bob, alice, m));
  assert.equal(bob.stores.pre.has(1), true, 'failed decrypt did not burn the one-time prekey');
  bob.stores.kyber.m = saved; // control: restoring the key lets the same message decrypt
  assert.equal((await recv(bob, alice, m)).toString(), 'needs kyber');
});
