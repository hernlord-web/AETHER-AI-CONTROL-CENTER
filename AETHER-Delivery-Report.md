# AETHER AI CONTROL CENTER — Final Delivery Report

**Date:** 2026-12-25
**Package:** `com.aether.controlcenter`
**Version:** `1.0.0` (`versionCode = 1`; Debug build reports `1.0.0-debug`)
**SDK levels:** `minSdk 26`, `targetSdk 35`, `compileSdk 35`
**ABIs packaged:** `arm64-v8a`, `x86_64`

---

## Executive Summary

AETHER AI CONTROL CENTER was built as a real native Android Kotlin / Jetpack Compose / MVVM / Room application, not a visual-only mockup. The native layer (`libaether-llama.so` from llama.cpp, `libhev-socks5-tunnel.so` from hev-socks5-tunnel, and official Xray-core `v26.12.22` binaries as `libxray.so`) is compiled/packaged for both ABIs and verified inside the APKs. Two installable APK files were built and cryptographically verified. Automated tests (**42 tests in 12 test classes, 0 failures, 0 errors, 0 skipped**) ran and passed locally; instrumentation UI tests were compiled but **could not be executed** because this build environment has no emulator/KVM or physical device.

**Honesty note on GitHub delivery:** This environment is **not authenticated to GitHub** (`gh` CLI is not logged in and no GitHub token exists). In compliance with Part 27 ("Do not claim that a repository exists until it has actually been created and published"), **no public GitHub repository or GitHub Release link is claimed**. A complete local Git repository with a clean commit (no secrets/keystores staged), CI workflow and tag-based GitHub Release automation is included so it can be published with one push from an authenticated account.

---

## 1. Complete Source Code

- **Source archive:** `/workspace/AETHER-AI-CONTROL-CENTER-Source.zip` (root folder inside zip: `AETHER-AI-CONTROL-CENTER/`)
- **Working project directory:** `/workspace/AETHER-AI-CONTROL-CENTER` (also contains a committed local Git repository on branch `main`)
- **Included in the ZIP:**
  - Complete Kotlin/Java application source, 15 screens, ViewModels, MVVM services, `tun2socks` NDK library module and JNI C++ bridge (`app/src/main/cpp/aether_llama.cpp`, `CMakeLists.txt`).
  - Database definitions (17 Room entities, DAOs, `AetherDatabase`) and exported Room schemas in `app/schemas/`.
  - Tests: pure JVM tests, MockWebServer HTTP tests, Robolectric Room/service integration tests, and Compose instrumented tests in `app/src/androidTest/`.
  - Native dependencies for offline native builds: official Xray `libxray.so` binaries (`app/src/main/jniLibs/*/libxray.so`) and vendored `hev-socks5-tunnel` C sources + submodules (`tun2socks/src/main/cpp/hev/`, nested `.git` metadata removed). `llama.cpp` is cloned automatically by CMake `FetchContent` (`v1.2.0`) or via `LLAMA_SRC_DIR`.
  - `scripts/fetch-native-deps.sh`, `.github/workflows/android.yml`, Gradle wrapper (`gradlew`, `gradlew.bat`, wrapper JAR), `README.md`, `LICENSE` (Apache-2.0), `THIRD_PARTY_NOTICES.md`, `.gitignore`.
- **Deliberately excluded from ZIP/repo:** `build/` directories, `.gradle/`, `.kotlin/`, `.cxx/`, `local.properties`, `keystore.properties`, any `.keystore`/`.jks` files and `.git/` metadata.

---

## 2. Debug APK (Installable)

- **File:** `/workspace/Aether-Debug.apk`
- **Exact size:** `76,745,340` bytes (~73.2 MiB)
- **SHA-256:** `d9aa976a4e4e7a0bd0a48027d50a73664421000d746e5a16f96e8d66cf5cbc05`
- **Package / version:** `com.aether.controlcenter`, `versionCode='1'`, `versionName='1.0.0-debug'`
- **Signature verification (`apksigner verify`):** Verified with Android Debug key (`CN=Android Debug`, SHA-256 `56fe4fc90627a274732bf742182244ad1a1755b22a7184860822886f83be487b`).
- **Launchable activity verified by `aapt dump badging`:** `com.aether.controlcenter.MainActivity`.

---

## 3. Release APK (Signed)

- **File:** `/workspace/Aether-Release.apk`
- **Exact size:** `58,488,571` bytes (~55.8 MiB)
- **SHA-256:** `21c6186c4fae26c6d55667760a9cb5345d665ed9841a9a2da272d1896cbb72a5`
- **Package / version:** `com.aether.controlcenter`, `versionCode='1'`, `versionName='1.0.0'`
- **Signature verification (`apksigner verify -v --print-certs`):**
  - `Verified using v2 scheme (APK Signature Scheme v2): true` (APK installed on API 26+ is compatible with v2 signatures)
  - Certificate DN: `CN=AETHER AI Control Center, OU=Mobile Engineering, O=AETHER, L=Local, ST=Local, C=US`
  - Key: RSA 4096-bit; Keystore type: PKCS12, alias `aether`, validity ~30 years
  - Certificate SHA-256: `bf38c5c010da922e559b168acaf904d7cbb62971249873c1571be79c9c170eba`
- **16 KB page-size alignment:** Verified with `zipalign -c -P 16 -v 4` → `Verification succesful` (native `libaether-llama.so` also linked with `-Wl,-z,max-page-size=16384`).
- **Packaging mode for executables:** `extractNativeLibs="true"` + `jniLibs.useLegacyPackaging=true` ensures `libxray.so` is extracted to `nativeLibraryDir` with executable bits rather than memory-mapped directly from the read-only APK.
- **Release signing credentials delivery:** Because `keystore.properties` and keystore files must never be inside the source repo/ZIP, the keystore and its passwords are packaged separately in **`/workspace/Aether-Release-Signing.zip`**.
  - **SECURITY WARNING:** Store this signing archive securely offline. Anyone with this keystore + password can sign updates under your app's identity. Change the keystore password after taking custody if desired (and update your own `keystore.properties` accordingly).

---

## 4. GitHub Repository Link

**Not created online — environment is not authenticated to GitHub.**

