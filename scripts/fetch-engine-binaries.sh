#!/usr/bin/env bash
set -euo pipefail
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

fetch_aether_pair() {
  local abi="$1" slug="$2"
  local out="app/src/main/jniLibs/$abi"
  mkdir -p "$out"
  if [ ! -s "$out/libaether_core.so" ] || [ ! -s "$out/libpsiphon_core.so" ]; then
    echo "[$abi] Downloading Aether v2.5.0 official Android archive ($slug)..."
    local url="https://github.com/CluvexStudio/Aether/releases/download/v2.5.0/aether-android-${slug}.tar.gz"
    curl -fL --retry 3 -o "$TMP/aether-$slug.tar.gz" "$url"
    curl -fL --retry 3 -o "$TMP/aether-$slug.tar.gz.sha256" "$url.sha256"
    (cd "$TMP" && awk '{print $1"  aether-'"$slug"'.tar.gz"}' "aether-$slug.tar.gz.sha256" | sha256sum -c -)
    mkdir -p "$TMP/ex-$slug" && tar -xzf "$TMP/aether-$slug.tar.gz" -C "$TMP/ex-$slug"
    local abin pbin
    abin="$(find "$TMP/ex-$slug" -type f -name aether | head -1)"
    pbin="$(find "$TMP/ex-$slug" -type f -name psiphon-tunnel-core | head -1)"
    [ -n "$abin" ] && cp "$abin" "$out/libaether_core.so" && chmod 0755 "$out/libaether_core.so"
    [ -n "$pbin" ] && cp "$pbin" "$out/libpsiphon_core.so" && chmod 0755 "$out/libpsiphon_core.so"
  fi
}
fetch_aether_pair "arm64-v8a" "arm64"
fetch_aether_pair "armeabi-v7a" "armv7"
fetch_aether_pair "x86_64" "x86_64"
bash scripts/fetch-native-deps.sh
if [ ! -s "app/src/main/jniLibs/armeabi-v7a/libxray.so" ]; then
  curl -fL --retry 3 -o "$TMP/xray-arm32.zip" "https://github.com/XTLS/Xray-core/releases/download/v26.12.22/Xray-android-arm32-v7a.zip"
  unzip -q -o "$TMP/xray-arm32.zip" xray -d "$TMP/xray32"
  mkdir -p "app/src/main/jniLibs/armeabi-v7a"
  cp "$TMP/xray32/xray" "app/src/main/jniLibs/armeabi-v7a/libxray.so"
  chmod 0755 "app/src/main/jniLibs/armeabi-v7a/libxray.so"
fi
if [ ! -s "app/src/main/jniLibs/arm64-v8a/liblantern_core.so" ]; then
  echo "Fetching Lantern radiance core from official AETHER release APK..."
  curl -fL --retry 3 -o "$TMP/release.apk" "https://github.com/hernlord-web/AETHER-AI-CONTROL-CENTER/releases/download/v1.0.4/Aether-Universal-v1.0.4.apk"
  for abi in arm64-v8a armeabi-v7a x86_64; do
    unzip -q -o "$TMP/release.apk" "lib/$abi/liblantern_core.so" -d "$TMP/lantern-ex"
    mkdir -p "app/src/main/jniLibs/$abi"
    cp "$TMP/lantern-ex/lib/$abi/liblantern_core.so" "app/src/main/jniLibs/$abi/liblantern_core.so"
    chmod 0755 "app/src/main/jniLibs/$abi/liblantern_core.so"
  done
fi
echo "All engine binaries ready in app/src/main/jniLibs/."
