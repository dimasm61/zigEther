#!/usr/bin/env bash
# Captures the two-form matrix (overview / editor / extended) from one device.
#
# Usage: shots.sh <adb-selector> <package> <outdir>
#   e.g. shots.sh "-s R58M70RYEXX" io.github.dimasm61.zigether shots/a40
#
# The nested screens are not exported; a scripted run reaches them through the
# automation gate (--ez editor / --ez extended), which the app honours only
# after `--es automation on` (persisted per device).
set -u

SEL="$1"
PKG="$2"
OUT="$3"
COMP="$PKG/io.github.dimasm61.zigether.MainActivity"

adb_() { docker exec adb-usb2 adb $SEL "$@"; }
mkdir -p "$OUT"

# API < 20 cannot stream a PNG through exec-out (the app dies with "error:
# closed"): write the file on the device and pull it instead.
SDK=$(adb_ shell getprop ro.build.version.sdk 2>/dev/null | tr -d '\r ')
shot() {
  if [ "${SDK:-0}" -lt 20 ] 2>/dev/null; then
    # /sdcard is not writable by the shell user on API 17; /data/local/tmp is
    TMPD=/data/local/tmp/_shot.png
    adb_ shell rm -f $TMPD >/dev/null 2>&1
    adb_ shell screencap -p $TMPD >/dev/null 2>&1
    docker exec adb-usb2 rm -f /tmp/_shot.png >/dev/null 2>&1
    adb_ pull $TMPD /tmp/_shot.png >/dev/null 2>&1
    if docker exec adb-usb2 test -s /tmp/_shot.png; then
      docker cp adb-usb2:/tmp/_shot.png "$1" >/dev/null 2>&1
    else
      echo "  ! capture failed for $1" >&2
    fi
    adb_ shell rm -f $TMPD >/dev/null 2>&1
  else
    adb_ exec-out screencap -p > "$1" 2>/dev/null
  fi
}

adb_ shell am force-stop "$PKG"
adb_ shell am start -n "$COMP" --es automation on >/dev/null 2>&1
sleep 1
adb_ shell am start -n "$COMP" >/dev/null 2>&1
sleep 4
shot "$OUT/1-home.png"

adb_ shell am force-stop "$PKG"
sleep 1
adb_ shell am start -n "$COMP" --ez editor true >/dev/null 2>&1
sleep 3
shot "$OUT/2-editor.png"

adb_ shell am force-stop "$PKG"
sleep 1
adb_ shell am start -n "$COMP" --ez extended true >/dev/null 2>&1
sleep 3
shot "$OUT/3-extended.png"

adb_ shell am force-stop "$PKG"
for f in "$OUT"/*.png; do printf '%8s  %s\n' "$(stat -c%s "$f")" "$f"; done
