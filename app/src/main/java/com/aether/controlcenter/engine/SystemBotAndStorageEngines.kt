package com.aether.controlcenter.engine

import android.content.Context
import com.aether.controlcenter.bot.BotManager
import com.aether.controlcenter.bot.ProactiveService
import com.aether.controlcenter.bot.ReferenceService
import com.aether.controlcenter.bot.TwitterApi
import com.aether.controlcenter.bot.TwitterCredentials
import com.aether.controlcenter.network.ProxyEngine
import com.aether.controlcenter.terminal.TerminalSession
import com.aether.controlcenter.terminal.WorkspaceManager
import com.aether.controlcenter.ui.theme.parseAccentColor
import com.aether.controlcenter.util.CacheEngine
import java.io.File

class CacheManagementEngine(private val cache: CacheEngine) {
    fun summary(): String {
        val s = cache.stats()
        return "RAM entries: ${s.memEntries} • Disk files: ${s.diskFiles} (${s.diskBytes / 1024} KB) • Hit rate: ${s.hits} hits / ${s.misses} misses"
    }
    fun clearAll(): Long = cache.clearAll()
}

class TerminalShellEngine(context: Context) {
    private val manager = WorkspaceManager(File(context.filesDir, "workspace"))
    private val session = TerminalSession(manager)
    val cwd get() = session.cwd
    suspend fun run(command: String): Pair<Int, String> = session.execute(command)
    fun cancel() = session.cancelCurrent()
}

class WorkspaceFileEngine(context: Context) {
    private val manager = WorkspaceManager(File(context.filesDir, "workspace"))
    fun list(path: String = "") = manager.list(path)
    fun read(path: String) = manager.read(path)
    fun write(path: String, text: String) = manager.write(path, text)
    fun delete(path: String) = manager.delete(path)
    fun summary() = manager.sizeSummary()
}

class ThemeStyleEngine {
    fun isValidHex(hex: String): Boolean = parseAccentColor(hex) != null
    fun clampScale(scale: Float): Float = scale.coerceIn(0.8f, 1.4f)
    val glassStyles = listOf("CYBER", "CLEAR", "FROSTED")
}

class StorageAccessEngine(private val context: Context) {
    fun openSystemStorageSettings() = com.aether.controlcenter.ui.screens.StorageActions.openSystemStorageSettings(context)
    fun openFilesFolder() = com.aether.controlcenter.ui.screens.StorageActions.openDeviceFolderPicker(context)
    fun openAllFilesAccess() = com.aether.controlcenter.ui.screens.StorageActions.openAllFilesAccessSettings(context)
    fun internalStorageSummary(): String {
        val dbDir = File(context.filesDir.parentFile, "databases")
        val dbBytes = dbDir.listFiles()?.sumOf { it.length() } ?: 0L
        val wsBytes = File(context.filesDir, "workspace").let { d -> d.walkTopDown().filter { it.isFile }.sumOf { it.length() } }
        return "Databases: ${dbBytes / 1024} KB • Workspace: ${wsBytes / 1024} KB"
    }
}

class TelegramAdminEngine(private val botManager: BotManager) {
    suspend fun isAdmin(botId: String, channelId: String): Result<Boolean> = botManager.isBotAdminOfChannel(botId, channelId)
}

class ReferenceFeedEngine(private val referenceService: ReferenceService) {
    suspend fun sync(sourceId: String): Result<Int> = referenceService.syncSource(sourceId)
    suspend fun syncAllDue(): Int = referenceService.syncDueSources()
}

class ProactiveRuleEngine(private val proactiveService: ProactiveService) {
    suspend fun runNow(ruleId: String): Result<String> = proactiveService.runRuleNow(ruleId)
}

class XOAuthPostEngine {
    fun parseCredentials(json: String): TwitterCredentials {
        val o = org.json.JSONObject(json)
        return TwitterCredentials(
            bearerToken = o.optString("bearerToken", o.optString("bearer", "")),
            consumerKey = o.optString("consumerKey", o.optString("apiKey", "")),
            consumerSecret = o.optString("consumerSecret", o.optString("apiSecret", "")),
            accessToken = o.optString("accessToken", o.optString("access_token", "")),
            accessTokenSecret = o.optString("accessTokenSecret", o.optString("access_token_secret", ""))
        )
    }
    fun canPost(creds: TwitterCredentials): Boolean = creds.hasOAuth1
    suspend fun postText(creds: TwitterCredentials, text: String, proxy: java.net.Proxy? = null): Result<List<String>> =
        runCatching {
            require(creds.hasOAuth1) { "Posting requires all 4 OAuth1 fields (consumerKey, consumerSecret, accessToken, accessTokenSecret). Bearer token can only read." }
            TwitterApi(creds, proxy).postTweet(text)
        }
}


class LiquidGlassShaderEngine {
    val shaderStatus get() = com.aether.controlcenter.ui.theme.LiquidGlassHealth.status
    val usingFallback get() = com.aether.controlcenter.ui.theme.LiquidGlassHealth.usingFallback
    fun healthSummary(): String = "AGSL status: ${shaderStatus.value} • Physics spring model: damped harmonic + rubber pull active"
}
