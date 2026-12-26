package kr.kopatcher.app.model

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kr.kopatcher.app.BuildConfig
import kr.kopatcher.app.engine.ApkFinalizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.*
import java.nio.file.Files
import java.nio.file.LinkOption

data class PatcherRelease(val serial:Long,val code:Long,val version:String,val sha:String,
    val size:Long,val until:Long,val enabled:Boolean,val summary:String) {
    fun matchesClient()=when {
        code>BuildConfig.VERSION_CODE -> higher(version,BuildConfig.VERSION_NAME)
        code<BuildConfig.VERSION_CODE -> higher(BuildConfig.VERSION_NAME,version)
        else -> version==BuildConfig.VERSION_NAME
    }
    val newer get()=enabled && code>BuildConfig.VERSION_CODE && matchesClient() && until>System.currentTimeMillis()/1000
    fun accepts(next:PatcherRelease)=next==this || (next.serial>serial &&
        (next.code>code && higher(next.version,version) ||
         next.code==code && next.version==version && next.sha==sha && next.size==size))
}

object PatcherUpdate {
    private val transfer=Mutex()
    class StorageException : IOException("패치기 저장 공간이 부족합니다. 공간을 확보한 뒤 다시 시도하세요.")
    @Volatile private var scanned=false
    private val completed=Regex("KoPatcher-([0-9a-f]{64})[.]apk")
    private val temporary=Regex("update-[0-9]{1,20}[.]apk")

