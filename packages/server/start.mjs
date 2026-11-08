// Deployment entry point (PRODUCTION_PLAN.md A10). Launches the loopback-only relay (main.ts,
// fixed at INTERNAL_PORT, never Railway's own PORT) plus the public TCP bridge (bridge.ts, the
// only process that binds the port Railway actually exposes). Not used by the local test suite,
// which spawns main.ts directly (NodeServerProcess.kt, kit.ts) -- this is deployment-only.
import { spawn } from 'node:child_process';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const dir = path.dirname(fileURLToPath(import.meta.url));
const internalPort = '8801';

const relay = spawn(process.execPath, [path.join(dir, 'src', 'main.ts')], {
  env: { ...process.env, PORT: internalPort },
  stdio: 'inherit',
});
const bridge = spawn(process.execPath, [path.join(dir, 'src', 'bridge.ts')], {
  env: { ...process.env, INTERNAL_PORT: internalPort },
  stdio: 'inherit',
});

let exiting = false;
function exitBoth(code) {
  if (exiting) return;
  exiting = true;
  relay.kill();
  bridge.kill();
  process.exit(code ?? 0);
}

relay.on('exit', (code) => exitBoth(code));
bridge.on('exit', (code) => exitBoth(code));
process.on('SIGTERM', () => exitBoth(0));
process.on('SIGINT', () => exitBoth(0));
