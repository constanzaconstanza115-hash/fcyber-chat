// E0: known-answer tests for primitives exposed by libsignal 0.106.1.
// Fixtures typed from memory of RFC 5869 / 7748 / 8452 (no network). Where possible they are
// cross-checked against Node's own crypto (HKDF, X25519) in separate tests.
import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { hkdf, PrivateKey, PublicKey, Aes256GcmSiv } from '@signalapp/libsignal-client';

const H = (s) => Buffer.from(s.replace(/\s+/g, ''), 'hex');
const range = (a, b) => Buffer.from(Array.from({ length: b - a + 1 }, (_, i) => a + i));

const HKDF_CASES = [
  { name: 'RFC5869 TC1', ikm: Buffer.alloc(22, 0x0b), salt: range(0, 12), info: range(0xf0, 0xf9), L: 42,
    okm: '3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865' },
  { name: 'RFC5869 TC2', ikm: range(0, 0x4f), salt: range(0x60, 0xaf), info: range(0xb0, 0xff), L: 82,
    okm: 'b11e398dc80327a1c8e7f78c596a49344f012eda2d4efad8a050cc4c19afa97c59045a99cac7827271cb41c65e590e09da3275600c2f09b8367793a9aca3db71cc30c58179ec3e87c14c01d5c1f3434f1d87' },
  { name: 'RFC5869 TC3 (empty salt/info)', ikm: Buffer.alloc(22, 0x0b), salt: Buffer.alloc(0), info: Buffer.alloc(0), L: 42,
    okm: '8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8' },
];

for (const c of HKDF_CASES) {
  test(`E0 HKDF-SHA256 ${c.name}`, () => {
    const out = Buffer.from(hkdf(c.L, c.ikm, c.info, c.salt));
    assert.equal(out.toString('hex'), c.okm);
    // sanity: fixture agrees with Node's independent implementation
    const ref = Buffer.from(crypto.hkdfSync('sha256', c.ikm, c.salt, c.info, c.L));
    assert.equal(ref.toString('hex'), c.okm);
  });
}
test('E0 HKDF TC3 with salt=null equals empty salt (HKDF default)', () => {
  const c = HKDF_CASES[2];
  assert.equal(Buffer.from(hkdf(c.L, c.ikm, c.info, null)).toString('hex'), c.okm);
});

const X = {
  aPriv: '77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a',
  aPub: '8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a',
  bPriv: '5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb',
  bPub: 'de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f',
  shared: '4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742',
};
test('E0 X25519 public key serialisation prefix is 0x05 and 33 bytes', () => {
  const s = PrivateKey.generate().getPublicKey().serialize();
  assert.equal(s.length, 33);
  assert.equal(s[0], 5);
});
test('E0 X25519 RFC 7748 section 6.1', () => {
  const a = PrivateKey.deserialize(H(X.aPriv));
  const b = PrivateKey.deserialize(H(X.bPriv));
  const aPub = a.getPublicKey().serialize();
  const bPub = b.getPublicKey().serialize();
  assert.equal(Buffer.from(aPub.subarray(1)).toString('hex'), X.aPub);
  assert.equal(Buffer.from(bPub.subarray(1)).toString('hex'), X.bPub);
  const s1 = Buffer.from(a.agree(PublicKey.deserialize(Buffer.concat([Buffer.from([5]), H(X.bPub)])))).toString('hex');
  const s2 = Buffer.from(b.agree(PublicKey.deserialize(Buffer.concat([Buffer.from([5]), H(X.aPub)])))).toString('hex');
  assert.equal(s1, X.shared);
  assert.equal(s2, X.shared);
});
test('E0 X25519 fixture agrees with Node crypto', () => {
  const pkcs8 = (priv) => Buffer.concat([H('302e020100300506032b656e04220420'), H(priv)]);
  const spki = (pub) => Buffer.concat([H('302a300506032b656e032100'), H(pub)]);
  const k = crypto.diffieHellman({
    privateKey: crypto.createPrivateKey({ key: pkcs8(X.aPriv), format: 'der', type: 'pkcs8' }),
    publicKey: crypto.createPublicKey({ key: spki(X.bPub), format: 'der', type: 'spki' }),
  });
  assert.equal(k.toString('hex'), X.shared);
});

// RFC 8452 Appendix C.2 (AES-256-GCM-SIV). Only the vectors I could reproduce are included.
const key256 = Buffer.concat([Buffer.from([1]), Buffer.alloc(31)]);
const nonce = Buffer.concat([Buffer.from([3]), Buffer.alloc(11)]);
const SIV = [
  { name: 'C.2 empty pt', pt: '', aad: '', out: '07f5f4169bbf55a8400cd47ea6fd400f' },
  { name: 'C.2 8-byte pt', pt: '0100000000000000', aad: '', out: 'c2ef328e5c71c83b843122130f7364b761e0b97427e3df28' },
];
for (const c of SIV) {
  test(`E0 AES-256-GCM-SIV RFC 8452 ${c.name}`, () => {
    const a = Aes256GcmSiv.new(key256);
    const ct = Buffer.from(a.encrypt(H(c.pt), nonce, H(c.aad)));
    assert.equal(ct.toString('hex'), c.out);
    assert.equal(Buffer.from(a.decrypt(ct, nonce, H(c.aad))).toString('hex'), c.pt);
    const bad = Buffer.from(ct); bad[0] ^= 1;
    assert.throws(() => a.decrypt(bad, nonce, H(c.aad)));
    const bad2 = Buffer.from(ct); bad2[bad2.length - 1] ^= 0x80;
    assert.throws(() => a.decrypt(bad2, nonce, H(c.aad)));
  });
}
test('E0 AES-256-GCM-SIV round trip with AAD, wrong AAD/nonce rejected', () => {
  const a = Aes256GcmSiv.new(crypto.randomBytes(32));
  const n = crypto.randomBytes(12); const pt = crypto.randomBytes(300); const aad = Buffer.from('hdr');
  const ct = a.encrypt(pt, n, aad);
  assert.deepEqual(Buffer.from(a.decrypt(ct, n, aad)), pt);
  assert.throws(() => a.decrypt(ct, n, Buffer.from('hdx')));
  assert.throws(() => a.decrypt(ct, crypto.randomBytes(12), aad));
});

test('E0 ML-KEM-1024 KAT', { skip: 'ML-KEM KAT not exposed by Node API; covered by upstream Rust tests (UNVERIFIED by us); not run (G2=NO, no Rust)' }, () => {});
