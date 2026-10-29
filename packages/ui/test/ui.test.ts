// P1.16 static checks: i18n key parity, test-client label, no external resources, no inline script, forbidden marketing words.
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';

const ROOT = path.join(import.meta.dirname, '..', '..', '..');
const UI = path.join(ROOT, 'packages', 'ui');
const read = (f: string) => fs.readFileSync(path.join(UI, f), 'utf8');

test('en.json and es.json have identical key sets and no empty values', () => {
  const en = JSON.parse(read('i18n/en.json')) as Record<string, string>;
  const es = JSON.parse(read('i18n/es.json')) as Record<string, string>;
  assert.deepEqual(Object.keys(en).sort(), Object.keys(es).sort());
  for (const [k, v] of [...Object.entries(en), ...Object.entries(es)]) assert.ok(typeof v === 'string' && v.length > 0, k);
  // placeholders must match between languages
  for (const k of Object.keys(en)) assert.deepEqual(en[k]!.match(/\{\w+\}/g) ?? [], es[k]!.match(/\{\w+\}/g) ?? [], 'placeholders of ' + k);
});

test('every data-i18n key used in index.html and app.js exists in both languages', () => {
  const en = JSON.parse(read('i18n/en.json')) as Record<string, string>;
  const html = read('index.html');
  const used = new Set<string>();
  for (const m of html.matchAll(/data-i18n(?:-ph)?="([^"]+)"/g)) used.add(m[1]!);
  for (const m of read('app.js').matchAll(/\bt\('([a-z0-9_]+)'[,)]/g)) used.add(m[1]!);
  for (const k of used) assert.ok(k in en, 'missing key ' + k);
  for (const k of ['preview_new', 'preview_opened', 'preview_expired', 'preview_none']) assert.ok(k in en);
});

test('mockup texts are present (English)', () => {
  const en = JSON.parse(read('i18n/en.json')) as Record<string, string>;
  assert.equal(en.preview_new, 'New message - tap to open');
  assert.equal(en.preview_opened, 'Opened');
  assert.equal(en.preview_expired, 'Expired unread (3 h)');
  assert.equal(en.gone_one, '1 message disappeared after being read');
  assert.equal(en.expires_3h, 'Expires in 3 h if not opened');
  assert.equal(en.notice, 'Messages are deleted shortly after they are read.');
});

test('header carries the test-client label; Groups/General are marked as Phase 2', () => {
  const html = read('index.html');
  assert.match(html, /TEST CLIENT - NOT FOR REAL SECRETS/);
  assert.match(html, /data-i18n="phase2"/);
});

test('no inline script, no inline event handlers, no external URLs, no CDN, no browser storage in the page', () => {
  const html = read('index.html'), js = read('app.js'), css = read('styles.css');
  assert.doesNotMatch(html, /<script(?![^>]*\bsrc=)[^>]*>/i, 'inline <script>');
  assert.doesNotMatch(html, /\son[a-z]+\s*=/i, 'inline event handler');
  assert.doesNotMatch(html, /<style/i, 'inline <style>');
  assert.doesNotMatch(html + js + css, /https?:\/\//i, 'external URL');
  assert.doesNotMatch(css, /@import|url\(/i);
  assert.doesNotMatch(js, /localStorage|sessionStorage|indexedDB|caches\.|document\.cookie|serviceWorker|eval\(|new Function|innerHTML|insertAdjacentHTML|document\.write/);
  assert.doesNotMatch(js, /setInterval|countdown/i, 'no countdown logic');
});

const SELF_ALLOWED = new Set(['README.md', 'docs/PLAN_PHASE0_1.md', 'docs/RULES_BUILDER.md', 'packages/ui/test/ui.test.ts', 'scripts/static-checks.mjs']);
const FORBIDDEN = [/unbreakable/i, /more secure than signal/i, /\baudited\b/i, /military[- ]grade/i];
test('forbidden marketing words appear nowhere in code, UI, docs (except the rule files that quote them)', () => {
  const hits: string[] = [];
  const walk = (d: string) => {
    for (const e of fs.readdirSync(d, { withFileTypes: true })) {
      if (['node_modules', '.git', '.profiles', 'vectors', '__pycache__'].includes(e.name)) continue;
      const p = path.join(d, e.name);
      if (e.isDirectory()) { walk(p); continue; }
      if (!/\.(ts|mjs|js|json|html|css|md|py|txt)$/.test(e.name) || e.name === 'package-lock.json' || e.name === 'ALERTS.txt') continue;
      const rel = path.relative(ROOT, p).replace(/\\/g, '/');
      if (SELF_ALLOWED.has(rel)) continue;
      const s = fs.readFileSync(p, 'utf8');
      for (const re of FORBIDDEN) if (re.test(s)) hits.push(rel + ' ' + re);
    }
  };
  walk(ROOT);
  assert.deepEqual(hits, []);
});

test('app.js is syntactically valid ES module code (it has never been executed in a real browser by the tests)', async () => {
  const { spawnSync } = await import('node:child_process');
  const r = spawnSync(process.execPath, ['--check', path.join(UI, 'app.js')], { encoding: 'utf8' });
  assert.equal(r.status, 0, r.stderr);
  // every element id used by the script exists in index.html
  const html = read('index.html');
  const used = new Set([...read('app.js').matchAll(/\$\('([a-z0-9-]+)'\)/g)].map((m) => m[1]!));
  for (const id of used) assert.match(html, new RegExp(`id="${id}"`), 'missing element #' + id);
});

test('Delete chat: every new key exists in both languages, the button/bar ids exist, no browser dialogs, Spanish carries accents', () => {
  const en = JSON.parse(read('i18n/en.json')) as Record<string, string>;
  const es = JSON.parse(read('i18n/es.json')) as Record<string, string>;
  const keys = ['wipe_btn', 'wipe_confirm', 'wipe_yes', 'wipe_cancel', 'wipe_note', 'wipe_done', 'wipe_done_local', 'peer_wiped', 'preview_wiped'];
  for (const k of keys) assert.ok(k in en && k in es, k);
  assert.equal(en.wipe_btn, 'Delete chat'); assert.equal(es.wipe_btn, 'Borrar chat');
  assert.equal(es.peer_wiped, 'La otra persona borró este chat'); assert.equal(en.peer_wiped, 'The other person deleted this chat');
  assert.match(en.wipe_note!, /request/i); assert.match(es.wipe_note!, /petición/);
  for (const id of ['wipe', 'wipe-bar', 'wipe-yes', 'wipe-cancel']) assert.match(read('index.html'), new RegExp(`id="${id}"`));
  assert.doesNotMatch(read('app.js'), /\b(confirm|alert|prompt)\(/, 'no browser dialogs');
  const bad = /\b(Aun|pestana|despues|desaparecio|vencio|todavia|numero|Numero|clasico|poscuantica|Muestraselo|enviaselo|codigos|aprobacion|confies|vacio|salio|descarto|esta conectado)\b/;
  for (const [k, v] of Object.entries(es)) assert.doesNotMatch(v, bad, 'missing accent in ' + k);
});
