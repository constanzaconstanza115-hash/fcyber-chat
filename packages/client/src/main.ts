// Local test client: node packages/client/src/main.ts --profile alice --port 7101 [--relay ws://127.0.0.1:8800] [--headless] [--ttl 20|30]
// Memory only: restarting creates a new identity (redo the QR exchange). TEST CLIENT - NOT FOR REAL SECRETS.
import { ensureTrust, issueCert, loadRootPublic, DEFAULT_TRUST_DIR } from '@chat/tools';
import { ChatClient } from './core.ts';
import { startUiServer } from './ui-server.ts';

const args = process.argv.slice(2);
const opt = (n: string, d?: string) => { const i = args.indexOf('--' + n); return i >= 0 ? args[i + 1] : d; };
const profile = opt('profile', 'alice')!;
const port = Number(opt('port', '7101'));
const relayUrl = opt('relay', 'ws://127.0.0.1:8800')!;
const ttl = Number(opt('ttl', '30'));
const trustDir = opt('trust-dir', DEFAULT_TRUST_DIR)!;
if (ttl !== 20 && ttl !== 30) { console.error('--ttl must be 20 or 30'); process.exit(2); }
if (!/^127\.0\.0\.1$|^localhost$/.test(new URL(relayUrl).hostname)) { console.error('Phase 1 test client only talks to a relay on this PC (127.0.0.1)'); process.exit(2); }

const trust = ensureTrust(trustDir);
const client = new ChatClient({
  alias: profile, relayUrl, rootPublic: loadRootPublic(trustDir), issueCert: (uuid, ik) => issueCert(trust, uuid, ik), ttlSeconds: ttl as 20 | 30,
});
await client.start();
if (args.includes('--headless')) {
  console.log('READY ' + client.myQr()); // log-ok: the QR text is public by design
} else {
  const ui = await startUiServer(client, { port });
  console.log(`TEST CLIENT - NOT FOR REAL SECRETS\n${profile}: open ${ui.url}`); // log-ok: the launch URL (with the per-launch token) is meant for the local user
}
const quit = () => { client.stop(); process.exit(0); };
process.on('SIGINT', quit);
process.on('SIGTERM', quit);
