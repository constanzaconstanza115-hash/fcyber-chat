// E1/E2: pin check fails when PINS.md differs by one character, when a range is used, when a transitive dependency appears.
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const ROOT = path.join(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const SCRIPT = path.join(ROOT, 'scripts', 'check-pins.mjs');
const run = (extra) => spawnSync(process.execPath, [SCRIPT, ...extra], { encoding: 'utf8' });
const tmp = () => fs.mkdtempSync(path.join(os.tmpdir(), 'chat-pins-'));

test('the repository passes its own pin check', () => {
  const r = run([]);
  assert.equal(r.status, 0, r.stderr);
  assert.match(r.stdout, /pin check ok/);
});

test('E1: changing one character of the recorded prebuild hash in a temp copy of PINS.md makes the check fail', () => {
  const d = tmp(); const pins = path.join(d, 'PINS.md');
  try {
    const src = fs.readFileSync(path.join(ROOT, 'docs', 'PINS.md'), 'utf8');
    const plat = `${process.platform}-${process.arch}`;
    const m = src.match(new RegExp('(\\|\\s*' + plat + '[^|]*\\|\\s*)([0-9a-f])([0-9a-f]{63})(\\s*\\|)'));
    if (!m) { console.log('# no hash recorded for ' + plat + ': hash part skipped'); return; }
    const flipped = src.replace(m[0], m[1] + (m[2] === 'a' ? 'b' : 'a') + m[3] + m[4]);
    fs.writeFileSync(pins, flipped);
    const r = run(['--pins', pins, '--skip-ls']);
    assert.equal(r.status, 1);
    assert.match(r.stderr, /SHA-256 mismatch/);
  } finally { fs.rmSync(d, { recursive: true, force: true }); }
});

test('E1: a different recorded libsignal version makes the check fail', () => {
  const d = tmp(); const pins = path.join(d, 'PINS.md');
  try {
    fs.writeFileSync(pins, fs.readFileSync(path.join(ROOT, 'docs', 'PINS.md'), 'utf8').replace(/(\|\s*@signalapp\/libsignal-client\s*\|\s*)0\.106\.1/, '$10.106.2'));
    const r = run(['--pins', pins, '--skip-ls']);
    assert.equal(r.status, 1);
    assert.match(r.stderr, /PINS\.md says 0\.106\.2/);
  } finally { fs.rmSync(d, { recursive: true, force: true }); }
});

test('E1: a ^ range, a ~ range, * and a tag in a package.json are rejected; unpinned python requirements too', () => {
  const d = tmp();
  try {
    fs.mkdirSync(path.join(d, 'docs')); fs.mkdirSync(path.join(d, 'relay')); fs.mkdirSync(path.join(d, 'packages', 'x'), { recursive: true });
    fs.copyFileSync(path.join(ROOT, 'docs', 'PINS.md'), path.join(d, 'docs', 'PINS.md'));
    fs.writeFileSync(path.join(d, 'relay', 'requirements.txt'), 'websockets>=15\n');
    fs.writeFileSync(path.join(d, 'package.json'), JSON.stringify({ dependencies: { a: '^1.2.3', b: '~1.2.3', c: '*', d: 'latest', e: '1.2.3', f: '>=1.0.0' } }));
    const r = run(['--root', d, '--pins', path.join(d, 'docs', 'PINS.md'), '--skip-ls']);
    assert.equal(r.status, 1);
    for (const n of ['a', 'b', 'c', 'd', 'f']) assert.match(r.stderr, new RegExp(`dependencies ${n}:`));
    assert.doesNotMatch(r.stderr, /dependencies e:/);
    assert.match(r.stderr, /websockets>=15/);
  } finally { fs.rmSync(d, { recursive: true, force: true }); }
});

test('E2: a fake entry added to a temp copy of the dependency snapshot is reported as a mismatch', () => {
  const d = tmp(); const snap = path.join(d, 'snap.json');
  try {
    const s = JSON.parse(fs.readFileSync(path.join(ROOT, 'docs', 'deps-snapshot.json'), 'utf8'));
    s['evil-new-dependency'] = ['1.0.0'];
    fs.writeFileSync(snap, JSON.stringify(s));
    const r = run(['--snapshot', snap]);
    assert.equal(r.status, 1);
    assert.match(r.stderr, /dependency tree changed: evil-new-dependency/);
    const s2 = JSON.parse(fs.readFileSync(path.join(ROOT, 'docs', 'deps-snapshot.json'), 'utf8'));
    s2['ws'] = ['8.22.1'];
    fs.writeFileSync(snap, JSON.stringify(s2));
    assert.equal(run(['--snapshot', snap]).status, 1, 'a changed version is also reported');
  } finally { fs.rmSync(d, { recursive: true, force: true }); }
});
