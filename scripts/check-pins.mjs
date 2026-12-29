// E1/E2: dependency pinning checks. Exit 0 = ok, 1 = problem.
//   node scripts/check-pins.mjs [--root DIR] [--pins FILE] [--snapshot FILE] [--update-snapshot] [--skip-ls]
// Checks: (1) installed libsignal version equals docs/PINS.md; (2) SHA-256 of the native prebuild for this platform equals PINS.md;
// (3) every dependency in every package.json is an exact version (no ^ ~ * ranges, tags or URLs); (4) relay/requirements.txt uses ==;
// (5) the full installed dependency tree (name -> versions) equals docs/deps-snapshot.json, so a new transitive dependency is noticed.
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { npm } from './lib.mjs';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const args = process.argv.slice(2);
const opt = (n, d) => { const i = args.indexOf('--' + n); return i >= 0 ? args[i + 1] : d; };
const ROOT = path.resolve(opt('root', path.join(here, '..')));
const PINS = opt('pins', path.join(ROOT, 'docs', 'PINS.md'));
const SNAP = opt('snapshot', path.join(ROOT, 'docs', 'deps-snapshot.json'));
const problems = [];
const fail = (m) => problems.push(m);

// ---- (1) + (2) libsignal version and prebuild hash ----
const pins = fs.readFileSync(PINS, 'utf8');
const wantVer = pins.match(/\|\s*@signalapp\/libsignal-client\s*\|\s*([0-9][^\s|]*)\s*\|/)?.[1];
if (!wantVer) fail('PINS.md has no libsignal version row');
const libDir = path.join(ROOT, 'node_modules', '@signalapp', 'libsignal-client');
let haveVer = null;
try { haveVer = JSON.parse(fs.readFileSync(path.join(libDir, 'package.json'), 'utf8')).version; } catch { fail('libsignal is not installed (run npm ci)'); }
if (wantVer && haveVer && wantVer !== haveVer) fail(`libsignal installed ${haveVer} but PINS.md says ${wantVer}`);

const plat = `${process.platform}-${process.arch}`;
const rowRe = new RegExp('\\|\\s*' + plat.replace('-', '\\-') + '[^|]*\\|\\s*([0-9a-f]{64})\\s*\\|', 'i');
const wantHash = pins.match(rowRe)?.[1]?.toLowerCase();
// libsignal 0.108.2+ ships each platform's native binary in its own package
// (@signalapp/libsignal-client-win32, -linux, -darwin); older versions had it under prebuilds/ here.
const nativeDir = [
  path.join(libDir, 'prebuilds', plat),
  path.join(ROOT, 'node_modules', '@signalapp', `libsignal-client-${process.platform}`, 'prebuilds', plat),
].find((d) => fs.existsSync(d)) ?? path.join(libDir, 'prebuilds', plat);
if (haveVer) {
  if (!fs.existsSync(nativeDir)) fail('no native prebuild folder for ' + plat);
  else if (!wantHash) console.log(`note: PINS.md has no SHA-256 for ${plat}; native binary hash not checked on this platform`);
  else {
    const f = fs.readdirSync(nativeDir).find((x) => x.endsWith('.node'));
    const got = f ? crypto.createHash('sha256').update(fs.readFileSync(path.join(nativeDir, f))).digest('hex') : null;
    if (got !== wantHash) fail(`native prebuild SHA-256 mismatch for ${plat}`);
  }
}

// ---- (3) exact versions everywhere ----
const SKIP = new Set(['node_modules', '.git', '.profiles', '.toolchain']);
function* pkgFiles(dir) {
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    if (SKIP.has(e.name)) continue;
    const p = path.join(dir, e.name);
    if (e.isDirectory()) yield* pkgFiles(p);
    else if (e.name === 'package.json') yield p;
  }
}
const EXACT = /^\d+\.\d+\.\d+(-[0-9A-Za-z.-]+)?(\+[0-9A-Za-z.-]+)?$/;
for (const f of pkgFiles(ROOT)) {
  const j = JSON.parse(fs.readFileSync(f, 'utf8'));
  for (const sec of ['dependencies', 'devDependencies', 'optionalDependencies', 'peerDependencies', 'overrides']) {
    const walk = (obj, trail) => {
      for (const [name, v] of Object.entries(obj ?? {})) {
        if (v && typeof v === 'object') { walk(v, trail + name + '>'); continue; }
        if (!EXACT.test(String(v))) fail(`${path.relative(ROOT, f)} ${sec} ${trail}${name}: "${v}" is not an exact version`);
      }
    };
    walk(j[sec], '');
  }
}

// ---- (4) python requirements ----
const req = path.join(ROOT, 'relay', 'requirements.txt');
if (fs.existsSync(req)) {
  for (const line of fs.readFileSync(req, 'utf8').split(/\r?\n/).map((l) => l.trim()).filter((l) => l && !l.startsWith('#'))) {
    if (!/^[A-Za-z0-9_.-]+==\d+(\.\d+)*$/.test(line)) fail('relay/requirements.txt: "' + line + '" is not pinned with ==');
  }
} else fail('relay/requirements.txt missing');

// ---- (5) dependency tree snapshot ----
function tree() {
  const r = npm(['ls', '--all', '--json'], { cwd: ROOT });
  if (!r.stdout) throw new Error('npm ls failed');
  const out = r.stdout;
  const flat = {};
  const walk = (deps) => {
    for (const [name, d] of Object.entries(deps ?? {})) {
      if (d.version && !String(d.resolved ?? '').startsWith('file:') && !name.startsWith('@chat/')) (flat[name] ??= new Set()).add(d.version);
      walk(d.dependencies);
    }
  };
  walk(JSON.parse(out).dependencies);
  return Object.fromEntries(Object.keys(flat).sort().map((k) => [k, [...flat[k]].sort()]));
}
if (!args.includes('--skip-ls')) {
  let now;
  try { now = tree(); } catch { fail('could not read the dependency tree (npm ls failed)'); }
  if (now) {
    if (args.includes('--update-snapshot')) { fs.writeFileSync(SNAP, JSON.stringify(now, null, 2) + '\n'); console.log('snapshot written'); }
    else if (!fs.existsSync(SNAP)) fail('docs/deps-snapshot.json missing (run with --update-snapshot after review)');
    else {
      const was = JSON.parse(fs.readFileSync(SNAP, 'utf8'));
      for (const k of new Set([...Object.keys(was), ...Object.keys(now)])) {
        if (JSON.stringify(was[k]) !== JSON.stringify(now[k])) fail(`dependency tree changed: ${k} snapshot=${JSON.stringify(was[k] ?? null)} installed=${JSON.stringify(now[k] ?? null)}`);
      }
    }
  }
}

if (problems.length) { for (const p of problems) console.error('PIN CHECK FAILED: ' + p); process.exit(1); }
console.log(`pin check ok (libsignal ${haveVer}, ${plat})`);
