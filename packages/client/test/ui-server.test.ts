// P1.15: wrong token, wrong Host, wrong Origin are refused; headers; static files; functional smoke test through the UI socket.
import test, { after, before } from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { WebSocket } from 'ws';
import { startUiServer, type UiServer } from '../src/ui-server.ts';
import type { ChatClient } from '../src/index.ts';
import { makeClient, makeTrustEnv, startRelay, waitFor, type RelayProc, type TrustEnv } from './harness.ts';

let relay: RelayProc; let trust: TrustEnv; let client: ChatClient; let bob: ChatClient; let ui: UiServer;
before(async () => {
  relay = await startRelay(); trust = makeTrustEnv();
  client = makeClient(relay.url, trust, 'alice'); bob = makeClient(relay.url, trust, 'bob');
  await client.start(); await bob.start();
  ui = await startUiServer(client);
});
after(async () => { await ui.close(); client.stop(); bob.stop(); await relay.stop(); trust.cleanup(); });

function httpGet(p: string, host?: string, method = 'GET'): Promise<{ status: number; headers: http.IncomingHttpHeaders; body: string }> {
  return new Promise((resolve, reject) => {
    const req = http.request({ host: '127.0.0.1', port: ui.port, path: p, method, headers: host ? { Host: host } : {} }, (res) => {
      let body = ''; res.on('data', (d) => { body += d; }); res.on('end', () => resolve({ status: res.statusCode!, headers: res.headers, body }));
    });
    req.on('error', reject); req.end();
  });
}
function openWs(origin: string | undefined, host?: string): Promise<{ ws: WebSocket; msgs: unknown[]; closed: Promise<number> } | { refused: number }> {
  return new Promise((resolve) => {
    const ws = new WebSocket(`ws://127.0.0.1:${ui.port}`, { origin, headers: host ? { Host: host } : {} });
    const msgs: unknown[] = [];
    const closed = new Promise<number>((r) => ws.on('close', (c) => r(c)));
    ws.on('message', (d) => msgs.push(JSON.parse(d.toString())));
    ws.on('open', () => resolve({ ws, msgs, closed }));
    ws.on('unexpected-response', (_req, res) => resolve({ refused: res.statusCode! }));
    ws.on('error', () => { /* handled via unexpected-response / close */ });
  });
}
const goodOrigin = () => `http://127.0.0.1:${ui.port}`;

test('the server listens on 127.0.0.1 only and the URL carries the token in the fragment', () => {
  assert.match(ui.url, new RegExp(`^http://127\\.0\\.0\\.1:${ui.port}/#t=[0-9a-f]{64}$`));
});

test('static files are served with the strict security headers; unknown paths, traversal and POST are refused', async () => {
  const r = await httpGet('/');
  assert.equal(r.status, 200);
  assert.match(r.body, /TEST CLIENT - NOT FOR REAL SECRETS/);
  const csp = String(r.headers['content-security-policy']);
  assert.match(csp, /default-src 'self'/);
  assert.ok(csp.includes(`connect-src 'self' ws://127.0.0.1:${ui.port}`));
  assert.doesNotMatch(csp, /unsafe-inline|unsafe-eval|\*/);
  assert.equal(r.headers['x-frame-options'], 'DENY');
  assert.equal(r.headers['referrer-policy'], 'no-referrer');
  assert.equal(r.headers['cache-control'], 'no-store');
  for (const p of ['/app.js', '/styles.css', '/i18n/en.json', '/i18n/es.json']) assert.equal((await httpGet(p)).status, 200, p);
  for (const p of ['/../package.json', '/%2e%2e/package.json', '/packages/ui/app.js', '/nope']) assert.equal((await httpGet(p)).status, 404, p);
  assert.equal((await httpGet('/', undefined, 'POST')).status, 405);
});

test('wrong Host header is refused (DNS rebinding)', async () => {
  assert.equal((await httpGet('/', 'evil.example:' + ui.port)).status, 403);
  assert.equal((await httpGet('/', 'localhost:' + ui.port)).status, 403);
  assert.equal((await httpGet('/', '127.0.0.1')).status, 403);
  const w = await openWs(goodOrigin(), 'evil.example:' + ui.port);
  assert.ok('refused' in w && w.refused === 403);
});

