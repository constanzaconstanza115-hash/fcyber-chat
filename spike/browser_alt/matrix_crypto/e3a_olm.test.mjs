// E3a: two OlmMachines, no homeserver; requests are shuttled by hand. Classical Olm, no post-quantum part.
import test from 'node:test';
import assert from 'node:assert/strict';
import { OlmMachine, UserId, DeviceId, DeviceLists, RequestType } from '@matrix-org/matrix-sdk-crypto-wasm';

test('E3a two OlmMachines exchange one Olm-encrypted to-device message without a homeserver', async () => {
  const A = await OlmMachine.initialize(new UserId('@a:local'), new DeviceId('DEVA'));
  const B = await OlmMachine.initialize(new UserId('@b:local'), new DeviceId('DEVB'));
  const upB = (await B.outgoingRequests()).find((r) => r.type === RequestType.KeysUpload);
  assert.ok(upB, 'B has a keys upload request');
  const body = JSON.parse(upB.body);
  const otkKeys = Object.keys(body.one_time_keys);
  assert.ok(otkKeys.length > 0);
  await B.markRequestAsSent(upB.id, RequestType.KeysUpload, JSON.stringify({ one_time_key_counts: { signed_curve25519: otkKeys.length } }));

  // A learns B's device: fake /keys/query response built from B's own upload body
  await A.updateTrackedUsers([new UserId('@b:local')]);
  const reqsA = await A.outgoingRequests();
  const q = reqsA.find((r) => r.type === RequestType.KeysQuery);
  assert.ok(q, 'A has a keys query request');
  await A.markRequestAsSent(q.id, RequestType.KeysQuery, JSON.stringify({ device_keys: { '@b:local': { DEVB: body.device_keys } }, failures: {} }));

  // A claims a one-time key of B: fake /keys/claim response
  const claim = await A.getMissingSessions([new UserId('@b:local')]);
  assert.ok(claim, 'A needs to claim a key');
  const k0 = otkKeys[0];
  await A.markRequestAsSent(claim.id, RequestType.KeysClaim, JSON.stringify({ one_time_keys: { '@b:local': { DEVB: { [k0]: body.one_time_keys[k0] } } }, failures: {} }));

  const dev = await A.getDevice(new UserId('@b:local'), new DeviceId('DEVB'));
  assert.ok(dev, 'A knows device B');
  const enc = await dev.encryptToDeviceEvent('m.test.hello', { body: 'hello from a' });
  const content = JSON.parse(enc);
  assert.equal(content.algorithm, 'm.olm.v1.curve25519-aes-sha2');
  const ev = { sender: '@a:local', type: 'm.room.encrypted', content };
  // B must know A's device keys only for trust checks; decryption of the Olm message itself works from the sender key in content
  const out = await B.receiveSyncChanges(JSON.stringify([ev]), new DeviceLists(), new Map([['signed_curve25519', otkKeys.length - 1]]), new Set());
  assert.equal(out.length, 1);
  const decrypted = JSON.parse(out[0].rawEvent);
  assert.equal(decrypted.type, 'm.test.hello');
  assert.equal(decrypted.content.body, 'hello from a');
  console.log('# E3a ciphertext algorithm:', content.algorithm, '(classical Olm: Curve25519 + AES-CBC/HMAC; no post-quantum component)');
});
