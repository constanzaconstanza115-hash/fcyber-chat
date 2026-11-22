// Generates the shared conformance vectors in spec/vectors/*.json (wire v2). TypeScript is the reference implementation.
//   node scripts/gen-vectors.ts            writes only files that do not exist yet
//   node scripts/gen-vectors.ts --force    rewrites everything (signatures are randomized, so every signed value changes)
// Everything that is deterministic (encodings, hashes, safety numbers, sealed control blobs, ML-DSA public keys) is reproducible
// from the fixed seeds below. Signatures from libsignal (XEdDSA) and ML-DSA (hedged) are randomized: the committed files hold
// ONE set of signatures and every implementation must VERIFY them; no implementation is asked to reproduce them.
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { Fingerprint, IdentityKeyPair, KEMKeyPair, PrivateKey, PublicKey } from '@signalapp/libsignal-client';
import {
  CTX_BUNDLE, CTX_ROTATE, KIND_REQ, KIND_RSP, PQ, b64u, bundleHash, bundleSignedBytes, buildKeyAnswer, ctrlSeal, encodeInner, fromB64u, hybridSafetyNumber,
  keyRequestSignedBytes, pad, parseBundle, pqIdentityFromSeed, rotationSignedBytes, serializeBundle, signHybridBundle, signRotation, verifyHybridBundle,
  type HybridBundle, type HybridIdentity, type Meta,
} from '@chat/protocol';
import { buildQr } from '../packages/client/src/qr.ts';

const OUT = path.join(path.dirname(fileURLToPath(import.meta.url)), '..', 'spec', 'vectors');
const force = process.argv.includes('--force');
const sha = (s: string) => crypto.createHash('sha256').update(s).digest();
const hex = (b: Uint8Array) => Buffer.from(b).toString('hex');
const H = (s: string) => Buffer.from(s, 'hex');

const NOW = 1_800_000_000_000; // fixed "current time" used by all vectors
const HOUR = 3_600_000, DAY = 24 * HOUR;

function ident(name: string): { id: HybridIdentity; privHex: string; seedHex: string; uuid: string } {
  const priv = PrivateKey.deserialize(sha('vector-classical-' + name));
  const seed = sha('vector-mldsa-' + name);
  const classical = new IdentityKeyPair(priv.getPublicKey(), priv);
  const u = hex(sha('vector-uuid-' + name).subarray(0, 16));
  const uuid = `${u.slice(0, 8)}-${u.slice(8, 12)}-${u.slice(12, 16)}-${u.slice(16, 20)}-${u.slice(20, 32)}`;
  return { id: { classical, pq: pqIdentityFromSeed(seed) }, privHex: hex(priv.serialize()), seedHex: hex(seed), uuid };
}
const A = ident('alice'), B = ident('bob'), C = ident('carol');

function parts(tag: string, withOneTime = true, kem?: KEMKeyPair) {
  const k = kem ?? KEMKeyPair.generate();
  const pk = PrivateKey.deserialize(sha('vector-pk-' + tag)).getPublicKey().serialize();
  const spkPriv = PrivateKey.deserialize(sha('vector-spk-' + tag));
  return {
    ids: { pk: withOneTime ? 7 : 0, spk: 3, kpk: 5 },
    pk: withOneTime ? pk : new Uint8Array(0),
    spk: spkPriv.getPublicKey().serialize(), spkSig: A.id.classical.privateKey.sign(spkPriv.getPublicKey().serialize()),
    kpk: k.getPublicKey().serialize(), kpkSig: A.id.classical.privateKey.sign(k.getPublicKey().serialize()),
  };
}
const bundleHex = (w: HybridBundle) => ({
  reg: w.reg, dev: w.dev, uuid: w.uuid, ik: hex(w.ik), pqik_sha256: hex(crypto.createHash('sha256').update(w.pqik).digest()),
  pk_id: w.pkId, pk: hex(w.pk), spk_id: w.spkId, spk: hex(w.spk), spk_sig: hex(w.spkSig), kpk_id: w.kpkId, kpk: hex(w.kpk), kpk_sig: hex(w.kpkSig), iat: w.iat, exp: w.exp,
});

const files: Record<string, unknown> = {};

// ------------------------------------------------------------------------------------------------ primitives
{
  const u32 = (n: number) => { const b = Buffer.alloc(4); b.writeUInt32BE(n); return hex(b); };
  const u64 = (n: bigint) => { const b = Buffer.alloc(8); b.writeBigUInt64BE(n); return hex(b); };
  const lp = (b: Uint8Array) => hex(Buffer.concat([Buffer.from(u32(b.length), 'hex'), b]));
  files['primitives.json'] = {
    description: 'W1 primitives. b64u_valid: bytes <-> canonical text. b64u_invalid: must be rejected. u32/u64 big-endian. lp = u32(len) || bytes. str = lp(utf8).',
    b64u_valid: [[], [0], [255], [0, 1], [0, 1, 2], [250, 251, 252, 253], Array.from({ length: 33 }, (_, i) => (i * 7) % 256)].map((a) => ({ bytes_hex: hex(Buffer.from(a)), text: b64u(Buffer.from(a)) })),
    b64u_invalid: [
      { text: 'AA==', why: 'padding' }, { text: 'AA=', why: 'padding' }, { text: 'AB', why: 'non-canonical trailing bits (decodes to 00 but the canonical text is AA)' },
      { text: 'A', why: 'impossible length' }, { text: '+/+/', why: 'standard alphabet' }, { text: 'AA AA', why: 'whitespace' }, { text: 'AAAA\n', why: 'trailing newline' },
      { text: 'AAA/', why: 'standard alphabet char' }, { text: 'éAAA', why: 'non-ascii' },
    ],
    b64u_length_checks: [{ text: b64u(Buffer.alloc(32)), len: 32, ok: true }, { text: b64u(Buffer.alloc(32)), len: 33, ok: false }, { text: '', len: 0, ok: true }, { text: '', len: 1, ok: false }],
    u32: [0, 1, 255, 256, 65535, 65536, 0x7fffffff, 0x80000000, 0xffffffff].map((n) => ({ value: n, hex: u32(n) })),
    u32_out_of_range: [-1, 4294967296, 1.5, 9007199254740992],
    u64: ['0', '1', '4294967295', '4294967296', '1800000000000', '9007199254740991'].map((s) => ({ value: s, hex: u64(BigInt(s)) })),
    lp: [[], [1], [1, 2, 3]].map((a) => ({ bytes_hex: hex(Buffer.from(a)), hex: lp(Buffer.from(a)) })),
    str: ['', 'CHAT-HYBRID-BUNDLE-v2', 'café \u{1F600}'].map((s) => ({ text: s, hex: lp(Buffer.from(s, 'utf8')) })),
    uuid_valid: [A.uuid, '00000000-0000-0000-0000-000000000000', 'ffffffff-ffff-ffff-ffff-ffffffffffff'],
    uuid_invalid: ['', A.uuid.toUpperCase(), A.uuid.replace(/-/g, ''), A.uuid + '0', ' ' + A.uuid, 'g' + A.uuid.slice(1), A.uuid.slice(0, 35) + 'G'],
    alias_valid: ['a', 'bob', 'x'.repeat(32), 'José \u{1F600}', 'two words'],
    alias_invalid: ['', ' a', 'a ', 'x'.repeat(33), 'a\u0000b', 'a\nb', 'a‎b', 'a b'],
    alias_note: 'Length counts UTF-16 code units (JavaScript .length). Control and format characters (Unicode category C*) plus U+2028/U+2029 are rejected; leading/trailing whitespace is rejected (trim() must not change the string).',
  };
}