test('wrong or missing Origin is refused on the WebSocket', async () => {
  for (const o of ['http://evil.example', 'http://localhost:' + ui.port, 'http://127.0.0.1:1', 'null', undefined]) {
    const w = await openWs(o);
    assert.ok('refused' in w && w.refused === 403, 'origin ' + String(o));
  }
});

test('wrong token closes the socket without any data; first message other than auth too; no token timeout', async () => {
  for (const first of [{ t: 'auth', token: 'x'.repeat(64) }, { t: 'auth', token: '' }, { t: 'auth' }, { t: 'get_state' }]) {
    const w = await openWs(goodOrigin());
    assert.ok(!('refused' in w));
    if ('refused' in w) return;
    w.ws.send(JSON.stringify(first));
    assert.equal(await w.closed, 4401);
    assert.deepEqual(w.msgs, [], 'nothing sent to an unauthenticated socket');
  }
  const w = await openWs(goodOrigin());
  if ('refused' in w) return assert.fail();
  w.ws.send(Buffer.from([1, 2, 3]));
  assert.equal(await w.closed, 4400);
});

test('correct token: state, add contact, send, open and safety numbers work through the UI socket; texts of unopened messages never reach the UI', async () => {
  const w = await openWs(goodOrigin());
  if ('refused' in w) return assert.fail();
  const next = async (pred: (m: Record<string, unknown>) => boolean) => { await waitFor(() => w.msgs.some((m) => pred(m as Record<string, unknown>)), 'ui message'); return w.msgs.find((m) => pred(m as Record<string, unknown>)) as Record<string, unknown>; };
  w.ws.send(JSON.stringify({ t: 'auth', token: ui.token }));
  await next((m) => m.t === 'auth_ok');
  w.ws.send(JSON.stringify({ t: 'get_state' }));
  const st = await next((m) => m.t === 'state');
  assert.equal(st.alias, 'alice');
  assert.match(String(st.qr), /^CHAT1:/);
  assert.match(String(st.qr_svg), /^<svg/);
  w.ws.send(JSON.stringify({ t: 'add_contact', qr: 'junk' }));
  assert.equal((await next((m) => m.t === 'error')).code, 'bad_qr');
  w.ws.send(JSON.stringify({ t: 'add_contact', qr: bob.myQr() }));
  await next((m) => m.t === 'added');
  await bob.addContact(client.myQr());
  w.ws.send(JSON.stringify({ t: 'select', uuid: bob.uuid }));
  const sf = await next((m) => m.t === 'safety');
  assert.match(String(sf.classical), /^\d{60}$/);
  // Bob sends; the UI sees only a "new" item without text
  w.msgs.length = 0;
  await bob.sendText(client.uuid, Buffer.from('hello from bob'));
  const chat1 = await next((m) => m.t === 'chat' && (m.items as unknown[]).length === 1);
  const item = (chat1.items as Record<string, unknown>[])[0]!;
  assert.equal(item.status, 'new');
  assert.equal(item.text, null);
  assert.ok(!JSON.stringify(w.msgs).includes('hello from bob'), 'unopened text never sent to the page');
  w.ws.send(JSON.stringify({ t: 'open', mid: item.mid }));
  const op = await next((m) => m.t === 'opened');
  assert.equal(op.text, 'hello from bob');
  // reply through the UI
  w.ws.send(JSON.stringify({ t: 'send', to: bob.uuid, text: 'reply', quote: item.mid }));
  await waitFor(() => bob.disappear.unreadCount(client.uuid) === 1, 'reply delivered');
  const bm = bob.open(bob.chatView(client.uuid).find((x) => x.status === 'new')!.mid!)!;
  assert.equal(Buffer.from(bm.text).toString(), 'reply');
  assert.equal(Buffer.from(bm.quote!).toString(), 'hello from bob');
  w.msgs.length = 0;
  w.ws.send(JSON.stringify({ t: 'set_ttl', seconds: 25 }));
  assert.equal((await next((m) => m.t === 'error')).code, 'bad_ttl');
  w.ws.send(JSON.stringify({ t: 'set_ttl', seconds: 20 }));
  await next((m) => m.t === 'ttl');
  assert.equal(client.disappear.ttlSeconds(), 20);
  w.msgs.length = 0;
  w.ws.send(JSON.stringify({ t: 'nope' }));
  assert.equal((await next((m) => m.t === 'error')).code, 'bad_command');
  w.ws.close();
});
