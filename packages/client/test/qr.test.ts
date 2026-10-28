// P1.12 / M8: QR key exchange.
import test, { after, before } from 'node:test';
import assert from 'node:assert/strict';
import { b64u, createAccount, makeBundle, type HybridBundle } from '@chat/protocol';
import { buildQr, parseQr, checkBundleAgainstQr, qrSvg, pqHash, validAlias, QR_PREFIX } from '../src/qr.ts';
import { makeClient, makeTrustEnv, startRelay, type RelayProc, type TrustEnv } from './harness.ts';

let relay: RelayProc; let trust: TrustEnv;
before(async () => { relay = await startRelay(); trust = makeTrustEnv(); });
after(async () => { await relay.stop(); trust.cleanup(); });

const bundleOf = async () => makeBundle(createAccount());
const inbox = Buffer.alloc(32, 7);

test('QR text round trip; length under 400 even with a 32 character alias', async () => {
  const b = await bundleOf();
  const alias = 'a'.repeat(32);
  const q = buildQr(alias, inbox, b);
  assert.ok(q.startsWith(QR_PREFIX));
  assert.ok(q.length < 400, 'length ' + q.length);
  const p = parseQr(q)!;
  assert.equal(p.alias, alias);
  assert.equal(checkBundleAgainstQr(p, b), null);
  assert.equal(parseQr(' ' + q + '\n')?.alias, alias, 'surrounding whitespace tolerated');
});

test('a bundle with a different identity key, different ML-DSA key or different content is refused with a clear code', async () => {
  const good = await bundleOf();
  const other = await bundleOf();
  const p = parseQr(buildQr('bob', inbox, good))!;
  assert.equal(checkBundleAgainstQr(p, other), 'qr_ik_mismatch');
  assert.equal(checkBundleAgainstQr(p, { ...good, ik: other.ik }), 'qr_ik_mismatch');
  assert.equal(checkBundleAgainstQr(p, { ...good, pqik: other.pqik }), 'qr_pq_mismatch');
  assert.equal(checkBundleAgainstQr({ ...p, bh: b64u(Buffer.alloc(32, 1)) }, good), 'qr_hash_mismatch');
  // a re-signed bundle by the same identity but with other prekeys has another hash
  const same = { ...good, iat: good.iat + 1 } as HybridBundle;
  assert.equal(checkBundleAgainstQr(p, same), 'qr_hash_mismatch');
  // flipping a signature byte changes the hash too
  const sig = Buffer.from(good.sigC); sig[0]! ^= 1;
  assert.equal(checkBundleAgainstQr(p, { ...good, sigC: sig }), 'qr_hash_mismatch');
});

test('parseQr is strict: wrong prefix, bad base64, extra fields, bad alias, wrong lengths, oversize', async () => {
  const b = await bundleOf();
  const good = buildQr('bob', inbox, b);
  const body = JSON.parse(Buffer.from(good.slice(QR_PREFIX.length), 'base64url').toString());
  const enc = (o: unknown) => QR_PREFIX + Buffer.from(JSON.stringify(o)).toString('base64url');
  const bad = ['', 'CHAT2:' + good.slice(6), good.slice(0, -3) + '!!!', QR_PREFIX, enc({ ...body, extra: 1 }), enc({ ...body, alias: '' }),
    enc({ ...body, alias: 'x'.repeat(33) }), enc({ ...body, alias: 'bad\u0000alias' }), enc({ ...body, ik: 'AAAA' }), enc({ ...body, v: 2 }),
    enc({ ...body, inbox: body.inbox + 'A' }), enc([]), good + 'A'.repeat(2000)];
  for (const s of bad) assert.equal(parseQr(s), null, s.slice(0, 40));
  assert.throws(() => buildQr('', inbox, b), /bad_alias/);
  assert.equal(validAlias('Bob'), true);
  assert.equal(validAlias(' Bob'), false);
});

test('SVG rendering of a QR text works and contains no external references', async () => {
  const svg = await qrSvg(buildQr('bob', inbox, await bundleOf()));
  assert.match(svg, /^<svg[\s\S]*<\/svg>\s*$/);
  assert.doesNotMatch(svg.replace(' xmlns="http://www.w3.org/2000/svg"', ''), /https?:|<script|<image|xlink:href/i);
});

test('through the relay: a forged QR (right alias, attacker bundle) is refused; the real QR works', async () => {
  const bob = makeClient(relay.url, trust, 'bob'); const mallory = makeClient(relay.url, trust, 'mallory'); const alice = makeClient(relay.url, trust, 'alice');
  await bob.start(); await mallory.start(); await alice.start();
  try {
    const realQ = parseQr(bob.myQr())!; const malQ = parseQr(mallory.myQr())!;
    const enc = (o: unknown) => QR_PREFIX + Buffer.from(JSON.stringify(o)).toString('base64url');
    // attacker swaps ONLY the inbox so Alice fetches Mallory's bundle while the QR claims Bob's keys
    await assert.rejects(() => alice.addContact(enc({ ...realQ, inbox: malQ.inbox })), /qr_ik_mismatch/);
    // right inbox, wrong bundle hash
    await assert.rejects(() => alice.addContact(enc({ ...realQ, bh: b64u(Buffer.alloc(32, 9)) })), /qr_hash_mismatch/);
    // right inbox, wrong pq hash
    await assert.rejects(() => alice.addContact(enc({ ...realQ, ph: b64u(pqHash(Buffer.alloc(8))) })), /qr_pq_mismatch/);
    assert.equal(alice.contactViews().length, 0, 'nothing was added');
    const v = await alice.addContact(bob.myQr());
    assert.equal(v.alias, 'bob');
    // inbox with no bundle at all
    await assert.rejects(() => alice.addContact(enc({ ...realQ, inbox: b64u(Buffer.alloc(32, 5)) })), /relay_no_bundle/);
  } finally { bob.stop(); mallory.stop(); alice.stop(); }
});

test('fingerprint strings match on both sides and differ with a third identity (after scanning)', async () => {
  const a = makeClient(relay.url, trust, 'alice'), b = makeClient(relay.url, trust, 'bob'), c = makeClient(relay.url, trust, 'carol');
  await a.start(); await b.start(); await c.start();
  try {
    await a.addContact(b.myQr()); await b.addContact(a.myQr()); await a.addContact(c.myQr());
    assert.deepEqual(a.safetyNumber(b.uuid), b.safetyNumber(a.uuid));
    assert.notDeepEqual(a.safetyNumber(c.uuid), a.safetyNumber(b.uuid));
  } finally { a.stop(); b.stop(); c.stop(); }
});

test('scanning the same contact twice is accepted (idempotent, same identity)', async () => {
  const a = makeClient(relay.url, trust, 'alice'), b = makeClient(relay.url, trust, 'bob');
  await a.start(); await b.start();
  try {
    await a.addContact(b.myQr());
    const again = await a.addContact(b.myQr()); // same bundle again is fine (not older than lastIat)
    assert.equal(again.uuid, b.uuid);
  } finally { a.stop(); b.stop(); }
});