// ------------------------------------------------------------------------------------------------ bundle_v2
let mainBundle!: HybridBundle;
{
  const kem = KEMKeyPair.generate();
  const p = parts('a', true, kem);
  const sign = (o: { now?: number; ttlMs?: number; pp?: ReturnType<typeof parts>; reg?: number } = {}) =>
    signHybridBundle(A.id, o.pp ?? p, { now: o.now ?? NOW, ttlMs: o.ttlMs ?? DAY, reg: o.reg ?? 1234, dev: 1, uuid: A.uuid });
  const w = sign(); mainBundle = w;
  const wNoOt = sign({ pp: parts('a', false, kem) });
  const json = (x: HybridBundle) => serializeBundle(x).toString('utf8');
  const obj = (x: HybridBundle) => JSON.parse(json(x)) as Record<string, unknown>;
  const flip = (s: string) => { const b = fromB64u(s)!; b[Math.floor(b.length / 2)]! ^= 1; return b64u(b); };
  const pinned = { ik: hex(w.ik), pqik: hex(w.pqik) };
  type Case = { name: string; json: string; now: number; pinned: { ik: string; pqik: string; lastIat?: number } | null; parse: boolean; verify: string | null };
  const cases: Case[] = [];
  const add = (name: string, js: string, parse: boolean, verify: string | null, extra: { now?: number; pinned?: Case['pinned'] } = {}) => {
    cases.push({ name, json: js, now: extra.now ?? NOW + HOUR, pinned: extra.pinned ?? null, parse, verify });
  };
  const mut = (name: string, f: (o: Record<string, unknown>) => void, parse: boolean, verify: string | null, extra: { now?: number; pinned?: Case['pinned'] } = {}) => {
    const o = obj(w); f(o); add(name, JSON.stringify(o), parse, verify, extra);
  };
  add('valid', json(w), true, 'ok');
  add('valid, no one-time EC prekey (pk empty, pk_id 0)', json(wNoOt), true, 'ok');
  add('valid with matching pinned identity and older lastIat', json(w), true, 'ok', { pinned: { ...pinned, lastIat: NOW - 1 } });
  add('valid with lastIat equal to iat', json(w), true, 'ok', { pinned: { ...pinned, lastIat: NOW } });
  // tampering with each signed field keeps the shape valid but breaks the signatures
  mut('reg + 1', (o) => { o.reg = (o.reg as number) + 1; }, true, 'bad_signature');
  mut('dev + 1', (o) => { o.dev = (o.dev as number) + 1; }, true, 'bad_signature');
  mut('uuid changed', (o) => { o.uuid = B.uuid; }, true, 'bad_signature');
  mut('ik replaced by another valid-length key', (o) => { o.ik = b64u(B.id.classical.publicKey.serialize()); }, true, 'bad_signature');
  mut('pqik one bit flipped', (o) => { o.pqik = flip(o.pqik as string); }, true, 'bad_signature');
  mut('pk_id + 1', (o) => { o.pk_id = (o.pk_id as number) + 1; }, true, 'bad_signature');
  mut('pk flipped', (o) => { o.pk = flip(o.pk as string); }, true, 'bad_signature');
  mut('spk_id + 1', (o) => { o.spk_id = (o.spk_id as number) + 1; }, true, 'bad_signature');
  mut('spk flipped', (o) => { o.spk = flip(o.spk as string); }, true, 'bad_signature');
  mut('spk_sig flipped', (o) => { o.spk_sig = flip(o.spk_sig as string); }, true, 'bad_signature');
  mut('kpk_id + 1', (o) => { o.kpk_id = (o.kpk_id as number) + 1; }, true, 'bad_signature');
  mut('kpk flipped', (o) => { o.kpk = flip(o.kpk as string); }, true, 'bad_signature');
  mut('kpk_sig flipped', (o) => { o.kpk_sig = flip(o.kpk_sig as string); }, true, 'bad_signature');
  mut('iat + 1', (o) => { o.iat = (o.iat as number) + 1; }, true, 'bad_signature');
  mut('exp + 1', (o) => { o.exp = (o.exp as number) + 1; }, true, 'bad_signature');
  mut('sig_c flipped', (o) => { o.sig_c = flip(o.sig_c as string); }, true, 'bad_signature');
  mut('sig_pq flipped', (o) => { o.sig_pq = flip(o.sig_pq as string); }, true, 'bad_signature');
  mut('sig_pq taken from another bundle of the same identity', (o) => { o.sig_pq = b64u(sign({ now: NOW + 5 }).sigPQ); }, true, 'bad_signature');
  // identity and window policy
  add('pinned ik differs', json(w), true, 'identity_mismatch', { pinned: { ik: hex(B.id.classical.publicKey.serialize()), pqik: pinned.pqik } });
  add('pinned pqik differs', json(w), true, 'identity_mismatch', { pinned: { ik: pinned.ik, pqik: hex(B.id.pq.publicKey) } });
  add('rollback: iat older than pinned lastIat', json(w), true, 'rollback', { pinned: { ...pinned, lastIat: NOW + 1 } });
  add('expired (now == exp)', json(w), true, 'expired', { now: NOW + DAY });
  add('expired (now after exp)', json(w), true, 'expired', { now: NOW + DAY + 1 });
  add('valid one ms before exp', json(w), true, 'ok', { now: NOW + DAY - 1 });
  add('not yet valid: iat more than 5 minutes ahead', json(w), true, 'not_yet_valid', { now: NOW - 5 * 60_000 - 1 });
  add('valid: iat exactly 5 minutes ahead', json(w), true, 'ok', { now: NOW - 5 * 60_000 });
  add('lifetime exactly 7 days is accepted', json(sign({ ttlMs: 7 * DAY })), true, 'ok');
  add('lifetime 7 days + 1 ms is refused', json(sign({ ttlMs: 7 * DAY + 1 })), true, 'bad_validity_window');
  add('exp == iat is refused', json(sign({ ttlMs: 0 })), true, 'bad_validity_window');
  // shape violations: parse must return null
  const bad = (name: string, f: (o: Record<string, unknown>) => void) => mut(name, f, false, null);
  bad('v is 3', (o) => { o.v = 3; });
  bad('v is "2" (string)', (o) => { o.v = '2'; });
  bad('extra unknown key', (o) => { o.extra = 1; });
  bad('missing key sig_pq', (o) => { delete o.sig_pq; });
  bad('missing key kpk_sig', (o) => { delete o.kpk_sig; });
  bad('uuid upper case', (o) => { o.uuid = A.uuid.toUpperCase(); });
  bad('uuid malformed', (o) => { o.uuid = 'nope'; });
  bad('ik 32 bytes', (o) => { o.ik = b64u(Buffer.alloc(32, 5)); });
  bad('pqik 1951 bytes', (o) => { o.pqik = b64u(Buffer.alloc(1951, 5)); });
  bad('sig_pq 3308 bytes', (o) => { o.sig_pq = b64u(Buffer.alloc(3308, 5)); });
  bad('sig_c empty', (o) => { o.sig_c = ''; });
  bad('sig_c 63 bytes', (o) => { o.sig_c = b64u(Buffer.alloc(63, 5)); });
  bad('spk 32 bytes', (o) => { o.spk = b64u(Buffer.alloc(32, 5)); });
  bad('kpk 1568 bytes', (o) => { o.kpk = b64u(Buffer.alloc(1568, 5)); });
  bad('pk 32 bytes', (o) => { o.pk = b64u(Buffer.alloc(32, 5)); });
  bad('padding character in ik', (o) => { o.ik = (o.ik as string) + '='; });
  bad('standard base64 alphabet in kpk', (o) => { o.kpk = 'A+/A'; });
  bad('reg is a string', (o) => { o.reg = '1'; });
  bad('reg is 2^32 (does not fit u32)', (o) => { o.reg = 4294967296; });
  bad('spk_id is 2^32', (o) => { o.spk_id = 4294967296; });
  bad('iat is negative', (o) => { o.iat = -1; });
  bad('iat is 2^53 (not a safe integer)', (o) => { o.iat = 9007199254740992; });
  bad('iat is a float', (o) => { o.iat = 1.5; });
  bad('pk empty but pk_id != 0', (o) => { o.pk = ''; });
  bad('pk present but pk_id == 0', (o) => { o.pk_id = 0; });
  bad('exp is null', (o) => { o.exp = null; });
  const j = json(w);
  add('JSON with whitespace (not canonical)', j.replace('{"v":2,', '{ "v": 2,'), false, null);
  add('JSON with reordered keys (not canonical)', JSON.stringify(Object.fromEntries(Object.entries(obj(w)).reverse())), false, null);
  add('JSON with a duplicate key (not canonical)', j.replace('"dev":1,', '"dev":1,"dev":1,'), false, null);
  add('integer written as 1234.0 (not canonical)', j.replace('"reg":1234,', '"reg":1234.0,'), false, null);
  add('integer written with exponent (not canonical)', j.replace('"reg":1234,', '"reg":1.234e3,'), false, null);
  add('not JSON', 'not json', false, null);
  add('empty object', '{}', false, null);
  add('array', '[]', false, null);
  add('over 32 KiB', j + ' '.repeat(32 * 1024), false, null);
  // self-check against the reference implementation
  for (const c of cases) {
    const pb = parseBundle(Buffer.from(c.json, 'utf8'));
    if ((pb !== null) !== c.parse) throw new Error('generator self-check (parse): ' + c.name);
    if (pb) {
      const v = verifyHybridBundle(pb, { now: c.now, pinned: c.pinned ? { ik: H(c.pinned.ik), pqik: H(c.pinned.pqik), lastIat: c.pinned.lastIat } : null });
      const got = v.ok ? 'ok' : v.reason;
      if (got !== c.verify) throw new Error(`generator self-check (verify): ${c.name}: ${got}`);
    }
  }
  files['bundle_v2.json'] = {
    description: 'W2-W5. signed_bytes_hex, json and bundle_hash_hex are deterministic encodings of the fields (an implementation must reproduce them from `fields` + pqik_hex). The signatures are randomized and were made by the TypeScript reference; implementations only VERIFY them. `cases` lists bundle JSON documents (exact UTF-8 bytes) with the expected parse result (parse=false: parseBundle returns null) and the expected verifyHybridBundle outcome at time `now` (ms). `pinned` = identity stored by the verifier (hex of the full ik, full pqik, optional lastIat).',
    identity: { uuid: A.uuid, classical_private_hex: A.privHex, classical_public_hex: hex(A.id.classical.publicKey.serialize()), mldsa_seed_hex: A.seedHex, mldsa_public_hex: hex(A.id.pq.publicKey) },
    context_strings: { bundle: 'chat-v1/bundle', rotation: 'chat-v1/identity-rotation' },
    now: NOW,
    main: {
      fields: bundleHex(w), pqik_hex: hex(w.pqik), signed_bytes_hex: hex(bundleSignedBytes(w)), sig_c_hex: hex(w.sigC), sig_pq_hex: hex(w.sigPQ),
      bundle_hash_hex: hex(bundleHash(w)), json: json(w),
    },
    no_one_time_ec: { fields: bundleHex(wNoOt), pqik_hex: hex(wNoOt.pqik), signed_bytes_hex: hex(bundleSignedBytes(wNoOt)), sig_c_hex: hex(wNoOt.sigC), sig_pq_hex: hex(wNoOt.sigPQ), bundle_hash_hex: hex(bundleHash(wNoOt)), json: json(wNoOt) },
    cases,
  };
}

