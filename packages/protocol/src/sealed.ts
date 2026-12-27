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

/**
 * Audit 2026-12-26: what a relay needs to RUN. Issuing a sender certificate takes the server key and
 * its certificate; checking one only takes the root's PUBLIC key, so the root private key can stay
 * offline (a stolen relay then cannot mint new server certificates).
 */
export interface ServerTrust { rootPub: PublicKey; serverPriv: PrivateKey; serverCert: ServerCertificate }
export interface ServerTrustBytes { rootPub: Buf; serverPriv: Buf; serverCert: Buf }
export const serverTrustFromBytes = (b: ServerTrustBytes): ServerTrust => ({
  rootPub: PublicKey.deserialize(b.rootPub), serverPriv: PrivateKey.deserialize(b.serverPriv), serverCert: ServerCertificate.deserialize(b.serverCert),
});
/** True if the server certificate really is signed by that root (else every client would reject every message). */
export const serverTrustConsistent = (t: ServerTrust): boolean => t.rootPub.verify(t.serverCert.certificateData(), t.serverCert.signature());
/** The root public key of either form. */
export const trustRootPub = (t: Trust | ServerTrust): PublicKey => ('rootPub' in t ? t.rootPub : t.rootPriv.getPublicKey());

export function issueSenderCert(t: Pick<Trust, 'serverPriv' | 'serverCert'>,uuid: string, identityKey: PublicKey, expiresAtMs: number, deviceId = 1): SenderCertificate {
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
