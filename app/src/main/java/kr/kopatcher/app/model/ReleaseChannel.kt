package kr.kopatcher.app.model

import android.content.Context
import java.util.Base64
import kr.kopatcher.app.BuildConfig
import org.json.JSONObject
import java.io.*
import java.net.URL
import java.net.SocketTimeoutException
import android.os.SystemClock
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.zip.ZipFile
import javax.net.ssl.HttpsURLConnection

internal class ClockSkewException : IllegalArgumentException("clock skew")
internal data class MetadataResponse(val notModified: Boolean, val bytes: ByteArray, val etag: String?)

data class Release @JvmOverloads constructor(val serial:Long, val version:String, val bytes:Long, val sha:String,
    val files:Map<String,String>, val expires:Long, val codes:Set<Long>, val unity:String,
    val minimum:Int, val enabled:Boolean, val summary:String, val channel:String, val moduleId:String?=null,
    val minSourceCode:Long?=null, val blockedCodes:Set<Long> = emptySet(), val loaderSha:String="") {
    // Keep the original Java copy signature for callers built against the previous release.
    @JvmName("copy")
    internal fun copyForJava(serial:Long, version:String, bytes:Long, sha:String, files:Map<String,String>,
        expires:Long, codes:Set<Long>, unity:String, minimum:Int, enabled:Boolean, summary:String,
        channel:String, moduleId:String?) = copy(serial,version,bytes,sha,files,expires,codes,unity,
            minimum,enabled,summary,channel,moduleId,minSourceCode,blockedCodes,loaderSha)

    fun filename(entry:GameEntry)=entry.artifact+"-v"+version+".zip"
    val effectiveMinSourceCode:Long? get()=minSourceCode ?: codes.minOrNull()
    fun isExpired(nowSec:Long=System.currentTimeMillis()/1000):Boolean = expires<=nowSec
    fun unityPatchDrift(source:InstalledPkgInfo?):Boolean =
        source!=null && source.unity!=null && source.unity!=unity &&
            ReleaseChannel.unityMajorMinor(source.unity)==ReleaseChannel.unityMajorMinor(unity)
    fun isUnverifiedNewerSource(source:InstalledPkgInfo?):Boolean {
        val floor=effectiveMinSourceCode
        return source!=null && source.versionCode !in codes && (floor==null || source.versionCode>=floor) &&
            source.versionCode !in blockedCodes &&
            ReleaseChannel.unityMajorMinor(source.unity)==ReleaseChannel.unityMajorMinor(unity)
    }
    fun issue(source:InstalledPkgInfo?):String? = when {
        !enabled -> "배포가 일시 중단됐습니다."
        minimum>BuildConfig.VERSION_CODE -> "이 모드를 적용하려면 패치기 업데이트가 필요합니다."
        source!=null && source.versionCode in blockedCodes ->
            "현재 원본 게임 버전(${source.versionName})은 호환성 문제로 일시 차단됐습니다. 모드 업데이트를 기다려 주세요."
        source!=null && effectiveMinSourceCode?.let { source.versionCode<it }==true ->
            "호환되는 원본이 필요합니다. 원본 게임을 업데이트한 뒤 이 화면으로 돌아오세요."
        source!=null && (source.unity==null || ReleaseChannel.unityMajorMinor(source.unity)!=ReleaseChannel.unityMajorMinor(unity)) ->
            "원본 게임의 엔진 버전(${source.unity ?: "미확인"})이 변경돼 호환 확인이 필요합니다. 모드 업데이트를 기다려 주세요."
        else -> null
    }
}

object ReleaseChannel {
    private const val channelRepo="kekwkekw/kopatcher"
    private val hex=Regex("[0-9a-f]{64}")
    internal val versionFormat=Regex("(?:0|[1-9][0-9]{0,5})(?:[.](?:0|[1-9][0-9]{0,5})){2}")
    private val unityFormat=Regex("^([1-9][0-9]*\\.[0-9]+)\\..*")
    internal fun unityMajorMinor(version:String?):String? =
        version?.let { unityFormat.matchEntire(it)?.groupValues?.get(1) }

    internal fun isAllowedHost(host:String):Boolean {
        val h=host.lowercase(java.util.Locale.ROOT)
        return h=="github.com" || h=="githubusercontent.com" || h.endsWith(".githubusercontent.com")
    }