// ------------------------------------------------------------------------------------------------ rotation
{
  const r = signRotation(A.id, B.id, NOW);
  const k = (x: { ik: Uint8Array; pqik: Uint8Array }) => ({ ik_hex: hex(x.ik), pqik_hex: hex(x.pqik) });
  const rec = (x: typeof r) => ({ old: k(x.oldK), new: k(x.newK), iat: x.iat, old_sig_c_hex: hex(x.oldSig.c), old_sig_pq_hex: hex(x.oldSig.pq), new_sig_c_hex: hex(x.newSig.c), new_sig_pq_hex: hex(x.newSig.pq) });
  const fl = (b: Uint8Array) => { const c = Buffer.from(b); c[Math.floor(c.length / 2)]! ^= 1; return c; };
  const cases: unknown[] = [];
  const add = (name: string, rr: ReturnType<typeof rec>, expect: string, o: { now?: number; pinnedOld?: boolean | 'other' } = {}) => {
    cases.push({ name, record: rr, now: o.now ?? NOW + HOUR, pinned_old: o.pinnedOld === 'other' ? k({ ik: B.id.classical.publicKey.serialize(), pqik: B.id.pq.publicKey }) : o.pinnedOld ? k(r.oldK) : null, expect });
  };
  const base = rec(r);
  add('valid', base, 'ok'); add('valid with pinned old identity', base, 'ok', { pinnedOld: true });
  add('pinned old identity differs', base, 'old_identity_mismatch', { pinnedOld: 'other' });
  add('age exactly 30 days', base, 'ok', { now: NOW + 30 * DAY });
  add('age 30 days + 1 ms', base, 'expired', { now: NOW + 30 * DAY + 1 });
  add('iat 5 minutes in the future', base, 'ok', { now: NOW - 5 * 60_000 });
  add('iat more than 5 minutes in the future', base, 'not_yet_valid', { now: NOW - 5 * 60_000 - 1 });
  for (const f of ['old_sig_c_hex', 'old_sig_pq_hex', 'new_sig_c_hex', 'new_sig_pq_hex'] as const) add(`${f} flipped`, { ...base, [f]: hex(fl(H(base[f]))) }, 'bad_signature');
  add('iat changed after signing', { ...base, iat: base.iat + 1 }, 'bad_signature');
  add('old and new keys swapped', { ...base, old: base.new, new: base.old }, 'bad_signature');
  add('old signatures replaced by the new key signatures', { ...base, old_sig_c_hex: base.new_sig_c_hex, old_sig_pq_hex: base.new_sig_pq_hex }, 'bad_signature');
  files['rotation.json'] = {
    description: 'W6. A rotation has no JSON wire form in wire v2; the record is its logical content. signed_bytes_hex is deterministic; the four signatures are randomized (verify-only). Old AND new identity both sign the same bytes: classical with the libsignal identity key, PQ with ML-DSA-65 context chat-v1/identity-rotation. Check order: iat is a safe integer, not more than 5 min in the future, age <= 30 days, pinned old identity, then all four signatures.',
    now: NOW, signed_bytes_hex: hex(rotationSignedBytes(r.oldK, r.newK, NOW)), record: base, cases,
  };
}

