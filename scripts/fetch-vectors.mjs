// Re-downloads the NIST ACVP-Server vectors used by the KAT tests (owner-approved public test data) into
// spike/vectors and checks their SHA-256 against MANIFEST.txt. Network: raw.githubusercontent.com only.
// Not run by `npm test`. Usage: node scripts/fetch-vectors.mjs
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';

const root = path.join(path.dirname(fileURLToPath(import.meta.url)), '..');
const dir = path.join(root, 'spike', 'vectors');
const COMMIT = '975de31eb83d87039ec88934fdc47d8c312b892d';
const names = ['ML-DSA-keyGen-FIPS204', 'ML-DSA-sigGen-FIPS204', 'ML-DSA-sigVer-FIPS204', 'ML-KEM-keyGen-FIPS203', 'ML-KEM-encapDecap-FIPS203'];
const manifest = fs.readFileSync(path.join(dir, 'MANIFEST.txt'), 'utf8');
let bad = 0;
for (const n of names) {
  const file = `${n}.internalProjection.json`;
  const want = manifest.match(new RegExp('([0-9a-f]{64})\s+' + file.replace(/\./g, '\.')))?.[1];
  const url = `https://raw.githubusercontent.com/usnistgov/ACVP-Server/${COMMIT}/gen-val/json-files/${n}/internalProjection.json`;
  const res = await fetch(url);
  if (!res.ok) { console.error('download failed', n, res.status); bad++; continue; }
  const buf = Buffer.from(await res.arrayBuffer());
  const got = crypto.createHash('sha256').update(buf).digest('hex');
  if (got !== want) { console.error('SHA-256 MISMATCH', file); bad++; continue; }
  fs.writeFileSync(path.join(dir, file), buf);
  console.log('ok', file);
}
process.exit(bad ? 1 : 0);
