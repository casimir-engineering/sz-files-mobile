// OAuth 2.1 for remote MCP clients (Claude, ChatGPT, any other), one authorization server per connector:
// issuer = resource = https://<host>/<device>/<connector>. The consent step is the approval sheet on the phone.
// docs/AI-ACCESS.md § Remote connectors.
import {
  HttpError, RateLimiter, b64url, clientIp, openBlob, parseParams, randomToken, readBody, safeEqual, sendJson, sha256,
  signBlob,
} from './util.js';
import { isMetadataClientId, resolveMetadataClient } from './cimd.js';
import { waitingPage, errorPage } from './pages.js';

const ACCESS_TTL_S = 3600;
const PENDING_TTL_MS = 5 * 60_000;
const CODE_TTL_MS = 60_000;
const GRANT_ID_RE = /^[A-Za-z0-9_-]{16,64}$/;
const MAX_GRANTS_PER_DEVICE = 200;

const isLoopback = (u) => u.protocol === 'http:' && ['localhost', '127.0.0.1', '[::1]'].includes(u.hostname);

/** Exact match, except loopback redirects, which match with the port ignored (RFC 8252 § 7.3). */
function redirectMatches(registered, given) {
  if (registered === given) return true;
  let a, b;
  try { a = new URL(registered); b = new URL(given); } catch { return false; }
  if (!isLoopback(a) || !isLoopback(b)) return false;
  return a.hostname === b.hostname && a.pathname === b.pathname && a.search === b.search;
}

function validRedirect(uri) {
  if (typeof uri !== 'string' || uri.length > 2000) return false;
  try {
    const u = new URL(uri);
    if (u.hash) return false;
    return u.protocol === 'https:' || isLoopback(u) || !['http:', 'javascript:', 'data:', 'file:', 'vbscript:'].includes(u.protocol);
  } catch {
    return false;
  }
}

const sameResource = (a, b) => {
  const norm = (s) => { try { const u = new URL(s); return `${u.protocol}//${u.host.toLowerCase()}${u.pathname.replace(/\/+$/, '')}`; } catch { return null; } };
  return norm(a) !== null && norm(a) === norm(b);
};

