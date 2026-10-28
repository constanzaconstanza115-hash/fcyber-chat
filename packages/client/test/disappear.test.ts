// P1.13 and the unit part of M6: disappearing rules with an injected clock.
import test from 'node:test';
import assert from 'node:assert/strict';
import { FakeClock } from '../src/clock.ts';
import { Disappear, UNOPENED_TTL_MS } from '../src/disappear.ts';

const B = (s: string) => Buffer.from(s);
const MIN = 60_000;

test('unopened message expires 3 h after queueing (minus the age reported by the relay); bytes are zeroed', () => {
  const c = new FakeClock(); const d = new Disappear(c);
  const bytes = B('unopened secret'); const q = B('quoted');
  d.addIncoming('p', 'm1', bytes, q, 10); // already 10 min old in the relay queue
  assert.equal(d.preview('p'), 'new');
  c.advance(UNOPENED_TTL_MS - 10 * MIN - 1);
  assert.equal(d.has('m1'), true);
  assert.ok(bytes.some((x) => x !== 0));
  c.advance(1);
  assert.equal(d.has('m1'), false);
  assert.ok(bytes.every((x) => x === 0) && q.every((x) => x === 0), 'zero-filled');
  assert.deepEqual(d.view('p'), [{ kind: 'expired', count: 1 }]);
  assert.equal(d.preview('p'), 'expired');
  assert.equal(c.pending(), 0, 'no timers left');
});

test('a message that arrives already older than 3 h expires immediately', () => {
  const c = new FakeClock(); const d = new Disappear(c);
  const bytes = B('old');
  d.addIncoming('p', 'm1', bytes, null, 181);
  assert.equal(d.has('m1'), false);
  assert.ok(bytes.every((x) => x === 0));
  assert.deepEqual(d.view('p'), [{ kind: 'expired', count: 1 }]);
});

test('opened message is deleted at exactly 30 s; before that the text is available, after that nothing', () => {
  const c = new FakeClock(); const d = new Disappear(c);
  const bytes = B('read me');
  d.addIncoming('p', 'm1', bytes, null, 0);
  c.advance(5 * 60_000);
  const o = d.open('m1')!;
  assert.equal(Buffer.from(o.text).toString(), 'read me');
  assert.equal(d.open('m1'), null, 'text is handed out only once');
  c.advance(29_999);
  assert.equal(d.has('m1'), true);
  assert.equal(Buffer.from(d.view('p')[0]!.text!).toString(), 'read me');
  c.advance(1);
  assert.equal(d.has('m1'), false);
  assert.ok(bytes.every((x) => x === 0), 'original array is all zeros');
  assert.deepEqual(d.view('p'), [{ kind: 'gone', count: 1 }]);
  assert.equal(d.open('m1'), null);
  assert.equal(c.pending(), 0);
});

test('profile ttl 20 s is honoured; only 20 or 30 accepted', () => {
  const c = new FakeClock(); const d = new Disappear(c, 20);
  d.addIncoming('p', 'm1', B('x'), null, 0); d.open('m1');
  c.advance(19_999); assert.equal(d.has('m1'), true);
  c.advance(1); assert.equal(d.has('m1'), false);
  assert.throws(() => d.setTtl(25), /bad_ttl/);
  assert.throws(() => d.setTtl(0), /bad_ttl/);
  d.setTtl(30);
});

test('no timer value is ever exposed: view items carry no time fields; unopened items carry no text', () => {
  const c = new FakeClock(); const d = new Disappear(c);
  d.addIncoming('p', 'm1', B('hidden'), B('hq'), 0);
  d.addIncoming('p', 'm2', B('shown'), null, 0); d.open('m2');
  const v = d.view('p');
  const allowed = new Set(['kind', 'mid', 'dir', 'status', 'count', 'text', 'quote']);
  for (const it of v) for (const k of Object.keys(it)) assert.ok(allowed.has(k), 'unexpected field ' + k);
  assert.equal(v[0]!.text, undefined); assert.equal(v[0]!.quote, undefined); assert.equal(v[0]!.status, 'new');
  assert.equal(v[1]!.status, 'opened');
});

