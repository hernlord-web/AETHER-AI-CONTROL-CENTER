# AETHER AI Control Center v1.6.0

Motion and memory release: every continuous animation now runs on real time instead of fixed ticks, decorative motion pauses when the system asks for it or when the screen is hidden, the glass/press/pulse effects redraw only what moves, and the in-memory caches and offscreen WebViews are bounded.

## Animation timing
- **Power button pulse** is driven by elapsed frame time (`withFrameNanos`) instead of a fixed 32 ms tick: the ring completes exactly every 1.9 s on any panel (60/90/120 Hz), and the phase is clamped after long pauses so it never jumps on resume.
- **Liquid aurora backdrop** runs at ~30 fps (it is a slow, 28 s glow) and computes its four glows in the draw phase only — no per-frame recomposition and no per-frame object allocations. Its phase is time-based, so the speed is identical on every display.
- **Whalepunk globe** spins at display rate while dragged/inertia, and its slow idle drift is capped at ~30 fps.
- **Liquid glass press lens** runs at full display rate for the first 260 ms of spring motion and at ~30 fps for the faint tail, so an underdamped spring no longer keeps a 120 Hz screen redrawing.
- **Jelly buttons** (all Primary/Secondary/Danger/Icon/Text buttons) use Compose's sampled press state with two settled springs instead of a per-button interaction collector coroutine — no ticker while idle.

## Respect for the system Reduce Motion switch
- New `rememberReduceMotion()` reads the system animator duration scale (`0` = Android 13+ "Remove animations" or Developer options "Animator duration scale: Off").
- With it on, the aurora backdrop and the power-button pulse sit still; the globe stops drifting and only reacts while you drag it.

## Memory efficiency
- **Power button** is split into static and moving layers: the aura, gradient and rim are built once per colour/size in `drawWithCache`, and each frame only changes a 2D transform matrix (no Canvas lambda re-creation, no allocations).
- **Response cache** (`CacheEngine`) now has a 4 MB byte budget for its RAM tier in addition to the 256-entry cap, never pins a single payload over that budget in RAM (it still goes to disk), and drops its RAM tier on `onTrimMemory` / `onLowMemory`.
- **Offscreen WebView renderer** ignores images (`blockNetworkImage`) and fully detaches (`removeAllViews` + `destroy`) the WebView as soon as the HTML has been read.

## Tests
- New `PowerButtonTest` (Compose UI): START / ON / connecting labels, taps delivered in every state including "tap to cancel" while connecting.
- New `MemoryBudgetTest`: RAM tier stays under its byte budget while evicted entries are still served from disk; `trimMemory()` drops RAM and keeps disk entries.
- `LaunchSmokeTest` now destroys its `MainActivity` and flushes pending Compose snapshot notifications (`ComposeTestSupport.kt`) instead of leaking them into the shared Robolectric JVM: a pending IME write left behind made the next Compose UI test (`PowerButtonTest`) hang in `waitForIdle()` with `AppNotIdleException`.

---

# AETHER AI Control Center v1.5.0

VPN reliability release: the System VPN is now a real, always-cancellable TUN tunnel behind the engine, the exit country is enforced (and verified) instead of silently ignored, and Proxy mode is demoted to a secondary option inside Connection settings.

## Fixed: Power button could not turn the VPN off
- `JellyPowerButton` was clickable only when `!busy`, so a tap during **CONNECTING…** was ignored even though the label said "tap to cancel" (an engine start can take 60–110 s). The button is now always clickable; a tap while connecting calls `stopVpnNow()`.
- Cancelling is immediate: `startWithSystemVpn()` runs the **engine first and attaches the TUN second**, polls a stop epoch (`VpnStopSignal`) every 150 ms, and `stopService()` bumps it synchronously — an in-flight connect exits within ~200 ms instead of waiting for a 25 s timeout.
- `stopService()` also cancels the connect job, stops hev, closes the TUN fd, stops the foreground notification and kills every managed engine.

