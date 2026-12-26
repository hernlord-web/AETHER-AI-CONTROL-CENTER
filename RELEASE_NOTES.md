# AETHER AI Control Center v1.2.0

Major VPN engine, protocol-mixing, IP-change verification, and disconnect lifecycle update — integrating protocols and cores from **QW-Aether**, **pni-vpn (PNIFOX)**, and **MSN-GUARD** without removing any existing features.

## New VPN Protocols & Cores (all existing engines kept)
- **Tor 0.4.9 + Lyrebird** (from pni-vpn / MSN-GUARD): Obfs4 bridges, Meek CDN, Snowflake, custom bridge lines, and `Socks5Proxy` / `TOR_PT_PROXY` chaining. SOCKS5 on `127.0.0.1:18315`.
- **sing-box Multi-Protocol + Outline Anti-DPI** (from pni-vpn): Hysteria2, TUIC v5, AnyTLS, VLESS (incl. Reality), Trojan, VMess, Shadowsocks, SSH, WireGuard endpoints, and multi-link `urltest` pools (`urltest` outbound pool). Outline mobileproxy mode supports `split` / `tlsfrag` specs. SOCKS5 on `127.0.0.1:18316`.
- **AnyTLS dedicated engine** (MSN-GUARD + pni-vpn): `anytls://` link or host/password entry over sing-box `anytls` outbound. SOCKS5 on `127.0.0.1:18317`.
- **PNIFOX Core** (from pni-vpn): native Go Cloudflare MASQUE (HTTP/3 with H2 fallback, STUN preamble), MiM double-hop, and embedded Psiphon foreign-IP exit with country selection. SOCKS5 on `127.0.0.1:18318`.
- **Opera VPN** (from pni-vpn): Surfeasy exit with region selection (EU / AM / AS / SE) and local HTTP→SOCKS5 bridge on `127.0.0.1:18319`.

All new native binaries are downloaded from official upstream release APKs with SHA-256 checksum verification for `arm64-v8a`, `armeabi-v7a`, and `x86_64` (`scripts/fetch-native-deps.sh`).

## Fixed: Protocol Mixing (Aether + Psiphon + all engines)
- Mixing now works in **both directions and for all 9 engines** via per-engine underlay chips and legacy `chainUpstream` links:
  - Psiphon over underlay uses `UpstreamProxyURL` + `LimitTunnelProtocols` with TCP-only Psiphon protocols (QUIC/inproxy excluded because Psiphon disallows them with upstream proxies).
  - Aether uses native `--upstream socks5://127.0.0.1:<port>`. Selecting "via Psiphon" automatically starts Psiphon first if not running, then chains Aether through it.
  - Tor uses `Socks5Proxy` (direct) or managed `TOR_PT_PROXY` for Lyrebird bridges (never both together).
  - SHARD/Xray uses `proxySettings.tag` chaining; sing-box/AnyTLS/WireGuard use `detour: chain-upstream`; PNIFOX Core uses `-upstream-socks`; Opera uses `-proxy` and `-api-proxy`.
- Chain hops start sequentially bottom-up; each hop is verified through its own SOCKS5 port, and the exit engine is marked `isPrimaryExit` so TUN and app proxy point to the final exit.

## Fixed: Real IP Change & Verification
- Root cause: the app excluded itself from TUN (`addDisallowedApplication`) and the IP checker used generic `proxyProvider()` while labeling results "System VPN (TUN)", so checks often went direct.
- IP check now explicitly dials through the active exit engine's SOCKS5 proxy (`checkWithProxy`) with no-cache headers, compares egress against direct pre-connect IP, and never labels a direct connection as tunneled.
- Fixed invalid Psiphon `LimitTunnelProtocols` entries (`FRONTED-MEEK-CDN-*`) that filtered out all servers and prevented Psiphon tunnels from establishing.

## Fixed: Clean VPN & Engine Disconnect
- Stopping the VPN previously closed only TUN while Psiphon/Aether/Lantern/SHARD processes and app proxy ports stayed alive.
- `AetherVpnService` (revoke, Stop All, task removal, `onDestroy`) and `MultiEngineManager` now share one singleton and synchronously terminate all child engine processes, pluggable-transport sessions, and helper bridges, close TUN, reset proxy state, and clear manual app proxy settings.
- Stop/Disconnect is non-blocking and cancels in-flight tunnel scans immediately (generation counter), so Stop works even while a protocol is still searching.

## Testing
- Added JVM unit tests for link parsing, sing-box outbound/detour/urltest JSON, Tor torrc/PT config, and Psiphon upstream config.
- Added Android instrumentation tests for bundled core presence, process cleanup after stop, chain mixing cleanup, System VPN lifecycle, and VPN Front UI tab navigation.
