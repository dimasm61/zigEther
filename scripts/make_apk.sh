#!/usr/bin/env bash
# One command, one APK.
#
#   ./make.sh list                     what the variants are and what they cover
#   ./make.sh modern-arm64             debug APK for 64-bit devices -> releases/
#   ./make.sh legacy-armv7 --release   signed release APK
#   ./make.sh all --release            every variant + sha256 + releases/index.md
#
# Environment (each missing piece gets a one-line hint, not a stack trace):
#   JDK 17 (JAVA_HOME or java), ANDROID_HOME (or sdk.dir in local.properties),
#   ZIG (or zig on PATH), GRADLE (or gradle on PATH), and an NDK with the
#   requested sysroot (ANDROID_NDK_HOME, or one under $ANDROID_HOME/ndk).
#
# Flags:
#   --release      assemble a signed release build (needs keystore/keystore.properties)
#   --docker       re-run everything in eclipse-temurin:17-jdk-jammy with the SDK
#                  mounted, so nothing has to be installed on the host
#   --skip-native  reuse the .so already sitting in app/src/<flavor>/jniLibs
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

# A Windows checkout with core.autocrlf=true turns every line into "…\r", and then
# bash either runs the file by luck or dies with "$'\r': command not found".
if [ -z "${_CRLF_CHECKED:-}" ] && grep -qU $'\r' "$0" 2>/dev/null; then
    printf '\033[1m!!\033[0m %s has CRLF line endings (a Windows checkout).\n' "$0" >&2
    printf '   fix: git config core.autocrlf input && git rm --cached -r . -q && git reset --hard,\n' >&2
    printf '   or run the script as: bash make.sh …  (bash tolerates it)\n' >&2
    exit 2
fi
_CRLF_CHECKED=1

HOST_UNAME="$(uname -s 2>/dev/null || echo unknown)"
case "$HOST_UNAME" in
    MSYS*|MINGW*|CYGWIN*) WINDOWS_HOST=1 ;;
    *) WINDOWS_HOST=0 ;;
esac

MODE=debug
DOCKER=0
SKIP_NATIVE=0
VARIANT=""
PASSTHRU=()

for arg in "$@"; do
    case "$arg" in
        --release)     MODE=release ;;
        --docker)      DOCKER=1 ;;
        --skip-native) SKIP_NATIVE=1 ;;
        -h|--help)     VARIANT=list ;;
        list|all|modern-armv7|modern-arm64|modern-x86_64|modern-universal|legacy-armv7)
                       VARIANT="$arg" ;;
        *) echo "unknown argument '$arg' (try ./make.sh list)" >&2; exit 2 ;;
    esac
    PASSTHRU+=("$arg")
done
VARIANT="${VARIANT:-list}"

say() { printf '\033[1m==>\033[0m %s\n' "$*"; }
die() { printf '\033[1m!!\033[0m %s\n' "$*" >&2; exit 1; }

# --- variant table ---------------------------------------------------------
# "<product>|<abis>|<native pairs abi:api,...>|<api to display>|<covers>"
variant_info() {
    case "$1" in
        modern-armv7)      echo "modern|armeabi-v7a|armv7:21|21|Android 5.0+ 32-bit: TVs (Bravia 2015), TV sticks and boxes running a 32-bit system (Mi Box, Fire TV Stick), budget tablets, phones up to ~2017" ;;
        modern-arm64)      echo "modern|arm64-v8a|arm64:21|21|Android 5.0+ 64-bit: phones and tablets since 2016, TV boxes since 2018, new e-readers (Onyx)" ;;
        modern-x86_64)     echo "modern|x86_64|x86_64:21|21|Android 5.0+ on x86: emulator, Android-x86 mini-PCs, Chromebooks (ARC), Intel Atom tablets 2014-2016" ;;
        modern-universal)  echo "modern|armeabi-v7a,arm64-v8a|armv7:21,arm64:21|21|everything modern-armv7 and modern-arm64 cover, in one file (v7a + arm64)" ;;
        legacy-armv7)      echo "legacy|armeabi-v7a|armv7:17|17|Android 4.2-4.4 32-bit: BOYUE T80S, Lenovo A7600-H, Asus TF300T/TG, old TV boxes" ;;
        *) return 1 ;;
    esac
}
VARIANTS="modern-armv7 modern-arm64 modern-x86_64 modern-universal legacy-armv7"

