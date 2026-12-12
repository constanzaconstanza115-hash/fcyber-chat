// Signs distrib/public/version.json with a HYBRID signature: Ed25519 AND ML-DSA-65 (FIPS 204).
// The app (UpdateCheck + core/crypto ManifestVerify) fetches version.json and version.json.sig and
// only trusts the update info if BOTH verify against the public keys pinned in the app, so a
// future quantum attacker who breaks TLS or Ed25519 still cannot push a fake update.
//
//   node scripts/manifest-sign.mjs keygen   -> creates release-signing/manifest-keys.json (PRIVATE, gitignored)
//                                              and prints the two public keys to pin in the app
//   node scripts/manifest-sign.mjs sign     -> writes distrib/public/version.json.sig
//   node scripts/manifest-sign.mjs vector   -> writes spec/vectors/manifest_cross.json (test vector for Kotlin)
//
// Standard algorithms only, no new cryptography. Context string for ML-DSA: chat-v1/update-manifest.
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { ml_dsa65 } from '@noble/post-quantum/ml-dsa.js';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const KEYS = path.join(ROOT, 'release-signing', 'manifest-keys.json');
const MANIFEST = path.join(ROOT, 'distrib', 'public', 'version.json');
const SIG = path.join(ROOT, 'distrib', 'public', 'version.json.sig');
const CTX = new TextEncoder().encode('chat-v1/update-manifest');
const b64 = (u8) => Buffer.from(u8).toString('base64');

function rawEdPub(spkiDer) { return spkiDer.subarray(spkiDer.length - 32); }

function signBytes(keys, msg) {
  const edPriv = crypto.createPrivateKey({ key: Buffer.from(keys.ed_pkcs8, 'base64'), format: 'der', type: 'pkcs8' });
  const ed = crypto.sign(null, msg, edPriv);
  const pq = ml_dsa65.sign(msg, Buffer.from(keys.pq_secret, 'base64'), { context: CTX });
  return { ed: b64(ed), pq: b64(pq) };
}

const cmd = process.argv[2];
if (cmd === 'keygen') {
  if (fs.existsSync(KEYS)) { console.error('keys already exist at ' + KEYS + ' - refusing to overwrite (a new key means a new app release).'); process.exit(1); }
  const { publicKey, privateKey } = crypto.generateKeyPairSync('ed25519');
  const edPub = rawEdPub(publicKey.export({ format: 'der', type: 'spki' }));
  const pq = ml_dsa65.keygen(crypto.randomBytes(32));
  fs.mkdirSync(path.dirname(KEYS), { recursive: true });
  fs.writeFileSync(KEYS, JSON.stringify({
    ed_pkcs8: privateKey.export({ format: 'der', type: 'pkcs8' }).toString('base64'),
    ed_public: b64(edPub), pq_secret: b64(pq.secretKey), pq_public: b64(pq.publicKey),
  }, null, 2), { mode: 0o600 });
  console.log('ED25519_PUBLIC_B64=' + b64(edPub));
  console.log('MLDSA65_PUBLIC_B64=' + b64(pq.publicKey));
  console.log('PRIVATE keys saved to ' + KEYS + ' - BACK THIS FILE UP (offline). Never commit it.');
} else if (cmd === 'sign') {
  const keys = JSON.parse(fs.readFileSync(KEYS, 'utf8'));
  const msg = fs.readFileSync(MANIFEST);
  const sig = signBytes(keys, msg);
  fs.writeFileSync(SIG, JSON.stringify(sig));
  console.log('signed ' + MANIFEST + ' (' + msg.length + ' bytes) -> ' + SIG);
} else if (cmd === 'vector') {
  // throwaway keys: the release key never signs test data
  const t = crypto.generateKeyPairSync('ed25519');
  const tq = ml_dsa65.keygen(crypto.randomBytes(32));
  const keys = {
    ed_pkcs8: t.privateKey.export({ format: 'der', type: 'pkcs8' }).toString('base64'),
    ed_public: b64(rawEdPub(t.publicKey.export({ format: 'der', type: 'spki' }))),
    pq_secret: b64(tq.secretKey), pq_public: b64(tq.publicKey),
  };
  const msg = Buffer.from('{"versionCode": 1, "versionName": "test", "url": "https://example.invalid/a.apk"}', 'utf8');
  const good = signBytes(keys, msg);
  const bad = JSON.parse(JSON.stringify(good)); bad.pq = b64(Buffer.alloc(3309));
  fs.writeFileSync(path.join(ROOT, 'spec', 'vectors', 'manifest_cross.json'), JSON.stringify({
    note: 'Update-manifest hybrid signature (Ed25519 + ML-DSA-65, context chat-v1/update-manifest) made by scripts/manifest-sign.mjs with a THROWAWAY key.',
    ed_public: keys.ed_public, pq_public: keys.pq_public, message_utf8: msg.toString('utf8'), sig: good, sig_bad_pq: bad,
  }, null, 1));
  console.log('vector written');
} else { console.error('usage: manifest-sign.mjs keygen|sign|vector'); process.exit(2); }
