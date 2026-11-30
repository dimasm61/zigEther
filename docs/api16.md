# api16 tree — zigEther for Android 4.x (minSdk 17)

`api16/` is a standalone tree built from the main project without touching it:
`minSdk 17`, NDK r23, its own native shims and Java adjustments. The main tree
keeps building as before (`minSdk 21`, NDK r26+).

## Building

The NDK used **must have a sysroot for API 17** — r23/r24 do, r25+ dropped
sysroots below API 19. The API level flows into zig
(`-Dtarget=arm-linux-androideabi.17`), into the clang wrapper
(`armv7a-linux-androideabi17-clang`) and into `__ANDROID_API__`, so zig-std,
C sources and linking all agree:

```bash
export ANDROID_NDK_HOME=/path/to/android-ndk-r23   # sysroot with API 16..32
export ZIG=/path/to/zig-0.15.2
bash scripts/build_native.sh ReleaseSmall armv7 17   # both .so + UND audit
gradle assembleDebug
```

`build_native.sh` picks the NDK by the presence of
`sysroot/usr/lib/<triple>/<api>` and fails when none matches.

## Native shims (`native/android_shim.c`, `android_shim_legacy.c`)

| Symbol | Introduced in bionic | Implementation |
|---|---|---|
| `arc4random_buf` | 21 | loop over `arc4random()` |
| `sendmmsg` / `recvmmsg` | 21 | `syscall(__NR_sendmmsg/__NR_recvmmsg)`, fallback to `sendmsg`/`recvmsg` on `ENOSYS` |
| `open64`, `mmap64`, `sendfile64`, `__cmsg_nxthdr` | 21 | on LP32 `off_t` is 32-bit, so 4.x headers provide inline wrappers calling `open`/`mmap`/`sendfile` |
| `wait4` | 18 (per stub libs) | `syscall(__NR_wait4)` |
| `getentropy` | 28 | `/dev/urandom` |
| `preadv64` / `pwritev64` | 24 | loop over `pread64`/`pwrite64` |

The symbols that 4.x NDK headers declare with `__INTRODUCED_IN(21)` live in a
separate `android_shim_legacy.c`, where each function gets its public assembler
name via `__asm__("open64")` to avoid clashing with the declaration.

## Symbol audit

Built into the build: after linking, every GLOBAL UND symbol of each `.so` is
checked against the dynsym stub libraries of the chosen API (`libc/liblog/
libdl/libm`, plus `libsoftether.so` for `libsejni`). An uncovered symbol fails
the build with the full list. Both `.so` currently pass the audit against
API 17.

## Java/resource deltas vs the main tree

- `app/build.gradle`: `minSdk 17`.
- `values/styles.xml` — light `Theme.Holo.Light.NoActionBar`/`Dialog` (the dark
  Material theme stays in `values-v21/styles.xml`).
- `qr/*`: `Objects.requireNonNull` → own `Req.nn`, `StandardCharsets` →
  `Charset.forName("UTF-8")` — without this the QR screen crashed on 4.2/4.4.
- `SeVpnService`: `Builder.setMtu()` (API 21) guarded; `Network` field stored
  as `Object` (`android.net.Network` is API 21).
- `MainActivity`: `Process.is64Bit()` (23) guarded; PEM file picking below
  API 19 goes through `ACTION_GET_CONTENT` (otherwise
  `ActivityNotFoundException`).
- `McpServer`: net diagnostics (`Network`, `NetworkCapabilities`,
  `LinkProperties`) run only on API 21/23.

## What is cut down on 4.x

- Profile MTU is ignored below API 21 (`VpnService.Builder.setMtu` does not
  exist); tun gets the default 1500.
- `zigether_interfaces` does not report `default_network`/`physical_network`
  below API 21.
- NumPad (uses `layout_columnWeight`, API 21) is TV-only; weights are ignored
  on 4.x.
- RTL mirroring (17+) is absent on Android 4.0–4.1 — irrelevant at floor 17.

## Theming: light on 4.x, dark on 21+

Split by API level, not by device: `values/` (API 17–20) is light with clean
black-on-white text (e-ink panels cannot render grey steps well),
`values-v21/` keeps the dark Material palette. All 149 `#RRGGBB` literals in
layouts were moved to `@color/...` resources so one layout serves both themes.

The header button (next to QR / MCP / Log) toggles light/dark, persisted in
`shared_prefs/ui.xml`. With no explicit choice, auto-detection applies:
**e-ink → light, everything else → dark**. Palette selection uses the `night`
qualifier; `ThemePref.wrap(...)` sets the `UI_MODE_NIGHT` configuration bit —
an approach that works from API 17 without AppCompat.

E-ink detection (`ThemePref.detectEInk`), in order: vendor names in
`Build.MANUFACTURER/BRAND/MODEL/DEVICE/PRODUCT` (boeye, boyue, onyx, boox,
kobo, remarkable, supernote, pocketbook, meebook, likebook, tolino,
reinkstone); firmware properties via reflection (`ro.boeye.*`, `ro.onyx.*`,
`ro.eink.mode`, `persist.sys.eink`, `ro.epd.version`, `ro.rockchip.epd`);
`ro.build.characteristics` containing `eink`/`epd`; vendor packages
(`com.boyue.boyuelauncher`, `com.onyx*`, `com.kobo*`); weak signal — panel
refresh rate below 25 Hz. Note: some e-ink firmwares expose **no** `epd`/`eink`
system services or `/sys/class/...epd*` nodes at all — do not rely on them.

Header icons (moon/sun/gear) are drawn as PNGs (`ic_sun`, `ic_moon`,
`ic_settings`): that firmware's font lacks U+263E/U+2699, so text glyphs used
to render as empty buttons.

## Device quirks worth knowing

- Radio buttons: `android:buttonTint` appeared in API 21; on 4.x the default
  radio draws an invisible-on-white ring. Own `drawable/sel_radio.xml` /
  `sel_check.xml` (ring / filled square) work from API 17 and look identical
  on any ROM.
- A ROM may **deny raw ICMP sockets to apps** (one 4.2.2 e-reader does, while
  shell `ping` works). `Diag.icmpAllowed()` probes loopback once; when denied,
  the Ping button is dimmed with a warning and MCP answers
  `icmp_denied: true` — no fake "100 % loss". `zigether_http` (a curl-analogue
  tool: `url`, `method`, `timeout_ms`, `max_bytes`) is the honest alternative
  for path checks where ping is unavailable.
- Some 4.4.2 firmware builds install catch-all `0.0.0.0/1` + `128.0.0.0/1`
  routes into tun0 even with split tunneling enabled, killing device internet
  while LAN and tunnel stay alive. Newer Android is unaffected.
- The diagnostics port can collide with other apps'
  `BindException EADDRINUSE` — surfaced in the log only.
- Release APKs signed with a different key fail to update over an existing
  install (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`) — keep one release keystore
  forever (see `scripts/make_keystore.sh`).
