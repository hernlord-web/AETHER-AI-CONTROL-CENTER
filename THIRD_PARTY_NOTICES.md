# Third-Party Notices

AETHER AI CONTROL CENTER incorporates or bundles components under their respective open-source licenses. Project-specific code is licensed under Apache-2.0.

## Native / Bundled Components

1. **llama.cpp** (`ggml-org/llama.cpp`, tag `v1.2.0`, commit `7b923e60af99239b876f33c192b736623ab573cf`)
   - License: **MIT License**
   - Copyright (c) 2023-2024 The ggml authors
   - Usage: Local GGUF model loading and CPU token inference via JNI (`app/src/main/cpp/aether_llama.cpp` adapted from official `examples/llava` / `ai_chat.cpp` patterns). Fetched or supplied via `LLAMA_SRC_DIR`.
   - License text: https://github.com/ggml-org/llama.cpp/blob/master/LICENSE

2. **hev-socks5-tunnel** (`heiher/hev-socks5-tunnel`, revision `c6e9857`, vendored in `tun2socks/src/main/cpp/hev` with `third-part` submodules)
   - License: **MIT License**
   - Copyright (c) 2022 hev
   - Usage: TUN-to-SOCKS5 userspace tunnel used by `AetherVpnService` to forward system VPN traffic into the local Xray SOCKS5 inbound.

3. **Xray-core** (`XTLS/Xray-core`, release `v26.12.22`, Android binaries `xray` repackaged as `libxray.so`)
   - License: **Mozilla Public License 2.0 (MPL-2.0)**
   - Usage: Unmodified official Android `arm64-v8a` and `amd64` ELF binaries executed as a child process for proxy protocols (VMess, VLESS, Trojan, Shadowsocks, SOCKS, HTTP). Source code available at https://github.com/XTLS/Xray-core (tag `v26.12.22`).
   - License text: https://github.com/XTLS/Xray-core/blob/main/LICENSE

## Android / Kotlin Dependencies (Apache License 2.0 unless noted)

- **Jetpack Compose / Material 3 / Material Icons Extended** — Apache-2.0
- **AndroidX Core KTX, Activity Compose, Lifecycle, Navigation Compose, Room, DataStore, WorkManager, CameraX (`camera-camera2`, `camera-lifecycle`, `camera-view`)** — Apache-2.0
- **Kotlin & kotlinx-coroutines, kotlinx-serialization-json** (`org.jetbrains.kotlinx`) — Apache-2.0
- **OkHttp 4.12.0** (`com.squareup.okhttp3`) — Apache-2.0
- **Jsoup 1.18.3** — MIT License (https://jsoup.org/license)
- **PDFBox-Android 2.0.27.0** (`com.tom-roush:pdfbox-android`, includes Apache PDFBox & SpongyCastle/BouncyCastle-derived crypto pieces per PDFBox notices) — Apache-2.0
- **ZXing Core 3.5.3** (`com.google.zxing:core`) — Apache-2.0

## Testing Dependencies

- **JUnit 4** — Common Public License 1.0 / Eclipse Public License 1.0
- **Robolectric 4.14.1** — MIT License
- **MockWebServer 4.12.0** — Apache-2.0
- **AndroidX Test (core, junit ext, runner, espresso, compose ui-test-junit4)** — Apache-2.0
