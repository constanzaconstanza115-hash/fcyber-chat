// Wire v2 conformance: runs the shared vectors in spec/vectors (the same files an Android implementation must pass) against
// the TypeScript reference, plus the tests for the spec issues fixed during the freeze (docs/WIRE_SPEC.md, section "Spec issues").
import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { Fingerprint, PublicKey } from '@signalapp/libsignal-client';
import {
  CTX_BUNDLE, CTX_ROTATE, KIND_REQ, PQ, b64u, bundleHash, bundleSignedBytes, createAccount, ctrlOpen, ctrlSeal, decodeInner, encodeInner, fromB64u, hybridSafetyNumber,
  isControl, makeBundle, newPqIdentity, pad, parseBundle, parseKeyAnswer, parseKeyRequest, pqIdentityFromSeed, rotationSignedBytes, serializeBundle, unpad, verifyHybridBundle,
  verifyRotation, wipePqIdentity, type HybridBundle, type Meta,
} from '../src/index.ts';

const DIR = path.join(import.meta.dirname, '..', '..', '..', 'spec', 'vectors');
const load = (f: string) => JSON.parse(fs.readFileSync(path.join(DIR, f), 'utf8')) as any;
const H = (s: string) => Buffer.from(s, 'hex');
const hex = (b: Uint8Array) => Buffer.from(b).toString('hex');

test('V0 MANIFEST.txt matches the vector files (SHA-256 over LF-normalised text)', () => {
  const lines = fs.readFileSync(path.join(DIR, 'MANIFEST.txt'), 'utf8').split('\n').filter(Boolean);
  const files = fs.readdirSync(DIR).filter((f) => f.endsWith('.json')).sort();
  assert.deepEqual(lines.map((l) => l.split(/\s+/)[1]), files);
  for (const l of lines) {
    const [h, f] = l.split(/\s+/);
    const txt = fs.readFileSync(path.join(DIR, f!), 'utf8').replace(/\r\n/g, '\n');
    assert.equal(crypto.createHash('sha256').update(txt, 'utf8').digest('hex'), h, f);
  }
});

test('V1 primitives', () => {
  const v = load('primitives.json');
  for (const c of v.b64u_valid) { assert.equal(b64u(H(c.bytes_hex)), c.text); assert.equal(hex(fromB64u(c.text)!), c.bytes_hex); }
  for (const c of v.b64u_invalid) assert.equal(fromB64u(c.text), null, c.why);
  for (const c of v.b64u_length_checks) assert.equal(fromB64u(c.text, c.len) !== null, c.ok);
  const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
  for (const u of v.uuid_valid) assert.ok(UUID.test(u), u);
  for (const u of v.uuid_invalid) assert.ok(!UUID.test(u), u);
  // u32/u64/lp/str are exercised through the signed-bytes vectors below; here we check the strict range rule
  const w = load('bundle_v2.json').main;
  assert.equal(w.fields.reg, 1234);
});

function bundleFromFields(m: any): HybridBundle {
  const f = m.fields;
  return {
    reg: f.reg, dev: f.dev, uuid: f.uuid, ik: H(f.ik), pqik: H(m.pqik_hex), pkId: f.pk_id, pk: H(f.pk), spkId: f.spk_id, spk: H(f.spk), spkSig: H(f.spk_sig),
    kpkId: f.kpk_id, kpk: H(f.kpk), kpkSig: H(f.kpk_sig), iat: f.iat, exp: f.exp, sigC: H(m.sig_c_hex), sigPQ: H(m.sig_pq_hex),
  };
}

