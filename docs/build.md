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

`scripts/build_native.sh` builds both libraries and drops them into
`app/src/main/jniLibs/<abi>/`:

1. `libsoftether.so` — the SoftEtherZig engine (Zig, `ReleaseSmall`, API 21).
2. `libsejni.so` — the JNI bridge (NDK clang, API 21).

```bash
./scripts/build_native.sh                      # armeabi-v7a (TV, Neffos, DEXP, A40)
./scripts/build_native.sh ReleaseSmall arm64   # arm64-v8a (modern 64-bit phones)
```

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
