# AETHER AI CONTROL CENTER

Local-first, native **Android (Kotlin + Jetpack Compose + MVVM + Room)** AI control center combining local GGUF LLM inference (llama.cpp), Telegram / Discord / YouTube bots and automation, personas, scoped long/short-term memory & RAG, a persistent sequential task queue with manual approval, a Smart Web Monitor with an integrated DOM-selecting browser, V2Ray/Xray subscriptions and Xray-core + `hev-socks5-tunnel` VPN, and Zero Trust RBAC.

- **Package:** `com.aether.controlcenter`
- **Min / Target / Compile SDK:** 26 (Android 8.0) / 35 (Android 15) / 35
- **ABIs:** `arm64-v8a`, `x86_64` (physical modern ARM phones and x86_64 emulators/ChromeOS)
- **Version:** `1.4.0` (`versionCode = 10`)

---

## 1. What Is Bundled vs. What Needs External Configuration

| Area | Status | Notes |
|---|---|---|
| Local GGUF engine (llama.cpp) | **Bundled & compiled from source** | `llama.cpp` tag `v1.2.0` (`7b923e6`), MIT. Native `libaether-llama.so` builds for both ABIs with 16KB page-size linker flags. **CPU backend** with configurable context (512–32768) and threads (1–16). Vulkan/GPU backend is **not** compiled in this build. |
| Xray-core engine | **Bundled official binary** | Official XTLS Xray-core `v26.12.22` Android `xray` ELF binaries packaged as `libxray.so` for `arm64-v8a` and `x86_64`. `extractNativeLibs=true` + legacy packaging ensures they extract to `nativeLibraryDir` with executable permissions. Runs real `run -c <config>`, verifies local SOCKS5 port + real HTTPS 204 check through the tunnel before marking connected. |
| hev-socks5-tunnel (VPN TUN→SOCKS5) | **Bundled & compiled** | `tun2socks` module compiles MIT `hev-socks5-tunnel` (rev `c6e9857` + submodules) into `libhev-socks5-tunnel.so`. Real `VpnService` TUN interface with private-route exclusion, DNS settings and byte/packet stats. |
| Telegram | Real official Bot API | Long polling `getUpdates`, `sendMessage` (splits >4000 chars), token encrypted with Android Keystore AES-256-GCM. Requires a token from `@BotFather`. |
| Discord | Real official REST v10 + Gateway v10 | REST login/channel lookup/send + WebSocket Gateway (HELLO heartbeat, Identify intents `33281`, sequence tracking, READY/RESUMED, MESSAGE_CREATE). Close code `4014` reported explicitly (enable **Message Content Intent** in Developer Portal). |
| YouTube | Real YouTube Data API v3 + OAuth 2.0 PKCE | Browser authorization with PKCE S256, deep link `aether://oauth/youtube`, token refresh with mutex lock, comment sync every 5 min, **all YouTube replies default to manual approval** (`comments.insert`). Requires Google Cloud OAuth Client ID. |
| Memory / RAG | Bundled, fully offline | 7 isolated memory scopes with TTLs. PDF via PDFBox-Android, DOCX via ZIP/XML, TXT/MD/URLs. Retrieval uses **128-dimensional signed unigram+bigram feature-hash vectors with cosine similarity** (offline lexical-semantic hashing — a neural embedding model is *not* bundled). `ADMIN` scope is excluded from public bots and default AI Studio/RAG retrieval and guarded by `READ_ADMIN_KNOWLEDGE`. |
| Link Intelligence | Bundled | `robots.txt` (RFC 9309 longest-pattern/specific-group rules), script/style/nav stripping, metadata & link extraction, CAPTCHA/challenge refusal (never bypasses auth, 403 or CAPTCHA), extractive summary. |
| Web Monitor | Bundled | Integrated WebView (`selector_bridge.js` overlay that never mutates page element attributes/styles), `CHOOSE THIS`, `EXPAND SELECTION`, `INCLUDE SIMILAR ELEMENTS` (with preview + confirm), multi-select, exclude, undo/redo/clear, confirm/cancel, CSS/XPath/DOM-path/element-id/class/text-fingerprint fallback locator with confidence scores, LCS diff + colored diff UI, smart conditions (price `<500`, decreased %, regex, etc.), baselines, snapshots and change history. |
| V2Ray/Xray Subscriptions | Real fetch & parsing | Base64 or plain lists: VMess, VLESS (incl. Reality/Vision), Trojan, Shadowsocks (SIP002 & legacy), SOCKS/SOCKS5, HTTP. Encrypted URLs, `subscription-userinfo` traffic/expiry parsing, expired-plan rejection, atomic refresh preserving previous servers on failure and favorites/IDs on success, QR scan (CameraX + ZXing) and share QR, Xray JSON export. |
| Providers: Psiphon, Lantern, Shard | **Honest UNAVAILABLE** | Proprietary/third-party SDKs are not bundled. Their provider entries return explicit `UNAVAILABLE` / `UnsupportedOperationException` results and never fake a connection. |
| MASQUE & Zero Trust (mTLS) | App-layer bridge / real mTLS | MASQUE connects through a **local external MASQUE client** exposing SOCKS5 (verifies SOCKS5 + HTTPS 204). Zero Trust performs a real **mTLS handshake** with an imported PKCS#12 client certificate to an HTTPS endpoint and reports TLS protocol/cipher — labeled app-layer, not a system VPN. |
| Zero Trust & RBAC | Bundled | PBKDF2-SHA256 (120,000 iterations) PIN hashing, `VIEWER` / `OPERATOR` / `ADMIN` roles, 15-minute admin session timeout, service-layer `authorize()` checks on sensitive actions and Room `audit_logs` table. Tokens/passwords encrypted with `AndroidKeyStore` AES-256-GCM. |

