# Build

## One command (what most people want)

```bash
./make.sh list                     # variants and the devices each one covers
./make.sh modern-universal         # -> releases/zigEther-<version>-modern-universal.apk
./make.sh legacy-armv7 --release   # signed APK for Android 4.2-4.4
./make.sh all --release            # every variant + .sha256 + releases/index.md
```

| variant | product | ABI | API | covers |
|---|---|---|---|---|
| `modern-armv7` | modern | `armeabi-v7a` | 21 | Android 5.0+ 32-bit: TVs (Bravia 2015), TV sticks/boxes with a 32-bit system (Mi Box, Fire TV Stick), budget tablets, phones up to ~2017 |
| `modern-arm64` | modern | `arm64-v8a` | 21 | Android 5.0+ 64-bit: phones/tablets since 2016, TV boxes since 2018, new e-readers (Onyx) |
| `modern-x86_64` | modern | `x86_64` | 21 | emulator, Android-x86 mini-PCs, Chromebooks (ARC), Intel Atom tablets 2014-2016 |
| `modern-universal` | modern | `armeabi-v7a` + `arm64-v8a` | 21 | **= `modern-armv7` + `modern-arm64` in one file** — the one to hand to someone who does not want to pick an ABI |
| `legacy-armv7` | legacy | `armeabi-v7a` | 17 | Android 4.2-4.4: BOYUE T80S, Lenovo A7600-H, Asus TF300T/TG, old TV boxes |

The script checks the environment first and prints one line per missing piece
(JDK 17, SDK, Zig, NDK) instead of letting gradle fail. Artifacts go to `releases/` in
the repo root with a `.sha256` next to each APK and a generated `releases/index.md`.

### `--docker`

`./make.sh <variant> --docker` runs the same build in a container, so the host needs
**only Docker and an Android SDK** (with the NDK under `$ANDROID_HOME/ndk`):

- the image is `docker/build.Dockerfile` — JDK 17 + Zig 0.15.2 + Gradle 8.14.3, nothing
  else; it is built once on the first `--docker` run (~1 min, needs network) and then
  reused (`ZIGETHER_BUILD_IMAGE` overrides the tag);
- the SDK is **not** in the image (3–5 GB, licences belong to the host): it is mounted
  at `/a`, the NDK is found through `/a/ndk/*`;
- the Gradle cache is a named volume (`zigether-gradle-8.14.3`), so dependencies are
  downloaded once and survive between runs;
- with a remote or nested Docker daemon the client and the daemon see different paths:
  set `DOCKER_MOUNT_ROOT` to the repository path *as the daemon sees it*.

On Windows `--docker` means Docker Desktop, i.e. a WSL2 container — the same Linux
environment the native build needs anyway.

If the checkout lost the executable bit (a ZIP download, or a share that does not
store modes), run `bash make.sh …` — the script itself does not care.

File naming: `zigEther-<version>-<variant>.apk`, where `<version>` is the git tag
on HEAD if there is one, otherwise `v<versionName>-<short sha>[-dirty]`. To cut a
release: `git tag -a v0.2 -m "0.2"` and run `./make.sh all --release`.

## Toolchain

| Component | Version |
|---|---|
| JDK | 17 |
| Android SDK | platform-tools, platform 35, build-tools 35.0.0, NDK **23.2.8568313** (covers API 16-32; r26 cannot build the API-17 library) |
| Gradle | 8.14.3, AGP 8.7.3 |
| Zig | 0.15.2 |

Set `ANDROID_HOME` or `sdk.dir` in `local.properties`. Gradle comes from the repo's
wrapper (`./gradlew`, 8.14.3) — a 9.x `gradle` from `PATH` is refused by `make.sh`.

## Native libraries

`scripts/build_native.sh` builds both libraries into the flavor's own folder,
`app/src/<flavor>/jniLibs/<abi>/`:

1. `libsoftether.so` — the SoftEtherZig engine (Zig, `ReleaseSmall`).
2. `libsejni.so` — the JNI bridge (NDK clang).

Both are built against the sysroot of the requested API and audited: every
GLOBAL undefined symbol must exist in that API's stub libraries, otherwise the
build fails.

```bash
# [mode] [abi] [api] [flavor]  — the level goes to zig, to the clang wrapper and to the audit
./scripts/build_native.sh ReleaseSmall armv7 17 legacy   # app/src/legacy/jniLibs/armeabi-v7a
./scripts/build_native.sh ReleaseSmall armv7 21 modern   # app/src/modern/jniLibs/armeabi-v7a
./scripts/build_native.sh ReleaseSmall arm64 21 modern   # app/src/modern/jniLibs/arm64-v8a
```

