// M1 (part 1): known-answer vectors for the primitives libsignal exposes. Every expected value is
// taken from the REAL RFC text in spike/vectors (downloaded from rfc-editor.org), not typed from memory:
//   - RFC 8452 Appendix C.2 (AES-256-GCM-SIV): all vectors are parsed out of the text
//   - RFC 5869 A.1-A.3 (HKDF-SHA256) and RFC 7748 section 6.1 (X25519): expected hex is located in the text
import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { hkdf, PrivateKey, PublicKey, Aes256GcmSiv } from '@signalapp/libsignal-client';

const dir = path.join(path.dirname(fileURLToPath(import.meta.url)), '..', '..', '..', 'spike', 'vectors');
const pageNoise = /\[Page \d+\]\s*$|^RFC \d+ .*\d{4}\s*$|^(Krawczyk|Langley|Gueron)[^\n]*$/;
const cleanLines = (f: string) => fs.readFileSync(path.join(dir, f), 'utf8').split(/\r?\n/).filter((l) => !pageNoise.test(l));
const flat = (f: string) => cleanLines(f).join('\n').replace(/\s+/g, '').toLowerCase();
const H = (s: string) => Buffer.from(s.replace(/\s+/g, ''), 'hex');
const range = (a: number, b: number) => Buffer.from(Array.from({ length: b - a + 1 }, (_, i) => a + i));
const inRfc = (file: string, hex: string) => assert.ok(flat(file).includes(hex), 'expected value not found in ' + file);

test('RFC text files are the ones recorded in the manifest (SHA-256)', () => {
  const manifest = fs.readFileSync(path.join(dir, 'MANIFEST.txt'), 'utf8');
  for (const f of ['rfc5869.txt', 'rfc7748.txt', 'rfc8452.txt']) {
    // git may convert line endings on checkout; hash after normalising to LF
    const buf = Buffer.from(fs.readFileSync(path.join(dir, f), 'utf8').replace(/\r\n/g, '\n'), 'utf8');
    const got = crypto.createHash('sha256').update(buf).digest('hex');
    const want = manifest.match(new RegExp('([0-9a-f]{64})\\s+' + f.replace('.', '\\.')))?.[1];
    if (got !== want) {
      // original bytes (as downloaded) may have been preserved
      const raw = crypto.createHash('sha256').update(fs.readFileSync(path.join(dir, f))).digest('hex');
      assert.equal(raw, want, f + ' differs from the downloaded RFC');
    }
  }
});

const HKDF = [
  { name: 'RFC5869 TC1', ikm: Buffer.alloc(22, 0x0b), salt: range(0, 12), info: range(0xf0, 0xf9), L: 42,
    okm: '3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865' },
  { name: 'RFC5869 TC2', ikm: range(0, 0x4f), salt: range(0x60, 0xaf), info: range(0xb0, 0xff), L: 82,
    okm: 'b11e398dc80327a1c8e7f78c596a49344f012eda2d4efad8a050cc4c19afa97c59045a99cac7827271cb41c65e590e09da3275600c2f09b8367793a9aca3db71cc30c58179ec3e87c14c01d5c1f3434f1d87' },
  { name: 'RFC5869 TC3 (empty salt/info)', ikm: Buffer.alloc(22, 0x0b), salt: Buffer.alloc(0), info: Buffer.alloc(0), L: 42,
    okm: '8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8' },
];
for (const c of HKDF) {
  test(`HKDF-SHA256 ${c.name}: expected OKM is in the RFC text, libsignal matches, Node matches`, () => {
    inRfc('rfc5869.txt', c.okm);
    assert.equal(Buffer.from(hkdf(c.L, c.ikm, c.info, c.salt)).toString('hex'), c.okm);
    assert.equal(Buffer.from(crypto.hkdfSync('sha256', c.ikm, c.salt, c.info, c.L)).toString('hex'), c.okm);
  });
}
test('HKDF TC3 with salt=null equals empty salt', () => {
  const c = HKDF[2]!;
  assert.equal(Buffer.from(hkdf(c.L, c.ikm, c.info, null)).toString('hex'), c.okm);
});