- Verification: `gh auth status` shows no logged-in GitHub account; no `GITHUB_TOKEN` or GitHub credentials exist in this sandbox. Creating a real public repo requires your GitHub account/authorization.
- **What was prepared locally instead:**
  - Local Git repository at `/workspace/AETHER-AI-CONTROL-CENTER` (`git init -b main`, initial commit on `main`).
  - Pre-commit secret check performed: `.gitignore` excludes `keystore.properties`, `local.properties`, `*.keystore`, `*.jks`, build folders and `.deps/`. `libxray.so` is also gitignored in Git and restored via `scripts/fetch-native-deps.sh`.
  - Complete CI workflow at `.github/workflows/android.yml`.
- **Exact steps to publish to your GitHub account:**

```bash
cd AETHER-AI-CONTROL-CENTER
gh auth login   # authenticate with your GitHub account
gh repo create AETHER-AI-CONTROL-CENTER --private --source=. --remote=origin --push
# (or use --public if desired — the repo contains NO keystores, tokens or subscription URLs)
```

- **Optional CI release-signing secrets** (Settings → Secrets and variables → Actions):
  - `KEYSTORE_BASE64`: `base64 -w0 aether-release.keystore`
  - `KEYSTORE_PASSWORD`, `KEY_ALIAS` (`aether`), `KEY_PASSWORD`
  - When `KEYSTORE_BASE64` is set, CI signs `release`; otherwise CI builds an unsigned release APK and clearly labels the artifact `Aether-Release-Unsigned.apk`.

---

## 5. GitHub Release Link

**Not created online** (depends on GitHub repository creation above, which is not authenticated).

- Local APK deliverables above serve as the downloadable APK artifacts for this delivery.
- **Automated GitHub Releases on tags:** Once pushed to GitHub, pushing a version tag triggers `.github/workflows/android.yml` to run tests, build & verify APKs, sign if secrets are configured, create source archives (`git archive` ZIP + TAR.GZ), create a GitHub Release via `softprops/action-gh-release@v2` and attach all APKs + source archives.
  ```bash
  git tag v1.0.0
  git push origin v1.0.0
  ```

---

## 6. Build Instructions

### Toolchain required
- JDK **17** (set `JAVA_HOME` explicitly; system Java 20 fails with AGP 8.7.3)
- Android SDK Platform `android-35`, Build-Tools `35.0.0`
- NDK `27.0.12077973`, CMake `3.22.1` (+ Ninja inside SDK CMake)

### Build from the delivered Source ZIP

```bash
unzip AETHER-AI-CONTROL-CENTER-Source.zip
cd AETHER-AI-CONTROL-CENTER
export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64   # adjust to your JDK 17
export ANDROID_HOME=$HOME/Android/Sdk               # adjust to your SDK
echo "sdk.dir=$ANDROID_HOME" > local.properties

# llama.cpp: either let CMake FetchContent clone tag v1.2.0 automatically (default)
# OR pre-clone once and point LLAMA_SRC_DIR at it (much faster incremental builds):
# git clone --depth 1 --branch v1.2.0 https://github.com/ggml-org/llama.cpp.git ~/llama.cpp
export LLAMA_SRC_DIR=~/llama.cpp   # omit to use FetchContent

./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease    # signed automatically when keystore.properties exists
```

**Output paths:** `app/build/outputs/apk/debug/app-debug.apk` and `app/build/outputs/apk/release/app-release.apk`.

### Build from a Git clone

`libxray.so` is excluded from Git to keep repositories lean; run the SHA-256-verifying fetch script once after clone:

```bash
./scripts/fetch-native-deps.sh
./gradlew :app:assembleDebug
```

### Signing setup (`keystore.properties`)

`app/build.gradle.kts` reads `keystore.properties` in the project root when present (gitignored):
```properties
storeFile=/absolute/path/to/aether-release.keystore
storePassword=<store password>
keyAlias=aether
keyPassword=<key password>
```
See `Aether-Release-Signing.zip` (`SIGNING-README.txt` inside) for the exact credentials of the delivered release keystore.

### Low-memory machine tips (verified in this build)
Set `CMAKE_BUILD_PARALLEL_LEVEL=3` and pass `--max-workers=3 -Dorg.gradle.jvmargs="-Xmx2560m -Dfile.encoding=UTF-8" -Pkotlin.compiler.execution.strategy=in-process`. Run `assembleDebug` and `assembleRelease` sequentially (concurrent multi-ABI llama.cpp C++ compilations can exceed 8 GB RAM without swap). CI workflow uses these bounded settings.

### Build commands actually executed in this delivery environment
- `./gradlew :app:testDebugUnitTest` → **BUILD SUCCESSFUL** (42 tests passed)
- `./gradlew :app:assembleDebug :app:compileDebugAndroidTestKotlin` → **BUILD SUCCESSFUL**
- `./gradlew :app:assembleRelease` (with release keystore signing) → **BUILD SUCCESSFUL** (including `lintVitalRelease`)

---

## 7. Installation Instructions

