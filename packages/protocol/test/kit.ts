// Shared helpers for protocol tests (not a test file).
import { createAccount, makeBundle, startSession, encrypt, decrypt, type Account, type Cipher, type HybridBundle } from '../src/index.ts';

export const clone = (w: HybridBundle): HybridBundle => ({
  ...w, ik: Buffer.from(w.ik), pqik: Buffer.from(w.pqik), pk: Buffer.from(w.pk), spk: Buffer.from(w.spk), spkSig: Buffer.from(w.spkSig),
  kpk: Buffer.from(w.kpk), kpkSig: Buffer.from(w.kpkSig), sigC: Buffer.from(w.sigC), sigPQ: Buffer.from(w.sigPQ),
});

export async function bobWithBundle(now?: number) {
  const bob = createAccount();
  const w = await makeBundle(bob, { now });
  return { bob, w };
}

export const send = (from: Account, to: Account, text: string): Promise<Cipher> => encrypt(from, to.uuid, Buffer.from(text));
export const recv = (to: Account, from: Account, m: Cipher): Promise<Buffer> => decrypt(to, from.uuid, m.type, m.bytes);

/** Alice processes Bob's (hybrid-verified) bundle; no message yet. */
export async function setup() {
  const alice = createAccount();
  const bob = createAccount();
  const bundle = await makeBundle(bob);
  await startSession(alice, bundle);
  return { alice, bob, bundle };
}
/** Full handshake: Alice -> Bob (prekey), Bob -> Alice (whisper). */
export async function handshake() {
  const c = await setup();
  const m1 = await send(c.alice, c.bob, 'hello bob');
  await recv(c.bob, c.alice, m1);
  const r1 = await send(c.bob, c.alice, 'hello alice');
  await recv(c.alice, c.bob, r1);
  return { ...c, m1, r1 };
}
