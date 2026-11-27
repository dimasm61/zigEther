# api16 — zigEther для Android 4.x (minSdk 17)

Отдельное дерево, собранное из `../` без изменения основного проекта: здесь
`minSdk 17`, NDK r23, свои шимы и правки Java. Основное дерево (`../`) не
тронуто и продолжает собираться как раньше (`minSdk 21`, NDK r26, API 21).

Целевое железо:

| Устройство | Android | API | ABI | Ядро |
|---|---|---|---|---|
| Lenovo A7600-H (`HJH0UFTB`) | 4.4.2 | 19 | armeabi-v7a | 3.4.67 |
| BOYUE T80S (`LBPLBU2017110543`), RK3188 | 4.2.2 | 17 | armeabi-v7a | 3.0.36 |

## Сборка

```bash
export ANDROID_NDK_HOME=/opt/data/android/ndk-r23c      # r23: sysroot с API 16..32
export ZIG=/opt/data/android/zigpkg/ziglang/zig         # zig 0.15.2
export ANDROID_HOME=/opt/data/android/sdk               # platform 35 + build-tools 35

bash scripts/build_native.sh ReleaseSmall armv7 17       # оба .so + UND-аудит
gradle assembleDebug                                     # APK (2.7 МБ)
```

`build_native.sh` принимает третий аргумент — API, сам выбирает NDK по наличию
`sysroot/usr/lib/<triple>/<api>` и падает, если подходящего нет. API уходит и в
zig (`-Dtarget=arm-linux-androideabi.17`), и в clang-обёртку
(`armv7a-linux-androideabi17-clang`), поэтому `__ANDROID_API__` одинаков у
zig-std, у C-исходников и при линковке.

## Что изменено относительно основного дерева

**Нативные шимы** (`native/android_shim.c`, `native/android_shim_legacy.c`):

| Символ | Появился в bionic | Реализация |
|---|---|---|
| `arc4random_buf` | 21 | цикл по `arc4random()` |
| `sendmmsg` / `recvmmsg` | 21 | `syscall(__NR_sendmmsg/__NR_recvmmsg)`, фолбэк на `sendmsg`/`recvmsg` при `ENOSYS` |
| `open64`, `mmap64`, `sendfile64`, `__cmsg_nxthdr` | 21 | заголовочные inline-обёртки 4.x: на LP32 `off_t` 32-битный, поэтому вызов `open`/`mmap`/`sendfile` |
| `wait4` | 18 (по stub-либам) | `syscall(__NR_wait4)` |
| `getentropy` | 28 | `/dev/urandom` |
| `preadv64` / `pwritev64` | 24 | цикл по `pread64`/`pwrite64` |

Проверено на живом 4.4.2: в `/system/lib/libc.so` Леново **нет** `open64`,
`mmap64`, `sendfile64`, `__cmsg_nxthdr` (это inline-обёртки, а не символы),
`wait4` есть, `arc4random_buf` есть (но заголовок 4.2 его не знает).

`android_shim_legacy.c` — отдельный файл, потому что эти имена объявлены в
NDK-заголовках с `__INTRODUCED_IN(21)`; там функция получает публичное
asm-имя (`__asm__("open64")`), чтобы не конфликтовать с объявлением.

**Аудит символов** встроен в сборку: после линковки GLOBAL UND каждого `.so`
сверяется с dynsym stub-библиотек выбранного API (`libc/liblog/libdl/libm`,
плюс символы самой `libsoftether.so` для `libsejni`). Непокрытый символ роняет
сборку с перечнем. Текущий статус: **оба .so проходят аудит против API 17**.

**Java/ресурсы:**

- `app/build.gradle`: `minSdk 17`, `versionName 0.1-api16`.
- `values/styles.xml` — светлая `Theme.Holo.Light.NoActionBar` /
  `Theme.Holo.Light.Dialog` (тёмная Material — в `values-v21/styles.xml`, без
  изменения цвета).
