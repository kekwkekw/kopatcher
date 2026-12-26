package kr.kopatcher.app.engine

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.system.Os
import kr.kopatcher.app.BuildConfig
import kr.kopatcher.app.model.GameUiState
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object DiagnosticLog {
    private const val MAX_RAW_BYTES = 128 * 1024
    private val dataPath = Regex("/data/(?:user/[0-9]+|data)/[^/\\s]+")
    private val storagePath = Regex("(?:/storage/emulated/[0-9]+|/sdcard)")
    private val emailPattern = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val authHeader = Regex("(?i)(Authorization|Cookie|Set-Cookie)\\s*:\\s*[^\\r\\n]+")

    fun sanitize(raw: String): String {
        return raw
            .replace(authHeader, "$1: <redacted>")
            .replace(emailPattern, "<redacted-email>")
            .replace(dataPath, "<app-data>")
            .replace(storagePath, "<storage>")
    }

    fun buildExport(ctx: Context, games: List<GameUiState>, rawLog: String): String {
        val am = ctx.getSystemService(ActivityManager::class.java)
        val mem = ActivityManager.MemoryInfo()
        runCatching { am?.getMemoryInfo(mem) }
        val totalMb = mem.totalMem / (1024L * 1024L)
        val availMb = mem.availMem / (1024L * 1024L)
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        val trimmed = if (rawLog.length > MAX_RAW_BYTES) rawLog.takeLast(MAX_RAW_BYTES) else rawLog
        return buildString {
            appendLine("=== KoPatcher Diagnostic Export ===")
            appendLine("Generated: $now")
            appendLine("App: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Android: API ${Build.VERSION.SDK_INT}, ABIs=${Build.SUPPORTED_ABIS.joinToString(",")}")
            appendLine("Memory: total=${totalMb}MB avail=${availMb}MB")
            for (g in games) {
                appendLine(
                    "Game[${g.entry.id}]: source=${g.source?.versionName ?: "none"}(${g.source?.versionCode ?: -1}, unity=${g.source?.unity ?: "?"}) " +
                        "modded=${g.modded?.versionName ?: "none"}(${g.modded?.versionCode ?: -1}) " +
                        "installedMod=${g.installed?.version ?: "none"} sig=${g.signature}"
                )
            }
            appendLine("=== last_patch.log (sanitized) ===")
            append(sanitize(trimmed))
            if (!endsWith('\n')) append('\n')
        }
    }

    fun writeExportFile(ctx: Context, games: List<GameUiState>): File? {
        val src = File(ctx.filesDir, "last_patch.log")
        if (!src.isFile || src.length() <= 0L) return null
        val raw = runCatching { src.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        val content = buildExport(ctx, games, raw)
        val dir = File(ctx.filesDir, "diag").apply { mkdirs() }
        val dst = File(dir, "kopatcher-diagnostic.txt")
        val tmp = File(dir, "kopatcher-diagnostic.txt.tmp")
        try {
            FileOutputStream(tmp).use { it.write(content.toByteArray(Charsets.UTF_8)); it.fd.sync() }
            Os.rename(tmp.path, dst.path)
            return dst
        } finally {
            tmp.delete()
        }
    }
}
