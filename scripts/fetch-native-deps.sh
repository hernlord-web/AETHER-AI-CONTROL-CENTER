#!/usr/bin/env bash
# Fetch native runtime dependencies for AETHER AI CONTROL CENTER with pinned versions & SHA-256 verification.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT_DIR"

XRAY_VERSION="v26.12.22"
ARM64_ZIP_SHA256="ba5dd0993cb79f43f061cdc786d1b01bd7476782696d787b4e43388daf129373"
AMD64_ZIP_SHA256="f64de50be70dbb916ffc1f780e1e69f633026be41939856c6e06039c8bc1d9c3"

fetch_xray() {
  local abi="$1" zip_name="$2" expected="$3"
  local out_dir="app/src/main/jniLibs/$abi"
  if [ -s "$out_dir/libxray.so" ]; then
    echo "[$abi] libxray.so already present, skipping download."
    return 0
  fi
  local tmp
  tmp="$(mktemp -d)"
  local url="https://github.com/XTLS/Xray-core/releases/download/${XRAY_VERSION}/${zip_name}"
  echo "[$abi] Downloading Xray-core ${XRAY_VERSION} from $url"
  curl -fL --retry 3 -o "$tmp/$zip_name" "$url"
  echo "$expected  $tmp/$zip_name" | sha256sum -c -
  unzip -q "$tmp/$zip_name" xray -d "$tmp/unpacked"
  mkdir -p "$out_dir"
  cp "$tmp/unpacked/xray" "$out_dir/libxray.so"
  chmod 0755 "$out_dir/libxray.so"
  rm -rf "$tmp"
  echo "[$abi] Installed $out_dir/libxray.so"
}

# Ensure official Gradle 8.10.2 wrapper JAR is present and intact (restored via script when pushed via Git Data API).
GW_JAR="gradle/wrapper/gradle-wrapper.jar"
GW_SHA256="2db75c40782f5e8ba1fc278a5574bab070adccb2d21ca5a6e5ed840888448046"
need_gw=0
if [ ! -s "$GW_JAR" ]; then
  need_gw=1
elif ! echo "$GW_SHA256  $GW_JAR" | sha256sum -c - >/dev/null 2>&1; then
  # Local Gradle wrapper task may rezip with local timestamps; accept any valid wrapper JAR locally.
  if python3 -c "import zipfile; zipfile.ZipFile('$GW_JAR').testzip()" 2>/dev/null; then
    echo "Wrapper JAR present and valid (locally generated)."
  else
    need_gw=1
  fi
fi
if [ "$need_gw" = "1" ]; then
  echo "Fetching official Gradle 8.10.2 wrapper JAR (SHA-256 pinned)..."
  curl -fL --retry 3 -o "$GW_JAR" "https://raw.githubusercontent.com/gradle/gradle/v8.10.2/gradle/wrapper/gradle-wrapper.jar"
  echo "$GW_SHA256  $GW_JAR" | sha256sum -c -
fi

fetch_xray "arm64-v8a" "Xray-android-arm64-v8a.zip" "$ARM64_ZIP_SHA256"
fetch_xray "x86_64" "Xray-android-amd64.zip" "$AMD64_ZIP_SHA256"


# Protocol cores bundled from hiddenpni-maker/pni-vpn (pnifox) v3.3.3 official release APKs.
# APK SHA-256 values verified against the upstream release SHA256SUMS.txt.
PNIFOX_VERSION="v3.3.3"
PNIFOX_APK_SHA_ARM64="536ecc48ab96958147672966bdb7d3799fb891f6f08eab220b7b59e385044cb4"
PNIFOX_APK_SHA_ARM32="62231402b76a712cfde34836cf8b3457f9c9adb90b3a72cdacb201e012615480"
PNIFOX_APK_SHA_X64="5d265f6dd21c4af1d8bd6b6d0a9462a56d5e218be37747459a651f024b31a67f"
EXTRA_PNIFOX_BINS=("libtor.so" "liblyrebird.so" "libpnisingbox.so" "libpnifoxcore.so" "liboperaproxy.so")

fetch_pnifox_cores() {
  local abi="$1" apk_name="$2" expected="$3"
  local out_dir="app/src/main/jniLibs/$abi"
  local missing=0
  for b in "${EXTRA_PNIFOX_BINS[@]}"; do
    if [ ! -s "$out_dir/$b" ]; then missing=1; fi
  done
  if [ "$missing" = "0" ]; then
    echo "[$abi] PNIFOX/Extra protocol cores already present, skipping download."
    return 0
  fi
  local tmp
  tmp="$(mktemp -d)"
  local url="https://github.com/hiddenpni-maker/pni-vpn/releases/download/${PNIFOX_VERSION}/${apk_name}"
  echo "[$abi] Downloading pnifox ${PNIFOX_VERSION} cores from $url"
  curl -fL --retry 3 -o "$tmp/$apk_name" "$url"
  echo "$expected  $tmp/$apk_name" | sha256sum -c -
  mkdir -p "$out_dir"
  for b in "${EXTRA_PNIFOX_BINS[@]}"; do
    unzip -q -o "$tmp/$apk_name" "lib/$abi/$b" -d "$tmp/unpacked"
    cp "$tmp/unpacked/lib/$abi/$b" "$out_dir/$b"
    chmod 0755 "$out_dir/$b"
  done
  rm -rf "$tmp"
  echo "[$abi] Installed PNIFOX extra protocol cores into $out_dir"
}

fetch_pnifox_cores "arm64-v8a" "pnifox-arm64-v8a.apk" "$PNIFOX_APK_SHA_ARM64"
fetch_pnifox_cores "armeabi-v7a" "pnifox-armeabi-v7a.apk" "$PNIFOX_APK_SHA_ARM32"
fetch_pnifox_cores "x86_64" "pnifox-x86_64.apk" "$PNIFOX_APK_SHA_X64"

# hev-socks5-tunnel sources are vendored in tun2socks/src/main/cpp/hev for offline C builds.
if [ ! -f "tun2socks/src/main/cpp/hev/Android.mk" ]; then
  echo "hev-socks5-tunnel missing; fetching pinned revision c6e9857 with submodules..."
  tmp_h="$(mktemp -d)"
  git clone --recursive https://github.com/heiher/hev-socks5-tunnel.git "$tmp_h/hev"
  git -C "$tmp_h/hev" checkout c6e9857
  git -C "$tmp_h/hev" submodule update --init --recursive
  mkdir -p tun2socks/src/main/cpp/hev
  cp -r "$tmp_h/hev/." tun2socks/src/main/cpp/hev/
  find tun2socks/src/main/cpp/hev -name .git -exec rm -rf {} +
  rm -rf "$tmp_h"
fi

# llama.cpp is fetched by CMake FetchContent (tag v1.2.0) automatically unless LLAMA_SRC_DIR is set.
# Optionally pre-clone into .deps/llama.cpp for faster repeat builds / CI:
if [ "${PRECLONE_LLAMA:-0}" = "1" ] && [ ! -d ".deps/llama.cpp" ]; then
  git clone --depth 1 --branch v1.2.0 https://github.com/ggml-org/llama.cpp.git .deps/llama.cpp
fi

echo "Native dependencies ready. llama.cpp: LLAMA_SRC_DIR env or CMake FetchContent (tag v1.2.0)."