Debug and Release share package name `com.aether.controlcenter` and use different signing certificates. **Do not install one directly over the other** (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`); uninstall first (this clears app data):

```bash
# Debug install (fresh or same debug key)
adb install -r Aether-Debug.apk

# Or Release install on a clean device / after removing debug build
adb uninstall com.aether.controlcenter
adb install Aether-Release.apk
```

Runtime first-use checklist:
1. Launch **AETHER AI**. On Android 13+ approve notification permission if prompted (optional).
2. **Local AI model:** Open **Model Library** (More → Model Library, or Dashboard → Model Library) → **Import GGUF** → pick a `.gguf` model. Header architecture, quantization, tensor count and parameter label are parsed and validated; insufficient free storage is rejected before copying. Tap **Load Model**, then open **AI Studio** and **Run via Queue**. Default context/threads can be edited per model.
3. **Automation (Telegram/Discord/YouTube):** Configure bots in **Bot Manager**, tap **Test Connection**, toggle bots active, then tap **Start Background Service** (runs a `specialUse` foreground service with an ongoing notification and Stop action). Messages arrive in **Connections** and **Queue Management**.
4. **Web Monitor:** Open **Web Monitor → Integrated Browser**, load a URL, tap **Select Area**, tap/hover an element on the page, then use `CHOOSE THIS`, `EXPAND SELECTION`, or `INCLUDE SIMILAR ELEMENTS` (opens preview dialog before commit). Tap **Add monitoring target** to save, then **Check Now**. `Check via Browser DOM` evaluates selectors on the live JavaScript-rendered WebView DOM.
5. **VPN:** Grant notification permission, import subscription/proxy servers, then **Network Manager → Aether VPN** → **Connect Provider** (Android system VPN consent dialog appears once; a "Grant System VPN Permission" button is provided). Connection is reported only after Xray starts, local SOCKS5 is listening, HTTPS reachability is verified through it, and the hev TUN tunnel reports running.

---

## 8. Required API Configuration

| Integration | External configuration required | App behavior & failure modes |
|---|---|---|
| Local GGUF inference | A `.gguf` model file downloaded from a model hub (e.g., Qwen/Llama/SmolLM GGUF, Q4_K_M recommended for phones) | No model is bundled (keeps APK size bounded). Without a loaded model, generation tasks fail cleanly with real engine state errors. |
| Telegram Bot API | Create bot via `@BotFather`, copy Bot Token | Official `getMe`, `getUpdates` long poll, `sendMessage` chunked at 4000 chars. Tokens encrypted with Keystore AES-256-GCM. Network/API errors redact token. |
| Discord Bot API + Gateway | Bot Token from Discord Developer Portal; enable Privileged **Message Content Intent**; invite via OAuth2 `bot` scope with View Channel / Send Messages / Read Message History | Official REST v10 + Gateway WebSocket v10 (intents `33281`). Gateway close code `4014` surfaces explicit error telling user to enable Message Content Intent. |
| YouTube Data API v3 | Google Cloud project → enable YouTube Data API v3 → OAuth 2.0 Client ID (Mobile/Desktop) → consent screen configured | OAuth 2.0 PKCE (S256) with browser flow and `aether://oauth/youtube` redirect; `code` exchange + refresh token rotation with mutex lock. Syncs comments on manual Fetch Comments or every 5 min while active. All YouTube replies require manual approval (`WAITING_APPROVAL`) and publish via `comments.insert` only after approval. Google quota errors surface verbatim. |
| V2Ray/Xray subscriptions & servers | Valid subscription URL (`http`/`https`) or `vmess://`, `vless://`, `trojan://`, `ss://`, `socks5://`/`socks://`, `http://` links | Subscription URL encrypted at rest; initial fetch failure rolls back (no fake empty subscription); failed refresh preserves previous server list. |
| MASQUE | A separate local MASQUE client running on device exposing a SOCKS5 endpoint (e.g. `127.0.0.1:1088`) | Aether connects to that SOCKS5 gateway and verifies a real HTTPS `generate_204` request through it. MASQUE client itself is not bundled. |
| Zero Trust mTLS | HTTPS endpoint requiring client certificate auth + client `.p12` / `.pfx` PKCS#12 file and password | Performs real `SSLContext` mTLS handshake, reports negotiated TLS version/cipher and device screen-lock status. Explicitly labeled app-layer auth, not a VPN. |

---

## 9. Dependency List

### Build plugins & SDK
- Android Gradle Plugin (`com.android.application`, `com.android.library`) **8.7.3**
- Kotlin **2.0.21** (`kotlin-android`, `kotlin-plugin-compose`, `kotlin-plugin-serialization`)
- KSP (`com.google.devtools.ksp`) **2.0.21-1.0.28**
- Compose BOM **2024.12.01**
- Gradle wrapper **8.10.2**; Java/JVM target **17**

### Native components
- **llama.cpp** tag `v1.2.0` (`7b923e60af99239b876f33c192b736623ab573cf`) — MIT — `libllama`, `libllama-common` statically linked into `libaether-llama.so` (CPU backend: `GGML_OPENMP=OFF`, `GGML_BACKEND_DL=OFF`, `GGML_LLAMAFILE=OFF`, `BUILD_SHARED_LIBS=OFF`).
- **Xray-core** `v26.12.22` — MPL-2.0 — official release archives SHA-256 verified:
  - arm64 zip: `ba5dd0993cb79f43f061cdc786d1b01bd7476782696d787b4e43388daf129373`
  - amd64 zip: `f64de50be70dbb916ffc1f780e1e69f633026be41939856c6e06039c8bc1d9c3`
- **hev-socks5-tunnel** revision `c6e9857` (+ submodules `lwip`, `yaml`, `hev-task-system`) — MIT — built with `ndk-build` (`Android.mk`) with `TProxy*` JNI bridge for `com.aether.controlcenter.network.HevJniBridge`.

### Maven / AndroidX / third-party libraries
- `androidx.core:core-ktx:1.15.0`
- `androidx.activity:activity-compose:1.9.3`
- `androidx.lifecycle:lifecycle-runtime-ktx:2.8.7`, `lifecycle-viewmodel-compose:2.8.7`, `lifecycle-service:2.8.7`, `lifecycle-process:2.8.7`
- Compose (`ui`, `ui-graphics`, `ui-tooling-preview`, `material3`, `material-icons-extended`, `ui-tooling` debug, `ui-test-manifest` debug)
- `androidx.navigation:navigation-compose:2.8.5`
- Room `androidx.room:room-runtime:2.6.1`, `room-ktx:2.6.1`, KSP `room-compiler:2.6.1`, test `room-testing:2.6.1`
- `androidx.datastore:datastore-preferences:1.1.1`
- `androidx.work:work-runtime-ktx:2.10.0`
- `org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0`, `kotlinx-serialization-json:1.7.3` (tests: `kotlinx-coroutines-test:1.9.0`)
- `com.squareup.okhttp3:okhttp:4.12.0` (tests: `mockwebserver:4.12.0`)
- `org.jsoup:jsoup:1.18.3` (MIT)
- `com.tom-roush:pdfbox-android:2.0.27.0` (Apache-2.0)
- `com.google.zxing:core:3.5.3` (Apache-2.0)
- CameraX `androidx.camera:camera-camera2:1.3.4`, `camera-lifecycle:1.3.4`, `camera-view:1.3.4`
- Tests: `junit:junit:4.13.2`, `androidx.test:core:1.6.1`, `org.robolectric:robolectric:4.14.1`, instrumented `androidx.test.ext:junit:1.2.1`, `runner:1.6.2`, `espresso-core:3.6.1`, `compose ui-test-junit4`.

Full third-party credits and license URLs are listed in `THIRD_PARTY_NOTICES.md`.

---

## 10. Test Report

### Executed & Passed: Unit, HTTP Mock & Robolectric Integration Tests

- **Command:** `./gradlew :app:testDebugUnitTest`
- **Result:** **42 tests run, 0 failures, 0 errors, 0 skipped — PASS** (12 test classes; XML reports in `app/build/test-results/testDebugUnitTest/`, HTML in `app/build/reports/tests/testDebugUnitTest/`).
- **Runtime:** Robolectric 4.14.1 at SDK 34 + standard JVM (JDK 17). No external API credentials or internet API calls used; all HTTP tests use local `MockWebServer`.

| Test class | Tests cover |
|---|---|
| `SubscriptionParserTest` | VMess base64 JSON, VLESS Reality + flow/pbk/sid/fp, Trojan, Shadowsocks SIP002 & legacy base64, SOCKS5 auth, dedup, invalid ports/URIs, unsupported schemes, secret non-leakage in parser notes |
| `XrayConfigBuilderTest` | Valid JSON client config for all 6 protocols (SOCKS inbound with UDP + private CIDR routing rules), Reality `realitySettings` (`publicKey`, `shortId`, `serverName`) and Vision `flow`, share URI generation, `VpnRouteMath` + 5,000-point brute-force coverage check proving VPN routes exclude loopback & server IP and cover everything else |
| `GgufParserTest` | Synthetic little-endian GGUF v3 binary with string/uint32 metadata + 5,000-element tokenizer array skipped without large allocations, `Q4_K_M` file type & context length mapping; rejection of bad magic and unsupported version |
| `MonitorLogicTest` | All condition operators (price `<500`, `DECREASED_PERCENT`, `AND`/`OR`, case-sensitive & insensitive `REGEX`, invalid regex safe-false), LCS diff add/remove/modify + JSON roundtrip + HTML escaping, `ElementLocator` CSS exact match → ID fallback after class change → honest `found=false` "Target Not Found" when element disappears, price & image URL extraction |
| `KnowledgePureTest` | Chunk size/overlap, vectorizer cosine similarity ranking & Base64 roundtrip, DOCX `word/document.xml` parsing & XML entity unescaping & ZIP stream extraction, `RobotsPolicy` specific-group precedence & longest-pattern allow overrides, `LinkExtractor` script removal / absolute link resolution / `g-recaptcha` refusal, extractive summary |
| `BotProtocolPureTest` | Telegram message splitting ≤4000 chars, token redaction (`sanitizeSecretError`), RFC/S256 PKCE `codeChallenge` (cross-verified with independent SHA-256 implementation), OAuth auth URL parameters & scope |
| `TelegramDiscordYouTubeNetworkTests` (MockWebServer) | Real HTTP calls through `TelegramApi` (`getMe`, `getUpdates` JSON mapping, 2-chunk `sendMessage`, 401 error with **no token leak**, 429 `ApiException` with `retryAfterMs`), `DiscordApi` (Bot auth header, user/guilds/channels parsing, message POST JSON), `YouTubeApi` OAuth code exchange, expired-token automatic refresh with `onCredentialsUpdated` callback, channel list, comment list and reply POST `textOriginal`/`parentId` payloads, selector bridge JSON → `TargetDescriptor` mapping with exclude flags |
| `RoomDaoIntegrationTest` (Robolectric + in-memory Room SQLite) | Model/bot upsert & Flow queries, queue unique `idempotencyKey` `insertIgnore` returning `-1` on duplicate, atomic `claim` returning `1` once and `0` for second claimant, crash recovery semantics, monitor site/target/snapshot DAOs, knowledge doc/chunk scopes |
| `SecurityAndKeystoreTest` (Robolectric) | AES-256-GCM encrypt/decrypt roundtrip via `KeystoreCipher` production code (random IV per ciphertext, `v1:` format, tamper detection throwing exception, `encryptNullable`/`decryptOrNull`, SHA-256, redaction), ZeroTrust PIN lifecycle (short PIN rejected, PBKDF2 hash, OPERATOR lock/unlock, invalid PIN rejected, RBAC permission denial, audit log rows). Note: Robolectric lacks hardware AndroidKeyStore provider, so the test registers an in-memory JCA `AndroidKeyStore` bridge running the real AES-GCM cipher paths; hardware-backed keystore needs a device/emulator. |
| `QueueEngineIntegrationTest` (Robolectric + real `QueueEngine` loop + fake `AIModelEngine`) | Strictly sequential execution with **no overlap** (`maxActive == 1`) and priority order (`priority ASC`), manual approval gate stopping at `WAITING_APPROVAL` without touching `BotManager` (proves no unauthorized external publish), duplicate idempotency, reject → `CANCELLED`, persistent model failure retrying up to `maxRetries` then `FAILED` with real error text, VIEWER role blocked from `enqueueAiPrompt` (no DB row inserted) |
| `ButtonContractManifestTest` | `ButtonCatalog` manifest (≥100 contracts) has unique IDs, non-blank metadata, valid routes, `ActionBus.verifyManifest` against `BC.KNOWN_SERVICES` returns zero errors, all 15 unique `NavDest` routes and drawer contracts |
| `ServiceLayerIntegrationTests` (Robolectric) | `NotificationCenter` history persistence, dedup window suppression, category toggle muting (`delivered=false` while retained in history); `PersonaService` default creation, save, activate, duplicate, delete and assign-to-bot DB persistence; `KnowledgeEngine` **ADMIN scope isolation** (admin secret phrase absent from `forAdmin=false` retrieval and present in `forAdmin=true` admin retrieval), general RAG retrieval & context formatting, negative-TTL expiry & purge; `WebMonitorService` CSS validation rejection, descriptor targets save with exclusion, baseline capture, price-drop `<500` condition match → `CHANGED` + rule-triggered change event + snapshot diff, `Target Not Found` on removed elements (`PARTIAL_NOT_FOUND`) |

### Test findings that caught and fixed real production bugs
Writing and running these tests uncovered and fixed five real defects before final APK builds:
1. **GGUF header buffer size bug:** `GgufParser` allocated a 16-byte buffer for 20 bytes of header fields (`int` version + `long` tensorCount + `long` kvCount), which would cause `BufferUnderflowException` on **every real GGUF import**. Fixed to `ByteBuffer.allocate(20)`.
2. **CIDR route subtraction bug:** `VpnRouteMath.rangeToCidrs` started alignment from `/0` and emitted unmasked start addresses, producing overlapping CIDRs that could re-include excluded server IP/loopback ranges (a TUN routing loop risk). Rewrote block alignment & range clamping and verified with a 5,000-random-IP coverage test.
3. **robots.txt parser delimiter bug:** `RobotsPolicy` checked for `'='` instead of `':'` in `User-agent: …` / `Disallow: …` lines, causing robots.txt rules to be silently skipped. Fixed to parse `:` — affects both Link Intelligence and Web Monitor.
4. **Queue crash-recovery order & RBAC check order:** `recoverOnStart()` called `failUnrecoverableInterrupted()` before `recoverInterrupted()` (marking all interrupted tasks failed instead of requeuing retryable ones); and `enqueueAiPrompt` inserted into Room before calling `zeroTrust.authorize`. Fixed both orders (`AppGraph` now also calls `recoverOnStart()`).
5. **Reality/SOCKS builder edge cases & API error redaction:** Made `buildStreamSettings` robust for `PlainServer.security == "reality"/"tls"` even if `transportSecurity` key is absent and support `username` in `extraJson` for SOCKS/HTTP; trimmed trailing `/` on configurable Discord base URL; redacted tokens in non-2xx Telegram/Discord API error messages.

### Compiled Instrumented UI Tests (Not Executed — No Emulator/Device)
- File: `app/src/androidTest/java/com/aether/controlcenter/NavigationSmokeTest.kt`
- Compiles cleanly via `:app:compileDebugAndroidTestKotlin` (verified BUILD SUCCESSFUL in this environment).
- Covers: bottom navigation Dashboard ↔ AI Studio (`btn_studio_generate` visible) and More → drawer → Network Manager navigation (`btn_net_connect_provider` visible).
- **Why not run:** This VM has no `/dev/kvm`, no Android system image emulator booted, and no `adb` physical device connected (`adb devices` empty). Run on your machine with `./gradlew connectedDebugAndroidTest` after starting an emulator or connecting a phone.

### Static APK Verification Performed
- `aapt dump badging` on both APKs: package `com.aether.controlcenter`, `versionCode='1'`, `minSdkVersion 26` (`sdkVersion:'26'`), `targetSdkVersion:'35'`, launchable activity `com.aether.controlcenter.MainActivity`, label `AETHER AI`. Permission list matches declared manifest permissions (`INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `WAKE_LOCK`, `VIBRATE`, `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `FOREGROUND_SERVICE_SPECIAL_USE`, `RECEIVE_BOOT_COMPLETED`, `CAMERA`).
- `apksigner verify --print-certs`: Debug verified with Android Debug key; Release verified with v2 signature and release certificate SHA-256 `bf38c5c010da922e559b168acaf904d7cbb62971249873c1571be79c9c170eba`.
- `zipalign -c -P 16 -v 4`: passed 16 KB page alignment verification on Release APK.
- `unzip -l` native library check confirmed for **both** `lib/arm64-v8a/` and `lib/x86_64/`:
  - `libaether-llama.so` (stripped: `9,853,928` bytes arm64, `10,810,376` bytes x86_64)
  - `libhev-socks5-tunnel.so` (~344 KB / ~350 KB)
  - `libxray.so` (`34,791,768` / `37,520,664` bytes — compressed inside APK thanks to legacy packaging, extracted executable at install)

### Performance & Memory Measurement Notes
- APK package sizes: Debug **76.7 MB**, Release **58.5 MB** (dominated by the two unmodified official Xray binaries and two llama.cpp native libraries).
- Runtime RAM and throughput instrumentation is built into `LlamaCppModelEngine`: process RSS is read from `/proc/self/status` (`VmRSS`) and displayed live on Dashboard; tokens generated and elapsed generation ms are measured and shown as tok/s in AI Studio/Dashboard.
- **Honest limitation:** Actual on-device GGUF tokens/sec, model RAM footprint and VPN throughput could **not** be benchmarked here because no Android device/emulator was available to run inference on. No benchmark numbers are invented.

### Mapping to Spec Part 24 Test Areas

| Part 24 area | Automated coverage here | Runtime/device note |
|---|---|---|
| GGUF loading | Header parser validation, quant map, corrupt rejection (`GgufParserTest`) | Full native model load in `libaether-llama.so` requires Android runtime + `.gguf` file |
| Model inference | Queue/inference contract & streaming tested with `FakeEngine` / `NoopEngine`; engine singleton & state machine implemented | Native llama token generation untested without device/emulator |
| Telegram connection | Real `TelegramApi` HTTP tested via MockWebServer (`getMe`, `getUpdates`, `sendMessage`, 401/429, redaction) | Live Telegram server requires real bot token |
| Discord connection | Real `DiscordApi` REST tested via MockWebServer; Gateway v10 implementation built | Live Discord gateway & privileged intent require bot token/device |
| YouTube authorization | PKCE S256, auth URL, `exchangeCode`, token refresh, list & reply API calls tested via MockWebServer | Live Google OAuth consent requires OAuth Client ID |
| Sequential queue processing | Real `QueueEngine` loop: sequential non-overlap, priority order, retries, idempotency, crash recovery SQL | Verified |
| Memory management | 7 scopes, TTL expiry/purge tested; in-memory Room persistence verified | Verified |
| Persona assignment | `PersonaService` activate/duplicate/save/delete/`assignToBot` verified in Room | Verified |
| Knowledge retrieval | Vector retrieval, RAG context format and ADMIN pool isolation verified | Uses lexical-hash vectors (not neural embeddings) |
| Link extraction | HTML cleaning, links, title/meta, robots rules, CAPTCHA refusal verified | Live site fetch obeys HTTP/robots outcomes |
| Element selection / Expand / Include similar | Bridge JS implements all actions + undo/redo stack; JSON payload mapping & saving to Room descriptors tested (`parseSelectorPayload` + `addTargetsFromDescriptors`) | Live touch overlay on WebView requires device UI test |
| Change detection / Price monitoring | Baseline → rule-matched price drop → `CHANGED` diff & snapshot → `Target Not Found` verified end-to-end with `WebMonitorService` + Room | Verified |
| Subscription parsing | Broad format matrix & secret hygiene verified | Verified |
| VPN connections / Proxy management | Route math (5,000-IP brute-force), client Xray JSON for 6 protocols, provider status & error contracts; Xray child-process startup and real HTTPS connectivity check implemented | Live TUN/Xray tunnel requires Android device/emulator |
| Notifications | History persistence, dedup, category mute and `delivered` flag verified | OS notification shade posting requires Android target |
| Database persistence | In-memory Room SQLite across 17 tables & Flow queries verified | Verified |
| Navigation | Route manifest test (15 routes) + `NavigationSmokeTest` compiled | Instrumented UI execution pending Android target |
| Button functionality | Button contract manifest integrity & per-item IDs tested; `ActionBus` binding/dispatch used by all custom buttons; in-app Developer Mode live audit & self-test | Full click-through UI test pending Android target |

---

## 11. Known Limitations

1. **No runtime execution on Android device/emulator in this sandbox.** APKs are built, signed and statically verified, and backend/service layers are unit/Robolectric tested, but app launch, UI rendering, native JNI inference, VPN TUN and external bot APIs were not exercised live here. Please test on a physical Android device or emulator before production deployment.
2. **CPU-only local LLM backend.** Vulkan/GPU and OpenMP are disabled for predictable cross-device builds; context size and CPU threads are configurable per model. GGUF models are not bundled.
3. **RAG vector representation is feature-hash lexical-semantic, not neural embeddings.** Uses 128-dim signed unigram+bigram hashing with cosine similarity — fast, offline and private, but semantically weaker than neural embedding models (synonyms expressed with entirely different words score lower). All 7 memory scopes, TTLs and admin isolation are implemented.
4. **Psiphon, Lantern and Shard SDKs are not bundled.** Their providers honestly report `UNAVAILABLE` and throw `UnsupportedOperationException` on connect rather than pretending to tunnel. MASQUE requires an external local MASQUE client exposing SOCKS5; Zero Trust mTLS is application-layer mTLS, not a full-device VPN.
5. **Background scheduling floor on Android.** WorkManager periodic tasks cannot run more often than every 15 minutes. Site/target intervals `< 15` minutes take effect while the app is in the foreground; background polling uses WorkManager (and the foreground automation service for bot loops). Aggressive OEM battery savers (Xiaomi/Oppo/Samsung battery restrictions) can still suspend background work unless the app is whitelisted by the user.
6. **External platform requirements outside app control.** Discord requires manual enablement of the privileged Message Content Intent (otherwise gateway closes with `4014`). YouTube requires an OAuth Client ID configured by the user in Google Cloud, and YouTube Data API v3 has daily quota limits; Google OAuth app in "Testing" mode issues 7-day refresh tokens until published. Telegram MTProto `tg://` proxy links are TCP-reachability tested and opened in the Telegram app rather than routed inside Aether (MTProto proxying inside Aether requires Telegram client internals; SOCKS5 Telegram proxy is verified directly).
7. **Release build is not code-minified.** `isMinifyEnabled = false` and `isShrinkResources = false` for release to avoid R8/ProGuard issues with JNI callbacks and kotlinx-serialization at delivery time. APK size is primarily native Xray & llama binaries; CPU instructions are limited to `arm64-v8a` and `x86_64` (32-bit `armeabi-v7a` not included).
8. **Hardware AndroidKeyStore and Camera/QR scan not exercised here.** Verified cryptographically via software AES-GCM bridge in Robolectric; CameraX QR scanner has a manual QR-text paste fallback if camera permission/hardware is absent. QR images from local gallery are decodable via `SubscriptionService.decodeQrFromBitmap`.
9. **Same applicationId for Debug and Release.** Both use `com.aether.controlcenter` (spec package requirement), so switching between debug- and release-signed APKs on one device requires `adb uninstall` first (losing local app data).
10. **GitHub repository and GitHub Release not published online.** Requires your authenticated GitHub credentials (see sections 4 and 5 for exact one-command steps and automated CI release publishing).

---

## 12. Implemented Feature List

### Core platform & persistence
- MVVM architecture with a central `AppGraph` service container, ViewModel factories per navigation back-stack entry, Kotlin Coroutines/Flows and Room (`version = 1`, 17 tables, exported JSON schemas in `app/schemas/`).
- 15 destinations wired through Navigation Compose (`NavHost`), `ModalNavigationDrawer` (15 drawer contracts with exact per-route IDs and `testTag`s), reusable bottom navigation and top app bar with live unread badge and back handling for secondary routes.
- Light, Dark and System theme support persisted in Preferences DataStore using the specified dark teal palette (`#101216`, `#191D24`, `#222833`, `#19C6B3`, `#5599FF`, `#38C98B`, `#F2A65A`, `#E46C75`).
- Global snackbar bus (`ToastBus`) connected to services/ViewModels so every action reports real success or real exception messages.
- Button Contract architecture: `ButtonContract`, `ActionSpec`, `ActionBus` dispatch + click counters & dispatch log, `ButtonCatalog` with drawer contracts and dynamic per-item IDs (`forItem`) and `verifyManifest` audit.

### Local AI & Personas
- GGUF v2/v3 metadata parser (architecture, name, size label, file-type → quant name, context length, block count, large-array skipping, 64MB metadata window cap).
- Model Manager with SAF import (`OpenDocument`), StatFs free-space check before copying, `.part` temporary file cleanup on failure, GGUF header validation on import, path import, context (512–32768) and threads (1–16) config save, load/unload/delete and status persistence in Room.
- `libaether-llama.so` JNI bridge (adapted from llama.cpp `ai_chat.cpp` template with `nativeInit`, `nativeLoad`, `nativePrepare`, system/user prompt processing, token-by-token `nativeGenerateNextToken` with stop limit, `nativeResetConversation`, `nativeUnload`, `nativeShutdown`). Lazy library load; KV conversation reset between independent prompts so different bots/users don't leak context; single-thread serialized inference dispatcher; cancellation support.
- AI Studio with streaming tokens over `tokenStream` SharedFlow from the persistent queue (`enqueueAiPrompt`), persona/system-prompt selection, cancel and clear, device memory info display.
- Personas CRUD, default persona creation, activate, duplicate, assign to bot, toggle persona/bot knowledge permissions, live model preview with RAG context injection.

### Bots, Connections & Approvals
- Telegram official Bot API client (getMe, getUpdates long poll with allowed_updates message, 4000-char message splitting, chat title/user parsing, allowed-chat whitelist & blocked-user filters, bot `status`/`lastError` tracking).
- Discord REST v10 (user, guilds, guild text/announcement channel listing, message send with mention suppression and 1900-char chunking) + Gateway WebSocket v10 (HELLO → heartbeat interval, Identify with intents 1+512+32768 = 33281, sequence number tracking, READY/RESUMED, MESSAGE_CREATE filtering bot authors, reconnect backoff and explicit 4014 handling).
- YouTube OAuth PKCE (S256, 48-byte random verifier), custom tab/browser URL launch, `aether://oauth/youtube` deep-link handling (`MainActivity` → `DeepLinkBus` → `BotViewModel.handleDeepLink` + exchange dialog), manual code paste fallback, token refresh mutex, channels lookup, comment sync via `commentThreads.list`, replies via `comments.insert` with mandatory approval by default.
- Unified Connections screen showing per-platform status, conversations, stored message history review, manual reply (`APPROVE_PUBLISH` permission) and AI draft generation enqueued into the sequential queue.
- `BotManager` encrypted secret storage (tokens and OAuth credential bundles JSON-encrypted via Keystore), test/toggle/delete/update flags, automation runtime state, `AutomationForegroundService` (`specialUse` FGS with Stop action notification).

### Sequential Queue & Automation
- Room-backed queue with unique `idempotencyKey` (`INSERT IGNORE`), single-consumer loop (`Dispatchers.Default`, concurrency 1), priorities (`ORDER BY priority ASC, createdAt ASC`; Telegram 5, Discord 10, YouTube 20 defaults, AI Studio priority 2), atomic `claim` (`status IN ('PENDING','APPROVED')`), configurable timeout (`withTimeoutOrNull`), retry count & `maxRetries` with backoff, `PENDING`/`PROCESSING`/`COMPLETED`/`FAILED`/`CANCELLED`/`WAITING_APPROVAL`/`PAUSED`/`APPROVED` states.
- Approval workflow: drafts saved to `result` in `WAITING_APPROVAL` with notification and dedup key; Approve supports edited text, stores `approved: true` in `extraJson` and transitions to `APPROVED` for publication by `BotManager.publishTaskReply`; Reject marks `CANCELLED`. Only after publication success is status set to `COMPLETED`.
- Pause/resume queue, per-task retry/cancel, manual test task enqueue, crash recovery on startup (`recoverInterrupted` then `failUnrecoverableInterrupted`), WorkManager `QueueDrainWorker` for periodic background drain (`runUntilIdle`).

### Memory, Knowledge & Link Intelligence
- 7 isolated `MemoryScope`s (`SHORT_TERM` 24h TTL, `LONG_TERM` no expiry, `CONVERSATION` 7d, `PERSONA`, `BOT`, `ADMIN`, `TASK_CONTEXT` 2h), custom TTL support, purge expired docs & chunks (`KnowledgeMaintenanceWorker` daily).
- PDF extraction (PDFBox-Android with `PDFBoxResourceLoader.init`), DOCX extraction via ZIP stream + Word XML paragraph parsing & entity decoding, TXT/Markdown/notes import via SAF with persistable URI permission.
- Scoped retrieval never mixes `ADMIN` knowledge into bot or standard RAG pools (`forAdmin=false` everywhere in `QueueEngine` generation; `KnowledgeViewModel` requires `READ_ADMIN_KNOWLEDGE` and ADMIN scope to include admin pool).
- Link Intelligence fetches with polite user agent, checks robots.txt (RFC 9309 longest-match allow/disallow and specific-agent groups, 15-min cache in Web Monitor), strips scripts/styles/navigation, extracts metadata/links/body, refuses `g-recaptcha`, `cf-chl-`, `cf-turnstile` challenge pages and non-2xx pages (401/403 never bypassed), extractive summary, immediate save or queued summary via `LINK_SUMMARY` queue tasks.

### Smart Web Monitor
- Integrated WebView with JS & DOM storage enabled, cookies enabled, back/forward/reload/load URL, desktop-mode UA & viewport toggle, progress bar, error banner, lifecycle resume/pause and safe WebView destruction on dispose.
- `selector_bridge.js` overlay (`#__aether_overlay` with `pointer-events:none`, never mutates page elements' attributes or styles): hover highlight, tap selection callback to Android `@JavascriptInterface` (`AetherBridge.onCandidate`), exact toolbar labels: `Select Area`, `CHOOSE THIS`, `EXPAND SELECTION`, `INCLUDE SIMILAR ELEMENTS` (blue preview overlays + preview count/sample dialog + `Confirm Similar Elements` before commit), `Confirm`, `Cancel`, `Undo`, `Redo`, `Clear`, `Add monitoring target`, plus `Multi-select`, `Exclude Elements` and `Desktop Mode` toggles.
- Robust element locator (`ElementLocator`) combining CSS selector → element ID → class/tag structural similarity → XPath via Jsoup `W3CDom` + `javax.xml.xpath` → DOM path (`:nth-of-type`) → text fingerprint Levenshtein similarity with confidence scoring and `found=false` when nothing matches ("Target Not Found", never fake values).
- Value kinds `TEXT`, `HTML`, `PRICE` (extracts numeric price digits), `IMAGE` (`src`/`srcset`), `ATTR` (custom attribute); excluded targets (`isExcluded`) skipped on checks and toggleable.
- Smart conditions (`ConditionGroup` with AND/OR and 12 operators: `EQUALS`, `CONTAINS`, `NOT_CONTAINS`, `GREATER_THAN`, `LESS_THAN`, `INCREASED`, `DECREASED`, `DECREASED_PERCENT`, `ADDED`, `REMOVED`, `REGEX`), per-target interval override, edit-conditions dialog.
- Check pipeline (`WebMonitorService.checkSite`) with `checkMutex`, robots.txt gate, 5s per-host polite delay, site & per-target independent interval checks, baseline vs unchanged vs changed vs not-found snapshots, LCS `DiffEngine` with JSON diff + visual HTML diff and color-coded diff UI in History & Diff tab, deduplicated notifications, `Check Now` and `Check via Browser DOM` (live WebView DOM outerHTML) actions, and `MonitorCheckWorker` via WorkManager.

### Network Manager, Subscriptions & VPN
- Subscription service: encrypted subscription URLs, URL label redaction, add & verify-before-save (rollback on failure), atomic refresh (preserves previous servers on error, preserves server IDs & favorites on success), `subscription-userinfo` traffic/expiry parsing and expired-plan rejection, enable/disable, edit metadata/new URL, delete cascading servers, auto-update interval (`SubscriptionUpdateWorker` hourly checking per-sub interval).
- Subscription parser supporting base64/plain multi-line payloads and VMess/VLESS/Trojan/SS/SOCKS/HTTP URI formats, dedup and invalid/unsupported counters without secret leakage.
- Proxy server management: search, pagination (`Load More`), TCP socket connect latency measurement (`latencyMs` shown as "Untested" until measured), favorite toggle, edit name/address/port/SNI/TLS/path/host, delete, Xray client JSON export via FileProvider share sheet, bulk JSON export, share URI generation & QR bitmap generation, CameraX + ZXing QR scanner (CAMERA runtime permission + manual text fallback).
- `XrayProcessManager` runs `nativeLibraryDir/libxray.so run -c <config>` under a coroutine `Mutex`, resolves server IP so child Xray needs no external DNS on startup, drains logs while redacting UUID/password, verifies local SOCKS5 port readiness and performs a real HTTPS `generate_204` request through SOCKS5 before reporting connected; cleans up on failure; never treats process exit/error as connected.
- `AetherVpnService` builds a TUN interface (`198.18.0.1/32`), adds computed routes excluding loopback and server IPv4 (`VpnRouteMath`), sets configured DNS servers, calls `addDisallowedApplication(packageName)` to avoid tunneling its own child Xray sockets, writes `hev.yml` config (`socks5.address: 127.0.0.1:<port>`, `udp: 'tcp'`, `pipeline: true`) and starts `HevJniBridge.TProxyStartService` with the real `ParcelFileDescriptor.fd`, verifies `TProxyIsRunning`, updates `StateFlow` UI metrics every 2s and cleans up on disconnect/revoke.
- Unified `NetworkManagerService` provider interface (`connect`, `disconnect`, `getStatus`, `getConfiguration`, `testConnection`) with `xray_app_proxy` (local Xray SOCKS proxy used by app OkHttp clients for bots/monitor), `aether_vpn` (Xray + VPN TUN via system `VpnService`), `telegram_proxy` (verified SOCKS5 or MTProto link TCP check + deep link), `masque` (local SOCKS5 gateway + HTTPS check) and `zero_trust` (real mTLS handshake + device lock status); honest `UNAVAILABLE` providers for `psiphon`, `lantern`, `shard`. Network events persisted in `network_events` table.

### Notifications, Zero Trust, Admin & Developer Mode
- `NotificationCenter` with 5 notification channels, sound/vibration/quiet-hours (default 23:00–07:00, priority ≥2 bypasses quiet hours) and per-category toggles stored in DataStore, dedup window via Room query, persistent `notifications` history with `delivered` boolean and mark-read / mark-all-read actions.
- Zero Trust: PBKDF2-SHA256 (120,000 iterations, 16-byte random salt) PIN hashing, PIN format validation (≥6 digits), `VIEWER`/`OPERATOR`/`ADMIN` roles with granular permission sets, 15-minute session inactivity timeout, lock/unlock/set PIN, service-layer `authorize()` and Room `audit_logs` with `actorRole`, `action`, `targetType`, `success` and `detail`. Audit log share/export (requires `MANAGE_SECURITY`) via FileProvider.
- Settings screen (theme, notifications, quiet hours hours, test notification, permission request, Zero Trust PIN controls, WorkManager scheduling, links to all secondary screens).
- Admin Panel with tabs for Approvals (approve/reject drafts), Admin Knowledge (admin-only scope notes & deletion gated by role), Conversation review, System prompt editing & persona knowledge/admin-knowledge toggles, Storage metrics & 30-day queue history pruning, Audit log browsing/export, and API/Security setup guidance.
- Developer Mode with live button contract catalog & filtering, `ActionBus` bound/unmounted status, click counts & dispatch log, manifest re-verification, native library probes, and automated backend self-tests.

---

## 13. Features Requiring External Credentials (Summary Checklist)

1. **Telegram bot messaging** → Telegram Bot API token from `@BotFather`.
2. **Discord bot messaging & channel listing** → Discord Bot Token + enabled Message Content Intent + invited bot with proper channel permissions.
3. **YouTube comment reading & replying** → Google Cloud OAuth 2.0 Client ID with YouTube Data API v3 enabled (plus a Google account authorizing `https://www.googleapis.com/auth/youtube.force-ssl` in browser). Reply publishing also requires manual in-app approval by design.
4. **V2Ray/Xray subscriptions & remote proxies/VPN** → Your own V2Ray/Xray subscription URL or server configurations (`vmess`, `vless`, `trojan`, `ss`, `socks`, `http`) reachable over the network.
5. **MASQUE provider** → A running external MASQUE client exposing a local SOCKS5 endpoint (no user token stored by Aether, but external client process required).
6. **Zero Trust mTLS provider** → HTTPS server endpoint requiring client authentication + a PKCS#12 client certificate and its password.
7. **Local GGUF inference & RAG answers** → A user-supplied `.gguf` model file (no credentials needed if model is local/open-licensed; Hugging Face gated models may require downloading the file with your own HF login externally before importing).
8. **Psiphon / Lantern / Shard** → Not bundled at all (SDK integration and vendor credentials/licenses would be required for any future implementation; currently return explicit `UNAVAILABLE`).
9. **GitHub repository creation & automated GitHub Releases on GitHub** → Your GitHub account login / Personal Access Token (plus optional `KEYSTORE_BASE64` and keystore secret env values in GitHub Actions for cloud-signed release builds).
