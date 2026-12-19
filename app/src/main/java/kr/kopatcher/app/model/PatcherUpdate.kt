package kr.kopatcher.app.model

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import kr.kopatcher.app.BuildConfig
import kr.kopatcher.app.engine.ApkFinalizer
import java.io.*

data class PatcherRelease(val serial:Long,val code:Long,val version:String,val sha:String,
    val size:Long,val until:Long,val enabled:Boolean,val summary:String) {
    val newer get()=enabled && code>BuildConfig.VERSION_CODE && until>System.currentTimeMillis()/1000
    fun accepts(next:PatcherRelease)=next==this || (next.serial>serial &&
        (next.code>code && higher(next.version,version) ||
         next.code==code && next.version==version && next.sha==sha && next.size==size))
}

object PatcherUpdate {
    private const val url="https://raw.githubusercontent.com/kekwkekw/kopatcher/main/channels/patcher/stable.json"
    private fun decode(ctx:Context,raw:ByteArray):PatcherRelease {
        val d=ReleaseChannel.verified(raw,ReleaseChannel.key(ctx))
        require(d.getInt("schema")==1 && d.getString("package")==BuildConfig.APPLICATION_ID &&
            d.getString("channel")=="stable" && d.getString("type")=="patcher")
        val issue=d.getLong("issued")
        val r=PatcherRelease(d.getLong("serial"),d.getLong("code"),d.getString("version"),
            d.getString("sha256"),d.getLong("bytes"),d.getLong("expires"),d.getBoolean("enabled"),
            d.getString("summary").take(150))
        require(r.serial>0 && r.code>0 && r.size in 1..200000000L && issue<=System.currentTimeMillis()/1000+3600 &&
            r.until-issue in 1L..31536000L && r.version.matches(Regex("[0-9]{1,6}[.][0-9]{1,6}[.][0-9]{1,6}")) &&
            r.sha.matches(Regex("[0-9a-f]{64}")))
        return r
    }
    @Synchronized fun check(ctx:Context,force:Boolean):Pair<PatcherRelease?,String>{
        val p=ctx.getSharedPreferences("patcher-update",0)
        val prior=p.getString("approved",null)?.let{runCatching{decode(ctx,it.toByteArray())}.getOrNull()}
        val now=System.currentTimeMillis()
        val active=prior?.takeIf{it.until>now/1000}
        if(!force && now-p.getLong("checked",0) in 0L until 21600000L && active!=null)return active to ""
        return try {
            val buf=ByteArrayOutputStream()
            ReleaseChannel.get(url+"?v="+now,65536,buf)
            val result=decode(ctx,buf.toByteArray())
            require(result.until>now/1000 && (prior==null || prior.accepts(result)))
            p.edit().putLong("checked",now).putString("approved",buf.toString("UTF-8")).apply()
            result to ""
        }catch(e:Exception){
            val message=when {
                e.message=="HTTP 404" -> "패치기 공개 목록 대기 중"
                e is IOException -> "패치기 업데이트 확인 실패 · 연결을 확인하세요."
                else -> "패치기 목록 검증 실패 · 설치를 보류했습니다."
            }
            null to message
        }
    }
    @Suppress("DEPRECATION")
    fun download(ctx:Context,r:PatcherRelease):File {
        require(r.newer && check(ctx,true).first==r){"배포 정보가 변경됐거나 연결할 수 없습니다. 다시 확인하세요."}
        val dir=File(ctx.cacheDir,"output").apply{mkdirs()}
        require(dir.usableSpace>r.size+8388608){"패치기 저장 공간을 확보하세요."}
        val dst=File(dir,"KoPatcher-"+r.sha+".apk")
        val file=File.createTempFile("update-",".apk",dir)
        try {
            val address="https://github.com/kekwkekw/kopatcher/releases/download/kopatcher-v"+r.version+"/KoPatcher-v"+r.version+".apk"
            FileOutputStream(file).use{ReleaseChannel.get(address,r.size,it);it.fd.sync()}
            require(file.length()==r.size && file.inputStream().digest256()==r.sha)
            val pm=ctx.packageManager
            val apk=requireNotNull(pm.getPackageArchiveInfo(file.path,0))
            val code=if(Build.VERSION.SDK_INT>=28)apk.longVersionCode else apk.versionCode.toLong()
            require(apk.packageName==ctx.packageName && code==r.code && apk.versionName==r.version)
            val certs=pm.getPackageInfo(ctx.packageName,PackageManager.GET_SIGNATURES).signatures
            val expected=ApkFinalizer.sha256Hex(requireNotNull(certs?.singleOrNull()).toByteArray())
            require(ApkFinalizer(ctx).getApkSignerCertSha256(file)==expected && r.newer)
            android.system.Os.rename(file.path,dst.path)
            return dst
        }finally{file.delete()}
    }
}