- `drawable/ic_stat_vpn.xml` → `drawable-v21/`; для API <21 сгенерированы
  PNG-щиты `drawable-{m,h,xh,xxh}dpi/ic_stat_vpn.png`.
- `qr/*`: `Objects.requireNonNull` → `Req.nn` (свой класс), `StandardCharsets`
  → `Charset.forName("UTF-8")` — иначе QR-экран падал на 4.2/4.4.
- `SeVpnService`: `Builder.setMtu()` (API 21) под гвардом, поле `Network`
  заменено на `Object` (`android.net.Network` — API 21).
- `MainActivity`: `Process.is64Bit()` (23) под гвардом; выбор PEM-файла на
  <19 идёт через `ACTION_GET_CONTENT` (иначе ActivityNotFoundException).
- `McpServer`: net-диагностика (`Network`, `NetworkCapabilities`,
  `LinkProperties`, `getActiveNetwork`) выполняется только с API 21/23.
- `LocaleHelper` не менялся: `Configuration.setLocale` существует с API 17.

## Что подрезано на 4.x

- MTU из профиля на API <21 игнорируется: `VpnService.Builder.setMtu` нет,
  tun получает 1500 по умолчанию (движку тоже отдаётся 1500 — дефолт профиля).
- `zigether_interfaces` на API <21 не отдаёт `default_network` /
  `physical_network` (нужны `android.net.Network*`).
- NumPad (`layout_columnWeight`, API 21) — только ТВ-ветка, на планшетах не
  используется; на 4.x веса игнорируются.
- RTL-зеркалирование (17+) на 4.0–4.1 отсутствует — нас не касается (пол 17).

## Проверено

- APK `minSdk 17` ставится на Lenovo A7600-H (4.4.2) — `adb install` → `Success`.
- Приложение стартует: `Displayed io.github.dimasm61.zigether/.MainActivity`;
  Dalvik грузит **обе** библиотеки без `cannot locate symbol`.
- `gradle lintDebug` — ни одного `NewApi`/`InlinedApi` замечания.
- Осталось проверить (нужен разблокированный экран): подключение к
  `vpn.example.com` с обоих устройств и открытие QR-экрана на 4.2.

## Тема: светлая на 4.x, тёмная на 21+

Делится по API, а не по устройству:

- `values/` (API 17–20) — **светлая**: белый фон, чёрный текст, плотные рамки.
  E-ink читалка не умеет градаций, поэтому прежние серые (#90A4AE на #101418)
  заменены на чистые чёрный/серый по белому.
- `values-v21/` (API 21+) — прежняя тёмная Material, без изменений (ТВ, телефоны).

Палитра вынесена в `values/colors.xml` (светлая) и `values-v21/colors.xml`
(тёмная): 149 литералов `#RRGGBB` в `layout/`, `drawable/`, `color/` заменены
на `@color/...`, ещё 4 цвета в Java — на `R.color.*`. Один и тот же layout
работает в обеих темах.

Радио/чекбоксы: `android:buttonTint` появился в API 21, на 4.x ром рисовал
кружок, невидимый на белом. Добавлены свои `drawable/sel_radio.xml` и
`drawable/sel_check.xml` (кольцо / залитый квадрат), работают с API 17 и
одинаково выглядят на любом ROM.

## Проверено на читалке (BOYUE T80S, 4.2.2 / API 17)

- `adb install` → `Success`, запуск `Displayed ... +890ms`.
- `libsoftether.so` + `libsejni.so` грузятся без `cannot locate symbol`.
- QR-экран открывается (замена `Objects`/`StandardCharsets` работает) и честно
  сообщает, что нужен сетевой адрес, когда Wi-Fi выключен.
- Тёмная тема до этой правки на e-ink выглядела сплошной чёрной заливкой;
  теперь UI светлый, диалоги светлые и читаемые.

## Переключатель темы и автоопределение e-ink

Кнопка в шапке (рядом с QR / MCP / Log) переключает светлую и тёмную схемы;
выбор запоминается в `shared_prefs/ui.xml` (`dark=true|false`). Пока настройки
нет, работает автоопределение: **e-ink → светлая, всё остальное → тёмная**
(ТВ/телефоны остаются как были).

Палитра выбирается квалификатором `night` (не по API): `values/` — светлая,
`values-night/` — тёмная; стили в четырёх файлах (`values`, `values-night`,
`values-v21`, `values-night-v21`). Применяется в `attachBaseContext` через
`ThemePref.wrap(...)` (ставит бит `UI_MODE_NIGHT` в конфигурации — способ,
работающий с API 17 без AppCompat), поверх уже существующей обёртки локали.

Определение e-ink (`ThemePref.detectEInk`), по порядку:

1. `Build.MANUFACTURER/BRAND/MODEL/DEVICE/PRODUCT` на вендорские имена:
   boeye, boyue, onyx, boox, kobo, remarkable, supernote, pocketbook, meebook,
   likebook, tolino, reinkstone;
2. свойства прошивки (`SystemProperties` через рефлексию): `ro.boeye.*`,
   `persist.boeye.*`, `ro.onyx.*`, `ro.eink.mode`, `persist.sys.eink`,
   `ro.epd.version`, `persist.epd.mode`, `ro.rockchip.epd`;
3. `ro.build.characteristics` с «eink»/«epd»;
4. вендорские пакеты (`com.boyue.boyuelauncher`, `boeye.reader.bicp`, `com.onyx*`,
   `com.kobo*`);
5. слабый признак — частота обновления панели < 25 Гц (у читалки 23.4 Гц,
   у Леново/ТВ 60).

На BOYUE T80S подтверждено: `ro.boeye.customer=Boyue`,
`persist.boeye.auto.refresh=1`, `persist.boeye.updatemodel=Boyue-T80S-KC1`,
`ro.boeye.desktop=com.boyue.boyuelauncher`, производитель `Boeye`, пакеты
`boeye.reader.bicp`, `com.boeye.reader.docreader`, `com.boyue.*`. Серв-висов
`epd`/`eink` и узлов `/sys/class/...epd*` на нём нет — на них полагаться нельзя.

Иконки шапки (луна/солнце/шестерёнка) теперь рисуются PNG (`ic_sun`, `ic_moon`,
`ic_settings` в `drawable-*dpi` и `drawable-night-*dpi`): на этой прошивке в
шрифте нет U+263E/U+2699, поэтому текстовые глифы раньше были пустыми кнопками.

## Прогон api16 на устройствах (26.11.2026)

Сервер: `192.168.5.45:5555`, хаб `hub1`, юзер `testuser` (порт 33457 на vpn.example.com к моменту
прогона был закрыт — клиент тут не при чём).

| Устройство | API | UI | Тема (авто) | VPN | MCP | Link test |
|---|---|---|---|---|---|---|
| Lenovo A7600-H | 19 | ок | тёмная | CONNECTED 10.10.8.34 | ок | — (устройство уснуло) |
| BOYUE T80S (e-ink) | 17 | ок | светлая (e-ink) | CONNECTED 10.10.8.38 | ок | сервер, CRC ok |
| Neffos Y5L | 23 | ок | тёмная | CONNECTED 10.10.8.37 | ок | клиент 9–15 Мбит/с |
| Samsung SM-A405FM | 30 | старый APK 0.1 | тёмная | не проверялся | — | — |

Link test «50 MiB в каждую сторону», клиент Neffos → сервер читалка (через хаб):
9.7 / 9.5 / 9.1↑12.5 / 15.5↓6.5 Мбит/с, CRC обеих передач сходится, потерь нет.
Стабильность ICMP до шары `10.10.8.40`: 50 пакетов — 0 % потерь; читалка avg 30 мс
(max 222), Neffos avg 14 мс (max 91).

Найдено в прогоне:

- **ICMP из приложения на 4.2.2 запрещён ядром** (`zigether_ping` → `-2 ICMP denied`,
  «100 % loss»), при этом `ping` из shell и `tcp_probe` до того же адреса работают.
  На 6.0.1 (Neffos) app-ping отвечает нормальными RTT.
- **Порт 28765 на Neffos занят чужим приложением** (uid 10106): `SpeedTest.ensureServer`
  падает в `BindException EADDRINUSE`, в UI это не видно — только в логе.
- **Samsung не обновляется**: релизная сборка подписана другим ключом,
  `install -r` даёт `INSTALL_FAILED_UPDATE_INCOMPATIBLE`. Нужен uninstall (теряется профиль)
  либо сборка под тем же ключом, поэтому на нём остался APK 0.1 без кнопки темы.
- **SMB с самих устройств не проверить**: нет ни smb-клиента, ни `cifs.ko` в прошивках;
  доступность шары подтверждена ICMP + TCP 445 через туннель.
- Lenovo уходит в сон и не будится `input keyevent 26/224` — нужно физическое нажатие.

### Дополнение после прогона Lenovo и Samsung

- **Lenovo A7600-H (API 19)**: CONNECTED `10.10.8.39`, MCP ок, app-ping ок (2–5 мс), link test как
  клиент к Samsung: 18.8 и 30.8 Мбит/с, CRC ok. Особенность прошивки: при `splitTunnel` она всё
  равно вешает в tun0 `0.0.0.0/1` + `128.0.0.0/1`, поэтому интернет на устройстве умирает
  (LAN и туннель живы). На API 17 (читалка) и API 23 (Neffos) такого нет — маршруты чистые.
- **Samsung SM-A405FM (API 30)**: после `uninstall` api16 встал нормально, кнопка темы появилась.
  CONNECTED, MCP ок, link test как сервер: 18.8 / 30.8 Мбит/с с Lenovo и 24.5 Мбит/с с читалки,
  CRC ok.
- **DHCP-хаб выдал Samsung адрес `10.10.8.40`** — тот же, что у TV-шары. После переподключения
  выдали `10.10.8.41`, шара снова пингуется. Это конфликт в пуле DHCP хаба hub1: под статику
  шары нужна резервация.
- Link test с читалки (API 17) как клиента: 24.5 Мбит/с, CRC ok — самая старая прошивка в роли
  клиента теста тоже работает.

### Третья палитра и чем отвечаем вместо пинга

- Палитра переведена на **атрибуты темы** (`?attr/pal_*` в layout-ах, `Pal.c(ctx, R.attr.*)` в
  коде): теперь есть три темы — `AppTheme` (светлая), `AppTheme.Dark` (тёмная) и
  `AppTheme.Eink` (тёмная для e-ink: чистый чёрный фон и белый текст, без серых полутонов).
  Какую взять, решает `ThemePref.themeId()` — e-ink устройство в тёмном режиме получает
  `AppTheme.Eink`; остальные две остались как были.
- **ICMP**: ROM может запретить приложению сырые ICMP-сокеты (4.2.2 читалка — запрещает).
  `Diag.icmpAllowed()` один раз пингует loopback и запоминает ответ; если ICMP закрыт,
  экран Diagnostics гасит кнопки Ping и пишет предупреждение, а `zigether_ping` в MCP
  отвечает `icmp_denied: true` с подсказкой. Никаких «100 % loss» на живой сети.
- **MCP `zigether_http`** — curl-аналог (`url`, `method`, `timeout_ms`, `max_bytes`):
  возвращает статус, время, длину и начало тела. Это честная проверка пути там, где пинг
  недоступен: `http://10.10.8.40:8006/` из туннеля отвечает `301` за 1.1 с.
