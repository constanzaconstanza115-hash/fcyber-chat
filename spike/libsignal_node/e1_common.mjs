import {
  processPreKeyBundle, signalEncrypt, signalDecrypt, signalDecryptPreKey,
  PreKeySignalMessage, SignalMessage, CiphertextMessageType,
} from '@signalapp/libsignal-client';
import { makeParty, makeBundle } from './party.mjs';

export const enc = (from, to, text) =>
  signalEncrypt(Buffer.from(text), to.address, from.address, from.stores.session, from.stores.identity);

// Decrypts by message type. `bytes` is the serialized ciphertext.
export async function dec(to, from, type, bytes) {
  const s = to.stores;
  if (type === CiphertextMessageType.PreKey) {
    return Buffer.from(await signalDecryptPreKey(PreKeySignalMessage.deserialize(bytes), from.address, to.address,
      s.session, s.identity, s.pre, s.signed, s.kyber));
  }
  return Buffer.from(await signalDecrypt(SignalMessage.deserialize(bytes), from.address, to.address, s.session, s.identity));
}

export async function send(from, to, text) {
  const ct = await enc(from, to, text);
  return { type: ct.type(), bytes: Buffer.from(ct.serialize()) };
}
export async function recv(to, from, m) { return dec(to, from, m.type, m.bytes); }

// Alice processes Bob's bundle; no message exchanged yet.
export async function setup() {
  const alice = makeParty('alice');
  const bob = makeParty('bob');
  const { bundle, parts } = await makeBundle(bob);
  await processPreKeyBundle(bundle, bob.address, alice.address, alice.stores.session, alice.stores.identity);
  return { alice, bob, bundle, parts };
}

// Full handshake: Alice -> Bob (PreKey), Bob -> Alice (Whisper).
export async function handshake() {
  const ctx = await setup();
  const m1 = await send(ctx.alice, ctx.bob, 'hello bob');
  const p1 = await recv(ctx.bob, ctx.alice, m1);
  const r1 = await send(ctx.bob, ctx.alice, 'hello alice');
  const p2 = await recv(ctx.alice, ctx.bob, r1);
  return { ...ctx, m1, r1, p1, p2 };
}