    internal fun isSafeModPath(path:String):Boolean {
        if(path.isEmpty() || path.startsWith('/') || path.any { it=='\\' || it.code<0x20 || it.code==0x7f })return false
        if(path.split('/').any { it.isEmpty() || it=="." || it==".." })return false
        return path.startsWith("Mods/") || path.startsWith("UserData/") ||
            path.startsWith("Plugins/") || path.startsWith("UserLibs/")
    }

    internal fun metadataUrl(baseUrl:String,force:Boolean,nowMs:Long=System.currentTimeMillis()):String =
        if(force)"$baseUrl?v=${nowMs / 60_000L}" else baseUrl

    private fun <T> request(address:String,checkActive:()->Unit,configure:(HttpsURLConnection)->Unit,
        read:(HttpsURLConnection,Int)->T):T {
        var url=URL(address)
        repeat(6) {
            checkActive()
            require(url.protocol=="https" && isAllowedHost(url.host) && url.port in listOf(-1,443) && url.userInfo==null)
            val c=url.openConnection() as HttpsURLConnection
            try {
                c.instanceFollowRedirects=false
                c.useCaches=false
                c.setRequestProperty("User-Agent","KoPatcher/"+BuildConfig.VERSION_NAME)
                c.setRequestProperty("Accept-Encoding","identity")
                configure(c)
                val code=c.responseCode
                checkActive()
                if(code !in listOf(301,302,303,307,308))return read(c,code)
                url=URL(url,requireNotNull(c.getHeaderField("Location")))
            } finally { c.disconnect() }
        }
        error("다운로드 경로 확인 실패")
    }

    internal fun getMetadata(address:String,max:Long,etag:String?=null,checkActive:()->Unit={}):MetadataResponse {
        val deadline=SystemClock.elapsedRealtime()+18_000L
        fun timeout(limit:Int):Int {
            val remaining=deadline-SystemClock.elapsedRealtime()
            if(remaining<=0)throw SocketTimeoutException()
            return minOf(remaining,limit.toLong()).toInt()
        }
        fun checkDeadline() {
            checkActive()
            timeout(10000)
        }
        return request(address,::checkDeadline,{ c ->
            c.connectTimeout=timeout(8000)
            c.readTimeout=timeout(10000)
            if(!etag.isNullOrBlank())c.setRequestProperty("If-None-Match",etag)
        }) { c,code ->
            if(code==304)return@request MetadataResponse(true,ByteArray(0),c.getHeaderField("ETag") ?: etag)
            if(code!=200)throw IOException("HTTP $code")
            require(c.contentLengthLong<=max)
            val buf=ByteArrayOutputStream()
            c.inputStream.use { stream ->
                copyLimited(stream,buf,max,checkActive={
                    checkActive()
                    c.readTimeout=timeout(10000)
                })
            }
            MetadataResponse(false,buf.toByteArray(),c.getHeaderField("ETag"))
        }
    }

    internal fun get(address:String,max:Long,output:OutputStream,metadata:Boolean=false,checkActive:()->Unit={}) {
        if(metadata){
            val resp=getMetadata(address,max,checkActive=checkActive)
            if(resp.notModified)throw IOException("HTTP 304")
            output.write(resp.bytes)
            return
        }
        request(address,checkActive,{ c ->
            c.connectTimeout=12000
            c.readTimeout=30000
        }) { c,code ->
            if(code!=200)throw IOException("HTTP $code")
            require(c.contentLengthLong<=max)
            c.inputStream.use { copyLimited(it,output,max,checkActive) }
        }
    }

    private class AssetNotFound : IOException("HTTP 404")