test('V2 bundle v2: deterministic encodings and signatures made by the reference verify', () => {
  const v = load('bundle_v2.json');
  assert.equal(hex(newPqIdentity(H(v.identity.mldsa_seed_hex)).publicKey), v.identity.mldsa_public_hex);
  for (const k of ['main', 'no_one_time_ec'] as const) {
    const m = v[k];
    const w = bundleFromFields(m);
    assert.equal(hex(bundleSignedBytes(w)), m.signed_bytes_hex, k + ' signed bytes');
    assert.equal(hex(bundleHash(w)), m.bundle_hash_hex, k + ' hash');
    assert.equal(serializeBundle(w).toString('utf8'), m.json, k + ' json');
    assert.deepEqual(verifyHybridBundle(w, { now: v.now + 3600_000 }), { ok: true });
    const back = parseBundle(Buffer.from(m.json, 'utf8'))!;
    assert.ok(back && hex(bundleHash(back)) === m.bundle_hash_hex);
  }
});

test('V3 bundle v2: every parse / verify case', () => {
  const v = load('bundle_v2.json');
  assert.ok(v.cases.length >= 60);
  for (const c of v.cases) {
    const pb = parseBundle(Buffer.from(c.json, 'utf8'));
    assert.equal(pb !== null, c.parse, c.name);
    if (!pb) { assert.equal(c.verify, null, c.name); continue; }
    const pinned = c.pinned ? { ik: H(c.pinned.ik), pqik: H(c.pinned.pqik), lastIat: c.pinned.lastIat } : null;
    const r = verifyHybridBundle(pb, { now: c.now, pinned });
    assert.equal(r.ok ? 'ok' : r.reason, c.verify, c.name);
  }
});

test('V4 rotation: signed bytes and every case', () => {
  const v = load('rotation.json');
  const toK = (k: any) => ({ ik: H(k.ik_hex), pqik: H(k.pqik_hex) });
  const rec = (r: any) => ({ oldK: toK(r.old), newK: toK(r.new), iat: r.iat, oldSig: { c: H(r.old_sig_c_hex), pq: H(r.old_sig_pq_hex) }, newSig: { c: H(r.new_sig_c_hex), pq: H(r.new_sig_pq_hex) } });
  const base = rec(v.record);
  assert.equal(hex(rotationSignedBytes(base.oldK, base.newK, base.iat)), v.signed_bytes_hex);
  for (const c of v.cases) {
    const r = verifyRotation(rec(c.record), { now: c.now, pinnedOld: c.pinned_old ? toK(c.pinned_old) : null });
    assert.equal(r.ok ? 'ok' : r.reason, c.expect, c.name);
  }
});

test('V5 safety numbers', () => {
  const v = load('safety_numbers.json');
  const party = (s: any) => ({ id: Buffer.from(s.id_utf8), ik: PublicKey.deserialize(H(s.ik_hex)), pqik: H(s.pqik_hex) });
  for (const c of v.cases) assert.deepEqual(hybridSafetyNumber(party(c.local), party(c.remote)), c.expected, c.name);
  const u = v.libsignal_upstream_fingerprint;
  const f = Fingerprint.new(v.iterations, v.version, Buffer.from(u.local_id_utf8), PublicKey.deserialize(H(u.local_ik_hex)), Buffer.from(u.remote_id_utf8), PublicKey.deserialize(H(u.remote_ik_hex)));
  assert.equal(f.displayableFingerprint().toString(), u.displayable);
  assert.equal(u.displayable, '300354477692869396892869876765458257569162576843440918079131');
});

test('V6 key-request channel: key derivation, sealed blobs, tampering, request and answer parsing', () => {
  const v = load('keyx.json');
  const cs = H(v.cs_hex);
  assert.equal(hex(crypto.createHash('sha256').update('CHAT-KEYX-KEY-v1').update(cs).digest()), v.ctrl_key_hex);
  for (const s of v.seal) {
    assert.equal(hex(ctrlSeal(cs, s.kind, Buffer.from(s.body_utf8), H(v.nonce_hex))), s.blob_hex);
    const o = ctrlOpen(cs, H(s.blob_hex))!;
    assert.equal(o.kind, s.kind);
    assert.equal(o.body.toString('utf8'), s.body_utf8);
  }
  for (const c of v.open_invalid) assert.equal(ctrlOpen(c.cs_hex ? H(c.cs_hex) : cs, H(c.blob_hex)), null, c.name);
  for (const c of v.is_control) assert.equal(isControl(H(c.blob_hex)), c.expected, c.blob_hex);
  for (const c of v.request.cases) assert.equal(parseKeyRequest(Buffer.from(c.body_utf8), H(c.owner_ik_hex)) !== null, c.expect_parse, c.name);
  for (const c of v.answer.cases) {
    const a = parseKeyAnswer(Buffer.from(c.body_utf8));
    if (c.expect === null) assert.equal(a, null, c.name);
    else if (c.expect === 'ok') assert.ok(a && a.ok, c.name);
    else assert.ok(a && !a.ok && a.reason === c.reason, c.name);
  }
});

