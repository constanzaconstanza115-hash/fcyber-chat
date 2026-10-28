// Connection to the relay (JSON text frames over WebSocket, binary values base64url). Uses Node's built-in WebSocket client.
import { b64u, fromB64u, type Buf } from '@chat/protocol';

export interface Delivery { mid: Buf; body: Buf; ageMin: number }
type Json = Record<string, unknown>;

export class RelayError extends Error {
  readonly code: string;
  constructor(code: string) { super(code); this.name = 'RelayError'; this.code = code; }
}

export class RelayConn {
  private ws: WebSocket | null = null;
  private pending: { resolve: (m: Json) => void; reject: (e: Error) => void }[] = [];
  onDeliver: (d: Delivery) => void = () => {};
  onClose: () => void = () => {};

  async connect(url: string, timeoutMs = 5000): Promise<void> {
    await new Promise<void>((resolve, reject) => {
      const ws = new WebSocket(url);
      const timer = setTimeout(() => { reject(new RelayError('connect_timeout')); try { ws.close(); } catch { /* ignore */ } }, timeoutMs);
      ws.onopen = () => { clearTimeout(timer); resolve(); };
      ws.onerror = () => { clearTimeout(timer); reject(new RelayError('connect_failed')); };
      ws.onmessage = (ev) => this.onMessage(ev.data);
      ws.onclose = () => {
        for (const p of this.pending.splice(0)) p.reject(new RelayError('closed'));
        this.ws = null;
        this.onClose();
      };
      this.ws = ws;
    });
  }

  private onMessage(data: unknown): void {
    if (typeof data !== 'string') return;
    let m: Json;
    try { m = JSON.parse(data) as Json; } catch { return; }
    if (m.t === 'deliver') {
      const mid = fromB64u(m.mid, 16), body = fromB64u(m.body);
      if (mid && body && typeof m.age_min === 'number') this.onDeliver({ mid, body, ageMin: m.age_min });
      return;
    }
    this.pending.shift()?.resolve(m);
  }

  /** Relay answers requests in order, so a FIFO of waiters is enough. */
  private request(obj: Json): Promise<Json> {
    return new Promise((resolve, reject) => {
      if (!this.ws || this.ws.readyState !== 1) return reject(new RelayError('not_connected'));
      this.pending.push({ resolve, reject });
      this.ws.send(JSON.stringify(obj));
    });
  }
  private async expectOk(obj: Json): Promise<void> {
    const r = await this.request(obj);
    if (r.t === 'error') throw new RelayError(String(r.reason));
    if (r.t !== 'ok') throw new RelayError('unexpected');
  }

  listen(secret: Uint8Array): Promise<void> { return this.expectOk({ t: 'listen', secret: b64u(secret) }); }
  putBundle(secret: Uint8Array, bundle: Uint8Array): Promise<void> { return this.expectOk({ t: 'put_bundle', secret: b64u(secret), bundle: b64u(bundle) }); }
  async getBundle(inbox: Uint8Array): Promise<Buf> {
    const r = await this.request({ t: 'get_bundle', inbox: b64u(inbox) });
    if (r.t === 'error') throw new RelayError(String(r.reason));
    const b = r.t === 'bundle' ? fromB64u(r.bundle) : null;
    if (!b) throw new RelayError('unexpected');
    return b;
  }
  send(to: Uint8Array, mid: Uint8Array, body: Uint8Array): Promise<void> { return this.expectOk({ t: 'send', to: b64u(to), mid: b64u(mid), body: b64u(body) }); }
  ack(mid: Uint8Array): Promise<void> { return this.expectOk({ t: 'ack', mid: b64u(mid) }); }
  close(): void { try { this.ws?.close(); } catch { /* ignore */ } }
}