// ------------------------------------------------------------------------------------------------ safety numbers
{
  const side = (x: ReturnType<typeof ident>) => ({ id_utf8: x.uuid, ik_hex: hex(x.id.classical.publicKey.serialize()), pqik_hex: hex(x.id.pq.publicKey) });
  const num = (l: ReturnType<typeof ident>, r: ReturnType<typeof ident>, rpq?: Uint8Array) =>
    hybridSafetyNumber({ id: Buffer.from(l.uuid), ik: l.id.classical.publicKey, pqik: l.id.pq.publicKey }, { id: Buffer.from(r.uuid), ik: r.id.classical.publicKey, pqik: rpq ?? r.id.pq.publicKey });
  const c = (name: string, l: ReturnType<typeof ident>, r: ReturnType<typeof ident>, rpq?: Uint8Array) => ({ name, local: side(l), remote: { ...side(r), ...(rpq ? { pqik_hex: hex(rpq) } : {}) }, expected: num(l, r, rpq) });
  const upA = PublicKey.deserialize(H('0506863bc66d02b40d27b8d49ca7c09e9239236f9d7d25d6fcca5ce13c7064d868'));
  const upB = PublicKey.deserialize(H('05f781b6fb32fed9ba1cf2de978d4d5da28dc34046ae814402b5c0dbd96fda907b'));
  files['safety_numbers.json'] = {
    description: 'W7. classical = libsignal Fingerprint(iterations 5200, version 2, localId, localIk, remoteId, remoteIk).displayableFingerprint(); the ids are the UTF-8 bytes of the lower-case uuid string. hybrid = see WIRE_SPEC W7. Both are deterministic. `libsignal_upstream_fingerprint` is the published upstream libsignal vector (e164 identifiers) and shows that 5200 iterations is what upstream uses.',
    iterations: 5200, version: 2,
    cases: [c('alice->bob', A, B), c('bob->alice (same numbers)', B, A), c('alice->carol', A, C), c('alice->bob with a different ML-DSA key for bob', A, B, C.id.pq.publicKey)],
    libsignal_upstream_fingerprint: {
      local_id_utf8: '+14152222222', local_ik_hex: hex(upA.serialize()), remote_id_utf8: '+14153333333', remote_ik_hex: hex(upB.serialize()),
      displayable: Fingerprint.new(5200, 2, Buffer.from('+14152222222'), upA, Buffer.from('+14153333333'), upB).displayableFingerprint().toString(),
    },
  };
}