    internal fun downloadResumable(address:String,max:Long,dest:File,checkActive:()->Unit={},
        onProgress:(Long,Long)->Unit={ _,_ -> }) {
        for(attempt in 0 until 3) {
            checkActive()
            var existing=if(dest.isFile)dest.length() else 0L
            if(existing>max){
                dest.delete()
                existing=0L
            }
            var status=0
            try {
                val complete=request(address,checkActive,{ c ->
                    c.connectTimeout=15_000
                    c.readTimeout=30_000
                    if(existing>0L)c.setRequestProperty("Range","bytes=$existing-")
                }) { c,code ->
                    status=code
                    val append=code==206 && existing>0L
                    if(code==416 || (append && c.getHeaderField("Content-Range")?.startsWith("bytes $existing-")!=true)){
                        dest.delete()
                        if(attempt==2)throw IOException(if(code==416)"HTTP 416" else "Invalid Content-Range")
                        return@request false
                    }
                    if(code==404)throw AssetNotFound()
                    if(code!=200 && !append)throw IOException("HTTP $code")
                    val offset=if(append)existing else 0L
                    val length=c.contentLengthLong
                    require(length<=max-offset)
                    FileOutputStream(dest,append).use { out ->
                        val copied=c.inputStream.use { stream ->
                            copyLimited(stream,out,max-offset,checkActive){ onProgress(offset+it,max) }
                        }
                        if(copied<length)throw EOFException("Incomplete download")
                        out.fd.sync()
                    }
                    true
                }
                if(complete)return
            } catch(ex:IOException) {
                if(attempt==2 || status in listOf(400,403,404))throw ex
                checkActive()
                Thread.sleep(if(attempt==0)1000L else 3000L)
            }
        }
    }

