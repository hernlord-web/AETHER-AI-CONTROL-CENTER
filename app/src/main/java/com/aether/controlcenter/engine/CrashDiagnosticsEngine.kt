package com.aether.controlcenter.engine

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Records uncaught JVM crash stack traces before handing off to Android's default handler. */
class CrashDiagnosticsEngine(private val context: Context) {
    private val dir = File(context.filesDir, "diagnostics")
    private val file get() = File(dir, "last_crash.txt")

    fun install() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, ex ->
            runCatching {
                dir.mkdirs()
                val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                file.writeText("Time: $stamp\nThread: ${thread.name}\n\n${ex.stackTraceToString()}")
            }
            prev?.uncaughtException(thread, ex) ?: android.os.Process.killProcess(android.os.Process.myPid())
        }
    }

    fun lastReport(): String? = if (file.exists()) runCatching { file.readText().take(8000) }.getOrNull() else null
    fun clear() { runCatching { if (file.exists()) file.delete() } }
}
