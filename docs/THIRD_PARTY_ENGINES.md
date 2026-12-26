# Bundled Third-Party Network & Inference Engines

AETHER AI Control Center v1.0.3 ships real native binaries inside `app/src/main/jniLibs/{arm64-v8a,armeabi-v7a,x86_64}/`.
All binaries are placed in `nativeLibraryDir` by Android (`extractNativeLibs="true"`) and executed directly by the OS linker — never copied or executed from writable storage.

| Engine | Native file | Upstream project | Version / source | License |
|---|---|---|---|---|
| Aether (WARP MASQUE / WireGuard / Gool / MIM) | `libaether_core.so` | [CluvexStudio/aether](https://github.com/CluvexStudio/aether) | Official v2.5.0 Android release (`aether` PIE binary) | GPL-3.0 (see `assets/licenses/`) |
| Psiphon (Psiphon alone + Aether chain) | `libpsiphon_core.so` | `psiphon-tunnel-core` | Bundled `pt/psiphon-tunnel-core` from official CluvexStudio/aether v2.5.0 Android archive; flags, server list key & initial server entries mirrored from MSN-GUARD `core/aether/src/psiphon.rs` | Psiphon license + notices in `assets/licenses/` |
| SHARD (VLESS/Trojan/VMess/SS pool with `fm`/`cs`/`fp`) | `libxray.so` | Xray-core | v26.12.22 (`finalmask` supported) + MSN-GUARD SHARD URL & outbound mapping | MPL-2.0 / bundled notices |
| Lantern (radiance VPN core with SOCKS/HTTP inbound) | `liblantern_core.so` | [getlantern/lantern](https://github.com/getlantern/lantern) | Built from Lantern Go source (`radiance`) with `novpn` tag + custom CLI wrapper (`aether_lantern_cli`) | GPL-3.0 (Lantern core) |

All licenses and third-party notices are included in `app/src/main/assets/licenses/` and `ThirdParty` folders.

### Aether execution reference
- Transports: `--masque` (QUIC/H3), `--masque --h2` (TCP/HTTP2), `--wg`, `--gool`, `--gool-classic`, `--mim`.
- Flags: `--scan balanced` (non-interactive), `--bind 127.0.0.1:<port>`, `--config <wg.toml>`, `--masque-config <masque.toml>`, optional `--peer host:port` and `--upstream socks5://...` for chaining.
- Identity TOML files persist per engine in `filesDir/engine-work/aether_engine_core/`.

### SHARD mapping reference (MSN-GUARD)
- `fm` → `streamSettings.finalmask` JSON object
- `cs` → `tlsSettings.cipherSuites` / `realitySettings.cipherSuites`
- `fp` → `fingerprint`, `sni` → `serverName`, `pbk`/`sid`/`spx` → Reality public key, short ID, spiderX
- Node pool: `https://raw.githubusercontent.com/mbm110/MSN-GUARD/master/remote/shard-nodes.txt` (with bundled seed fallback).

### Verification
Every engine reports **CONNECTED** only after:
1. Its child process stays alive,
2. Its local SOCKS5 listener accepts TCP connections on `127.0.0.1:<port>`,
3. An end-to-end HTTPS request through that SOCKS5 proxy (`cloudflare.com/cdn-cgi/trace` or `gstatic.com/generate_204`) returns HTTP 2xx.

---

## v1.0.4 notes & source-build binaries

Release APKs on GitHub bundle every native core for `arm64-v8a`, `armeabi-v7a` and `x86_64` (universal APK, ~214 MB). The raw executables in `app/src/main/jniLibs/` are git-ignored so the git repository stays lightweight and under GitHub file-size limits. Before building from source, run `bash scripts/fetch-engine-binaries.sh`.

To rebuild Lantern from Go source instead: clone `getlantern/lantern` (`radiance` module), place `third_party/aether_lantern_cli/main.go` inside the module root, and cross-compile with `GOOS=android GOARCH=arm64 CGO_ENABLED=1` (and `armeabi-v7a` `GOARM=7`, `x86_64`) using tags `novpn,with_gvisor,with_quic,with_wireguard,with_utls,with_grpc`, flags `-buildmode=pie`, and ldflags `-checklinkname=0 -extldflags=-static-libstdc++`. Rename outputs to `liblantern_core.so`.

## v1.0.4 Separate App Engines
- `MultiEngineManager` — Aether (MASQUE H3/H2, WireGuard, Gool, MIM, upstream chaining), SHARD (`fm`/`cs`/`fp` pool), Lantern, Psiphon (region / CDN / Direct).
- `ProxyEngine` — Telegram-style Inside Proxy (`tg://proxy`, `tg://socks`, `t.me/proxy`, `socks5://`, HTTP), MTProto deep-link handoff to Telegram app, and App Total Proxy (local loopback HTTP→upstream bridge + WebView `ProxyController` override; app OkHttp clients resolve `proxyEngine.effectiveProxy()` dynamically).
- `IpIntelEngine` + whalepunk cyberpunk/Dishonored-style rotating 3D globe (Canvas 3D projection with country marker & drag inertia) for exit IP / country / ISP.
- `SubscriptionHunterEngine` — active V2Ray subscription search + TCP node racing + verified node import.
- `ActiveDiscoveryEngine` — GGUF (or API) LLM-planned active search for free OpenAI-compatible AI APIs, gated by explicit user permissions.
- `CacheEngine` — bounded RAM LRU + disk TTL cache (Clear Engine Cache in Settings / Admin).
- Liquid Glass material (`ui/theme/LiquidGlass.kt`) — AGSL SDF rim refraction & spectral dispersion and analytical spring press-stretch/pull physics inspired by moerat.dev/liquid-glass. Settings → Theme Studio toggle & styles.

## Additional cores in v1.2.0 (pni-vpn and MSN-GUARD)

- **Tor (`libtor.so`) and Lyrebird (`liblyrebird.so`)**: extracted from official `hiddenpni-maker/pni-vpn` release `v3.3.3` APKs (`pnifox-arm64-v8a.apk`, `pnifox-armeabi-v7a.apk`, `pnifox-x86_64.apk`, SHA-256 verified against upstream `SHA256SUMS.txt`). Bridge lines and managed-PT launch contract from `mbm110/MSN-GUARD` (`TorManager.kt`, `TorBridges.kt`).
- **sing-box wrapper (`libpnisingbox.so`)**: from `pnifox` `v3.3.3`. Supports `-mode singbox -config <file>` (sing-box with Hysteria2, TUIC, AnyTLS, VLESS, Trojan, VMess, Shadowsocks, SSH, WireGuard endpoints, urltest) and `-mode outline -listen ... -transport ...` (Outline SDK mobileproxy TCP split / TLS fragmentation).
- **PNIFOX Core (`libpnifoxcore.so`)**: from `pnifox` `v3.3.3`. Native Go Cloudflare MASQUE (HTTP/3 with HTTP/2 fallback), STUN preamble, MiM double-hop, and embedded Psiphon-over-MASQUE foreign-IP exit. Flags verified on Android emulator via `-h`.
- **Opera VPN (`liboperaproxy.so`)**: from `pnifox` `v3.3.3`. Surfeasy HTTP CONNECT proxy with `-country`, `-proxy` and `-api-proxy` upstream flags. Flags verified on Android emulator via `-h`.
