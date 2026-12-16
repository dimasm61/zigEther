# zigEther

**English** | [Русский](README.ru.md)

A SoftEther VPN client for Android — TV, tablet and phone. Built for old hardware:
it runs on a 2015 Sony Bravia with a remote and 1 GB of RAM, and also on modern
64-bit phones.

The tunnel engine is [SoftEtherZig](https://github.com/dimasm61/SoftEtherZig)
(Apache-2.0, written in Zig — a vendored fork; the upstream GitHub mirror was
removed by the vendor), wrapped in a thin Java `VpnService`.

[![latest release](https://img.shields.io/github/v/release/dimasm61/zigEther?include_prereleases&label=release)](https://github.com/dimasm61/zigEther/releases/latest)
[![license: Apache 2.0](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](LICENSE)

<p align="center">
  <img src="docs/media/screens/main.png" width="230" alt="zigEther main screen: profile selector, Connect / Edit / Delete, status line">
  <img src="docs/media/screens/edit-profile.png" width="230" alt="Profile editor: server, port, hub, login, DHCP or static address, tunnel parameters">
  <img src="docs/media/screens/settings.png" width="230" alt="Settings: language, log, diagnostics, MCP for agent, metrics">
</p>

<p align="center"><sub>Main screen · profile editor · Settings — phone layout, dark theme</sub></p>

## Download

Signed APKs are on the **[Releases page](https://github.com/dimasm61/zigEther/releases/latest)** —
no toolchain needed:

| Device | Asset | ABI | minSdk |
|---|---|---|---|
| Android 5.0+ — TV, TV box, tablet, phone | `zigEther-<version>-modern.apk` | `armeabi-v7a` + `arm64-v8a` | 21 |
| Android 4.2–4.4 | `zigEther-<version>-legacy.apk` | `armeabi-v7a` | 17 |

- **Unsure which one?** Take **modern** — it is a single universal file for 32-
  and 64-bit ARM devices.
- **legacy** has its own package id (`io.github.dimasm61.zigether.legacy`) and
  installs next to a modern build. Per-app routing exists on modern only
  (Android 5.0+).
- Each release also carries `SHA256SUMS`, a QR code per APK, and APK build
  provenance: `gh attestation verify <apk> --repo dimasm61/zigEther`.
- All releases so far are tagged betas; every tag keeps its own notes, APKs and
  checksums.

### Quick start — three steps, no console

1. Copy the APK to the device and install it (sideload: allow *install unknown
   apps* for the file manager you open it from).
2. **On a TV / box:** press **QR** in the header, scan the code with the phone
   camera — both devices must be on the same Wi-Fi. The phone opens the setup
   page in its browser. **On a phone / tablet** just fill the form on the device
   — the QR page is a TV-side feature.
3. Enter server, port, hub, user and password, press **Save**, then **Connect**.

The password and client certificates cannot be sent from the phone page unless
you flip *Allow sending the hub password from the phone* on the QR screen — it
is off by default, because that page is plain HTTP on your LAN. Without the
switch, type the password on the device itself (on a TV, with the on-screen
keyboard).

The QR session lives 5 minutes on a random LAN port and stops as soon as you
press **Finish** on the page.

## SoftEther server requirements

Any standard SoftEther VPN Server works: zigEther speaks SoftEther's own
protocol over TLS on TCP, and nothing has to be installed on the hub for it.

| Question | Answer |
|---|---|
| Server side | SoftEther VPN Server with a virtual hub and a user for the client. |
| Address in the hub | The hub hands the client an address over DHCP (SecureNAT or a DHCP server behind a local bridge) — or put a **static** IP, mask and gateway in the profile. |
| Port | Whatever the server listens on — 443, 992, 1194, 5555. The client dials out; only the server's port has to be reachable from the LAN/Internet the client sits on. |
| Authentication | Anonymous, user + password, or a **client certificate** (PEM) in the profile. Server-side account backends — RADIUS, NT domain, hub certificates — are transparent: the hub validates, the client sends what the profile holds. |
| L2 / L3 | An L2 (Ethernet) client like the official SoftEther client: same-subnet peers are reached by ARP through the hub, the hub switches by MAC. |
| VPN Azure | No Azure-specific code and not on the test bench. Azure is a relay in front of your server, so a hub that accepts these credentials should work through it — treat that as untested. The same goes for VPN Gate and cascade connections: the client just sees a SoftEther endpoint. |
| Routing on the client | Three modes: everything through the tunnel, only the listed subnets (split tunnel, default), or everything except the listed subnets. Per-app include/exclude on Android 5.0+. |

## Features

| | |
|---|---|
| package | `io.github.dimasm61.zigether` (legacy: `…zigether.legacy`) |
| SDK | modern `minSdk 21` (Android 5.0), `targetSdk 35`; legacy `minSdk 17` (Android 4.2), `targetSdk 34` |
| ABI | modern `armeabi-v7a` + `arm64-v8a` (`modern-x86_64` variant on request); legacy `armeabi-v7a` |
| stack | Java + Views, **no** AndroidX / Compose / Kotlin |
| size | release APK ~8.6 MB modern universal, ~3 MB legacy (v0.2.4-beta) |
| engine | SoftEtherZig pinned in `ENGINE_VERSION` (`v0.3.16-zigether.1`), libs pinned by digest |

APK size and memory are the primary constraints (the TV has 1 GB RAM), which is why
the stack stays dependency-free.

- **Profiles** — up to five connection profiles (home, work, ...), switched from a
  dropdown in the header; the connected one is read-only until you disconnect.
  Certificates live in `files/certs/<profile name>/` and move with a rename.
  **Duplicate** copies a profile with independent credential files.
- Profile: server / port / hub / user, virtual address (**DHCP or static** IP).
- Tunnel: TCP connection count, MTU, DNS, half-duplex, compression, UDP acceleration,
  reconnect, autoconnect on boot.
- **Extended parameters** screen, per profile: routing modes, per-app package lists,
  stable inner MAC, IPv6 block (stored; the engine has no IPv6 getters yet),
  dead-channel watchdog (silent-channel thresholds and attempts).
- **Server authentication** per profile: `Certificate` (default for new profiles —
  Mozilla CA bundle, host/IP must match), `Fingerprint` (pinned SHA-256, right for
  a self-signed home hub) or `No check` (historical). Checked inside the TLS
  handshake, before the hub credentials are sent.
- Authentication: anonymous, standard password, and **client certificate** (PEM).
- **QR onboarding** — set the client up from a phone: the device runs a tiny
  token-protected HTTP server, the phone opens the settings page in a browser.
  The page mirrors the app form by form and sends **Save** and **Connect** as
  separate commands.
- **Diagnostics** — three address rows with history, ping and curl per row, and a
  **transfer benchmark between two zigEther clients**. It is a peer test, not a
  public speed-test server: the target is the VPN address of a second device
  running this same app on the same hub. Both sides listen on port 28765 (opt-in
  switch on the Diagnostics screen); the device that starts the test connects to
  the peer's tunnel address, pushes 50 MB through the tunnel, verifies the CRC the
  peer reports, pulls 50 MB back and checks that CRC, then shows the time each
  way round.
- **MCP endpoint for agents** — an LLM agent on the same LAN can read state, edit
  profiles, connect and run diagnostics over JSON-RPC (18 tools); off by default,
  and a session is paired to one host from *Settings -> MCP for agent* for 5, 10
  or 15 minutes. See `MCP.md`.
- **Metrics** — an optional Prometheus exposition on port 9710 (LAN only),
  switched in *Settings → Metrics* or from an MCP session via `zigether_metrics`.
- **Quick Settings tile and home-screen widget** (Android 7.0+) — connect and
  disconnect from the shade, tunnel state on the icon.
- **One settings screen** — language, log, diagnostics, MCP and metrics as five
  rows of the same shape; header keeps only the profile selector, QR (TV) and the
  theme switch.
- **14 languages**, RTL (Persian), units and technical messages kept in Latin.
- TV-first UI: D-pad focus, on-screen QWERTY and numeric pads, launcher banner,
  no system IME.

## Security — listeners and trust

Nothing listens until you switch it on. The QR page, MCP and metrics accept only
loopback and private LAN addresses (RFC 1918) and refuse the rest; the benchmark
listener is meant for a peer inside the VPN. All but metrics also need a secret
that is shown on the device:

| Interface | Port | Default | Protection |
|---|---|---|---|
| QR setup page | random 9801–9899 | off; 5-minute session | one-time token in the URL; hub password and PEM refused unless explicitly allowed |
| MCP for agents (JSON-RPC) | 9701–9703 | off | 12-char session key issued on the device, 5/10/15-minute window |
| Prometheus metrics | 9710 | off | loopback + RFC 1918 only, no auth; can be switched on/off from an open MCP session (`zigether_metrics`) |
| Transfer benchmark | 28765 | off | opt-in switch on the Diagnostics screen; while it is on, any peer inside the VPN can connect — in practice the other zigEther client |

Secrets stay out of logs and exports; automation intent extras (`qr`, `diag`,
`autotest`) are debug-only and ignored in release builds. Details:
`docs/security.md`.

## Build

```bash
./make.sh list                    # the five variants and what each one covers
./make.sh modern-universal        # -> releases/zigEther-<version>-modern-universal.apk
./make.sh legacy-armv7 --release  # signed APK for Android 4.2-4.4
```

Everything lands in `releases/` with a `.sha256` next to it and a `releases/index.md`
saying which file covers which devices. No toolchain on the machine? Add `--docker`
to the same command and only the Android SDK is needed.

Requirements: JDK 17, Zig 0.15+, Android NDK **23.2.8568313**, Gradle 8.14.3 (the
wrapper `./gradlew` is in the repo). Set `sdk.dir` in `local.properties` or
`ANDROID_HOME`. The r26 NDK has no API-17 sysroot, so it builds four variants out of
five — the legacy product needs r23/r24.

The engine sources (`softetherzig/`, ~46 MB) are not in git — only its `build.zig`
is. They come from the public fork at the tag pinned in `ENGINE_VERSION`; clone it
into place before the first native build (the upstream GitHub mirror is gone, the
fork carries the Android patches):

```bash
git clone https://github.com/dimasm61/SoftEtherZig softetherzig
git -C softetherzig checkout "$(tr -d '\r\n' < ENGINE_VERSION)"   # v0.3.16-zigether.1
```

`scripts/build_native.sh` applies `patches/softetherzig-android.patch` automatically
when the tree does not carry it yet. To skip the Zig build, the same tag's release
ships the prebuilt libraries: `scripts/fetch_engine_libs.sh` downloads them, checks
them against `engine-assets/<tag>.sha256` and fills `app/src/*/jniLibs/` — the step
release CI runs. `./make.sh` still expects the `softetherzig/` tree to be present.

Windows: the native libraries need WSL2 (or a Linux machine) — assembling and signing
APKs works natively with `--skip-native`. Everything else is in `docs/build.md`.

## TV setup — two illustrated workflows

Animated illustrations, not screen recordings: addresses, outputs and telemetry in
them are examples. Both show the case the QR page exists for — setting up a TV
without typing with a D-pad.

| Phone setup — 30 s loop | Agent setup — 69 s loop |
|---|---|
| <img src="docs/media/tv-setup/android-tv-qr.gif" width="420" alt="TV shows a QR code, a phone scans it, fills the form in the browser, saves and connects the TV"> | <img src="docs/media/tv-setup/android-tv-mcp.gif" width="420" alt="MCP for agent switched on at the TV, the agent pairs with the timed session and runs ping and curl diagnostics"> |

- **Phone setup** (left) — open **QR** on the TV, scan it with a phone on the same
  Wi-Fi, fill the form in the browser, press **Save** and then **Connect** from the
  same phone page.
- **Agent setup** (right) — open *MCP for agent*, switch it on, give the agent the
  TV's LAN address and approve the timed session on the TV; the agent pairs,
  connects and runs diagnostics (ping, curl) through the tunnel.

## Documentation

| File | Contents |
|---|---|
| `README.ru.md` | Russian translation of this file |
| `docs/build.md` | full build instructions (native libs, ABIs, release signing) |
| `docs/build-products.md` | the modern / legacy products and their package ids |
| `docs/architecture.md` | engine / platform-host / UI split |
| `docs/security.md` | server authentication, secrets, local listeners, release pipeline |
| `docs/testing.md` | what was tested, on which device, and the results |
| `docs/custom-targets.md` | building for other APIs, ABIs (ARMv6/musl) and CPUs |
| `MCP.md` | agent guide: endpoint, access model, error codes, all 18 tools, diagnostic recipes |
| `docs/ru/` | Russian copies of the same documents |

## License

Apache-2.0. See `LICENSE`.

God bless Apache 2.0, Zig, LLMs, and AI agents! 