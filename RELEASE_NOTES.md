## AETHER AI Control Center v1.0.0

Native Android AI Control Center — Kotlin, Jetpack Compose, MVVM, Room, local llama.cpp GGUF inference, Telegram/Discord/YouTube bots, scoped RAG memory, sequential approval queue, Smart Web Monitor (WebView + JS DOM selector), V2Ray/Xray subscriptions + real Xray-core + TUN VPN via hev-socks5-tunnel, and Zero Trust RBAC.

### Ready-to-install APKs

**Immediate download (production-signed & verified builds from the delivery pipeline):**
- **Production-signed Release APK** (RSA-4096 signed, zip-wrapped for Library download — unzip to get `Aether-Release.apk`, 16 KB aligned, package `com.aether.controlcenter`): https://www.workbuddy.ai/space/d/tKbHW5Z1cwoaRh9EcqbBi4
- **Debug APK** (zip-wrapped — unzip to get `Aether-Debug.apk`): https://www.workbuddy.ai/space/d/Fl9Jek1eb1shEUgvw6lLUT

**GitHub Actions attached assets below (built and tested from this tag/commit):**
- `Aether-Debug.apk` — Signed with the Android Debug key and **directly installable** on Android 8.0+ (`minSdk 26`, `arm64-v8a` & `x86_64`).
- `Aether-Release.apk` (or `Aether-Release-Unsigned.apk` when `KEYSTORE_BASE64` Actions secret is not configured). Add `KEYSTORE_BASE64` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD` secrets in Settings → Secrets and variables → Actions to sign release builds in CI with your release key.

### Verification
GitHub Actions runs the full **42-test** JVM + Robolectric suite and `lintVitalRelease` before building these APKs. Each APK bundles:
- `libaether-llama.so` (llama.cpp `v1.2.0`, CPU backend)
- `libxray.so` (official Xray-core `v26.12.22`, SHA-256 verified download)
- `libhev-socks5-tunnel.so` (hev-socks5-tunnel `c6e9857` + TUN bridge)

### Installation
Android 8.0+ (`arm64-v8a` or `x86_64`). Do not install Debug and Release directly over each other (different signing certificates); run `adb uninstall com.aether.controlcenter` first when switching.

### Build from source
Run `./scripts/fetch-native-deps.sh` (verifies Xray and Gradle wrapper JAR SHA-256 hashes), set JDK 17 and Android SDK 35 / NDK `27.0.12077973` / CMake `3.22.1`, then `bash ./gradlew :app:assembleDebug :app:assembleRelease`.
