# Custom targets: other APIs, ABIs and CPUs

By default the tree builds two products and nothing else:

| product | `minSdk` / `targetSdk` | native libs |
|---|---|---|
| `modern` | 21 / 35 | `armeabi-v7a` (API 21) + `arm64-v8a` (API 21) |
| `legacy` | 17 / 34 | `armeabi-v7a` (API 17) |

The five ready-made builds (two ARM variants, x86_64, a universal one and the legacy
product) are produced by `./make.sh` — see `docs/build.md`. This document is for
everything outside that matrix: a different API level, an
`armeabi` (ARMv6) device, a musl target, a non-default CPU. It is written for
whoever builds this project on their own hardware — no private material is
needed to follow it.

Two rules up front:

1. **The floor is API 14** — `android.net.VpnService` appears there, and a VPN
   client built on it cannot start below that on any ROM.
2. **`minSdk` is not a build flag you turn down and hope for the best.** The APK
   still has to load its native libraries on the old ROM, and a single missing
   symbol ends that with `dlopen failed: cannot locate symbol "…"` — a device
   that looks broken rather than a build you can fix. Sections 4–6 are about
   closing that gap before you install anything.

## 1. Start from the device, not from the SDK

```bash
adb shell getprop ro.build.version.sdk      # 17, 19, 21, ...  -> the API level
adb shell getprop ro.product.cpu.abilist    # armeabi-v7a,arm64-v8a -> the ABI
adb shell getprop ro.product.cpu.abi        # the one the system prefers
adb shell getprop ro.build.characteristics  # tablet / tv / default
adb shell cat /proc/cpuinfo | grep -i features   # vfp, neon, ...
adb shell uname -r                          # the kernel: syscalls (section 5)
```

`ro.product.cpu.abilist` may list `armeabi-v7a` even on an ARMv6 board with a
patched ROM; `Features` in `/proc/cpuinfo` (or the absence of `neon`) is the
part that decides whether a v7-A build will run at all.

## 2. The NDK ladder

An NDK can only produce libraries for the API levels whose sysroot it ships.

| NDK | oldest API | note |
|---|---|---|
| r26, r27 | 21 | Android 5.0; no `usr/lib/<triple>/19` directory, no `…19-clang` wrapper |
| r25 | 19 | last one with KitKat |
| r23 | 16 | last one with Jelly Bean |
| r17 | 14 | last one with `armeabi` (ARMv5/ARMv6) and MIPS; r18 dropped them |

Old NDKs are still downloadable from the "NDK archives" section of the Android
developer site. Point `ANDROID_NDK_HOME` at the one you need.

`scripts/build_native.sh` does not hardcode a path: it walks `ANDROID_NDK_HOME`,
then `/opt/android-sdk/ndk/*`, then `/opt/data/android/ndk-*`, and picks the
first NDK whose sysroot contains `usr/lib/<triple>/<api>`. If none does, it says
so instead of building something that cannot run:

```
no NDK with API 17 for arm-linux-androideabi found.
  set ANDROID_NDK_HOME, or install an NDK whose sysroot has usr/lib/arm-linux-androideabi/17
  (r23 for 16-18, r25 for 19-20, r26 for 21+): https://developer.android.com/ndk/downloads
```

## 3. Choosing the zig target

```bash
scripts/build_native.sh [mode] [abi] [api] [flavor]
#   ReleaseSmall armv7 17 legacy     -> app/src/legacy/jniLibs/armeabi-v7a  (API 17)
#   ReleaseSmall armv7 21 modern     -> app/src/modern/jniLibs/armeabi-v7a  (API 21)
#   ReleaseSmall arm64 21 modern     -> app/src/modern/jniLibs/arm64-v8a    (API 21)
```

`armv7` maps to zig target `arm-linux-androideabi.<api>`, `arm64` to
`aarch64-linux-android.<api>`; the same level goes to `ANDROID_API_LEVEL`, to
`-Dtarget=<triple>.<api>` and to the clang wrapper name
(`armv7a-linux-androideabi<api>-clang`), so `__ANDROID_API__` inside the C code
and the link sysroot agree.

`arm64-v8a` does not exist below API 21 — the script refuses that combination
instead of producing a library no loader will accept.

### ARMv6 / non-NEON devices

`armeabi` is ARMv5/ARMv6 and was removed from the NDK in r18. Two ways out:

| path | how | trade-off |
|---|---|---|
| A. bionic + old NDK | NDK ≤ r16, `abi=armeabi`, API from the device | needs an ancient toolchain; the NDK no longer fixes its bugs; `liblog`/`libc` stay dynamic bionic imports (fine — the ROM has them) |
| B. musl, no NDK | zig target `arm-linux-musleabi` with `-Dcpu=<core>`, libc linked in statically | no NDK needed at all, but `liblog` does not exist and the Android branch of `build.zig` (`android_shim*.c`, `-llog`) is skipped, so the log callback and the JNI bridge have to come from you |

Path B is an outline: this project has built neither and has no ARMv6 device on
the bench. What B changes concretely:

* `native/android_shim*.c` are wrapped in `#if defined(__ANDROID__)`, so a musl
  target compiles them to nothing — correct, since musl provides those symbols
  itself (`open64`, `sendmmsg`, …).
* `build.zig` links `-llog` only in its Android branch. A musl build has no
  `__android_log_print`; route the engine log callback into your own transport
  (stderr, a file, your JNI layer).
* `native/sejni.c` includes `<jni.h>` and talks to `liblog`; it is built by the
  NDK clang against bionic. A musl `libsoftether.so` cannot be paired with that
  bridge — build the bridge with the same libc, or drop it and call the engine's
  C API from your own JNI code.
* `VpnService.protect(fd)` must still be reached through JNI: the engine calls
  the `protect` hook you install (`SeNative` does it in the Java case).

### CPU

`CPU=<model>` is passed through as zig's `-Dcpu=…`:

```bash
CPU=baseline scripts/build_native.sh ReleaseSmall armv7 17 legacy
```

Use it for a core without NEON (for example `arm1176jzf_s` on ARMv6K, `baseline`
when you only need "no instructions the old core lacks"). Verify the artifact
instead of trusting the flag:

```bash
llvm-readelf -A app/src/legacy/jniLibs/armeabi-v7a/libsoftether.so | grep -i cpu
#   Tag_CPU_arch: v7-A     -> the build still assumes ARMv7
```

## 4. The symbol audit (the check that decides whether it loads)

A shared library links happily with undefined symbols — that is exactly how a
"successful" build ships an APK that aborts at `dlopen` on the old device.

```bash
llvm-readelf --dyn-syms -W libsoftether.so \
  | awk '$5=="GLOBAL" && $7=="UND" {s=$8; sub(/@.*/,"",s); print s}' | sort -u
```

* **GLOBAL UND = fatal** (the loader aborts). **WEAK UND = fine** (unresolved
  weak symbols are allowed). Filter by bind type or you will chase ghosts.
* Compare against the stub libs of *the exact API you target*
  (`$NDK/toolchains/llvm/prebuilt/<host>/sysroot/usr/lib/<triple>/<api>/libc.so`
  and friends). `scripts/build_native.sh` does this automatically and fails the
  build on an uncovered symbol; nothing is written to `jniLibs` behind your back.
* Ground truth is the **device's own libc**, not the stubs:

  ```bash
  adb pull /system/lib/libc.so /tmp/libc_dev.so
  llvm-nm -D --defined-only /tmp/libc_dev.so | awk '{n=$NF; sub(/@.*/,"",n); print n}' | sort -u
  ```

  Stubs are a conservative proxy. On a real 4.4.2 unit we saw `wait4` present
  and `arc4random_buf` present (although the 4.4 header does not declare it),
  while `open64`/`mmap64`/`sendfile64`/`__cmsg_nxthdr` were **absent** — they are
  header inlines below API 21, not symbols.
* For a doubtful name, read the platform's own lists (`platform/bionic/docs/status.md`)
  and then the header at the target tag
  (`…/libc/include/stdlib.h?format=TEXT` on `android-4.4.4_r1`, base64-decoded).
  Do **not** use `libc.map.txt` `introduced=` for pre-API-23 symbols: the base
  `LIBC` block is unversioned and will happily list a symbol that appeared much
  later.
* A name that is a header inline cannot be defined in a translation unit that
  includes that header (the NDK marks it `__INTRODUCED_IN(21)`). Put the shim in
  its own file and give it the public asm name:

  ```c
  int shim_open64(const char *p, int flags, ...) __asm__("open64");
  __attribute__((weak)) int shim_open64(const char *p, int flags, ...) { /* → open() */ }
  ```

  and call the un-renamed base symbol from inside through its own asm label,
  otherwise `__RENAME(mmap64)` turns your call back into the shim you are
  writing. `native/android_shim_legacy.c` is a working example.

## 5. Kernel minimums

bionic's headers are one limit, the kernel is another:

| symbol | kernel | what to do below it |
|---|---|---|
| `recvmmsg` | 2.6.33 | shim over `recvmsg` loop, fall back on `ENOSYS` |
| `sendmmsg` | 3.0 | shim over `sendmsg` loop, fall back on `ENOSYS` |

Both are syscalls, so a shim can reach them even on a libc that does not export
them; keep the fallback for kernels that do not have the syscall at all
(`errno == ENOSYS`).

ICMP is a third question: an app-level ping needs a ping socket, which the ROM
grants only if `net.ipv4.ping_group_range` covers the app's uid. On some 4.2
builds every echo is denied while shell `ping` and any TCP connect work — that
is a platform fact, not a network fault. The client reports it
(`icmp_denied`, `inconclusive`) instead of pretending "100% loss"; use
`zigether_tcp_probe` / `zigether_http` there.

## 6. Java and UI minimums

Everything below is a hard `NoSuchMethodError`/`NoClassDefFoundError`/inflate
failure if reached unguarded on an older API:

| feature | API |
|---|---|
| `Theme.Material*` | 21 — put `Theme.Holo` in `values/` and Material in `values-v21/` |
| vector drawables (also notification icons) | 21 — PNGs in `drawable-*dpi`, vectors only in `drawable-v21/` |
| `android:buttonTint` | 21 — draw radio/checkbox state lists yourself |
| `VpnService.Builder.setMtu()` | 21 — keep the tun at 1500 below it |
| `addAllowedApplication`/`addDisallowedApplication` (per-app VPN) | 21 (`addRoute`/`addAddress`/`addDnsServer` are 14) |
| `android.net.Network`, `NetworkCapabilities`, `getAllNetworks` | 21 — type such fields as `Object` |
| `getActiveNetwork` | 23 |
| `requestPermissions` | 23 |
| `java.util.Objects`, `java.nio.charset.StandardCharsets` | 19 |
| `Configuration.setLocale` | 17 |
| APK signature scheme v1 (JAR) | required to *install* below 24 — check `apksigner verify --print-certs` |

## 7. Verification checklist

1. UND audit passed for **both** libraries against the API you target
   (`build_native.sh` prints one line per library).
2. `adb install -r` prints `Success`; `dumpsys package <pkg> | grep primaryCpuAbi`
   shows the ABI you expect.
3. The app starts and the native version string appears (`libsoftether <ver>` in
   the footer / `SeNative.version()`); `logcat | grep -i "cannot locate symbol"`
   is empty.
4. `protect(fd) -> true` in the log (otherwise the tunnel's own TLS sockets are
   routed into the tun and nothing connects).
5. Connect: `CONNECTING → CONNECTED`, a virtual IP from DHCP or the static one.
6. Routes: `ip route`/`/proc/net/route` shows the prefix you asked for, not
   `0.0.0.0/1` (some 4.4 ROMs force a full tunnel — the app detects it and locks
   the split switch).
7. A TCP probe through the tunnel (`zigether_tcp_probe`, or `nc` inside the
   subnet) and one HTTP fetch.

## 8. Worked example: an ARMv6 reader over musl (paper run)

Not executed by this project — the shape of the attempt, with the parts that
will bite:

```bash
# 1. target: ARMv6K core, musl, API level only matters for bionic headers (none here)
cd softetherzig
ANDROID_API_LEVEL=17 zig build shared-lib \
    -Dtarget=arm-linux-musleabi -Dcpu=arm1176jzf_s -Dopt=ReleaseSmall

# 2. what came out
llvm-readelf -d zig-out/lib/libsoftether.so | grep NEEDED
#   expect: no libc.so / liblog.so  (musl is inside), maybe libdl.so
llvm-readelf -A zig-out/lib/libsoftether.so | grep -i cpu      # Tag_CPU_arch: v6
llvm-readelf --dyn-syms -W zig-out/lib/libsoftether.so | awk '$5=="GLOBAL" && $7=="UND"'
#   expect: empty, or only symbols your own bridge will provide

# 3. bridge: your JNI layer, built with the same libc, exposing
#    softether_create/…, protect(fd) from VpnService, and a log sink.
```

Pitfalls in order of likelihood: the engine's log callback ends up in
`__android_log_print` (absent) → build the log sink first; `protect()` is missing
→ no traffic, and the log looks "connected"; the ARMv6 core lacks NEON while the
OpenSSL build assumed it → set `-Dcpu` for the C dependencies too; and the
loader still needs `minSdk` ≥ 14 in the manifest for `VpnService` to exist.

If you get such a build running, the honest check is section 7 — not "it
installed".
