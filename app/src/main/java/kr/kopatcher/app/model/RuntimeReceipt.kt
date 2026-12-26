package kr.kopatcher.app.model

import android.content.*
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import java.text.DateFormat
import java.util.Date

/** Last initialization, not an indication that the game is still open. */
data class RuntimeReceipt(val job:String,val version:String,val module:String,val init:String,val cdn:String) {
    fun state(stamp:BuildStamp?):String = when {
        stamp?.moduleId==null -> "unsupported"
        stamp.job!=job -> "pending"
        stamp.version!=version || stamp.moduleId!=module -> "mismatch"
        init!="ready" -> "failed"
        else -> "ready"
    }
    companion object {
        val uuid=Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val gameId=Regex("[a-z0-9-]+")
        fun prefsName(id:String):String {
            require(gameId.matches(id)) { "invalid game id" }
            return if(id=="lilyange-r18")"runtime" else "runtime."+id
        }
        fun parse(raw:String?):RuntimeReceipt? {
            if(raw==null || raw.length>150)return null
            val fields=raw.split('|')
            if(fields.size!=5)return null
            val (job,version,module,init,cdn)=fields
            if(!uuid.matches(job) || !uuid.matches(module) || !version.matches(Regex("[0-9]{1,6}[.][0-9]{1,6}[.][0-9]{1,6}")) ||
                init !in setOf("ready","failed") || cdn !in setOf("current","local","disabled","pending","deferred"))return null
            return RuntimeReceipt(job,version,module,init,cdn)
        }
        fun describe(ctx:Context,g:GameUiState):String? {
            val target=g.modded ?: return null
            if(!gameId.matches(g.entry.id))return null
            val s=g.installed
            if(g.signature!=Signature.MATCH)return "실행 기록을 확인할 수 없습니다. 한글판 서명을 확인하세요."
            if(s==null)return "기존 한글판의 모드를 식별할 수 없습니다."
            if(s.legacyGCMod)return "기존 GCMod는 실행 기록을 지원하지 않습니다. 전환 시 기존 앱 위에 설치합니다."
            if(s.moduleId==null)return "실행 확인 미지원 · 기존 모드는 설치 버전만 표시합니다."
            val p=ctx.getSharedPreferences(prefsName(g.entry.id),0)
            val r=parse(p.getString("receipt",null))
            if(r==null || r.job!=s.job || target.updated!=p.getLong("updated",-1) || target.versionCode!=p.getLong("code",-1))
                return "첫 실행 확인 대기 · 게임을 실행한 뒤 돌아오세요."
            val time=DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(p.getLong("received",0)))
            val sync=when(r.cdn){
                "current"->"동기화 완료"
                "local"->"로컬 사용"
                "disabled"->"이미지 꺼짐"
                "deferred"->"동기화 보류"
                else->"확인 중"
            }
            return when(r.state(s)){
                "mismatch"->"실행 "+r.version+" · 설치본과 불일치\n게임을 완전히 종료하고 재실행하세요. 반복되면 복구하세요."
                "failed"->"실행 "+r.version+" · 초기화 실패\n재실행 후에도 반복되면 복구하세요."
                else->"마지막 실행 "+r.version+" · 초기화 완료 · 번역 $sync\n$time"
            }
        }
    }
}

class RuntimeProvider:ContentProvider(){
    companion object {
        internal fun record(
            ctx:Context,
            method:String,
            arg:String?,
            extras:Bundle?,
            callerPkg:String?,
            uidPackages:()->Array<String>?,
            loadCatalog:()->List<GameEntry>,
            inspect:(GameEntry)->GameUiState,
        ):Boolean {
            if(method!="report-v1" || extras!=null)return false
            val r=RuntimeReceipt.parse(arg) ?: return false
            val pkg=callerPkg?.takeIf{it.isNotBlank()} ?: return false
            if(uidPackages()?.singleOrNull()!=pkg)return false
            val e=loadCatalog().singleOrNull{it.targetPackage==pkg} ?: return false
            val g=inspect(e)
            val installed=g.installed ?: return false
            val target=g.modded ?: return false
            if(g.signature!=Signature.MATCH || installed.job!=r.job || installed.moduleId==null)return false
            val saved=ctx.getSharedPreferences(RuntimeReceipt.prefsName(e.id),0).edit().putString("receipt",arg)
                .putLong("received",System.currentTimeMillis()).putLong("updated",target.updated)
                .putLong("code",target.versionCode).commit()
            return saved
        }
    }
    override fun onCreate()=true
    override fun call(method:String,arg:String?,extras:Bundle?):Bundle? {
        if(method!="report-v1" || extras!=null)return null
        if(RuntimeReceipt.parse(arg)==null)return null
        val ctx=context ?: return null
        val uid=Binder.getCallingUid()
        val pkg=runCatching{callingPackage}.getOrNull()?.takeIf{it.isNotBlank()} ?: return null
        val token=Binder.clearCallingIdentity()
        return try {
            val ok=record(ctx,method,arg,extras,pkg,{ctx.packageManager.getPackagesForUid(uid)},
                {GameCatalogLoader.loadBundled(ctx)},{e->GameCatalogLoader.inspectReceipt(ctx,e)})
            if(ok)Bundle.EMPTY else null
        } catch(_:Exception) { null } finally { Binder.restoreCallingIdentity(token) }
    }
    override fun getType(uri:Uri):String?=null
    override fun query(uri:Uri,projection:Array<out String>?,selection:String?,selectionArgs:Array<out String>?,sortOrder:String?):android.database.Cursor?=null
    override fun insert(uri:Uri,values:ContentValues?):Uri?=null
    override fun update(uri:Uri,values:ContentValues?,selection:String?,selectionArgs:Array<out String>?)=0
    override fun delete(uri:Uri,selection:String?,selectionArgs:Array<out String>?)=0
}
