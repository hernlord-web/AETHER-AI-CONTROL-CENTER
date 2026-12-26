# VPN Protocols, Mixing & Lifecycle (v1.2.0)

## Bundled native cores

All cores are executed from `nativeLibraryDir` (extracted PIE/static ELF binaries named `lib*.so` so Android packages and extracts them). `scripts/fetch-native-deps.sh` downloads and SHA-256-verifies the PNIFOX release APKs and extracts the new cores for `arm64-v8a`, `armeabi-v7a`, and `x86_64`.

| Engine | Local SOCKS5 | Binary | Source project |
|---|---|---|---|
| Aether (WARP MASQUE/WG/Gool/MiM) | 18311 | `libaether_core.so` | CluvexStudio/Aether (already bundled) |
| Psiphon Tunnel Core | 18312 | `libpsiphon_core.so` | Psiphon (already bundled) |
| SHARD Pool (Xray) | 18313 | `libxray.so` | MSN-GUARD pool (already bundled) |
| Lantern Radiance | 18314 | `liblantern_core.so` | Lantern (already bundled) |
| Tor 0.4.9 + Lyrebird | 18315 | `libtor.so` + `liblyrebird.so` | hiddenpni-maker/pni-vpn v3.3.3 + mbm110/MSN-GUARD bridges/torrc |
| sing-box Multi-Protocol & Outline | 18316 | `libpnisingbox.so` | hiddenpni-maker/pni-vpn v3.3.3 (sing-box wrapper with `singbox` and `outline` modes) |
| AnyTLS | 18317 | `libpnisingbox.so` (sing-box `anytls` outbound) | mbm110/MSN-GUARD + hiddenpni-maker/pni-vpn |
| PNIFOX Core (MASQUE H3/H2, MiM, Foreign-IP) | 18318 | `libpnifoxcore.so` | hiddenpni-maker/pni-vpn v3.3.3 |
| Opera VPN (Surfeasy + local SOCKS5 bridge) | 18319 | `liboperaproxy.so` (+ `libpnisingbox.so` HTTP→SOCKS5 bridge) | hiddenpni-maker/pni-vpn v3.3.3 |

## Protocol mixing (chaining)

Each engine keeps its own fixed local SOCKS5 port (Opera's local SOCKS5 listener is a sing-box HTTP-outbound bridge in front of Opera's local HTTP CONNECT port `18519`).

When mixing for exit engine **E** with selected `chainUnderlays = [U1, U2]`:

1. `U1` starts first and verifies end-to-end HTTPS through its own SOCKS5 port (optionally through `chainUpstream`).
2. `U2` starts next, dialing its tunnel **through `U1`'s SOCKS5 port**, and verifies HTTPS through its own SOCKS5 port.
3. **E** starts last, dialing through `U2`'s SOCKS5 port, and verifies HTTPS through the full chain.
4. System VPN TUN (hev-socks5-tunnel) and app-level proxy point to **E's** local SOCKS5 port. The exit IP reported by IP Check is therefore **E's egress IP**, verified by an explicit SOCKS5 connection to `127.0.0.1:<E.socksPort>`.

Native upstream mechanisms used per engine:

- **Psiphon**: `UpstreamProxyURL` JSON config key + `PSIPHON_CHAINED` tunnel protocols. (An `UpstreamProxyURL` on Psiphon means Psiphon dials its tunnel through the underlay; the final target sees Psiphon's egress IP.)
- **Aether**: `--upstream socks5://127.0.0.1:<underlayPort>` (native Aether flag).
- **Tor**:
  - Direct (no bridges): `Socks5Proxy host:port` in `torrc`.
  - Bridges: Lyrebird runs in managed mode with `TOR_PT_PROXY=socks5://127.0.0.1:<port>` and Tor uses `ClientTransportPlugin <name> socks5 <listener>`. `Socks5Proxy` is deliberately omitted on bridge rungs because Tor rejects that combination.
- **SHARD (Xray)**: `proxySettings.tag = "chain-upstream"` on pool outbounds + a SOCKS outbound to the underlay port.
- **sing-box / AnyTLS**: `detour: "chain-upstream"` on proxy outbounds (`chain-upstream` is a SOCKS5 outbound to the underlay port). WireGuard endpoints also support `route.final` tag routing. Multi-link pools use a `urltest` group.
- **PNIFOX Core**: `-upstream-socks socks5://127.0.0.1:<underlayPort>`.
- **Opera VPN**: `-proxy` and `-api-proxy` `socks5://127.0.0.1:<underlayPort>`.
- **Lantern**: has no verified upstream-chain flag. It can act as an underlay for any other engine; selecting Lantern as an overlay above an upstream reports a clear configuration error instead of silently running unchained.
- **Outline mobileproxy mode**: standalone or underlay only (Outline transport specs have no generic SOCKS upstream flag).

Passing a legacy `chainUpstream` like `socks5://127.0.0.1:18312` (Aether's "via Psiphon" chip) automatically starts that local engine first if it is not already running, and then points Aether `--upstream` at it.

## Why IP now changes and verifies truthfully

Previously the app excluded itself from TUN (`addDisallowedApplication`) and `IpIntelEngine` used `proxyProvider()` (which could be `null` depending on `ProxyEngine.mode`) while labeling the route `"System VPN (TUN)"`. The IP check therefore hit the internet directly.

Now `VpnFrontViewModel.checkIp()` and `CountryIpCheckEngine` explicitly build a `Proxy(Type.SOCKS, 127.0.0.1, exitEnginePort)` from `multiEngine.activeSocksProxy()` and run `IpIntelEngine.checkWithProxy(...)` with no-cache headers. If no engine or VPN proxy is running, the result is labeled and treated as Direct.

## Clean disconnect (VPN off)

`AetherVpnService` and `MultiEngineManager` share one singleton instance. On disconnect / Stop All / system VPN revoke / `onDestroy` / task removal:

1. Cancel in-flight `establishTunnel` and stats jobs; bump `startGeneration` so in-flight engine startup loops abort instead of spawning new hops after Stop.
2. `TProxyStopService()` and close TUN file descriptor.
3. Reset `VpnUiState` and remove foreground notification.
4. `MultiEngineManager.emergencyStopAllSync()` synchronously destroys tracked child processes (including Lyrebird PT sessions, sing-box Opera bridges, Opera HTTP daemon) and sweeps `/proc` for remaining processes of our own UID matching our engine binaries in engine work directories — never killing unrelated `xray-work` app-proxy processes.
5. Clear manual app proxy host/port and stop `XrayProcessManager` via the application scope.

`stop()`/`stopAll()` do not block on the start mutex, so Stop works immediately even during a 3-minute tunnel scan.
