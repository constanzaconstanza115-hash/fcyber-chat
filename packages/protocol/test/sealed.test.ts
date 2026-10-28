// P1.6: sealed sender with the test trust root (S1-S4) plus trust (de)serialisation used by the make-trust tool.
import test from 'node:test';
import assert from 'node:assert/strict';
import { PrivateKey } from '@signalapp/libsignal-client';
import { createTrust, issueSenderCert, seal, unseal, trustToBytes, trustFromBytes, type Account } from '../src/index.ts';
import { handshake, setup } from './kit.ts';

const certFor = (alice: Account, exp: number) => {
  const trust = createTrust();
  return { trust, cert: issueSenderCert(trust, alice.uuid, alice.identity.classical.publicKey, exp) };
};

test('S1 trust root, server cert and sender cert validate; wrong root fails', async () => {
  const { alice } = await handshake();
  const { trust, cert } = certFor(alice, Date.now() + 86400000);
  assert.equal(cert.validate(trust.rootPriv.getPublicKey(), Date.now()), true);
  assert.equal(cert.validate(PrivateKey.generate().getPublicKey(), Date.now()), false);
  assert.equal(cert.senderUuid(), alice.uuid);
});

test('S2 sealed sender round trip returns the sender uuid; wrong trust root rejected', async () => {
  const { alice, bob } = await handshake();
  const { trust, cert } = certFor(alice, Date.now() + 86400000);
  const r = await unseal(bob, await seal(alice, bob.uuid, cert, Buffer.from('sealed hello')), trust.rootPriv.getPublicKey(), Date.now());
  assert.equal(r.senderUuid, alice.uuid);
  assert.equal(r.message.toString(), 'sealed hello');
  const blob2 = await seal(alice, bob.uuid, cert, Buffer.from('again'));
  await assert.rejects(() => unseal(bob, blob2, PrivateKey.generate().getPublicKey(), Date.now()));
});

test('S2b sealed sender works as the very first (prekey) message', async () => {
  const { alice, bob } = await setup();
  const { trust, cert } = certFor(alice, Date.now() + 86400000);
  const r = await unseal(bob, await seal(alice, bob.uuid, cert, Buffer.from('first sealed')), trust.rootPriv.getPublicKey(), Date.now());
  assert.equal(r.message.toString(), 'first sealed');
  assert.equal(r.senderUuid, alice.uuid);
});

test('S3 sealed blob does not contain the sender uuid, plaintext or sender identity key', async () => {
  const { alice, bob } = await handshake();
  const { cert } = certFor(alice, Date.now() + 86400000);
  const blob = Buffer.from(await seal(alice, bob.uuid, cert, Buffer.from('who am i')));
  assert.equal(blob.includes(Buffer.from(alice.uuid, 'utf8')), false);
  assert.equal(blob.includes(Buffer.from(alice.uuid.replace(/-/g, ''), 'hex')), false);
  assert.equal(blob.includes(Buffer.from('who am i')), false);
  assert.equal(blob.includes(Buffer.from(alice.identity.classical.publicKey.serialize())), false);
});

test('S4 expired sender certificate rejected (control: accepted before expiry)', async () => {
  const { alice, bob } = await handshake();
  const { trust, cert } = certFor(alice, Date.now() - 1000);
  assert.equal(cert.validate(trust.rootPriv.getPublicKey(), Date.now()), false);
  const blob = await seal(alice, bob.uuid, cert, Buffer.from('expired'));
  await assert.rejects(() => unseal(bob, blob, trust.rootPriv.getPublicKey(), Date.now()));
  const r = await unseal(bob, await seal(alice, bob.uuid, cert, Buffer.from('expired2')), trust.rootPriv.getPublicKey(), Date.now() - 60000);
  assert.equal(r.message.toString(), 'expired2');
});

test('trust material serialises and reloads; a cert issued after reload validates under the original root', async () => {
  const { alice } = await handshake();
  const t = createTrust();
  const t2 = trustFromBytes(trustToBytes(t));
  const cert = issueSenderCert(t2, alice.uuid, alice.identity.classical.publicKey, Date.now() + 1000);
  assert.equal(cert.validate(t.rootPriv.getPublicKey(), Date.now()), true);
});