// ------------------------------------------------------------------------------------------------ qr
{
  const inbox = sha('vector-inbox-alice');
  const cs = sha('vector-cs-alice');
  const q = (alias: string, withCs = true) => buildQr(alias, inbox, mainBundle, withCs ? cs : undefined);
  const qs = q('bob');
  const dec = (t: string) => JSON.parse(Buffer.from(fromB64u(t.slice(6))!).toString('utf8')) as Record<string, unknown>;
  const enc = (o: unknown) => 'CHAT1:' + b64u(Buffer.from(typeof o === 'string' ? o : JSON.stringify(o), 'utf8'));
  const good = dec(qs);
  const without = (k: string) => Object.fromEntries(Object.entries(good).filter(([key]) => key !== k));
  const invalid: { name: string; text: string }[] = [];
  const bad = (name: string, text: string) => invalid.push({ name, text });
  bad('empty', ''); bad('wrong prefix', qs.replace('CHAT1:', 'CHAT2:')); bad('no prefix', qs.slice(6));
  bad('lower-case prefix', qs.replace('CHAT1:', 'chat1:'));
  bad('v is 2', enc({ ...good, v: 2 })); bad('extra key', enc({ ...good, x: 1 })); bad('missing ph', enc(without('ph')));
  bad('missing bh', enc(without('bh')));
  bad('7 keys but no cs (extra key instead)', enc({ ...without('cs'), zz: 'AA' }));
  bad('cs wrong length', enc({ ...good, cs: b64u(Buffer.alloc(31)) })); bad('inbox wrong length', enc({ ...good, inbox: b64u(Buffer.alloc(31)) }));
  bad('ik wrong length', enc({ ...good, ik: b64u(Buffer.alloc(32)) })); bad('ph wrong length', enc({ ...good, ph: b64u(Buffer.alloc(31)) }));
  bad('alias empty', enc({ ...good, alias: '' })); bad('alias 33 chars', enc({ ...good, alias: 'x'.repeat(33) }));
  bad('alias with leading space', enc({ ...good, alias: ' bob' })); bad('alias with newline', enc({ ...good, alias: 'a\nb' }));
  bad('alias not a string', enc({ ...good, alias: 5 }));
  bad('payload not JSON', enc('nope')); bad('payload is an array', enc('[]')); bad('payload padded with =', qs + '=');
  bad('longer than 1000 characters', 'CHAT1:' + 'A'.repeat(1000));
  const against = (name: string, w: HybridBundle) => {
    const o = dec(qs);
    const m = b64u(w.ik) !== o.ik ? 'qr_ik_mismatch' : b64u(crypto.createHash('sha256').update(w.pqik).digest()) !== o.ph ? 'qr_pq_mismatch' : b64u(bundleHash(w)) !== o.bh ? 'qr_hash_mismatch' : null;
    return { name, bundle_json: serializeBundle(w).toString('utf8'), expected: m };
  };
  const other = signHybridBundle(B.id, parts('b'), { now: NOW, reg: 9, uuid: B.uuid });
  const resigned = signHybridBundle(A.id, parts('a'), { now: NOW + 1, reg: 1234, uuid: A.uuid });
  files['qr.json'] = {
    description: 'W8. The QR is built for the bundle of bundle_v2.json `main`. `text` is deterministic given inbox, cs and that bundle. `valid` texts must parse (alias, presence of cs); every `invalid` text must parse to null. `bundle_checks` give the reason code of checkBundleAgainstQr for the QR `text` (null = matches).',
    inbox_hex: hex(inbox), cs_hex: hex(cs), bundle_hash_hex: hex(bundleHash(mainBundle)),
    text: qs,
    valid: [
      { text: qs, alias: 'bob', has_cs: true }, { text: q('bob', false), alias: 'bob', has_cs: false }, { text: q('x'.repeat(32)), alias: 'x'.repeat(32), has_cs: true },
      { text: q('José \u{1F600}'), alias: 'José \u{1F600}', has_cs: true }, { text: ' ' + qs + '\n', alias: 'bob', has_cs: true, note: 'surrounding whitespace is trimmed before parsing' },
    ],
    invalid,
    bundle_checks: [against('same bundle', mainBundle), against('another identity', other), against('same identity re-signed (different bytes)', resigned)],
  };
}

