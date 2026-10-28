// In-memory libsignal stores. Nothing is ever written to disk. wipe() clears every Map.
import type { Buf } from './types.ts';
import {
  SessionStore, IdentityKeyStore, PreKeyStore, SignedPreKeyStore, KyberPreKeyStore,
  SessionRecord, PreKeyRecord, SignedPreKeyRecord, KyberPreKeyRecord,
  IdentityChange, PublicKey, type IdentityKeyPair, type ProtocolAddress, type PrivateKey, type Direction,
} from '@signalapp/libsignal-client';

export class MemSessionStore extends SessionStore {
  readonly m = new Map<string, Buf>();
  async saveSession(name: ProtocolAddress, record: SessionRecord): Promise<void> { this.m.set(name.toString(), Buffer.from(record.serialize())); }
  async getSession(name: ProtocolAddress): Promise<SessionRecord | null> {
    const b = this.m.get(name.toString());
    return b ? SessionRecord.deserialize(b) : null;
  }
  async getExistingSessions(addresses: ProtocolAddress[]): Promise<SessionRecord[]> {
    return addresses.map((a) => {
      const b = this.m.get(a.toString());
      if (!b) throw new Error('no_session');
      return SessionRecord.deserialize(b);
    });
  }
  has(name: ProtocolAddress): boolean { return this.m.has(name.toString()); }
  rawBytes(name: ProtocolAddress): Buf | null { const b = this.m.get(name.toString()); return b ? Buffer.from(b) : null; }
  setRaw(name: ProtocolAddress, bytes: Uint8Array): void { this.m.set(name.toString(), Buffer.from(bytes)); }
  wipe(): void { for (const v of this.m.values()) v.fill(0); this.m.clear(); }
}

export class MemIdentityStore extends IdentityKeyStore {
  readonly known = new Map<string, Buf>();
  private kp: IdentityKeyPair | null;
  private readonly regId: number;
  constructor(identityKeyPair: IdentityKeyPair, registrationId: number) {
    super();
    this.kp = identityKeyPair;
    this.regId = registrationId;
  }
  async getIdentityKey(): Promise<PrivateKey> {
    if (!this.kp) throw new Error('wiped');
    return this.kp.privateKey;
  }
  async getLocalRegistrationId(): Promise<number> { return this.regId; }
  async saveIdentity(name: ProtocolAddress, key: PublicKey): Promise<IdentityChange> {
    const k = name.toString();
    const old = this.known.get(k);
    const nu = Buffer.from(key.serialize());
    this.known.set(k, nu);
    return old && !old.equals(nu) ? IdentityChange.ReplacedExisting : IdentityChange.NewOrUnchanged;
  }
  // Trust on first use; a DIFFERENT key than the stored one is refused until the app re-trusts.
  async isTrustedIdentity(name: ProtocolAddress, key: PublicKey, _direction: Direction): Promise<boolean> {
    const old = this.known.get(name.toString());
    return !old || old.equals(Buffer.from(key.serialize()));
  }
  async getIdentity(name: ProtocolAddress): Promise<PublicKey | null> {
    const b = this.known.get(name.toString());
    return b ? PublicKey.deserialize(b) : null;
  }
  /** Pin a contact's classical key (used after the QR check) so a different key is refused later. */
  pin(name: ProtocolAddress, key: PublicKey): void { this.known.set(name.toString(), Buffer.from(key.serialize())); }
  /** The explicit "user accepted the new safety number" action. */
  retrust(name: ProtocolAddress, key: PublicKey): void { this.pin(name, key); }
  wipe(): void { this.known.clear(); this.kp = null; }
}

export class MemPreKeyStore extends PreKeyStore {
  readonly m = new Map<number, Buf>();
  async savePreKey(id: number, r: PreKeyRecord): Promise<void> { this.m.set(id, Buffer.from(r.serialize())); }
  async getPreKey(id: number): Promise<PreKeyRecord> {
    const b = this.m.get(id);
    if (!b) throw new Error('no_prekey');
    return PreKeyRecord.deserialize(b);
  }
  async removePreKey(id: number): Promise<void> { const b = this.m.get(id); b?.fill(0); this.m.delete(id); }
  has(id: number): boolean { return this.m.has(id); }
  wipe(): void { for (const v of this.m.values()) v.fill(0); this.m.clear(); }
}

export class MemSignedPreKeyStore extends SignedPreKeyStore {
  readonly m = new Map<number, Buf>();
  async saveSignedPreKey(id: number, r: SignedPreKeyRecord): Promise<void> { this.m.set(id, Buffer.from(r.serialize())); }
  async getSignedPreKey(id: number): Promise<SignedPreKeyRecord> {
    const b = this.m.get(id);
    if (!b) throw new Error('no_signed_prekey');
    return SignedPreKeyRecord.deserialize(b);
  }
  has(id: number): boolean { return this.m.has(id); }
  wipe(): void { for (const v of this.m.values()) v.fill(0); this.m.clear(); }
}

export class MemKyberPreKeyStore extends KyberPreKeyStore {
  readonly m = new Map<number, Buf>();
  readonly used: { id: number; signedPreKeyId: number; baseKey: string }[] = [];
  async saveKyberPreKey(id: number, r: KyberPreKeyRecord): Promise<void> { this.m.set(id, Buffer.from(r.serialize())); }
  async getKyberPreKey(id: number): Promise<KyberPreKeyRecord> {
    const b = this.m.get(id);
    if (!b) throw new Error('no_kyber_prekey');
    return KyberPreKeyRecord.deserialize(b);
  }
  async markKyberPreKeyUsed(id: number, signedPreKeyId: number, baseKey: PublicKey): Promise<void> {
    this.used.push({ id, signedPreKeyId, baseKey: Buffer.from(baseKey.serialize()).toString('hex') });
    const b = this.m.get(id); b?.fill(0);
    this.m.delete(id); // one-time Kyber key
  }
  has(id: number): boolean { return this.m.has(id); }
  wipe(): void { for (const v of this.m.values()) v.fill(0); this.m.clear(); this.used.length = 0; }
}

export interface Stores {
  session: MemSessionStore;
  identity: MemIdentityStore;
  pre: MemPreKeyStore;
  signed: MemSignedPreKeyStore;
  kyber: MemKyberPreKeyStore;
}
export function wipeStores(s: Stores): void {
  s.session.wipe(); s.identity.wipe(); s.pre.wipe(); s.signed.wipe(); s.kyber.wipe();
}
