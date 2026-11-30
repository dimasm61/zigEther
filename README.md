# zigEther

A SoftEther VPN client for Android — TV, tablet and phone. Built for old hardware:
it runs on a 2015 Sony Bravia with a remote and 1 GB of RAM, and also on modern
64-bit phones.

The tunnel engine is [SoftEtherZig](https://github.com/dimasm61/SoftEtherZig)
(Apache-2.0, written in Zig — a vendored fork; the upstream GitHub mirror was
removed by the vendor), wrapped in a thin Java `VpnService`.

| | |
|---|---|
| package | `io.github.dimasm61.zigether` |
| SDK | `minSdk 21` (Android 5.0), `targetSdk 34` (Play requirement for Android TV) |
| ABI | `armeabi-v7a` + `arm64-v8a` (Play requires the 64-bit one) |
| stack | Java + Views, **no** AndroidX / Compose / Kotlin |
| size | debug ~2.4 MB, release ~2.3 MB |

APK size and memory are the primary constraints (the TV has 1 GB RAM), which is why
the stack stays dependency-free.

## Just want an APK?

```bash
./make.sh list                    # the variants and what devices each covers
./make.sh modern-universal        # -> releases/zigEther-<version>-modern-universal.apk
./make.sh legacy-armv7 --release  # signed APK for Android 4.2-4.4
```

Everything lands in `releases/` with a `.sha256` next to it and a `releases/index.md`
saying which file covers which devices. No toolchain on the machine? Add `--docker`
to the same command and only the Android SDK is needed.

## Features

- **Profiles** — up to five connection profiles (home, work, ...), switched from a
  dropdown in the header; the connected one is read-only until you disconnect.
  Certificates live in `files/certs/<profile name>/` and move with a rename.
- Profile: server / port / hub / user, virtual address (**DHCP or static** IP).
- Tunnel: TCP connection count, MTU, DNS, half-duplex, compression, UDP acceleration,
  reconnect, autoconnect on boot.
- Routing: **split tunnel** (VPN subnet only, default) or full tunnel (`0.0.0.0/0`).
- Authentication: anonymous, standard password, and **client certificate** (PEM).
- **QR onboarding** — set the client up from a phone: the device runs a tiny
  token-protected HTTP server, the phone opens the settings page in a browser.
- **Diagnostics** — three address rows with history, ping and curl per row, and a
  transfer benchmark (opt-in listener on 28765).
- **MCP endpoint for agents** — an LLM agent on the same LAN can read state, edit
  profiles, connect and run diagnostics over JSON-RPC; off by default, and a session
  is paired to one host from *Settings -> MCP for agent* for 5, 10 or 15 minutes.
  See `MCP.md`.
- **Metrics** — an optional Prometheus exposition on port 9710 (LAN only).
- **One settings screen** — language, log, diagnostics, MCP and metrics as five
  rows of the same shape; header keeps only the profile selector, QR (TV) and the
  theme switch.
- **14 languages**, RTL (Persian), units and technical messages kept in Latin.
- TV-first UI: D-pad focus, on-screen QWERTY and numeric pads, launcher banner,
  no system IME.

## Build

```bash
./make.sh list                    # the five variants and what each one covers
./make.sh modern-universal        # -> releases/zigEther-<version>-modern-universal.apk
```

Requirements: JDK 17, Zig 0.15+, Android NDK **23.2.8568313**, Gradle 8.14.3 (the
wrapper `./gradlew` is in the repo). Set `sdk.dir` in `local.properties` or
`ANDROID_HOME`. The r26 NDK has no API-17 sysroot, so it builds four variants out of
five — the legacy product needs r23/r24.

The engine sources (`softetherzig/`, ~46 MB) are not in git — only its `build.zig`
is. Put a working copy of that directory in place before the first native build;
upstream is no longer reachable, so a fresh clone alone cannot build the `.so`.

Windows: the native libraries need WSL2 (or a Linux machine) — assembling and signing
APKs works natively with `--skip-native`. Everything else is in `docs/build.md`.

## Documentation

| File | Contents |
|---|---|
| `docs/build.md` | full build instructions (native libs, ABIs, release signing) |
| `docs/architecture.md` | engine / platform-host / UI split |
| `docs/testing.md` | what was tested, on which device, and the results |
| `docs/custom-targets.md` | building for other APIs, ABIs (ARMv6/musl) and CPUs |
| `MCP.md` | agent guide: endpoint, access model, error codes, all 13 tools, diagnostic recipes |
| `docs/ru/` | Russian copies of the same documents |

## License

Apache-2.0. See `LICENSE`.
