package kr.kopatcher.app.model

import android.content.Context
import android.os.Build
import kr.kopatcher.app.engine.ApkFinalizer
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipFile
import org.json.JSONObject

fun InputStream.digest256():String = use { input ->
    val sha = MessageDigest.getInstance("SHA-256")
    val buf=ByteArray(128*1024)
    while(true){ val n=input.read(buf); if(n<0) break; sha.update(buf,0,n) }
    sha.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
}

data class BuildStamp @JvmOverloads constructor(val sha:String,val version:String?,val job:String?,val modSha:String?=null,val loaderSha:String?=null,val sourceUpdated:Long?=null,val moduleId:String?=null,
    val legacyGCMod:Boolean=false) {
    companion object {
        fun read(file:File, entry:GameEntry):BuildStamp? = runCatching {
            ZipFile(file).use { read(it,entry) }
        }.getOrNull()

        fun read(zip:ZipFile, entry:GameEntry):BuildStamp? {
            val dll=zip.getEntry("assets/LemonLoader/deployment/"+entry.dllPath) ?: return null
            val hash=zip.getInputStream(dll).digest256()
            val meta=zip.getEntry("assets/kopatcher/build.json")?.let { info ->
                require(info.size in 1..8192)
                JSONObject(zip.getInputStream(info).bufferedReader().use { it.readText() })
            }
            if(meta!=null) require(meta.getString("dllSha")==hash && meta.getString("gameId")==entry.id)
            return BuildStamp(hash,meta?.getString("version") ?: entry.versions[hash],meta?.getString("job"),
                meta?.optString("modSha")?.ifBlank{null},meta?.optString("loaderSha")?.ifBlank{null},meta?.optLong("sourceUpdated"),
                meta?.optString("moduleId")?.takeIf{RuntimeReceipt.uuid.matches(it)})
        }

        fun metadata(entry:GameEntry,source:InstalledPkgInfo,id:String)=JSONObject().apply {
            put("job",id); put("gameId",entry.id); put("target",entry.targetPackage)
            put("appName",entry.targetAppName)
            put("sourceCode",source.versionCode); put("sourceUpdated",source.updated)
            put("dllSha",entry.dllSha); put("version",entry.version)
            put("format",2); put("moduleId",entry.release?.moduleId); put("sourceSigner",entry.sourceCert);put("unity",source.unity)
            put("modSha",entry.modSha); put("loaderSha",entry.loaderSha)
        }.toString().toByteArray()

        @Suppress("DEPRECATION")
        fun verify(ctx:Context,file:File,game:GameUiState,id:String) {
            val info=ctx.packageManager.getPackageArchiveInfo(file.absolutePath,0) ?: error("APK 정보를 읽을 수 없습니다.")
            val code=if(Build.VERSION.SDK_INT>=28) info.longVersionCode else info.versionCode.toLong()
            check(info.packageName==game.entry.targetPackage && code==game.source?.versionCode){"대상 게임 또는 버전 불일치"}
            ZipFile(file).use { apk ->
                val stamp=checkNotNull(read(apk,game.entry)){"설치 파일에 모드가 없습니다."}
                check(stamp.job==id && stamp.sha==game.entry.dllSha &&
                    stamp.modSha==game.entry.modSha && stamp.loaderSha==game.entry.loaderSha && stamp.version==game.entry.version &&
                    stamp.moduleId==game.entry.release?.moduleId && stamp.sourceUpdated==game.source?.updated){"생성한 APK의 모드가 선택한 모드와 다릅니다."}
                for((name,hash) in game.entry.release?.files.orEmpty()){
                    // read() computed the primary digest from this same open archive.
                    val actual=if(name==game.entry.dllPath) stamp.sha else {
                        val asset=checkNotNull(apk.getEntry("assets/LemonLoader/deployment/"+name))
                        apk.getInputStream(asset).digest256()
                    }
                    check(actual==hash){"설치 파일의 모드 구성 불일치"}
                }
            }
            val signer=ApkFinalizer(ctx)
            val cert=signer.getLocalSignerCertSha256()
            check(cert!=null && signer.getApkSignerCertSha256(file)==cert){"설치 파일 서명을 확인할 수 없습니다."}
        }
    }
}
