// The phones' side of the relay: each phone holds one outbound WebSocket (/v1/phone), proves it holds its device key,
// and answers MCP HTTP requests the relay frames over that socket. docs/AI-ACCESS.md § Phone ⇄ relay protocol.
import crypto from 'node:crypto';
import { EventEmitter } from 'node:events';
import { WebSocketServer } from 'ws';
import { deviceIdFor, randomToken, RateLimiter, clientIp } from './util.js';

const HELLO_CONTEXT = 'szfiles-relay-hello-v1\n';
const PING_MS = 25_000;
const HEAD_TIMEOUT_MS = 60_000;
const MAX_STREAMS = 32;
// Request headers the phone's MCP server needs; everything else (Authorization above all) stays at the relay.
const REQ_HEADERS = ['content-type', 'accept', 'mcp-session-id', 'mcp-protocol-version', 'last-event-id'];
const RES_HEADERS = ['content-type', 'mcp-session-id', 'cache-control'];

export class Phones extends EventEmitter {
  constructor({ store, publicBase }) {
    super();
    this.store = store;
    this.publicBase = publicBase;
    this.devices = new Map(); // dev -> { ws, streams: Map<id, stream>, next }
    this.limits = new RateLimiter();
    this.wss = new WebSocketServer({ noServer: true, maxPayload: 4 * 1024 * 1024, perMessageDeflate: false });
  }

  isOnline(dev) { return this.devices.has(dev); }

  send(dev, msg) {
    const d = this.devices.get(dev);
    if (!d) return false;
    d.ws.send(JSON.stringify(msg));
    return true;
  }

  handleUpgrade(req, socket, head) {
    if (!this.limits.hit(`hello:${clientIp(req)}`, 30, 60_000)) {
      socket.end('HTTP/1.1 429 Too Many Requests\r\nconnection: close\r\n\r\n');
      return;
    }
    this.wss.handleUpgrade(req, socket, head, (ws) => this.#onSocket(ws));
  }

  #onSocket(ws) {
    const nonce = randomToken(24);
    let dev = null;
    let alive = true;
    const helloTimer = setTimeout(() => ws.close(4000, 'hello timeout'), 10_000);
    const pinger = setInterval(() => {
      if (!alive) return ws.terminate();
      alive = false;
      ws.ping();
    }, PING_MS);
    ws.on('pong', () => { alive = true; });
    ws.send(JSON.stringify({ t: 'challenge', v: 1, nonce }));

    ws.on('message', (raw, isBinary) => {
      alive = true;
      let msg;
      try { msg = JSON.parse(isBinary ? raw.toString('utf8') : raw.toString()); } catch { return ws.close(4002, 'bad json'); }
      if (!msg || typeof msg.t !== 'string') return;
      if (!dev) {
        if (msg.t !== 'hello') return ws.close(4003, 'hello first');
        clearTimeout(helloTimer);
        dev = this.#hello(ws, nonce, msg);
        if (!dev) ws.close(4004, 'bad signature');
        return;
      }
      this.#onMessage(dev, ws, msg);
    });

    ws.on('close', () => {
      clearTimeout(helloTimer);
      clearInterval(pinger);
      if (!dev) return;
      const d = this.devices.get(dev);
      if (!d || d.ws !== ws) return;
      this.devices.delete(dev);
      for (const s of d.streams.values()) this.#failStream(s, 502);
      this.emit('offline', dev);
    });
    ws.on('error', () => {});
  }