test('quote is deleted together with its reply', () => {
  const c = new FakeClock(); const d = new Disappear(c);
  const t = B('reply'), q = B('the quoted original');
  d.addIncoming('p', 'm1', t, q, 0);
  const o = d.open('m1')!;
  assert.equal(Buffer.from(o.quote!).toString(), 'the quoted original');
  c.advance(30_000);
  assert.ok(q.every((x) => x === 0));
  assert.deepEqual(d.view('p'), [{ kind: 'gone', count: 1 }]);
});

test('consecutive deletions merge into one placeholder; a message in between splits them', () => {
  const c = new FakeClock(); const d = new Disappear(c);
  for (const m of ['a', 'b', 'c']) { d.addIncoming('p', m, B(m), null, 0); d.open(m); }
  d.addIncoming('p', 'keep', B('k'), null, 0); // stays unopened
  for (const m of ['d', 'e']) { d.addIncoming('p', m, B(m), null, 0); d.open(m); }
  c.advance(30_000);
  assert.deepEqual(d.view('p').map((x) => [x.kind, x.count ?? x.mid]), [['gone', 3], ['msg', 'keep'], ['gone', 2]]);
});

test('deleting out of order still merges neighbours correctly', () => {
  const c = new FakeClock(); const d = new Disappear(c);
  for (const m of ['a', 'b', 'c']) d.addIncoming('p', m, B(m), null, 0);
  d.open('a'); c.advance(1000); d.open('c'); c.advance(1000); d.open('b');
  c.advance(30_000);
  assert.deepEqual(d.view('p'), [{ kind: 'gone', count: 3 }]);
});

test('sender copy is shown, then deleted at 30 s; it cannot be "opened"', () => {
  const c = new FakeClock(); const d = new Disappear(c);
  const t = B('my words');
  d.addOutgoing('p', 'o1', t, null);
  assert.equal(d.view('p')[0]!.status, 'sent');
  assert.equal(Buffer.from(d.textOf('o1')!).toString(), 'my words');
  assert.equal(d.open('o1'), null);
  c.advance(29_999); assert.equal(d.has('o1'), true);
  c.advance(1); assert.equal(d.has('o1'), false);
  assert.ok(t.every((x) => x === 0));
});

test('textOf is available only for opened or own messages', () => {
  const c = new FakeClock(); const d = new Disappear(c);
  d.addIncoming('p', 'm', B('t'), null, 0);
  assert.equal(d.textOf('m'), null);
  d.open('m');
  assert.ok(d.textOf('m'));
});

test('wipe() zeroes everything and clears timers; onChange fires per peer', () => {
  const c = new FakeClock(); const d = new Disappear(c);
  const seen: string[] = []; d.onChange = (p) => seen.push(p);
  const a = B('aa'), b = B('bb');
  d.addIncoming('p1', 'm1', a, null, 0); d.addOutgoing('p2', 'm2', b, null);
  assert.deepEqual(seen, ['p1', 'p2']);
  d.wipe();
  assert.ok(a.every((x) => x === 0) && b.every((x) => x === 0));
  assert.equal(d.size(), 0); assert.equal(c.pending(), 0);
});

test('duplicate mid is ignored and its bytes zeroed', () => {
  const c = new FakeClock(); const d = new Disappear(c);
  d.addIncoming('p', 'm', B('one'), null, 0);
  const dup = B('two');
  d.addIncoming('p', 'm', dup, null, 0);
  assert.ok(dup.every((x) => x === 0));
  assert.equal(d.view('p').length, 1);
});

test('FakeClock fires timers in order and never early', () => {
  const c = new FakeClock(); const order: number[] = [];
  c.setTimeout(() => order.push(2), 20); c.setTimeout(() => order.push(1), 10); const h = c.setTimeout(() => order.push(9), 15); c.clearTimeout(h);
  c.advance(9); assert.deepEqual(order, []);
  c.advance(11); assert.deepEqual(order, [1, 2]);
});