const X = {
  aPriv: '77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a',
  aPub: '8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a',
  bPriv: '5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb',
  bPub: 'de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f',
  shared: '4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742',
};
test('X25519 public key serialisation prefix is 0x05 and 33 bytes', () => {
  const s = PrivateKey.generate().getPublicKey().serialize();
  assert.equal(s.length, 33);
  assert.equal(s[0], 5);
});
test('X25519 RFC 7748 section 6.1: values are in the RFC text; libsignal matches in both directions', () => {
  for (const v of Object.values(X)) inRfc('rfc7748.txt', v);
  const a = PrivateKey.deserialize(H(X.aPriv));
  const b = PrivateKey.deserialize(H(X.bPriv));
  assert.equal(Buffer.from(a.getPublicKey().serialize().subarray(1)).toString('hex'), X.aPub);
  assert.equal(Buffer.from(b.getPublicKey().serialize().subarray(1)).toString('hex'), X.bPub);
  const s1 = Buffer.from(a.agree(PublicKey.deserialize(Buffer.concat([Buffer.from([5]), H(X.bPub)])))).toString('hex');
  const s2 = Buffer.from(b.agree(PublicKey.deserialize(Buffer.concat([Buffer.from([5]), H(X.aPub)])))).toString('hex');
  assert.equal(s1, X.shared);
  assert.equal(s2, X.shared);
});
test('X25519 RFC 7748 fixture agrees with Node crypto', () => {
  const pkcs8 = (priv: string) => Buffer.concat([H('302e020100300506032b656e04220420'), H(priv)]);
  const spki = (pub: string) => Buffer.concat([H('302a300506032b656e032100'), H(pub)]);
  const k = crypto.diffieHellman({
    privateKey: crypto.createPrivateKey({ key: pkcs8(X.aPriv), format: 'der', type: 'pkcs8' }),
    publicKey: crypto.createPublicKey({ key: spki(X.bPub), format: 'der', type: 'spki' }),
  });
  assert.equal(k.toString('hex'), X.shared);
});

interface SivVec { Plaintext: string; AAD: string; Key: string; Nonce: string; Result: string }
function parseSiv(): SivVec[] {
  const lines = cleanLines('rfc8452.txt');
  const start = lines.findIndex((l) => /^C\.2\.\s+AEAD_AES_256_GCM_SIV/.test(l));
  assert.ok(start > 0);
  const out: Record<string, string>[] = [];
  let cur: Record<string, string> = {};
  let field: string | null = null;
  for (const l of lines.slice(start + 1)) {
    if (/^Appendix D|^C\.3\./.test(l)) break;
    const m = l.match(/^\s{3}(Plaintext|AAD|Key|Nonce|Result) (?:\(\d+ bytes\) )?=\s*([0-9a-f]*)\s*$/);
    if (m) {
      if (m[1] === 'Plaintext') { cur = {}; out.push(cur); }
      field = m[1]!; cur[field] = m[2]!;
    } else if (/^\s{3}\S/.test(l) && l.includes('=')) field = null;
    else if (field && /^\s{20,}[0-9a-f]+\s*$/.test(l)) cur[field] += l.trim();
  }
  return out as unknown as SivVec[];
}
test('AES-256-GCM-SIV: every RFC 8452 C.2 vector parsed from the RFC text matches libsignal; bit flips and wrong AAD/nonce fail', () => {
  const vs = parseSiv();
  assert.ok(vs.length >= 20, 'parsed ' + vs.length);
  for (const v of vs) {
    const a = Aes256GcmSiv.new(H(v.Key));
    const ct = Buffer.from(a.encrypt(H(v.Plaintext), H(v.Nonce), H(v.AAD)));
    assert.equal(ct.toString('hex'), v.Result);
    assert.equal(Buffer.from(a.decrypt(ct, H(v.Nonce), H(v.AAD))).toString('hex'), v.Plaintext);
    const bad = Buffer.from(ct); bad[0]! ^= 1;
    assert.throws(() => a.decrypt(bad, H(v.Nonce), H(v.AAD)));
    const bad2 = Buffer.from(ct); bad2[bad2.length - 1]! ^= 0x80;
    assert.throws(() => a.decrypt(bad2, H(v.Nonce), H(v.AAD)));
  }
});
test('AES-256-GCM-SIV round trip with AAD, wrong AAD/nonce rejected', () => {
  const a = Aes256GcmSiv.new(crypto.randomBytes(32));
  const n = crypto.randomBytes(12); const pt = crypto.randomBytes(300); const aad = Buffer.from('hdr');
  const ct = a.encrypt(pt, n, aad);
  assert.deepEqual(Buffer.from(a.decrypt(ct, n, aad)), pt);
  assert.throws(() => a.decrypt(ct, n, Buffer.from('hdx')));
  assert.throws(() => a.decrypt(ct, crypto.randomBytes(12), aad));
});
