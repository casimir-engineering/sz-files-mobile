// SZ Files MCP relay: makes the MCP server inside the SZ Files Android app reachable as a remote MCP connector
// (Claude, ChatGPT, any remote MCP client). docs/AI-ACCESS.md has the whole design.
import http from 'node:http';
import path from 'node:path';
import { Store } from './store.js';
import { Phones } from './phones.js';
import { OAuth } from './oauth.js';
import { connectorInfoPage } from './pages.js';
import { CONNECTOR_ID_RE, DEVICE_ID_RE, HttpError, RateLimiter, readBody, sendJson } from './util.js';

const PUBLIC_BASE = (process.env.RELAY_PUBLIC_BASE || 'https://files-ai.meerkat.orgabots.com').replace(/\/+$/, '');
const PORT = Number(process.env.RELAY_PORT || 8080);
const HOST = process.env.RELAY_HOST || '0.0.0.0';
const DATA = process.env.RELAY_DATA_DIR || path.resolve('data');
const MAX_MCP_BODY = 8 * 1024 * 1024;

const store = new Store(DATA);
const phones = new Phones({ store, publicBase: PUBLIC_BASE });
const oauth = new OAuth({ store, phones, publicBase: PUBLIC_BASE });
const limits = new RateLimiter();

const CORS = {
  'access-control-allow-origin': '*',
  'access-control-allow-methods': 'GET, POST, DELETE, OPTIONS',
  'access-control-allow-headers': 'authorization, content-type, accept, mcp-session-id, mcp-protocol-version, last-event-id',
  'access-control-expose-headers': 'mcp-session-id, www-authenticate',
  'access-control-max-age': '600',
};

function unauthorized(res, req, dev, cid, hadToken) {
  const challenge = `Bearer resource_metadata="${oauth.resourceMetadataUrl(dev, cid)}", scope="files"`
    + (hadToken ? ', error="invalid_token"' : '');
  const accept = req.headers.accept || '';
  if (req.method === 'GET' && accept.includes('text/html') && !accept.includes('text/event-stream')) {
    return connectorInfoPage(res, { 'www-authenticate': challenge, ...CORS });
  }
  sendJson(res, 401, { error: 'invalid_token', error_description: 'Authorization needed' }, { 'www-authenticate': challenge, ...CORS });
}

async function mcp(req, res, dev, cid) {
  if (!['GET', 'POST', 'DELETE'].includes(req.method)) return sendJson(res, 405, { error: 'method not allowed' }, CORS);
  const grant = oauth.check(req, dev, cid);
  if (!grant) return unauthorized(res, req, dev, cid, Boolean(req.headers.authorization));
  if (!limits.hit(`mcp:${grant.id}`, 600, 60_000)) {
    return sendJson(res, 429, { jsonrpc: '2.0', id: null, error: { code: -32000, message: 'Too many requests; slow down.' } },
      { 'retry-after': '10', ...CORS });
  }
  const body = req.method === 'POST' ? await readBody(req, MAX_MCP_BODY) : Buffer.alloc(0);
  for (const [k, v] of Object.entries(CORS)) res.setHeader(k, v);
  if (!phones.forward(dev, grant, req, res, body)) {
    sendJson(res, 503, {
      jsonrpc: '2.0', id: null,
      error: { code: -32000, message: 'The phone can’t be reached right now. Open SZ Files on the phone and try again.' },
    }, { 'retry-after': '30' });
  }
}

const WELL_KNOWN = /^\/\.well-known\/(oauth-protected-resource|oauth-authorization-server|openid-configuration)\/([a-z2-7]+)\/([a-z2-7]+)$/;
const SUFFIX_WELL_KNOWN = /^\/([a-z2-7]+)\/([a-z2-7]+)\/\.well-known\/(oauth-protected-resource|oauth-authorization-server|openid-configuration)$/;
const CONNECTOR = /^\/([a-z2-7]+)\/([a-z2-7]+)(\/[a-z/]*)?$/;

async function route(req, res) {
  const url = new URL(req.url, PUBLIC_BASE);
  const p = url.pathname;
  if (req.method === 'OPTIONS') { res.writeHead(204, CORS); return res.end(); }
  if (p === '/healthz') return sendJson(res, 200, { ok: true });

  let m = WELL_KNOWN.exec(p);
  let kind, dev, cid;
  if (m) [, kind, dev, cid] = m;
  else if ((m = SUFFIX_WELL_KNOWN.exec(p))) [, dev, cid, kind] = m;
  if (kind) {
    if (!DEVICE_ID_RE.test(dev) || !CONNECTOR_ID_RE.test(cid)) return sendJson(res, 404, { error: 'not found' }, CORS);
    const doc = kind === 'oauth-protected-resource' ? oauth.protectedResourceMetadata(dev, cid) : oauth.authServerMetadata(dev, cid);
    return sendJson(res, 200, doc, { ...CORS, 'cache-control': 'public, max-age=300' });
  }

  m = CONNECTOR.exec(p);
  if (!m || !DEVICE_ID_RE.test(m[1]) || !CONNECTOR_ID_RE.test(m[2])) return sendJson(res, 404, { error: 'not found' });
  [, dev, cid] = m;
  const sub = m[3] || '';
  switch (sub) {
    case '':
    case '/':
      return mcp(req, res, dev, cid);
    case '/authorize':
      if (req.method !== 'GET') break;
      return oauth.authorize(req, res, dev, cid, url);
    case '/authorize/wait':
      if (req.method !== 'GET') break;
      return oauth.waitStatus(res, dev, cid, url);
    case '/token':
      if (req.method !== 'POST') break;
      for (const [k, v] of Object.entries(CORS)) res.setHeader(k, v);
      return oauth.token(req, res, dev, cid);
    case '/register':
      if (req.method !== 'POST') break;
      for (const [k, v] of Object.entries(CORS)) res.setHeader(k, v);
      return oauth.register(req, res, dev, cid);
    case '/revoke':
      if (req.method !== 'POST') break;
      for (const [k, v] of Object.entries(CORS)) res.setHeader(k, v);
      return oauth.revoke(req, res, dev, cid);
    default:
      return sendJson(res, 404, { error: 'not found' });
  }
  sendJson(res, 405, { error: 'method not allowed' });
}

const server = http.createServer((req, res) => {
  route(req, res).catch((e) => {
    if (res.headersSent) return res.destroy();
    const status = e instanceof HttpError ? e.status : 500;
    if (status === 500) console.error('request failed:', e?.stack || e);
    sendJson(res, status, { error: status === 500 ? 'server_error' : e.message });
  });
});
server.requestTimeout = 0; // MCP GET streams stay open; the ingress bounds idle time.
server.headersTimeout = 20_000;
server.on('upgrade', (req, socket, head) => {
  if (new URL(req.url, PUBLIC_BASE).pathname !== '/v1/phone') return socket.destroy();
  phones.handleUpgrade(req, socket, head);
});
server.listen(PORT, HOST, () => console.log(`szfiles-mcp-relay on ${HOST}:${PORT} for ${PUBLIC_BASE}`));
for (const sig of ['SIGTERM', 'SIGINT']) process.on(sig, () => process.exit(0));
