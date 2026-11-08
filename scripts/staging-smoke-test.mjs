#!/usr/bin/env node
// PRODUCTION_PLAN.md A10, scenarios 2 (interop over a real deployed WSS endpoint) and 3 (server
// restart mid-conversation: queued ciphertext survives it). Run against the Railway staging
// deployment with `node scripts/staging-smoke-test.mjs <wss-url>` (default: the current staging
// URL). Exits 0 only if every step below actually succeeded -- never a false "looks fine".
//
// This is NOT local-only like packages/server/test/*.test.ts (which spawn their own throwaway
// server) -- it talks to the real, already-running, Postgres-backed deployment, so it is meant
// to be re-run by hand (the plan's own exit bar: "all scenarios pass twice in a row"), not part
// of `npm test`.
import { WebSocket } from 'ws';
import { IdentityKeyPair } from '@signalapp/libsignal-client';
import crypto from 'node:crypto';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { b64u, fromB64u } from '@chat/protocol';

const SERVER_URL = process.argv[2] ?? 'wss://chat-server-production-6dc5.up.railway.app';
const SERVER_DIR = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', 'packages', 'server');
const SERVER_NAME = 'fcyber-chat-relay-v2';
const AUTH_CTX = 'CHAT-INBOX-AUTH-v2';

function lp(b) {
  const len = Buffer.alloc(4);
  len.writeUInt32BE(b.length, 0);
  return Buffer.concat([len, Buffer.from(b)]);
}
function str(s) {
  return lp(Buffer.from(s, 'utf8'));
}
function authSignedBytes(serverName, uuid, ik, challenge) {
  return Buffer.concat([str(AUTH_CTX), str(serverName), str(uuid), lp(ik), Buffer.from(challenge)]);
}

function makeIdentity() {
  const kp = IdentityKeyPair.generate();
  const ik = Buffer.from(kp.publicKey.serialize());
  const uuid = crypto.randomUUID();
  const inboxId = crypto.createHash('sha256').update(ik).digest();
  const sign = (serverName, challenge) => Buffer.from(kp.privateKey.sign(authSignedBytes(serverName, uuid, ik, challenge)));
  return { ik, uuid, inboxId, sign };
}

function connect(url) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(url);
    const inbox = [];
    const waiters = [];
    ws.on('message', (data) => {
      let msg;
      try { msg = JSON.parse(data.toString('utf8')); } catch { return; }
      const w = waiters.shift();
      if (w) w(msg); else inbox.push(msg);
    });
    ws.recv = (timeoutMs = 8000) => {
      if (inbox.length > 0) return Promise.resolve(inbox.shift());
      return new Promise((res, rej) => {
        const t = setTimeout(() => rej(new Error('recv timeout')), timeoutMs);
        waiters.push((m) => { clearTimeout(t); res(m); });
      });
    };
    ws.rpc = async (obj) => { const p = ws.recv(); ws.send(JSON.stringify(obj)); return p; };
    ws.once('open', () => resolve(ws));
    ws.once('error', reject);
  });
}

async function connectAndAuth(url, id) {
  const ws = await connect(url);
  const challengeFrame = await ws.recv();
  if (challengeFrame.t !== 'challenge') throw new Error(`expected challenge, got ${JSON.stringify(challengeFrame)}`);
  const nonce = fromB64u(challengeFrame.nonce);
  const sig = id.sign(SERVER_NAME, nonce);
  const authReply = await ws.rpc({ t: 'auth', ik: b64u(id.ik), uuid: id.uuid, sig: b64u(sig) });
  if (authReply.t !== 'ok' || authReply.for !== 'auth') throw new Error(`auth failed: ${JSON.stringify(authReply)}`);
  return ws;
}

function assertEqual(actual, expected, label) {
  if (actual !== expected) throw new Error(`${label}: expected ${JSON.stringify(expected)}, got ${JSON.stringify(actual)}`);
}

async function scenario2_interop() {
  console.log(`[scenario 2] interop over the real deployed WSS endpoint: ${SERVER_URL}`);
  const alice = makeIdentity();
  const bob = makeIdentity();
  const aliceWs = await connectAndAuth(SERVER_URL, alice);
  const bobWs = await connectAndAuth(SERVER_URL, bob);

  const listenReply = await bobWs.rpc({ t: 'listen' });
  assertEqual(listenReply.t, 'ok', 'bob listen reply');

  const mid = crypto.randomBytes(16);
  const body = Buffer.from('hello from the real staging smoke test, scenario 2');
  const sendReply = await aliceWs.rpc({ t: 'send', to: b64u(bob.inboxId), mid: b64u(mid), body: b64u(body) });
  assertEqual(sendReply.t, 'ok', 'alice send reply');

  const deliver = await bobWs.recv();
  assertEqual(deliver.t, 'deliver', 'bob deliver frame');
  assertEqual(Buffer.from(fromB64u(deliver.body)).toString(), body.toString(), 'delivered body');

  const ackReply = await bobWs.rpc({ t: 'ack', mid: deliver.mid });
  assertEqual(ackReply.t, 'ok', 'bob ack reply');

  aliceWs.close();
  bobWs.close();
  console.log('[scenario 2] PASS: send -> real-time deliver -> ack round-tripped over the live deployment');
}

async function scenario3_restart(restart) {
  console.log('[scenario 3] queue a message while the recipient is offline, restart the service, confirm it is still delivered');
  const alice = makeIdentity();
  const bob = makeIdentity();
  const aliceWs = await connectAndAuth(SERVER_URL, alice);

  const mid = crypto.randomBytes(16);
  const body = Buffer.from('queued-before-restart ' + new Date().toISOString());
  const sendReply = await aliceWs.rpc({ t: 'send', to: b64u(bob.inboxId), mid: b64u(mid), body: b64u(body) });
  assertEqual(sendReply.t, 'ok', 'alice send reply (bob offline)');
  aliceWs.close();

  console.log('[scenario 3] message queued, restarting the deployment now...');
  await restart();
  console.log('[scenario 3] restart requested, waiting for the service to come back...');

  // Poll until the server accepts connections again (the restart itself takes a little while).
  const deadline = Date.now() + 120_000;
  let bobWs = null;
  while (Date.now() < deadline) {
    try {
      bobWs = await connectAndAuth(SERVER_URL, bob);
      break;
    } catch {
      await new Promise((r) => setTimeout(r, 3000));
    }
  }
  if (!bobWs) throw new Error('server never came back within 120s');

  const listenReply = await bobWs.rpc({ t: 'listen' });
  assertEqual(listenReply.t, 'ok', 'bob listen reply after restart');
  const deliver = await bobWs.recv();
  assertEqual(deliver.t, 'deliver', 'bob deliver frame after restart');
  assertEqual(Buffer.from(fromB64u(deliver.body)).toString(), body.toString(), 'delivered body survived the restart');
  await bobWs.rpc({ t: 'ack', mid: deliver.mid });
  bobWs.close();
  console.log('[scenario 3] PASS: the queued message survived a real service restart (Postgres-backed, not in-memory)');
}

async function main() {
  const which = process.argv[3] ?? 'all';
  if (which === 'all' || which === '2') await scenario2_interop();
  if (which === 'all' || which === '3') {
    const { execSync } = await import('node:child_process');
    await scenario3_restart(async () => {
      execSync('railway redeploy -y --service chat-server', { cwd: SERVER_DIR, stdio: 'inherit' });
    });
  }
  console.log('ALL REQUESTED SCENARIOS PASSED');
}

main().catch((err) => {
  console.error('FAIL:', err.message);
  process.exit(1);
});
