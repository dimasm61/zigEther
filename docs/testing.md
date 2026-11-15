# Testing

What was tested, on which device, and the results. This is the public mirror of the
device matrix kept in the private spec repo; the full UI acceptance checklist lives
in the private repo's `docs/10_ui_tests.md`.

## Devices

| Key | Device | Android / API | ABI | Role |
|---|---|---|---|---|
| `neffos` | Neffos Y5L TP801A | 6.0.1 / 23 | armeabi-v7a | main debug device: smoke, regression, ABI check |
| `bravia` | Sony Bravia W80C | 7.0 / 24 | armeabi-v7a | target TV: D-pad, pads, banner, 10-foot |
| `dexpk48` | DEXP K48 | 11 / 30 | armeabi-v7a | tablet: landscape, events pane |
| `samsunga40` | Samsung Galaxy A40 | 11 / 30 | armeabi-v7a | phone 360dp: localization |
| `oppo` | OPPO CPH2801 | 16 / 36 | arm64-v8a | modern 64-bit, cellular |

## Results matrix

| Test | neffos | bravia | dexpk48 | samsunga40 | oppo |
|---|---|---|---|---|---|
| Connect / route / DNS / DHCP / static IP | ✅ | ✅ | – | – | ✅ |
| Split vs full tunnel | ✅ | ✅ (split) | – | – | ✅ (cellular) |
| D-pad focus / QWERTY pad / NumPad / banner | ✅ (emulated) | ✅ (remote) | – | – | – |
| QR session (save/connect/ping/finish/timeout) | ✅ | ✅ | – | – | ✅ |
| Diagnostics (ping / link test / history / CRC) | ✅ | ✅ (ping) | ✅ | – | – |
| Lifecycle (sleep / reboot / backoff / network switch) | ✅ | – | ⬜ | ⬜ | ✅ |
| Localization (14 langs, RTL, CJK brackets) | – | – | – | ✅ | – |
| arm64 build | – | – | – | – | ✅ |
| SMB load (speed / stability / integrity) | ✅ | ✅ | – | – | – |

`✅` passed · `⬜` applicable, not yet run · `–` not applicable to that device.

## Notable results

- **Connect**: TLS 1.3, auth 55–100 ms, DHCP ~0.3 s; default route + DNS in the tun;
  `ping 10.10.9.1` and `8.8.8.8` — 0 % loss.
- **Split tunnel**: `route: 10.10.9.0/24`, `ping 8.8.8.8` ~8 ms direct; full tunnel
  `0.0.0.0/0` ~23 ms through the hub.
- **Per-peer ARP**: same-subnet peers reachable (the hub switches by MAC);
  first ping may drop while ARP resolves.
- **Load (SMB through the tunnel)**: ~20 Mbit/s ceiling, 10.7 GiB over 75 min with
  zero retries; sha256/md5 byte-identical both ways.
- **Throughput vs parameters**: `maxConn 4` ≈ +20 % down / +33 % up vs `maxConn 1`;
  UDP acceleration helps at `maxConn 1` but adds nothing on top of `maxConn 4`.
- **arm64**: v7a-only APK fails on modern phones with
  `INSTALL_FAILED_NO_MATCHING_ABIS`; a separate `arm64-v8a` build works (OPPO,
  Android 16, over cellular).

## TV-specific notes

- On the Bravia only the release signature installs; `screencap`/`uiautomator` return
  empty after a run of captures, so visual checks are done before that and the rest
  via logs/`/state`.
- The full tunnel is deliberately not enabled on the TV: it would capture the adb
  traffic, leaving no way back except the remote.