vf() { variant_info "$1" | cut -d'|' -f"$2"; }

version_of() {
    # Prefer a git tag on HEAD; otherwise gradle versionName + short commit, so two
    # builds never look the same. To cut a release: git tag -a v0.2 -m "0.2"
    local tag vn sha="" dirty=""
    vn="$(sed -n "s/^[[:space:]]*versionName[[:space:]]*'\([^']*\)'.*/\1/p" app/build.gradle | head -1)"
    if git rev-parse --git-dir >/dev/null 2>&1; then
        tag="$(git describe --tags --exact-match 2>/dev/null || true)"
        if [ -n "$tag" ]; then printf '%s\n' "$tag"; return; fi
        sha="-$(git rev-parse --short=7 HEAD 2>/dev/null || echo nogit)"
        git diff --quiet 2>/dev/null || dirty="-dirty"
    fi
    printf 'v%s%s%s\n' "${vn:-0}" "$sha" "$dirty"
}

# --- preflight -------------------------------------------------------------
check_env() {
    # Escape hatch for a CI image that already provides everything but not on PATH
    # (e.g. a container where the toolchain is injected): SKIP_PREFLIGHT=1 ./make.sh …
    [ "${SKIP_PREFLIGHT:-0}" = 1 ] && return 0
    local problems=0 sdk
    if ! { [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; } && ! command -v java >/dev/null; then
        printf '   java 17 not found -> install a JDK 17, or set JAVA_HOME\n' >&2; problems=1
    fi
    sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
    [ -n "$sdk" ] || sdk="$(sed -n 's/^sdk\.dir=//p' local.properties 2>/dev/null | head -1)"
    if [ -z "$sdk" ] || [ ! -d "$sdk" ]; then
        printf '   Android SDK not found -> set ANDROID_HOME (or sdk.dir in local.properties)\n' >&2; problems=1
    else
        [ -d "$sdk/platforms/android-35" ] || { printf '   platform 35 missing -> sdkmanager "platforms;android-35"\n' >&2; problems=1; }
        compgen -G "$sdk/build-tools/*" >/dev/null || { printf '   build-tools missing -> sdkmanager "build-tools;35.0.0"\n' >&2; problems=1; }
    fi
    if [ -z "${ZIG:-}" ] && ! command -v zig >/dev/null; then
        printf '   zig not found -> install Zig 0.15.x, or set ZIG=/path/to/zig\n' >&2; problems=1
    fi
    if [ -z "${ANDROID_NDK_HOME:-}" ] && ! { [ -n "$sdk" ] && compgen -G "$sdk/ndk/*" >/dev/null; }; then
        printf '   NDK not found -> sdkmanager "ndk;23.2.8568313" (covers API 16-32), or set ANDROID_NDK_HOME\n' >&2; problems=1
    fi
    # softetherzig/ is git-ignored except build.zig, so "the directory exists" says
    # nothing: a fresh clone has one file in it and the build fails much later.
    if [ ! -d softetherzig/src ] || [ ! -d softetherzig/deps ]; then
        printf '   engine sources missing: softetherzig/{src,deps} are not in git (only build.zig is).\n' >&2
        printf '   copy the whole softetherzig/ tree from a working checkout (or the owner'"'"'s tarball) into %s/softetherzig\n' "$ROOT" >&2
        problems=1
    fi
    if [ "$WINDOWS_HOST" = 1 ]; then
        case "$sdk" in
            /c/*|/mnt/c/*|/cygdrive/c/*)
                printf '   ANDROID_HOME=%s is a Unix-style path: java cannot read it. Set\n' "$sdk" >&2
                printf '   sdk.dir=C:/Users/<user>/android-sdk in local.properties (or ANDROID_HOME in C:/ form)\n' >&2
                problems=1 ;;
        esac
        if [ "$SKIP_NATIVE" = 0 ]; then
            printf '   Windows host: the .so libraries cannot be built here (zig + NDK clang).\n' >&2
            printf '   build them in WSL2/Linux once, then use --skip-native to assemble APKs here.\n' >&2
            problems=1
        fi
    fi
    if [ "$MODE" = release ] && [ ! -f keystore/keystore.properties ]; then
        printf '   release signing needs keystore/keystore.properties (docs/build.md)\n' >&2; problems=1
    fi
    [ "$problems" = 0 ] || die "environment incomplete (fix the lines above, or add --docker)"
}

# --- docker mode -----------------------------------------------------------
# The image (docker/build.Dockerfile) carries JDK 17, Zig and Gradle; the Android SDK
# is mounted, because it is gigabytes and its licences live on the host. Nothing else
# has to be installed there — that is the whole point of the flag.
if [ "$DOCKER" = 1 ]; then
    command -v docker >/dev/null || die "--docker needs docker on PATH"
    sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
    [ -n "$sdk" ] || die "--docker needs ANDROID_HOME pointing at an SDK on this host"
    if [ ! -d "$sdk" ]; then
        # With a remote daemon the SDK lives on the daemon's side of the wire and this
        # client has no such path; DOCKER_MOUNT_ROOT is the explicit "trust me" switch.
        [ -n "${DOCKER_MOUNT_ROOT:-}" ] \
            || die "--docker needs ANDROID_HOME pointing at an SDK on this host"
        say "docker: $sdk is not visible here — assuming the daemon can mount it"
    fi
    image="${ZIGETHER_BUILD_IMAGE:-zigether-build:8.14.3}"
    mount_root="${DOCKER_MOUNT_ROOT:-$ROOT}"
    # A named volume, not a host directory: it lives on the daemon (so a remote daemon
    # works), and an empty volume inherits /gh's ownership from the image.
    cache_vol="${ZIGETHER_GRADLE_VOLUME:-zigether-gradle-8.14.3}"
    if ! docker image inspect "$image" >/dev/null 2>&1; then
        say "building $image once (JDK 17 + Zig + Gradle 8.14.3; needs network)"
        # docker build reads its context on the *client* side, docker run mounts on the
        # *daemon* side: with a remote daemon those are different paths (DOCKER_MOUNT_ROOT).
        docker build -q -t "$image" -f "$ROOT/docker/build.Dockerfile" "$ROOT/docker" \
            || die "docker build failed (see the output above)"
    fi
    inner=()
    for a in "${PASSTHRU[@]}"; do [ "$a" = "--docker" ] || inner+=("$a"); done
    say "docker: $image, SDK $sdk at /a, gradle cache in volume $cache_vol"
    exec docker run --rm -u "$(id -u):$(id -g)" -e HOME=/tmp \
        -e ANDROID_HOME=/a -e ANDROID_SDK_ROOT=/a -e GRADLE_USER_HOME=/gh \
        -v "$mount_root":/w -v "$sdk":/a -v "$cache_vol":/gh -w /w "$image" \
        bash -c 'export PATH="/a/cmdline-tools/latest/bin:$PATH"; exec bash make.sh "$@"' -- "${inner[@]}"
fi

# --- list ------------------------------------------------------------------
list_variants() {
    printf '\n%-18s %-8s %-24s %-5s %s\n' VARIANT PRODUCT ABI API COVERS
    for v in $VARIANTS; do
        printf '%-18s %-8s %-24s %-5s %s\n' "$v" "$(vf "$v" 1)" "$(vf "$v" 2)" "$(vf "$v" 4)" "$(vf "$v" 5)"
    done
    printf '\nversion for file names: %s\n' "$(version_of)"
    printf 'artifacts: %s/releases/zigEther-<version>-<variant>.apk\n\n' "$ROOT"
}

# --- which gradle ----------------------------------------------------------
# The wrapper pins the version the build was written for; a bare `gradle` from PATH
# can be 9.x, which AGP 8.7.3 itself warns about, and the failure looks unrelated.
pick_gradle() {
    [ -n "${_GRADLE_PICKED:-}" ] && return 0
    if [ -n "${GRADLE:-}" ]; then
        :
    elif [ -x ./gradlew ]; then
        GRADLE=./gradlew
    else
        GRADLE=gradle
    fi
    command -v "$GRADLE" >/dev/null 2>&1 || [ -x "$GRADLE" ] || die "gradle not found: install 8.14.3 or add a wrapper (./gradlew)"
    local v=""
    v="$("$GRADLE" --version 2>/dev/null | sed -n 's/^Gradle \([0-9]*\).*/\1/p' | head -1)" || true
    if [ -n "$v" ] && [ "$v" != 8 ]; then
        die "gradle $v is not supported by this project (AGP 8.7.3 needs 8.x); run ./gradlew, or set GRADLE=/path/to/gradle-8.14.3/bin/gradle"
    fi
    _GRADLE_PICKED=1
    say "gradle: $GRADLE (${v:-unknown}${v:+.x})"
}

# --- build one variant -----------------------------------------------------
build_variant() {
    local v="$1" product abis natives api pairs pair abi level cap type base out
    variant_info "$v" >/dev/null || die "unknown variant '$v' (./make.sh list)"
    product="$(vf "$v" 1)"; abis="$(vf "$v" 2)"; natives="$(vf "$v" 3)"; api="$(vf "$v" 4)"

    say "$v — $product, ABI $abis, API $api, $MODE"
    if [ "$SKIP_NATIVE" = 0 ]; then
        IFS=',' read -ra pairs <<< "$natives"
        for pair in "${pairs[@]}"; do
            abi="${pair%:*}"; level="${pair#*:}"
            say "native $abi (API $level)"
            scripts/build_native.sh ReleaseSmall "$abi" "$level" "$product"
        done
    else
        say "native: reusing app/src/$product/jniLibs ($abis)"
    fi

    cap="$(printf '%s' "$product" | sed 's/^\(.\)/\U\1/')"
    type="$(printf '%s' "$MODE" | sed 's/^\(.\)/\U\1/')"
    say "gradle assemble$cap$type -Pabis=$abis"
    pick_gradle
    "$GRADLE" "assemble$cap$type" -Pabis="$abis" --no-daemon --console=plain

    base="$(version_of)-$v"
    out="releases/zigEther-$base.apk"
    mkdir -p releases
    cp "app/build/outputs/apk/$product/$MODE/app-$product-$MODE.apk" "$out"
    ( cd releases && sha256sum "zigEther-$base.apk" > "zigEther-$base.apk.sha256" )
    say "$(ls -lh "$out" | awk '{print $5}')  releases/zigEther-$base.apk"
}

# --- releases/index.md -----------------------------------------------------
write_index() {
    local v; v="$(version_of)"
    mkdir -p releases
    {
        printf '# zigEther builds\n\n'
        printf 'Commit `%s`, built %s (%s).\n\n' "$(git rev-parse --short=7 HEAD 2>/dev/null || echo nogit)" \
            "$(date -u '+%Y-%m-%d %H:%M UTC')" "$MODE"
        printf '| file | product | ABI | API | covers | sha256 |\n|---|---|---|---|---|---|\n'
        for name in $VARIANTS; do
            f="zigEther-$v-$name.apk"
            [ -f "releases/$f" ] || continue
            printf '| `%s` | %s | `%s` | %s | %s | `%s…` |\n' "$f" "$(vf "$name" 1)" "$(vf "$name" 2)" \
                "$(vf "$name" 4)" "$(vf "$name" 5)" "$(cut -c1-16 "releases/$f.sha256" 2>/dev/null || echo -)"
        done
        printf '\n- `modern-universal` = `modern-armv7` + `modern-arm64` in one file — give this one\n'
        printf '  to a person who does not want to pick an ABI.\n'
        printf -- '- `legacy-*` is the Android 4.2-4.4 product: different package id\n'
        printf '  (`io.github.dimasm61.zigether.legacy`), installs next to the modern ones.\n'
    } > releases/index.md
    say "releases/index.md"
}

case "$VARIANT" in
    list) list_variants ;;
    all)  check_env; for v in $VARIANTS; do build_variant "$v"; done; write_index ;;
    *)    check_env; build_variant "$VARIANT"; write_index ;;
esac