// ------------------------------------------------------------------------------------------------ keyx
{
  const cs = sha('vector-cs-alice');
  const nonce = sha('vector-nonce').subarray(0, 12);
  const ownerIk = A.id.classical.publicKey.serialize();
  const rid = sha('vector-rid').subarray(0, 16);
  const reply = sha('vector-inbox-bob');
  const ts = NOW;
  const sbReq = (r: Uint8Array, t: number, uuid: string, ik: Uint8Array, rep: Uint8Array) => keyRequestSignedBytes(ownerIk, { rid: Buffer.from(r), ts: t, uuid, ik: Buffer.from(ik), reply: Buffer.from(rep) });
  const mk = (o: Record<string, unknown>) => JSON.stringify(o);
  const sig = (b: Uint8Array) => b64u(B.id.classical.privateKey.sign(Buffer.from(b)));
  const bik = B.id.classical.publicKey.serialize();
  const reqObj = { v: 1, rid: b64u(rid), ts, uuid: B.uuid, ik: b64u(bik), reply: b64u(reply), sig: sig(sbReq(rid, ts, B.uuid, bik, reply)) };
  const answerOk = buildKeyAnswer(rid, { bundle: mainBundle }).toString('utf8');
  const answerNo = buildKeyAnswer(rid, { reason: 'stranger_limit' }).toString('utf8');
  const body = Buffer.from(mk(reqObj));
  const sealed = ctrlSeal(cs, KIND_REQ, body, nonce);
  const sealedRsp = ctrlSeal(cs, KIND_RSP, Buffer.from(answerNo), nonce);
  const tamper = (i: number) => { const x = Buffer.from(sealed); x[i]! ^= 1; return hex(x); };
  const flipSig = () => { const s = fromB64u(reqObj.sig)!; s[3]! ^= 1; return b64u(s); };
  const rq = (name: string, o: Record<string, unknown>, ownerHex = hex(ownerIk), expectParse = false) => ({ name, body_utf8: mk(o), owner_ik_hex: ownerHex, expect_parse: expectParse });
  files['keyx.json'] = {
    description: 'W9. ctrl_key_hex, the sealed blobs (fixed nonce) and request_signed_bytes_hex are deterministic. The request signature is randomized (verify-only). Sealing uses AES-256-GCM-SIV (RFC 8452) keyed with ctrl_key, the 2 header bytes as associated data.',
    now: NOW, cs_hex: hex(cs), ctrl_key_hex: hex(crypto.createHash('sha256').update('CHAT-KEYX-KEY-v1').update(cs).digest()), nonce_hex: hex(nonce),
    owner_ik_hex: hex(ownerIk),
    seal: [
      { kind: KIND_REQ, body_utf8: body.toString('utf8'), blob_hex: hex(sealed) },
      { kind: KIND_RSP, body_utf8: answerNo, blob_hex: hex(sealedRsp) },
    ],
    open_invalid: [
      { name: 'ciphertext byte flipped', blob_hex: tamper(20) }, { name: 'tag byte flipped', blob_hex: tamper(sealed.length - 1) }, { name: 'nonce byte flipped', blob_hex: tamper(5) },
      { name: 'kind changed 1 -> 0 (AAD mismatch, unknown kind)', blob_hex: tamper(1) }, { name: 'magic byte changed', blob_hex: tamper(0) },
      { name: 'too short (29 bytes)', blob_hex: hex(sealed.subarray(0, 29)) }, { name: 'unknown kind 3', blob_hex: hex(Buffer.concat([Buffer.from([0xcc, 3]), sealed.subarray(2)])) },
      { name: 'wrong cs', blob_hex: hex(sealed), cs_hex: hex(sha('other-cs')) },
    ],
    is_control: [{ blob_hex: hex(sealed), expected: true }, { blob_hex: '00', expected: false }, { blob_hex: 'cc01', expected: false, note: 'needs more than 2 bytes' }, { blob_hex: 'cc0100', expected: true }, { blob_hex: '0501020304', expected: false }],
    request: {
      signed_bytes_hex: hex(sbReq(rid, ts, B.uuid, bik, reply)), max_age_ms: 60_000, max_future_ms: 300_000,
      cases: [
        rq('valid', reqObj, hex(ownerIk), true),
        rq('valid request presented to a different owner key', reqObj, hex(bik)),
        rq('signature flipped', { ...reqObj, sig: flipSig() }),
        rq('ts changed', { ...reqObj, ts: ts + 1 }),
        rq('extra key', { ...reqObj, x: 1 }),
        rq('v is 2', { ...reqObj, v: 2 }),
        rq('rid 15 bytes', { ...reqObj, rid: b64u(rid.subarray(0, 15)) }),
        rq('reply 31 bytes', { ...reqObj, reply: b64u(reply.subarray(0, 31)) }),
        rq('uuid upper case', { ...reqObj, uuid: B.uuid.toUpperCase() }),
        rq('ts negative', { ...reqObj, ts: -1 }),
      ],
    },
    answer: {
      rid_hex: hex(rid),
      cases: [
        { name: 'ok with bundle', body_utf8: answerOk, expect: 'ok' }, { name: 'refusal', body_utf8: answerNo, expect: 'refused', reason: 'stranger_limit' },
        { name: 'reason longer than 40 chars is cut to 40', body_utf8: mk({ v: 1, rid: b64u(rid), ok: false, reason: 'r'.repeat(60) }), expect: 'refused', reason: 'r'.repeat(40) },
        { name: 'extra key', body_utf8: mk({ v: 1, rid: b64u(rid), ok: false, reason: 'x', more: 1 }), expect: null },
        { name: 'ok true but bundle is not a bundle', body_utf8: mk({ v: 1, rid: b64u(rid), ok: true, bundle: 'AAAA' }), expect: null },
        { name: 'ok is a string', body_utf8: mk({ v: 1, rid: b64u(rid), ok: 'true', reason: 'x' }), expect: null },
        { name: 'rid wrong length', body_utf8: mk({ v: 1, rid: b64u(rid.subarray(1)), ok: false, reason: 'x' }), expect: null },
        { name: 'v is 2', body_utf8: mk({ v: 2, rid: b64u(rid), ok: false, reason: 'x' }), expect: null },
      ],
    },
  };
}

