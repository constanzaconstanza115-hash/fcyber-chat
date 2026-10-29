// "Delete chat" through the UI socket: what the page is sent, and that the CSP did not change.
import test, { after, before } from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { WebSocket } from 'ws';
import { startUiServer, securityHeaders, type UiServer } from '../src/ui-server.ts';
import type { ChatClient } from '../src/index.ts';
import { makeClient, makeTrustEnv, startRelay, text, sleep, waitFor, type RelayProc, type TrustEnv } from './harness.ts';

let relay: RelayProc; let trust: TrustEnv; let alice: ChatClient; let bob: ChatClient; let uiA: UiServer; let uiB: UiServer;
before(async () => {
  relay = await startRelay(); trust = makeTrustEnv();
  alice = makeClient(relay.url, trust, 'alice'); bob = makeClient(relay.url, trust, 'bob');
  await alice.start(); await bob.start(); await alice.addContact(bob.myQr()); await bob.addContact(alice.myQr());
  uiA = await startUiServer(alice); uiB = await startUiServer(bob);
});
after(async () => { await uiA.close(); await uiB.close(); alice.stop(); bob.stop(); await relay.stop(); trust.cleanup(); });

async function connect(ui: UiServer) {
  const msgs: Record<string, unknown>[] = [];
  const ws = new WebSocket(`ws://127.0.0.1:${ui.port}`, { origin: `http://127.0.0.1:${ui.port}` });
  ws.on('message', (d) => msgs.push(JSON.parse(d.toString())));
  await new Promise<void>((r) => ws.on('open', () => r()));
  ws.send(JSON.stringify({ t: 'auth', token: ui.token }));
  await waitFor(() => msgs.some((m) => m.t === 'auth_ok'), 'auth');
  return { ws, msgs, find: (p: (m: Record<string, unknown>) => boolean) => waitFor(() => msgs.some(p), 'ui message').then(() => msgs.filter(p).pop()!) };
}
const items = (m: Record<string, unknown>) => m.items as Record<string, unknown>[];

test('wipe_chat through the UI socket: the page receives an empty chat and a neutral preview, no old text; the other page gets the neutral line', async () => {
  const pa = await connect(uiA), pb = await connect(uiB);
  await alice.sendText(bob.uuid, text('visible-then-gone'));
  await waitFor(() => bob.disappear.unreadCount(alice.uuid) === 1, 'delivered');
  pb.ws.send(JSON.stringify({ t: 'select', uuid: alice.uuid }));
  const first = items(await pb.find((m) => m.t === 'chat' && items(m).length === 1));
  pb.ws.send(JSON.stringify({ t: 'open', mid: first[0]!.mid }));
  await pb.find((m) => m.t === 'chat' && items(m)[0]?.text === 'visible-then-gone');
  pa.ws.send(JSON.stringify({ t: 'select', uuid: bob.uuid }));
  await pa.find((m) => m.t === 'chat' && items(m).some((x) => x.text === 'visible-then-gone'));

  await sleep(300); // let in-flight updates from the setup arrive before we start judging
  pa.msgs.length = 0; pb.msgs.length = 0;
  pa.ws.send(JSON.stringify({ t: 'wipe_chat', uuid: bob.uuid }));
  const w = await pa.find((m) => m.t === 'wiped');
  assert.deepEqual({ uuid: w.uuid, requested: w.requested }, { uuid: bob.uuid, requested: true });
  assert.deepEqual(items(await pa.find((m) => m.t === 'chat')), []);
  const contactsA = (await pa.find((m) => m.t === 'contacts')).contacts as Record<string, unknown>[];
  assert.equal(contactsA[0]!.preview, 'none');
  assert.equal(contactsA[0]!.unread, 0);
  assert.ok(!JSON.stringify(pa.msgs).includes('visible-then-gone'), 'no old text in anything sent to the page after the wipe');

  const chatB = await pb.find((m) => m.t === 'chat' && items(m).length === 1 && items(m)[0]!.kind === 'peerwiped');
  assert.deepEqual(items(chatB), [{ kind: 'peerwiped' }]);
  const contactsB = (await pb.find((m) => m.t === 'contacts' && (m.contacts as Record<string, unknown>[])[0]!.preview === 'wiped')).contacts as Record<string, unknown>[];
  assert.equal(contactsB[0]!.unread, 0);
  assert.ok(!JSON.stringify(pb.msgs).includes('visible-then-gone'));

  pa.msgs.length = 0;
  pa.ws.send(JSON.stringify({ t: 'wipe_chat', uuid: 'nobody' }));
  assert.equal((await pa.find((m) => m.t === 'error')).code, 'unknown_contact');
  pa.ws.close(); pb.ws.close();
});

test('the Content-Security-Policy is unchanged by the Delete chat feature', async () => {
  assert.equal(securityHeaders(1234)['Content-Security-Policy'], "default-src 'self'; connect-src 'self' ws://127.0.0.1:1234; img-src 'self' data:; style-src 'self'; script-src 'self'; object-src 'none'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'");
  const h = await new Promise<http.IncomingHttpHeaders>((res) => http.get({ host: '127.0.0.1', port: uiA.port, path: '/' }, (x) => { x.resume(); res(x.headers); }));
  assert.equal(h['content-security-policy'], securityHeaders(uiA.port)['Content-Security-Policy']);
});
