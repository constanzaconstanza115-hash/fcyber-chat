// E5: official NIST ACVP-Server vectors (usnistgov/ACVP-Server, gen-val/json-files, internalProjection.json)
// run against @noble/post-quantum for ML-DSA-65 and ML-KEM-1024 (owner approved the download).
// Files live in ../vectors (see ../vectors/MANIFEST.txt for SHA-256 and source commit).
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { ml_dsa65 } from '@noble/post-quantum/ml-dsa.js';
import { ml_kem1024 } from '@noble/post-quantum/ml-kem.js';
import { sha224, sha256, sha384, sha512, sha512_224, sha512_256 } from '@noble/hashes/sha2.js';
import { sha3_224, sha3_256, sha3_384, sha3_512 } from '@noble/hashes/sha3.js';

const dir = path.join(path.dirname(fileURLToPath(import.meta.url)), '..', 'vectors');
const load = (n) => JSON.parse(fs.readFileSync(path.join(dir, n + '.internalProjection.json'), 'utf8'));
const hx = (s) => Buffer.from(s ?? '', 'hex');
const PREHASH = { 'SHA2-224': sha224, 'SHA2-256': sha256, 'SHA2-384': sha384, 'SHA2-512': sha512, 'SHA2-512/224': sha512_224, 'SHA2-512/256': sha512_256,
  'SHA3-224': sha3_224, 'SHA3-256': sha3_256, 'SHA3-384': sha3_384, 'SHA3-512': sha3_512 };
export const stats = {};
const count = (k, ok) => { stats[k] ??= { pass: 0, fail: 0, na: 0 }; stats[k][ok]++; };

test('NIST ML-DSA-65 keyGen (25 cases)', () => {
  const g = load('ML-DSA-keyGen-FIPS204').testGroups.find((x) => x.parameterSet === 'ML-DSA-65');
  for (const t of g.tests) {
    const { publicKey, secretKey } = ml_dsa65.keygen(hx(t.seed));
    assert.equal(Buffer.from(publicKey).toString('hex'), t.pk.toLowerCase(), 'pk tc' + t.tcId);
    assert.equal(Buffer.from(secretKey).toString('hex'), t.sk.toLowerCase(), 'sk tc' + t.tcId);
    count('dsa65.keyGen', 'pass');
  }
});

test('NIST ML-DSA-65 sigGen (pure external, internal, mu; deterministic and hedged; HashML-DSA where noble supports the hash)', () => {
  const groups = load('ML-DSA-sigGen-FIPS204').testGroups.filter((x) => x.parameterSet === 'ML-DSA-65');
  for (const g of groups) {
    for (const t of g.tests) {
      const extraEntropy = g.deterministic ? false : hx(t.rnd);
      let sig;
      const key = `dsa65.sigGen.${g.signatureInterface}.${g.preHash}${g.externalMu ? '.mu' : ''}.${g.deterministic ? 'det' : 'hedged'}`;
      if (g.signatureInterface === 'external' && g.preHash === 'pure') {
        sig = ml_dsa65.sign(hx(t.message), hx(t.sk), { context: hx(t.context), extraEntropy });
      } else if (g.signatureInterface === 'internal') {
        sig = g.externalMu
          ? ml_dsa65.internal.sign(hx(t.mu), hx(t.sk), { extraEntropy, externalMu: true })
          : ml_dsa65.internal.sign(hx(t.message), hx(t.sk), { extraEntropy });
      } else {
        const h = PREHASH[t.hashAlg];
        if (!h) { count(key, 'na'); continue; }
        try { sig = ml_dsa65.prehash(h).sign(hx(t.message), hx(t.sk), { context: hx(t.context), extraEntropy }); }
        catch { count(key, 'na'); continue; }
      }
      assert.equal(Buffer.from(sig).toString('hex'), t.signature.toLowerCase(), `${key} tc${t.tcId}`);
      count(key, 'pass');
    }
  }
});

