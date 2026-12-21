package kr.kopatcher.app.model

import java.io.File
import java.util.zip.ZipFile

/** Read-only import of the two GCMod 7.0.3 payloads shipped before GCCanvas.
 * Never use this fallback to validate a newly created APK or as an input to the engine. */
object LegacyGCMod {
    private const val ROOT = "assets/LemonLoader/deployment/"
    private const val MAIN = "Mods/GCMod/GCMod.dll"
    private const val HELPER = "Mods/GCMod/Utility.dll"
    private const val UTILITY_SHA = "2dc77b7de5abb547a8756d2065817af5cb0e3684a048cdfb8182049a85134fa1"
    private val versions = mapOf(
        "21d48b04f2753c0d3cb159e2b4ecc9b9536158c85a26e069eadddb95b40e51cc" to "7.0.3",
        "6269dfdcb8d467b093dc5fb33f1fdf10fc91c1f40afbf3bfe7fbab7c911b56fd" to "7.0.3"
    )

    @JvmStatic
    fun readInstalled(file: File, entry: GameEntry): BuildStamp? {
        if (entry.id != "girlscreation-r18" || entry.targetPackage != "jp.co.fanzagames.girlscreationr.mod" ||
            entry.dllPath != "Mods/GCCanvas.dll") return BuildStamp.read(file, entry)
        return runCatching {
            ZipFile(file).use { apk ->
                val main = apk.getEntry(ROOT + MAIN)
                val helper = apk.getEntry(ROOT + HELPER)
                if (main == null && helper == null) return BuildStamp.read(apk, entry)
                if (main == null || helper == null || apk.getEntry(ROOT + entry.dllPath) != null) return null
                val dlls = apk.entries().asSequence().map { it.name }
                    .filter { it.startsWith(ROOT) && it.endsWith(".dll", ignoreCase = true) }.toList()
                if (dlls.sorted() != listOf(ROOT + MAIN, ROOT + HELPER)) return null
                val stamp = BuildStamp.read(apk, entry.copy(dllPath = MAIN, versions = versions)) ?: return null
                if (stamp.sha !in versions || stamp.version != versions[stamp.sha]) return null
                if (apk.getInputStream(helper).digest256() != UTILITY_SHA) return null
                stamp.copy(legacyGCMod = true)
            }
        }.getOrNull()
    }
}
