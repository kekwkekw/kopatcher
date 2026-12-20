package kr.kopatcher.app.engine

import android.content.Context
import android.system.Os
import kr.kopatcher.app.model.GameCatalogLoader
import kr.kopatcher.app.model.GameEntry
import kr.kopatcher.app.model.GameUiState
import kr.kopatcher.app.model.ReleaseChannel
import kr.kopatcher.app.model.digest256
import java.io.DataInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.util.zip.ZipFile
import org.json.JSONObject

data class Job(val id:String,val game:String,val state:String,val stage:String,val message:String,
               val started:Long,val sourceUpdated:Long,val dll:String,val apkSha:String="",val appName:String="",val plan:String="",val channel:String="stable",val targetUpdated:Long=-1) {
    fun apk(c:Context)=File(c.filesDir,"output/ko-$id.apk")
    fun validFile(c:Context)=runCatching{
        val file=apk(c)
        file.isFile && file.inputStream().digest256()==apkSha
    }.getOrDefault(false)
    fun eligible(gameState:GameUiState?):Boolean = state=="READY" && gameState!=null &&
        gameState.entry.id==game && gameState.entry.release?.channel==channel && gameState.source?.updated==sourceUpdated && gameState.blocked==null &&
        gameState.entry.identity==plan && (gameState.modded?.updated ?: -1L)==targetUpdated &&
        gameState.entry.dllSha==dll && gameState.entry.targetAppName==appName && gameState.installed?.job!=id
    private fun json()=JSONObject().apply {
            put("id",id);put("game",game);put("state",state);put("stage",stage);put("message",message)
            put("started",started);put("sourceUpdated",sourceUpdated);put("dll",dll);put("apkSha",apkSha)
            put("appName",appName);put("plan",plan);put("channel",channel);put("targetUpdated",targetUpdated)
    }

    // Keep one rollback record in the same atomic write as each progress update.
    // The usual terminal record is still readable by previous versions.
    @JvmOverloads fun save(c:Context,previous:Job?=null) {
        val data=json()
        if(state=="RUNNING" && previous?.state=="READY" && previous.game==game && previous.id!=id){
            data.put("previous",previous.json().toString())
        }
        val tmp=File(path(c,game).path+".tmp")
        try {
            FileOutputStream(tmp).use {it.write(data.toString().toByteArray());it.fd.sync()}
            Os.rename(tmp.path,path(c,game).path)
        } finally {tmp.delete()}
    }

    internal fun failure(c:Context,previous:Job?,reason:String,current:()->GameUiState):Job {
        val reusable=previous!=null && previous.state=="READY" && previous.id!=id && previous.game==game &&
            previous.plan==plan && previous.channel==channel && previous.sourceUpdated==sourceUpdated &&
            previous.targetUpdated==targetUpdated && previous.appName==appName && previous.dll==dll &&
            runCatching{previous.eligible(current()) && previous.validFile(c)}.getOrDefault(false)
        return if(previous!=null && reusable)previous.copy(message=reason)
            else copy(state="ERROR",stage="Failed",message=reason)
    }

    internal fun finishFailure(c:Context,previous:Job?,reason:String,base:()->GameEntry):Job {
        apk(c).delete()
        // Release staging space first so the terminal record can be written after ENOSPC.
        discardWork(c)
        val terminal=failure(c,previous,reason){
            val entry=ReleaseChannel.resolve(c,base(),channel)
            GameCatalogLoader.inspectInstalled(c,listOf(entry)).single()
        }
        terminal.save(c)
        if(previous?.state=="READY" && previous.game==game && previous.id!=terminal.id)previous.apk(c).delete()
        return terminal
    }

    internal fun discardWork(c:Context) {
        // Only traverse our own staging tree. Never follow linked directories.
        val work=File(c.filesDir,"work")
        if(!game.matches(Regex("[a-zA-Z0-9_-]+")) || Files.isSymbolicLink(work.toPath()))return
        File(work,game).walkBottomUp().onEnter { !Files.isSymbolicLink(it.toPath()) }.forEach { it.delete() }
    }

    data class Snapshot(val records:Map<String,Job>,val alive:Boolean,val error:String?=null)

    companion object {
        fun path(c:Context,game:String):File {
            require(game.matches(Regex("[a-zA-Z0-9_-]+")))
            return File(c.filesDir,"job-"+game+".json")
        }
        fun lock(c:Context)=RandomAccessFile(File(c.filesDir,"gen2.lock"),"rw").channel
        private fun <T> withStatus(c:Context,block:(Boolean)->T):T =
            lock(c).use { ch ->
                val guard=try {ch.tryLock()} catch(_:OverlappingFileLockException){null}
                if(guard==null)block(true) else guard.use{block(false)}
            }

        // Fail closed for the final installer check. An inaccessible lock is not a live job.
        @Synchronized fun alive(c:Context):Boolean=withStatus(c){it}

        // A process can die between committing READY and deleting both the staging
        // tree and the superseded APK. Check once per terminal state, under lock.
        private var swept:Pair<File,Map<String,Job>>?=null
        private val outputName=Regex("ko-([a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12})\\.apk")
        private fun stamp(file:File):JSONObject?=runCatching{
            ZipFile(file).use { zip->
                val info=zip.getEntry("assets/kopatcher/build.json") ?: return@use null
                if(info.size !in 1..8192)return@use null
                val bytes=ByteArray(info.size.toInt())
                DataInputStream(zip.getInputStream(info)).use { input->
                    input.readFully(bytes)
                    check(input.read()==-1)
                }
                JSONObject(bytes.decodeToString(throwOnInvalidSequence=true))
            }
        }.getOrNull()

        private fun reclaim(c:Context,entries:List<GameEntry>,records:Map<String,Job>){
            val root=c.filesDir
            val key=root to records
            if(records.isEmpty() || swept==key)return
            swept=key
            // A missing, malformed or unknown record could still refer to an output.
            val names=root.list()?.filter{it.startsWith("job-") && it.endsWith(".json")} ?: return
            if(names.toSet()!=records.keys.map{"job-$it.json"}.toSet())return
            val games=entries.associateBy{it.id}
            val keep=records.values.map{it.id}.toSet()
            val output=File(root,"output")
            if(Files.isSymbolicLink(output.toPath()))return
            val verified=mutableMapOf<String,Boolean>()
            for(file in output.listFiles().orEmpty()){
                val id=outputName.matchEntire(file.name)?.groupValues?.get(1) ?: continue
                if(id in keep || !file.isFile || Files.isSymbolicLink(file.toPath()))continue
                val meta=stamp(file) ?: continue
                val game=meta.optString("gameId")
                val current=records[game] ?: continue
                if(meta.optString("job")!=id || meta.optString("target")!=games[game]?.targetPackage)continue
                // Do not lose an older result if READY itself is unreadable.
                val safe=verified.getOrPut(game){
                    current.state=="READY" && !Files.isSymbolicLink(current.apk(c).toPath()) && current.validFile(c)
                }
                if(safe)file.delete()
            }
            val work=File(root,"work")
            if(Files.isSymbolicLink(work.toPath()))return
            for(job in records.values) {
                val target=games[job.game]?.targetPackage ?: continue
                val folder=File(work,job.game)
                val request=File(folder,"request.json")
                if(!Files.isSymbolicLink(folder.toPath()) && !Files.isSymbolicLink(request.toPath()) &&
                    request.isFile && request.length() in 1..65536 &&
                    runCatching{JSONObject(request.readText()).getString("TargetPackageName")}.getOrNull()==target)
                    job.discardWork(c)
            }
        }

        // Read and recover under the same file lock as the worker.
        @Synchronized fun snapshot(c:Context,entries:List<GameEntry>):Snapshot=try{
            withStatus(c){active->
                val records=entries.mapNotNull{entry->
                    val x=record(c,entry.id) ?: return@mapNotNull null
                    val job=parse(x,entry.id) ?: return@mapNotNull null
                    if(active || job.state!="RUNNING") entry.id to job
                    else {
                        val old=runCatching{parse(JSONObject(x.optString("previous")),entry.id)}.getOrNull()
                        UnityDownloadWatch.discardInterrupted(File(c.filesDir,"cache/unity-libs"))
                        val reason=if(job.stage==UnityDownloadWatch.TIMED_OUT) UnityDownloadWatch.MESSAGE
                                   else "작업 중단됨 · 다시 시도해 주세요."
                        entry.id to job.finishFailure(c,old,reason){entry}
                    }
                }.toMap()
                if(active)swept=null else runCatching{reclaim(c,entries,records)}
                Snapshot(records,active)
            }
        }catch(_:Exception){
            Snapshot(emptyMap(),false,"작업 상태를 읽을 수 없습니다. 저장 공간을 확인한 뒤 다시 시도하세요.")
        }

        private fun record(c:Context,game:String):JSONObject? {
            val f=path(c,game)
            if(!f.isFile || f.length() !in 1L..65536L)return null
            val raw=f.readText()
            return runCatching{JSONObject(raw)}.getOrNull()
        }

        fun read(c:Context,game:String):Job?=record(c,game)?.let{parse(it,game)}

        private fun parse(x:JSONObject,game:String):Job? =
            runCatching {
                val id=x.getString("id")
                require(id.matches(Regex("[a-f0-9-]{36}")))
                require(x.getString("game")==game)
                require(x.getString("state") in setOf("RUNNING","ERROR","READY"))
                require(x.getString("channel") in setOf("stable","beta"))
                Job(id,game,x.getString("state"),x.getString("stage"),x.getString("message"),
                    x.getLong("started"),x.getLong("sourceUpdated"),x.getString("dll"),x.optString("apkSha"),x.optString("appName"),x.getString("plan"),x.getString("channel"),x.getLong("targetUpdated"))
            }.getOrNull()
    }
}
