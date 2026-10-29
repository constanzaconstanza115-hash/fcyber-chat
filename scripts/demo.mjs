// End-to-end demo: relay + two local clients (alice on 7101, bob on 7102). TEST CLIENT - NOT FOR REAL SECRETS.
//   node scripts/demo.mjs              starts everything and prints the two URLs (Ctrl+C stops all)
//   node scripts/demo.mjs --selftest   exchanges one message headless through a real relay and exits 0 (non-zero on failure)
import { spawn } from 'node:child_process';
import fs from 'node:fs';
import net from 'node:net';
import os from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.join(path.dirname(fileURLToPath(import.meta.url)), '..');
const RELAY = path.join(ROOT, 'relay', 'relay.py');
const selftest = process.argv.includes('--selftest');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

function freePort() {
  return new Promise((resolve, reject) => {
    const s = net.createServer();
    s.listen(0, '127.0.0.1', () => { const p = s.address().port; s.close(() => resolve(p)); });
    s.on('error', reject);
  });
}
async function waitPort(port, ms = 15000) {
  const end = Date.now() + ms;
  while (Date.now() < end) {
    const ok = await new Promise((res) => { const s = net.connect(port, '127.0.0.1'); s.on('connect', () => { s.destroy(); res(true); }); s.on('error', () => res(false)); });
    if (ok) return;
    await sleep(100);
  }
  throw new Error('relay did not start');
}

const children = [];
function stopAll() { for (const c of children) { try { c.kill(); } catch { /* ignore */ } } }
process.on('SIGINT', () => { stopAll(); process.exit(0); });
process.on('SIGTERM', () => { stopAll(); process.exit(0); });

// start the relay; a port picked a moment ago can (rarely) be taken by someone else, so the self-test retries with a new port
let relayPort, relay;
async function startRelayOnce() {
  relayPort = selftest ? await freePort() : Number(process.env.RELAY_PORT ?? 8800);
  relay = spawn('python', ['-I', RELAY], { env: { ...process.env, PORT: String(relayPort), PYTHONDONTWRITEBYTECODE: '1' }, stdio: ['ignore', 'ignore', 'ignore'] });
  children.push(relay);
  let exited = false;
  relay.on('exit', () => { exited = true; });
  const end = Date.now() + 15000;
  while (Date.now() < end) {
    if (exited) throw new Error('relay exited early');
    const ok = await new Promise((res) => { const s = net.connect(relayPort, '127.0.0.1'); s.on('connect', () => { s.destroy(); res(true); }); s.on('error', () => res(false)); });
    if (ok) return;
    await sleep(100);
  }
  throw new Error('relay did not start');
}
try {
  for (let attempt = 1; ; attempt++) {
    try { await startRelayOnce(); break; } catch (e) { try { relay.kill(); } catch { /* ignore */ } if (!selftest || attempt >= 3) throw e; }
  }
  const relayUrl = `ws://127.0.0.1:${relayPort}`;

  if (selftest) {
    const { initTrust, issueCert, loadRootPublic } = await import('../packages/tools/src/trust.ts');
    const { ChatClient } = await import('../packages/client/src/index.ts');
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'chat-demo-trust-'));
    const trust = initTrust(dir);
    const mk = (alias) => new ChatClient({ alias, relayUrl, rootPublic: loadRootPublic(dir), issueCert: (u, ik) => issueCert(trust, u, ik) });
    const a = mk('alice'), b = mk('bob');
    try {
      await a.start(); await b.start();
      await a.addContact(b.myQr()); await b.addContact(a.myQr());
      await a.sendText(b.uuid, Buffer.from('selftest hello'));
      const end = Date.now() + 10000;
      while (b.disappear.unreadCount(a.uuid) < 1 && Date.now() < end) await sleep(20);
      const item = b.chatView(a.uuid).find((x) => x.status === 'new');
      if (!item) throw new Error('message did not arrive');
      const got = Buffer.from(b.open(item.mid).text).toString();
      if (got !== 'selftest hello') throw new Error('wrong text');
      console.log('selftest OK: one message exchanged through the relay');
    } finally { a.stop(); b.stop(); fs.rmSync(dir, { recursive: true, force: true }); }
    stopAll();
    process.exit(0);
  }

  (await import('../packages/tools/src/trust.ts')).ensureTrust(); // create the test trust root once, before both clients start
  console.log('TEST CLIENT - NOT FOR REAL SECRETS');
  console.log(`relay on ${relayUrl} (memory only, no logs)`);
  for (const [name, port] of [['alice', 7101], ['bob', 7102]]) {
    const c = spawn(process.execPath, [path.join(ROOT, 'packages', 'client', 'src', 'main.ts'), '--profile', name, '--port', String(port), '--relay', relayUrl], { stdio: ['ignore', 'pipe', 'inherit'] });
    children.push(c);
    c.stdout.on('data', (d) => process.stdout.write(d));
    c.on('exit', (code) => { if (code) { console.error(name + ' exited with code ' + code); stopAll(); process.exit(1); } });
  }
  console.log('Open both URLs in your browser, then copy each QR text into the other window (tab QR).');
  await new Promise(() => {});
} catch (e) {
  console.error('demo failed: ' + (e instanceof Error ? e.message : 'error'));
  stopAll();
  process.exit(1);
}
