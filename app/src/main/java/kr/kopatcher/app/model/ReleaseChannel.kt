package kr.kopatcher.app.model

import android.content.Context
import java.util.Base64
import kr.kopatcher.app.BuildConfig
import org.json.JSONObject
import java.io.*
import java.net.URL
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
        source!=null && (source.versionCode !in codes || source.unity!=unity) -> "현재 원본 게임의 호환성을 확인하고 있습니다."
        else -> null
    }
}

object ReleaseChannel {
    private const val repo="kekwkekw/kopatcher"
    private val hosts=setOf("github.com","raw.githubusercontent.com","release-assets.githubusercontent.com","objects.githubusercontent.com")
    private val hex=Regex("[0-9a-f]{64}")
    internal fun get(address:String,max:Long,output:OutputStream) {
        var url=URL(address)
        repeat(5) {
            require(url.protocol=="https" && url.host in hosts && url.port in listOf(-1,443) && url.userInfo==null)
            val c=url.openConnection() as HttpsURLConnection
            try {
                c.instanceFollowRedirects=false
                c.connectTimeout=12000
                c.readTimeout=30000
                c.useCaches=false
                c.setRequestProperty("User-Agent","KoPatcher/"+BuildConfig.VERSION_NAME)
                c.setRequestProperty("Accept-Encoding","identity")
                val code=c.responseCode
                if(code in listOf(301,302,303,307,308)) {
                    url=URL(url,requireNotNull(c.getHeaderField("Location")))
                } else {
                    if(code!=200)throw IOException("HTTP "+code)
                    require(c.contentLengthLong<=max)
                    c.inputStream.use { copyLimited(it,output,max) }
                    return
                }
            } finally { c.disconnect() }
        }
        error("다운로드 경로 확인 실패")
    }
    private fun copyLimited(input:InputStream,out:OutputStream,max:Long) {
        val buf=ByteArray(65536)
        var total=0L
        while(true) {
            val count=input.read(buf)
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
        require(version.matches(Regex("[0-9]{1,6}[.][0-9]{1,6}[.][0-9]{1,6}")))
        val r=Release(obj.getLong("serial"),version,obj.getLong("bytes"),obj.getString("sha256"),
            files,end,codes,obj.getString("unity"),obj.getInt("minPatcher"),obj.getBoolean("enabled"),
            obj.getString("summary").take(160),channel,
            obj.optString("moduleId").ifEmpty{null})
        require(r.moduleId==null || RuntimeReceipt.uuid.matches(r.moduleId))
        require(r.serial>0 && r.bytes in 1L..134217728L && hex.matches(r.sha))
        return r
    }

    fun channel(ctx:Context,id:String)=ctx.getSharedPreferences("channels",0).getString(id,"stable")!!
    private fun file(ctx:Context,e:GameEntry,channel:String)=File(ctx.filesDir,"feeds/"+e.id+"-"+channel+".json")
    internal fun key(ctx:Context)=ctx.assets.open("release.der").use{it.readBytes()}
    fun resolve(ctx:Context,e:GameEntry,channel:String):GameEntry {
        val f=file(ctx,e,channel)
        if(!f.exists())return if(e.modAsset.isNotEmpty() && channel=="stable") e
            else e.copy(unavailable="배포 정보 확인이 필요합니다.")
        return runCatching {
            val r=decode(f.readBytes(),key(ctx),e,channel)
            val dll=r.files.getValue(e.dllPath)
            e.copy(release=r,modSha=r.sha,dllSha=dll)
        }.getOrElse {e.copy(unavailable="저장된 배포 정보 검증 실패")}
    }
    internal fun validateUpdate(previous:Release?, next:Release) {
        require(next.expires>System.currentTimeMillis()/1000)
        previous ?: return
        require(next.serial>previous.serial || next==previous)
        require(higher(next.version,previous.version) || (next.version==previous.version && next.sha==previous.sha && next.moduleId==previous.moduleId))
    }
    @Synchronized fun refresh(ctx:Context,e:GameEntry,channel:String,force:Boolean):String {
        val f=file(ctx,e,channel)
        val prefs=ctx.getSharedPreferences("approved-lists",0)
        val backup=prefs.getString(f.name,null)?.toByteArray()
        val local=if(f.exists())runCatching{decode(f.readBytes(),key(ctx),e,channel)}.getOrNull() else null
        val saved=backup?.let{runCatching{decode(it,key(ctx),e,channel)}.getOrNull()}
        val old=if(saved!=null && (local==null || saved.serial>=local.serial))saved else local
        if(old!=null && old!=local && backup!=null) {
            save(f,backup)
            f.setLastModified(0)
        }
        val now=System.currentTimeMillis()
        if(!force && old!=null && now-f.lastModified() in 0L until 21600000L && old.expires>now/1000+3600)return ""
        return try {
            val buffer=ByteArrayOutputStream()
            get("https://raw.githubusercontent.com/"+repo+"/main/channels/"+channel+"/"+e.id+".json?v="+now,65536,buffer)
            val raw=buffer.toByteArray()
            val next=decode(raw,key(ctx),e,channel)
            validateUpdate(old,next)
            save(f,raw)
            prefs.edit().putString(f.name,String(raw,Charsets.UTF_8)).apply()
            ""
        } catch(ex:Exception) {
            if(old==null && e.modAsset.isNotEmpty() && channel=="stable" && ex.message=="HTTP 404") "기존 번들 유지 · 새 판본 검토 중"
            else if(old!=null && old.expires<=now/1000) "목록 만료 · 연결을 확인하고 다시 시도하세요."
            else if(old!=null && ex.message=="HTTP 404") "공개 목록 없음 · 마지막 검증 정보 사용"
            else if(old!=null && ex is IOException) "연결 실패 · 마지막 검증 정보 사용"
            else if(old!=null) "새 목록 검증 실패 · 마지막 검증 정보 유지"
            else "배포 목록 확인 실패 · 네트워크 또는 채널을 확인해 주세요."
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
