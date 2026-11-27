# Сборка под нестандартный таргет: другие API, ABI и CPU

По умолчанию дерево собирает ровно два продукта: `modern` (minSdk 21, `armeabi-v7a`
+ `arm64-v8a`, обе под API 21) и `legacy` (minSdk 17, `armeabi-v7a` под API 17).
Этот документ — для всего остального: другого уровня API, `armeabi` (ARMv6), musl,
нестандартного CPU. Он написан так, чтобы собрать проект можно было без доступа к
приватному репо.

Английская копия публикуется в showcase: `zigEther/docs/custom-targets.md`.

Два правила сразу:

1. **Пол — API 14**: `android.net.VpnService` появился там, ниже него VPN-клиент на
   `VpnService` не стартует ни на какой прошивке.
2. **`minSdk` — не флаг сборки.** APK ещё должен загрузить свои `.so` на старой
   прошивке, и одного отсутствующего символа хватает, чтобы это закончилось
   `dlopen failed: cannot locate symbol "…"` — снаружи это выглядит как сломанное
   устройство, а не как сборка, которую можно починить. Разделы 4–6 — про то, как
   закрыть этот разрыв до установки.

## 1. Начинать с устройства, а не с SDK

```bash
adb shell getprop ro.build.version.sdk      # 17, 19, 21 ... — уровень API
adb shell getprop ro.product.cpu.abilist    # armeabi-v7a,arm64-v8a — какие ABI
adb shell getprop ro.product.cpu.abi        # какую система предпочитает
adb shell cat /proc/cpuinfo | grep -i features   # vfp, neon ...
adb shell uname -r                          # ядро: от него зависят syscall'ы
```

`abilist` может перечислять `armeabi-v7a` и на ARMv6-плате с патченной прошивкой —
решает наличие `neon` в `Features`, а не строка списка ABI.

## 2. Лестница NDK

| NDK | минимальный API | примечание |
|---|---|---|
| r26, r27 | 21 | нет `usr/lib/<triple>/19` и обёртки `…19-clang` |
| r25 | 19 | последний с KitKat |
| r23 | 16 | последний с Jelly Bean |
| r17 | 14 | последний с `armeabi` (ARMv5/6) |

`scripts/build_native.sh` не прибивает путь: он перебирает `ANDROID_NDK_HOME`,
`/opt/android-sdk/ndk/*`, `/opt/data/android/ndk-*` и берёт первый NDK, у которого в
sysroot есть `usr/lib/<triple>/<api>`. Если такого нет — говорит об этом, а не
собирает библиотеку, которую никто не загрузит.

## 3. Выбор таргета zig

```bash
scripts/build_native.sh [mode] [abi] [api] [flavor]
#   ReleaseSmall armv7 17 legacy   -> app/src/legacy/jniLibs/armeabi-v7a  (API 17)
#   ReleaseSmall armv7 21 modern   -> app/src/modern/jniLibs/armeabi-v7a  (API 21)
#   ReleaseSmall arm64 21 modern   -> app/src/modern/jniLibs/arm64-v8a    (API 21)
```

`armv7` → zig-таргет `arm-linux-androideabi.<api>`, `arm64` → `aarch64-linux-android.<api>`.
Тот же уровень уходит в `ANDROID_API_LEVEL`, в `-Dtarget=<triple>.<api>` и в имя
clang-обёртки, поэтому `__ANDROID_API__` в C и sysroot линковки совпадают.
`arm64` ниже 21 не существует — скрипт отказывается, а не собирает мусор.

**ARMv6 / без NEON.** `armeabi` выкинули из NDK в r18. Два пути:

| путь | как | цена |
|---|---|---|
| A. bionic + старый NDK | NDK ≤ r16, `abi=armeabi` | древний тулчейн, который никто больше не правит |
| B. musl без NDK | `-Dtarget=arm-linux-musleabi -Dcpu=arm1176jzf_s` | нет `liblog`, Android-ветка `build.zig` не компилируется, JNI-мост и приёмник логов — ваши |

Путь B в проекте **не проверялся** (ARMv6-устройства на стенде нет). Что он меняет:
`native/android_shim*.c` под `#if defined(__ANDROID__)` → для musl компилируются в
ничто (правильно: musl сам отдаёт эти символы); `-llog` живёт в Android-ветке
`build.zig` → нужен свой приёмник лога; `native/sejni.c` тянет `<jni.h>` и bionic —
мост придётся собрать тем же libc или вызывать C-API движка из своего JNI;
`VpnService.protect(fd)` всё равно должен приходить через JNI-хук.

**CPU:** `CPU=<модель>` уходит в zig как `-Dcpu=…` (например `baseline` или
`arm1176jzf_s`). Проверять артефакт, а не флаг:
`llvm-readelf -A … | grep -i cpu` → `Tag_CPU_arch: v6` (v7-A значит, что ARMv7 всё
ещё предполагается).

## 4. Symbol-аудит — то, что реально решает, загрузится ли библиотека