// ------------------------------------------------------------------------------------------------ inner
{
  const meta = (o: Partial<Meta>): Meta => ({ v: 1, mid: b64u(sha('mid1').subarray(0, 16)), kind: 'text', lang: 'en', sent: NOW, qmid: null, tl: 0, ql: 0, ...o });
  const enc = (m: Meta, t: Uint8Array, q: Uint8Array | null) => ({ meta: m, text_hex: hex(t), quote_hex: q ? hex(q) : null, inner_hex: hex(encodeInner(m, t, q)), padded_hex: hex(pad(encodeInner(m, t, q))) });
  const t1 = Buffer.from('hello'), t2 = Buffer.from('answer ñá \u{1F600}'), q1 = Buffer.from('original question');
  const qm = b64u(sha('qmid1').subarray(0, 16));
  const img1 = Buffer.from('fake-jpeg-bytes');
  const voice1 = Buffer.from('fake-aac-bytes');
  const gid1 = b64u(sha('gid1').subarray(0, 16)); // deterministic 16-byte group id for the wire v3 (B.7) group envelope
  const valid = [
    { name: 'text only', ...enc(meta({ tl: t1.length }), t1, null) },
    { name: 'text with quote (qmid is random, not the quoted message id)', ...enc(meta({ tl: t2.length, ql: q1.length, qmid: qm, lang: 'es' }), t2, q1) },
    { name: 'wipe request', ...enc(meta({ kind: 'wipe' }), Buffer.alloc(0), null) },
    { name: 'image, view-once (owner decision 2026-11-09, no quote allowed)', ...enc(meta({ kind: 'image', tl: img1.length }), img1, null) },
    { name: 'voice note, listen-once (owner decision 2026-11-09, no quote allowed)', ...enc(meta({ kind: 'voice', tl: voice1.length }), voice1, null) },
    { name: 'group text (wire v3 group envelope gid+gep, B.7)', ...enc(meta({ tl: t1.length, gid: gid1, gep: 3 }), t1, null) },
    { name: 'group epoch 0 (the first epoch is valid)', ...enc(meta({ tl: t1.length, gid: gid1, gep: 0 }), t1, null) },
    { name: 'group message with a quote (group envelope is orthogonal to quoting)', ...enc(meta({ tl: t2.length, ql: q1.length, qmid: qm, gid: gid1, gep: 7, lang: 'es' }), t2, q1) },
    { name: 'group image (the envelope is orthogonal to kind)', ...enc(meta({ kind: 'image', tl: img1.length, gid: gid1, gep: 2 }), img1, null) },
  ];
  const mkRaw = (metaObj: unknown, text: Buffer = Buffer.alloc(0), quote: Buffer = Buffer.alloc(0), metaLenOverride?: number) => {
    const m = Buffer.from(typeof metaObj === 'string' ? metaObj : JSON.stringify(metaObj));
    const h = Buffer.alloc(4); h.writeUInt32BE(metaLenOverride ?? m.length);
    return hex(Buffer.concat([h, m, text, quote]));
  };
  const good = meta({ tl: 5 });
  const { ql: _ql, ...noQl } = good;
  const invalid = [
    { name: 'empty', inner_hex: '' }, { name: 'shorter than 5 bytes', inner_hex: '00000002' },
    { name: 'metaLen 1', inner_hex: mkRaw('{', t1, undefined, 1) }, { name: 'metaLen 1025', inner_hex: mkRaw({ ...good, pad: 'x'.repeat(1100) }, t1) },
    { name: 'metaLen larger than the buffer', inner_hex: mkRaw(good, t1, undefined, 9999) },
    { name: 'extra key in meta', inner_hex: mkRaw({ ...good, extra: 1 }, t1) }, { name: 'missing key (ql)', inner_hex: mkRaw(noQl, t1) },
    { name: 'v is 2', inner_hex: mkRaw({ ...good, v: 2 }, t1) }, { name: 'kind is "audio" (unknown kind)', inner_hex: mkRaw({ ...good, kind: 'audio' }, t1) },
    { name: 'image with a quote (owner decision: a photo can never be quoted)', inner_hex: mkRaw({ ...good, kind: 'image', ql: q1.length, qmid: qm }, t1, q1) },
    { name: 'voice note with a quote (owner decision: a voice note can never be quoted)', inner_hex: mkRaw({ ...good, kind: 'voice', ql: q1.length, qmid: qm }, t1, q1) },
    { name: 'lang is "fr" (wire v2 knows only en and es)', inner_hex: mkRaw({ ...good, lang: 'fr' }, t1) },
    { name: 'mid is 15 bytes', inner_hex: mkRaw({ ...good, mid: b64u(Buffer.alloc(15)) }, t1) },
    { name: 'tl does not match the data length', inner_hex: mkRaw({ ...good, tl: 4 }, t1) },
    { name: 'trailing byte after quote', inner_hex: mkRaw(good, Buffer.concat([t1, Buffer.from([0])])) },
    { name: 'quote bytes without qmid', inner_hex: mkRaw({ ...good, ql: 3 }, t1, Buffer.from('abc')) },
    { name: 'qmid without quote bytes', inner_hex: mkRaw({ ...good, qmid: qm }, t1) },
    { name: 'text longer than 16000 bytes', inner_hex: mkRaw({ ...good, tl: 16001 }, Buffer.alloc(16001, 0x61)) },
    { name: 'wipe carrying text', inner_hex: mkRaw({ ...good, kind: 'wipe' }, t1) },
    { name: 'sent is negative', inner_hex: mkRaw({ ...good, sent: -1 }, t1) }, { name: 'sent is a float', inner_hex: mkRaw({ ...good, sent: 1.5 }, t1) },
    { name: 'tl is a string', inner_hex: mkRaw({ ...good, tl: '5' }, t1) },
    { name: 'gid without gep (the group envelope is all-or-nothing)', inner_hex: mkRaw({ ...good, gid: gid1 }, t1) },
    { name: 'gep without gid (the group envelope is all-or-nothing)', inner_hex: mkRaw({ ...good, gep: 1 }, t1) },
    { name: 'group id is 15 bytes', inner_hex: mkRaw({ ...good, gid: b64u(Buffer.alloc(15)), gep: 1 }, t1) },
    { name: 'group id is not canonical b64u', inner_hex: mkRaw({ ...good, gid: 'not*b64u', gep: 1 }, t1) },
    { name: 'group epoch is negative', inner_hex: mkRaw({ ...good, gid: gid1, gep: -1 }, t1) },
    { name: 'group epoch is a float', inner_hex: mkRaw({ ...good, gid: gid1, gep: 1.5 }, t1) },
    { name: 'extra key alongside a group envelope', inner_hex: mkRaw({ ...good, gid: gid1, gep: 1, extra: 1 }, t1) },
  ];
  const padCases = [0, 1, 158, 159, 160, 161, 319, 320].map((n) => { const p = Buffer.alloc(n, 0x41); return { plain_len: n, plain_hex: hex(p), padded_hex: hex(pad(p)), padded_len: pad(p).length }; });
  const unpadInvalid = [
    { name: 'empty', padded_hex: '' }, { name: 'all zeros', padded_hex: '00'.repeat(160) }, { name: 'no 0x80 marker (ends with 0x41)', padded_hex: '41'.repeat(160) },
    { name: 'length 161 (not a multiple of 160)', padded_hex: '41'.repeat(160) + '80' }, { name: 'marker followed by a non-zero byte', padded_hex: '4180' + '01' + '00'.repeat(157) },
    { name: 'marker 0x81', padded_hex: '4181' + '00'.repeat(158) },
  ];
  files['inner.json'] = {
    description: 'W10 + wire v3 group envelope (B.7). Encoding is deterministic (key order of meta fixed: v, mid, kind, lang, sent, qmid, tl, ql, then the optional group envelope gid, gep appended together after ql). `valid`: implementations must reproduce inner_hex from meta+text+quote, pad it to padded_hex, and decode inner_hex back. `invalid`: decode must return null. Padding: append 0x80 then zeros up to the next multiple of 160 (159 plain bytes fit one block exactly, 160 gain a whole extra block). unpad must reject `unpad_invalid`.',
    max_text_chars: 4000, max_bytes_per_field: 16000, max_meta_bytes: 1024, pad_block: 160,
    valid, invalid, padding: padCases, unpad_invalid: unpadInvalid,
  };
}