  #hello(ws, nonce, msg) {
    let key, sig;
    try {
      key = Buffer.from(String(msg.key), 'base64url');
      sig = Buffer.from(String(msg.sig), 'base64url');
      const pub = crypto.createPublicKey({ key, format: 'der', type: 'spki' });
      if (pub.asymmetricKeyType !== 'ec' || pub.asymmetricKeyDetails?.namedCurve !== 'prime256v1') return null;
      const ok = crypto.verify('sha256', Buffer.from(HELLO_CONTEXT + nonce), { key: pub, dsaEncoding: 'der' }, sig);
      if (!ok) return null;
    } catch {
      return null;
    }
    const dev = deviceIdFor(key);
    const old = this.devices.get(dev);
    if (old) {
      // A newer connection from the same phone wins (e.g. the network changed and the old socket has not timed out).
      this.devices.delete(dev);
      for (const s of old.streams.values()) this.#failStream(s, 502);
      old.ws.close(4001, 'replaced');
    }
    this.devices.set(dev, { ws, streams: new Map(), next: 1 });
    const dropped = Array.isArray(msg.grants) ? this.store.sync(dev, msg.grants.map(String)) : [];
    ws.send(JSON.stringify({ t: 'welcome', device: dev, base: `${this.publicBase}/${dev}`, dropped }));
    this.emit('online', dev);
    return dev;
  }

  #onMessage(dev, ws, msg) {
    const d = this.devices.get(dev);
    if (!d || d.ws !== ws) return;
    switch (msg.t) {
      case 'res': {
        const s = d.streams.get(String(msg.id));
        if (!s || s.headSent) return;
        clearTimeout(s.timer);
        s.headSent = true;
        const headers = { 'x-accel-buffering': 'no' };
        const from = msg.headers && typeof msg.headers === 'object' ? msg.headers : {};
        for (const [k, v] of Object.entries(from)) {
          if (RES_HEADERS.includes(k.toLowerCase()) && typeof v === 'string') headers[k.toLowerCase()] = v;
        }
        const status = Number.isInteger(msg.status) && msg.status >= 200 && msg.status < 600 ? msg.status : 502;
        s.res.writeHead(status, headers);
        if (typeof msg.body === 'string') {
          s.res.end(Buffer.from(msg.body, 'base64'));
          d.streams.delete(s.id);
        } else {
          s.res.flushHeaders();
        }
        return;
      }
      case 'data': {
        const s = d.streams.get(String(msg.id));
        if (s?.headSent && typeof msg.data === 'string') s.res.write(Buffer.from(msg.data, 'base64'));
        return;
      }
      case 'end': {
        const s = d.streams.get(String(msg.id));
        if (!s) return;
        d.streams.delete(s.id);
        if (s.headSent) s.res.end();
        else this.#failStream(s, 502);
        return;
      }
      case 'approve.answer':
        this.emit('answer', dev, msg);
        return;
      case 'revoke':
        if (typeof msg.grant === 'string') {
          const g = this.store.get(msg.grant);
          if (g && g.dev === dev) this.store.delete(msg.grant);
          this.#endGrantStreams(d, msg.grant);
          ws.send(JSON.stringify({ t: 'revoked', grant: msg.grant }));
        }
        return;
      case 'sync':
        if (Array.isArray(msg.grants)) {
          const dropped = this.store.sync(dev, msg.grants.map(String));
          ws.send(JSON.stringify({ t: 'synced', dropped }));
        }
        return;
      default:
        return;
    }
  }

  #endGrantStreams(d, grant) {
    for (const s of [...d.streams.values()]) {
      if (s.grant !== grant) continue;
      d.streams.delete(s.id);
      if (s.headSent) s.res.end();
      else this.#failStream(s, 401);
    }
  }

  #failStream(s, status) {
    clearTimeout(s.timer);
    if (s.res.writableEnded) return;
    if (s.headSent) return void s.res.end();
    const body = JSON.stringify({
      jsonrpc: '2.0',
      id: null,
      error: { code: -32000, message: status === 504 ? 'The phone did not answer in time.' : 'The phone disconnected.' },
    });
    s.res.writeHead(status, { 'content-type': 'application/json', 'cache-control': 'no-store' });
    s.res.end(body);
  }

  /**
   * Forwards one MCP HTTP request to the phone. Returns false when the phone is not connected; otherwise the phone's
   * answer (or a 502/504) is written to `res`.
   */
  forward(dev, grant, req, res, body) {
    const d = this.devices.get(dev);
    if (!d) return false;
    if (d.streams.size >= MAX_STREAMS) {
      res.writeHead(429, { 'retry-after': '2', 'content-type': 'application/json' });
      res.end(JSON.stringify({ jsonrpc: '2.0', id: null, error: { code: -32000, message: 'Too many requests at once.' } }));
      return true;
    }
    const id = String(d.next++);
    const headers = {};
    for (const h of REQ_HEADERS) if (typeof req.headers[h] === 'string') headers[h] = req.headers[h];
    const s = { id, grant: grant.id, res, headSent: false, timer: null };
    s.timer = setTimeout(() => {
      d.streams.delete(id);
      this.send(dev, { t: 'cancel', id });
      this.#failStream(s, 504);
    }, HEAD_TIMEOUT_MS);
    d.streams.set(id, s);
    res.on('close', () => {
      if (d.streams.get(id) === s) {
        d.streams.delete(id);
        clearTimeout(s.timer);
        this.send(dev, { t: 'cancel', id });
      }
    });
    d.ws.send(JSON.stringify({
      t: 'req',
      id,
      grant: grant.id,
      connector: grant.cid,
      method: req.method,
      headers,
      body: body.length ? body.toString('base64') : undefined,
    }));
    return true;
  }
}