export class OAuth {
  constructor({ store, phones, publicBase }) {
    this.store = store;
    this.phones = phones;
    this.publicBase = publicBase;
    this.secret = store.secret;
    this.limits = new RateLimiter();
    this.pending = new Map(); // pid -> pending authorization
    this.codes = new Map(); // code -> issued code
    phones.on('online', (dev) => this.#sendPending(dev));
    phones.on('answer', (dev, msg) => this.#onAnswer(dev, msg));
    setInterval(() => this.#sweep(), 10_000).unref();
  }

  base(dev, cid) { return `${this.publicBase}/${dev}/${cid}`; }

  protectedResourceMetadata(dev, cid) {
    const base = this.base(dev, cid);
    return {
      resource: base,
      authorization_servers: [base],
      scopes_supported: ['files'],
      bearer_methods_supported: ['header'],
      resource_name: 'SZ Files',
    };
  }

  authServerMetadata(dev, cid) {
    const base = this.base(dev, cid);
    return {
      issuer: base,
      authorization_endpoint: `${base}/authorize`,
      token_endpoint: `${base}/token`,
      registration_endpoint: `${base}/register`,
      revocation_endpoint: `${base}/revoke`,
      response_types_supported: ['code'],
      response_modes_supported: ['query'],
      grant_types_supported: ['authorization_code', 'refresh_token'],
      code_challenge_methods_supported: ['S256'],
      token_endpoint_auth_methods_supported: ['none'],
      revocation_endpoint_auth_methods_supported: ['none'],
      scopes_supported: ['files'],
      client_id_metadata_document_supported: true,
      authorization_response_iss_parameter_supported: true,
    };
  }

  resourceMetadataUrl(dev, cid) {
    return `${this.publicBase}/.well-known/oauth-protected-resource/${dev}/${cid}`;
  }

  // ---- Dynamic client registration (RFC 7591): stateless, the client_id is the signed registration itself.
  async register(req, res, dev, cid) {
    if (!this.limits.hit(`reg:${clientIp(req)}`, 30, 600_000)) return sendJson(res, 429, { error: 'slow_down' });
    const body = await readBody(req, 64 * 1024);
    let meta;
    try { meta = JSON.parse(body.toString('utf8')); } catch { meta = null; }
    if (!meta || typeof meta !== 'object') return sendJson(res, 400, { error: 'invalid_client_metadata' });
    const uris = Array.isArray(meta.redirect_uris) ? meta.redirect_uris : [];
    if (!uris.length || uris.length > 10 || !uris.every(validRedirect)) {
      return sendJson(res, 400, { error: 'invalid_redirect_uri', error_description: 'redirect_uris must be https or loopback URLs' });
    }
    const name = typeof meta.client_name === 'string' ? meta.client_name.trim().slice(0, 80) : '';
    const clientUri = typeof meta.client_uri === 'string' && meta.client_uri.length < 300 ? meta.client_uri : undefined;
    const issuedAt = Math.floor(Date.now() / 1000);
    const clientId = signBlob(this.secret, 'szfc', { n: name, r: uris, u: clientUri });
    sendJson(res, 201, {
      client_id: clientId,
      client_id_issued_at: issuedAt,
      client_name: name || undefined,
      client_uri: clientUri,
      redirect_uris: uris,
      grant_types: ['authorization_code', 'refresh_token'],
      response_types: ['code'],
      token_endpoint_auth_method: 'none',
    });
  }

  /** { id, name, host|null, redirectUris, metadata: bool } or throws HttpError(400). */
  async #client(clientId) {
    if (typeof clientId !== 'string' || !clientId) throw new HttpError(400, 'The request names no app (client_id).');
    if (isMetadataClientId(clientId)) {
      try {
        const c = await resolveMetadataClient(clientId);
        return { id: clientId, name: c.name, host: c.host, redirectUris: c.redirectUris, metadata: true };
      } catch (e) {
        throw new HttpError(400, `The app’s description could not be read (${e.message}).`);
      }
    }
    const reg = openBlob(this.secret, 'szfc', clientId);
    if (!reg) throw new HttpError(400, 'This app is not registered here.');
    return { id: clientId, name: reg.n || '', host: null, redirectUris: reg.r, metadata: false };
  }

  // ---- Authorization: the browser waits on "Approve on your phone" while the phone shows its sheet.
  async authorize(req, res, dev, cid, url) {
    const q = Object.fromEntries(url.searchParams);
    if (!this.limits.hit(`auth:${clientIp(req)}`, 30, 600_000)) return errorPage(res, 429, 'Too many attempts. Wait a few minutes.');
    let client;
    try { client = await this.#client(q.client_id); } catch (e) { return errorPage(res, e.status || 400, e.message); }
    let redirectUri = q.redirect_uri;
    if (!redirectUri && client.redirectUris.length === 1) redirectUri = client.redirectUris[0];
    if (!redirectUri || !client.redirectUris.some((r) => redirectMatches(r, redirectUri))) {
      return errorPage(res, 400, 'The app asked to return to an address it did not register.');
    }
    const iss = this.base(dev, cid);
    const fail = (error, description) => {
      const u = new URL(redirectUri);
      u.searchParams.set('error', error);
      if (description) u.searchParams.set('error_description', description);
      if (q.state !== undefined) u.searchParams.set('state', q.state);
      u.searchParams.set('iss', iss);
      res.writeHead(302, { location: u.toString(), 'cache-control': 'no-store' });
      res.end();
    };
    if (q.response_type !== 'code') return fail('unsupported_response_type', 'Only response_type=code');
    if (!q.code_challenge || q.code_challenge_method !== 'S256' || !/^[A-Za-z0-9_-]{43,128}$/.test(q.code_challenge)) {
      return fail('invalid_request', 'PKCE with S256 is required');
    }
    if (q.resource && !sameResource(q.resource, iss)) return fail('invalid_target', 'resource does not match this connector');

    let waiting = 0;
    for (const p of this.pending.values()) if (p.dev === dev && !p.location) waiting++;
    if (waiting >= 3 || !this.limits.hit(`prompt:${dev}`, 30, 3_600_000)) {
      return fail('temporarily_unavailable', 'Too many approval requests for this phone; try again later');
    }

    const pid = randomToken(24);
    const p = {
      pid, dev, cid, iss, client, redirectUri,
      state: q.state, challenge: q.code_challenge, scope: q.scope || 'files',
      created: Date.now(), sent: false, location: null,
    };
    this.pending.set(pid, p);
    this.#sendOne(p);
    const clientName = client.name || client.host || 'An AI app';
    waitingPage(res, { clientName, waitUrl: `${iss}/authorize/wait?p=${encodeURIComponent(pid)}`, online: this.phones.isOnline(dev) });
  }

  waitStatus(res, dev, cid, url) {
    const p = this.pending.get(url.searchParams.get('p') || '');
    if (!p || p.dev !== dev || p.cid !== cid) return sendJson(res, 404, { error: 'unknown' });
    if (p.location) {
      this.pending.delete(p.pid);
      return sendJson(res, 200, { location: p.location });
    }
    sendJson(res, 200, { waiting: true, online: this.phones.isOnline(dev) });
  }

  #sendOne(p) {
    if (p.sent || p.location) return;
    let redirectHost = '';
    try { redirectHost = new URL(p.redirectUri).host; } catch {}
    p.sent = this.phones.send(p.dev, {
      t: 'approve',
      id: p.pid,
      connector: p.cid,
      client: {
        name: p.client.name || null,
        metadataHost: p.client.host,
        redirectHost,
        redirectIsLocal: (() => { try { return isLoopback(new URL(p.redirectUri)); } catch { return false; } })(),
      },
      scope: p.scope,
      expires: p.created + PENDING_TTL_MS,
    });
  }

  #sendPending(dev) {
    for (const p of this.pending.values()) if (p.dev === dev) { p.sent = false; this.#sendOne(p); }
  }

  #finish(p, params) {
    const u = new URL(p.redirectUri);
    for (const [k, v] of Object.entries(params)) u.searchParams.set(k, v);
    if (p.state !== undefined) u.searchParams.set('state', p.state);
    u.searchParams.set('iss', p.iss);
    p.location = u.toString();
  }

  #onAnswer(dev, msg) {
    const p = this.pending.get(String(msg.id));
    if (!p || p.dev !== dev || p.location) return;
    if (msg.allow === true && typeof msg.grant === 'string' && GRANT_ID_RE.test(msg.grant)) {
      const existing = this.store.get(msg.grant);
      if (existing && existing.dev !== dev) return this.#finish(p, { error: 'server_error' });
      if (!existing && this.store.countFor(dev) >= MAX_GRANTS_PER_DEVICE) {
        return this.#finish(p, { error: 'access_denied', error_description: 'Too many connected apps on this phone' });
      }
      const code = randomToken(32);
      this.codes.set(code, {
        dev, cid: p.cid, grant: msg.grant, clientId: p.client.id, clientName: p.client.name || p.client.host || '',
        redirectUri: p.redirectUri, challenge: p.challenge, scope: p.scope, iss: p.iss, exp: Date.now() + CODE_TTL_MS,
      });
      this.#finish(p, { code });
    } else {
      this.#finish(p, { error: 'access_denied', error_description: 'Not allowed on the phone' });
    }
  }

