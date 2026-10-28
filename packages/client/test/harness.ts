// Test harness (not a test file): starts the real Python relay as a subprocess and builds clients against it.
import { spawn, type ChildProcess } from 'node:child_process';
import fs from 'node:fs';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { initTrust, issueCert, loadRootPublic } from '@chat/tools';
import { ChatClient, FakeClock, type ClientOptions } from '../src/index.ts';

export const ROOT = path.join(import.meta.dirname, '..', '..', '..');
export const RELAY_PY = path.join(ROOT, 'relay', 'relay.py');

export const sleep = (ms: number) => new Promise<void>((r) => setTimeout(r, ms));
export async function waitFor(cond: () => boolean | Promise<boolean>, what: string, timeoutMs = 10_000): Promise<void> {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) { if (await cond()) return; await sleep(15); }
  throw new Error('timeout waiting for ' + what);
}
function freePort(): Promise<number> {
  return new Promise((resolve, reject) => {
    const s = net.createServer();
    s.listen(0, '127.0.0.1', () => { const p = (s.address() as net.AddressInfo).port; s.close(() => resolve(p)); });
    s.on('error', reject);
  });
}

export interface RelayProc { url: string; port: number; stop(): Promise<{ stdout: string; stderr: string; code: number | null }>; dumpFile: string | null }
export async function startRelay(opts: { testMode?: boolean; dump?: boolean } = {}): Promise<RelayProc> {
  const port = await freePort();
  const dumpFile = opts.dump ? path.join(os.tmpdir(), `chat-relay-dump-${process.pid}-${Date.now()}.json`) : null;
  const env: NodeJS.ProcessEnv = { ...process.env, PORT: String(port), PYTHONDONTWRITEBYTECODE: '1' };
  delete env.CHAT_TEST_MODE;
  if (opts.testMode) env.CHAT_TEST_MODE = '1';
  const args = ['-I', RELAY_PY, ...(dumpFile ? ['--dump-state-on-exit', dumpFile] : [])];
  const child: ChildProcess = spawn('python', args, { env, stdio: ['pipe', 'pipe', 'pipe'] });
  let stdout = '', stderr = '';
  child.stdout!.on('data', (d) => { stdout += d; });
  child.stderr!.on('data', (d) => { stderr += d; });
  const exited = new Promise<number | null>((r) => child.on('exit', (c) => r(c)));
  await waitFor(() => new Promise<boolean>((res) => {
    const s = net.connect(port, '127.0.0.1');
    s.on('connect', () => { s.destroy(); res(true); });
    s.on('error', () => res(false));
  }), 'relay start', 15_000);
  return {
    url: `ws://127.0.0.1:${port}`, port, dumpFile,
    async stop() {
      if (opts.testMode) child.stdin!.end(); else child.kill();
      const code = await Promise.race([exited, sleep(10_000).then(() => { child.kill(); return null; })]);
      return { stdout, stderr, code };
    },
  };
}

export interface TrustEnv { dir: string; rootPublic: ReturnType<typeof loadRootPublic>; issue: ClientOptions['issueCert']; cleanup(): void }
export function makeTrustEnv(): TrustEnv {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'chat-trust-test-'));
  const t = initTrust(dir);
  return {
    dir, rootPublic: loadRootPublic(dir),
    issue: (uuid, ikHex) => issueCert(t, uuid, ikHex),
    cleanup: () => fs.rmSync(dir, { recursive: true, force: true }),
  };
}

export function makeClient(relayUrl: string, trust: TrustEnv, alias: string, extra: Partial<ClientOptions> = {}): ChatClient {
  return new ChatClient({ alias, relayUrl, rootPublic: trust.rootPublic, issueCert: trust.issue, clock: new FakeClock(Date.now()), ...extra });
}

/** Two started clients that have exchanged QR codes. */
export async function pair(relayUrl: string, trust: TrustEnv, names: [string, string] = ['alice', 'bob'], extra: Partial<ClientOptions> = {}) {
  const a = makeClient(relayUrl, trust, names[0], extra);
  const b = makeClient(relayUrl, trust, names[1], extra);
  await a.start(); await b.start();
  await a.addContact(b.myQr());
  await b.addContact(a.myQr());
  return { a, b };
}
export const text = (s: string) => Buffer.from(s, 'utf8');

// ---- needles built from bytes WITHOUT creating JS strings (string conversions leave copies in the V8 heap, which would
// ---- make a heap-snapshot search report our own search needles) ----
const B64 = Buffer.from('ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/');
const B64U = Buffer.from('ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_');
const HEX = Buffer.from('0123456789abcdef');
function b64Raw(b: Uint8Array, table: Buffer): Buffer {
  const out: number[] = [];
  for (let i = 0; i < b.length; i += 3) {
    const n = (b[i]! << 16) | ((b[i + 1] ?? 0) << 8) | (b[i + 2] ?? 0);
    out.push(table[(n >> 18) & 63]!, table[(n >> 12) & 63]!, table[(n >> 6) & 63]!, table[n & 63]!);
  }
  return Buffer.from(out);
}
export function byteNeedles(b: Uint8Array): Buffer[] {
  const out: Buffer[] = [Buffer.from(b)];
  const ascii = b.every((x) => x < 0x80);
  if (ascii) {
    out.push(Buffer.from(Array.from(b).flatMap((x) => [x, 0])));                                    // utf16le
    out.push(Buffer.from(Array.from(b).flatMap((x) => [HEX[x >> 4]!, HEX[x & 15]!])));              // hex
  }
  for (const table of [B64, B64U]) {
    for (let p = 0; p < 3; p++) {
      const enc = b64Raw(Buffer.concat([Buffer.alloc(p), Buffer.from(b)]), table);
      out.push(enc.subarray(p === 0 ? 0 : p + 1, enc.length - 2));                                  // chars fully determined by the marker
    }
  }
  return out;
}
export const containsAny = (hay: Buffer, needles: Buffer[]): number => needles.filter((n) => hay.includes(n)).length;
