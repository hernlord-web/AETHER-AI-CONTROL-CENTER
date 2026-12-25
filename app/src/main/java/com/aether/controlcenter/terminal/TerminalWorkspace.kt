package com.aether.controlcenter.terminal

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Sandboxed file workspace rooted in app filesDir/workspace. */
class WorkspaceManager(val rootDir: File) {
    init { rootDir.mkdirs() }

    fun safeFile(relPath: String): File {
        val cleanRel = relPath.trim().removePrefix("/").ifBlank { "." }
        val rootCanon = rootDir.canonicalFile
        val target = File(rootCanon, cleanRel).canonicalFile
        require(target.path == rootCanon.path || target.path.startsWith(rootCanon.path + File.separator)) {
            "Path escapes workspace root (sandbox enforced)"
        }
        return target
    }

    fun relativePath(f: File): String {
        val rp = rootDir.canonicalPath
        val cp = f.canonicalPath
        return if (cp == rp) "" else cp.removePrefix("$rp/")
    }

    fun list(relPath: String = ""): List<File> {
        val dir = safeFile(relPath)
        require(dir.exists() && dir.isDirectory) { "Directory does not exist: $relPath" }
        return dir.listFiles()?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() })) ?: emptyList()
    }

    fun read(relPath: String, maxBytes: Int = 1_500_000): String {
        val f = safeFile(relPath)
        require(f.isFile) { "Not a file: $relPath" }
        val bytes = f.readBytes()
        require(bytes.size <= maxBytes) { "File too large to edit in app (> ${maxBytes / 1024} KB)" }
        return String(bytes, Charsets.UTF_8)
    }

    fun write(relPath: String, content: String) {
        val f = safeFile(relPath)
        f.parentFile?.mkdirs()
        f.writeText(content, Charsets.UTF_8)
    }

    fun mkdir(relPath: String): File {
        val f = safeFile(relPath)
        require(f.mkdirs() || f.isDirectory) { "Could not create folder $relPath" }
        return f
    }

    fun delete(relPath: String) {
        val f = safeFile(relPath)
        require(f.path != rootDir.canonicalPath) { "Cannot delete workspace root" }
        if (f.exists()) f.deleteRecursively()
    }

    fun sizeSummary(relDir: String = ""): String {
        val dir = safeFile(relDir)
        var bytes = 0L; var count = 0
        dir.walkTopDown().maxDepth(4).forEach { if (it.isFile) { bytes += it.length(); count++ } }
        return "$count file(s), ${bytes / 1024} KB"
    }
}

/** Interactive-like shell session tracking cwd and streaming output. */
class TerminalSession(
    private val workspace: WorkspaceManager,
    private val shellPath: String = defaultShell(),
    private val timeoutMs: Long = 60_000L
) {
    companion object {
        fun defaultShell(): String = if (File("/system/bin/sh").exists()) "/system/bin/sh" else "/bin/sh"
        private const val MARKER = "__AETHER_CWD__"
    }

    @Volatile var cwd: String = ""
        private set
    @Volatile private var currentProcess: Process? = null
    private val mutex = Mutex()
    private val history = ArrayList<String>()

    init {
        cwd = runCatching { workspace.safeFile("").canonicalPath }.getOrDefault(workspace.rootDir.canonicalPath)
    }

    fun commandHistory(): List<String> = synchronized(history) { history.toList() }

    suspend fun execute(command: String, onOutput: suspend (String) -> Unit = {}): Pair<Int, String> = withContext(Dispatchers.IO) {
        mutex.withLock {
            val cmd = command.trim()
            if (cmd.isEmpty()) return@withContext (0 to "")
            synchronized(history) { if (history.lastOrNull() != cmd) history.add(cmd) }
            if (history.size > 200) synchronized(history) { history.removeAt(0) }

            val workDir = File(cwd).let { if (it.isDirectory && runCatching { workspace.safeFile(workspace.relativePath(it)) }.isSuccess) it else workspace.rootDir.canonicalFile }
            // Wrap command so PWD after execution is reported on a unique marker line
            val fullScript = buildString {
                append("cd '").append(workDir.absolutePath.replace("'", "'\\''")).append("' && {\n")
                append(cmd)
                append("\n}\n__aether_rc=\$?\nprintf '\\n$MARKER%s\\n' \"\$PWD\"\nexit \$__aether_rc")
            }
            val pb = ProcessBuilder(shellPath, "-c", fullScript)
                .directory(workDir)
                .redirectErrorStream(true)
            pb.environment()["HOME"] = workspace.rootDir.canonicalPath
            pb.environment()["PWD"] = workDir.absolutePath
            pb.environment()["PATH"] = "/system/bin:/product/bin:/vendor/bin:/sbin"
            pb.environment()["TMPDIR"] = File(workspace.rootDir, ".tmp").apply { mkdirs() }.absolutePath

            val p = pb.start()
            currentProcess = p
            val outputBuf = StringBuilder()
            val job = async {
                try {
                    p.inputStream.bufferedReader(Charsets.UTF_8).useLines { seq ->
                        seq.forEach { line ->
                            if (line.startsWith(MARKER)) {
                                val newPwd = line.removePrefix(MARKER).trim()
                                if (newPwd.isNotBlank() && runCatching { workspace.safeFile(workspace.relativePath(File(newPwd))) }.isSuccess) {
                                    cwd = newPwd
                                }
                            } else {
                                val emitted = if (line.isNotEmpty()) line else ""
                                outputBuf.append(emitted).append('\n')
                                onOutput(emitted)
                            }
                        }
                    }
                } catch (_: Exception) {}
            }
            val finished = kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { withContext(Dispatchers.IO) { p.waitFor() } }
            if (finished == null) {
                runCatching { p.destroyForcibly() }
                onOutput("Command timed out after ${timeoutMs / 1000}s")
            }
            job.join()
            currentProcess = null
            val exitCode = if (finished != null) finished else -1
            exitCode to outputBuf.toString().trimEnd()
        }
    }

    fun cancelCurrent() {
        currentProcess?.let { p ->
            runCatching { p.destroy() }
            Thread { runCatching { if (p.isAlive) p.destroyForcibly() } }.apply { isDaemon = true }.start()
        }
    }
}
