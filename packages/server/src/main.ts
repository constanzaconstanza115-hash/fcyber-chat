#!/usr/bin/env node
// Executable entry point (PRODUCTION_PLAN.md A7). Ported from relay/relay.py's main(): binds
// 127.0.0.1 only, ALWAYS, prints nothing ever, and the test-only state dump is refused unless
// CHAT_TEST_MODE=1 (silently -- this process never writes to stdout/stderr, test mode included).
// A static scan (no-logs.test.ts) enforces the 127.0.0.1-only part at the source level -- this
// file must never gain a way to listen anywhere else. A real deployment's public listener is a
// separate process, bridge.ts, started alongside this one by start.mjs (PRODUCTION_PLAN.md A10):
// it is the only thing allowed to bind the port Railway actually exposes, and it only ever pipes
// bytes to this process over loopback, never inspecting or logging a connection.
//
// A10 (2026-11-08): DATABASE_URL, if set, switches the store from `MemStore` to `PgStore` so a
// server restart keeps queued ciphertext (A10 scenario 3). Every local/test run omits it and
// behaves exactly as A7 left it: in-memory, nothing persisted.
import { Relay, createWsServer, createTlsWsServer, startSweeper, type TurnConfig } from './server.ts';
import { readFileSync } from 'node:fs';
import { MemStore } from './store.ts';
import { PgStore } from './pgStore.ts';
import type { Store } from './store.ts';
import { trustFromBytes, serverTrustFromBytes, serverTrustConsistent, type Trust, type ServerTrust } from '@chat/protocol';

function parseDumpArg(argv: string[]): string | null {
  const i = argv.indexOf('--dump-state-on-exit');
  return i >= 0 && i + 1 < argv.length ? argv[i + 1]! : null;
}

/**
 * A10: sealed sender (hiding the sender's identity from the relay itself, not just the message
 * body) needs a trust root that stays the SAME across restarts -- every client validates a
 * sender's certificate against this root's public key, so a fresh random one on every boot would
 * make every client reject every message after a redeploy. These three values are generated once
 * (scripts/gen-trust.mjs) and stored as Railway service variables, never committed. Omitting them
 * (any local/test run) falls back to the old ephemeral-per-boot trust.
 */
/** Self-hosted TURN (owner 2026-12-01): TURN_SECRET (shared with coturn) + TURN_URLS (comma-separated). */
function turnFromEnv(): TurnConfig | undefined {
  const secret = process.env.TURN_SECRET;
  const urls = (process.env.TURN_URLS ?? '').split(',').map((u) => u.trim()).filter((u) => u.length > 0);
  if (!secret || urls.length === 0) return undefined;
  return { secret, urls };
}

function trustFromEnv(): Trust | ServerTrust | undefined {
  const rootPriv = process.env.TRUST_ROOT_PRIV;
  const rootPub = process.env.TRUST_ROOT_PUB;
  const serverPriv = process.env.TRUST_SERVER_PRIV;
  const serverCert = process.env.TRUST_SERVER_CERT;
  if (!serverPriv || !serverCert) return undefined;
  // Audit 2026-12-26: preferred form -- only the root PUBLIC key on the relay (private key offline).
  if (rootPub && !rootPriv) {
    const t = serverTrustFromBytes({
      rootPub: Buffer.from(rootPub, 'base64'),
      serverPriv: Buffer.from(serverPriv, 'base64'),
      serverCert: Buffer.from(serverCert, 'base64'),
    });
    // Fail closed: a server certificate not signed by that root would make every client reject every
    // message; refuse to start instead (silently, like everything here) so it is noticed at once.
    if (!serverTrustConsistent(t)) process.exit(3);
    return t;
  }
  if (!rootPriv) return undefined;
  return trustFromBytes({
    rootPriv: Buffer.from(rootPriv, 'base64'),
    serverPriv: Buffer.from(serverPriv, 'base64'),
    serverCert: Buffer.from(serverCert, 'base64'),
  });
}

async function main(): Promise<void> {
  const dump = parseDumpArg(process.argv.slice(2));
  const testMode = process.env.CHAT_TEST_MODE === '1';
  if (dump !== null && !testMode) process.exit(2); // flag refused unless CHAT_TEST_MODE=1; prints nothing

  const port = Number(process.env.PORT ?? '8800');
  const dbUrl = process.env.DATABASE_URL;
  const store: Store = dbUrl ? await PgStore.connect(dbUrl) : new MemStore();
  const relay = new Relay({ store, trust: trustFromEnv(), requirePqAuth: process.env.REQUIRE_PQ_AUTH === '1', turn: turnFromEnv(), minClientVersion: Number(process.env.MIN_CLIENT_VERSION ?? 0) || 0 });
  const wss = createWsServer(relay, '127.0.0.1', port);
  // Optional post-quantum transport (TLS 1.3, X25519MLKEM768 only) on a second loopback port; off unless all three are set.
  const tlsPort = Number(process.env.TLS_PORT ?? '0');
  const tlsWss = tlsPort > 0 && process.env.TLS_KEY_FILE && process.env.TLS_CERT_FILE
    ? createTlsWsServer(relay, tlsPort, readFileSync(process.env.TLS_KEY_FILE), readFileSync(process.env.TLS_CERT_FILE))
    : undefined;
  const sweeper = startSweeper(relay);

  const shutdown = async () => {
    clearInterval(sweeper);
    if (dump !== null && store instanceof MemStore) {
      const fs = await import('node:fs/promises');
      await fs.writeFile(dump, JSON.stringify(store.dumpState()), 'utf8');
    }
    if (store instanceof PgStore) await store.close();
    wss.close();
    tlsWss?.close();
    process.exit(0);
  };

  if (testMode) {
    // The test harness closes our stdin to request a clean exit (same convention as relay.py).
    process.stdin.on('end', () => { void shutdown(); });
    process.stdin.resume();
  }
  process.on('SIGTERM', () => { void shutdown(); });
  process.on('SIGINT', () => { void shutdown(); });
}

// Last line of defence (audit 2026-11-12): any rejection that still escapes must not exit the
// process. Deliberately silent -- this process never writes anything, errors included.
process.on('unhandledRejection', () => {});

void main();
