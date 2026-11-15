# zigEther

VPN-клиент SoftEther для Android — ТВ, планшет и телефон. Сделан под старое
железо: работает на Sony Bravia 2015 года с пультом и 1 ГБ оперативки, а также на
современных 64-битных телефонах.

Движок туннеля — [SoftEtherZig](https://github.com/devstroop/SoftEtherZig)
(Apache-2.0, Zig), поверх — тонкий Java `VpnService`.

| | |
|---|---|
| пакет | `io.github.dimasm61.zigether` |
| SDK | `minSdk 21` (Android 5.0), `targetSdk 34` (требование Play для Android TV) |
| ABI | `armeabi-v7a` по умолчанию, опционально `arm64-v8a` |
| стек | Java + Views, **без** AndroidX / Compose / Kotlin |
| размер | debug ~2.4 МБ, release ~2.3 МБ |

Размер APK и память — главные критерии (у ТВ 1 ГБ RAM), поэтому стек без зависимостей.

## Возможности

- Профиль: сервер / порт / хаб / логин, виртуальный адрес (**DHCP или статический**).
- Туннель: число TCP-соединений, MTU, DNS, half-duplex, сжатие, UDP-ускорение,
  переподключение, автозапуск при старте.
- Маршрутизация: **split tunnel** (только подсеть VPN, по умолчанию) или полный
  туннель (`0.0.0.0/0`).
- Авторизация: анонимная, пароль и **клиентский сертификат** (PEM).
- **QR-настройка** — настройка с телефона: устройство поднимает маленький
  токен-защищённый HTTP-сервер, телефон открывает страницу настройки в браузере.
- **Диагностика** — ICMP-пинг изнутри туннеля и двусторонний тест канала с CRC.
- **14 языков**, RTL (персидский), единицы и техсообщения — латиницей.
- UI под ТВ-пульт: фокус D-pad, экранные QWERTY и цифровая клавиатуры, баннер
  лончера, без системного IME.

## Сборка

```bash
./scripts/build_native.sh     # libsoftether.so (zig) + libsejni.so (NDK clang)
gradle assembleDebug          # debug APK (armeabi-v7a)
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Требуется: Zig 0.15+, NDK 26+, JDK 17, Gradle 8.x. В `local.properties` указать
`sdk.dir=/путь/к/android-sdk`. Вендоренный движок SoftEtherZig клонируется отдельно
(см. `docs/build.md`); локальные правки движка — в `patches/softetherzig-android.patch`.

## Документация

| Файл | Содержимое |
|---|---|
| `docs/build.md` | полная инструкция сборки (нативные библиотеки, ABI, release-подпись) |
| `docs/architecture.md` | разделение движок / платформенный хост / UI |
| `docs/testing.md` | что тестировалось, на каком устройстве, результаты |
| `docs/ru/` | русские копии этих же документов |

## Лицензия

Apache-2.0. См. `LICENSE`.
