# AETHER AI Control Center v1.1.0 — Jelly VPN, Real-IP Globe, Qwen/Unsloth GGUF & JEV Decisions

## ⬇️ Which APK should I install?
- **Most phones (Android ARM64, 2018+):** `Aether-v1.1.0-arm64-v8a.apk` (~smallest size)
- **Universal (any device, includes all CPU architectures):** `Aether-Universal-v1.1.0.apk`
- **Older 32-bit ARM phones:** `Aether-v1.1.0-armeabi-v7a.apk`

> **Signing key note:** v1.0.5 was built with a one-off release key that is not stored in the repository, so Android cannot install v1.1.0 over v1.0.5 in place. **Uninstall v1.0.5 first** (export/back up anything you need inside the app first), then install v1.1.0. Future releases use a consistent release key.

## ✅ What changed in v1.1.0

### 1. VPN works like a real VPN — simple front power button
- **System VPN is now the default.** You stay in System VPN mode until you explicitly choose **Proxy Only**.
- New **front-and-center jelly-physics power button** right at the top of the VPN screen — one tap to start/stop.
- **Root-cause fix:** previously Aether System VPN waited for the native WARP core to finish a slow `balanced` endpoint scan AND pass full HTTPS verification (up to 150s) *before* creating Android's TUN interface — so VPN appeared to never start. Now Android's `VpnService` TUN interface and `hev-socks5-tunnel` start **immediately**, while Aether (`--scan turbo`) warms up in the background and traffic flows as soon as local SOCKS is ready.
- Notification channel creation and duplicate-connect guards added to `AetherVpnService`.

### 2. Whalepunk / Dishonored cyberpunk globe with REAL IP location fix
- **Root-cause fix:** land dots were generated on a different sphere coordinate convention than the IP marker (`lon = atan2(zz, xx)` vs `sin(lon)` projection, plus flipped Y sign = 90° longitude rotation + inverted latitude), and centering pitch used `+latitude` instead of `-latitude`. Continents and your IP marker never lined up.
- Land dots, graticule and IP marker now share **one exact `projectLatLon` projection**, and centering puts the true IP latitude/longitude dead-center.
- Extra real geolocation providers (`ipwho.is` → `ipapi.co` → Cloudflare trace) with live **IP Check** button and flag/country/city/ISP readout.

### 3. Large GGUF / Qwen / Unsloth support + tiny default model
- **Streaming 64-bit GGUF parser:** replaces the old 64 MB mmap window — handles >4 GB and multi-GB metadata files (huge 150k+ tokenizer vocabularies) with constant memory and zero giant byte-array allocations.
- **Multi-shard Unsloth / Qwen support:** `*-00001-of-0000N.gguf` naming recognized; **Import All Shards** multi-file picker, shard directory layout preserved, automatic shard-1 resolution and missing-shard validation before loading.
- **Qwen-friendly runtime:** `use_mmap = true`, Flash Attention AUTO, **Q8_0 quantized KV cache for contexts ≥ 8192** (cuts KV RAM roughly in half), `n_ubatch = 256` (lower compute-buffer RAM), and `use_jinja = true` chat templates for modern Qwen3 / Unsloth / SmolLM2 templates.
- **Native crash hardening:** all JNI entry points wrapped in C++ exception guards, safe idempotent unload/reload (fixes null-context `llama_memory_clear` crash and context leak on re-prepare), coroutine cancellation flags.
- **Default tiny model:** one-tap **Install Tiny Default** (`SmolLM2-135M-Instruct Q4_K_M`, ~100 MB) plus Qwen2.5 presets, **Download from URL** (with mirror fallback) and your own GGUF import. Nothing is forced — you can still import any of your own `.gguf` files.

### 4. JEV Decision Model for comment & request processing
- New **Decision Model engine (`DecisionEngine`)** inspired by JEV / constrained-logit decision heads: scores allowed labels over next-token logits on your local GGUF model (temperature 0 argmax + softmax confidence), with `decision_head.json` support (`labels`, `bias`, `instruction`).
- Task presets: **Comment/Request/Spam/Question**, **Moderation**, **Priority**, **Routing**, **Sentiment**.
- Wired into **bot incoming queue triage**: spam is auto-skipped at high confidence; requests and questions get priority boost and tailored reply instructions. Toggle on/off and test live in **AI Studio → JEV Decision Model** card.

### 5. Web search & browser fixes
- **Root-cause fix:** DuckDuckGo HTML returns HTTP 202 bot challenges (0 results) and Bing's desktop markup broke `li.b_algo`.
- New multi-provider search: DDG (when it works) + parallel **Bing RSS** (clean XML direct URLs), **Bing HTML** (broad selectors + redirect decode), **Brave Search** (with `/go/` URL resolution) and **Wikipedia OpenSearch** — deduplicated and verified to return real `http(s)` links.
- **In-app WebView browser:** standard Chrome User-Agent (default `; wv)` WebView UA was getting blocked by search engines), `onRenderProcessGone` guard (prevents whole-app crash if WebView renderer is OOM-killed while a big GGUF model is loaded), and browser text searches now go to Bing.

### 6. Jelly physics on buttons + glass with jelly physics + 16 themes
- **Jelly-physics press feedback** on `PrimaryButton`, `SecondaryButton`, `DangerButton`, `IconButton` and text action buttons (volume-conserving scale bounce + shear wobble springs), plus a big spring-physics VPN power button.
- New **Jelly Glass** style (default): liquid glass refraction + elastic canvas scale stretch/squash on press.
- **16-preset Theme Gallery** in Settings (Jelly Cyber, Dishonored Whalepunk, Cyberpunk 2077 Neon, Synthwave Miami, Midnight Violet, Jelly Candy, Ocean Glass, Matrix Emerald, Sunset Amber, Sakura Rose, Crimson Noir, Royal Obsidian Gold, Pure OLED Black, Bioluminescent Forest, Arctic Frost, Peach Daybreak).

### 7. Build & startup crash fixes
- Fixed `gradlew` broken in a previous commit (`java -jar` on non-executable wrapper jar → restored `GradleWrapperMain` invocation).
- Full unit test suite + native llama.cpp compilation verified, and app emulated on an Android 14 emulator before release.
