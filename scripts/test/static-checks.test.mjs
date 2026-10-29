// E5: the static log / import / crypto checks pass on the repository and fail on planted violations.
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { scan } from '../static-checks.mjs';

test('the repository has no findings', () => { assert.deepEqual(scan(), []); });

test('planted violations are found: logging a key/plaintext, libsignal import outside protocol, Node crypto signing, print in the relay', () => {
  const d = fs.mkdtempSync(path.join(os.tmpdir(), 'chat-static-'));
  try {
    const w = (rel, s) => { const p = path.join(d, rel); fs.mkdirSync(path.dirname(p), { recursive: true }); fs.writeFileSync(p, s); };
    w('packages/client/src/a.ts', 'const secretKey = 1;\nconsole.log(secretKey);\nconsole.log(plaintext); // log-ok reviewed\nconsole.log("hello");\n');
    w('packages/client/src/b.ts', "import { PrivateKey } from '@signalapp/libsignal-client';\n");
    w('packages/protocol/src/c.ts', "import crypto from 'node:crypto';\nconst s = crypto.createSign('sha256');\n");
    w('relay/relay.py', 'print(1)\nx = 2  # log-ok\nprint(3)  # log-ok\n');
    const f = scan(d);
    assert.ok(f.some((x) => x.includes('a.ts:2')));
    assert.ok(!f.some((x) => x.includes('a.ts:3')), 'log-ok line is allowed');
    assert.ok(!f.some((x) => x.includes('a.ts:4')));
    assert.ok(f.some((x) => x.includes('b.ts') && x.includes('outside packages/protocol')));
    assert.ok(f.some((x) => x.includes('c.ts') && x.includes('createSign')));
    assert.ok(f.some((x) => x.includes('relay.py:1')));
    assert.ok(!f.some((x) => x.includes('relay.py:3')));
  } finally { fs.rmSync(d, { recursive: true, force: true }); }
});
