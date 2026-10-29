// Small helpers shared by the scripts: run npm and tsc without a shell.
import fs from 'node:fs';
import path from 'node:path';
import { execFileSync, spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

export const ROOT = path.join(path.dirname(fileURLToPath(import.meta.url)), '..');

function npmCliPath() {
  const candidates = [
    process.env.npm_execpath,
    path.join(path.dirname(process.execPath), 'node_modules', 'npm', 'bin', 'npm-cli.js'),
    path.join(path.dirname(process.execPath), '..', 'lib', 'node_modules', 'npm', 'bin', 'npm-cli.js'),
  ];
  return candidates.find((c) => c && /npm-cli\.js$/.test(c) && fs.existsSync(c)) ?? null;
}
/** Runs npm with the given args; returns {status, stdout, stderr}. Never throws. */
export function npm(args, opts = {}) {
  const cli = npmCliPath();
  const r = cli
    ? spawnSync(process.execPath, [cli, ...args], { encoding: 'utf8', maxBuffer: 128e6, ...opts })
    : spawnSync(process.platform === 'win32' ? 'npm.cmd' : 'npm', args, { encoding: 'utf8', maxBuffer: 128e6, shell: process.platform === 'win32', ...opts });
  return { status: r.status, stdout: r.stdout ?? '', stderr: r.stderr ?? '' };
}
export const tscPath = (root = ROOT) => path.join(root, 'node_modules', 'typescript', 'bin', 'tsc');
export { execFileSync, spawnSync };
