# zigEther

A SoftEther VPN client for Android — TV, tablet and phone. Built for old hardware:
it runs on a 2015 Sony Bravia with a remote and 1 GB of RAM, and also on modern
64-bit phones.

The tunnel engine is [SoftEtherZig](https://github.com/devstroop/SoftEtherZig)
(Apache-2.0, written in Zig), wrapped in a thin Java `VpnService`.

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

- Profile: server / port / hub / user, virtual address (**DHCP or static** IP).
- Tunnel: TCP connection count, MTU, DNS, half-duplex, compression, UDP acceleration,
  reconnect, autoconnect on boot.
- Routing: **split tunnel** (VPN subnet only, default) or full tunnel (`0.0.0.0/0`).
- Authentication: anonymous, standard password, and **client certificate** (PEM).
- **QR onboarding** — set the client up from a phone: the device runs a tiny
  token-protected HTTP server, the phone opens the settings page in a browser.
- **Diagnostics** — in-tunnel ICMP ping and a two-way link test with CRC check.
- **MCP endpoint for agents** — an LLM agent on the same LAN can read state, edit
  the profile, connect and run diagnostics over JSON-RPC; off by default, opened
  for 5 or 10 minutes from the `MCP` button. See `MCP.md`.
- **14 languages**, RTL (Persian), units and technical messages kept in Latin.
- TV-first UI: D-pad focus, on-screen QWERTY and numeric pads, launcher banner,
  no system IME.

## Build

```bash
./scripts/build_native.sh     # libsoftether.so (zig) + libsejni.so (NDK clang)
gradle assembleDebug          # armeabi-v7a debug APK
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Requirements: Zig 0.15+, Android NDK 26+, JDK 17, Gradle 8.x. Set
`sdk.dir=/path/to/android-sdk` in `local.properties`. The vendored SoftEtherZig
engine is fetched separately (see `docs/build.md`); local engine changes live in
`patches/softetherzig-android.patch`.

## Documentation

| File | Contents |
|---|---|
| `docs/build.md` | full build instructions (native libs, ABIs, release signing) |
| `docs/architecture.md` | engine / platform-host / UI split |
| `docs/testing.md` | what was tested, on which device, and the results |
| `docs/custom-targets.md` | building for other APIs, ABIs (ARMv6/musl) and CPUs |
| `MCP.md` | agent guide: endpoint, access model, error codes, all 12 tools, diagnostic recipes |
| `docs/ru/` | Russian copies of the same documents |

## License

Apache-2.0. See `LICENSE`.
