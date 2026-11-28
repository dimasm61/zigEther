# MCP endpoint — agent guide

zigEther ships an **MCP server inside the app**. An LLM agent on the same LAN can
read the connection state, change the profile, connect/disconnect and run
connectivity diagnostics — without adb, without screen scraping, without a
sidecar service.

The endpoint is **off by default**: no port exists until a human turns it on.
Read [Access model](#access-model) before writing a client.

- Protocol: JSON-RPC 2.0 over plain HTTP (no SSE, no `Mcp-Session-Id`)
- Endpoint: `http://<device-ip>:<port>/mcp`
- Ports: `9701`, then `9702`, `9703` if the first one is busy
- Clients: only loopback and RFC1918 (`10/8`, `172.16/12`, `192.168/16`)
- Auth: session key in the `X-MCP-Key` header, valid only inside the user's
  activation window

---

## Access model

Four levels, all enforced server-side. The UI that opens them lives on the
device: **Settings -> MCP for agent** (there is no MCP button in the header any
more).

| master switch | session | `tools/list` | `tools/call` | `zigether_pair` |
|---|---|---|---|---|
| off | — | no listener at all | — | — |
| on | none | yes, `activated: false` | `-32001` | `{"state":"waiting"}` |
| on | pairing done | yes, `activated: true` | yes, key + caller IP | `{"state":"issued", key}` |
| on | issued to another host | yes | `-32002` `key issued to <ip>` | `{"state":"taken", holder}` |

- **Master switch** — *Settings -> MCP for agent -> "Allow use of the MCP
  server"* (`mcpAtStart`). It is an app setting, not part of a profile. Turning
  it off closes the port immediately.
- **Pairing** — the human opens the same screen, sees the hosts that called
  `zigether_pair` in the last 20 seconds, picks one, chooses **5, 10 or 15
  minutes** and presses *Start configuration session*. The key is issued to that
  address only.
- **Key** — 12 chars, returned by `zigether_pair` (`state: issued`), required by
  `tools/call` as `X-MCP-Key`. A call carrying the right key from a *different*
  address is refused with `-32002 ... key issued to <ip>`; loopback is exempt so
  a local test (`adb shell ... nc 127.0.0.1 9701`) still works.
- **Session window** — while a session runs, the status line of the app shows
  `MCP 3:12 •`; the MCP screen becomes the session window (agent address, action
  log, extend 5/10/15, finish session, close window). Closing the window keeps
  the session; *Finish session* ends it.
- **Web page** — while a session is live the QR page is read-only: it shows a
  banner and refuses `save`, `connect`, `disconnect`, `newprofile`,
  `delprofile`, `profile` with `{"ok":false,"err":"..."}`.

### How the agent learns the key

1. `tools/list` works without a session and tells the agent to pair.
2. Call `zigether_pair` every 5-8 seconds. It answers `waiting` until the human
   starts a session, then `issued` with the key, or `taken` when the session
   belongs to another host.
3. Send `X-MCP-Key` on every `tools/call`.
4. Call `zigether_extend` before the session runs out. The answer carries
   `shown` (was the session window on screen) and `tell_user`: when `shown` is
   false the window is closed and the agent has to ask the human in chat.

The app log keeps the same trail:

```
McpServer: window open for 5 min, key <key>, paired to <ip>, url http://<ip>:<port>/mcp
McpServer: window extended by 5 min
McpServer: window closed (timeout)
```

---

## Smoke test

`GET /mcp` answers a one-line status JSON, no auth:

```bash
curl -s http://192.168.1.50:9701/mcp
# {"server":"zigether","endpoint":"/mcp","activated":false,"left_sec":0,"tools":12}
```

Full handshake (any JSON-RPC client works; `curl` shown for clarity):

```bash
BASE=http://192.168.1.50:9701/mcp

# 1. handshake - returns session.key when a window is open
curl -s -X POST "$BASE" -H 'Content-Type: application/json' -d '{
  "jsonrpc":"2.0","id":1,"method":"initialize",
  "params":{"protocolVersion":"2024-11-05","capabilities":{},
            "clientInfo":{"name":"my-agent","version":"1"}}}'

# 2. some clients send this right after initialize; the server answers 202
curl -s -X POST "$BASE" -H 'Content-Type: application/json' -d '{
  "jsonrpc":"2.0","method":"notifications/initialized"}'

# 3. what is available
curl -s -X POST "$BASE" -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/list"}'

# 4. call a tool (key from step 1)
curl -s -X POST "$BASE" -H 'Content-Type: application/json' \
  -H 'X-MCP-Key: <session.key>' \
  -d '{"jsonrpc":"2.0","id":3,"method":"tools/call",
       "params":{"name":"zigether_state","arguments":{}}}'
```

`initialize` response shape:

```json
{"jsonrpc":"2.0","id":1,"result":{
  "protocolVersion":"2024-11-05",
  "capabilities":{"tools":{"listChanged":false}},
  "serverInfo":{"name":"zigether","version":"1.0"},
  "instructions":"...",
  "activated":true,
  "session":{"activated":true,"left_sec":287,"key":"abcd2345efgh",
             "url":"http://192.168.1.50:9701/mcp","agent_connected":false}}}
```

`tools/call` response shape:

```json
{"jsonrpc":"2.0","id":3,"result":{
  "content":[{"type":"text","text":"{ ...pretty JSON of the same data... }"}],
  "structuredContent":{"state":"CONNECTED","ip":"10.10.8.43","net":"10.10.8.0/24"},
  "isError":false}}
```

Use `structuredContent` when your client understands it, the `text` copy
otherwise. A tool that fails internally still answers `200` with
`isError: true` and the message in `content[0].text`.

---

## Errors

| code | meaning | what to do |
|---|---|---|
| `-32001` | no MCP session | ask the human to open *Settings -> MCP*, pick this host and press *Start configuration session*; then call `zigether_pair` |
| `-32002` | `X-MCP-Key` missing/stale, or the key belongs to another IP | call `zigether_pair` again; if the answer is `taken`, another host owns the session |
| `-32601` | unknown method | only `initialize`, `tools/list`, `tools/call`, `ping` (+ `notifications/*`) exist |
| `-32602` | unknown tool name | see `tools/list` |
| `-32603` | server-side encode/initialise failure | retry once, then read `zigether_logs` |
| `-32700` | body is not JSON | fix the request |
| HTTP `403` | client address is not RFC1918 | connect from the LAN, not through a public proxy |
| HTTP `404` | wrong path | the only endpoint is `/mcp` |
| HTTP `413` | body over 64 KB | trim the argument |
| connection refused | listener down | master switch off, app not running, or window expired with the switch off |

---

## Tools

Sixteen tools in four categories (`pairing`, `read-only`, `mutation`, `diagnostics`).
Every one works with the tunnel **down** unless stated - diagnosis usually happens
before connecting.

### Pairing

| tool | what it does |
|---|---|
| `zigether_pair` | ask for the key: `waiting` / `issued` (+ key, expires_sec) / `taken` (+ holder). Outside both gates, LAN only. Poll every 5-8 s. |
| `zigether_extend` | ask the human for more time; the answer says whether the request is on screen (`shown`) or the agent must say it in chat (`tell_user`) |

### Profiles

| tool | what it does |
|---|---|
| `zigether_profiles` | `action=list/create/delete`; ids `p1..p5`, names `^[A-Za-z0-9][A-Za-z0-9_-]{0,11}$`, at most 5 |
| `zigether_get_profile` | fields of one profile (`profile` = id or name, default: active), never the password |
| `zigether_set_profile` | same field contract as the web form; a connected profile is refused with `{"error":"profile connected","hint":"disconnect, update, connect"}` |

### Settings and lifecycle

| tool | returns |
|---|---|
| `zigether_state` | `state`, `s`, `connected`, `detail`, `label`, `ip`, `prefix`, `net`, `ip_mode`, `gateway`, `dns`, `split_tunnel`, `split_net`, `routes_requested[]`, `rx`, `tx`, `rx_speed`, `tx_speed`, `mcp{activated,left_sec,agent_connected,last_tool,last_from}` |
| `zigether_get_profile` | all stored fields **except** the password, plus `password_set: true|false` |
| `zigether_set_profile` | writes the fields present in `arguments` and returns the profile now in effect |
| `zigether_connect` | `{ok:true}` or `{ok:false,error:"need_permission",hint:"..."}` |
| `zigether_disconnect` | `{ok:true}` |
| `zigether_logs` | `{lines, text}` — in-memory tail (up to 400 lines) of the app log, plus `agent_connected`, `last_call_at` |

`zigether_set_profile` field contract — identical to the phone web form, so a
value copied from either is valid in the other. Booleans are real booleans,
`ipMode` is `"dhcp"` / `"static"`, UDP acceleration is inverted (`noUdp`):

```json
{"server":"vpn.example.com","port":443,"hub":"VPN","user":"tv",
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

*Settings -> Metrics* opens a Prometheus exposition on **port 9710** (MCP uses
9701-9703, the QR session 9801-9899). `GET /metrics`, LAN only, no auth, off by
default. `zigether_state` reports `metrics: {enabled, port, url, names}` so an
agent can point a scraper at it:

```
zigether_up 1
zigether_tunnel_state{profile="Home",state="connected"} 1
zigether_reconnects_total{profile="Home"} 3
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

- The URL is **stable** across sessions; the session key is not, so it is taken
  from `initialize` at runtime rather than stored in the config.
- No SSE: a client that insists on `Accept: text/event-stream` with an
  event-framed response body will not work against this endpoint.
- Plain HTTP, LAN only — do not expose the port to the internet. The only
  protection is the RFC1918 check plus the 5/10-minute window and its key.

---

## Operational notes

- One instance per process: starting again re-uses the running listener and
  reports the port it actually got (`9701`…`9703`).
- With the master switch on, the listener also comes back after the device is
  restarted (boot receiver) — the window still has to be opened by hand.
- Each request runs on its own thread, so a slow `ping`/`tcp_probe` does not
  block others.
- Tool calls are logged as `McpServer: call <tool> ok from <ip>`; the window and
  listener transitions are logged too.
- The `MCP` button is the only way to open a window from the UI. During
  development it can be tapped over adb like any other control.
- A device reachable only through `adb forward` will drop the forward when the
  VPN connects (adb's sockets follow the default network) — re-create it after
  `connect`. On the LAN this does not apply.
