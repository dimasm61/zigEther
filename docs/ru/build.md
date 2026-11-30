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

### Исходники и бинарники движка

Движок (SoftEtherZig) живёт в отдельном вендоренном форке:
[dimasm61/SoftEtherZig](https://github.com/dimasm61/SoftEtherZig) — публичная
копия `devstroop/SoftEtherZig` (коммит `cb46381`) с андроид-патчами zigEther
(GitHub-зеркало апстрима удалено; оригинал на Codeberg жив). Релизы того репо
несут собранные `libsoftether.so` по ABI/API, `softether.h` и `SHA256SUMS`,
с provenance-подписями.

`zigEther/scripts/fetch_engine_libs.sh` скачивает релиз, запиненный в
`ENGINE_VERSION`, проверяет чексуммы и раскладывает `.so` по `jniLibs/`;
`scripts/build_sejni.sh` собирает `libsejni.so` против них (clang из NDK,
нужен `include/softether.h` — скрипт берёт скачанную копию, если дерева
исходников нет). Релизная сборка в CI делает ровно это
(`.github/workflows/release.yml`).

Для правок **исходников** движка нужно полное рабочее дерево (~46 МБ:
`src/`, `deps/`, `include/`) в `softetherzig/` (git-ignored, кроме
`build.zig`). Локальные правки — один патч `patches/softetherzig-android.patch`,
перегенерируется против базы апстрима и применяется автоматически в
`build_native.sh`. После правок `softetherzig/` перегенерировать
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
