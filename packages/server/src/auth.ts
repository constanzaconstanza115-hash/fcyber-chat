// Inbox auth (PRODUCTION_PLAN.md B.3 point 1): the inbox id is SHA-256(inbox public key); on
// connect the server sends a 32-byte random challenge, the client signs
// "CHAT-INBOX-AUTH-v2" || serverName || uuid || challenge with the inbox's classical identity key.
// Nothing replayable crosses the edge: the challenge is single-use per connection and the
// signature covers the server's own name (so a signature for one deployment is not valid against
// another) and the claimed uuid (so it cannot be swapped onto a different account after signing).
import crypto from 'node:crypto';
import { PublicKey, type Buf } from '@chat/protocol';
import { AUTH_CTX, AUTH_PQ_CTX, AUTH_CHALLENGE_BYTES } from './wire.ts';
import { mlDsa65Verify } from './mldsa.ts';

const u32 = (n: number): Buf => { const b = Buffer.alloc(4); b.writeUInt32BE(n); return b; };
const lp = (b: Uint8Array): Buf => Buffer.concat([u32(b.length), Buffer.from(b)]);
const str = (s: string): Buf => lp(Buffer.from(s, 'utf8'));

export function newChallenge(): Buf {
  return crypto.randomBytes(AUTH_CHALLENGE_BYTES);
}

export function authSignedBytes(serverName: string, uuid: string, ik: Uint8Array, challenge: Uint8Array): Buf {
  return Buffer.concat([str(AUTH_CTX), str(serverName), str(uuid), lp(ik), Buffer.from(challenge)]);
}

export function inboxIdOf(ik: Uint8Array): Buf {
  return crypto.createHash('sha256').update(ik).digest();
}

/** Never throws: a malformed `ik` is just a verification failure. */
export function verifyAuth(serverName: string, uuid: string, ik: Uint8Array, challenge: Uint8Array, sig: Uint8Array): boolean {
  try {
    const m = authSignedBytes(serverName, uuid, ik, challenge);
    return PublicKey.deserialize(Buffer.from(ik)).verify(m, Buffer.from(sig));
  } catch {
    return false;
  }
}

// ---- hybrid (post-quantum) co-signature, audit step 6 ----------------------------------------
// The ML-DSA-65 signature covers BOTH keys (ik and pqk), the server name, the uuid and the
// single-use challenge, under its own domain tag. Pure ML-DSA with an empty context (BouncyCastle
// on the phone signs the same way). The server pins uuid -> pqk on first hybrid auth (Relay).

export function authSignedBytesPq(serverName: string, uuid: string, ik: Uint8Array, pqk: Uint8Array, challenge: Uint8Array): Buf {
  return Buffer.concat([str(AUTH_PQ_CTX), str(serverName), str(uuid), lp(ik), lp(pqk), Buffer.from(challenge)]);
}

/** Never throws: a malformed key or signature is just a verification failure. */
export function verifyAuthPq(serverName: string, uuid: string, ik: Uint8Array, pqk: Uint8Array, challenge: Uint8Array, pqsig: Uint8Array): boolean {
  return mlDsa65Verify(pqk, authSignedBytesPq(serverName, uuid, ik, pqk, challenge), pqsig);
}
