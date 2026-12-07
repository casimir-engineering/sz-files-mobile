// Small helpers shared by the relay: encodings, signed blobs, rate limits, request bodies.
import crypto from 'node:crypto';

const B32 = 'abcdefghijklmnopqrstuvwxyz234567';

/** Lower-case RFC 4648 base32 without padding. */
export function base32(buf) {
  let bits = 0, value = 0, out = '';
  for (const byte of buf) {
    value = (value << 8) | byte;
    bits += 8;
    while (bits >= 5) {
      out += B32[(value >>> (bits - 5)) & 31];
      bits -= 5;
    }
  }
  if (bits > 0) out += B32[(value << (5 - bits)) & 31];
  return out;
}

export const b64url = (buf) => Buffer.from(buf).toString('base64url');
export const sha256 = (data) => crypto.createHash('sha256').update(data).digest();
export const randomId = (bytes = 16) => base32(crypto.randomBytes(bytes));
export const randomToken = (bytes = 32) => b64url(crypto.randomBytes(bytes));

/** Device id: the first 20 base32 characters (100 bits) of SHA-256 over the device's SPKI public key. */
export const deviceIdFor = (spkiDer) => base32(sha256(spkiDer)).slice(0, 20);

export const DEVICE_ID_RE = /^[a-z2-7]{20}$/;
export const CONNECTOR_ID_RE = /^[a-z2-7]{16,32}$/;

/** `<prefix>.<base64url JSON>.<base64url HMAC>`: self-contained values the relay can check without storing them. */
export function signBlob(secret, prefix, payload) {
  const body = b64url(JSON.stringify(payload));
  const mac = crypto.createHmac('sha256', secret).update(`${prefix}.${body}`).digest('base64url');
  return `${prefix}.${body}.${mac}`;
}

export function openBlob(secret, prefix, value) {
  if (typeof value !== 'string' || value.length > 8192) return null;
  const parts = value.split('.');
  if (parts.length !== 3 || parts[0] !== prefix) return null;
  const want = crypto.createHmac('sha256', secret).update(`${prefix}.${parts[1]}`).digest();
  let got;
  try { got = Buffer.from(parts[2], 'base64url'); } catch { return null; }
  if (got.length !== want.length || !crypto.timingSafeEqual(got, want)) return null;
  try { return JSON.parse(Buffer.from(parts[1], 'base64url').toString('utf8')); } catch { return null; }
}

export function safeEqual(a, b) {
  const x = Buffer.from(String(a)), y = Buffer.from(String(b));
  return x.length === y.length && crypto.timingSafeEqual(x, y);
}

/** Fixed-window counters kept in memory: `hit(key, limit, windowMs)` is false once the key is over its limit. */
export class RateLimiter {
  constructor() {
    this.windows = new Map();
    setInterval(() => {
      const now = Date.now();
      for (const [k, w] of this.windows) if (w.until < now) this.windows.delete(k);
    }, 60_000).unref();
  }
  hit(key, limit, windowMs) {
    const now = Date.now();
    let w = this.windows.get(key);
    if (!w || w.until < now) {
      w = { count: 0, until: now + windowMs };
      this.windows.set(key, w);
    }
    w.count += 1;
    return w.count <= limit;
  }
}

export class HttpError extends Error {
  constructor(status, message) { super(message); this.status = status; }
}

/** Reads a request body up to `limit` bytes. */
export function readBody(req, limit) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let size = 0;
    req.on('data', (c) => {
      size += c.length;
      if (size > limit) {
        reject(new HttpError(413, 'Request body too large'));
        req.destroy();
        return;
      }
      chunks.push(c);
    });
    req.on('end', () => resolve(Buffer.concat(chunks)));
    req.on('error', reject);
  });
}

/** Parses a form-urlencoded or JSON body into a plain object of strings. */
export function parseParams(req, body) {
  const type = (req.headers['content-type'] || '').split(';')[0].trim().toLowerCase();
  if (type === 'application/json') {
    try {
      const obj = JSON.parse(body.toString('utf8'));
      return obj && typeof obj === 'object' ? obj : {};
    } catch { return {}; }
  }
  return Object.fromEntries(new URLSearchParams(body.toString('utf8')));
}

export function sendJson(res, status, obj, headers = {}) {
  const body = JSON.stringify(obj);
  res.writeHead(status, {
    'content-type': 'application/json',
    'cache-control': 'no-store',
    'content-length': Buffer.byteLength(body),
    ...headers,
  });
  res.end(body);
}

/** The client address, from the ingress's X-Real-IP (the container has no public port), used only as a rate-limit key. */
export const clientIp = (req) => req.headers['x-real-ip'] || req.socket.remoteAddress || 'unknown';
