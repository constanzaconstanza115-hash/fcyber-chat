#!/usr/bin/env node
// Generates ONE persistent sealed-sender trust root (A10) and prints it as three base64 values to
// set as Railway service variables on `chat-server` (TRUST_ROOT_PRIV, TRUST_SERVER_PRIV,
// TRUST_SERVER_CERT), plus the matching public root key to bake into client builds. Run once;
// re-running produces a DIFFERENT trust, which would make every already-deployed client reject
// every sender certificate until it's rebuilt with the new root public key -- do not re-run
// against a live deployment without also shipping a matching client update.
import { createTrust, trustToBytes } from '@chat/protocol';
import { PrivateKey } from '@signalapp/libsignal-client';

const trust = createTrust();
const bytes = trustToBytes(trust);
const rootPub = PrivateKey.deserialize(bytes.rootPriv).getPublicKey().serialize();

console.log('TRUST_ROOT_PRIV=' + bytes.rootPriv.toString('base64'));
console.log('TRUST_SERVER_PRIV=' + bytes.serverPriv.toString('base64'));
console.log('TRUST_SERVER_CERT=' + bytes.serverCert.toString('base64'));
console.log('');
console.log('# Public root key -- safe to bake into the Android client (ChatSession.kt):');
console.log('ROOT_PUB_B64 = ' + Buffer.from(rootPub).toString('base64'));