```bash
llvm-readelf --dyn-syms -W libsoftether.so \
  | awk '$5=="GLOBAL" && $7=="UND" {s=$8; sub(/@.*/,"",s); print s}' | sort -u
```

- **GLOBAL UND = фатально** (загрузчик падает), **WEAK UND — норма**, фильтровать по
  типу привязки.
- Сравнивать со stub-либами **того самого** API. Скрипт делает это сам и роняет
  сборку на непокрытом символе.
- Правда — в libc самого устройства (`adb pull /system/lib/libc.so` +
  `llvm-nm -D --defined-only`), а не в stub'ах: на реальном 4.4.2 `open64`/`mmap64`/
  `sendfile64`/`__cmsg_nxthdr` **отсутствуют** (это header-инлайны ниже 21), хотя
  заголовок их объявляет.
- Сомнительное имя — по `platform/bionic/docs/status.md` и по заголовку конкретного
  тега (`android-4.4.4_r1`, `?format=TEXT` + base64). `libc.map.txt` `introduced=`
  для pre-23 не читать: базовый блок `LIBC` не версионирован.
- Header-инлайн нельзя определить в TU, который включает этот заголовок — шим
  отдельным файлом и с публичным asm-именем (`__asm__("open64")`), а базовый вызов
  внутри — через свой asm-label без `64`. Рабочий пример —
  `native/android_shim_legacy.c`.

## 5. Минимумы ядра

`recvmmsg` — 2.6.33, `sendmmsg` — 3.0. Оба syscall'ы, поэтому шим может дотянуться
до них даже без символа в libc; фолбэк на `sendmsg`/`recvmsg` при `ENOSYS` обязателен.

ICMP — отдельный вопрос: приложению нужен ping-сокет, который прошивка даёт только
если `net.ipv4.ping_group_range` покрывает uid. На части 4.2-сборок запрещён любой
эхо, хотя shell-`ping` и TCP работают — это факт платформы, а не сети. Клиент так и
сообщает (`icmp_denied`, `inconclusive`), вместо «100 % потерь»; проверять путь —
`zigether_tcp_probe` / `zigether_http`.

## 6. Минимумы Java/UI

| возможность | API |
|---|---|
| `Theme.Material*` | 21 — Holo в `values/`, Material в `values-v21/` |
| vector drawable (и иконки уведомлений) | 21 — PNG + вектор только в `drawable-v21/` |
| `android:buttonTint` | 21 — рисовать `sel_radio`/`sel_check` самому |
| `Builder.setMtu()` | 21 (а `addRoute`/`addAddress`/`addDnsServer` — 14) |
| `addAllowedApplication` | 21 |
| `Network`, `NetworkCapabilities`, `getAllNetworks` | 21 — поля типизировать `Object` |
| `getActiveNetwork`, `requestPermissions` | 23 |
| `Objects`, `StandardCharsets` | 19 |
| `Configuration.setLocale` | 17 |
| подпись v1 (JAR) | нужна для установки ниже 24 — `apksigner verify --print-certs` |

## 7. Чек-лист проверки

1. UND-аудит обеих библиотек против выбранного API — зелёный.
2. `adb install` → `Success`; `dumpsys package <pkg> | grep primaryCpuAbi` — ожидаемая ABI.
3. Приложение стартует, в футере `libsoftether <ver>`, в logcat нет
   `cannot locate symbol`.
4. В логе `protect(fd) -> true` (иначе TLS-сокеты клиента уходят в собственный tun и
   «подключено» без трафика).
5. `CONNECTING → CONNECTED`, есть виртуальный адрес (DHCP или статический).
6. `ip route`/`/proc/net/route` — запрошенный префикс, а не `0.0.0.0/1` (часть
   4.4-прошивок форсирует полный туннель — клиент это детектит и блокирует split).
7. TCP-проба через туннель и один HTTP-запрос.

## 8. Сценарий «хочу ARMv6 через musl» (на бумаге)

Проект этого не собирал; ниже — форма попытки и то, что на ней обычно ломается.

```bash
cd softetherzig
ANDROID_API_LEVEL=17 zig build shared-lib \
    -Dtarget=arm-linux-musleabi -Dcpu=arm1176jzf_s -Dopt=ReleaseSmall
llvm-readelf -d zig-out/lib/libsoftether.so | grep NEEDED   # ждём: без libc.so/liblog.so
llvm-readelf -A zig-out/lib/libsoftether.so | grep -i cpu   # Tag_CPU_arch: v6
llvm-readelf --dyn-syms -W zig-out/lib/libsoftether.so | awk '$5=="GLOBAL" && $7=="UND"'
```

Порядок грабель: лог движка упирается в `__android_log_print` (его нет) → сначала
приёмник лога; забыт `protect()` → туннель «подключён», трафика нет; ядро ARMv6 без
NEON, а OpenSSL собран под v7 → `-Dcpu` нужен и для C-зависимостей; `minSdk` в
манифесте ниже 14 → нет `VpnService`.

Честная проверка такого билда — раздел 7, а не «поставилось».
