// E4: secret scanning. Staged files by default (used by the pre-commit hook); --all scans every tracked file; --files a b scans named files.
// Exit 0 = clean, 1 = something suspicious (commit blocked).
import fs from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';

const args = process.argv.slice(2);
const cwd = process.cwd();
const git = (a) => spawnSync('git', a, { cwd, encoding: 'utf8', maxBuffer: 64e6 });

let files;
if (args.includes('--files')) files = args.slice(args.indexOf('--files') + 1);
else if (args.includes('--all')) files = git(['ls-files']).stdout.split('\n').filter(Boolean);
else files = git(['diff', '--cached', '--name-only', '--diff-filter=ACMR']).stdout.split('\n').filter(Boolean);

const top = git(['rev-parse', '--show-toplevel']).stdout.trim() || cwd;
const word = (s) => s; // keeps the pattern text out of this file's own scan
const PATTERNS = [
  ['pem private key', new RegExp('-----BEGIN ' + '[A-Z ]*PRIVATE KEY' + '-----')],
  ['stripe live key', new RegExp(word('sk_') + 'live_[0-9A-Za-z]{8,}')],
  ['stripe test key', new RegExp(word('sk_') + 'test_[0-9A-Za-z]{8,}')],
  ['aws access key id', /AKIA[0-9A-Z]{16}/],
  ['github token', new RegExp('gh' + 'p_[A-Za-z0-9]{20,}')],
  ['slack token', new RegExp('xox' + '[bp]-[A-Za-z0-9-]{10,}')],
  ['twilio account sid', /\bAC[0-9a-f]{32}\b/],
  ['base64 secret next to a secret-like name', /\w*(?:key|secret|private|token)\w*["']?\s*[:=]\s*["'][A-Za-z0-9+/_-]{43,44}={0,2}["']/i],
];
const MAX = 1024 * 1024;
const problems = [];
for (const f of files) {
  const norm = f.replace(/\\/g, '/');
  if (/^(\.profiles|\.toolchain)\//.test(norm)) { problems.push(`${norm}: files under .profiles/ or .toolchain/ must never be committed`); continue; }
  if (/(^|\/)node_modules\//.test(norm) || /\.heapsnapshot$/.test(norm)) { problems.push(`${norm}: not allowed in the repository`); continue; }
  const p = path.isAbsolute(f) ? f : path.join(args.includes('--files') ? cwd : top, f);
  let st;
  try { st = fs.statSync(p); } catch { continue; }
  if (!st.isFile()) continue;
  if (st.size > MAX) { problems.push(`${norm}: file larger than 1 MB`); continue; }
  if (/(^|\/)package-lock\.json$/.test(norm)) continue; // integrity hashes only
  const text = fs.readFileSync(p).toString('latin1');
  for (const [name, re] of PATTERNS) if (re.test(text)) problems.push(`${norm}: looks like ${name}`);
}
if (problems.length) {
  console.error('SECRET SCAN FAILED:');
  for (const p of problems) console.error('  ' + p);
  process.exit(1);
}
console.log(`secret scan ok (${files.length} files)`);
