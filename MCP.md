# MCP endpoint — agent guide

zigEther ships an **MCP server inside the app**. An LLM agent on the same LAN can
read the connection state, change the profile, connect/disconnect and run
connectivity diagnostics — without adb, without screen scraping, without a
sidecar service.

The endpoint is **off by default**: no port exists until a human turns it on.
Read [Access model](#access-model) before writing a client.

- Transport: JSON-RPC 2.0 over plain HTTP, `POST` only, one request per connection
- Endpoint: `http://<device-ip>:<port>/mcp` · status: `GET /mcp/status`
- Ports: `9701`, then `9702`, `9703` if the first one is busy
- Clients: only loopback and RFC1918 (`10/8`, `172.16/12`, `192.168/16`)
- Protocol revisions: `2026-07-28` (modern), `2025-11-25`, `2024-11-05` (legacy)
- Auth: 12-char session key, valid only inside the window the human opens;
  passed as the **`key` argument** (the `X-MCP-Key` header is accepted too)

---

## Quick start

1. The human turns the server on: **Settings → MCP for agent → "Allow use of the
   MCP server"**. Nothing listens before that.
2. Point your client at `http://<device-ip>:9701/mcp`. No headers, no config
   beyond the URL: the key arrives at runtime, not from a file.
3. Call `zigether_pair` — every 5-8 s. It answers `waiting` until the human picks
   this host on the device and presses *Start configuration session*; then
   `issued` with `key`, `expires_sec`, `minutes`; or `taken` when another host
   owns the session.
4. Pass that key as the `key` argument on **every** other tool, e.g.
   `{"name":"zigether_state","arguments":{"key":"abcd2345efgh"}}`.
5. When the window closes the answer flips to `isError: true` with
   `error: "no_session"` — ask the human for a new session, do not retry blindly.

---

## Protocol versions

The era is decided per request by the `MCP-Protocol-Version` header; a modern
request must repeat it in `params._meta`. A client that sends neither is served
the legacy path, byte for byte as before.

| header | `params._meta.protocolVersion` | result |
|---|---|---|
| absent | absent | **legacy**: `initialize` handshake, `-32001`/`-32002` gates, `Mcp-Method` not required |
| absent | present | `400` + `-32020` — the header is mandatory when the body states a version |
| `2026-07-28` | same | **modern**: `server/discover`, `_meta` required, `isError` gates, `404` for unknown methods |
| `2026-07-28` | absent | `400` + `-32602` — `_meta.{protocolVersion, clientCapabilities}` is required |
| any | different | `400` + `-32020` |
| newer than `2026-07-28`, or not a date | — | `400` + `-32022` with `data.supported` |

Modern requests must also carry `Mcp-Method` (equal to `method`) and, for
`tools/call`, `Mcp-Name` (equal to `params.name`). A mismatch or a missing header
is `400` + `-32020`. Non-ASCII values travel as `=?base64?…?=`.

`initialize` with `protocolVersion` `2026-07-28` is answered with `-32022`: the
modern client does not shake hands, it sends `_meta` (and gets `instructions`
from `server/discover`, which is the only other place they are handed out).

Every result — both eras — carries `resultType: "complete"` and
`_meta["io.modelcontextprotocol/serverInfo"] = {name:"zigether", version:<app version>}`.
`tools/list` and `server/discover` carry `ttlMs: 0`, `cacheScope: "private"`:
there is no list invalidation, and the window state inside goes stale at once.

---

## Access model

Four levels, all enforced server-side. The UI that opens them lives on the
device: **Settings → MCP for agent** (there is no MCP button in the header any
more).

| master switch | session | `tools/list` | `tools/call` (modern) | `tools/call` (legacy) | `zigether_pair` |
|---|---|---|---|---|---|
| off | — | no listener at all | — | — | — |
| on | none | yes, `activated: false` | `isError`, `error:"no_session"` | `-32001` | `{"state":"waiting"}` |
| on | pairing done | yes, `activated: true` | yes | yes | `{"state":"issued", key}` |
| on | issued to another host | yes | `isError`, `error:"key_issued_to"`, `holder` | `-32002 key issued to <ip>` | `{"state":"taken", holder}` |

- **Master switch** — an app setting (`mcpAtStart`), not part of a profile.
  Turning it off closes the port immediately.
- **Pairing** — the human opens the same screen, sees the hosts that called
  `zigether_pair` in the last 20 seconds, picks one, chooses **5, 15 or 30
  minutes** and presses *Start configuration session*. The key is issued to that
  address only.
- **Key** — 12 chars from `zigether_pair` (`state: issued`). It is **not** in
  `initialize`, `tools/list` or `server/discover` any more: those answers reach
  any LAN host, so the key never travels there. It is also no longer written to
  logcat or to the app's own log — a diagnostic copy of a bearer credential is
  the same secret as the original. An agent that cannot pair should read
  `zigether_state` (whether a window is open and for how long), not the log.
- **Session window** — while a session runs, the status line of the app shows
  `MCP 3:12 •`; the MCP screen becomes the session window (agent address, action
  log — including the agent's own `clientInfo` name — extend 5/15/30, finish
  session, close window). Closing the window keeps the session; *Finish session*
  ends it.
- **Web page** — while a session is live the QR page is read-only.

### How the agent learns the key

1. `tools/list` works without a session and tells the agent to pair.
2. Call `zigether_pair` every 5-8 seconds until `issued`.
3. Pass `key` in the arguments of every other tool. If both the argument and the
   `X-MCP-Key` header are present they must match, otherwise `bad_key`.
4. Call `zigether_extend` before the session runs out. The answer carries
   `shown` (was the session window on screen) and `tell_user`: when `shown` is
   false the window is closed and the agent has to ask the human in chat.

The app log keeps the same trail:

```
McpServer: window open for 15 min, key <key>, paired to <ip>, url http://<ip>:<port>/mcp
McpServer: agent hermes/0.9.2
McpServer: window extended by 30 min
McpServer: window closed (timeout)
```

---

## Transport rules

| request | answer |
|---|---|
| `POST /mcp` with `Content-Type: application/json` | served |
| `POST /mcp` with any other content type (modern era) | `415` — a `text/plain` body is sent by browsers without a CORS preflight |
| `GET` / `DELETE /mcp` | `405` + `Allow: POST` (the 2026-07-28 transport has no standalone stream) |
| `GET /mcp/status` | `200`, one-line status JSON, no auth, no window |
| unknown method, modern era | HTTP `404` + `-32601` |
| unknown method, legacy era | HTTP `200` + `-32601` |
| `notifications/*` | `202`, empty body |
| body over 64 KB | `413` |
| `Origin` present and not this device (`null`, another host) | `403` + log line `rejected origin <value> from <ip>`; no `Origin` (agents, curl, SDKs) is the normal case and is served |
| client address not RFC1918 | `403` |
| other path | `404` |

`/mcp/status` is the smoke test:

```bash
curl -s http://192.168.1.50:9701/mcp/status
# {"server":"zigether","version":"0.1","endpoint":"/mcp","status":"/mcp/status",
#  "protocols":["2026-07-28","2025-11-25","2024-11-05"],
#  "activated":false,"left_sec":0,"tools":18}
```

Legacy handshake and call (any JSON-RPC client works; `curl` shown for clarity):

```bash
BASE=http://192.168.1.50:9701/mcp

curl -s -X POST "$BASE" -H 'Content-Type: application/json' -d '{
  "jsonrpc":"2.0","id":1,"method":"initialize",
  "params":{"protocolVersion":"2024-11-05","capabilities":{},
            "clientInfo":{"name":"my-agent","version":"1"}}}'

curl -s -X POST "$BASE" -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/list"}'

curl -s -X POST "$BASE" -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":3,"method":"tools/call",
       "params":{"name":"zigether_state","arguments":{"key":"<from pair>"}}}'
```

A modern request, same call:

```bash
curl -s -X POST "$BASE" -H 'Content-Type: application/json' \
  -H 'MCP-Protocol-Version: 2026-07-28' \
  -H 'Mcp-Method: tools/call' -H 'Mcp-Name: zigether_state' \
  -d '{"jsonrpc":"2.0","id":3,"method":"tools/call",
       "params":{"name":"zigether_state","arguments":{"key":"<from pair>"},
                 "_meta":{"io.modelcontextprotocol/protocolVersion":"2026-07-28",
                          "io.modelcontextprotocol/clientCapabilities":{},
                          "io.modelcontextprotocol/clientInfo":{"name":"my-agent","version":"1"}}}}'
```

Response shapes:

```json
{"jsonrpc":"2.0","id":3,"result":{
  "content":[{"type":"text","text":"{ ...pretty JSON of the same data... }"}],
  "structuredContent":{"state":"CONNECTED","ip":"10.10.8.43","net":"10.10.8.0/24"},
  "isError":false,
  "resultType":"complete",
  "_meta":{"io.modelcontextprotocol/serverInfo":{"name":"zigether","version":"0.1"}}}}
```

```json
{"jsonrpc":"2.0","id":4,"result":{
  "content":[{"type":"text","text":"No MCP session. Ask the user to open Settings > MCP ..."}],
  "structuredContent":{"ok":false,"error":"no_session","hint":"No MCP session. Ask the user ..."},
  "isError":false,"resultType":"complete",
  "_meta":{"io.modelcontextprotocol/serverInfo":{"name":"zigether","version":"0.1"}}}}
```

Use `structuredContent` when your client understands it, the `text` copy
otherwise. A tool that fails internally answers `200` with `isError: true` and
`structuredContent: {error:"tool_failed", message:"..."}`.

---

## Errors

Business refusals are **normal results** in the modern era: `isError: false`,
`structuredContent.ok: false` plus `error` and `hint`. That is deliberate — an
`isError` answer is counted as a server failure by at least one real client
(Hermes), which then opens a circuit breaker and refuses *every* call, including
`zigether_pair`, for a minute: the agent locks itself out exactly when it needs
the key. The model still sees the refusal in `content[0].text` and `structuredContent`.
Protocol errors are JSON-RPC errors, and a client MAY hide those from the model;
`isError: true` is reserved for a tool that actually failed (`error: "tool_failed"`).

| modern `structuredContent.error` | legacy code | meaning | what to do |
|---|---|---|---|
| `no_session` | `-32001` | nobody opened a window | ask the human to open *Settings → MCP*, pick this host and press *Start configuration session*; then call `zigether_pair` |
| `bad_key` | `-32002` | key missing, stale, or argument ≠ header | call `zigether_pair` again |
| `key_issued_to` (+`holder`) | `-32002` | the window belongs to another host | finish that session or start a new one for this address |
| `tool_failed` | `200` + `isError: true` | the tool itself threw; `message` says why | read `message`, then `zigether_logs` |

| code / status | meaning |
|---|---|
| `-32020` + `400` | `Mcp-Method` / `Mcp-Name` missing or disagreeing with the body, or `MCP-Protocol-Version` ≠ `_meta.protocolVersion` |
| `-32022` + `400` | unsupported protocol version (`data.supported` lists what we speak) |
| `-32601` + `404`/`200` | unknown method (`initialize`, `server/discover`, `tools/list`, `tools/call`, `ping`, `notifications/*`) |
| `-32602` | malformed `params`, or an unknown tool name |
| `-32603` | server-side encode/initialise failure — retry once, then `zigether_logs` |
| `-32700` | body is not JSON |
| HTTP `403` | not RFC1918, or a foreign `Origin` |
| HTTP `404` | wrong path (only `/mcp`, `/mcp/status`) |
| HTTP `405` | `GET`/`DELETE` on `/mcp` — `POST` only |
| HTTP `413` | body over 64 KB |
| HTTP `415` | no `Content-Type: application/json` (modern era) |
| connection refused | listener down: master switch off, app not running, or window expired with the switch off |

`ping` is answered in both eras for compatibility but is not advertised in
`capabilities`: 2026-07-28 removed it from the protocol.

---

## Tools

Eighteen tools in four categories (`pairing`, `read-only`, `mutation`,
`diagnostics`). Every tool except `zigether_pair` and `zigether_extend` takes the
`key` argument. All work with the tunnel **down** unless stated — diagnosis
usually happens before connecting.

### Pairing

| tool | what it does |
|---|---|
| `zigether_pair` | ask for the key: `waiting` / `issued` (+ `key`, `expires_sec`, `minutes`) / `taken` (+ `holder`). Outside both gates; no `key` argument. Poll every 5-8 s. |
| `zigether_extend` | ask the human for more time; the answer says whether the request is on screen (`shown`) or the agent must say it in chat (`tell_user`). No `key` argument. |

### Profiles

| tool | what it does |
|---|---|
| `zigether_profiles` | `action=list/create/delete`; ids `p1..p5`, names `^[A-Za-z0-9][A-Za-z0-9_-]{0,11}$`, at most 5 |
| `zigether_get_profile` | fields of one profile (`profile` = id or name, default: active), never the password |
| `zigether_set_profile` | same field contract as the web form; a connected profile is refused with `{"error":"profile connected","hint":"disconnect, update, connect"}` |

### Settings and lifecycle

| tool | returns |
|---|---|
| `zigether_state` | `state`, `s`, `connected`, `detail`, `label`, `ip`, `prefix`, `net`, `ip_mode`, `gateway`, `dns`, `split_tunnel`, `split_net`, `routes_requested[]`, `rx`, `tx`, `dead_channel{heals,giveups,last_at,window_s,cooldown_s,max_heals}`, `rx_speed`, `tx_speed`, `mcp{activated,left_sec,agent_connected,last_tool,last_from}`, `metrics{enabled,pref,port,url,names}` |
| `zigether_connect` | Optional `profile` (ID or name; defaults to active). `{ok:true}` means the command was submitted. Returns `need_permission` or `another_profile_connected` rather than replacing another tunnel. |
| `zigether_disconnect` | `{ok:true}` |
| `zigether_logs` | `{lines, text}` — in-memory tail (up to 400 lines) of the app log, plus `agent_connected`, `last_call_at` |
| `zigether_metrics` | `action`: `status` (default) / `enable` / `disable` — the same switch as *Settings → Metrics*. Returns `{ok, enabled, pref, port, url, names[]}`: `enabled` is the live listener, `pref` the stored setting. `enable` binds port 9710 now and stores the preference; `disable` closes it at once and clears the preference. A busy port answers `ok:false, error:"bind_failed"` with `detail` and `hint` instead of a silent no-op; an unknown action answers `error:"unknown_action"`. |

`zigether_set_profile` field contract — identical to the phone web form, so a
value copied from either is valid in the other. Booleans are real booleans,
`ipMode` is `"dhcp"` / `"static"`, UDP acceleration is inverted (`noUdp`):

```json
{"key":"abcd2345efgh","server":"vpn.example.com","port":443,"hub":"VPN","user":"tv",
 "password":"","ipMode":"static","staticIp":"10.10.8.40",
 "staticMask":"255.255.255.0","staticGw":"","maxConn":1,
 "halfDuplex":false,"compress":false,"noUdp":true,"reconnect":true,
 "mtu":1500,"dns":"","autoconnect":false,"splitTunnel":true,
 "splitNet":"10.10.8.0/24","authMode":1,"language":"en"}
```

Semantics: **a missing key keeps the stored value** and an **empty password
keeps the stored password** — so a partial update never wipes the profile. The
password is never returned by any tool.

### Diagnostics

| tool | arguments | returns | why it matters |
|---|---|---|---|
| `zigether_routes` | — | `requested[]`, `framework[]`, `kernel[]` (`iface,dest,prefix,mask,gateway`), `kernel_tun[]`, `missing[]`, `tun_address`, `split_net`, `dhcp_gateway`, `dns`, `kernel_error?`, `consistent`, `verdict` | proves whether the address and the routed subnet agree, and whether the framework kept what the app asked for |
| `zigether_interfaces` | — | `session{state,ip_mode,address,prefix,network,mask,gateway,dns,split_tunnel,split_net}`, `interfaces[]` (`name,up,mtu,mac,addresses[{addr,prefix,network,mask,broadcast,family}]`), `default_network`, `physical_network`, `unknown[]`, `local_ipv4` | one call answers "which address/mask did I get, what is the gateway, which DNS am I really using" |
| `zigether_ping` | `host`, `count` (1–10, default 3) | `host`, `resolved`, `tunnel_up`, `rtts[]`, `received`, `sent`, `loss_percent`, `hint?` | ICMP through the routing the device currently has — works before connect; `host:"gateway"` pings the VPN gateway |
| `zigether_tcp_probe` | `host`, `port`, `timeout_ms` (default 3000) | `ok`, `ms`, `remote` or `error` | ICMP is often filtered; a TCP handshake answers "is the service reachable" (SMB 445/139, SSH, RDP) |
| `zigether_server_check` | `host?`, `port?` (defaults: profile) | `addresses[]`, `ok`, `ms`, `resolve_error?` | "is the VPN server alive at all" before blaming the tunnel |
| `zigether_http` | `url`, `method` (GET/HEAD/POST), `timeout_ms`, `max_bytes` (≤8192) | `ok`, `url`, `status?`, `ms`, `bytes?`, `content_type?`, `body?`, `error?` | application-layer reachability through the current route; **not** a bandwidth meter (it stops at 8 KB) |
| `zigether_arp` | — | `entries[{ip,mac,device,flags}]` or `error` + `note` | who is actually on the directly attached segments |

---

## Diagnostic recipes

**"It does not connect."**

1. `zigether_server_check` — DNS + TCP to the configured server. Not reaching it
   is not a tunnel problem: wrong host/port, firewall, or no internet.
2. `zigether_interfaces` → `physical_network` — is there an uplink at all, which
   interface, which DNS.
3. `zigether_ping {"host":"<server-ip>"}` — ICMP may be blocked; `ok:false` here
   does not contradict a working TCP.
4. `zigether_connect`, then `zigether_state` — `state`, `detail`, assigned `ip`
   and `net`.
5. `zigether_logs {"lines":120}` — the engine writes the auth/DHCP/TLS failures
   there verbatim.

**"Connected, but nothing works."**

1. `zigether_state` — does `ip`/`prefix`/`net` look sane, does `rx` grow at all.
2. `zigether_routes` — `consistent:false` plus the reason in `verdict` is the
   address/route mismatch case; also check `missing[]`.
3. `zigether_ping {"host":"gateway"}` — a reply from the gateway separates "the
   tunnel is up but the peer subnet is unreachable" from "the tunnel is dead".
4. `zigether_ping {"host":"<peer>"}` and `zigether_tcp_probe {"host":"<peer>","port":445}` —
   if ICMP fails but TCP connects, only ICMP is filtered.
5. `zigether_arp` — is the peer actually on an attached segment (it will not be,
   for hosts behind the VPN gateway; that is normal, not a fault).

**"Which address and mask am I supposed to have?"**

`zigether_state` → `ip`, `prefix`, `net`, `ip_mode`, `gateway`, `dns`;
`zigether_interfaces` → the same in the `session` block plus every interface.
With `ip_mode: "static"` compare against the profile (`zigether_get_profile`).

**"Is the SMB/HTTP/SSH host reachable?"**

`zigether_tcp_probe`, not `ping`: a handshake is what the client actually needs.
`zigether_server_check` for the VPN server itself.

### Throughput

There is no bandwidth tool over MCP, on purpose: a single 8 KB `zigether_http`
fetch measures a TCP burst, not a channel. Live rates are in `zigether_state`
(`rx_speed`, `tx_speed`, bytes per second) — read them while a transfer runs, or
after it finishes for the app's own moving average.

The honest number comes from the app's **Diagnostics** screen: *Allow transfer
test* opens a listener inside the tunnel, the second client enters the peer's VPN
address and presses *TEST* — each direction transfers a payload with a CRC check
and reports Mbps. That test needs two devices and a human; drive it over adb
(`am start ... --ez diag true`) or describe it to the user, and read the result
from `zigether_logs` / the screen.

---

## Honesty contract

The tools never invent values. When a source is unavailable the result says so
and explains why, because a made-up `0.0.0.0` or an empty list would send the
agent down the wrong path.

| situation | what you get |
|---|---|
| `/proc/net/route` or `/proc/net/arp` closed (Android 10+ denies procfs to apps) | `kernel_error` / `error: "not readable on this Android version (procfs is closed for apps since Android 10)"` + `note: "nothing to show - this does not mean the network is broken"`; `routes` still answers from `framework`, `interfaces` is complete |
| server handed no gateway | `gateway: "0.0.0.0"` plus an entry in `unknown[]`; `ping {"host":"gateway"}` refuses with the reason instead of pinging `0.0.0.0` |
| split tunnel keeps the device DNS | `session.dns: ""`, `default_network.dns: []`, but `physical_network.dns` has the resolver actually in use |
| ICMP blocked | `ping` returns `ok:false`, `loss_percent:100` and a `hint` pointing at `routes` and `tcp_probe` |
| interface without IPv4 (`p2p0`, down `eth0`) | listed in `unknown[]` only when it is not permanently empty noise |

Read `consistent`, `verdict`, `unknown[]` and `hint` out loud in your summary to
the user: they are the tools' own conclusions, and they are where the
diagnostics knowledge lives.

---

## Metrics

*Settings → Metrics* opens a Prometheus exposition on **port 9710** (MCP uses
9701-9703, the QR session 9801-9899). `GET /metrics`, LAN only, no auth, off by
default. An agent inside an open MCP session can flip the same switch with
`zigether_metrics` (`action=enable|disable|status`): `enable` binds the port and
stores the preference, `disable` closes it and clears the preference, `status`
returns the live state without changing anything. Whether the port is up or the
checkbox is ticked, the answer names it as `metrics: {enabled, pref, port, url,
names}` in `zigether_state`, so a scraper target is never guessed:

```
zigether_up 1
zigether_tunnel_state{profile="Home",state="connected"} 1
zigether_reconnects_total{profile="Home"} 3
zigether_dead_channel_heals_total{profile="Home"} 0
zigether_errors_total{profile="Home"} 1
zigether_rx_bytes_total{profile="Home"} 12345678
zigether_tx_bytes_total{profile="Home"} 987654
zigether_process_resident_bytes 41234432
zigether_process_cpu_seconds_total 12.50
```

## Client configuration

Any MCP client that speaks JSON-RPC over HTTP works. Point it at the endpoint and
nothing else:

```json
{
  "mcpServers": {
    "zigether": {
      "url": "http://192.168.1.50:9701/mcp"
    }
  }
}
```

Notes:

- The URL is **stable** across sessions; the key is not, so it travels in the
  `key` argument, taken from `zigether_pair` at runtime.
- No SSE: a client that insists on `Accept: text/event-stream` with an
  event-framed response body will not work against this endpoint.
- Plain HTTP, LAN only — do not expose the port to the internet. The only
  protection is the RFC1918 check plus the 5-30-minute window and its key.

### A device that comes and goes

The endpoint only exists while the app is alive: the master switch keeps the
listener up (and it comes back after a reboot), but a killed app, a flat battery
or a phone that is simply off means *connection refused*. A client that probes
its servers at startup therefore sees failures for a device that is fine an hour
later — and some clients respond by dropping the server and its tools from the
registry, or by tripping a circuit breaker that also blocks `zigether_pair`.

Configure the server as **on-demand** instead of probing it eagerly. In Hermes
(`config.yaml`):

```yaml
mcp_servers:
  zigether-a40:
    url: http://192.168.5.109:9701/mcp
    lazy: true        # tools come from the schema cache; the endpoint is
                      # connected on the first call, so an offline device never
                      # fails discovery and never parks the server
    timeout: 30       # seconds per tool call (default 300)
    enabled: true
```

`lazy` needs one successful connect first (it fills the schema cache), so add the
server while the phone is up. After that the 18 tools stay in the registry even
with the device switched off, and a call to a sleeping device fails once, with a
plain transport error, instead of a cascade of "server unreachable" strikes.

For other clients the equivalent is "connect on demand, do not cache the failed
probe". Where the client has no such mode, leave the app's master switch on: the
listener then exists for as long as the process does, and only a real app kill
breaks it.

---

## Operational notes

- One instance per process: starting again re-uses the running listener and
  reports the port it actually got (`9701`…`9703`).
- With the master switch on, the listener also comes back after the device is
  restarted (boot receiver) — the window still has to be opened by hand.
- Each request runs on its own thread, so a slow `ping`/`tcp_probe` does not
  block others.
- Tool calls are logged as `McpServer: call <tool> ok from <ip>` (never with
  arguments); modern clients leave `McpServer: agent <name>/<version>` on their
  first request.
- The MCP screen is the only way to open a window from the UI. During
  development it can be tapped over adb like any other control.
- A device reachable only through `adb forward` will drop the forward when the
  VPN connects (adb's sockets follow the default network) — re-create it after
  `connect`. On the LAN this does not apply.