test('NIST ML-DSA-65 sigVer (accepts valid, rejects every modified case)', () => {
  const groups = load('ML-DSA-sigVer-FIPS204').testGroups.filter((x) => x.parameterSet === 'ML-DSA-65');
  for (const g of groups) {
    for (const t of g.tests) {
      const key = `dsa65.sigVer.${g.signatureInterface}.${g.preHash}${g.externalMu ? '.mu' : ''}`;
      let got;
      try {
        if (g.signatureInterface === 'external' && g.preHash === 'pure') got = ml_dsa65.verify(hx(t.signature), hx(t.message), hx(t.pk), { context: hx(t.context) });
        else if (g.signatureInterface === 'internal') {
          got = g.externalMu ? ml_dsa65.internal.verify(hx(t.signature), hx(t.mu), hx(t.pk), { externalMu: true })
            : ml_dsa65.internal.verify(hx(t.signature), hx(t.message), hx(t.pk));
        } else {
          const h = PREHASH[t.hashAlg];
          if (!h) { count(key, 'na'); continue; }
          let v;
          try { v = ml_dsa65.prehash(h); } catch { count(key, 'na'); continue; } // hash rejected by noble's strength check: not tested
          got = v.verify(hx(t.signature), hx(t.message), hx(t.pk), { context: hx(t.context) });
        }
      } catch { got = false; } // a library that throws on malformed input also "rejects"
      assert.equal(got, t.testPassed, `${key} tc${t.tcId} (${t.reason})`);
      count(key, 'pass');
    }
  }
});

test('NIST ML-KEM-1024 keyGen (25 cases)', () => {
  const g = load('ML-KEM-keyGen-FIPS203').testGroups.find((x) => x.parameterSet === 'ML-KEM-1024');
  for (const t of g.tests) {
    const { publicKey, secretKey } = ml_kem1024.keygen(Buffer.concat([hx(t.d), hx(t.z)]));
    assert.equal(Buffer.from(publicKey).toString('hex'), t.ek.toLowerCase(), 'ek tc' + t.tcId);
    assert.equal(Buffer.from(secretKey).toString('hex'), t.dk.toLowerCase(), 'dk tc' + t.tcId);
    count('kem1024.keyGen', 'pass');
  }
});

test('NIST ML-KEM-1024 encapsulation (AFT) and decapsulation (VAL, incl. implicit rejection)', () => {
  const groups = load('ML-KEM-encapDecap-FIPS203').testGroups.filter((x) => x.parameterSet === 'ML-KEM-1024');
  for (const g of groups) {
    if (g.function === 'encapsulation') {
      for (const t of g.tests) {
        const { cipherText, sharedSecret } = ml_kem1024.encapsulate(hx(t.ek), hx(t.m));
        assert.equal(Buffer.from(cipherText).toString('hex'), t.c.toLowerCase(), 'c tc' + t.tcId);
        assert.equal(Buffer.from(sharedSecret).toString('hex'), t.k.toLowerCase(), 'k tc' + t.tcId);
        count('kem1024.encap', 'pass');
      }
    } else if (g.function === 'decapsulation') {
      for (const t of g.tests) {
        const k = ml_kem1024.decapsulate(hx(t.c), hx(t.dk));
        assert.equal(Buffer.from(k).toString('hex'), t.k.toLowerCase(), `decap tc${t.tcId} (${t.reason})`);
        count('kem1024.decap', 'pass');
      }
    } else if (g.function === 'encapsulationKeyCheck') {
      for (const t of g.tests) {
        let ok = true;
        try { ml_kem1024.encapsulate(hx(t.ek), new Uint8Array(32)); } catch { ok = false; }
        assert.equal(ok, t.testPassed, `ek check tc${t.tcId} (${t.reason})`);
        count('kem1024.ekCheck', 'pass');
      }
    } else if (g.function === 'decapsulationKeyCheck') {
      for (const t of g.tests) {
        let ok = true;
        try { ml_kem1024.decapsulate(new Uint8Array(1568), hx(t.dk)); } catch { ok = false; }
        assert.equal(ok, t.testPassed, `dk check tc${t.tcId} (${t.reason})`);
        count('kem1024.dkCheck', 'pass');
      }
    }
  }
});

test.after(() => { console.log('NIST KAT summary', JSON.stringify(stats)); });