    private fun copyLimited(input:InputStream,out:OutputStream,max:Long,checkActive:()->Unit={},
        onChunk:(Long)->Unit={}):Long {
        val buf=ByteArray(65536)
        var total=0L
        while(true) {
            checkActive()
            val count=input.read(buf)
            checkActive()
            if(count<0)break
            total+=count
            require(total<=max)
            out.write(buf,0,count)
            onChunk(total)
        }
        return total
    }
    internal fun verified(raw:ByteArray,key:ByteArray):JSONObject {
        require(raw.size<=65536)
        val envelope=JSONObject(String(raw,Charsets.UTF_8))
        val body=Base64.getDecoder().decode(envelope.getString("payload"))
        val sig=Base64.getDecoder().decode(envelope.getString("signature"))
        val verifier=Signature.getInstance("SHA256withRSA")
        verifier.initVerify(KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(key)))
        verifier.update(body)
        require(verifier.verify(sig))
        return JSONObject(String(body,Charsets.UTF_8))
    }
    internal fun decode(raw:ByteArray, key:ByteArray, e:GameEntry, channel:String):Release {
        require(channel in setOf("stable","beta"))
        val obj=verified(raw,key)
        require(obj.getInt("schema")==1 && obj.getString("edition")==e.id &&
            obj.getString("channel")==channel && obj.getString("abi")=="arm64-v8a")
        val issue=obj.getLong("issued")
        val end=obj.getLong("expires")
        require(end-issue in 1L..31536000L)
        if(issue>System.currentTimeMillis()/1000+3600)throw ClockSkewException()
        val minPatcher=obj.getInt("minPatcher")
        val loaderSha=obj.getString("loaderSha")
        val files=obj.getJSONObject("files").let { f-> f.keys().asSequence().associateWith{f.getString(it)} }
        val codes=obj.getJSONArray("sourceCodes").let { a->(0 until a.length()).map { a.getLong(it) }.toSet() }
        val minSourceCode=if(obj.has("minSourceCode") && !obj.isNull("minSourceCode"))obj.getLong("minSourceCode") else null
        val blockedCodes=obj.optJSONArray("blockedSourceCodes")?.let { a->
            (0 until a.length()).map { a.getLong(it) }.toSet()
        } ?: emptySet()
        require(hex.matches(loaderSha))
        require(files.isNotEmpty() && files.keys.all(::isSafeModPath) && files.values.all(hex::matches))
        if(minPatcher<=BuildConfig.VERSION_CODE)require(loaderSha==e.loaderSha && e.dllPath in files)
        val version=obj.getString("version")
        require(versionFormat.matches(version))
        val r=Release(obj.getLong("serial"),version,obj.getLong("bytes"),obj.getString("sha256"),
            files,end,codes,obj.getString("unity"),minPatcher,obj.getBoolean("enabled"),
            obj.getString("summary").take(160),channel,
            obj.optString("moduleId").ifEmpty{null},minSourceCode=minSourceCode,blockedCodes=blockedCodes,loaderSha=loaderSha)
        require(r.moduleId==null || RuntimeReceipt.uuid.matches(r.moduleId))
        require(r.serial>0 && r.bytes in 1L..134217728L && hex.matches(r.sha))
        return r
    }

    fun channel(ctx:Context,id:String):String {
        val saved=runCatching{ctx.getSharedPreferences("channels",0).getString(id,"stable")}.getOrNull()
        return if(saved=="beta")"beta" else "stable"
    }
    private fun file(ctx:Context,e:GameEntry,channel:String)=File(ctx.filesDir,"feeds/"+e.id+"-"+channel+".json")
    internal fun key(ctx:Context)=ctx.assets.open("release.der").use{it.readBytes()}
    fun resolve(ctx:Context,e:GameEntry,channel:String)=cached(ctx,e,channel).entry!!
    internal fun validateUpdate(previous:Release?, next:Release) {
        require(next.expires>System.currentTimeMillis()/1000)
        previous ?: return
        require(next.serial>previous.serial || next==previous)
        require(higher(next.version,previous.version) || (next.version==previous.version &&
            next.sha==previous.sha && next.moduleId==previous.moduleId && next.bytes==previous.bytes &&
            next.files==previous.files))
    }

    // The worker reads the same file from a second process. A newer signed backup is
    // authoritative after a failed rename, even before the next network request.
    private data class Snapshot(val state:FeedState,val restore:ByteArray?)
    private fun snapshot(ctx:Context,e:GameEntry,channel:String):Snapshot {
        require(channel=="stable" || channel=="beta")
        val f=file(ctx,e,channel)
        val prefs=ctx.getSharedPreferences("approved-lists",0)
        val backup=runCatching{prefs.getString(f.name,null)?.takeIf{it.length<=65536}?.toByteArray()}.getOrNull()
        val raw=if(f.isFile && f.length()<=65536)runCatching{f.readBytes()}.getOrNull() else null
        val local=raw?.let{runCatching{decode(it,key(ctx),e,channel)}.getOrNull()}
        val saved=if(raw.contentEquals(backup))local else backup?.let{runCatching{decode(it,key(ctx),e,channel)}.getOrNull()}
        val r=if(saved!=null && (local==null || saved.serial>=local.serial))saved else local
        if(r==null){
            val entry=when {
                f.exists() || backup!=null -> e.copy(unavailable="저장된 배포 정보 검증 실패")
                e.modAsset.isNotEmpty() && channel=="stable" -> e
                else -> e.copy(unavailable="배포 정보 확인이 필요합니다.")
            }
            return Snapshot(FeedState(entry=entry),null)
        }
        val repair=if(r!=local)backup else null
        val checked=if(r==saved)runCatching{prefs.getLong(f.name+".checked",if(repair==null)f.lastModified() else 0L)}
            .getOrDefault(0L) else f.lastModified()
        return Snapshot(approved(e,r,checked,repair!=null),repair)
    }
    private fun approved(e:GameEntry,r:Release,checked:Long,repair:Boolean=false)=FeedState(
        entry=e.copy(release=r,modSha=r.sha,dllSha=r.files[e.dllPath] ?: e.dllSha,
            unavailable=if(repair)"배포 목록 복구가 필요합니다. 다시 확인하세요." else null),
        checked=checked)
    fun cached(ctx:Context,e:GameEntry,channel:String)=snapshot(ctx,e,channel).state

    internal fun refresh(ctx:Context,e:GameEntry,channel:String,force:Boolean=false,onCached:(FeedState)->Unit={}):FeedState {
        val f=file(ctx,e,channel)
        val prefs=ctx.getSharedPreferences("approved-lists",0)
        val prior=snapshot(ctx,e,channel)
        onCached(prior.state)
        val old=prior.state.entry?.release
        var writing=false
        return try {
            prior.restore?.let {
                writing=true
                save(f,it)
                f.setLastModified(prior.state.checked)
                writing=false
            }
            val savedEtag=if(old!=null && !old.isExpired())prefs.getString(f.name+".etag",null) else null
            val address=metadataUrl("https://raw.githubusercontent.com/$channelRepo/main/channels/$channel/${e.id}.json",force)
            val resp=getMetadata(address,65536,savedEtag)
            if(resp.notModified){
                require(old!=null && !old.isExpired())
                writing=true
                val checked=System.currentTimeMillis()
                val editor=prefs.edit().putLong(f.name+".checked",checked)
                resp.etag?.let{editor.putString(f.name+".etag",it)}
                check(editor.commit())
                return approved(e,old,checked)
            }
            val raw=resp.bytes
            val next=decode(raw,key(ctx),e,channel)
            validateUpdate(old,next)
            // Write the signed high-water mark before replacing the worker file. Never
            // authorize an older plan if a withdrawal arrived and storage then failed.
            writing=true
            val checked=System.currentTimeMillis()
            val editor=prefs.edit().putString(f.name,String(raw,Charsets.UTF_8))
                .putLong(f.name+".checked",checked)
            if(resp.etag==null)editor.remove(f.name+".etag") else editor.putString(f.name+".etag",resp.etag)
            val saved=editor.commit()
            save(f,raw)
            // Reuse the verified response only after both writes. Workers verify their own reads.
            if(saved) approved(e,next,checked)
            else cached(ctx,e,channel).copy(error="목록 백업 실패 · 저장 공간을 확인하세요.")
        } catch(ex:Exception) {
            val reason=when {
                writing -> "목록 저장 실패 · 저장 공간을 확인하세요."
                ex.message=="HTTP 404" -> "공개 목록 없음"
                ex is SocketTimeoutException -> "목록 응답 시간 초과"
                ex is IOException -> "목록 연결 실패"
                ex is ClockSkewException -> "기기 날짜·시간이 맞지 않습니다. 자동 날짜·시간 설정을 확인하세요."
                else -> "새 목록 검증 실패"
            }
            val fallback=if(writing || prior.restore!=null)cached(ctx,e,channel) else prior.state
            fallback.copy(error=reason)
        }
    }
    internal fun save(f:File,raw:ByteArray) {
        f.parentFile!!.mkdirs()
        val temp=File(f.path+".part")
        try {
            FileOutputStream(temp).use { it.write(raw);it.fd.sync() }
            android.system.Os.rename(temp.path,f.path)
        } finally { temp.delete() }
    }
    internal fun checkArchive(file:File,r:Release) {
        require(file.length()==r.bytes && file.inputStream().digest256()==r.sha)
        ZipFile(file).use { z->
            val seen=mutableSetOf<String>()
            var total=0L
            for(item in z.entries().asSequence()) {
                require(!item.isDirectory && isSafeModPath(item.name) && item.name in r.files && seen.add(item.name))
                require(item.size in 1L..134217728L)
                total+=item.size
                require(total<=268435456)
                val digest=java.security.MessageDigest.getInstance("SHA-256")
                val sink=object:OutputStream(){
                    override fun write(b:Int){digest.update(b.toByte())}
                    override fun write(b:ByteArray,off:Int,len:Int){digest.update(b,off,len)}
                }
                z.getInputStream(item).use{copyLimited(it,sink,item.size)}
                require(digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}==r.files[item.name])
            }
            require(seen==r.files.keys)
        }
    }
    internal fun downloadMod(e:GameEntry,temp:File) {
        val r=checkNotNull(e.release)
        val path="/releases/download/"+e.artifact+"-v"+r.version+"/"+r.filename(e)
        fun download(repo:String)=downloadResumable("https://github.com/$repo$path",r.bytes,temp)

        // Pre-migration tags live only on KoPatcher. Later tags have a byte-identical
        // compatibility copy for 2.2.1. Only a real HTTP 404 may select that copy.
        val origin=e.modOrigin
        if(origin==null || higher(origin.fromVersion,r.version)) {
            download(channelRepo)
        } else {
            try { download(origin.repo) }
            catch(missing:AssetNotFound) { download(channelRepo) }
        }
        checkArchive(temp,r)
    }

    fun fetch(ctx:Context,e:GameEntry):File {
        val r=checkNotNull(e.release)
        val cache=File(ctx.filesDir,"packages").apply{mkdirs()}
        val dst=File(cache,r.sha+".zip")
        if(dst.isFile && runCatching{checkArchive(dst,r)}.isSuccess)return dst
        check(cache.usableSpace>r.bytes+1024*1024){"모드 저장 공간이 부족합니다."}
        val temp=File(dst.path+".part")
        try {
            downloadMod(e,temp)
            android.system.Os.rename(temp.path,dst.path)
            return dst
        } catch(ex:Exception){
            throw IOException("모드 다운로드 또는 검증 실패 · "+(ex.message?.takeIf{it.matches(Regex("HTTP [0-9]+"))}?:ex.javaClass.simpleName))
        } finally {temp.delete()}
    }
}
