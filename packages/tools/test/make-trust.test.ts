// P1.7: the issued certificate validates with validate(trustRootPub, now); an expired one does not.
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { SenderCertificate, createAccount } from '@chat/protocol';
import { initTrust, loadTrust, loadRootPublic, issueCert, ensureTrust } from '../src/trust.ts';

const tmp = () => fs.mkdtempSync(path.join(os.tmpdir(), 'chat-trust-'));

test('init writes the files, refuses to overwrite without force, loads back', () => {
  const d = tmp();
  try {
    initTrust(d);
    for (const f of ['root.key', 'server.key', 'server.cert', 'root.pub']) assert.ok(fs.existsSync(path.join(d, f)), f);
    assert.throws(() => initTrust(d), /trust_exists/);
    const t = loadTrust(d);
    assert.ok(Buffer.from(t.rootPriv.getPublicKey().serialize()).equals(Buffer.from(loadRootPublic(d).serialize())));
    assert.equal(ensureTrust(d).serverCert.serialize().length > 0, true);
    initTrust(d, true);
  } finally { fs.rmSync(d, { recursive: true, force: true }); }
});

test('issued certificate validates now, fails after expiry, fails under another root', () => {
  const d = tmp(); const d2 = tmp();
  try {
    initTrust(d); initTrust(d2);
    const a = createAccount();
    const ikHex = Buffer.from(a.identity.classical.publicKey.serialize()).toString('hex');
    const now = Date.now();
    const cert = SenderCertificate.deserialize(issueCert(loadTrust(d), a.uuid, ikHex, 3600_000, now));
    assert.equal(cert.senderUuid(), a.uuid);
    assert.equal(cert.validate(loadRootPublic(d), now), true);
    assert.equal(cert.validate(loadRootPublic(d), now + 2 * 3600_000), false, 'expired');
    assert.equal(cert.validate(loadRootPublic(d2), now), false, 'other root');
  } finally { fs.rmSync(d, { recursive: true, force: true }); fs.rmSync(d2, { recursive: true, force: true }); }
});

test('CLI: init then issue prints a certificate that validates', () => {
  const d = tmp();
  try {
    const cli = path.join(import.meta.dirname, '..', 'src', 'make-trust.ts');
    execFileSync(process.execPath, [cli, 'init', '--dir', d], { stdio: 'pipe' });
    const a = createAccount();
    const out = execFileSync(process.execPath, [cli, 'issue', '--dir', d, '--uuid', a.uuid, '--ik', Buffer.from(a.identity.classical.publicKey.serialize()).toString('hex')], { encoding: 'utf8' }).trim();
    const cert = SenderCertificate.deserialize(Buffer.from(out, 'hex'));
    assert.equal(cert.validate(loadRootPublic(d), Date.now()), true);
  } finally { fs.rmSync(d, { recursive: true, force: true }); }
});
