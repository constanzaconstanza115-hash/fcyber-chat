// Local web UI server: static files + one WebSocket, both on 127.0.0.1 only.
// Protection against other websites and DNS rebinding: per-launch random token (URL fragment, so it is never sent in an HTTP
// request) required as the FIRST WebSocket message; exact Host and Origin checks; strict CSP; no CDN, no inline script.
import crypto from 'node:crypto';
import fs from 'node:fs';
import http from 'node:http';
import path from 'node:path';
import type { Duplex } from 'node:stream';
import { WebSocketServer, type WebSocket } from 'ws';
import { ChatError } from '@chat/protocol';
import type { ChatClient } from './core.ts';
import { qrSvg } from './qr.ts';

export const UI_DIR = path.join(import.meta.dirname, '..', '..', 'ui');
const FILES: Record<string, { file: string; type: string }> = {
  '/': { file: 'index.html', type: 'text/html; charset=utf-8' },
  '/index.html': { file: 'index.html', type: 'text/html; charset=utf-8' },
  '/app.js': { file: 'app.js', type: 'text/javascript; charset=utf-8' },
  '/styles.css': { file: 'styles.css', type: 'text/css; charset=utf-8' },
  '/i18n/en.json': { file: 'i18n/en.json', type: 'application/json; charset=utf-8' },
  '/i18n/es.json': { file: 'i18n/es.json', type: 'application/json; charset=utf-8' },
};

export interface UiServer { url: string; port: number; token: string; close(): Promise<void> }

export function securityHeaders(port: number): Record<string, string> {
  return {
    'Content-Security-Policy': `default-src 'self'; connect-src 'self' ws://127.0.0.1:${port}; img-src 'self' data:; style-src 'self'; script-src 'self'; object-src 'none'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'`,
    'X-Frame-Options': 'DENY',
    'Referrer-Policy': 'no-referrer',
    'Cache-Control': 'no-store',
    'X-Content-Type-Options': 'nosniff',
  };
}

