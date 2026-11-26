# Сборка

## Тулчейн

| Компонент | Версия |
|---|---|
| JDK | 17 |
| Android SDK | platform-tools 37, platforms 21/22/23/35, build-tools 33.0.2 + 35.0.0, NDK 26.1.10909125 |
| Gradle | 8.14.3, AGP 8.7.3 |
| Zig | 0.15.2 |

Указать `ANDROID_HOME` или `sdk.dir` в `local.properties`.

## Нативные библиотеки

`scripts/build_native.sh` собирает обе библиотеки в `app/src/main/jniLibs/<abi>/`:

1. `libsoftether.so` — движок SoftEtherZig (Zig, `ReleaseSmall`, API 21).
2. `libsejni.so` — JNI-мост (NDK clang, API 21).

```bash
./scripts/build_native.sh                      # armeabi-v7a (ТВ, Neffos, DEXP, A40)
./scripts/build_native.sh ReleaseSmall arm64   # arm64-v8a (современные телефоны)
```

### Вендоренный движок

Движок — вендоренный клон `devstroop/SoftEtherZig` (коммит `cb46381`), git-ignored.
Локальные правки — один патч `patches/softetherzig-android.patch`, применяется
автоматически в `build_native.sh`. После правок `softetherzig/` перегенерировать
патч и проверить на чистом клоне:

```bash
git -C softetherzig add -N <новые файлы>
git -C softetherzig diff > patches/softetherzig-android.patch
git apply --check patches/softetherzig-android.patch   # на чистом клоне
```

`ANDROID_API_LEVEL` не выставлять (баг dangling pointer в `build.zig`); всегда
`-Dopt=<mode>` (uv-zig игнорирует `--release=small`).

## APK

```bash
gradle assembleDebug                              # armeabi-v7a debug (~2.4 МБ)
gradle assembleDebug -Pabis=arm64-v8a             # 64-битная debug
gradle assembleDebug -Pabis=armeabi-v7a,arm64-v8a # универсальная
./scripts/make_keystore.sh                        # один раз: self-signed release key
gradle assembleRelease                            # release (~2.3 МБ)
```

`abiFilters` по умолчанию `armeabi-v7a` (минимальный размер — критерий для ТВ).
Строка версии в шапке показывает реальную ABI через `Process.is64Bit()`.

## Ограничения

- `minSdk 21`, `targetSdk 34` (требование Play для Android TV), `compileSdk 35`.
- Без AndroidX / Compose / Kotlin (`android.useAndroidX=false`).
