package kr.kopatcher.app.model

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import kr.kopatcher.app.engine.ApkFinalizer
import kr.kopatcher.app.engine.UnityVersionReader
import org.json.JSONObject

data class GameEntry(
    val id: String,
    val name: String,
    val edition: String,
    val modVersion: String,
    val sourcePackage: String,
    val targetPackage: String,
    val targetAppName: String,
    val loaderAsset: String,
    val modAsset: String,
    val removeOtherAbis: Boolean,
    val vpnHint: String,
    val dllPath: String, val dllSha: String, val modSha: String, val loaderSha: String,
    val versions: Map<String, String>,
    val artifact:String, val allowed:Set<String>, val sourceCert:String,
    val release:Release?=null, val unavailable:String?=null,
) {
    val version get()=release?.version ?: versions.getValue(dllSha)
    val identity get()=listOf(id,version,modSha,loaderSha,dllSha,targetPackage,targetAppName,release?.moduleId,"production-v2").joinToString("|")
}

data class InstalledPkgInfo @JvmOverloads constructor(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val sourceApkPath: String,
    val isSplitApk: Boolean,
    val updated: Long,
    val signingCertSha256s: Set<String> = emptySet(),
    val appName: String? = null, val unity:String?=null,
    val engineInputs:Boolean=true,
)

data class GameUiState(
    val entry: GameEntry,
    val source: InstalledPkgInfo?,
    val modded: InstalledPkgInfo?,
    val localSignerSha256: String? = null,
    val installed: BuildStamp? = null,
) {
    val signature: Signature get() = when {
        modded == null -> Signature.NEW
        localSignerSha256.isNullOrBlank() || modded.signingCertSha256s.size != 1 -> Signature.UNKNOWN
        localSignerSha256.lowercase() in modded.signingCertSha256s -> Signature.MATCH
        else -> Signature.MISMATCH
    }
    val blocked: String? get() = when {
        source == null -> "원본 게임을 먼저 설치해 주세요."
        source.isSplitApk -> "분할 APK는 지원하지 않습니다."
        source.signingCertSha256s!=setOf(entry.sourceCert) -> "원본 게임의 서명을 확인할 수 없습니다."
        !source.engineInputs -> "원본에 필요한 ARM64 게임 파일이 없습니다. 지원되는 원본을 확인하세요."
        entry.unavailable!=null -> entry.unavailable
        entry.release!=null && entry.release.issue(source)!=null -> entry.release.issue(source)
        entry.release==null -> "승인된 배포 목록을 확인한 뒤 설치할 수 있습니다."
        modded == null -> null
        modded.versionCode > source.versionCode -> "한글판이 더 최신입니다. 원본 게임을 업데이트해 주세요."
        signature == Signature.UNKNOWN -> "서명을 확인하지 못했습니다. 기존 설치기를 유지하고 서명을 다시 확인해 주세요."
        signature == Signature.MISMATCH -> "기존 한글판의 서명이 다릅니다. 처음 사용한 설치기와 키가 필요합니다. 삭제하면 기기 데이터가 사라질 수 있습니다."
        installed == null || installed.version == null -> "내장 모드를 확인할 수 없어 덮어쓰기를 보류했습니다."
        // An identified predecessor is a different product, not a higher GCCanvas version.
        installed.legacyGCMod -> null
        !ReleaseChannel.versionFormat.matches(installed.version) -> "설치된 모드 버전을 확인할 수 없어 덮어쓰기를 보류했습니다."
        installed.version==entry.version && installed.moduleId!=null && entry.release.moduleId!=null &&
            installed.moduleId!=entry.release.moduleId -> "같은 버전의 모듈 정보가 다릅니다. 설치 경로와 채널을 확인하세요."
        higher(installed.version,entry.version) || (installed.version==entry.version &&
            (installed.sha!=entry.dllSha || (installed.modSha!=null && installed.modSha!=entry.modSha))) ->
            "설치된 모드가 더 최신이거나 같은 버전의 다른 구성입니다. 덮어쓰지 않습니다. 채널을 확인해 주세요."
        else -> null
    }
    val matchesMod get()=installed!=null && !installed.legacyGCMod && installed.sha==entry.dllSha &&
        installed.modSha==entry.modSha && installed.loaderSha==entry.loaderSha && installed.version==entry.version &&
        (entry.release?.moduleId==null || entry.release.moduleId==installed.moduleId)
    val action: String get() = when {
        modded == null -> "한글판 만들기"
        installed?.legacyGCMod == true -> "GCCanvas로 전환"
        source != null && (source.versionCode > modded.versionCode || installed?.sourceUpdated!=source.updated) -> if(matchesMod)"게임 업데이트" else "게임·모드 업데이트"
        !matchesMod -> "모드 업데이트"
        modded.appName != entry.targetAppName -> "앱 이름 업데이트"
        else -> "다시 만들기"
    }
    val current: Boolean get() = blocked==null && modded != null && source!=null && source.versionCode == modded.versionCode &&
        matchesMod && installed?.sourceUpdated==source.updated && modded.appName == entry.targetAppName
}
enum class Signature { NEW, MATCH, UNKNOWN, MISMATCH }
fun higher(next:String, old:String):Boolean {
    fun parts(s:String)=s.split(".").map { it.toIntOrNull() ?: -1 }
    val a=parts(next); val b=parts(old)
    if(a.size!=3 || b.size!=3 || (a+b).any { it<0 }) return false
    return a.indices.firstOrNull { a[it]!=b[it] }?.let { a[it]>b[it] } ?: false
}

