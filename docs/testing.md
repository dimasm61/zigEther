# Testing

What was tested, on which device, and the results. This is the public mirror of the
device matrix kept in the private spec repo; the full UI acceptance checklist lives
in the private repo's `docs/10_ui_tests.md`.

## Devices

| Key | Device | Android / API | ABI | Role |
|---|---|---|---|---|
| `neffos` | Neffos Y5L TP801A | 6.0.1 / 23 | armeabi-v7a | main debug device: smoke, regression, ABI check |
| `bravia` | Sony Bravia W80C | 7.0 / 24 | armeabi-v7a | target TV: D-pad, pads, banner, 10-foot |
| `dexpk48` | DEXP K48 | 11 / 30 | arm64-v8a (+v7a) | tablet 600dp: landscape, events pane |
| `samsunga40` | Samsung Galaxy A40 | 11 / 30 | arm64-v8a (+v7a) | phone 360dp: localization |
| `oppo` | OPPO CPH2801 | 16 / 36 | arm64-v8a | modern 64-bit, cellular |
| `meizu` | Meizu M6 (Flyme 7.1.2.0G) | 7.0 / 24 | arm64-v8a | phone 360dp near the modern API floor, vendor-quirk ROM |
| `lenovo` | Lenovo A7600-H | 4.4.2 / 19 | armeabi-v7a | tablet 800dp below the `modern` minSdk → `legacy`/`api16` builds only |
| `boyue` | BOYUE T80S (Boeye e-reader) | 4.2.2 / 17 | armeabi-v7a | the `api16` floor (minSdk 17); USB PID changes on replug (`2207:0006`↔`0010`) — keep the PVE passthrough rule updated or bind by port |
| `emux86` | Android emulator, `sdk_gphone64_x86_64` | 13 / 33 | x86_64 | the only x86_64 device: x86_64 APK, native lib, tunnel, MCP, phone layout. **Started by hand** — it is not always running, see below |

Added to the bench on 2026-12-01: `meizu`, `lenovo`, `boyue` (plus the DEXP K48
back on the bus). No acceptance runs recorded yet — first runs pending.

## Results matrix

| Test | neffos | bravia | dexpk48 | samsunga40 | oppo | emux86 |
|---|---|---|---|---|---|---|
| Connect / route / DNS / DHCP / static IP | ✅ | ✅ | – | – | ✅ | ✅ (DHCP) |
| Split vs full tunnel | ✅ | ✅ (split) | – | – | ✅ (cellular) | ✅ (split) |
| D-pad focus / QWERTY pad / NumPad / banner | ✅ (emulated) | ✅ (remote) | – | – | – | – |
| QR session (save/connect/ping/finish/timeout) | ✅ | ✅ | – | – | ✅ | – |
| Diagnostics (ping / link test / history / CRC) | ✅ | ✅ (ping) | ✅ | – | – | ✅ (ping, tcp, http) |
| MCP endpoint (13 tools, gates, key) | ✅ | ✅ | ✅ | – | ✅ | ✅ |
| MCP metrics tool (`zigether_metrics`: enable/status/disable, bind failure) | ✅ | – | ✅ | ✅ | – | – |
| Lifecycle (sleep / reboot / backoff / network switch) | ✅ | – | ⬜ | ⬜ | ✅ | ⬜ |
| Localization (14 langs, RTL, CJK brackets) | – | – | – | ✅ | – | – |
| arm64 build | – | – | – | – | ✅ | – |
| x86_64 build | – | – | – | – | – | ✅ |
| SMB load (speed / stability / integrity) | ✅ | ✅ | – | – | – | – |

`✅` passed · `⬜` applicable, not yet run · `–` not applicable to that device.

## 2026-11-28 — profiles, settings screen, compact form, MCP pairing, metrics

Checked on four x86_64 emulators (`emulator-5554` small phone 480x854, `-5556`
phone 1080x2372, `-5558` tablet 1280x800, `-5560` Android TV 1920x1080). No
physical devices were used in this iteration.