  #sweep() {
    const now = Date.now();
    for (const p of this.pending.values()) {
      if (!p.location && now - p.created > PENDING_TTL_MS) {
        this.#finish(p, { error: 'access_denied', error_description: 'No answer from the phone' });
        this.phones.send(p.dev, { t: 'approve.cancel', id: p.pid });
      }
      // Answered and never collected by the browser.
      if (now - p.created > PENDING_TTL_MS + 120_000) this.pending.delete(p.pid);
    }
    for (const [code, c] of this.codes) if (c.exp < now) this.codes.delete(code);
  }

  // ---- Tokens
  #issue(res, grant, scope) {
    const refresh = randomToken(32);
    grant.refresh = sha256(refresh).toString('hex');
    grant.refreshed = Date.now();
    this.store.put(grant);
    const access = signBlob(this.secret, 'szfa', {
      g: grant.id, d: grant.dev, c: grant.cid, e: Math.floor(Date.now() / 1000) + ACCESS_TTL_S,
    });
    sendJson(res, 200, {
      access_token: access, token_type: 'Bearer', expires_in: ACCESS_TTL_S, refresh_token: refresh, scope,
    }, { pragma: 'no-cache' });
  }

  async token(req, res, dev, cid) {
    if (!this.limits.hit(`token:${clientIp(req)}`, 120, 600_000)) return sendJson(res, 429, { error: 'slow_down' });
    const q = parseParams(req, await readBody(req, 64 * 1024));
    const bad = (error, description) => sendJson(res, 400, { error, error_description: description });
    if (q.resource && !sameResource(q.resource, this.base(dev, cid))) return bad('invalid_target', 'resource does not match');

    if (q.grant_type === 'authorization_code') {
      const c = this.codes.get(String(q.code || ''));
      if (!c) return bad('invalid_grant', 'Unknown or used code');
      this.codes.delete(String(q.code));
      if (c.exp < Date.now() || c.dev !== dev || c.cid !== cid) return bad('invalid_grant', 'Expired code');
      if (q.client_id && q.client_id !== c.clientId) return bad('invalid_grant', 'Code issued to another client');
      if (q.redirect_uri && !redirectMatches(c.redirectUri, q.redirect_uri)) return bad('invalid_grant', 'redirect_uri mismatch');
      if (!q.code_verifier || !safeEqual(b64url(sha256(String(q.code_verifier))), c.challenge)) {
        return bad('invalid_grant', 'PKCE verification failed');
      }
      const grant = {
        id: c.grant, dev, cid, client: c.clientName, clientKey: sha256(c.clientId).toString('hex'),
        created: Date.now(), refresh: '',
      };
      this.#issue(res, grant, c.scope);
      this.phones.send(dev, { t: 'grant.active', grant: grant.id, connector: cid });
      return;
    }

    if (q.grant_type === 'refresh_token') {
      const grant = this.store.findByRefresh(sha256(String(q.refresh_token || '')).toString('hex'));
      if (!grant || grant.dev !== dev || grant.cid !== cid) return bad('invalid_grant', 'Unknown refresh token');
      if (q.client_id && sha256(q.client_id).toString('hex') !== grant.clientKey) return bad('invalid_grant', 'Wrong client');
      return this.#issue(res, { ...grant }, 'files');
    }

    return bad('unsupported_grant_type', 'Use authorization_code or refresh_token');
  }

  async revoke(req, res, dev, cid) {
    const q = parseParams(req, await readBody(req, 16 * 1024));
    const t = String(q.token || '');
    const grant = this.store.findByRefresh(sha256(t).toString('hex')) || this.store.get(openBlob(this.secret, 'szfa', t)?.g);
    if (grant && grant.dev === dev && grant.cid === cid) {
      this.store.delete(grant.id);
      this.phones.send(dev, { t: 'grant.revoked', grant: grant.id, by: 'app' });
    }
    res.writeHead(200, { 'cache-control': 'no-store' });
    res.end();
  }

  /** The grant behind a bearer token for this connector, or null. */
  check(req, dev, cid) {
    const m = /^Bearer\s+(\S+)$/i.exec(req.headers.authorization || '');
    if (!m) return null;
    const t = openBlob(this.secret, 'szfa', m[1]);
    if (!t || t.d !== dev || t.c !== cid || !(t.e > Date.now() / 1000)) return null;
    const grant = this.store.get(t.g);
    return grant && grant.dev === dev && grant.cid === cid ? grant : null;
  }
}

