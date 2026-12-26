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