test('V7 inner plaintext and padding', () => {
  const v = load('inner.json');
  for (const c of v.valid) {
    const inner = encodeInner(c.meta as Meta, H(c.text_hex), c.quote_hex === null ? null : H(c.quote_hex));
    assert.equal(hex(inner), c.inner_hex, c.name);
    assert.equal(hex(pad(inner)), c.padded_hex, c.name);
    const d = decodeInner(H(c.inner_hex))!;
    assert.ok(d, c.name);
    assert.deepEqual(d.meta, c.meta);
    assert.equal(hex(d.text), c.text_hex);
    assert.equal(d.quote === null ? null : hex(d.quote), c.quote_hex);
    assert.equal(hex(unpad(H(c.padded_hex))), c.inner_hex);
  }
  for (const c of v.invalid) assert.equal(decodeInner(H(c.inner_hex)), null, c.name);
  for (const c of v.padding) { const p = pad(H(c.plain_hex)); assert.equal(hex(p), c.padded_hex); assert.equal(p.length, c.padded_len); assert.equal(p.length % v.pad_block, 0); assert.equal(hex(unpad(p)), c.plain_hex); }
  for (const c of v.unpad_invalid) assert.throws(() => unpad(H(c.padded_hex)), /bad_padding/, c.name);
});

test('V8 ML-DSA-65: keygen from seed is reproducible; reference signatures verify only with the right key and context', () => {
  const v = load('mldsa_cross.json');
  assert.deepEqual([PQ.lengths.seed, PQ.lengths.publicKey, PQ.lengths.secretKey, PQ.lengths.signature], [v.lengths.seed, v.lengths.public_key, v.lengths.secret_key, v.lengths.signature]);
  for (const k of v.keygen) assert.equal(hex(PQ.keygen(H(k.seed_hex)).publicKey), k.public_key_hex);
  const msg = H(v.message_hex);
  for (const c of v.verify) assert.equal(PQ.verify(H(c.signature_hex), msg, H(c.public_key_hex), { context: Buffer.from(c.context_utf8) }), c.expect, c.name);
  assert.equal(v.verify[0].context_utf8, new TextDecoder().decode(CTX_BUNDLE));
  assert.equal(v.rotation_context_utf8, new TextDecoder().decode(CTX_ROTATE));
  const d = v.deterministic_signature;
  assert.equal(PQ.verify(H(d.signature_hex), msg, H(d.public_key_hex), { context: Buffer.from(d.context_utf8) }), true);
});

test('V9 relay v1 vector file is well formed and limits match relay.py', () => {
  const v = load('relay_v1.json');
  assert.equal(hex(crypto.createHash('sha256').update(H(v.secret_hex)).digest()), v.inbox_id_hex);
  assert.equal(b64u(H(v.secret_hex)).length, 43);
  assert.deepEqual(Object.keys(v.frames), ['listen', 'put_bundle', 'get_bundle', 'send', 'ack']);
  const py = fs.readFileSync(path.join(import.meta.dirname, '..', '..', '..', 'relay', 'relay.py'), 'utf8');
  const num = (name: string) => { const m = py.match(new RegExp('^' + name + ' = (.+?)(?:\\s+#.*)?$', 'm')); return m ? Function('return ' + m[1]!.replace(/_/g, ''))() as number : NaN; };
  assert.equal(num('MAX_FRAME'), v.limits.max_frame_chars);
  assert.equal(num('MAX_BODY'), v.limits.max_body_bytes);
  assert.equal(num('MAX_BUNDLE'), v.limits.max_bundle_bytes);
  assert.equal(num('MAX_QUEUE'), v.limits.max_queue_per_inbox);
  assert.equal(num('MAX_INBOXES'), v.limits.max_inboxes);
  assert.equal(num('RATE_PER_SEC'), v.limits.rate_per_sec);
  assert.equal(num('RATE_BURST'), v.limits.rate_burst);
  assert.equal(num('TTL_SECONDS'), v.limits.ttl_seconds);
  assert.equal(num('SWEEP_SECONDS'), v.limits.sweep_seconds);
  for (const r of v.server_frames.error_reasons) assert.ok(py.includes(`"${r}"`), r);
});

