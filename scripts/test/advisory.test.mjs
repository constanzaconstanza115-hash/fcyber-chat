// M9: a simulated advisory against the pinned libsignal produces an alert (ALERTS file + red banner + exit code 2).
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const SCRIPT = path.join(here, '..', 'advisory-check.mjs');
const FIXTURE = path.join(here, 'fixtures', 'fake-libsignal-advisory.json');
const run = (extra) => spawnSync(process.execPath, [SCRIPT, ...extra], { encoding: 'utf8' });
const tmp = () => fs.mkdtempSync(path.join(os.tmpdir(), 'chat-adv-'));

test('M9 simulated advisory naming @signalapp/libsignal-client 0.106.1 writes the alerts file, prints a red banner and exits 2', () => {
  const d = tmp(); const alerts = path.join(d, 'ALERTS.txt');
  try {
    const r = run(['--fixture', FIXTURE, '--alerts', alerts, '--accepted', path.join(d, 'none.json')]);
    assert.equal(r.status, 2);
    assert.match(r.stderr, /\x1b\[41m/, 'red banner');
    assert.match(r.stderr, /SECURITY ADVISORY/);
    const text = fs.readFileSync(alerts, 'utf8');
    assert.match(text, /@signalapp\/libsignal-client/);
    assert.match(text, /GHSA-fake-0000-0000/);
    assert.match(text, /CRITICAL/);
  } finally { fs.rmSync(d, { recursive: true, force: true }); }
});

test('an advisory the owner accepted (listed with a reason) is reported but does not fail', () => {
  const d = tmp(); const alerts = path.join(d, 'ALERTS.txt'); const acc = path.join(d, 'acc.json');
  try {
    fs.writeFileSync(acc, JSON.stringify({ accepted: [{ id: 'GHSA-fake-0000-0000', package: '@signalapp/libsignal-client', reason: 'test', date: '2026-10-28' }] }));
    const r = run(['--fixture', FIXTURE, '--alerts', alerts, '--accepted', acc]);
    assert.equal(r.status, 0);
    assert.match(r.stdout, /accepted advisory/);
    assert.equal(fs.existsSync(alerts), false, 'no alert file for an accepted advisory');
  } finally { fs.rmSync(d, { recursive: true, force: true }); }
});

test('an empty report is clean (exit 0, no alerts file)', () => {
  const d = tmp(); const f = path.join(d, 'empty.json'); const alerts = path.join(d, 'ALERTS.txt');
  try {
    fs.writeFileSync(f, JSON.stringify({ vulnerabilities: {}, metadata: {} }));
    const r = run(['--fixture', f, '--alerts', alerts]);
    assert.equal(r.status, 0);
    assert.equal(fs.existsSync(alerts), false);
  } finally { fs.rmSync(d, { recursive: true, force: true }); }
});

test('the real npm audit of this repository is clean or fully accepted (skipped quietly when the registry is unreachable)', () => {
  const r = run(['--alerts', path.join(tmp(), 'ALERTS.txt')]);
  if (r.status === 3) { console.log('# npm audit could not run (offline): not verified'); return; }
  assert.equal(r.status, 0, r.stderr);
});