---

## 2. Architecture & Modules

```
app/
  src/main/java/com/aether/controlcenter/
    AetherApplication.kt      AppGraph (dependency graph) + application startup
    MainActivity.kt           Compose entry point, ModalNavigationDrawer, NavHost (15 routes), deep links
    ai/                       LlamaNativeBridge (JNI), GgufParser (pure JVM GGUF v2/v3), AIModelEngine, ModelManagerService
    bot/                      TelegramApi, DiscordApi, DiscordGateway, YouTubeApi (PKCE), BotManager, PersonaService, AutomationForegroundService
    data/db/                  17 Room entities, DAOs, AetherDatabase (schema export enabled -> app/schemas)
    knowledge/                KnowledgeEngine (chunking, vectors, PDF/DOCX), LinkIntelligence (robots, HTML extraction)
    monitor/                  ConditionGroup, DiffEngine, ElementLocator, SelectorPayload, WebMonitorService + selector_bridge.js
    network/                  SubscriptionParser, XrayConfigBuilder (+VpnRouteMath), XrayProcessManager, AetherVpnService, NetworkManagerService, SubscriptionService
    notify/                   NotificationCenter (5 channels, sound/vibration/quiet-hours, category toggles, dedup, persistent history)
    queue/                    QueueEngine (persistent sequential consumer, atomic claim, retries, timeout, crash recovery, approval gate)
    security/                 KeystoreCipher, ZeroTrust
    ui/                       Theme, ButtonContract + ActionBus + ButtonCatalog, reusable components, ViewModels, 15 screens
    work/                     WorkManager workers (queue drain, monitor check, subscription update, memory purge) + BootReceiver
tun2socks/                    Android library module wrapping vendored hev-socks5-tunnel NDK build
```

### Screens (15 routes)

Primary (bottom navigation / drawer): `dashboard`, `ai_studio`, `bots`, `connections`, `monitor`, `knowledge`, `network`, `settings`.
Secondary (drawer / Settings links): `personas`, `queue`, `subscriptions`, `developer`, `admin`, `notifications`, `models`.

### Mandatory Button Contract System

Every custom button is rendered from a `ButtonContract` wrapped in an `ActionSpec` (`PrimaryButton`, `SecondaryButton`, `DangerButton`, `IconButton`, `TextActionButton`) and dispatches through `ActionBus`. Contracts declare ID, screen, route, label, icon, purpose, backend service, input params, expected output, loading/success/error/disabled states and required permission. **Developer Mode** audits manifest integrity, lists every contract with live bound/unmounted status, tracks click counts & dispatch log, and runs backend self-tests.

---

## 3. Prerequisites

- **JDK 17** (`JAVA_HOME` pointing to JDK 17 — JDK 20+ will fail with AGP 8.7.3)
- **Android SDK**: Platform `android-35`, Build-Tools `35.0.0`, Platform-Tools (`adb`)
- **NDK**: `27.0.12077973`
- **CMake**: `3.22.1` (from SDK `cmake;3.22.1`) and `ninja` (bundled with SDK CMake)
- **Git** (for cloning llama.cpp or fetching native deps)
- Internet access on first build (Gradle dependencies from `google()` / `mavenCentral()` and llama.cpp unless pre-cloned)

