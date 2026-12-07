# AI access: how AI apps reach the files on the phone

SZ Files runs an MCP server inside the app (`:agents`). Four kinds of AI app can reach it, and all four go through
**one approval model**: the first time an app asks, the phone shows an approval sheet; Allow creates a *grant* (one
per app) that the person can see and revoke in Settings › AI access. The phone is the source of truth for grants.

| # | Who | Path | Credential |
|---|---|---|---|
| 1 | Claude Code, Codex, any desktop agent over **USB debugging** | `adb forward` → `127.0.0.1:47333` on the phone | Bearer token from `/pair` |
| 2 | Agents on the **same Wi-Fi** (off by default) | `http://<phone-ip>:47333` | Pairing code, then bearer token from `/pair` |
| 3 | **Claude app, claude.ai, ChatGPT app/web, any remote MCP client** | `https://files-ai.meerkat.orgabots.com/<device>/<connector>` → relay → phone's WebSocket | OAuth 2.1; the consent step is the sheet on the phone |
| 4 | **Apps on the same phone** | Bound service | Package name + signing certificate |

Sections 1–4 below describe each path; § 5 is the exact phone ⇄ relay protocol the app implements; § 6 the relay's
HTTP surface; § 7 what the relay sees and keeps; § 8 operations (deploy, update, undo).

## 0. The approval model (all four paths)

**Approval request** (whatever the path, the app turns it into the same sheet):

| Field | Meaning | Where it comes from |
|---|---|---|
| name | What the app calls itself | `/pair` body, OAuth client metadata, or the package label |
| verified host | The domain that vouches for the name, or none | Remote: `client.metadataHost` (e.g. `claude.ai`, `chatgpt.com`); same device: the signing certificate; USB/Wi-Fi: none |
| how it connects | USB cable / Wi-Fi from 192.168.1.40 / internet (through link "Claude") / app on this phone | The path |
| returns to | Remote only: the host the browser goes back to | `client.redirectHost` |

