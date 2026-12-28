#!/usr/bin/env bash
set -euo pipefail

TAG="${1:-}"
if [ -z "$TAG" ]; then
  echo "Usage: $0 <tag> (e.g. v1.0.2)"
  exit 1
fi

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT_DIR"

SIGNING_ENV="${STOP_ALERT_SIGNING_ENV:-$HOME/.android/stop-alert-release.env}"
if [ ! -f "$SIGNING_ENV" ]; then
  echo "Missing signing env file: $SIGNING_ENV"
  exit 1
fi

# shellcheck disable=SC1090
source "$SIGNING_ENV"
export KEYSTORE_FILE="${KEYSTORE_PATH}"
export KEYSTORE_PASSWORD
export KEY_ALIAS
export KEY_PASSWORD
export JAVA_HOME="${JAVA_HOME:-/home/mate/android-tools/jdk-21}"
export ANDROID_HOME="${ANDROID_HOME:-/home/mate/android-tools/android-sdk}"

if [ ! -f "$KEYSTORE_FILE" ]; then
  echo "Missing keystore file: $KEYSTORE_FILE"
  exit 1
fi

echo "==> Running unit tests and building signed release + debug APKs for $TAG"
./gradlew testDebugUnitTest assembleRelease assembleDebug

DIST_DIR="$ROOT_DIR/dist"
mkdir -p "$DIST_DIR"
rm -f "$DIST_DIR/stop-alert-${TAG}"*

RELEASE_APK="$(find app/build/outputs/apk/release -name "*.apk" | head -n 1)"
DEBUG_APK="$(find app/build/outputs/apk/debug -name "*.apk" | head -n 1)"

if [ -z "$RELEASE_APK" ] || [ -z "$DEBUG_APK" ]; then
  echo "Expected APK outputs not found."
  exit 1
fi

OUT_RELEASE="$DIST_DIR/stop-alert-${TAG}.apk"
OUT_DEBUG="$DIST_DIR/stop-alert-${TAG}.debug.apk"
cp "$RELEASE_APK" "$OUT_RELEASE"
cp "$DEBUG_APK" "$OUT_DEBUG"

if ! unzip -Z1 "$OUT_RELEASE" "assets/hu_transit_stops.bin" >/dev/null 2>&1; then
  echo "ERROR: assets/hu_transit_stops.bin missing from release APK!"
  exit 1
fi
if ! unzip -Z1 "$OUT_RELEASE" "assets/hu_transit_lines.bin" >/dev/null 2>&1; then
  echo "ERROR: assets/hu_transit_lines.bin missing from release APK!"
  exit 1
fi
if ! unzip -Z1 "$OUT_RELEASE" "assets/hu_border_mask.bin" >/dev/null 2>&1; then
  echo "ERROR: assets/hu_border_mask.bin missing from release APK!"
  exit 1
fi

APKSIGNER="$(find "$ANDROID_HOME/build-tools" -name apksigner | sort -V | tail -n 1)"
if [ -n "$APKSIGNER" ]; then
  echo "==> Verifying signature on $OUT_RELEASE"
  "$APKSIGNER" verify --print-certs "$OUT_RELEASE" | head -n 6
fi

(
  cd "$DIST_DIR"
  sha256sum "stop-alert-${TAG}.apk" > "stop-alert-${TAG}.apk.sha256"
  sha256sum "stop-alert-${TAG}.debug.apk" > "stop-alert-${TAG}.debug.apk.sha256"
)

if ! git rev-parse "$TAG" >/dev/null 2>&1; then
  git tag -a "$TAG" -m "Stop Alert $TAG"
fi
git push origin "$TAG"

echo "==> Publishing GitHub Release $TAG"
gh release create "$TAG" \
  "$OUT_RELEASE" \
  "$OUT_DEBUG" \
  "$OUT_RELEASE.sha256" \
  "$OUT_DEBUG.sha256" \
  --title "$TAG" \
  --generate-notes

echo "==> Done! Release published for $TAG."
