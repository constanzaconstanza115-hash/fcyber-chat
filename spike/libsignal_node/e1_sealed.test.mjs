import test from 'node:test';
import assert from 'node:assert/strict';
import { PrivateKey, ServerCertificate, SenderCertificate, sealedSenderEncryptMessage, sealedSenderDecryptMessage } from '@signalapp/libsignal-client';
import { handshake } from './e1_common.mjs';

function certs(alice, expiration) {
  const trustRoot = PrivateKey.generate();
  const serverKey = PrivateKey.generate();
  const serverCert = ServerCertificate.new(1, serverKey.getPublicKey(), trustRoot);
  const senderCert = SenderCertificate.new(alice.uuid, null, 1, alice.identity.publicKey, expiration, serverCert, serverKey);
  return { trustRoot, serverKey, serverCert, senderCert };
}
const open = (bob, trustRoot, blob, now = Date.now()) => sealedSenderDecryptMessage(blob, trustRoot.getPublicKey(), now, null, bob.uuid, 1,
  bob.stores.session, bob.stores.identity, bob.stores.pre, bob.stores.signed, bob.stores.kyber);
const seal = (alice, bob, cert, text) => sealedSenderEncryptMessage(Buffer.from(text), bob.address, cert, alice.stores.session, alice.stores.identity);

test('S1 trust root, server cert and sender cert validate', async () => {
  const { alice } = await handshake();
  const c = certs(alice, Date.now() + 86400000);
  assert.equal(c.senderCert.validate(c.trustRoot.getPublicKey(), Date.now()), true);
  assert.equal(c.senderCert.validate(PrivateKey.generate().getPublicKey(), Date.now()), false, 'wrong trust root');
  assert.equal(c.senderCert.senderUuid(), alice.uuid);
});

test('S2 sealed sender round trip, sender uuid recovered', async () => {
  const { alice, bob } = await handshake();
  const c = certs(alice, Date.now() + 86400000);
  const blob = await seal(alice, bob, c.senderCert, 'sealed hello');
  const r = await open(bob, c.trustRoot, blob);
  assert.equal(r.senderUuid(), alice.uuid);
  assert.equal(Buffer.from(r.message()).toString(), 'sealed hello');
  // wrong trust root rejected
  const blob2 = await seal(alice, bob, c.senderCert, 'again');
  await assert.rejects(() => open(bob, PrivateKey.generate(), blob2));
});

test('S2b sealed sender also works as the very first (PreKey) message', async () => {
  const { setup } = await import('./e1_common.mjs');
  const { alice, bob } = await setup();
  const c = certs(alice, Date.now() + 86400000);
  const blob = await seal(alice, bob, c.senderCert, 'first sealed');
  const r = await open(bob, c.trustRoot, blob);
  assert.equal(Buffer.from(r.message()).toString(), 'first sealed');
  assert.equal(r.senderUuid(), alice.uuid);
});

test('S3 sealed blob does not contain the sender uuid (UTF-8, raw 16 bytes, hex-free)', async () => {
  const { alice, bob } = await handshake();
  const c = certs(alice, Date.now() + 86400000);
  const blob = Buffer.from(await seal(alice, bob, c.senderCert, 'who am i'));
  assert.equal(blob.includes(Buffer.from(alice.uuid, 'utf8')), false);
  assert.equal(blob.includes(Buffer.from(alice.uuid.replace(/-/g, ''), 'hex')), false);
  assert.equal(blob.includes(Buffer.from('who am i')), false);
  assert.equal(blob.includes(Buffer.from(alice.identity.publicKey.serialize())), false);
});

test('S4 expired sender certificate rejected', async () => {
  const { alice, bob } = await handshake();
  const c = certs(alice, Date.now() - 1000);
  assert.equal(c.senderCert.validate(c.trustRoot.getPublicKey(), Date.now()), false);
  const blob = await seal(alice, bob, c.senderCert, 'expired');
  await assert.rejects(() => open(bob, c.trustRoot, blob));
  // control: same cert accepted when decrypt time is before expiration
  const blob2 = await seal(alice, bob, c.senderCert, 'expired2');
  const r = await open(bob, c.trustRoot, blob2, Date.now() - 60000);
  assert.equal(Buffer.from(r.message()).toString(), 'expired2');
});
