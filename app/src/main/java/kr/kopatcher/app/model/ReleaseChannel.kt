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

data class Release @JvmOverloads constructor(val serial:Long, val version:String, val bytes:Long, val sha:String,
    val files:Map<String,String>, val expires:Long, val codes:Set<Long>, val unity:String,
    val minimum:Int, val enabled:Boolean, val summary:String, val channel:String, val moduleId:String?=null) {
    fun filename(entry:GameEntry)=entry.artifact+"-v"+version+".zip"
    fun issue(source:InstalledPkgInfo?):String? = when {
        !enabled -> "배포가 일시 중단됐습니다."
        expires<=System.currentTimeMillis()/1000 -> "배포 정보가 만료됐습니다. 다시 확인해 주세요."
        minimum>BuildConfig.VERSION_CODE -> "이 모드를 적용하려면 패치기 업데이트가 필요합니다."
        source!=null && codes.isNotEmpty() && source.versionCode<codes.min() ->
            "호환되는 원본이 필요합니다. 원본 게임을 업데이트한 뒤 이 화면으로 돌아오세요."
        source!=null && (source.versionCode !in codes || source.unity!=unity) ->
            "현재 원본은 호환 확인 전입니다. 기존 한글판을 유지하고 나중에 업데이트를 확인하세요."
        else -> null
    }
}

object ReleaseChannel {
    private const val repo="kekwkekw/kopatcher"
    private val hosts=setOf("github.com","raw.githubusercontent.com","release-assets.githubusercontent.com","objects.githubusercontent.com")
    private val hex=Regex("[0-9a-f]{64}")
    internal val versionFormat=Regex("(?:0|[1-9][0-9]{0,5})(?:[.](?:0|[1-9][0-9]{0,5})){2}")
    internal fun get(address:String,max:Long,output:OutputStream,metadata:Boolean=false,checkActive:()->Unit={}) {
        val deadline=if(metadata)SystemClock.elapsedRealtime()+10_000 else Long.MAX_VALUE
        fun timeout(limit:Int):Int {
            val remaining=deadline-SystemClock.elapsedRealtime()
            if(remaining<=0)throw SocketTimeoutException()
            return minOf(remaining,limit.toLong()).toInt()
        }
        var url=URL(address)
        repeat(5) {
            checkActive()
            require(url.protocol=="https" && url.host in hosts && url.port in listOf(-1,443) && url.userInfo==null)
            val c=url.openConnection() as HttpsURLConnection
            try {
                c.instanceFollowRedirects=false
                c.connectTimeout=if(metadata)timeout(4000) else 12000
                c.readTimeout=if(metadata)timeout(6000) else 30000
                c.useCaches=false
                c.setRequestProperty("User-Agent","KoPatcher/"+BuildConfig.VERSION_NAME)
                c.setRequestProperty("Accept-Encoding","identity")
                val code=c.responseCode
                if(code in listOf(301,302,303,307,308)) {
                    url=URL(url,requireNotNull(c.getHeaderField("Location")))
                } else {
                    if(code!=200)throw IOException("HTTP "+code)
                    require(c.contentLengthLong<=max)
                    c.inputStream.use { stream ->
                        if(!metadata)copyLimited(stream,output,max,checkActive)
                        else {
                            val buf=ByteArray(8192)
                            var count=0L
                            while(true) {
                                timeout(6000)
                                val n=stream.read(buf)
                                timeout(6000)
                                if(n<0)break
                                count+=n
                                require(count<=max)
                                output.write(buf,0,n)
                            }
                        }
                    }
                    return
                }
            } finally { c.disconnect() }
        }
        error("다운로드 경로 확인 실패")
    }
    private fun copyLimited(input:InputStream,out:OutputStream,max:Long,checkActive:()->Unit={}) {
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
        }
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
        require(obj.getInt("schema")==1 && obj.getString("edition")==e.id && obj.getString("channel")==channel)
        require(obj.getString("abi")=="arm64-v8a" && obj.getString("loaderSha")==e.loaderSha)
        val issue=obj.getLong("issued")
        val end=obj.getLong("expires")
        require(issue<=System.currentTimeMillis()/1000+3600 && end-issue in 1L..31536000L)
        val files=obj.getJSONObject("files").let { f-> f.keys().asSequence().associateWith{f.getString(it)} }
        require(files.keys==e.allowed && files.values.all(hex::matches))
        val codes=obj.getJSONArray("sourceCodes").let { a->(0 until a.length()).map { a.getLong(it) }.toSet() }
        val version=obj.getString("version")
        require(versionFormat.matches(version))
        val r=Release(obj.getLong("serial"),version,obj.getLong("bytes"),obj.getString("sha256"),
            files,end,codes,obj.getString("unity"),obj.getInt("minPatcher"),obj.getBoolean("enabled"),
            obj.getString("summary").take(160),channel,
            obj.optString("moduleId").ifEmpty{null})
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
        entry=e.copy(release=r,modSha=r.sha,dllSha=r.files.getValue(e.dllPath),
            unavailable=if(repair)"배포 목록 복구가 필요합니다. 다시 확인하세요." else null),
        checked=checked)
    fun cached(ctx:Context,e:GameEntry,channel:String)=snapshot(ctx,e,channel).state

    internal fun refresh(ctx:Context,e:GameEntry,channel:String,onCached:(FeedState)->Unit={}):FeedState {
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
            val buffer=ByteArrayOutputStream()
            get("https://raw.githubusercontent.com/"+repo+"/main/channels/"+channel+"/"+e.id+".json?v="+System.currentTimeMillis(),65536,buffer,metadata=true)
            val raw=buffer.toByteArray()
            val next=decode(raw,key(ctx),e,channel)
            validateUpdate(old,next)
            // Write the signed high-water mark before replacing the worker file. Never
            // authorize an older plan if a withdrawal arrived and storage then failed.
            writing=true
            val checked=System.currentTimeMillis()
            val saved=prefs.edit().putString(f.name,String(raw,Charsets.UTF_8))
                .putLong(f.name+".checked",checked).commit()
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
                require(!item.isDirectory && item.name in r.files && seen.add(item.name))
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
    fun fetch(ctx:Context,e:GameEntry):File {
        val r=checkNotNull(e.release)
        val cache=File(ctx.filesDir,"packages").apply{mkdirs()}
        val dst=File(cache,r.sha+".zip")
        if(dst.isFile && runCatching{checkArchive(dst,r)}.isSuccess)return dst
        check(cache.usableSpace>r.bytes+1024*1024){"모드 저장 공간이 부족합니다."}
        val temp=File(dst.path+".part")
        try {
            val url="https://github.com/"+repo+"/releases/download/"+e.artifact+"-v"+r.version+"/"+r.filename(e)
            FileOutputStream(temp).use{get(url,r.bytes,it);it.fd.sync()}
            checkArchive(temp,r)
            android.system.Os.rename(temp.path,dst.path)
            return dst
        } catch(ex:Exception){
            throw IOException("모드 다운로드 또는 검증 실패 · "+(ex.message?.takeIf{it.matches(Regex("HTTP [0-9]+"))}?:ex.javaClass.simpleName))
        } finally {temp.delete()}
    }
}