export async function startUiServer(client: ChatClient, opts: { port?: number; token?: string } = {}): Promise<UiServer> {
  const token = opts.token ?? crypto.randomBytes(32).toString('hex');
  const tokenBuf = Buffer.from(token);
  let port = 0;
  const hostOk = (h: string | undefined) => h === `127.0.0.1:${port}`;

  const server = http.createServer((req, res) => {
    const headers = securityHeaders(port);
    if (!hostOk(req.headers.host)) { res.writeHead(403, headers); res.end(); return; }
    if (req.method !== 'GET') { res.writeHead(405, headers); res.end(); return; }
    const url = new URL(req.url ?? '/', `http://127.0.0.1:${port}`);
    const f = FILES[url.pathname];
    if (!f) { res.writeHead(url.pathname === '/favicon.ico' ? 204 : 404, headers); res.end(); return; }
    try {
      const body = fs.readFileSync(path.join(UI_DIR, f.file));
      res.writeHead(200, { ...headers, 'Content-Type': f.type });
      res.end(body);
    } catch { res.writeHead(404, headers); res.end(); }
  });

  const wss = new WebSocketServer({ noServer: true, maxPayload: 64 * 1024 });
  const sockets = new Set<WebSocket>();

  server.on('upgrade', (req, socket: Duplex, head) => {
    if (!hostOk(req.headers.host) || req.headers.origin !== `http://127.0.0.1:${port}`) {
      socket.write('HTTP/1.1 403 Forbidden\r\nConnection: close\r\n\r\n');
      socket.destroy();
      return;
    }
    wss.handleUpgrade(req, socket, head, (ws) => onSocket(ws));
  });

  const send = (ws: WebSocket, obj: unknown) => { if (ws.readyState === 1) ws.send(JSON.stringify(obj)); };
  const dec = (b: Uint8Array | null | undefined) => (b ? Buffer.from(b).toString('utf8') : null);

  const contactsMsg = () => ({ t: 'contacts', contacts: client.contactViews() });
  const chatMsg = (uuid: string) => ({
    t: 'chat', uuid,
    items: client.chatView(uuid).map((x) => (x.kind === 'msg'
      ? { kind: 'msg', mid: x.mid, dir: x.dir, status: x.status, text: dec(x.text), quote: dec(x.quote) }
      : { kind: x.kind, count: x.count })),
  });
  const stateMsg = async () => ({
    t: 'state', alias: client.opts.alias, qr: client.myQr(), qr_svg: await qrSvg(client.myQr()),
    ttl: client.disappear.ttlSeconds(), contacts: client.contactViews(),
  });

  const onChange = (peer: string | null) => {
    for (const ws of sockets) {
      if (!(ws as WebSocket & { authed?: boolean }).authed) continue;
      send(ws, contactsMsg());
      if (peer) send(ws, chatMsg(peer));
    }
  };
  client.on('change', onChange);
  const onDrop = (code: string) => { for (const ws of sockets) if ((ws as WebSocket & { authed?: boolean }).authed) send(ws, { t: 'notice', code }); };
  client.on('drop', onDrop);

  function onSocket(ws: WebSocket & { authed?: boolean }) {
    sockets.add(ws);
    ws.authed = false;
    const authTimer = setTimeout(() => { if (!ws.authed) ws.close(4401); }, 5000);
    ws.on('close', () => { clearTimeout(authTimer); sockets.delete(ws); });
    ws.on('error', () => { /* ignore */ });
    ws.on('message', async (data, isBinary) => {
      try {
        if (isBinary) return ws.close(4400);
        const m = JSON.parse(data.toString()) as Record<string, unknown>;
        if (!ws.authed) {
          const given = Buffer.from(typeof m.token === 'string' ? m.token : '');
          if (m.t === 'auth' && given.length === tokenBuf.length && crypto.timingSafeEqual(given, tokenBuf)) { ws.authed = true; send(ws, { t: 'auth_ok' }); return; }
          return ws.close(4401);
        }
        await command(ws, m);
      } catch (e) {
        send(ws, { t: 'error', code: e instanceof ChatError ? e.code : 'internal' });
      }
    });
  }

  async function command(ws: WebSocket, m: Record<string, unknown>): Promise<void> {
    const str = (v: unknown) => (typeof v === 'string' ? v : '');
    switch (m.t) {
      case 'get_state': send(ws, await stateMsg()); break;
      case 'add_contact': {
        const c = await client.addContact(str(m.qr));
        send(ws, { t: 'added', uuid: c.uuid }); send(ws, contactsMsg()); break;
      }
      case 'select': {
        const uuid = str(m.uuid);
        send(ws, chatMsg(uuid));
        send(ws, { t: 'safety', uuid, ...client.safetyNumber(uuid) });
        break;
      }
      case 'send': {
        const bytes = Buffer.from(str(m.text), 'utf8');
        try { await client.sendText(str(m.to), bytes, typeof m.quote === 'string' ? m.quote : null); } finally { bytes.fill(0); }
        break;
      }
      case 'open': {
        const o = client.open(str(m.mid));
        if (o) send(ws, { t: 'opened', mid: str(m.mid), text: dec(o.text), quote: dec(o.quote) });
        break;
      }
      case 'wipe_chat': {
        const uuid = str(m.uuid);
        const r = await client.wipeChat(uuid);
        send(ws, { t: 'wiped', uuid, requested: r.requested });
        break;
      }
      case 'set_ttl': { const sec = Number(m.seconds); if (sec !== 20 && sec !== 30) throw new ChatError('bad_ttl'); client.setTtl(sec); } send(ws, { t: 'ttl', seconds: Number(m.seconds) }); break;
      default: send(ws, { t: 'error', code: 'bad_command' });
    }
  }

  await new Promise<void>((resolve, reject) => {
    server.once('error', reject);
    server.listen(opts.port ?? 0, '127.0.0.1', () => { port = (server.address() as import('node:net').AddressInfo).port; resolve(); });
  });
  return {
    url: `http://127.0.0.1:${port}/#t=${token}`, port, token,
    close: () => new Promise<void>((resolve) => {
      client.off('change', onChange);
      client.off('drop', onDrop);
      for (const ws of sockets) ws.terminate();
      wss.close();
      server.close(() => resolve());
      server.closeAllConnections?.();
    }),
  };
}
