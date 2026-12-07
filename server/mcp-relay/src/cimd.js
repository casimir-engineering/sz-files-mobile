// Client ID Metadata Documents: when an AI app's client_id is an https URL (Claude, Claude Code, ChatGPT), the relay
// fetches that document to learn the app's name and redirect URIs. Fetched with SSRF guards: https only, public
// addresses only, no redirects, 5 s, 64 KB; kept 10 minutes in memory.
import https from 'node:https';
import dns from 'node:dns';
import net from 'node:net';

const blocked = new net.BlockList();
for (const [a, p] of [['0.0.0.0', 8], ['10.0.0.0', 8], ['100.64.0.0', 10], ['127.0.0.0', 8], ['169.254.0.0', 16],
  ['172.16.0.0', 12], ['192.0.0.0', 24], ['192.168.0.0', 16], ['198.18.0.0', 15], ['224.0.0.0', 3]]) {
  blocked.addSubnet(a, p, 'ipv4');
}
for (const [a, p] of [['::', 127], ['fc00::', 7], ['fe80::', 10], ['64:ff9b::', 96], ['ff00::', 8]]) {
  blocked.addSubnet(a, p, 'ipv6');
}
// (No ::ffff:0:0/96 rule: BlockList checks IPv4 addresses against IPv4-mapped IPv6 rules, so it would block all.)
const isPublic = (addr, family) => !blocked.check(addr, family === 6 || family === 'IPv6' ? 'ipv6' : 'ipv4');

function safeLookup(hostname, options, cb) {
  dns.lookup(hostname, { all: true }, (err, addrs) => {
    if (err) return cb(err);
    const ok = addrs.filter((a) => isPublic(a.address, a.family));
    if (!ok.length || ok.length !== addrs.length) return cb(new Error('client metadata host is not public'));
    if (options && options.all) return cb(null, ok);
    cb(null, ok[0].address, ok[0].family);
  });
}

function fetchJson(url) {
  return new Promise((resolve, reject) => {
    const req = https.get(url, {
      lookup: safeLookup,
      timeout: 5000,
      headers: { accept: 'application/json', 'user-agent': 'szfiles-mcp-relay' },
    }, (res) => {
      if (res.statusCode !== 200) {
        res.resume();
        return reject(new Error(`client metadata answered ${res.statusCode}`));
      }
      const chunks = [];
      let size = 0;
      res.on('data', (c) => {
        size += c.length;
        if (size > 65536) { req.destroy(new Error('client metadata too large')); return; }
        chunks.push(c);
      });
      res.on('end', () => {
        try { resolve(JSON.parse(Buffer.concat(chunks).toString('utf8'))); } catch { reject(new Error('client metadata is not JSON')); }
      });
    });
    req.on('timeout', () => req.destroy(new Error('client metadata timed out')));
    req.on('error', reject);
  });
}

const cache = new Map(); // url -> { at, value }

// chatgpt.com answers 403 to this server (OpenAI does not serve the relay server's region), so ChatGPT's documents cannot be
// fetched from meerkat. Their content is fixed and public (https://chatgpt.com/oauth/client.json): used when the fetch
// fails. Every redirect stays on chatgpt.com.
const CHATGPT_ID = /^https:\/\/chatgpt\.com\/oauth\/(?:([A-Za-z0-9_-]{1,100})\/)?client\.json$/;
function knownClient(clientId) {
  const m = CHATGPT_ID.exec(clientId);
  if (!m) return null;
  const redirectUris = ['https://chatgpt.com/connector_platform_oauth_redirect'];
  if (m[1]) redirectUris.push(`https://chatgpt.com/connector/oauth/${m[1]}`);
  return { name: 'ChatGPT', host: 'chatgpt.com', redirectUris };
}

export function isMetadataClientId(id) {
  try {
    const u = new URL(id);
    return u.protocol === 'https:' && u.pathname !== '/' && !u.hash && !u.username && !u.password;
  } catch {
    return false;
  }
}

/** Returns { name, host, redirectUris } for a metadata-document client, or throws. */
export async function resolveMetadataClient(clientId) {
  const hit = cache.get(clientId);
  if (hit && Date.now() - hit.at < 600_000) return hit.value;
  let doc;
  try {
    doc = await fetchJson(clientId);
  } catch (e) {
    const known = knownClient(clientId);
    if (known) return known;
    throw e;
  }
  if (!doc || doc.client_id !== clientId) throw new Error('client metadata client_id does not match its URL');
  if (!Array.isArray(doc.redirect_uris) || !doc.redirect_uris.length) throw new Error('client metadata has no redirect_uris');
  const host = new URL(clientId).host;
  const value = {
    name: typeof doc.client_name === 'string' && doc.client_name.trim() ? doc.client_name.trim().slice(0, 80) : host,
    host,
    redirectUris: doc.redirect_uris.filter((u) => typeof u === 'string').slice(0, 20),
  };
  if (cache.size > 500) cache.clear();
  cache.set(clientId, { at: Date.now(), value });
  return value;
}
