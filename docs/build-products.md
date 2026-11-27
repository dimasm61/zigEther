# Two products from one tree: `modern` and `legacy`

`app/` is the only source of truth. It is built twice through product flavors:

| | `modern` | `legacy` |
|---|---|---|
| goes to | Google Play (AAB) | sideload only |
| `applicationId` | `io.github.dimasm61.zigether` | `io.github.dimasm61.zigether.legacy` |
| `minSdk` / `targetSdk` | 21 / 35 | 17 / 34 |
| `versionName` | `0.1` | `0.1-legacy` |
| name / icon | zigEther | zigEther (old), own launcher icon (`app/src/legacy/res`) |
| native libs | `app/src/modern/jniLibs/{armeabi-v7a,arm64-v8a}` (built at API 21) | `app/src/legacy/jniLibs/armeabi-v7a` (built at API 17) |

Both install side by side on the same device: different package id, different
name, own `/data/data` directory. **The profiles and settings are not shared** —
the legacy product starts with an empty profile.

## Legacy in one paragraph

«zigEther (old)» — the same client for **Android 4.2–4.4** (API 17–19) and
**e-ink readers**. It is the only variant that runs there: the store build
requires Android 5.0. Tested on BOYUE T80S (4.2.2, e-ink), Lenovo A7600-H
(4.4.2), Neffos Y5L (6.0.1), Samsung SM-A405FM / DEXP K48 (11). On e-ink the
palette switches to the light scheme automatically, the header icons are PNGs
(the reader's font has no ☾/⚙), and radio buttons are drawn from the palette
because `android:buttonTint` is API 21+. On a ROM that denies raw ICMP
(the BOYUE) the Ping buttons are disabled with an explanation, and on a ROM
that ignores split routing (the Lenovo) the split switch is locked on — both
report the reason through MCP (`icmp_denied`, `platform_full_tunnel`).

## Build

For the five ready-made variants (`modern-armv7/arm64/x86_64/universal`, `legacy-armv7`)
use `./make.sh list` and `./make.sh <variant>`; artifacts land in `releases/`. The
commands below are the same steps by hand.

```bash
# native libraries first: one build per API floor (and per ABI)
scripts/build_native.sh ReleaseSmall armv7 17   # -> app/src/legacy/jniLibs/armeabi-v7a
scripts/build_native.sh ReleaseSmall armv7 21   # -> app/src/modern/jniLibs/armeabi-v7a
scripts/build_native.sh ReleaseSmall arm64 21   # -> app/src/modern/jniLibs/arm64-v8a
zig/common: ANDROID_NDK_HOME=<ndk with sysroot for that API>, ZIG=<zig binary>

# both products + the API-floor lint gate
scripts/build_all.sh            # modern/legacy debug + lint
scripts/build_all.sh release    # release APKs (needs keystore/keystore.properties)

# single product
gradle assembleModernDebug
gradle assembleLegacyDebug
```

Outputs: `app/build/outputs/apk/<flavor>/<buildType>/app-<flavor>-<buildType>.apk`.

There are no `abiFilters` by default, so a flavor packages every ABI present in its
`jniLibs` — that is how `modern` gets its 64-bit library, which Play requires.
Narrow it for a single unit with `-Pabis=armeabi-v7a` (or `-Pabis=arm64-v8a`).
Other API levels, ARMv6 and musl targets: [custom-targets.md](custom-targets.md).

## Rules that keep `minSdk 17` alive

1. **No dependency with `minSdk 21`** — no AndroidX, no Compose, no Kotlin
   stdlib. Today the project has zero external dependencies; that is what makes
   API 17 possible at all.
2. **`lint` is the gate.** `NewApi` and `InlinedApi` are errors, `abortOnError`
   is on, and `app/lint-baseline.xml` holds only today's translation / unused
   resource noise. Shared code must stay legal on API 17; a new API call fails
   the build instead of crashing on a 4.x device.
3. **API differences live in resource qualifiers** (`values/` vs `values-v21/`)
   and in runtime detection (e-ink, ROM quirks) — never in per-flavor copies.
4. **`versionCode` is one counter for both products.** `versionNameSuffix`
   tells them apart in the UI and in `dumpsys package`.
5. Play receives **only `modern`**. A bundle carries one `minSdk` per version,
   so the legacy floor cannot ride along.

## Diagnostics on a unit without adb

Two files in the app's private `files/` directory, both reachable from the Log
dialog in the header and, on debug builds, from
`adb shell run-as <pkg> cat files/<name>`:

| file | what | rotation |
|---|---|---|
| `softether.log` | every state change, MCP call and engine line | 512 KB → `.1` |
| `crash.log` | uncaught exceptions: time, thread, `versionName`, API, model, full stack, last 25 log lines | 256 KB → `.1` |

The Log dialog shows the live tail and the crash reports below it, `Clear` wipes
both. This matters on the old units: a 4.2 ROM has no crash buffer at all
(`/dev/log/crash` is missing), its logcat ring is minutes deep, and
`/data/tombstones` / `/data/system/dropbox` need root the production build does
not have — so these two files are the only post-mortem there is. A debug build
can prove the trail works: `am start -n <pkg>/.MainActivity --ez crash_test true`
throws on purpose and the report appears on the next start.
