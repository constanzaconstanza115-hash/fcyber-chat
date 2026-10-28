// Sealed sender with a TEST trust root (Phase 1 shortcut: in Phase 2 a certificate service replaces it).
import type { Buf } from './types.ts';
import {
  PrivateKey, PublicKey, ServerCertificate, SenderCertificate, sealedSenderEncryptMessage, sealedSenderDecryptMessage,
} from '@signalapp/libsignal-client';
import { addressOf, type Account } from './session.ts';

export interface Trust { rootPriv: PrivateKey; serverPriv: PrivateKey; serverCert: ServerCertificate }

export function createTrust(): Trust {
  const rootPriv = PrivateKey.generate();
  const serverPriv = PrivateKey.generate();
  const serverCert = ServerCertificate.new(1, serverPriv.getPublicKey(), rootPriv);
  return { rootPriv, serverPriv, serverCert };
}
export interface TrustBytes { rootPriv: Buf; serverPriv: Buf; serverCert: Buf }
export const trustToBytes = (t: Trust): TrustBytes => ({
  rootPriv: Buffer.from(t.rootPriv.serialize()), serverPriv: Buffer.from(t.serverPriv.serialize()), serverCert: Buffer.from(t.serverCert.serialize()),
});
export const trustFromBytes = (b: TrustBytes): Trust => ({
  rootPriv: PrivateKey.deserialize(b.rootPriv), serverPriv: PrivateKey.deserialize(b.serverPriv), serverCert: ServerCertificate.deserialize(b.serverCert),
});

export function issueSenderCert(t: Trust, uuid: string, identityKey: PublicKey, expiresAtMs: number, deviceId = 1): SenderCertificate {
  return SenderCertificate.new(uuid, null, deviceId, identityKey, expiresAtMs, t.serverCert, t.serverPriv);
}

export function seal(a: Account, toUuid: string, cert: SenderCertificate, plaintext: Uint8Array): Promise<Uint8Array> {
  return sealedSenderEncryptMessage(Buffer.from(plaintext), addressOf(toUuid), cert, a.stores.session, a.stores.identity);
}

export interface Unsealed { senderUuid: string; deviceId: number; message: Buf }
export async function unseal(a: Account, blob: Uint8Array, trustRoot: PublicKey, nowMs: number): Promise<Unsealed> {
  const s = a.stores;
  const r = await sealedSenderDecryptMessage(Buffer.from(blob), trustRoot, nowMs, null, a.uuid, 1, s.session, s.identity, s.pre, s.signed, s.kyber);
  return { senderUuid: r.senderUuid(), deviceId: r.deviceId(), message: Buffer.from(r.message()) };
}