// ------------------------------------------------------------------------------------------------ ml-dsa
{
  const seeds = [A, B].map((x) => ({ seed_hex: x.seedHex, public_key_hex: hex(x.id.pq.publicKey) }));
  const msg = sha('vector-message');
  const sk = A.id.pq.secretKey;
  const sig = PQ.sign(msg, sk, { context: CTX_BUNDLE });
  const flipped = Buffer.from(sig); flipped[100]! ^= 1;
  const v = (name: string, pk: Uint8Array, ctx: string, s: Uint8Array, expect: boolean) => ({ name, public_key_hex: hex(pk), context_utf8: ctx, signature_hex: hex(s), expect });
  files['mldsa_cross.json'] = {
    description: 'W2/W6 and PRODUCTION_PLAN A.2. ML-DSA-65 (FIPS 204), pure mode (not HashML-DSA), hedged signing. keygen: seed -> public key must be byte-identical across libraries. verify: signatures made once by the TypeScript reference (noble) with fresh randomness; implementations must VERIFY them with the expected outcome, never reproduce them. deterministic_signature: the FIPS 204 deterministic variant (rnd = 32 zero bytes) of the same message; implementations that can request it should produce exactly this value; it is not a gate.',
    lengths: { seed: 32, public_key: 1952, secret_key: 4032, signature: 3309 },
    keygen: seeds,
    message_hex: hex(msg),
    verify: [
      v('context chat-v1/bundle', A.id.pq.publicKey, 'chat-v1/bundle', sig, true),
      v('wrong context (rotation)', A.id.pq.publicKey, 'chat-v1/identity-rotation', sig, false),
      v('empty context', A.id.pq.publicKey, '', sig, false),
      v('other public key', B.id.pq.publicKey, 'chat-v1/bundle', sig, false),
      v('signature bit flipped', A.id.pq.publicKey, 'chat-v1/bundle', flipped, false),
      v('signature truncated (3308 bytes)', A.id.pq.publicKey, 'chat-v1/bundle', sig.subarray(0, 3308), false),
    ],
    deterministic_signature: { public_key_hex: hex(A.id.pq.publicKey), context_utf8: 'chat-v1/bundle', signature_hex: hex(PQ.sign(msg, sk, { context: CTX_BUNDLE, extraEntropy: false })) },
    rotation_context_utf8: new TextDecoder().decode(CTX_ROTATE),
  };
}

// ------------------------------------------------------------------------------------------------ relay v1
{
  const secret = sha('vector-inbox-secret');
  const inboxId = crypto.createHash('sha256').update(secret).digest();
  const mid = sha('vector-mid').subarray(0, 16);
  files['relay_v1.json'] = {
    description: 'W12 (protocol v1, as implemented by relay/relay.py). Example frames and the limits; the Python relay tests exercise the behaviour. inbox_id = SHA-256(secret). Frames are JSON text; binary values base64url without padding (placeholders in angle brackets stand for those values).',
    secret_hex: hex(secret), inbox_id_hex: hex(inboxId), mid_hex: hex(mid),
    // The example frames use placeholders instead of the real base64url values: a literal "secret":"<43 chars>" pair trips the repository's secret scanner.
    // The test client builds the real frames from secret_hex / inbox_id_hex / mid_hex.
    frames: {
      listen: { t: 'listen', secret: '<b64u(secret_hex)>' }, put_bundle: { t: 'put_bundle', secret: '<b64u(secret_hex)>', bundle: '<b64u(bundle bytes)>' }, get_bundle: { t: 'get_bundle', inbox: '<b64u(inbox_id_hex)>' },
      send: { t: 'send', to: '<b64u(inbox_id_hex)>', mid: '<b64u(mid_hex)>', body: '<b64u(blob)>' }, ack: { t: 'ack', mid: '<b64u(mid_hex)>' },
    },
    server_frames: {
      ok: [{ t: 'ok', for: 'listen' }, { t: 'ok', for: 'put_bundle' }, { t: 'ok', for: 'send' }, { t: 'ok', for: 'ack' }],
      bundle: { t: 'bundle', inbox: '<b64u(inbox_id_hex)>', bundle: '<b64u(bundle bytes)>' }, deliver: { t: 'deliver', mid: '<b64u(mid_hex)>', body: '<b64u(blob)>', age_min: 0 },
      error_reasons: ['bad_message', 'too_big', 'rate_limited', 'busy', 'no_bundle', 'queue_full'],
    },
    limits: { max_frame_chars: 65536, max_body_bytes: 49152, max_bundle_bytes: 32768, max_queue_per_inbox: 500, max_inboxes: 1000, rate_per_sec: 20, rate_burst: 40, bad_get_bundle_per_minute: 3, ttl_seconds: 10800, sweep_seconds: 60 },
    invalid_frames: ['', 'not json', '[]', '{}', '{"t":5}', '{"t":"unknown"}', JSON.stringify({ t: 'listen', secret: b64u(Buffer.alloc(31)) }), JSON.stringify({ t: 'send', to: b64u(inboxId), mid: b64u(mid), body: '' })],
  };
}

// ------------------------------------------------------------------------------------------------ write
fs.mkdirSync(OUT, { recursive: true });
let wrote = 0;
for (const [name, data] of Object.entries(files)) {
  const p = path.join(OUT, name);
  if (fs.existsSync(p) && !force) { console.log('keep   ' + name + ' (exists; use --force to regenerate)'); continue; }
  fs.writeFileSync(p, JSON.stringify(data, null, 1) + '\n', 'utf8');
  wrote++;
  console.log('wrote  ' + name);
}
if (wrote > 0) {
  const lines = fs.readdirSync(OUT).filter((f) => f.endsWith('.json')).sort().map((f) => {
    // LF-normalised hash so a Windows checkout with CRLF still matches
    const txt = fs.readFileSync(path.join(OUT, f), 'utf8').replace(/\r\n/g, '\n');
    return `${crypto.createHash('sha256').update(txt, 'utf8').digest('hex')}  ${f}`;
  });
  fs.writeFileSync(path.join(OUT, 'MANIFEST.txt'), lines.join('\n') + '\n', 'utf8');
  console.log('wrote  MANIFEST.txt');
}
