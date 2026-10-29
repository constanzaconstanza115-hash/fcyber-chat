// Account, prekey bundles, sessions, encrypt/decrypt and padding. Libsignal does all protocol crypto.
// Rule: this package is the only place that imports @signalapp/libsignal-client.
import type { Buf } from './types.ts';
import crypto from 'node:crypto';
import {
  IdentityKeyPair, PrivateKey, PublicKey, ProtocolAddress, PreKeyRecord, SignedPreKeyRecord, KyberPreKeyRecord,
  KEMKeyPair, KEMPublicKey, PreKeyBundle, PreKeySignalMessage, SignalMessage, CiphertextMessageType,
  processPreKeyBundle, signalEncrypt, signalDecrypt, signalDecryptPreKey,
} from '@signalapp/libsignal-client';
import { newPqIdentity, signHybridBundle, verifyHybridBundle, type HybridBundle, type HybridIdentity, type Pinned } from './hybrid.ts';
import {
  MemSessionStore, MemIdentityStore, MemPreKeyStore, MemSignedPreKeyStore, MemKyberPreKeyStore, type Stores,
} from './stores.ts';

/** Errors carry a code, never data (builder rule 1). */
export class ChatError extends Error {
  readonly code: string;
  constructor(code: string) { super(code); this.name = 'ChatError'; this.code = code; }
}

export interface Account {
  uuid: string;
  registrationId: number;
  address: ProtocolAddress;
  identity: HybridIdentity;
  stores: Stores;
}

export const addressOf = (uuid: string): ProtocolAddress => ProtocolAddress.new(uuid, 1);

export function createAccount(opts: { uuid?: string; identity?: IdentityKeyPair } = {}): Account {
  const classical = opts.identity ?? IdentityKeyPair.generate();
  const uuid = opts.uuid ?? crypto.randomUUID();
  const registrationId = 1 + crypto.randomInt(16380);
  return {
    uuid, registrationId, address: addressOf(uuid),
    identity: { classical, pq: newPqIdentity() },
    stores: {
      session: new MemSessionStore(),
      identity: new MemIdentityStore(classical, registrationId),
      pre: new MemPreKeyStore(),
      signed: new MemSignedPreKeyStore(),
      kyber: new MemKyberPreKeyStore(),
    },
  };
}

/** One-time EC prekey, signed prekey and ML-KEM-1024 prekey (private halves go into the stores), then the hybrid-signed bundle. */
export async function makeBundle(a: Account, o: { now?: number; ttlMs?: number; ids?: { pk: number; spk: number; kpk: number } } = {}): Promise<HybridBundle> {
  const now = o.now ?? Date.now();
  const ids = o.ids ?? { pk: 1, spk: 1, kpk: 1 };
  const idPriv = a.identity.classical.privateKey;
  const pk = PrivateKey.generate();
  await a.stores.pre.savePreKey(ids.pk, PreKeyRecord.new(ids.pk, pk.getPublicKey(), pk));
  const spk = PrivateKey.generate();
  const spkSig = idPriv.sign(spk.getPublicKey().serialize());
  await a.stores.signed.saveSignedPreKey(ids.spk, SignedPreKeyRecord.new(ids.spk, now, spk.getPublicKey(), spk, spkSig));
  const kp = KEMKeyPair.generate();
  const kpkSig = idPriv.sign(kp.getPublicKey().serialize());
  await a.stores.kyber.saveKyberPreKey(ids.kpk, KyberPreKeyRecord.new(ids.kpk, now, kp, kpkSig));
  return signHybridBundle(a.identity, {
    ids, pk: pk.getPublicKey().serialize(), spk: spk.getPublicKey().serialize(), spkSig,
    kpk: kp.getPublicKey().serialize(), kpkSig,
  }, { now, ttlMs: o.ttlMs, reg: a.registrationId, uuid: a.uuid });
}

/** The hybrid gate: a bundle that fails either signature, the pinned identity or the validity window never reaches libsignal. */
export async function startSession(a: Account, bundle: HybridBundle, o: { pinned?: Pinned | null; now?: number } = {}): Promise<void> {
  const v = verifyHybridBundle(bundle, { pinned: o.pinned ?? null, now: o.now });
  if (!v.ok) throw new ChatError('hybrid_verify_failed:' + v.reason);
  const ls = PreKeyBundle.new(
    bundle.reg, bundle.dev, bundle.pk.length ? bundle.pkId : null, bundle.pk.length ? PublicKey.deserialize(bundle.pk) : null, bundle.spkId, PublicKey.deserialize(bundle.spk), bundle.spkSig,
    PublicKey.deserialize(bundle.ik), bundle.kpkId, KEMPublicKey.deserialize(bundle.kpk), bundle.kpkSig);
  await processPreKeyBundle(ls, addressOf(bundle.uuid), a.address, a.stores.session, a.stores.identity);
}

export type CipherType = 'prekey' | 'whisper';
export interface Cipher { type: CipherType; bytes: Buf }

export async function encrypt(a: Account, toUuid: string, plaintext: Uint8Array): Promise<Cipher> {
  const ct = await signalEncrypt(Buffer.from(plaintext), addressOf(toUuid), a.address, a.stores.session, a.stores.identity);
  const type: CipherType = ct.type() === CiphertextMessageType.PreKey ? 'prekey' : 'whisper';
  return { type, bytes: Buffer.from(ct.serialize()) };
}

export async function decrypt(a: Account, fromUuid: string, type: CipherType, bytes: Uint8Array): Promise<Buf> {
  const from = addressOf(fromUuid);
  const s = a.stores;
  if (type === 'prekey') {
    return Buffer.from(await signalDecryptPreKey(PreKeySignalMessage.deserialize(Buffer.from(bytes)), from, a.address, s.session, s.identity, s.pre, s.signed, s.kyber));
  }
  return Buffer.from(await signalDecrypt(SignalMessage.deserialize(Buffer.from(bytes)), from, a.address, s.session, s.identity));
}

// ---- padding: 0x80 then 0x00 up to the next multiple of 160 bytes (ISO/IEC 7816-4 style) ----
export const PAD_BLOCK = 160;
export function pad(plain: Uint8Array): Buf {
  const total = Math.ceil((plain.length + 1) / PAD_BLOCK) * PAD_BLOCK;
  const out = Buffer.alloc(total);
  out.set(plain, 0);
  out[plain.length] = 0x80;
  return out;
}
/** Strips trailing zeros then exactly one 0x80. Throws ChatError('bad_padding') if the marker is missing. */
export function unpad(padded: Uint8Array): Buf {
  let i = padded.length - 1;
  while (i >= 0 && padded[i] === 0) i--;
  if (i < 0 || padded[i] !== 0x80 || padded.length % PAD_BLOCK !== 0) throw new ChatError('bad_padding');
  return Buffer.from(padded.subarray(0, i));
}
