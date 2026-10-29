// Wire v2 conformance for the QR format (spec section W8), against the shared vectors in spec/vectors/qr.json and primitives.json.
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { bundleHash, b64u, parseBundle } from '@chat/protocol';
import { buildQr, checkBundleAgainstQr, parseQr, validAlias } from '../src/qr.ts';

const DIR = path.join(import.meta.dirname, '..', '..', '..', 'spec', 'vectors');
const load = (f: string) => JSON.parse(fs.readFileSync(path.join(DIR, f), 'utf8')) as any;
const H = (s: string) => Buffer.from(s, 'hex');

test('Q1 QR: deterministic text, valid and invalid cases, bundle checks', () => {
  const v = load('qr.json');
  const main = parseBundle(Buffer.from(load('bundle_v2.json').main.json, 'utf8'))!;
  assert.equal(b64u(bundleHash(main)), b64u(H(v.bundle_hash_hex)));
  assert.equal(buildQr('bob', H(v.inbox_hex), main, H(v.cs_hex)), v.text);
  for (const c of v.valid) {
    const p = parseQr(c.text)!;
    assert.ok(p, c.text.slice(0, 20));
    assert.equal(p.alias, c.alias);
    assert.equal(p.cs !== undefined, c.has_cs);
  }
  for (const c of v.invalid) assert.equal(parseQr(c.text), null, c.name);
  const q = parseQr(v.text)!;
  for (const c of v.bundle_checks) assert.equal(checkBundleAgainstQr(q, parseBundle(Buffer.from(c.bundle_json, 'utf8'))!), c.expected, c.name);
});

test('Q2 alias rules from primitives.json', () => {
  const v = load('primitives.json');
  for (const a of v.alias_valid) assert.ok(validAlias(a), JSON.stringify(a));
  for (const a of v.alias_invalid) assert.ok(!validAlias(a), JSON.stringify(a));
});
