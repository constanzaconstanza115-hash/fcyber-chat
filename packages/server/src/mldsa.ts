// The ONE sanctioned exception to static-check rule 5 (audit step 6, 2026-12-01): verifying an
// ML-DSA-65 (FIPS 204) signature. libsignal has no ML-DSA, so this uses Node's built-in OpenSSL
// 3.5 implementation -- no hand-written math, verify only (the server never signs with ML-DSA).
// scripts/static-checks.mjs allows exactly this file; keep it this small.
import crypto from 'node:crypto';

export const ML_DSA_65_PUB_LEN = 1952;

/** Fixed DER SubjectPublicKeyInfo header for an ML-DSA-65 key (OID 2.16.840.1.101.3.4.3.18). */
const SPKI_PREFIX = Buffer.from('308207b2300b0609608648016503040312038207a100', 'hex');

/** Pure ML-DSA-65 verify, empty context. Never throws: anything malformed is just `false`. */
export function mlDsa65Verify(publicKey: Uint8Array, message: Uint8Array, signature: Uint8Array): boolean {
  try {
    if (publicKey.length !== ML_DSA_65_PUB_LEN) return false;
    const key = crypto.createPublicKey({ key: Buffer.concat([SPKI_PREFIX, Buffer.from(publicKey)]), format: 'der', type: 'spki' });
    return crypto.verify(null, Buffer.from(message), key, Buffer.from(signature));
  } catch {
    return false;
  }
}
