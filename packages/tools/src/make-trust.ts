// CLI: node packages/tools/src/make-trust.ts init [--dir D] [--force]
//      node packages/tools/src/make-trust.ts issue --uuid U --ik HEX [--hours N] [--dir D]   (prints the certificate as hex)
import { initTrust, loadTrust, issueCert, DEFAULT_TRUST_DIR } from './trust.ts';

const args = process.argv.slice(2);
const cmd = args[0];
const opt = (n: string) => { const i = args.indexOf('--' + n); return i >= 0 ? args[i + 1] : undefined; };
const dir = opt('dir') ?? DEFAULT_TRUST_DIR;

if (cmd === 'init') {
  initTrust(dir, args.includes('--force'));
  console.log('TEST trust root written to ' + dir + ' (gitignored). Phase 1 shortcut, not for real use.');
} else if (cmd === 'issue') {
  const uuid = opt('uuid'), ik = opt('ik');
  if (!uuid || !ik) { console.error('usage: issue --uuid <uuid> --ik <hex>'); process.exit(2); }
  console.log(issueCert(loadTrust(dir), uuid, ik, Number(opt('hours') ?? 24) * 3600_000).toString('hex'));
} else {
  console.error('usage: init | issue --uuid U --ik HEX');
  process.exit(2);
}
