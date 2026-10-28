// In-memory stores for the spike. Throwaway code: never imported by Phase 1 packages.
import {
  SessionStore, IdentityKeyStore, PreKeyStore, SignedPreKeyStore, KyberPreKeyStore,
  SessionRecord, PreKeyRecord, SignedPreKeyRecord, KyberPreKeyRecord,
  IdentityChange, PublicKey,
} from '@signalapp/libsignal-client';

export class MemSessionStore extends SessionStore {
  m = new Map();
  async saveSession(name, record) { this.m.set(name.toString(), Buffer.from(record.serialize())); }
  async getSession(name) {
    const b = this.m.get(name.toString());
    return b ? SessionRecord.deserialize(b) : null;
  }
  async getExistingSessions(addresses) {
    return addresses.map((a) => {
      const b = this.m.get(a.toString());
      if (!b) throw new Error('no session');
      return SessionRecord.deserialize(b);
    });
  }
  rawBytes(name) { const b = this.m.get(name.toString()); return b ? Buffer.from(b) : null; }
  setRaw(name, bytes) { this.m.set(name.toString(), Buffer.from(bytes)); }
  wipe() { for (const v of this.m.values()) v.fill(0); this.m.clear(); }
}

export class MemIdentityStore extends IdentityKeyStore {
  known = new Map();
  constructor(identityKeyPair, registrationId) {
    super();
    this.kp = identityKeyPair;
    this.regId = registrationId;
  }
  async getIdentityKey() { return this.kp.privateKey; }
  async getLocalRegistrationId() { return this.regId; }
  async saveIdentity(name, key) {
    const k = name.toString();
    const old = this.known.get(k);
    this.known.set(k, Buffer.from(key.serialize()));
    if (old && !old.equals(Buffer.from(key.serialize()))) return IdentityChange.ReplacedExisting;
    return IdentityChange.NewOrUnchanged;
  }
  // Trust on first use; a DIFFERENT key than the stored one is refused until the app re-trusts.
  async isTrustedIdentity(name, key, _direction) {
    const old = this.known.get(name.toString());
    return !old || old.equals(Buffer.from(key.serialize()));
  }
  async getIdentity(name) {
    const b = this.known.get(name.toString());
    return b ? PublicKey.deserialize(b) : null;
  }
  // The explicit "user accepted the new safety number" action.
  retrust(name, key) { this.known.set(name.toString(), Buffer.from(key.serialize())); }
  wipe() { this.known.clear(); }
}

export class MemPreKeyStore extends PreKeyStore {
  m = new Map();
  async savePreKey(id, r) { this.m.set(id, Buffer.from(r.serialize())); }
  async getPreKey(id) {
    const b = this.m.get(id);
    if (!b) throw new Error('no prekey ' + id);
    return PreKeyRecord.deserialize(b);
  }
  async removePreKey(id) { this.m.delete(id); }
  has(id) { return this.m.has(id); }
  wipe() { this.m.clear(); }
}

export class MemSignedPreKeyStore extends SignedPreKeyStore {
  m = new Map();
  async saveSignedPreKey(id, r) { this.m.set(id, Buffer.from(r.serialize())); }
  async getSignedPreKey(id) {
    const b = this.m.get(id);
    if (!b) throw new Error('no signed prekey ' + id);
    return SignedPreKeyRecord.deserialize(b);
  }
  wipe() { this.m.clear(); }
}

export class MemKyberPreKeyStore extends KyberPreKeyStore {
  m = new Map();
  used = [];
  async saveKyberPreKey(id, r) { this.m.set(id, Buffer.from(r.serialize())); }
  async getKyberPreKey(id) {
    const b = this.m.get(id);
    if (!b) throw new Error('no kyber prekey ' + id);
    return KyberPreKeyRecord.deserialize(b);
  }
  async markKyberPreKeyUsed(id, signedPreKeyId, baseKey) {
    this.used.push({ id, signedPreKeyId, baseKey: Buffer.from(baseKey.serialize()).toString('hex') });
    this.m.delete(id); // one-time Kyber key
  }
  has(id) { return this.m.has(id); }
  wipe() { this.m.clear(); this.used.length = 0; }
}
