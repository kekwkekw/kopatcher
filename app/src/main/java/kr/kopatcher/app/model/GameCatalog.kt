package kr.kopatcher.app.model

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import kr.kopatcher.app.engine.ApkFinalizer
import kr.kopatcher.app.engine.UnityVersionReader
import java.io.File
import org.json.JSONObject

// Trusted APK catalog only. Signed feeds select a version, never a host or path.
data class ModOrigin(val repo: String, val fromVersion: String) {
    init {
        require(Regex("[A-Za-z0-9_-]+/[A-Za-z0-9_-][A-Za-z0-9._-]*").matches(repo))
        require(ReleaseChannel.versionFormat.matches(fromVersion))
    }
}

data class GameEntry @JvmOverloads constructor(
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
    val minPatcher: Int = 24,
    val modOrigin: ModOrigin? = null,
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

enum class OverrideKind { UNIDENTIFIED_MOD, DOWNGRADE_CHANNEL, DIFFERENT_SAME_VERSION, UNITY_PATCH_DRIFT, EXPIRED_FEED }
data class OverrideConfirm(val kind: OverrideKind, val title: String, val message: String)

// Capture the exact warnings shown. In particular an approval may expire while
// a dialog or the system permission activity is open.
class PatchRequest(val game: GameUiState) {
    val warnings = game.overrideWarnings
    fun matches(current: GameUiState?, channel: String): Boolean =
        current != null && current == game && current.blocked == null &&
            current.entry.release?.channel == channel && current.overrideWarnings == warnings
}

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
        else -> null
    }
    val overrideWarnings: List<OverrideConfirm> get() {
        if (blocked != null) return emptyList()
        return buildList {
            if (modded != null && signature == Signature.MATCH) {
                if (installed == null || installed.version == null ||
                    (!installed.legacyGCMod && !ReleaseChannel.versionFormat.matches(installed.version))) {
                    add(OverrideConfirm(OverrideKind.UNIDENTIFIED_MOD, "기존 한글판 전환 확인",
                        "이 기기의 서명 키로 만든 한글판이지만 내장 모드를 식별할 수 없습니다. ${entry.version} 버전으로 덮어쓰시겠습니까? 기존 게임 데이터와 서명 키는 유지됩니다."))
                } else if (!installed.legacyGCMod && higher(installed.version, entry.version)) {
                    val ch = if (entry.release?.channel == "stable") "안정판" else "시험판"
                    add(OverrideConfirm(OverrideKind.DOWNGRADE_CHANNEL, "$ch 전환 확인",
                        "현재 설치된 모드(${installed.version})보다 낮은 버전(${entry.version}, $ch)으로 전환합니다. 기존 데이터와 서명 키는 유지됩니다. 계속할까요?"))
                } else if (!installed.legacyGCMod && installed.version == entry.version &&
                    ((installed.moduleId != null && entry.release?.moduleId != null && installed.moduleId != entry.release.moduleId) ||
                        installed.sha != entry.dllSha || (installed.modSha != null && installed.modSha != entry.modSha))) {
                    add(OverrideConfirm(OverrideKind.DIFFERENT_SAME_VERSION, "다른 빌드 교체 확인",
                        "같은 버전(${entry.version})이지만 구성 또는 채널이 다른 빌드입니다. 현재 선택한 배포본으로 교체할까요?"))
                }
            }
            if (entry.release?.unityPatchDrift(source) == true) {
                add(OverrideConfirm(OverrideKind.UNITY_PATCH_DRIFT, "Unity 패치 버전 차이 확인",
                    "원본 게임의 Unity 버전(${source?.unity})이 확인 기준(${entry.release.unity})과 다릅니다. 동일 계열(${ReleaseChannel.unityMajorMinor(entry.release.unity)})이므로 자동 적용을 시도할 수 있습니다. 계속할까요?"))
            }
            if (entry.release?.isExpired() == true) {
                add(OverrideConfirm(OverrideKind.EXPIRED_FEED, "만료된 배포 정보 사용 확인",
                    "저장된 배포 정보의 유효기간이 지났습니다. 온라인 갱신이 불가능한 경우에만 이전 승인본으로 계속 진행하세요."))
            }
        }
    }
    val sourceAdvisory: String? get() =
        if (blocked == null && !current && entry.release != null && source != null &&
            entry.release.isUnverifiedNewerSource(source) && entry.release.unity == source.unity)
            "새 원본(${source.versionName})에 기존 모드를 자동 적용합니다."
        else null

    val matchesMod get()=installed!=null && !installed.legacyGCMod && installed.sha==entry.dllSha &&
        installed.modSha==entry.modSha && installed.loaderSha==entry.loaderSha && installed.version==entry.version &&
        (entry.release?.moduleId==null || entry.release.moduleId==installed.moduleId)
    val action: String get() {
        if (modded == null) return "한글판 만들기"
        if (installed?.legacyGCMod == true) return "GCCanvas로 전환"
        val warnings = overrideWarnings
        return when {
            warnings.any { it.kind == OverrideKind.UNIDENTIFIED_MOD } -> "기존 한글판 전환"
            warnings.any { it.kind == OverrideKind.DOWNGRADE_CHANNEL } ->
                if (entry.release?.channel == "stable") "안정판으로 전환" else "버전 전환"
            warnings.any { it.kind == OverrideKind.DIFFERENT_SAME_VERSION } -> "현재 채널 빌드로 교체"
            source != null && (source.versionCode > modded.versionCode || installed?.sourceUpdated!=source.updated) -> if(matchesMod)"게임 업데이트" else "게임·모드 업데이트"
            !matchesMod -> "모드 업데이트"
            modded.appName != entry.targetAppName -> "앱 이름 업데이트"
            else -> "다시 만들기"
        }
    }
    // Consent to a new build (including recovery) is separate from the installed stamp.
    val current: Boolean get() = blocked==null &&
        modded != null && source!=null && source.versionCode == modded.versionCode &&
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
    private class ScanCache<T : Any> {
        private val values = linkedMapOf<String, T>()

        @Synchronized fun get(key: String, load: () -> T): T {
            values[key]?.let { return it }
            val result = load()
            if (values.size >= 32) values.remove(values.keys.first())
            values[key] = result
            return result
        }
    }

    private data class CachedStamp(val stamp: BuildStamp?)
    private val sourceScanCache = ScanCache<UnityVersionReader.SourceApkInfo>()
    private val modStampCache = ScanCache<CachedStamp>()

    private fun scanKey(info: InstalledPkgInfo) =
        "${info.packageName}|${info.sourceApkPath}|${info.versionCode}|${info.updated}|${File(info.sourceApkPath).length()}"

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
                        minPatcher = obj.optInt("minPatcher", 24),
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
                        modOrigin = obj.optJSONObject("modOrigin")?.let {
                            ModOrigin(it.getString("repo"), it.getString("fromVersion"))
                        },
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
                    val scan = sourceScanCache.get(scanKey(it)) { UnityVersionReader.inspectSourceApk(it.sourceApkPath) }
                    it.copy(unity = scan.unity, engineInputs = scan.engineInputs)
                },
                modded = target,
                installed = target?.let {
                    modStampCache.get("${scanKey(it)}|${entry.id}|${entry.dllPath}") {
                        CachedStamp(LegacyGCMod.readInstalled(File(it.sourceApkPath), entry))
                    }.stamp
                },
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
