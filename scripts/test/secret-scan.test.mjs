// E4: the pre-commit hook blocks a staged fake private key, other secret shapes, forbidden folders and big files; clean files commit.
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const ROOT = path.join(path.dirname(fileURLToPath(import.meta.url)), '..', '..');
const SCAN = path.join(ROOT, 'scripts', 'secret-scan.mjs');
const git = (cwd, ...a) => spawnSync('git', ['-c', 'user.name=t', '-c', 'user.email=t@example.invalid', '-c', 'commit.gpgsign=false', ...a], { cwd, encoding: 'utf8' });

function tempRepo() {
  const d = fs.mkdtempSync(path.join(os.tmpdir(), 'chat-scan-'));
  git(d, 'init', '-q');
  const hooks = path.join(d, '.git', 'hooks');
  fs.mkdirSync(hooks, { recursive: true });
  fs.writeFileSync(path.join(hooks, 'pre-commit'), `#!/bin/sh\nexec node "${SCAN.replace(/\\/g, '/')}"\n`, { mode: 0o755 });
  return d;
}
const fakePem = ['-----BEGIN ', 'RSA PRIVATE KEY', '-----\nMIIBOgIBAAJBAKj34GkxFhD90vcNLYLInFEX6Ppy1tPf9Cnzj4p4WGeKLs1Pt8Qu\n-----END ', 'RSA PRIVATE KEY', '-----\n'].join('');

test('a commit with a fake PEM private key is blocked; a clean file commits', () => {
  const d = tempRepo();
  try {
    fs.writeFileSync(path.join(d, 'leak.txt'), fakePem);
    git(d, 'add', 'leak.txt');
    const bad = git(d, 'commit', '-m', 'leak');
    assert.notEqual(bad.status, 0, 'commit must be blocked');
    assert.match(bad.stderr + bad.stdout, /SECRET SCAN FAILED/);
    assert.match(bad.stderr + bad.stdout, /pem private key/);
    git(d, 'reset', '-q');
    fs.rmSync(path.join(d, 'leak.txt'));
    fs.writeFileSync(path.join(d, 'ok.txt'), 'hello\n');
    git(d, 'add', 'ok.txt');
    const good = git(d, 'commit', '-m', 'clean');
    assert.equal(good.status, 0, good.stderr);
  } finally { fs.rmSync(d, { recursive: true, force: true }); }
});

test('other shapes are detected: live/test payment keys, cloud key ids, tokens, a base64 secret assignment, .profiles files, files over 1 MB', () => {
  const d = tempRepo();
  try {
    const cases = {
      'stripe.txt': 'k = ' + 'sk_' + 'live_' + 'abcdefghijklmnop1234',
      'stripe2.txt': 'k = ' + 'sk_' + 'test_' + 'abcdefghijklmnop1234',
      'aws.txt': 'AKIA' + 'ABCDEFGHIJKLMNOP',
      'gh.txt': 'gh' + 'p_' + 'a'.repeat(30),
      'slack.txt': 'xox' + 'b-' + '1234567890-abcdef',
      'twilio.txt': 'AC' + '0123456789abcdef0123456789abcdef',
      'b64.txt': 'const apiSecret = "' + 'A'.repeat(43) + '";',
    };
    for (const [f, c] of Object.entries(cases)) {
      fs.writeFileSync(path.join(d, f), c);
      const r = spawnSync(process.execPath, [SCAN, '--files', path.join(d, f)], { cwd: d, encoding: 'utf8' });
      assert.equal(r.status, 1, f);
    }
    fs.mkdirSync(path.join(d, '.profiles'));
    fs.writeFileSync(path.join(d, '.profiles', 'x.txt'), 'harmless');
    assert.equal(spawnSync(process.execPath, [SCAN, '--files', '.profiles/x.txt'], { cwd: d, encoding: 'utf8' }).status, 1);
    fs.writeFileSync(path.join(d, 'big.bin'), Buffer.alloc(1024 * 1024 + 1));
    assert.equal(spawnSync(process.execPath, [SCAN, '--files', 'big.bin'], { cwd: d, encoding: 'utf8' }).status, 1);
    fs.writeFileSync(path.join(d, 'fine.txt'), 'const token = "short";\nkey: value\n');
    assert.equal(spawnSync(process.execPath, [SCAN, '--files', 'fine.txt'], { cwd: d, encoding: 'utf8' }).status, 0);
  } finally { fs.rmSync(d, { recursive: true, force: true }); }
});

test('the real repository hook file exists, is a shell script and calls the scanner; core.hooksPath is set locally', () => {
  const hook = fs.readFileSync(path.join(ROOT, 'scripts', 'hooks', 'pre-commit'), 'utf8');
  assert.match(hook, /^#!\/bin\/sh/);
  assert.match(hook, /secret-scan\.mjs/);
  const cfg = spawnSync('git', ['config', '--local', 'core.hooksPath'], { cwd: ROOT, encoding: 'utf8' });
  assert.equal(cfg.stdout.trim(), 'scripts/hooks');
});
