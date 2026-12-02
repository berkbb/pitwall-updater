#!/usr/bin/env bash
# Pitwall Updater release packager: runs the unit tests, assembles the release APK and copies it
# (with a SHA-256 checksum) into dist/. Pure Kotlin (native code is only
# Compose's ~10 KB graphics-path library per ABI), so one universal APK serves every TV.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
cd "$ROOT_DIR"

# JDK 17–21: keep an existing JAVA_HOME, otherwise resolve one dynamically on macOS
if [[ -z "${JAVA_HOME:-}" && -x /usr/libexec/java_home ]]; then
    for v in 21 17; do
        if JAVA_HOME="$(/usr/libexec/java_home -v "$v" 2>/dev/null)"; then
            export JAVA_HOME
            break
        fi
        unset JAVA_HOME
    done
fi
if [[ -z "${JAVA_HOME:-}" ]]; then
    for candidate in \
        /Library/Java/JavaVirtualMachines/zulu-21.jdk/Contents/Home \
        /Library/Java/JavaVirtualMachines/zulu-17.jdk/Contents/Home \
        /opt/homebrew/opt/openjdk@21 \
        /opt/homebrew/opt/openjdk@17 \
        /opt/homebrew/opt/openjdk; do
        if [[ -d "$candidate" && -x "$candidate/bin/java" ]]; then
            export JAVA_HOME="$candidate"
            break
        fi
    done
fi
if [[ -z "${JAVA_HOME:-}" ]]; then
    echo "❌ JAVA_HOME is not set and no JDK 17–21 was found." >&2
    exit 1
fi
echo "☕ JAVA_HOME: $JAVA_HOME"

VERSION="$(sed -n 's/^val appVersionName = "\(.*\)"/\1/p' app/build.gradle.kts)"
if [[ -z "$VERSION" ]]; then
    echo "❌ Could not read appVersionName from app/build.gradle.kts." >&2
    exit 1
fi
APK="app/build/outputs/apk/release/pitwall-updater-v${VERSION}-universal-release.apk"

# Signing check: installed apps (and their in-app update) only accept a new version signed with the
# same key. release-cert.sha256 holds the expected certificate. A mismatch, a missing apksigner, a
# missing release-cert.sha256 or a missing release keystore stops the packaging and leaves no dist/.
# PITWALL_ALLOW_UNVERIFIED_SIGNING=1 turns these into warnings for an intentional local test build.
ALLOW_UNVERIFIED_SIGNING="${PITWALL_ALLOW_UNVERIFIED_SIGNING:-}"

# Returns 0 only when the APK is signed with the certificate in release-cert.sha256.
check_release_signing() {
    local apk="$1"
    local expected actual apksigner sdk
    expected="$(tr -d '[:space:]' < release-cert.sha256 2>/dev/null || true)"
    sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/SDK/Android}}"
    # "|| true": under "set -euo pipefail" a failing ls / apksigner would otherwise end the script without a word
    apksigner="$(ls -d "$sdk"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -n 1 || true)"
    if [[ -z "$apksigner" || -z "$expected" ]]; then
        echo "⚠️  Signing not verified (apksigner or release-cert.sha256 missing)." >&2
        return 1
    fi
    actual="$("$apksigner" verify --print-certs "$apk" 2>/dev/null | sed -n 's/.*certificate SHA-256 digest: //p' | head -n 1 || true)"
    if [[ "$actual" == "$expected" ]]; then
        echo "🔏 Signing key matches release-cert.sha256 (${actual:0:16}…)."
        return 0
    fi
    cat >&2 <<WARN

⚠️⚠️⚠️  SIGNING KEY MISMATCH / İMZA ANAHTARI UYUŞMUYOR  ⚠️⚠️⚠️
   Expected / Beklenen : $expected
   This APK / Bu APK   : ${actual:-unknown}
   Devices that have the app signed with the expected key CANNOT update to this build, and the
   in-app update fails too. On those devices uninstall the app first, then install this version
   (the app's data and settings are removed).
   Beklenen anahtarla kurulu cihazlar bu sürüme GÜNCELLENEMEZ, uygulama içi güncelleme de çalışmaz.
   O cihazlarda uygulamayı önce kaldırın, sonra bu sürümü yeniden kurun (uygulama verileri silinir).
   To keep the key, build where ~/.signing/babadogan-tv-release.p12 and its Keychain password are set up (README, Release Signing).

WARN
    return 1
}

# A failed run must not leave an older or unverified package behind that looks like a finished release
rm -rf dist

# Same lookup as app/build.gradle.kts: keystore.properties, PITWALL_KEYSTORE_FILE, then the shared keystore
if [[ ! -f keystore.properties && -z "${PITWALL_KEYSTORE_FILE:-}" && ! -f "$HOME/.signing/babadogan-tv-release.p12" ]]; then
    if [[ "$ALLOW_UNVERIFIED_SIGNING" != "1" ]]; then
        echo "❌ No release keystore configured (README, Release Signing); Gradle would sign with the debug key." >&2
        echo "   For an intentional local test build: PITWALL_ALLOW_UNVERIFIED_SIGNING=1 ./package.sh" >&2
        exit 1
    fi
    echo "⚠️  No release keystore configured; the package will be signed with the debug key."
fi
# Gradle refuses its debug-key fallback while this is set (see app/build.gradle.kts)
if [[ "$ALLOW_UNVERIFIED_SIGNING" != "1" ]]; then
    export PITWALL_REQUIRE_RELEASE_KEY=1
fi

echo "🧪 Running unit tests and building release v$VERSION..."
./gradlew clean test assembleRelease

if [[ ! -f "$APK" ]]; then
    echo "❌ Expected output not found: $APK" >&2
    exit 1
fi

# Verified before anything is copied into dist/
if ! check_release_signing "$APK"; then
    if [[ "$ALLOW_UNVERIFIED_SIGNING" != "1" ]]; then
        echo "❌ Release signing could not be verified; nothing was written to dist/." >&2
        echo "   For an intentional local test build: PITWALL_ALLOW_UNVERIFIED_SIGNING=1 ./package.sh" >&2
        exit 1
    fi
    echo "⚠️  PITWALL_ALLOW_UNVERIFIED_SIGNING=1: packaging anyway. This is a local test build; do not publish it."
fi

mkdir -p dist
cp "$APK" dist/
(cd dist && shasum -a 256 *.apk > SHA256SUMS)

echo "✅ Release package ready in dist/:"
(cd dist && ls -lh *.apk | awk '{print "   " $NF " (" $5 ")"}')
echo "   SHA256SUMS"
