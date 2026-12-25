package com.aether.controlcenter.network

/**
 * Matches src/hev-jni.c registered class com/aether/controlcenter/network/HevJniBridge
 * built in :tun2socks with PKGNAME/CLSNAME flags. MIT License, heiher/hev-socks5-tunnel.
 */
object HevJniBridge {
    @Volatile private var loaded = false

    @Synchronized
    fun load() {
        if (!loaded) {
            System.loadLibrary("hev-socks5-tunnel")
            loaded = true
        }
    }

    external fun TProxyStartService(configPath: String, fd: Int): Boolean
    external fun TProxyStopService(): Boolean
    external fun TProxyIsRunning(): Boolean
    external fun TProxyGetStats(): LongArray
}
