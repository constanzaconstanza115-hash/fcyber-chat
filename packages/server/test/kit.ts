// Shared helpers for the server test suite (not a test file).
import { WebSocket } from 'ws';
import { b64u, fromB64u } from '@chat/protocol';
import { IdentityKeyPair } from '@signalapp/libsignal-client';
import crypto from 'node:crypto';
import { Relay, createWsServer, type RelayOptions } from '../src/server.ts';
import { authSignedBytes } from '../src/auth.ts';
import { AUTH_CTX } from '../src/wire.ts';

export class FakeClock {
  t = 1_000_000;
  now = (): number => this.t;
}

export async function startTestServer(opts: RelayOptions = {}): Promise<{ relay: Relay; port: number; close: () => void }> {
  const relay = new Relay(opts);
  const wss = createWsServer(relay, '127.0.0.1', 0);
  await new Promise<void>((resolve) => wss.once('listening', resolve));
  const addr = wss.address();
  const port = typeof addr === 'object' && addr ? addr.port : 0;
  return { relay, port, close: () => wss.close() };
}

// A per-socket inbox, attached before 'open' even resolves, so no message is ever lost to a race
// (in particular the server's own unsolicited "challenge" frame, sent the instant the connection
// is accepted, every single time -- every `connect()` call below drains it immediately, exactly
// as a real client always would, and stashes the nonce for `authenticate()`).
const inboxes = new WeakMap<WebSocket, Record<string, unknown>[]>();
const waiters = new WeakMap<WebSocket, ((msg: Record<string, unknown>) => void)[]>();
const challenges = new WeakMap<WebSocket, Buffer>();

function attachInbox(ws: WebSocket): void {
  inboxes.set(ws, []);
  waiters.set(ws, []);
  ws.on('message', (data) => {
    let msg: Record<string, unknown>;
    try {
      msg = JSON.parse(data.toString('utf8'));
    } catch {
      return;
    }
    const w = waiters.get(ws)!;
    const next = w.shift();
    if (next) next(msg);
    else inboxes.get(ws)!.push(msg);
  });
}

export function recvJson(ws: WebSocket, timeoutMs = 5000): Promise<Record<string, unknown>> {
  const queue = inboxes.get(ws);
  if (queue && queue.length > 0) return Promise.resolve(queue.shift()!);
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => reject(new Error('recv timeout')), timeoutMs);
    waiters.get(ws)!.push((msg) => { clearTimeout(timer); resolve(msg); });
  });
}

/** Connects, then immediately drains the server's unsolicited `challenge` frame (every connection gets exactly one). */
export async function connect(port: number): Promise<WebSocket> {
  const ws = await new Promise<WebSocket>((resolve, reject) => {
    const sock = new WebSocket(`ws://127.0.0.1:${port}`);
    attachInbox(sock);
    sock.once('open', () => resolve(sock));
    sock.once('error', reject);
  });
  const challengeFrame = await recvJson(ws);
  challenges.set(ws, fromB64u(challengeFrame.nonce as string)!);
  return ws;
}

export async function rpc(ws: WebSocket, obj: unknown, raw?: string): Promise<Record<string, unknown>> {
  const p = recvJson(ws);
  ws.send(raw ?? JSON.stringify(obj));
  return p;
}

export const b64uOf = (b: Uint8Array): string => b64u(b);
export const fromB64uStrict = (s: string, len?: number) => fromB64u(s, len);

export interface TestIdentity { ik: Buffer; uuid: string; sign: (serverName: string, challenge: Uint8Array) => Buffer; inboxId: Buffer }

export function makeIdentity(uuid: string = crypto.randomUUID()): TestIdentity {
  const kp = IdentityKeyPair.generate();
  const ik = Buffer.from(kp.publicKey.serialize());
  const inboxId = crypto.createHash('sha256').update(ik).digest();
  const sign = (serverName: string, challenge: Uint8Array) => Buffer.from(kp.privateKey.sign(authSignedBytes(serverName, uuid, ik, challenge)));
  return { ik, uuid, sign, inboxId };
}

/** Signs the challenge `connect()` already drained for this socket, sends `auth`, and waits for the ok/error reply. */
export async function authenticate(ws: WebSocket, id: TestIdentity, serverName = 'fcyber-chat-relay-v2'): Promise<Record<string, unknown>> {
  const nonce = challenges.get(ws);
  if (!nonce) throw new Error('no challenge recorded for this socket -- was it opened with connect()?');
  const sig = id.sign(serverName, nonce);
  return rpc(ws, { t: 'auth', ik: b64u(id.ik), uuid: id.uuid, sig: b64u(sig) });
}

/** For tests that deliberately want to sign against a DIFFERENT (e.g. replayed/foreign) challenge than the one this socket received. */
export function challengeOf(ws: WebSocket): Buffer {
  const nonce = challenges.get(ws);
  if (!nonce) throw new Error('no challenge recorded for this socket -- was it opened with connect()?');
  return nonce;
}

export const AUTH_CONTEXT = AUTH_CTX;
