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

fetch_xray "arm64-v8a" "Xray-android-arm64-v8a.zip" "$ARM64_ZIP_SHA256"
fetch_xray "x86_64" "Xray-android-amd64.zip" "$AMD64_ZIP_SHA256"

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