`app/src/main/cpp/CMakeLists.txt` uses `LLAMA_SRC_DIR` when supplied (project property `-PllamaSrcDir=...` or env `LLAMA_SRC_DIR`) and otherwise automatically clones llama.cpp `v1.2.0` via CMake `FetchContent`.

---

## 4. Build Instructions

### Option A — Build from the delivered source ZIP (offline-friendly for native C deps)

The delivered `AETHER-AI-CONTROL-CENTER-Source.zip` **already includes**:
- `app/src/main/jniLibs/{arm64-v8a,x86_64}/libxray.so` (Xray-core binaries)
- `tun2socks/src/main/cpp/hev/` (vendored hev-socks5-tunnel C sources + submodules)
- `app/schemas/` (exported Room schema)

```bash
unzip AETHER-AI-CONTROL-CENTER-Source.zip
cd AETHER-AI-CONTROL-CENTER

export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64   # adjust to your JDK 17 path
export ANDROID_HOME=$HOME/Android/Sdk               # adjust to your Android SDK
echo "sdk.dir=$ANDROID_HOME" > local.properties

# Optional (recommended to avoid re-cloning per build directory):
export LLAMA_SRC_DIR=/path/to/llama.cpp              # checkout tag v1.2.0

# Run tests and build
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease   # unsigned unless keystore.properties exists (see Signing)
```

To bound memory on smaller machines, set `CMAKE_BUILD_PARALLEL_LEVEL=3` and pass `--max-workers=3 -Dorg.gradle.jvmargs="-Xmx2560m"`.

### Option B — Build from a Git clone

`libxray.so` binaries and `local.properties`/`keystore.properties` are gitignored in the repository:

```bash
git clone <your-github-repo-url>
cd AETHER-AI-CONTROL-CENTER
./scripts/fetch-native-deps.sh     # downloads Xray-core v26.12.22 with pinned SHA-256 verification
echo "sdk.dir=$HOME/Android/Sdk" > local.properties
./gradlew :app:assembleDebug
```

`fetch-native-deps.sh` verifies:
- `Xray-android-arm64-v8a.zip` SHA-256: `ba5dd0993cb79f43f061cdc786d1b01bd7476782696d787b4e43388daf129373`
- `Xray-android-amd64.zip` SHA-256: `f64de50be70dbb916ffc1f780e1e69f633026be41939856c6e06039c8bc1d9c3`

### Release Signing (`keystore.properties`)

Place your keystore somewhere **outside** the repository and create `keystore.properties` in the project root (already gitignored):

```properties
storeFile=/absolute/path/to/aether-release.keystore
storePassword=YOUR_STORE_PASSWORD
keyAlias=aether
keyPassword=YOUR_KEY_PASSWORD
```

`app/build.gradle.kts` automatically attaches this signing config to `release` when `keystore.properties` exists (otherwise it builds an unsigned release APK). Generate a new keystore with:

```bash
keytool -genkeypair -v -keystore aether-release.keystore -alias aether \
  -keyalg RSA -keysize 4096 -validity 10950 -storetype PKCS12
```

> The release keystore delivered with this build (`Aether-Release-Signing.zip`) is provided **separately and unencrypted for your custody**. Keep it private, never commit it to GitHub, and consider rotating its password.

### GitHub Actions CI

`.github/workflows/android.yml` runs on **every push**, pull requests to `main`/`master`, version tags `v*` and manual dispatch:
1. Sets up JDK 17 (Temurin) and Android SDK / NDK `27.0.12077973` / CMake `3.22.1`.
2. Runs `scripts/fetch-native-deps.sh` (SHA-256 verified Xray binaries) and clones llama.cpp `v1.2.0`.
3. Runs `./gradlew :app:testDebugUnitTest`.
4. Builds `assembleDebug` and `assembleRelease` and compiles `compileDebugAndroidTestKotlin`. If repository secrets `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD` are configured, the release APK is signed automatically.
5. Verifies APK files exist and are non-empty, uploads APKs and unit test reports as workflow artifacts.
6. On `v*` tags, creates source ZIP/TAR.GZ archives via `git archive` and publishes a GitHub Release attaching APKs + source archives.

---

## 5. Installation Instructions

Debug and Release use the **same package name** (`com.aether.controlcenter`) and different signing keys, so do not install one over the other without uninstalling first (uninstalling wipes local Room data):