    @Suppress("DEPRECATION")
    private fun installedSigner(ctx:Context):String {
        val certs = if (Build.VERSION.SDK_INT >= 28) {
            ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo?.apkContentsSigners
        } else {
            ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES).signatures
        }
        return ApkFinalizer.sha256Hex(requireNotNull(certs?.singleOrNull()).toByteArray())
    }

    // Own transfer before inspecting files. Only final, verified APKs ever reach
    // FileProvider. A newer APK may still be open in Android's installer.
    @Suppress("DEPRECATION")
    private fun cleanOnce(ctx:Context) {
        if(scanned)return
        scanned=true
        val dir=File(ctx.cacheDir,"output")
        if(Files.isSymbolicLink(dir.toPath()))return
        val prefs=ctx.getSharedPreferences("patcher-update",0)
        val partial=runCatching{prefs.getString("temporary",null)}.getOrNull()
        if(partial!=null && temporary.matches(partial)){
            val file=File(dir,partial)
            if(!file.exists() || (Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS) && file.delete()))
                prefs.edit().remove("temporary").apply()
        }
        val signer by lazy{installedSigner(ctx)}
        for(file in dir.listFiles().orEmpty())runCatching {
            val match=completed.matchEntire(file.name) ?: return@runCatching
            if(!Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS))return@runCatching
            if(file.length() !in 1..200000000L)return@runCatching
            val info=ctx.packageManager.getPackageArchiveInfo(file.path,0) ?: return@runCatching
            val code=if(Build.VERSION.SDK_INT>=28)info.longVersionCode else info.versionCode.toLong()
            if(info.packageName!=ctx.packageName || code !in 1L..BuildConfig.VERSION_CODE.toLong())return@runCatching
            if(file.inputStream().digest256()==match.groupValues[1] &&
                ApkFinalizer(ctx).getApkSignerCertSha256(file)==signer)file.delete()
        }
    }
    private const val url="https://raw.githubusercontent.com/kekwkekw/kopatcher/main/channels/patcher/stable.json"
    private fun decode(ctx:Context,raw:ByteArray):PatcherRelease {
        val d=ReleaseChannel.verified(raw,ReleaseChannel.key(ctx))
        require(d.getInt("schema")==1 && d.getString("package")==BuildConfig.APPLICATION_ID &&
            d.getString("channel")=="stable" && d.getString("type")=="patcher")
        val issue=d.getLong("issued")
        val r=PatcherRelease(d.getLong("serial"),d.getLong("code"),d.getString("version"),
            d.getString("sha256"),d.getLong("bytes"),d.getLong("expires"),d.getBoolean("enabled"),
            d.getString("summary").take(150))
        if(issue>System.currentTimeMillis()/1000+3600)throw ClockSkewException()
        require(r.serial>0 && r.code>0 && r.size in 1..200000000L &&
            r.until-issue in 1L..31536000L && ReleaseChannel.versionFormat.matches(r.version) &&
            r.sha.matches(Regex("[0-9a-f]{64}")) && r.matchesClient())
        return r
    }
    internal fun cached(ctx:Context):FeedState {
        val p=ctx.getSharedPreferences("patcher-update",0)
        val prior=runCatching{p.getString("approved",null)?.let{decode(ctx,it.toByteArray())}}.getOrNull()
        val checked=if(prior==null)0L else runCatching{p.getLong("checked",0)}.getOrDefault(0L)
        return FeedState(app=prior,checked=checked)
    }

    internal fun refresh(ctx:Context,force:Boolean=false,onCached:(FeedState)->Unit={}):FeedState {
        // Do not hold up the first listing or re-read large APKs on every resume.
        if(!scanned){
            val app=ctx.applicationContext
            CoroutineScope(Dispatchers.IO).launch{transfer.withLock{runCatching{cleanOnce(app)}}}
        }
        val prior=cached(ctx)
        onCached(prior)
        return try {
            val prefs=ctx.getSharedPreferences("patcher-update",0)
            val savedEtag=if(prior.app!=null && !prior.expired)prefs.getString("etag",null) else null
            val resp=ReleaseChannel.getMetadata(ReleaseChannel.metadataUrl(url,force),65536,savedEtag)
            if(resp.notModified){
                require(prior.app!=null && !prior.expired)
                val checked=System.currentTimeMillis()
                val editor=prefs.edit().putLong("checked",checked)
                resp.etag?.let{editor.putString("etag",it)}
                if(!editor.commit())return prior.copy(error="패치기 목록 저장 실패 · 저장 공간을 확인하세요.")
                return FeedState(app=prior.app,checked=checked)
            }
            val result=decode(ctx,resp.bytes)
            val checked=System.currentTimeMillis()
            require(result.until>checked/1000 && (prior.app==null || prior.app.accepts(result)))
            val editor=prefs.edit().putLong("checked",checked)
                .putString("approved",String(resp.bytes,Charsets.UTF_8))
            if(resp.etag==null)editor.remove("etag") else editor.putString("etag",resp.etag)
            val saved=editor.commit()
            if(!saved)return FeedState(app=result,error="패치기 목록 저장 실패 · 저장 공간을 확인하세요.")
            FeedState(app=result,checked=checked)
        }catch(e:Exception){
            prior.copy(error=when {
                e.message=="HTTP 404" -> "패치기 공개 목록 없음"
                e is java.net.SocketTimeoutException -> "패치기 목록 응답 시간 초과"
                e is IOException -> "패치기 연결 실패"
                e is ClockSkewException -> "기기 날짜·시간이 맞지 않습니다. 자동 날짜·시간 설정을 확인하세요."
                else -> "패치기 목록 검증 실패"
            })
        }
    }
    @Suppress("DEPRECATION")
    suspend fun download(ctx:Context,r:PatcherRelease,session:FeedSession,
        onProgress:(Long,Long)->Unit={ _,_ -> }):File=transfer.withLock {
        // A cancelled download can still be blocked inside a socket read. Only the current
        // owner may touch the output and it must check cancellation before publishing it.
        val owner=currentCoroutineContext()
        owner.ensureActive()
        runCatching{cleanOnce(ctx)}
        owner.ensureActive()
        val approved=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
            session.refresh(ctx,null,FeedKey.APP,true,"install")?.await()
        }
        require(r.newer && approved?.confirmed==true && approved.app==r){"배포 정보가 변경됐거나 연결할 수 없습니다. 다시 확인하세요."}
        val dir=File(ctx.cacheDir,"output").apply{mkdirs()}
        if(Files.isSymbolicLink(dir.toPath()))throw IOException("잘못된 캐시 경로")
        val dst=File(dir,"KoPatcher-"+r.sha+".apk")
        fun correctBytes(file:File)=file.isFile && file.length()==r.size && file.inputStream().digest256()==r.sha
        fun verify(file:File) {
            owner.ensureActive()
            val pm=ctx.packageManager
            val apk=requireNotNull(pm.getPackageArchiveInfo(file.path,0))
            val code=if(Build.VERSION.SDK_INT>=28)apk.longVersionCode else apk.versionCode.toLong()
            require(apk.packageName==ctx.packageName && code==r.code && apk.versionName==r.version)
            val expected=installedSigner(ctx)
            require(ApkFinalizer(ctx).getApkSignerCertSha256(file)==expected && r.newer && cached(ctx).app==r)
            owner.ensureActive()
        }
        if(runCatching{correctBytes(dst)}.getOrDefault(false)){
            verify(dst)
            onProgress(r.size,r.size)
            return@withLock dst
        }
        owner.ensureActive()
        val required=r.size+8388608L
        if(dir.usableSpace<=required)throw StorageException()
        val prefs=ctx.getSharedPreferences("patcher-update",0)
        var partial:File?=null
        try {
            val file=File.createTempFile("update-",".apk",dir).also{partial=it}
            // Never infer ownership of an arbitrary, incomplete APK from its name.
            if(!prefs.edit().putString("temporary",file.name).commit())throw IOException("임시 파일 정보 저장 실패")
            val address="https://github.com/kekwkekw/kopatcher/releases/download/kopatcher-v"+r.version+"/KoPatcher-v"+r.version+".apk"
            ReleaseChannel.downloadResumable(address,r.size,file,checkActive={owner.ensureActive()},onProgress=onProgress)
            owner.ensureActive()
            require(correctBytes(file))
            verify(file)
            android.system.Os.rename(file.path,dst.path)
            dst
        }catch(e:IOException){
            if(dir.usableSpace<=required-(partial?.length() ?: 0L))throw StorageException()
            throw e
        }finally{
            partial?.let{if(it.delete() || !it.exists())prefs.edit().remove("temporary").apply()}
        }
    }
}
