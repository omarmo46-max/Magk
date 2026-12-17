#!/usr/bin/env bash
# Installs gVisor's runsc for arm64 as
# android/app/src/main/jniLibs/arm64-v8a/libgvisor_runsc.so — the file
# EngineManager.runsc points at (gVisor engine). It must live in jniLibs: Android
# only lets an app execute files from its native library directory.
#
# Two modes:
#   default                 download the official static aarch64 release from
#                           storage.googleapis.com/gvisor and verify its SHA-512
#                           (published next to the binary); if that fails, build from source.
#   BUILD_FROM_SOURCE=1     cross-compile from the gVisor `go` branch (needs Go >= 1.22):
#                           CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build ./runsc
#
# runsc is ~50 MB, which is why it is not in the repository nor bundled unless you ask.
# Whether it can actually run on a given phone is decided at run time by the
# in-app "Test gVisor on this device" check (Android may deny the features gVisor
# needs to an app); PRoot remains the fallback either way.
#
# Usage: ./deps/build_runsc.sh            (RUNSC_RELEASE=release/20250101.0 to pin a release)
set -euo pipefail

RELEASE="${RUNSC_RELEASE:-release/latest}"
HERE="$(cd "$(dirname "$0")" && pwd)"
OUT_DIR="$(dirname "$HERE")/android/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$OUT_DIR"
TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT

build_from_source() {
  command -v go >/dev/null || { echo "Go is required to build runsc from source"; return 1; }
  # the `go` branch is gVisor's Go-buildable mirror: main package is ./runsc (checked against the branch)
  git clone --depth 1 --branch go https://github.com/google/gvisor.git "$TMP/gvisor"
  (cd "$TMP/gvisor" && CGO_ENABLED=0 GOOS=linux GOARCH=arm64 go build -trimpath -ldflags "-s -w" -o "$TMP/runsc" ./runsc)
}

download_release() {
  local BASE="https://storage.googleapis.com/gvisor/releases/$RELEASE/aarch64"
  curl -fsSL -o "$TMP/runsc" "$BASE/runsc" && curl -fsSL -o "$TMP/runsc.sha512" "$BASE/runsc.sha512" || return 1
  local EXPECTED ACTUAL
  EXPECTED="$(awk '{print $1; exit}' "$TMP/runsc.sha512")"
  ACTUAL="$(sha512sum "$TMP/runsc" | cut -d' ' -f1)"
  [ "$EXPECTED" = "$ACTUAL" ] || { echo "runsc checksum mismatch"; return 1; }
}

if [ "${BUILD_FROM_SOURCE:-0}" = "1" ]; then
  build_from_source
elif ! download_release; then
  echo "official runsc download failed; building from source instead"
  build_from_source
fi
file "$TMP/runsc" 2>/dev/null | grep -qi "aarch64\|ARM aarch64" || echo "warning: could not confirm runsc is an aarch64 binary"

install -m 0755 "$TMP/runsc" "$OUT_DIR/libgvisor_runsc.so"
echo "installed $OUT_DIR/libgvisor_runsc.so"