```bash
# Install Debug (signed with Android Debug key, versionName 1.4.0-debug)
adb install -r Aether-Debug.apk

# Or clean install Release (signed with release key, versionName 1.4.0)
adb uninstall com.aether.controlcenter
adb install Aether-Release.apk
```

Requirements at runtime:
- Android 8.0+ (API 26+), arm64-v8a physical device or x86_64 emulator.
- GGUF model file for local AI (e.g., a 1B–4B Q4_K_M GGUF model depending on device RAM; context size and threads are configurable per model). Load via Model Library → Import GGUF (SAF file picker with free-space and GGUF-header validation) or Import by Path.
- Android 13+ notification permission (requested on first launch; optional for background workers).
- System VPN consent dialog when using **Aether VPN** provider (`android.net.VpnService` permission).

---

## 6. Required External API / Credential Configuration

| Service | What you need | Where to put it |
|---|---|---|
| Telegram | Bot token from [@BotFather](https://t.me/BotFather) | Bot Manager → Add Bot → Platform `TELEGRAM` → paste token → Test Connection → toggle active |
| Discord | Bot token; enable **Message Content Intent** under Developer Portal → Bot → Privileged Gateway Intents; invite bot via OAuth2 URL with scope `bot` and permissions `View Channels`, `Send Messages`, `Read Message History` | Bot Manager → Add Bot → `DISCORD` → paste token → Load Discord Channels to choose default channel |
| YouTube | Google Cloud project with **YouTube Data API v3** enabled; OAuth 2.0 Client ID (Mobile/Desktop); custom scheme redirect `aether://oauth/youtube` handled by the app | Bot Manager → Add Bot → `YOUTUBE` → paste Client ID → Authorize (Browser) → complete Google consent → paste returned code/URL → Exchange OAuth Code. (Alternatively paste an access token for ~1h testing.) |
| V2Ray/Xray subscriptions | HTTPS subscription URL or raw share links | Subscription Management → Add Subscription (or Network Manager → Import Config Links / Scan QR Code) |
| MASQUE | Local MASQUE client exposing a SOCKS5 endpoint (e.g. `127.0.0.1:1088`) | Network Manager → MASQUE & Zero Trust card |
| Zero Trust mTLS | HTTPS endpoint URL accepting mTLS + client PKCS#12 certificate file + password | Network Manager → MASQUE & Zero Trust card |

### Important Android & Platform Behavior Notes
- **WorkManager 15-minute floor:** Android forbids periodic background work faster than 15 minutes. Website target/site intervals `< 15` minutes apply **while the app is in the foreground**; background monitoring runs through WorkManager at ≥15 minutes (per-site 15/30/60/… minute options and per-target overrides).
- **VPN routing & TUN loop prevention:** The Xray child process runs inside the app's UID which is excluded from the TUN interface (`addDisallowedApplication`), and CIDR routes exclude loopback and the proxy server IPv4.
- **YouTube Data API quotas:** `comments.list` / `commentThreads.list` and `comments.insert` consume real Google API quota units. Exceeding quota produces real `403 quotaExceeded` errors, never fake success.
- **Privacy & security:** No tokens, passwords, private subscription URLs or keystore files are included in the repo/source ZIP or git history. Settings secrets use Android Keystore AES-256-GCM; PINs use PBKDF2. `allowBackup=false` is set in the manifest.

---

## 7. Testing

```bash
# Pure JVM + Robolectric unit & service integration tests (42 tests, 12 test classes)
./gradlew :app:testDebugUnitTest

# Compile instrumented Compose UI smoke tests (run on device/emulator via connectedDebugAndroidTest)
./gradlew :app:compileDebugAndroidTestKotlin
./gradlew connectedDebugAndroidTest
```

In-app diagnostics: **Settings → Developer Mode** provides button contract manifest verification, live ActionBus binding status, click dispatch log, native library probes (`libaether-llama.so`, `libhev-socks5-tunnel.so`, `libxray.so`), and one-tap backend self-tests (Room readability, queue DAO, GGUF parser rejection, subscription parser smoke test, price rule engine).

## License

Project code is licensed under the **Apache License, Version 2.0** (see `LICENSE`). Third-party components are credited in `THIRD_PARTY_NOTICES.md`.

## GitHub Repository & Releases

- **Repository:** https://github.com/hernlord-web/AETHER-AI-CONTROL-CENTER
- **Latest Release (ready-to-install APKs attached):** https://github.com/hernlord-web/AETHER-AI-CONTROL-CENTER/releases/tag/v1.4.0
