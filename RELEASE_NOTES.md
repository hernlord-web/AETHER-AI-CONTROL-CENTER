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