`ANDROID_NDK_HOME` may point at any NDK whose sysroot carries the requested level
(r23 covers 16–32, r25 covers 19+, r26 covers 21+); otherwise the first suitable one
under `$ANDROID_HOME/ndk` is used, the same path `make.sh` checks in preflight. For
other APIs, ABIs, ARMv6 or musl see [custom-targets.md](custom-targets.md).

### Engine sources and binaries

The engine (SoftEtherZig) lives in a standalone vendored fork:
[dimasm61/SoftEtherZig](https://github.com/dimasm61/SoftEtherZig) — a public
copy of `devstroop/SoftEtherZig` at commit `cb46381` with zigEther's Android
patches applied (upstream's GitHub mirror was removed; Codeberg still hosts
the original). Releases of that repo carry the built `libsoftether.so` per
ABI/API plus `softether.h` and `SHA256SUMS`, with build-provenance
attestations.

`zigEther/scripts/fetch_engine_libs.sh` downloads the release pinned in
`ENGINE_VERSION`, verifies the checksums and places the `.so` files into the
flavor `jniLibs/` trees; `scripts/build_sejni.sh` builds `libsejni.so`
against them (NDK clang, needs `include/softether.h` — the script falls back
to the fetched copy when the source tree is absent). Release builds in CI do
exactly this (`.github/workflows/release.yml`).

For engine **source** work, a full working tree (~46 MB: `src/`, `deps/`,
`include/`) is still the way to go — keep it at `softetherzig/` (git-ignored
except `build.zig`). Local changes live in one patch,
`patches/softetherzig-android.patch`, regenerated against the upstream base
and applied automatically by `build_native.sh` (it warns and continues when
the tree is already patched). After editing `softetherzig/`, regenerate the
patch and verify it applies to a fresh upstream copy:

```bash
git -C softetherzig add -N <new files>
git -C softetherzig diff > patches/softetherzig-android.patch
git apply --check patches/softetherzig-android.patch   # on a clean clone
```

Do not set `ANDROID_API_LEVEL` (a dangling-pointer bug in `build.zig`); always pass
`-Dopt=<mode>` (a uv-installed zig ignores `--release=small`).

## Windows

Building the Android libraries and building an APK are two different jobs, and only
the second one works on Windows:

| job | Windows |
|---|---|
| `scripts/build_native.sh` (`libsoftether.so`, `libsejni.so`) | **no** — Zig and the NDK's clang are driven through a Linux/macOS shell; use WSL2, a Linux machine, or `--docker` |
| `./make.sh <variant> --skip-native` (assemble + sign) | **yes**, Gradle and JDK 17 are fine natively |

Typical split: build the libraries once in WSL2 (`./make.sh all`), then package on
Windows whenever you want. `./make.sh` refuses the native step on a Windows host with
that explanation instead of failing halfway.

Windows specifics that cost time:

- `ANDROID_HOME` must be in `C:/...` form, or better `sdk.dir=C:/Users/<you>/android-sdk`
  in `local.properties`; the MSYS form `/c/Users/...` makes Gradle report
  "SDK location not found" while preflight is happy.
- The Windows SDK ships `sdkmanager.bat`, not `sdkmanager`.
- Line endings: `.gitattributes` forces LF for `*.sh`/`gradlew`, so a normal clone is
  fine; a ZIP download that arrived with CRLF cannot even start `./make.sh` (bash then
  dies on `#!/usr/bin/env bash\r`) — run `dos2unix` or use `bash make.sh`.
- `ziglang.org` can crawl; the same official binaries are on PyPI (`pip install ziglang`).
- Keep the checkout on a local disk: `.zig-cache` renames fail on OneDrive and network
  shares.

## APK

```bash
gradle assembleDebug                              # armeabi-v7a debug (~2.4 MB)
gradle assembleDebug -Pabis=arm64-v8a             # 64-bit debug
gradle assembleDebug -Pabis=armeabi-v7a,arm64-v8a # universal
./scripts/make_keystore.sh                        # once: self-signed release key
gradle assembleRelease                            # release (~2.3 MB)
```

`abiFilters` defaults to `armeabi-v7a` (smallest APK — the primary constraint for
the TV). The version line in the header shows the real ABI via `Process.is64Bit()`.

## Constraints

- `minSdk 21`, `targetSdk 34` (Play requirement for Android TV), `compileSdk 35`.
- No AndroidX / Compose / Kotlin (`android.useAndroidX=false`).