object GameCatalogLoader {
    fun loadBundled(context: Context): List<GameEntry> {
        val raw = context.assets.open("catalog.json").bufferedReader().use { it.readText() }
        return parse(raw)
    }

    fun parse(jsonText: String): List<GameEntry> {
        val root = JSONObject(jsonText)
        require(root.getInt("schemaVersion")==3)
        val arr = root.getJSONArray("games")
        return buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                add(
                    GameEntry(
                        id = obj.getString("id"),
                        dllPath = obj.getString("dllPath"), dllSha = obj.getString("dllSha"),
                        modSha = obj.getString("modSha"), loaderSha = obj.getString("loaderSha"),
                        versions = obj.getJSONObject("versions").let { versions ->
                            versions.keys().asSequence().associateWith { versions.getString(it) }
                        },
                        name = obj.getString("name"),
                        edition = obj.optString("edition", ""),
                        modVersion = obj.optString("modVersion", ""),
                        sourcePackage = obj.getString("sourcePackage"),
                        targetPackage = obj.getString("targetPackage"),
                        targetAppName = obj.getString("targetAppName"),
                        loaderAsset = obj.optString("loaderAsset", ""),
                        sourceCert = obj.getString("sourceCert"),
                        modAsset = obj.optString("modAsset", ""),
                        artifact = obj.getString("artifact"),
                        allowed = obj.getJSONArray("allowedFiles").let { f->(0 until f.length()).map { f.getString(it) }.toSet() },
                        removeOtherAbis = obj.optBoolean("removeOtherAbis", true),
                        vpnHint = obj.optString("vpnHint", ""),
                    )
                )
            }
        }
    }

    fun inspectInstalled(context: Context, entries: List<GameEntry>): List<GameUiState> {
        val pm = context.packageManager
        val localCert = ApkFinalizer(context).getLocalSignerCertSha256()
        return entries.map { entry ->
            val target=queryPackage(pm,entry.targetPackage,true)
            GameUiState(
                entry = entry,
                source = queryPackage(pm, entry.sourcePackage, includeSignatures = true)?.let {
                    it.copy(unity=runCatching{UnityVersionReader.detectFromApk(it.sourceApkPath)}.getOrNull(),
                        engineInputs=UnityVersionReader.hasEngineInputs(it.sourceApkPath))
                },
                modded = target, installed = target?.let { LegacyGCMod.readInstalled(java.io.File(it.sourceApkPath),entry) },
                localSignerSha256 = localCert,
            )
        }
    }

    // Status reports only need the caller (installed Korean app), not the original game.
    fun inspectReceipt(context: Context, entry: GameEntry): GameUiState {
        val target = queryPackage(context.packageManager,entry.targetPackage,true)
        return GameUiState(entry,null,target,ApkFinalizer(context).getLocalSignerCertSha256(),
            target?.let { BuildStamp.read(java.io.File(it.sourceApkPath),entry) })
    }

    private fun queryPackage(
        pm: PackageManager,
        pkg: String,
        includeSignatures: Boolean,
    ): InstalledPkgInfo? {
        return try {
            val info: PackageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val flags = if (includeSignatures) {
                    PackageManager.GET_SIGNING_CERTIFICATES.toLong()
                } else {
                    0L
                }
                pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(flags))
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                @Suppress("DEPRECATION")
                val flags = if (includeSignatures) PackageManager.GET_SIGNING_CERTIFICATES else 0
                pm.getPackageInfo(pkg, flags)
            } else {
                @Suppress("DEPRECATION")
                val flags = if (includeSignatures) PackageManager.GET_SIGNATURES else 0
                pm.getPackageInfo(pkg, flags)
            }
            val appInfo = info.applicationInfo ?: return null
            val splits = appInfo.splitSourceDirs
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                info.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            val certHashes = if (includeSignatures) extractSigningCertSha256s(info) else emptySet()
            InstalledPkgInfo(
                packageName = pkg,
                versionName = info.versionName ?: "?",
                versionCode = code, updated = info.lastUpdateTime,
                sourceApkPath = appInfo.sourceDir,
                isSplitApk = splits != null && splits.isNotEmpty(),
                signingCertSha256s = certHashes,
                appName = if (includeSignatures) appInfo.loadLabel(pm).toString() else null,
            )
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    private fun extractSigningCertSha256s(info: PackageInfo): Set<String> {
        val result = linkedSetOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo
            val sigs = signingInfo?.apkContentsSigners
                ?: signingInfo?.signingCertificateHistory
            if (sigs != null) {
                for (sig in sigs) {
                    result.add(ApkFinalizer.sha256Hex(sig.toByteArray()).lowercase())
                }
            }
        } else {
            @Suppress("DEPRECATION")
            val sigs = info.signatures
            if (sigs != null) {
                for (sig in sigs) {
                    result.add(ApkFinalizer.sha256Hex(sig.toByteArray()).lowercase())
                }
            }
        }
        return result
    }
}
