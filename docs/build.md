# Build

## Toolchain

| Component | Version |
|---|---|
| JDK | 17 |
| Android SDK | platform-tools 37, platforms 21/22/23/35, build-tools 33.0.2 + 35.0.0, NDK 26.1.10909125 |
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
