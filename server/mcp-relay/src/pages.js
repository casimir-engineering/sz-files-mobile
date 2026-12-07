// The few pages a person sees in a browser while connecting an AI app. Reader: someone adding SZ Files to Claude,
// ChatGPT or another AI app, on a computer or on the phone itself. Their question here: what do I do now?
import crypto from 'node:crypto';

const esc = (s) => String(s).replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);

const STYLE = `
  :root { color-scheme: light dark; --fg: #1d1d1f; --muted: #6e6e73; --bg: #f5f5f7; --card: #fff; --accent: #1f8f4e; }
  @media (prefers-color-scheme: dark) { :root { --fg: #f5f5f7; --muted: #a1a1a6; --bg: #111; --card: #1c1c1e; } }
  body { margin: 0; font: 16px/1.5 system-ui, -apple-system, "Segoe UI", Roboto, sans-serif; background: var(--bg);
         color: var(--fg); display: grid; place-items: center; min-height: 100vh; }
  main { background: var(--card); border-radius: 16px; padding: 32px 28px; max-width: 420px; margin: 16px;
         box-shadow: 0 1px 3px rgba(0,0,0,.08); }
  h1 { font-size: 22px; margin: 0 0 12px; }
  p { margin: 0 0 10px; }
  .muted { color: var(--muted); font-size: 14px; }
  .dot { display: inline-block; width: 10px; height: 10px; border-radius: 50%; background: var(--accent);
         margin-right: 8px; animation: pulse 1.4s ease-in-out infinite; }
  @keyframes pulse { 50% { opacity: .25; } }
  code { word-break: break-all; font-size: 13px; }
`;

function page(res, status, title, bodyHtml, script = '', extraHeaders = {}) {
  const nonce = crypto.randomBytes(16).toString('base64');
  const html = `<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1"><title>${esc(title)}</title>
<style nonce="${nonce}">${STYLE}</style></head><body><main>${bodyHtml}</main>
${script ? `<script nonce="${nonce}">${script}</script>` : ''}</body></html>`;
  res.writeHead(status, {
    'content-type': 'text/html; charset=utf-8',
    'cache-control': 'no-store',
    'content-security-policy': `default-src 'none'; style-src 'nonce-${nonce}'; script-src 'nonce-${nonce}'; connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'`,
    'referrer-policy': 'no-referrer',
    'x-content-type-options': 'nosniff',
    ...extraHeaders,
  });
  res.end(html);
}

/** "Approve on your phone": shown while the phone's approval sheet is open; follows the answer by itself. */
export function waitingPage(res, { clientName, waitUrl, online }) {
  const ask = online
    ? `<p>SZ Files on your phone is asking whether ${esc(clientName)} may use your files. Tap <b>Allow</b> there.</p>`
    : `<p>Open SZ Files on your phone. It will ask whether ${esc(clientName)} may use your files.</p>`;
  const body = `<h1><span class="dot"></span>Approve on your phone</h1>${ask}
<p class="muted" id="status">This page moves on by itself once you answer.</p>`;
  const script = `
const url = ${JSON.stringify(waitUrl)};
async function poll() {
  try {
    const r = await fetch(url, { cache: 'no-store' });
    const s = await r.json();
    if (s.location) { location.replace(s.location); return; }
  } catch (e) {}
  setTimeout(poll, 1500);
}
poll();`;
  page(res, 200, 'Approve on your phone', body, script);
}

/** Something about the connection request itself is wrong; nothing can be sent back to the app. */
export function errorPage(res, status, detail) {
  page(res, status, 'Can’t connect', `<h1>Can’t connect</h1>
<p>Start again from the app you are connecting to SZ Files.</p>
<p class="muted">${esc(detail)}</p>`);
}

/** Someone opened a connector address in a browser. */
export function connectorInfoPage(res, headers) {
  page(res, 401, 'SZ Files', `<h1>SZ Files</h1>
<p>This address connects an AI app to the files on your phone. Paste it where the app asks for a connector or MCP
server URL; your phone will ask you to approve it.</p>`, '', headers);
}
