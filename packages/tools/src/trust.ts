// TEST trust root for sealed sender (Phase 1 shortcut; Phase 2 replaces it with a certificate service).
// The private root key sits in a plain file under .profiles/_trust (gitignored). Not for real use.
import fs from 'node:fs';
import path from 'node:path';
import {
  createTrust, trustToBytes, trustFromBytes, issueSenderCert, PublicKey, type Trust, type Buf,
} from '@chat/protocol';

export const DEFAULT_TRUST_DIR = path.join(import.meta.dirname, '..', '..', '..', '.profiles', '_trust');
const F = { root: 'root.key', server: 'server.key', cert: 'server.cert', pub: 'root.pub' } as const;
const rd = (dir: string, f: string) => Buffer.from(fs.readFileSync(path.join(dir, f), 'utf8').trim(), 'hex');

export function initTrust(dir: string = DEFAULT_TRUST_DIR, force = false): Trust {
  if (!force && fs.existsSync(path.join(dir, F.root))) throw new Error('trust_exists');
  fs.mkdirSync(dir, { recursive: true });
  const t = createTrust();
  const b = trustToBytes(t);
  fs.writeFileSync(path.join(dir, F.root), b.rootPriv.toString('hex'), { mode: 0o600 });
  fs.writeFileSync(path.join(dir, F.server), b.serverPriv.toString('hex'), { mode: 0o600 });
  fs.writeFileSync(path.join(dir, F.cert), b.serverCert.toString('hex'));
  fs.writeFileSync(path.join(dir, F.pub), Buffer.from(t.rootPriv.getPublicKey().serialize()).toString('hex'));
  return t;
}
export function loadTrust(dir: string = DEFAULT_TRUST_DIR): Trust {
  return trustFromBytes({ rootPriv: rd(dir, F.root), serverPriv: rd(dir, F.server), serverCert: rd(dir, F.cert) });
}
export function ensureTrust(dir: string = DEFAULT_TRUST_DIR): Trust {
  return fs.existsSync(path.join(dir, F.root)) ? loadTrust(dir) : initTrust(dir);
}
export function loadRootPublic(dir: string = DEFAULT_TRUST_DIR): PublicKey {
  return PublicKey.deserialize(rd(dir, F.pub));
}
/** Returns the serialized sender certificate for (uuid, identity key). */
export function issueCert(t: Trust, uuid: string, identityKeyHex: string, ttlMs = 24 * 3600_000, now = Date.now()): Buf {
  const cert = issueSenderCert(t, uuid, PublicKey.deserialize(Buffer.from(identityKeyHex, 'hex')), now + ttlMs);
  return Buffer.from(cert.serialize());
}