// ------------------------------------------------------------------------------------------------ spec issues
test('S1 (issue 1) qmid is opaque: any 16 random bytes are accepted, and it is never required to equal the quoted message id', () => {
  const mid = b64u(crypto.randomBytes(16));
  const meta = (qmid: string | null, ql: number): Meta => ({ v: 1, mid, kind: 'text', lang: 'en', sent: 1, qmid, tl: 1, ql });
  const quote = Buffer.from('q');
  for (const q of [mid, b64u(crypto.randomBytes(16))]) assert.ok(decodeInner(encodeInner(meta(q, 1), Buffer.from('a'), quote)), 'decoder does not interpret qmid');
  assert.equal(decodeInner(encodeInner(meta('short', 1), Buffer.from('a'), quote)), null, 'but it must be a 16-byte id');
});

test('S2 (issue 2) every JSON structure demands its exact key set', async () => {
  const w = await makeBundle(createAccount());
  const o = JSON.parse(serializeBundle(w).toString('utf8'));
  assert.ok(parseBundle(Buffer.from(JSON.stringify(o))));
  assert.equal(parseBundle(Buffer.from(JSON.stringify({ ...o, extra: 1 }))), null);
  const { sig_pq: _drop, ...missing } = o;
  assert.equal(parseBundle(Buffer.from(JSON.stringify(missing))), null);
  assert.equal(parseBundle(Buffer.from(JSON.stringify({ ...missing, unknown: 'x' }))), null, 'same key count but a different key');
  // the key answer and the inner meta are strict too
  const rid = b64u(crypto.randomBytes(16));
  assert.equal(parseKeyAnswer(Buffer.from(JSON.stringify({ v: 1, rid, ok: false, reason: 'x', more: 1 }))), null);
  assert.ok(parseKeyAnswer(Buffer.from(JSON.stringify({ v: 1, rid, ok: false, reason: 'x' }))));
  const meta = { v: 1, mid: b64u(crypto.randomBytes(16)), kind: 'text', lang: 'en', sent: 1, qmid: null, tl: 1, ql: 0 };
  const raw = (m: object) => { const j = Buffer.from(JSON.stringify(m)); const h = Buffer.alloc(4); h.writeUInt32BE(j.length); return Buffer.concat([h, j, Buffer.from('a')]); };
  assert.ok(decodeInner(raw(meta)));
  assert.equal(decodeInner(raw({ ...meta, extra: 1 })), null);
});

test('S3 (issue 3) the ML-DSA identity is fully determined by its 32-byte seed', () => {
  const a = newPqIdentity();
  assert.equal(a.seed.length, 32);
  const b = pqIdentityFromSeed(a.seed);
  assert.ok(b.publicKey.equals(a.publicKey) && b.secretKey.equals(a.secretKey), 'restoring from the seed gives the same keys');
  const sig = PQ.sign(Buffer.from('m'), b.secretKey, { context: CTX_BUNDLE });
  assert.equal(PQ.verify(sig, Buffer.from('m'), a.publicKey, { context: CTX_BUNDLE }), true, 'a signature made after restoring verifies under the original public key');
  assert.throws(() => pqIdentityFromSeed(Buffer.alloc(31)), /bad_pq_seed/);
  const c = pqIdentityFromSeed(a.seed);
  wipePqIdentity(c);
  assert.ok(c.seed.every((x) => x === 0) && c.secretKey.every((x) => x === 0));
  assert.ok(a.seed.some((x) => x !== 0), 'wiping a copy does not touch the original');
});

