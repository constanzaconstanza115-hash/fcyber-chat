// Prints sizes and timings for E1 + E4. Output is pasted into docs/PHASE0_RESULTS.md.
import crypto from 'node:crypto';
import { PrivateKey, ServerCertificate, SenderCertificate, sealedSenderEncryptMessage, sealedSenderDecryptMessage } from '@signalapp/libsignal-client';
import { setup, handshake, send, recv } from './e1_common.mjs';
import { makeBundle, makeParty } from './party.mjs';
import { newPqIdentity, signHybridBundle, verifyHybridBundle, PQ, CTX_BUNDLE, bundleSignedBytes } from './hybrid.mjs';

const ms = (t0) => (Number(process.hrtime.bigint() - t0) / 1e6).toFixed(2);
const avg = async (n, f) => { const t = process.hrtime.bigint(); for (let i = 0; i < n; i++) await f(i); return (Number(process.hrtime.bigint() - t) / 1e6 / n).toFixed(3); };

const { alice, bob, bundle, parts } = await setup();
const bsize = {
  identity: bundle.identityKey().serialize().length,
  oneTimeEC: parts.pk.serialize().length,
  signedEC: parts.spk.serialize().length,
  signedECSig: parts.sig.length,
  kyber: parts.kpk.serialize().length,
  kyberSig: parts.ksig.length,
};
const sum = Object.values(bsize).reduce((a, b) => a + b, 0) + 4 * 4 + 4; // + ids/regid/devid as 4B ints (approx)
console.log('classical+KEM bundle parts (bytes):', JSON.stringify(bsize), 'total ~', sum);

const pm = await send(alice, bob, 'x'.repeat(100));
console.log('PreKey message size for 100 B plaintext:', pm.bytes.length);
await recv(bob, alice, pm);
const wm = await send(bob, alice, 'x'.repeat(100));
console.log('Whisper message size for 100 B plaintext:', wm.bytes.length);
await recv(alice, bob, wm);

const h = await handshake();
const tr = PrivateKey.generate(), sk = PrivateKey.generate();
const sc = ServerCertificate.new(1, sk.getPublicKey(), tr);
const cert = SenderCertificate.new(h.alice.uuid, null, 1, h.alice.identity.publicKey, Date.now() + 86400000, sc, sk);
const blob = await sealedSenderEncryptMessage(Buffer.alloc(100, 120), h.bob.address, cert, h.alice.stores.session, h.alice.stores.identity);
console.log('Sealed-sender blob size for 100 B plaintext (established session):', blob.length);

const N = 200;
console.log('ms/encrypt (Whisper):', await avg(N, () => send(h.alice, h.bob, 'x'.repeat(100))));
const msgs = []; for (let i = 0; i < N; i++) msgs.push(await send(h.alice, h.bob, 'x'.repeat(100)));
console.log('ms/decrypt (Whisper):', await avg(N, (i) => recv(h.bob, h.alice, msgs[i])));
console.log('ms/full handshake setup+first msg+decrypt:', await avg(20, async () => { const c = await setup(); await recv(c.bob, c.alice, await send(c.alice, c.bob, 'hi')); }));

// E4 costs
const bob2 = makeParty('b'); const pq = newPqIdentity(); const { parts: p2 } = await makeBundle(bob2);
const w = signHybridBundle(bob2, p2, pq);
console.log('E4 ML-DSA-65 sizes: pub', pq.publicKey.length, 'secret', pq.secretKey.length, 'sig', w.sigPQ.length, 'classical sig', w.sigC.length);
console.log('E4 added bytes per bundle (pq pub + pq sig):', pq.publicKey.length + w.sigPQ.length);
console.log('E4 signed bytes M length:', bundleSignedBytes(w).length);
console.log('E4 ms/keygen:', await avg(20, () => PQ.keygen(crypto.randomBytes(32))));
console.log('E4 ms/sign bundle (hybrid, both):', await avg(20, () => signHybridBundle(bob2, p2, pq)));
console.log('E4 ms/verify bundle (hybrid, both):', await avg(50, () => verifyHybridBundle(w)));
const m = bundleSignedBytes(w);
console.log('E4 ms/ML-DSA verify only:', await avg(50, () => PQ.verify(w.sigPQ, m, pq.publicKey, { context: CTX_BUNDLE })));
console.log('QR note: a QR carrying the ML-DSA pub key directly would be 1952 B (too big); use a 32 B SHA-256 hash of it (the QR "bh" bundle hash already covers it).');