| Test | small phone | phone | tablet | TV |
|---|---|---|---|---|
| First start creates `profile-1`, old data cleared | ✅ | ✅ | ✅ | ✅ |
| Header: profile dropdown, no MCP/log buttons, QR on TV only | ✅ | ✅ | ✅ | ✅ |
| Actions row under the header (Connect / Disconnect / Save / Delete) | ✅ | ✅ | ✅ | ✅ |
| Compact grid: 2 columns (portrait phone), 4-5 (TV/tablet/landscape) | ✅ | ✅ | ✅ | ✅ |
| TV landscape fits without scrolling (incl. split subnet) | – | – | – | ✅ |
| Create profile from `+ ADD NEW PROFILE`, delete with confirmation | – | ✅ | – | ✅ |
| Unsaved-changes dialog on switch; spinner keeps the old profile | – | ✅ | – | – |
| History arrows on server / hub / IP / mask / gateway / DNS | – | ✅ | – | – |
| Settings screen: five uniform rows, focus ring on TV, version on the right | ✅ | ✅ | – | ✅ |
| Diagnostics: three host+port rows, ping, curl (https first, then http) | – | ✅ | – | – |
| Benchmark block with target + note, disabled until the flag is on | – | ✅ | – | – |
| MCP: listener off by default, enable, address + QR | – | – | – | ✅ |
| MCP pairing: request list, start session, key issued to the host | – | – | – | ✅ |
| MCP gates: no key → `-32002`, with key → data | – | – | – | ✅ (loopback) |
| MCP profiles tool: list, get/set with `profile`, name validation | – | – | – | ✅ |
| Web page: profile select/add/delete, read-only during a session | – | – | – | ✅ |
| Metrics: port 9710, exposition, counters, RSS, CPU | – | ✅ | – | – |
| Localization: ja on a 360dp phone (buttons wrap, no clipping) | ✅ | – | – | – |
| Certificate directory: create on save, move on rename, delete with profile | – | – | – | ✅ |

Not covered here (needs the hub credentials, entered by a human): a live tunnel,
the read-only lock of a connected profile, the CONNECTED · profile status line and
the benchmark against a second client. Those stay open in the change checklist.

## 2026-12-16 — `zigether_metrics` MCP tool (port 9710 on/off from an agent)

Checked on five physical devices with debug builds (`versionName mcp-metrics`,
`versionCode 105`, package suffix `.reaudit`), driven over adb; the agent host
opened a real MCP pairing session on each device, then called the tool over the
LAN and scraped `GET /metrics` with `curl`. No VPN hub was needed (tunnel down).

| Device | Android / API | Flavour | Result |
|---|---|---|---|
| `neffos` | 6.0.1 / 23 | modern | ✅ `tools/list` 18 in legacy and modern eras; `enable` → HTTP 200, `zigether_up 1`, all 10 metric names; `disable` → `connection refused`; `bind_failed` with port 9710 occupied by `toybox nc` (`EADDRINUSE`, pref stays off, app alive); no-session gate `-32001`/`no_session` and port closed; manual Settings checkbox toggles `enabled`/`pref` both ways |
| `dexpk48` | 11 / 30 | modern | ✅ full flow: 18 tools, enable/curl 200 (`zigether_up 1` + 10 names), idempotent `enable`, state/metrics agree, Settings checkbox true after enable and false after disable, `unknown_action` on bad action |
| `samsunga40` | 11 / 30 | modern | ✅ same full flow; `bind_failed` behaviour not repeated on this unit |
| `lenovo` | 4.4.2 / 19 | legacy | ✅ same full flow on the legacy product (`mcp-metrics-legacy`, 18 tools, enable/curl 200, disable refused, checkbox sync) |
| `boyue` | 4.2.2 / 17 | legacy | ✅ same full flow on the API 17 floor |

Notes: on the API 30 devices `uiautomator dump` fails with `could not get idle
state`, so the pairing button was tapped by measured screenshot coordinates; on
API 17 the dump file had to be written to `/data/local/tmp/ui.xml` (the `/sdcard`
copy is not readable by the shell user). Observed response contract:
`{ok, enabled, pref, port, url, names[]}` with `enabled` = live listener and
`pref` = stored switch; `url` is `null` while off; bind conflict answers
`ok:false, error:"bind_failed", detail:"BindException: bind failed: EADDRINUSE
(Address already in use)"` and leaves `pref` false.

Not covered in this run: a live tunnel at the moment of the scrape (metrics were
scraped with the tunnel down; the exposition code for tunnel counters was not
changed) and the Bravia/OPPO/emulator units.

