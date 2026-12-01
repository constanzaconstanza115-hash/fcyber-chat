// E5 / rules 1,4,5: static checks over our own source. Exported for tests; runs as a CLI too (exit 1 on findings).
//  1. no console.log / print of variables named *key*, *secret*, *plaintext*, *text*, *token*, *alias*, *uuid*, *mid* unless the line says `log-ok`
//  2. libsignal is imported only inside packages/protocol/src (tests may import it)
//  3. packages use Node crypto only for randomness and hashes (no createCipher*/createSign/sign/encrypt calls)
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.join(path.dirname(fileURLToPath(import.meta.url)), '..');
const SENSITIVE = /\b\w*(key|secret|plaintext|text|token|alias|uuid|mid|password|passphrase|seed)\w*\b/i;

function listFiles(dir, exts) {
  const out = [];
  if (!fs.existsSync(dir)) return out;
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    if (e.name === 'node_modules' || e.name === '__pycache__') continue;
    const p = path.join(dir, e.name);
    if (e.isDirectory()) out.push(...listFiles(p, exts));
    else if (exts.some((x) => e.name.endsWith(x))) out.push(p);
  }
  return out;
}

export function scan(root = ROOT) {
  const findings = [];
  const rel = (f) => path.relative(root, f).replace(/\\/g, '/');
  const srcDirs = [path.join(root, 'packages', 'protocol', 'src'), path.join(root, 'packages', 'client', 'src'), path.join(root, 'packages', 'tools', 'src'), path.join(root, 'packages', 'server', 'src')];
  for (const f of srcDirs.flatMap((d) => listFiles(d, ['.ts']))) {
    const lines = fs.readFileSync(f, 'utf8').split(/\r?\n/);
    lines.forEach((l, i) => {
      if (/log-ok/.test(l)) return;
      const m = l.match(/console\.(?:log|info|warn|error|debug)\((.*)\)/);
      if (m && SENSITIVE.test(m[1])) findings.push(`${rel(f)}:${i + 1}: logs a sensitive-looking value (add // log-ok only if reviewed)`);
    });
  }
  for (const f of listFiles(path.join(root, 'relay'), ['.py']).filter((x) => !x.includes(`${path.sep}tests${path.sep}`))) {
    fs.readFileSync(f, 'utf8').split(/\r?\n/).forEach((l, i) => {
      if (/log-ok/.test(l)) return;
      if (/\bprint\(/.test(l)) findings.push(`${rel(f)}:${i + 1}: print( in relay code`);
    });
  }
  // libsignal import confinement
  for (const f of listFiles(path.join(root, 'packages'), ['.ts', '.mjs', '.js'])) {
    const r = rel(f);
    if (r.startsWith('packages/protocol/src/') || /\/test\//.test(r)) continue;
    if (/@signalapp\/libsignal-client/.test(fs.readFileSync(f, 'utf8'))) findings.push(`${r}: imports libsignal outside packages/protocol/src`);
  }
  // hand-written crypto guard
  // Sole exception: packages/server/src/mldsa.ts verifies ML-DSA-65 via Node's OpenSSL, because
  // libsignal has no ML-DSA (audit step 6, 2026-12-01). Verify only; reviewed; keep it one file.
  const RULE5_ALLOWED = new Set(['packages/server/src/mldsa.ts']);
  for (const f of srcDirs.flatMap((d) => listFiles(d, ['.ts']))) {
    if (RULE5_ALLOWED.has(rel(f))) continue;
    const s = fs.readFileSync(f, 'utf8');
    for (const re of [/createCipher/, /createDecipher/, /createSign\b/, /createVerify\b/, /crypto\.(?:publicEncrypt|privateDecrypt|sign|verify|generateKeyPair|createECDH|createDiffieHellman)\b/]) {
      if (re.test(s)) findings.push(`${rel(f)}: uses Node crypto primitive ${re} (rule 5: only randomness and hashes)`);
    }
  }
  return findings;
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const f = scan();
  if (f.length) { for (const x of f) console.error('STATIC CHECK FAILED: ' + x); process.exit(1); }
  console.log('static checks ok');
}
