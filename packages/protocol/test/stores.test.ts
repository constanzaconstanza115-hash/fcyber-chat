// P1.4: unit tests for every in-memory store, including removePreKey, isTrustedIdentity and wipe().
import test from 'node:test';
import assert from 'node:assert/strict';
import {
  IdentityKeyPair, PrivateKey, ProtocolAddress, PreKeyRecord, SignedPreKeyRecord, KyberPreKeyRecord, KEMKeyPair, SessionRecord, IdentityChange, Direction,
} from '@signalapp/libsignal-client';
import {
  MemSessionStore, MemIdentityStore, MemPreKeyStore, MemSignedPreKeyStore, MemKyberPreKeyStore, wipeStores, createAccount, makeBundle, startSession,
} from '../src/index.ts';
import { send, recv } from './kit.ts';

const addr = (n: string) => ProtocolAddress.new(n, 1);

test('pre-key store: save, get, has, removePreKey really deletes, missing id throws', async () => {
  const s = new MemPreKeyStore();
  const k = PrivateKey.generate();
  await s.savePreKey(7, PreKeyRecord.new(7, k.getPublicKey(), k));
  assert.equal(s.has(7), true);
  assert.equal((await s.getPreKey(7)).id(), 7);
  await s.removePreKey(7);
  assert.equal(s.has(7), false);
  await assert.rejects(() => s.getPreKey(7));
  await s.removePreKey(7); // idempotent
});

test('signed pre-key store round trip', async () => {
  const s = new MemSignedPreKeyStore();
  const id = IdentityKeyPair.generate();
  const k = PrivateKey.generate();
  const sig = id.privateKey.sign(k.getPublicKey().serialize());
  await s.saveSignedPreKey(3, SignedPreKeyRecord.new(3, 1, k.getPublicKey(), k, sig));
  assert.equal((await s.getSignedPreKey(3)).id(), 3);
  await assert.rejects(() => s.getSignedPreKey(4));
});

test('kyber store: markKyberPreKeyUsed records the tuple and deletes the one-time key', async () => {
  const s = new MemKyberPreKeyStore();
  const id = IdentityKeyPair.generate();
  const kp = KEMKeyPair.generate();
  await s.saveKyberPreKey(5, KyberPreKeyRecord.new(5, 1, kp, id.privateKey.sign(kp.getPublicKey().serialize())));
  assert.equal(s.has(5), true);
  await s.markKyberPreKeyUsed(5, 9, PrivateKey.generate().getPublicKey());
  assert.equal(s.has(5), false);
  assert.equal(s.used.length, 1);
  assert.equal(s.used[0]!.id, 5);
  assert.equal(s.used[0]!.signedPreKeyId, 9);
  await assert.rejects(() => s.getKyberPreKey(5));
});

test('identity store: TOFU, refuses a CHANGED key, explicit retrust, pin()', async () => {
  const me = IdentityKeyPair.generate();
  const s = new MemIdentityStore(me, 123);
  assert.equal(await s.getLocalRegistrationId(), 123);
  assert.ok(await s.getIdentityKey());
  const a = addr('contact'); const k1 = PrivateKey.generate().getPublicKey(); const k2 = PrivateKey.generate().getPublicKey();
  assert.equal(await s.isTrustedIdentity(a, k1, Direction.Sending), true, 'unknown: trust on first use');
  assert.equal(await s.saveIdentity(a, k1), IdentityChange.NewOrUnchanged);
  assert.equal(await s.saveIdentity(a, k1), IdentityChange.NewOrUnchanged);
  assert.equal(await s.isTrustedIdentity(a, k1, Direction.Receiving), true);
  assert.equal(await s.isTrustedIdentity(a, k2, Direction.Receiving), false, 'changed key refused');
  assert.equal(await s.isTrustedIdentity(a, k2, Direction.Sending), false);
  assert.ok((await s.getIdentity(a))!.equals(k1));
  s.retrust(a, k2);
  assert.equal(await s.isTrustedIdentity(a, k2, Direction.Sending), true);
  assert.equal(await s.saveIdentity(a, k1), IdentityChange.ReplacedExisting);
  const b = addr('pinned'); s.pin(b, k1);
  assert.equal(await s.isTrustedIdentity(b, k2, Direction.Receiving), false);
  assert.equal(await s.getIdentity(addr('nobody')), null);
});

test('session store: save/get/getExisting, missing -> null / throws', async () => {
  const { alice, bob } = await (async () => { const alice = createAccount(); const bob = createAccount(); await startSession(alice, await makeBundle(bob)); return { alice, bob }; })();
  const s = alice.stores.session;
  assert.equal(s.has(bob.address), true);
  const rec = await s.getSession(bob.address);
  assert.ok(rec);
  assert.equal(await s.getSession(addr('none')), null);
  assert.equal((await s.getExistingSessions([bob.address])).length, 1);
  await assert.rejects(() => s.getExistingSessions([addr('none')]));
  await s.saveSession(addr('copy'), rec as SessionRecord);
  assert.equal(s.has(addr('copy')), true);
});

test('wipe(): every map empty afterwards, identity key unusable, and the buffers are zero-filled', async () => {
  const alice = createAccount(); const bob = createAccount();
  await startSession(alice, await makeBundle(bob));
  await recv(bob, alice, await send(alice, bob, 'x'));
  const held = [...bob.stores.session.m.values()][0]!;
  assert.ok(held.some((b) => b !== 0));
  wipeStores(bob.stores);
  assert.equal(bob.stores.session.m.size, 0);
  assert.equal(bob.stores.identity.known.size, 0);
  assert.equal(bob.stores.pre.m.size, 0);
  assert.equal(bob.stores.signed.m.size, 0);
  assert.equal(bob.stores.kyber.m.size, 0);
  assert.ok(held.every((b) => b === 0), 'session record bytes were zero-filled');
  await assert.rejects(() => bob.stores.identity.getIdentityKey());
  const s = new MemSessionStore(); s.wipe();
});