## The x86_64 emulator

There is no x86_64 hardware on the bench, so the `modern-x86_64` variant is checked on an
Android emulator running on a Windows machine. It is the real x86_64 Android image, so the
APK, the native library and the tunnel are exercised for real; only the link speed is
emulated, and the app's own layout is the phone one.

**It is not a permanently available device.** It is started and stopped by hand, so before
anything is attempted against it — a screenshot, an install, an MCP call — confirm that it
is running and wait until `adb -H <adb-host> -P <adb-port> devices` lists `emulator-5554`.
Do not assume it is up and do not start it from another machine.

Setup (Windows, `cmd`): `sdkmanager.bat "emulator" "system-images;android-33;google_apis;x86_64"`,
then `avdmanager.bat create avd -n zigx86 -k "system-images;android-33;google_apis;x86_64" -d pixel_5`,
then `emulator.exe -avd zigx86`. Hardware acceleration (WHPX or the AEHD driver) is required —
`emulator.exe -accel-check` says whether it is on.

Its adb server can be reached over the network, so the emulator can be driven from another
machine (host and port of that adb server are deployment-specific and are not part of this
document):

```bash
adb -H <adb-host> -P <adb-port> devices
adb -H <adb-host> -P <adb-port> -s emulator-5554 exec-out screencap -p > emux86.png
adb -H <adb-host> -P <adb-port> -s emulator-5554 shell 'dumpsys package io.github.dimasm61.zigether | grep primaryCpuAbi'
adb -H <adb-host> -P <adb-port> forward tcp:9701 tcp:9701   # then: curl 127.0.0.1:9701/mcp
```

Two things cost time here:

- `adb forward` listens on the **adb-server host**, not on the device and not on the caller —
  the MCP endpoint is reachable only from the machine that runs that adb server.
- the emulator image has `nc` but **no `curl`/`wget`**, so a caller that only has adb sends
  the request itself: base64 the whole thing (headers with CRLF + body) into a file on the
  device and pipe it to `nc 127.0.0.1 9701`. The MCP window has to be open first: tap `MCP`,
  then `5 MIN` (coordinates from `uiautomator dump`), and `initialize` returns the session
  key that `tools/call` wants in `X-MCP-Key`.

Last result (2026-11-27, `0.1`, `primaryCpuAbi=x86_64`): app installs and launches, tunnel
`CONNECTED` on `10.10.8.96` with split `10.10.7.0/24`, 13 MCP tools, `zigether_http`
→ `200`, 373 ms, 1482 B from the proxy-manager page, `zigether_ping 10.10.8.40`
→ `ok:true`, rtts `[1,0,1]`, `icmp_allowed:true`, `zigether_tcp_probe 10.10.9.1:443`
→ honest `ECONNREFUSED`.

## Notable results

- **Connect**: TLS 1.3, auth 55–100 ms, DHCP ~0.3 s; default route + DNS in the tun;
  `ping 10.10.9.1` and `8.8.8.8` — 0 % loss.
- **Split tunnel**: `route: 10.10.9.0/24`, `ping 8.8.8.8` ~8 ms direct; full tunnel
  `0.0.0.0/0` ~23 ms through the hub.
- **Per-peer ARP**: same-subnet peers reachable (the hub switches by MAC);
  first ping may drop while ARP resolves.
- **Load (SMB through the tunnel)**: ~20 Mbit/s ceiling, 10.7 GiB over 75 min with
  zero retries; sha256/md5 byte-identical both ways.
- **Throughput vs parameters**: `maxConn 4` ≈ +20 % down / +33 % up vs `maxConn 1`;
  UDP acceleration helps at `maxConn 1` but adds nothing on top of `maxConn 4`.
- **arm64**: v7a-only APK fails on modern phones with
  `INSTALL_FAILED_NO_MATCHING_ABIS`; a separate `arm64-v8a` build works (OPPO,
  Android 16, over cellular).

## TV-specific notes

- On the Bravia only the release signature installs; `screencap`/`uiautomator` return
  empty after a run of captures, so visual checks are done before that and the rest
  via logs/`/state`.
- The full tunnel is deliberately not enabled on the TV: it would capture the adb
  traffic, leaving no way back except the remote.