## Fixed: VPN was not a real tunnel (no key icon / no traffic)
- TUN builder now matches the reference implementation: `198.18.0.1/24` + `fd00::1/120`, `addRoute("0.0.0.0", 0)` **and** `addRoute("::", 0)` (IPv6 no longer leaks around the VPN), MTU 1500.
- **DNS = hev mapped DNS `198.18.0.2`**: hev answers every A query instantly with a fake IP from `100.64.0.0/10` and dials the exit engine with the **domain name**, so DNS resolution happens on the exit side (works where Iranian/ISP DNS is poisoned or blocked). Previously apps were given `1.1.1.1/1.0.0.1` over SOCKS TCP, which is unreliable.
- `hev.yml` cleaned to the keys the bundled `hev-config.c` actually parses (`tunnel.mtu/ipv4/ipv6`, `socks5.address/port/udp`, `mapdns.*`, `misc.*`); removed unsupported `icmp:` / `pipeline:` keys.
- Base rule "Iran": on Android 13+ Iranian CIDRs (+ loopback + server IP) are excluded with `Builder.excludeRoute()` on top of the single default route (no more hundreds of split routes that could make `establish()` fail); Android 12 and older keep the split-route fallback.
- Underlying networks are tracked with `setUnderlyingNetworks()` + a default `NetworkCallback`, so traffic resumes after Wi-Fi ↔ mobile switches.
- Engine is verified (real HTTPS through SOCKS) **before** the TUN is created: the phone is never parked on a dead local port.

## Fixed: Exit location did not change
- **PNIFOX Core** (Foreign-IP / MiM): arguments now include `-global-clean-exit=true`. Without it only AI/clean-exit domains left through the clean foreign-IP lane and everything else silently exited via the IR WARP fast lane, so the country never changed.
- **Tor**: `StrictNodes 1` (was `0`, a preference only) — Tor now refuses circuits whose exit is outside `ExitNodes {CC}`.
- **SHARD**: the pool is filtered to nodes whose remark mentions the chosen country (`DE`, `Germany`, `Frankfurt` …); batches whose verified exit country differs are rotated out; a pool with no matching node fails with a clear message instead of picking a random country.
- **sing-box / AnyTLS**: the link remark (`#DE-1`) was discarded by the parser, so the old region filter compared against an empty tag and never matched. The remark/name is now kept for every scheme and the `urltest` pool contains only nodes of the requested country (clear error when none match).
- **Exit verification**: after connecting, the Cloudflare trace `loc=` is compared with the requested country; a mismatch fails the start with "Exit country mismatch: requested DE but the exit IP is in NL" (engines with only approximate regions — Opera EU/AM/AS/SE, Psiphon — show a warning line instead).
- **Opera VPN**: bootstrap DNS switched to the reference IP-literal DoH/DoT list and `-init-retries 0` for faster startup; region mapping fixed for US/CA/BR/MX… → AM, JP/SG/AU/IN… → AS.

## Changed: VPN is primary, Proxy mode is secondary
- The **PROXY MODE** card was removed from the VPN home screen. Home now only has the power button, exit status and background keep-alive.
- Proxy-Only (local SOCKS5, no System VPN) lives at the bottom of **Connection settings → PROXY MODE (SECONDARY)** with its own switch.
- The proxy switch state is now independent (`proxyActive`): it no longer turns "ON" just because a VPN engine is running, and it resets when the VPN or proxy stops.

## Tests
- New `V150VpnFixTests`: hev YAML (mapdns, IPv6, no unsupported keys), stop-signal epoch, exit-country normalisation/matching (codes + country names), PNIFOX args (`-global-clean-exit=true` for foreign_ip/mim, not for native_masque, `-bypass-iran` honoured), Tor `StrictNodes 1`, SHARD region filter, sing-box remark capture + pool filtering + clear no-match error.

---

# AETHER AI Control Center v1.4.0

