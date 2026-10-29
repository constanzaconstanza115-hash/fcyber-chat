// P1.1 / P1.20: one command for everything.  `npm ci && npm test`
//   typecheck, all Node tests (packages + scripts), Python relay tests, static checks, secret scan, pin check, advisory check, demo selftest.
//   node scripts/test-all.mjs [--only name1,name2] [--skip-network]
// Exit 0 only if every step passed. Advisory check exit 3 (offline) is reported as a WARNING and does not fail the run.
import { spawnSync } from 'node:child_process';
import path from 'node:path';
import { ROOT, tscPath } from './lib.mjs';

const args = process.argv.slice(2);
const only = args.includes('--only') ? new Set(args[args.indexOf('--only') + 1].split(',')) : null;
const skipNetwork = args.includes('--skip-network');
const node = process.execPath;

const steps = [
  { name: 'typecheck', cmd: node, args: [tscPath(), '--noEmit', '-p', 'tsconfig.json'] },
  { name: 'node-tests', cmd: node, args: ['--test', 'packages/**/test/*.test.ts', 'scripts/test/*.test.mjs'], counts: 'node' },
  { name: 'relay-tests', cmd: 'python', args: ['-I', '-m', 'unittest', 'discover', '-s', 'relay/tests'], env: { PYTHONDONTWRITEBYTECODE: '1' }, counts: 'python' },
  { name: 'static-checks', cmd: node, args: ['scripts/static-checks.mjs'] },
  { name: 'secret-scan', cmd: node, args: ['scripts/secret-scan.mjs', '--all'] },
  { name: 'pin-check', cmd: node, args: ['scripts/check-pins.mjs'] },
  { name: 'demo-selftest', cmd: node, args: ['scripts/demo.mjs', '--selftest'] },
  { name: 'advisory-check', cmd: node, args: ['scripts/advisory-check.mjs'], network: true, warnCodes: [3] },
];

const results = [];
let totalTests = 0, totalPass = 0, totalFail = 0, totalSkip = 0;
for (const s of steps) {
  if (only && !only.has(s.name)) continue;
  if (skipNetwork && s.network) { results.push({ name: s.name, status: 'SKIPPED', note: '--skip-network' }); continue; }
  const t0 = Date.now();
  const r = spawnSync(s.cmd, s.args, { cwd: ROOT, encoding: 'utf8', maxBuffer: 256e6, env: { ...process.env, ...(s.env ?? {}) } });
  const out = (r.stdout ?? '') + (r.stderr ?? '');
  let note = '';
  if (s.counts === 'node') {
    const g = (k) => Number(out.match(new RegExp(`ℹ ${k} (\\d+)`))?.[1] ?? 0);
    const [t, p, f, k] = [g('tests'), g('pass'), g('fail'), g('skipped')];
    totalTests += t; totalPass += p; totalFail += f; totalSkip += k;
    note = `tests ${t}, pass ${p}, fail ${f}, skipped ${k}`;
  } else if (s.counts === 'python') {
    const n = Number(out.match(/Ran (\d+) tests?/)?.[1] ?? 0);
    totalTests += n; if (r.status === 0) totalPass += n; else totalFail += 1;
    note = `ran ${n}`;
  }
  const ok = r.status === 0;
  const warn = !ok && (s.warnCodes ?? []).includes(r.status);
  results.push({ name: s.name, status: ok ? 'PASS' : warn ? 'WARN' : 'FAIL', note, secs: ((Date.now() - t0) / 1000).toFixed(1), out: ok || warn ? '' : out });
  console.log(`${ok ? 'PASS' : warn ? 'WARN' : 'FAIL'}  ${s.name.padEnd(15)} ${note} (${((Date.now() - t0) / 1000).toFixed(1)} s)`);
  if (!ok) {
    const keyLines = out.split('\n').filter((l) => /✖|FAIL|failed|error|Error|expected|actual/.test(l)).slice(0, 40);
    console.log((keyLines.length ? keyLines : out.split('\n').slice(-25)).join('\n') + (r.error ? '\nspawn error: ' + r.error.code : '') + `\n(exit status ${r.status}, signal ${r.signal})`);
  }
}
const failed = results.filter((r) => r.status === 'FAIL');
console.log('\n' + '-'.repeat(70));
console.log(`steps: ${results.length}, failed: ${failed.length}, warnings: ${results.filter((r) => r.status === 'WARN').length}`);
console.log(`tests: ${totalTests}, pass ${totalPass}, fail ${totalFail}, skipped ${totalSkip}`);
console.log(`node ${process.version}, ${new Date().toISOString()}`);
console.log(failed.length ? 'RESULT: FAIL' : 'RESULT: ALL GREEN');
process.exit(failed.length ? 1 : 0);
