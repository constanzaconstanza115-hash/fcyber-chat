// E0b: compare the E0 fixtures (typed from memory in Phase 0) with the REAL RFC text downloaded from
// rfc-editor.org into ../vectors, and run EVERY RFC 8452 C.2 (AES-256-GCM-SIV) vector parsed from the text.
import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { Aes256GcmSiv } from '@signalapp/libsignal-client';

const dir = path.join(path.dirname(fileURLToPath(import.meta.url)), '..', 'vectors');
const pageNoise = /\[Page \d+\]\s*$|^RFC \d+ .*\d{4}\s*$|^(Krawczyk|Langley|Gueron)[^\n]*$/;
const cleanLines = (f) => fs.readFileSync(path.join(dir, f), 'utf8').split(/\r?\n/).filter((l) => !pageNoise.test(l) && l.trim() !== '\f');
const flat = (f) => cleanLines(f).join('\n').replace(/\s+/g, '').toLowerCase();

const memory = {
  'rfc5869.txt': {
    hkdfTC1: '3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865',
    hkdfTC2: 'b11e398dc80327a1c8e7f78c596a49344f012eda2d4efad8a050cc4c19afa97c59045a99cac7827271cb41c65e590e09da3275600c2f09b8367793a9aca3db71cc30c58179ec3e87c14c01d5c1f3434f1d87',
    hkdfTC3: '8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8',
  },
  'rfc7748.txt': {
    aPriv: '77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a',
    aPub: '8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a',
    bPriv: '5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb',
    bPub: 'de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f',
    shared: '4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742',
  },
};
for (const [file, fx] of Object.entries(memory)) {
  for (const [name, hex] of Object.entries(fx)) {
    test(`E0b fixture ${name} from memory appears in ${file}`, () => {
      assert.ok(flat(file).includes(hex), `${name} NOT FOUND in the RFC text`);
    });
  }
}

// parse "Label = hex (possibly continued on following indented lines)"
function parseSiv() {
  const lines = cleanLines('rfc8452.txt');
  const start = lines.findIndex((l) => /^C\.2\.\s+AEAD_AES_256_GCM_SIV/.test(l));
  assert.ok(start > 0);
  const out = [];
  let cur = null, field = null;
  for (const l of lines.slice(start + 1)) {
    if (/^Appendix D|^C\.3\./.test(l)) break;
    const m = l.match(/^\s{3}(Plaintext|AAD|Key|Nonce|Result) (?:\(\d+ bytes\) )?=\s*([0-9a-f]*)\s*$/);
    if (m) {
      if (m[1] === 'Plaintext') { cur = {}; out.push(cur); }
      field = m[1]; cur[field] = m[2];
    } else if (/^\s{3}\S/.test(l) && /=/.test(l)) field = null; // other labelled field
    else if (field && /^\s{20,}[0-9a-f]+\s*$/.test(l)) cur[field] += l.trim();
  }
  return out;
}

test('E0b AES-256-GCM-SIV: every RFC 8452 C.2 vector parsed from the RFC text matches libsignal', () => {
  const vs = parseSiv();
  assert.ok(vs.length >= 10, 'parsed ' + vs.length);
  for (const v of vs) {
    const H = (s) => Buffer.from(s, 'hex');
    const a = Aes256GcmSiv.new(H(v.Key));
    const ct = Buffer.from(a.encrypt(H(v.Plaintext), H(v.Nonce), H(v.AAD)));
    assert.equal(ct.toString('hex'), v.Result, 'plaintext ' + v.Plaintext.slice(0, 16));
    assert.equal(Buffer.from(a.decrypt(ct, H(v.Nonce), H(v.AAD))).toString('hex'), v.Plaintext);
  }
  console.log('RFC 8452 C.2 vectors checked:', vs.length);
});
