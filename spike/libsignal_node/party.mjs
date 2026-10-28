import crypto from 'node:crypto';
import {
  IdentityKeyPair, PrivateKey, ProtocolAddress, PreKeyRecord, SignedPreKeyRecord,
  KyberPreKeyRecord, KEMKeyPair, PreKeyBundle,
} from '@signalapp/libsignal-client';
import {
  MemSessionStore, MemIdentityStore, MemPreKeyStore, MemSignedPreKeyStore, MemKyberPreKeyStore,
} from './memstores.mjs';

export function makeParty(name, opts = {}) {
  const identity = opts.identity ?? IdentityKeyPair.generate();
  const registrationId = opts.registrationId ?? 1 + crypto.randomInt(16380);
  const address = opts.address ?? ProtocolAddress.new(crypto.randomUUID(), 1);
  const uuid = address.name();
  const stores = {
    session: new MemSessionStore(),
    identity: new MemIdentityStore(identity, registrationId),
    pre: new MemPreKeyStore(),
    signed: new MemSignedPreKeyStore(),
    kyber: new MemKyberPreKeyStore(),
  };
  return { name, identity, registrationId, uuid, address, stores };
}

// One-time EC prekey, signed prekey, Kyber prekey; privates saved in the party's stores.
export async function makeBundle(p, ids = { pk: 1, spk: 1, kpk: 1 }) {
  const pk = PrivateKey.generate();
  await p.stores.pre.savePreKey(ids.pk, PreKeyRecord.new(ids.pk, pk.getPublicKey(), pk));
  const spk = PrivateKey.generate();
  const sig = p.identity.privateKey.sign(spk.getPublicKey().serialize());
  await p.stores.signed.saveSignedPreKey(ids.spk, SignedPreKeyRecord.new(ids.spk, Date.now(), spk.getPublicKey(), spk, sig));
  const kp = KEMKeyPair.generate();
  const ksig = p.identity.privateKey.sign(kp.getPublicKey().serialize());
  await p.stores.kyber.saveKyberPreKey(ids.kpk, KyberPreKeyRecord.new(ids.kpk, Date.now(), kp, ksig));
  const bundle = PreKeyBundle.new(
    p.registrationId, 1, ids.pk, pk.getPublicKey(), ids.spk, spk.getPublicKey(), sig,
    p.identity.publicKey, ids.kpk, kp.getPublicKey(), ksig);
  return { bundle, parts: { ids, pk: pk.getPublicKey(), spk: spk.getPublicKey(), sig, kpk: kp.getPublicKey(), ksig } };
}
