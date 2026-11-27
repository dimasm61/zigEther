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
(JDK 17, SDK, Zig, NDK) instead of letting gradle fail. `--docker` runs the same
command in `eclipse-temurin:17-jdk-jammy` with `$ANDROID_HOME` mounted, so only
Docker and the SDK are needed on the host. Artifacts go to `releases/` in the repo
root with a `.sha256` next to each APK and a generated `releases/index.md`.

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

Set `ANDROID_HOME` or `sdk.dir` in `local.properties`.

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
(r23 for 16–18, r25 for 19–20, r26 for 21+); the script picks the first suitable
one and says so when there is none. For other APIs, ABIs, ARMv6 or musl see
[custom-targets.md](custom-targets.md).

### Vendored engine

The engine is a vendored clone of `devstroop/SoftEtherZig` (commit `cb46381`),
git-ignored. Local changes are one patch, `patches/softetherzig-android.patch`,
applied automatically by `build_native.sh`. After editing `softetherzig/`, regenerate
the patch and verify it applies to a fresh upstream clone:

```bash
git -C softetherzig add -N <new files>
git -C softetherzig diff > patches/softetherzig-android.patch
git apply --check patches/softetherzig-android.patch   # on a clean clone
```

Do not set `ANDROID_API_LEVEL` (a dangling-pointer bug in `build.zig`); always pass
`-Dopt=<mode>` (a uv-installed zig ignores `--release=small`).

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
