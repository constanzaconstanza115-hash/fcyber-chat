// Ported from relay/tests/test_no_logs.py: the server keeps no logs, prints nothing, reads no
// peer address, creates no files, and the test-only dump flag is refused without CHAT_TEST_MODE.
import test from 'node:test';
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import fsp from 'node:fs/promises';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { b64uOf, connect, recvJson, rpc, authenticate, makeIdentity } from './kit.ts';

/** `process.env` with CHAT_TEST_MODE removed, same intent as test_no_logs.py's `env()` helper. */
function testEnv(extra: Record<string, string>): NodeJS.ProcessEnv {
  const e = { ...process.env };
  delete e.CHAT_TEST_MODE;
  return { ...e, ...extra };
}

const HERE = path.dirname(fileURLToPath(import.meta.url));
const SERVER_DIR = path.resolve(HERE, '..');
const MAIN_TS = path.join(SERVER_DIR, 'src', 'main.ts');

function freePort(): Promise<number> {
  return new Promise((resolve, reject) => {
    const srv = net.createServer();
    srv.listen(0, '127.0.0.1', () => {
      const addr = srv.address();
      const port = typeof addr === 'object' && addr ? addr.port : 0;
      srv.close(() => resolve(port));
    });
    srv.on('error', reject);
  });
}

function listing(dir: string): Set<string> {
  const out = new Set<string>();
  const walk = (d: string) => {
    for (const name of fs.readdirSync(d)) {
      if (name === 'node_modules') continue;
      const full = path.join(d, name);
      const st = fs.statSync(full);
      out.add(path.relative(dir, full).replaceAll('\\', '/') + ':' + (st.isFile() ? st.size : -1));
      if (st.isDirectory()) walk(full);
    }
  };
  walk(dir);
  return out;
}

function waitReady(port: number, timeoutMs = 15_000): Promise<void> {
  const deadline = Date.now() + timeoutMs;
  return new Promise((resolve, reject) => {
    const attempt = () => {
      const sock = net.createConnection({ host: '127.0.0.1', port, timeout: 300 });
      sock.once('connect', () => { sock.end(); resolve(); });
      sock.once('error', () => {
        sock.destroy();
        if (Date.now() > deadline) reject(new Error('server did not start'));
        else setTimeout(attempt, 100);
      });
    };
    attempt();
  });
}

async function traffic(port: number, n = 50): Promise<void> {
  const owner = makeIdentity();
  const rx = await connect(port); // connect() drains the unsolicited challenge for us, same as every real client
  const tx = await connect(port);

  await authenticate(rx, owner);
  await rpc(rx, { t: 'listen' });

  await rpc(tx, { t: 'put_bundle', bundle: b64uOf(Buffer.from('nope -- tx never authed, expect error')) }); // auth_required, fine -- exercises an error path too

  for (let i = 0; i < n; i++) {
    await new Promise((r) => setTimeout(r, 60)); // stay under the server's 20 msg/s rate limit
    const mid = Buffer.alloc(16);
    mid.writeUInt32BE(i, 12);
    await rpc(tx, { t: 'send', to: b64uOf(owner.inboxId), mid: b64uOf(mid), body: b64uOf(Buffer.from(`blob${i}`)) });
    const d = await recvJson(rx);
    await rpc(rx, { t: 'ack', mid: d.mid });
  }
  const binaryReply = recvJson(tx);
  tx.send(Buffer.from([0xff, 0xfe])); // a true binary frame -- error paths must be silent too
  await binaryReply;
  await rpc(tx, undefined, '{not json');
  rx.close();
  tx.close();
}

test('50 sends leave no output and no files', async () => {
  const before = listing(SERVER_DIR);
  const port = await freePort();
  const tmp = await fsp.mkdtemp(path.join(os.tmpdir(), 'chat-server-no-logs-'));
  const proc = spawn(process.execPath, [MAIN_TS], {
    cwd: tmp,
    env: testEnv({ PORT: String(port) }),
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  let out = Buffer.alloc(0);
  let err = Buffer.alloc(0);
  proc.stdout.on('data', (d) => { out = Buffer.concat([out, d]); });
  proc.stderr.on('data', (d) => { err = Buffer.concat([err, d]); });
  try {
    await waitReady(port);
    await traffic(port, 50);
  } finally {
    proc.kill('SIGTERM');
    await new Promise((r) => proc.once('exit', r));
  }
  assert.equal(out.toString(), '', 'stdout must be empty');
  assert.equal(err.toString(), '', 'stderr must be empty');
  assert.deepEqual(await fsp.readdir(tmp), [], 'no file created in the working directory');
  await fsp.rm(tmp, { recursive: true, force: true });
  assert.deepEqual(listing(SERVER_DIR), before, 'no file created or changed in the server source folder');
});

test('the test-only dump flag is refused without CHAT_TEST_MODE', async () => {
  const port = await freePort();
  const tmp = await fsp.mkdtemp(path.join(os.tmpdir(), 'chat-server-no-logs-'));
  const target = path.join(tmp, 'dump.json');
  const proc = spawn(process.execPath, [MAIN_TS, '--dump-state-on-exit', target], {
    env: testEnv({ PORT: String(port) }),
    stdio: ['ignore', 'pipe', 'pipe'],
  });
  let out = Buffer.alloc(0);
  let err = Buffer.alloc(0);
  proc.stdout.on('data', (d) => { out = Buffer.concat([out, d]); });
  proc.stderr.on('data', (d) => { err = Buffer.concat([err, d]); });
  const code = await new Promise<number>((resolve) => proc.once('exit', (c) => resolve(c ?? -1)));
  assert.notEqual(code, 0);
  assert.equal(out.toString() + err.toString(), '');
  assert.equal(fs.existsSync(target), false);
  await fsp.rm(tmp, { recursive: true, force: true });
});

test('static scan of the server source for forbidden patterns', async () => {
  const forbidden = [/remoteAddress/, /\bconsole\.(log|error|warn|info|debug)\(/, /\.getPeerCertificate/, /X-Forwarded/, /\bsyslog\b/];
  for (const file of ['server.ts', 'main.ts', 'auth.ts', 'wire.ts', 'store.ts', 'bridge.ts']) {
    const src = fs.readFileSync(path.join(SERVER_DIR, 'src', file), 'utf8');
    const code = src.split('\n').filter((l) => !l.trim().startsWith('//')).join('\n');
    for (const pat of forbidden) assert.equal(pat.test(code), false, `forbidden pattern ${pat} found in ${file}`);
  }
  const mainSrc = fs.readFileSync(MAIN_TS, 'utf8');
  assert.match(mainSrc, /127\.0\.0\.1/);
  assert.doesNotMatch(mainSrc, /0\.0\.0\.0/);
  assert.match(mainSrc, /if \(dump !== null && !testMode\) process\.exit\(2\)/);

  // A10: bridge.ts is the one process allowed to bind the public port (main.ts never does) -- it
  // must only ever forward to loopback, and must never carry a way to inspect what it forwards.
  const bridgeSrc = fs.readFileSync(path.join(SERVER_DIR, 'src', 'bridge.ts'), 'utf8');
  assert.match(bridgeSrc, /127\.0\.0\.1/);
  assert.doesNotMatch(bridgeSrc, /\.on\('data'/);
});
