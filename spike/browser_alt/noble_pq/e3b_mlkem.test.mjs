import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { ml_kem768, ml_kem1024 } from '@noble/post-quantum/ml-kem.js';

const b64u = (b) => Buffer.from(b).toString('base64url');
for (const [name, K, pk, ct] of [['ML-KEM-768', ml_kem768, 1184, 1088], ['ML-KEM-1024', ml_kem1024, 1568, 1568]]) {
  test(`E3b ${name} round trip, sizes, implicit rejection`, () => {
    const { publicKey, secretKey } = K.keygen();
    assert.equal(publicKey.length, pk);
    assert.equal(secretKey.length, 2400 + (name.endsWith('1024') ? 768 : 0));
    const { cipherText, sharedSecret } = K.encapsulate(publicKey);
    assert.equal(cipherText.length, ct);
    assert.equal(sharedSecret.length, 32);
    assert.deepEqual(Buffer.from(K.decapsulate(cipherText, secretKey)), Buffer.from(sharedSecret));
    const bad = Buffer.from(cipherText); bad[10] ^= 1;
    const ss2 = K.decapsulate(bad, secretKey);
    assert.notDeepEqual(Buffer.from(ss2), Buffer.from(sharedSecret), 'tampered ciphertext gives a different (implicitly rejected) secret');
  });
  test(`E3b ${name} interop with OpenSSL (Node crypto), both directions, deterministic seed`, () => {
    const seed = crypto.randomBytes(64);
    const { publicKey, secretKey } = K.keygen(seed);
    const alg = name.toLowerCase();
    const priv = crypto.createPrivateKey({ key: seed, format: 'raw-seed', asymmetricKeyType: alg });
    assert.equal(Buffer.from(crypto.createPublicKey(priv).export({ format: 'raw-public' })).toString('hex'), Buffer.from(publicKey).toString('hex'), 'same seed -> same public key');
    // noble encapsulates, OpenSSL decapsulates
    const { cipherText, sharedSecret } = K.encapsulate(publicKey);
    const ss = crypto.decapsulate(priv, Buffer.from(cipherText));
    assert.equal(Buffer.from(ss).toString('hex'), Buffer.from(sharedSecret).toString('hex'));
    // OpenSSL encapsulates, noble decapsulates
    const r = crypto.encapsulate(crypto.createPublicKey(priv));
    assert.equal(Buffer.from(K.decapsulate(r.ciphertext, secretKey)).toString('hex'), Buffer.from(r.sharedKey).toString('hex'));
  });
}
test('E3b NIST ACVP KAT', { skip: 'NOT RUN: needs download from usnistgov/ACVP-Server (owner approval A4 not given). Replaced by interop vs OpenSSL 3.5.x' }, () => {});
