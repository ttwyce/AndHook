#!/usr/bin/env bash
# Fetch the pinned Frida artifacts required to build AndHook:
#   - frida-core-devkit-<ver>-android-arm64.tar.xz  -> frida-core.h + libfrida-core.a
#   - frida-server-<ver>-android-arm64.xz           -> bundled compressed server asset
# Both are SHA-256 verified. Large binaries are never committed to git.
set -euo pipefail

FRIDA_VERSION="${FRIDA_VERSION:-17.32.1}"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ABI_DIR="$ROOT/android/app/src/main/jniLibs/arm64-v8a"
ASSET_DIR="$ROOT/android/app/src/main/assets/frida"
CACHE_DIR="${FRIDA_CACHE_DIR:-$ROOT/.cache/frida}"

# Pinned checksums for 17.32.1. Override FRIDA_*_SHA256 when bumping FRIDA_VERSION.
if [[ "$FRIDA_VERSION" == "17.32.1" ]]; then
  DEVKIT_SHA256="${FRIDA_DEVKIT_SHA256:-efc75dc82aa3a70be33ffb7f5fccbd96bad9b6eee8b893817dd94da7244eaae1}"
  SERVER_SHA256="${FRIDA_SERVER_SHA256:-c417116ac5903bc8c0e5941abe43d5d88bf86f61837ee3c8c78b1c743c54c276}"
else
  : "${FRIDA_DEVKIT_SHA256:?Set FRIDA_DEVKIT_SHA256 when overriding FRIDA_VERSION}"
  : "${FRIDA_SERVER_SHA256:?Set FRIDA_SERVER_SHA256 when overriding FRIDA_VERSION}"
  DEVKIT_SHA256="$FRIDA_DEVKIT_SHA256"
  SERVER_SHA256="$FRIDA_SERVER_SHA256"
fi

mkdir -p "$ABI_DIR" "$ASSET_DIR" "$CACHE_DIR"

fetch() {
  local url="$1" dest="$2" sha="$3"
  if [[ -f "$dest" ]] && printf '%s  %s\n' "$sha" "$dest" | sha256sum -c --status 2>/dev/null; then
    echo "[fetch_frida] cached $(basename "$dest")"
    return 0
  fi
  echo "[fetch_frida] downloading $url"
  rm -f "$dest.part"
  curl -fL --retry 4 --retry-delay 2 --connect-timeout 20 -o "$dest.part" "$url"
  printf '%s  %s\n' "$sha" "$dest.part" | sha256sum -c - >/dev/null
  mv "$dest.part" "$dest"
}

BASE="https://github.com/frida/frida/releases/download/${FRIDA_VERSION}"
DEVKIT_FILE="$CACHE_DIR/frida-core-devkit-${FRIDA_VERSION}-android-arm64.tar.xz"
SERVER_FILE="$CACHE_DIR/frida-server-${FRIDA_VERSION}-android-arm64.xz"

fetch "$BASE/frida-core-devkit-${FRIDA_VERSION}-android-arm64.tar.xz" "$DEVKIT_FILE" "$DEVKIT_SHA256"
fetch "$BASE/frida-server-${FRIDA_VERSION}-android-arm64.xz" "$SERVER_FILE" "$SERVER_SHA256"

TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
tar -xJf "$DEVKIT_FILE" -C "$TMP"
if [[ ! -f "$TMP/frida-core.h" || ! -f "$TMP/libfrida-core.a" ]]; then
  echo "[fetch_frida] devkit archive layout unexpected" >&2
  ls -la "$TMP" >&2
  exit 1
fi
install -m 0644 "$TMP/frida-core.h" "$ABI_DIR/frida-core.h"
install -m 0644 "$TMP/libfrida-core.a" "$ABI_DIR/libfrida-core.a"
install -m 0644 "$SERVER_FILE" "$ASSET_DIR/frida-server-arm64.xz"

ls -lh "$ABI_DIR/frida-core.h" "$ABI_DIR/libfrida-core.a" "$ASSET_DIR/frida-server-arm64.xz" | sed 's/^/[fetch_frida] /'
echo "[fetch_frida] frida ${FRIDA_VERSION} ready"