**Sheet** (reader: the phone's owner, who just started connecting something, or did not and should be suspicious):

- Title: "Allow *Claude* to use your files?" When there is no verified host, show the name as the app's own claim
  (e.g. "*SDK test client* (the name it gives itself)").
- One line on how it connects, e.g. "Through the internet, using the link you made for Claude". If the link was made
  for one app and another app uses it (link "Claude", client "ChatGPT"), say so plainly.
- Remote with `redirectIsLocal: true` (a program on a computer, e.g. Claude Code): add "Allow only if you started
  this on your computer just now."
- Choices: **Read only** (default) / **Read and change**; **All files** / **Choose folders…**.
- Buttons: **Deny** / **Allow**. The sheet closes by itself on `approve.cancel` or after 5 minutes.
- If the app is in the background, a high-priority notification opens the sheet ("Claude wants to use your files").

**Grant** (stored only on the phone, in `:agents`): `grantId` (16 random bytes, base64url, 22 chars), path kind,
name, verified host, connector id (remote), scope (read only / read and change, folder list), created, last use,
activity log (each tool call: time, tool, paths). **Revoke** deletes it, ends its open streams and makes its token
fail at once. Tools check the grant's scope on every call and answer a JSON-RPC tool error ("This app can only read
files.") when outside it.

## 1. USB debugging

- The local MCP server listens on `127.0.0.1:47333` (streamable HTTP at `/mcp`), always while AI access is on.
- `tools/szfiles-mcp` (in the repo) does `adb forward tcp:47333 tcp:47333`, then `POST http://127.0.0.1:47333/pair`
  with `{"name":"Claude Code","via":"usb"}`. The request waits (up to 2 minutes) while the phone shows the sheet;
  Allow answers `200 {"token":"<43 chars>","url":"http://127.0.0.1:47333/mcp"}`, Deny answers `403`.
- It then prints the one line to paste, e.g.
  `claude mcp add --transport http szfiles http://127.0.0.1:47333/mcp --header "Authorization: Bearer <token>"`.
- The phone stores only SHA-256(token). Every `/mcp` request needs the bearer token; anything else is `401`.
- `/pair` is rate-limited (one sheet at a time, 10 per hour) because any process on the computer can call it.

## 2. Same Wi-Fi (off by default)

- Settings › AI access › "Same Wi-Fi" turns on listening on the Wi-Fi address too (`0.0.0.0:47333`), and shows the
  address and a 6-digit pairing code valid 5 minutes (5 wrong codes → new code).
- `POST /pair` with `{"name":"…","via":"wifi","code":"123456"}`, then the same sheet ("Wi-Fi, from 192.168.1.40")
  and the same token answer. Without a valid code no sheet appears.
- Honest limit: plain HTTP on the local network, so someone on the same Wi-Fi who can watch traffic could read it.
  The setting says so in one line ("Anyone on this Wi-Fi could see what AI apps read"); it turns itself off when
  the phone leaves that network.

## 3. Remote connectors (Claude, ChatGPT, any remote MCP client), through the relay

What the person does:

1. Settings › AI access › **Add Claude** / **Add ChatGPT** / **Add other AI app**. The phone mints a connector
   (§ 5.3) and shows its URL with Copy / Share and the steps for that app:
   - Claude (app, claude.ai, Desktop): Settings › Connectors › Add custom connector › paste the URL.
   - ChatGPT (web; Plus, Pro, Business, Enterprise, Edu): Settings › Apps › Advanced settings › Developer mode on,
     then Create app › paste the URL › Authentication: OAuth. Menu names move between ChatGPT versions: check them
     when writing the in-app steps.
   - Other: "Paste this URL where the app asks for an MCP server; it will open a page to sign in."
2. The AI app opens a browser page, **"Approve on your phone"**, and waits. The phone shows the sheet.
3. Allow → the page moves on by itself and the AI app is connected. Deny → the AI app shows its own error.

How it works (checked against the vendors' docs on 2026-12-07):

- **Connector URL** `https://files-ai.meerkat.orgabots.com/<deviceId>/<connectorId>`: the MCP endpoint itself
  (streamable HTTP: POST, GET for the event stream, DELETE). It is also the OAuth **resource** and the **issuer**:
  every connector is its own little authorization server, so nothing depends on clients sending `resource`.
- Unauthenticated MCP request → `401` with
  `WWW-Authenticate: Bearer resource_metadata="https://files-ai…/.well-known/oauth-protected-resource/<dev>/<cid>", scope="files"`
  (Claude requires a 401 with this pointer to start sign-in).
- Protected resource metadata (RFC 9728) at `/.well-known/oauth-protected-resource/<dev>/<cid>` (and
  `/<dev>/<cid>/.well-known/oauth-protected-resource`): `resource` = connector URL exactly, `authorization_servers`
  = [connector URL] (Claude uses only the first entry).
- Authorization server metadata (RFC 8414) at every path clients try for an issuer with a path:
  `/.well-known/oauth-authorization-server/<dev>/<cid>`, `/.well-known/openid-configuration/<dev>/<cid>`,
  `/<dev>/<cid>/.well-known/openid-configuration`, `/<dev>/<cid>/.well-known/oauth-authorization-server`.
  It advertises `code_challenge_methods_supported: ["S256"]`, `token_endpoint_auth_methods_supported: ["none"]`,
  `client_id_metadata_document_supported: true` (with `none`, Claude then prefers CIMD), a `registration_endpoint`
  (DCR fallback), and `authorization_response_iss_parameter_supported: true` (every authorization response carries
  `iss`, so ChatGPT uses its stable redirect `https://chatgpt.com/connector_platform_oauth_redirect`).
- **Client identity**: CIMD (client_id is an https URL; the relay fetches it with SSRF guards, 5 s, 64 KB, 10-minute
  cache) gives a name vouched for by a domain: Claude Code → `claude.ai`, ChatGPT → `chatgpt.com`. chatgpt.com
  refuses requests from the relay server's region (403), so the relay carries ChatGPT's public document built in and
  uses it when the fetch fails; its redirects stay on chatgpt.com. DCR (`/register`) is stateless: the client_id is
  the signed registration itself, so the relay stores no clients.
- **Redirect URIs** accepted: exactly what the client registered, plus loopback (`http://localhost|127.0.0.1|[::1]`)
  with any port (Claude Code). Claude's hosted apps use `https://claude.ai/api/mcp/auth_callback`; ChatGPT
  `https://chatgpt.com/connector_platform_oauth_redirect` or `https://chatgpt.com/connector/oauth/{callback_id}`.
- **/authorize** checks client, redirect, `response_type=code`, PKCE S256, `resource` (if sent) = connector URL,
  then sends `approve` to the phone and shows "Approve on your phone" (polls `/authorize/wait` every 1.5 s; no
  timeout imposed by the AI apps on this step, it is the person's browser). If the phone is offline, the page says to
  open SZ Files, and the request is delivered as soon as the phone connects. No answer within 5 minutes →
  `error=access_denied`.
- **/token**: `authorization_code` (code valid 60 s, single use, PKCE verified) and `refresh_token` (rotated on
  every use; the old one dies). Form-urlencoded or JSON. Access tokens live 1 hour; Claude refreshes 5 minutes ahead
  and on 401. Answers well under Claude's 10 s limit (no phone round trip).
- **/revoke** (RFC 7009) lets an app disconnect itself; the phone gets `grant.revoked`.
- Every MCP request: token checked (signature, expiry, device, connector, grant still present) → forwarded to the
  phone with the grant id. Phone offline → `503` with a JSON-RPC error the AI can read: "The phone can't be reached
  right now. Open SZ Files on the phone and try again."

Keeping the phone reachable: the relay socket must be open whenever a remote connector exists and AI access is on.
Recommended: a foreground service (`specialUse`), started only while at least one remote connector exists, with a
quiet notification ("AI apps can reach your files" + Turn off); reconnect on network change.

## 4. Apps on the same phone

An exported bound service (`com.intuition.szfiles.AI_ACCESS`) taking MCP JSON-RPC messages. The first call from an
app shows the sheet with its label and icon ("App on this phone"); the grant is keyed by package name + SHA-256 of
its signing certificate (checked with `PackageManager` on every bind). Same scopes, same revoke.

## 5. Phone ⇄ relay protocol (v1)

### 5.1 Device key and ids

- The phone generates once an **EC P-256 key pair in Android Keystore** (non-exportable; `KeyPairGenerator("EC")`,
  `PURPOSE_SIGN`, `DIGEST_SHA256`). Signatures: `SHA256withECDSA`, DER-encoded (Java's default).
- `key` = base64url (no padding) of the public key's SubjectPublicKeyInfo DER (`publicKey.encoded`).
- **deviceId** = first 20 characters of lower-case RFC 4648 base32 (alphabet `a-z2-7`, no padding) of
  SHA-256(SPKI DER). The phone computes it itself and checks it equals `welcome.device`.
- Registration is implicit: the first valid hello *is* the registration. The relay keeps no device list; whoever
  holds the key is the device, so nobody else can serve that device's connector URLs.

### 5.2 Connection

`wss://files-ai.meerkat.orgabots.com/v1/phone`, one socket per phone, text frames, each one JSON object with `t`.

```
relay → phone  {"t":"challenge","v":1,"nonce":"<32 chars>"}
phone → relay  {"t":"hello","key":"<SPKI b64url>","sig":"<b64url DER sig over UTF-8 'szfiles-relay-hello-v1\n' + nonce>",
                "app":"SZ Files 0.1","grants":["<grantId>", …]}      // every live remote grant on this phone
relay → phone  {"t":"welcome","device":"<deviceId>","base":"https://files-ai.meerkat.orgabots.com/<deviceId>","dropped":[…]}
```

- hello within 10 s or close 4000. Close codes: 4000 hello timeout, 4001 replaced by a newer socket from the same
  device, 4002 bad JSON, 4003 hello must be first, 4004 bad key or signature.
- `grants` in hello is the **sync**: the relay deletes every grant of this device not in the list (revocations made
  while offline take effect here). `dropped` lists what it deleted. Omit `grants` to skip the sync.
- Keepalive: the relay pings every 25 s and drops a socket that missed one pong; the ingress closes after 120 s of
  silence. Reconnect with backoff 1, 2, 5, 10, 30 s (+ up to 20 % jitter), immediately on network change.
- Frame size: relay → phone up to ~11 MB (an 8 MB request body in base64); phone → relay at most 4 MB per frame, so
  send response bodies in `data` chunks of ≤ 1 MiB (raw).

### 5.3 Connectors (minted on the phone)

- `connectorId` = 16 characters from `a-z2-7`, random (80 bits); the relay accepts 16–32.
- URL = `welcome.base + "/" + connectorId`. The phone stores {connectorId, label ("Claude", "ChatGPT", "Other"),
  created}. The relay does not need to be told: an approval for an unknown or deleted connector id is answered
  `allow:false` by the phone without showing anything.
- Deleting a connector on the phone = `revoke` for each of its grants, then forget it.

### 5.4 Approvals

```
relay → phone  {"t":"approve","id":"<pid>","connector":"<cid>",
                "client":{"name":"Claude Code"|null,"metadataHost":"claude.ai"|null,"redirectHost":"127.0.0.1:53682","redirectIsLocal":true},
                "scope":"files","expires":<ms epoch>}
phone → relay  {"t":"approve.answer","id":"<pid>","allow":true,"grant":"<new grantId>"}   // or {"allow":false}
relay → phone  {"t":"approve.cancel","id":"<pid>"}          // expired (5 min): close the sheet
relay → phone  {"t":"grant.active","grant":"<grantId>","connector":"<cid>"}   // the app exchanged its code: "Connected"
relay → phone  {"t":"grant.revoked","grant":"<grantId>","by":"app"}          // the app disconnected itself (/revoke)
```

- `metadataHost` non-null means the name comes from a document on that domain (show the domain); null means the app
  named itself. `redirectHost` is where the browser returns (show it, as the MCP spec requires).
- The phone saves the grant **before** answering Allow. Re-sent `approve` with the same `id` after a reconnect must
  not open a second sheet.
- At most 3 sheets waiting per phone and 30 per hour; more are refused by the relay with `temporarily_unavailable`.

### 5.5 MCP requests

```
relay → phone  {"t":"req","id":"17","grant":"<grantId>","connector":"<cid>","method":"POST",
                "headers":{"content-type":…,"accept":…,"mcp-session-id":…,"mcp-protocol-version":…,"last-event-id":…},
                "body":"<base64>"}                     // body absent for GET/DELETE
phone → relay  {"t":"res","id":"17","status":200,"headers":{"content-type":"application/json","mcp-session-id":"…"},
                "body":"<base64>"}                     // whole answer in one frame (≤ 1 MiB), or:
phone → relay  {"t":"res","id":"17","status":200,"headers":{"content-type":"text/event-stream"}}   // head only, then
phone → relay  {"t":"data","id":"17","data":"<base64 chunk>"}       // any number, in order
phone → relay  {"t":"end","id":"17"}
relay → phone  {"t":"cancel","id":"17"}                // the AI app went away, or no head within 60 s: stop, send nothing more
```

- Feed `req` to the **same MCP handler** the local server uses, with the grant as the caller identity. Before
  anything else check: grant exists, is a remote grant, and `connector` matches it. If not, answer `403` (no body)
  and send `revoke` for that grant id.
- Only these response headers pass through: `content-type`, `mcp-session-id`, `cache-control`. The relay never
  passes the AI app's `Authorization` header to the phone; the grant id replaces it.
- `id` is unique per socket; up to 32 requests in flight per phone (more → `429` to the AI app). No head within
  60 s → the AI app gets `504` and the phone `cancel`. Socket closes → open requests fail with `502`.
- 202 for notifications: `{"t":"res","id":…,"status":202,"headers":{},"body":""}`.

### 5.6 Grants

```
phone → relay  {"t":"revoke","grant":"<grantId>"}      relay → phone  {"t":"revoked","grant":"<grantId>"}
phone → relay  {"t":"sync","grants":[…]}               relay → phone  {"t":"synced","dropped":[…]}
```

Revoke deletes the relay's record (its refresh token dies, its access tokens fail on the next request), ends its open
streams, and the AI app has to ask again (new sheet). If the phone is offline when the person revokes, the next
hello's `grants` list removes it; the phone must also refuse that grant's `req` meanwhile (§ 5.5).

## 6. Relay HTTP surface

| Path | Methods | What |
|---|---|---|
| `/v1/phone` | GET (WebSocket) | Phones (§ 5) |
| `/<dev>/<cid>` | POST, GET, DELETE | MCP (streamable HTTP), bearer token required |
| `/.well-known/oauth-protected-resource/<dev>/<cid>` | GET | RFC 9728 metadata |
| `/.well-known/oauth-authorization-server/<dev>/<cid>` (+ the 3 variants in § 3) | GET | RFC 8414 metadata |
| `/<dev>/<cid>/register` | POST | DCR (RFC 7591), JSON |
| `/<dev>/<cid>/authorize` | GET | "Approve on your phone" page |
| `/<dev>/<cid>/authorize/wait?p=…` | GET | The page's poll |
| `/<dev>/<cid>/token` | POST | Code and refresh grants |
| `/<dev>/<cid>/revoke` | POST | RFC 7009 |
| `/healthz` | GET | `{"ok":true}` |

CORS is open (`*`) on the MCP and OAuth endpoints: tokens are bearer, no cookies. Anything else is 404.

**Limits** (in memory, per relay process): phone hellos 30/min per IP; `/register` 30 per 10 min per IP;
`/authorize` 30 per 10 min per IP; `/token` 120 per 10 min per IP; sheets 3 waiting and 30/hour per phone; MCP 600
requests/min per grant; 32 requests in flight per phone; MCP request body 8 MB; at most 200 grants per phone. Client
IPs are taken from the ingress's `X-Real-IP` and used only as these counters' keys.

## 7. What the relay sees and keeps

- **TLS ends at the relay's server** (the ingress on meerkat), so the relay process sees every MCP request and answer
  in clear: file names, folder listings, and the contents of whatever an AI app reads or writes. It passes them on and
  keeps none of it: no request or answer is logged or written to disk. Whoever runs that server could, technically,
  read this traffic. End-to-end encryption is not possible here, because Claude and ChatGPT talk plain HTTPS to the
  connector URL. (The AI company, of course, sees whatever its AI reads.)
- The relay is trusted by the phone: it vouches for which grant a request belongs to. The phone limits each grant to
  its approved scope, and turning off remote AI access on the phone closes the socket and stops everything.
- **On disk** (`/opt/stacks/files-ai/data`, 0700): `secret` (signs tokens and DCR client ids) and `grants.json`, one
  record per approved remote app: grant id, device id, connector id, the client's name, SHA-256 of its client id,
  SHA-256 of its current refresh token, created/refreshed times. No device keys, no IPs, no files.
- **In memory only**: waiting approvals (≤ 5 min), codes (≤ 60 s), rate-limit counters (with client IPs, ≤ 1 hour),
  fetched client documents (10 min).
- **Logs**: the ingress block logs nothing (access and error logs off); the relay prints its start line and crash
  stack traces, nothing per request.

## 8. Operations (meerkat)

Stack `/opt/stacks/files-ai` (container `files-ai`, image `files-ai-relay:local`, `node:22-alpine` pinned by digest,
uid 10001, read-only root, `cap_drop: ALL`, no-new-privileges, 160 MB, edge network only, no public ports). Public
name `files-ai.meerkat.orgabots.com`, served by the existing `*.meerkat.orgabots.com` wildcard (npm-2, valid to
2027-03-03; DNS is a wildcard too), so no new certificate. Ingress block: `server/mcp-relay/deploy/ingress.conf`,
appended to `/opt/stacks/ingress/data/nginx/custom/http.conf` on 2026-12-07 after the comment
`# Added 2026-12-07 (SZ Files MCP relay)`.

**Deploy / update** (from the repo, `ssh -i ~/.ssh/id_server2_rsa root@191.222.216.16`):

```sh
git archive HEAD:server/mcp-relay | ssh … 'rm -rf /opt/stacks/files-ai/src && tar -x -C /opt/stacks/files-ai \
  && cd /opt/stacks/files-ai && docker compose up -d --build'
# first time only: mkdir -p /opt/stacks/files-ai/data && chown 10001:10001 /opt/stacks/files-ai/data && chmod 700 …
```

Phones reconnect by themselves within seconds; approved apps keep working (grants are on disk). The variable
`proxy_pass` re-resolves the container, so no ingress reload is needed after a rebuild.

**Data**: not in the nightly backup (it covers only the installer's stacks). Losing `data/` means every remote app
has to be approved again; nothing else is lost.

**Logs**: `docker logs files-ai` (start line and errors only).

**Undo** (everything this deployment changed):

```sh
cd /opt/stacks/files-ai && docker compose down && docker image rm files-ai-relay:local
# Ingress: delete the files-ai server block (from "# Added 2026-12-07 (SZ Files MCP relay)" to its closing brace),
# or, if nothing else was edited since, restore the backup taken before the change:
cp -p /opt/stacks/ingress/data/nginx/custom/http.conf.bak-files-ai-20261207 /opt/stacks/ingress/data/nginx/custom/http.conf
docker exec ingress nginx -t && docker exec ingress nginx -s reload
rm -r /opt/stacks/files-ai     # only if the approvals are no longer wanted
```

Nothing else on the server was touched (no firewall, DNS, certificate or other stack changes).