Major VPN + bot + Web Monitor rework: one-button VPN with a single settings sheet, per-protocol exit location that every engine honours, Aether key management (auto + manual), the "Iran" base rule, a keystore fix for the "Add bot failed: Caller-provided IV not permitted" error, and a WebAlert-style area picker.

## Fixed: Telegram bot "Caller-provided IV not permitted"
- `KeystoreCipher.encrypt()` no longer passes a caller IV to the Android Keystore AES-GCM cipher (many devices reject that with `Caller-provided IV not permitted`). The Keystore generates the IV and it is read back from `cipher.iv`.
- The Add-bot dialog is now guided: paste token → **Check token** (calls `getMe` through the bot's API base URL, works with local Bot API servers), auto-fills the bot name / @username, shows the chat-ID hint.
- `probeTelegramToken` validates the `123456:ABC…` shape before calling the API so a pasted GitHub PAT gives a clear message instead of a cryptic failure.
- Bot connection test now uses the configured `apiBaseUrl` (previously always `api.telegram.org`).

## New: One-button VPN, everything else in settings
- VPN home is now a single **power button** (`vpn_simple_power_card`) + status badge: connected / connecting / off. One tap connects, one tap disconnects — no engine grid, no per-engine start buttons on the home screen.
- A single **Connection settings** sheet holds: protocol tabs (9 engines), exit location, per-protocol options, Aether key management, the Iran rule, fake timezone and proxy-mode options.
- The dashboard "NETWORK" card (10 buttons) was replaced by one **VPN** card with a single **Open VPN** button.

## New: Exit location works for every engine
- One `exitLoc` preference is mapped onto each core's native setting: Aether `--exit-loc`, Psiphon `region`, Tor `ExitNodes {CC}`, sing-box / AnyTLS region node filter, PNIFOX `-country` (Foreign-IP mode is switched on automatically), Opera EU/AM/AS/SE mapping.
- Exit location is selectable **per protocol** in the settings sheet and persisted (kotlinx.serialization, with defaults for old save files).
- Lantern has no exit-country switch; the UI says so plainly instead of pretending.

## Fixed: Aether engine on Iran networks
- New `AetherArgs` builder emits the real native flags: `--masque/--h2/--wg/--gool/--mim`, `--scan`, `--bind`, `--config`, `--masque-config`, `--peer`, `--exit-loc`, `--team`, `--access-id/--access-secret/--access-token/--access-email`, `--dns`, `--masque-sni`, `--fragment --fragment-size 8-16 --fragment-delay 2-10`, `--noize`, `--opener`, `--handshake-via`, `--nat64`, `--route-direct`, `--upstream`.
- Aether key management: **Auto register** runs the native core with `--register masque` to provision a WARP identity; **Manual** writes an editable `aether-masque.toml` template and accepts a custom identity-file path; **Clear** removes it.
- Start timeouts are tuned per engine (75 s Aether, 110 s Psiphon, 70 s Tor … instead of one 180–240 s budget), so a dead hop fails fast instead of hanging.

## New: Base rule "Iran"
- Iranian IPv4 ranges (1,751 CIDRs from `assets/iran_cidrs.txt`) and `.ir` / punycode domains are routed **direct** (local ISP), everything else goes through the VPN.
- Implemented in three places: TUN split-exclusion (`IranBypass.vpnRoutes`), Xray/sing-box routing rules (`IPIfNonMatch` + `domain:ir`), and Aether `--route-direct`.
- Toggle in VPN settings, default **on**, persisted in `VpnPrefs`.

## New: WebAlert-style Web Monitor browser
- Clean address bar (back, URL, Go, desktop toggle) with a big green **Select the Area** button.
- In select mode: a real "Select the Area" header with a round ✓ confirm, and a bottom action bar with **Expand selection**, **Include similar**, **Choose this**, **Draw area**, area ± size, Undo/Clear and **Confirm**.
- Area capture grows/shrinks in steps, tapped words expand to their element, and the picked targets are saved to the site.

## Testing
- New `V14EngineFixTests` (14 tests): Aether argv + exit-loc normalisation/matching, Iran CIDR loading + route exclusion + domain matching + pref default, per-engine exit-location mapping, serialization round-trip, view-model persistence of exit location / selected engine / options, Telegram token regex.
- Full JVM unit test suite: **90 tests, 0 failures**.

---

# AETHER AI Control Center v1.3.0

Feature, reliability and bug-fix release focused on Telegram task approvals, a multi-turn LLM chat, independent VPN/Proxy controls, selective Web Monitor capture, best-server picking, and automatic IP-based timezone spoofing.

## Fixed: Telegram Approval Flow
- Telegram inline keyboard confirmations now actually resolve the waiting task:
  - `getUpdates` requests and parses `callback_query` (inline button taps) in addition to plain messages.
  - Approval prompts include ✅ Approve (`ap:<taskId>`) and ❌ Reject (`rj:<taskId>`) inline buttons, sent automatically when a Telegram-originated task enters `WAITING_APPROVAL`.
  - Bot answers the callback (`answerCallbackQuery`), edits the prompt to show the result, and audits `TG_APPROVE_CALLBACK` / `TG_REJECT_CALLBACK`.
- Added `/approve <id>` and `/reject <id>` commands as a text fallback for chats where inline buttons are unavailable.
- Existing approval flow, audit log and queue engine handling are unchanged; only the Telegram transport was extended.

## New: LLM Chat Screen
- The LLM studio now has two tabs: **Single Prompt** and **Chat**.
- Multi-turn chat with streaming token output, conversation history per session, multiple named sessions (persisted locally), new-chat / delete-chat / clear, persona selection, and stop-generation.
- Chat state survives app restarts (`aether_llm_chat` / `aether_llm_chat_msgs`), and the chat view model is registered in the app service graph.

## Fixed: VPN Toggle & Independent Proxy Mode
- The circular power button now toggles **VPN only** — a single tap stops the VPN immediately, even while a tunnel is still connecting (stop is synchronous and cancels in-flight scans).
- Added a separate **Proxy Mode** button that starts/stops the app-level proxy independently of the VPN; the two buttons no longer interfere with each other (independent generation counters and busy flags).
- Added a **Best engine** auto-pick action that probes candidate engines, measures latency to the Cloudflare trace endpoint, resolves exit IP/country, and scores IP health (0–100) to choose the fastest/healthiest one.
- `AetherVpnService` exposes a singleton and `killForStop()` for deterministic teardown; stale busy state is cleared on reconnect.
- Added a timezone-spoofing switch on the VPN front card.

## New: Web Monitor Selective Area Capture
- Tap to capture a page's content; tap a word to select it; **Expand** / **Shrink** now grow or reduce the selected element or area in steps.
- Drag a box on the page to define a custom capture area; the selection can be grown/shrunk with configurable step size, and **Capture** only includes text lines, links and images that intersect the selected area.
- Added reversed **Shrink** button/contract (`monShrink`) alongside Expand, plus area reset and scroll-into-view helpers in `selector_bridge.js`.
- Timezone override JS is injected into WebView pages on load so sites see the spoofed timezone.

## New: IP-based Fake Timezone
- New `TimezoneSpoofer` engine (SharedPreferences `aether_timezone`): when the VPN tunnel comes up, the app resolves the exit IP's country/city and applies the matching IANA timezone (system timezone via `AlarmManager` + `java.util.TimeZone` default, plus a JS shim for WebView pages).
- Restores the original timezone automatically when the tunnel stops; timezone data is enriched from `ipwho.is` / `ipapi.co` with country/city fallback maps.
- Added `SET_TIME_ZONE` permission and registered the spoofer in the app graph.

## Testing
- Added `TelegramApprovalAndTimezoneTests` (7 tests) covering callback parsing, approval/rejection paths, timezone resolution/apply/restore, and JS shim generation.
- Full JVM unit test suite: **76 tests, 0 failures**.
- `selector_bridge.js` area-capture/expand/shrink logic verified in Chromium (Playwright).
