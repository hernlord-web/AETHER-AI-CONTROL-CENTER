## AETHER AI Control Center v1.0.0

Native Android AI Control Center — Kotlin, Jetpack Compose, MVVM, Room, local llama.cpp GGUF inference, Telegram/Discord/YouTube bots, scoped RAG memory, sequential approval queue, Smart Web Monitor (WebView + JS DOM selector), V2Ray/Xray subscriptions + real Xray-core + TUN VPN via hev-socks5-tunnel, and Zero Trust RBAC.

### APK Artifacts

- **`Aether-Debug.apk`** — Signed with the standard Android Debug key and **directly installable** on Android 8.0+ (`minSdk 26`, `arm64-v8a` & `x86_64`). Recommended for immediate testing when release keystore CI secrets are not set.
- **`Aether-Release.apk`** — Production-signed release build (present when `KEYSTORE_BASE64` repository secret is configured; signed locally with RSA-4096 key, 16 KB page-aligned).
- **`Aether-Release-Unsigned.apk`** — Present instead when `KEYSTORE_BASE64` is not configured in GitHub Actions secrets. Sign with `apksigner` before installing.
- **`AETHER-AI-CONTROL-CENTER-Source.zip` / `.tar.gz`** — Complete buildable source archive for this release commit.

### Verification

Every APK in this release is built from the tagged commit by GitHub Actions **after running the full JVM + Robolectric unit test suite (42 tests)** and `lintVitalRelease`. Native binaries included in each APK:
- `libaether-llama.so` (llama.cpp `v1.2.0`, CPU)
- `libxray.so` (official Xray-core `v26.12.22`, SHA-256 verified download)
- `libhev-socks5-tunnel.so` (hev-socks5-tunnel `c6e9857` + hev TUN bridge)

### Build from source

See `README.md` — run `./scripts/fetch-native-deps.sh` (verifies Xray + wrapper JAR SHA-256), set JDK 17 and SDK 35 / NDK `27.0.12077973`, then `bash ./gradlew :app:assembleDebug :app:assembleRelease`.
