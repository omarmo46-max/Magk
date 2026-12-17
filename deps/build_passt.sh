#!/usr/bin/env bash
# Builds a static aarch64 passt (https://passt.top) as
# android/app/src/main/jniLibs/arm64-v8a/libpasst.so — the file EngineManager.passt points at.
#
# Why passt: this is how gVisor itself gives a ROOTLESS sandbox network access
# (`runsc --rootless --network=sandbox --passt-binary=...`, runsc/sandbox/passt.go: runsc
# starts passt + netgofer; the sandbox sees 10.0.2.15 behind a 10.0.2.2 gateway). It needs
# passt >= 2024_07_26 (config.MinPasstRelease) and is only used in the "passt (gVisor)"
# network mode, which falls back to the shared network when this file is absent.
#
# passt is plain C with no dependencies, so it cross-compiles statically with zig (musl),
# the same way deps/build_offload_client.sh builds the guest client.
#
# Usage: ./deps/build_passt.sh            (PASST_REF=<release tag or "master"> to choose the source)
set -euo pipefail

REF="${PASST_REF:-master}"
HERE="$(cd "$(dirname "$0")" && pwd)"
OUT_DIR="$(dirname "$HERE")/android/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$OUT_DIR"
TMP="$(mktemp -d)"; trap 'rm -rf "$TMP"' EXIT

python3 -m ziglang version >/dev/null 2>&1 || { echo "needs: pip install ziglang"; exit 1; }
curl -fsSL -o "$TMP/passt.tar.gz" "https://passt.top/passt/snapshot/passt-$REF.tar.gz"
tar -xzf "$TMP/passt.tar.gz" -C "$TMP"
SRC="$(find "$TMP" -maxdepth 1 -type d -name 'passt-*' | head -n 1)"

cat > "$TMP/zigcc" <<'ZIG'
#!/bin/sh
exec python3 -m ziglang cc -target aarch64-linux-musl "$@"
ZIG
chmod +x "$TMP/zigcc"

# `static` is passt's own fully-static target
make -C "$SRC" -j"$(nproc)" CC="$TMP/zigcc" static passt
install -m 0755 "$SRC/passt" "$OUT_DIR/libpasst.so"
echo "installed $OUT_DIR/libpasst.so ($("$SRC/passt" --version 2>/dev/null | head -n 1 || echo 'cross-built, not runnable on this host'))"