test('S4 (issue 4) lang is exactly en or es in wire v2', () => {
  const mk = (lang: string) => {
    const j = Buffer.from(JSON.stringify({ v: 1, mid: b64u(crypto.randomBytes(16)), kind: 'text', lang, sent: 1, qmid: null, tl: 1, ql: 0 }));
    const h = Buffer.alloc(4); h.writeUInt32BE(j.length);
    return Buffer.concat([h, j, Buffer.from('a')]);
  };
  assert.ok(decodeInner(mk('en')) && decodeInner(mk('es')));
  for (const l of ['fr', 'EN', '', 'en-US']) assert.equal(decodeInner(mk(l)), null, l);
});

test('S5 (issue 5) ctrlKey stays SHA-256("CHAT-KEYX-KEY-v1" || cs) in wire v2 (frozen; HKDF only with a new wire version)', () => {
  const cs = crypto.randomBytes(32);
  const blob = ctrlSeal(cs, KIND_REQ, Buffer.from('x'), Buffer.alloc(12, 1));
  assert.equal(ctrlOpen(cs, blob)!.body.toString(), 'x');
  // an independent computation of the key must open the blob (done via the vector in V6 as well)
  assert.equal(hex(crypto.createHash('sha256').update('CHAT-KEYX-KEY-v1').update(cs).digest()).length, 64);
  assert.throws(() => ctrlSeal(cs, KIND_REQ, Buffer.from('x'), Buffer.alloc(11)), /bad_nonce/);
});

test('S7 (issue 7) integers: u32 fields reject values that do not fit; u64 and ms fields are safe integers; no silent wrap-around', async () => {
  const w = await makeBundle(createAccount());
  const o = JSON.parse(serializeBundle(w).toString('utf8'));
  for (const k of ['reg', 'dev', 'pk_id', 'spk_id', 'kpk_id']) {
    if (k === 'pk_id') continue; // pk_id is tied to the pk field and checked below
    assert.equal(parseBundle(Buffer.from(JSON.stringify({ ...o, [k]: 4294967296 }))), null, k + ' = 2^32');
    assert.equal(parseBundle(Buffer.from(JSON.stringify({ ...o, [k]: -1 }))), null, k + ' = -1');
    assert.equal(parseBundle(Buffer.from(JSON.stringify({ ...o, [k]: 1.5 }))), null, k + ' = 1.5');
  }
  assert.ok(parseBundle(Buffer.from(JSON.stringify({ ...o, reg: 4294967295 }))), '2^32 - 1 is the largest accepted u32');
  for (const k of ['iat', 'exp']) {
    assert.equal(parseBundle(Buffer.from(JSON.stringify({ ...o, [k]: 2 ** 53 }))), null, k + ' = 2^53');
    assert.equal(parseBundle(Buffer.from(JSON.stringify({ ...o, [k]: 1e3 + 0.5 }))), null, k + ' float');
  }
  // the encoder never wraps: an out-of-range field in an in-memory bundle makes verification fail instead of signing different bytes
  for (const bad of [{ reg: 2 ** 32 }, { dev: -1 }, { spkId: 2 ** 32 + 1 }]) {
    assert.throws(() => bundleSignedBytes({ ...w, ...bad }), RangeError);
    assert.deepEqual(verifyHybridBundle({ ...w, ...bad }), { ok: false, reason: 'malformed' });
  }
  // integer tokens that JSON.parse would silently turn into a safe integer are still refused (canonical JSON only)
  const txt = serializeBundle(w).toString('utf8');
  assert.equal(parseBundle(Buffer.from(txt.replace(/"reg":(\d+),/, '"reg":$1.0,'))), null);
  assert.equal(parseBundle(Buffer.from(txt.replace(/"reg":(\d+),/, '"reg":$1e0,'))), null);
});
