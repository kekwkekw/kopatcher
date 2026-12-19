package kr.kopatcher.app.engine

import android.content.Context
import android.system.Os
import kr.kopatcher.app.model.GameUiState
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import org.json.JSONObject

data class Job(val id:String,val game:String,val state:String,val stage:String,val message:String,
               val started:Long,val sourceUpdated:Long,val dll:String,val apkSha:String="",val appName:String="",val plan:String="",val channel:String="stable",val targetUpdated:Long=-1) {
    fun apk(c:Context)=File(c.filesDir,"output/ko-$id.apk")
    fun eligible(gameState:GameUiState?):Boolean = state=="READY" && gameState!=null &&
        gameState.entry.id==game && gameState.source?.updated==sourceUpdated && gameState.blocked==null &&
        gameState.entry.identity==plan && (gameState.modded?.updated ?: -1L)==targetUpdated &&
        gameState.entry.dllSha==dll && gameState.entry.targetAppName==appName && gameState.installed?.job!=id
    fun save(c:Context) {
        val data=JSONObject().apply {
            put("id",id);put("game",game);put("state",state);put("stage",stage);put("message",message)
            put("started",started);put("sourceUpdated",sourceUpdated);put("dll",dll);put("apkSha",apkSha)
            put("appName",appName);put("plan",plan);put("channel",channel);put("targetUpdated",targetUpdated)
        }
        val tmp=File(path(c,game).path+".tmp")
        FileOutputStream(tmp).use {it.write(data.toString().toByteArray());it.fd.sync()}
        Os.rename(tmp.path,path(c,game).path)
    }
    companion object {
        fun path(c:Context,game:String):File {
            require(game.matches(Regex("[a-zA-Z0-9_-]+")))
            return File(c.filesDir,"job-"+game+".json")
        }
        fun lock(c:Context)=RandomAccessFile(File(c.filesDir,"gen2.lock"),"rw").channel
        fun alive(c:Context)= runCatching {
            lock(c).use { ch -> val l=ch.tryLock() ?: return true; l.release();false }
        }.getOrDefault(true)
        fun read(c:Context,game:String):Job? {
            val f=path(c,game)
            if(!f.isFile)return null
            return runCatching {
                val x=JSONObject(f.readText())
                val id=x.getString("id")
                require(id.matches(Regex("[a-f0-9-]{36}")))
                require(x.getString("game")==game)
                Job(id,game,x.getString("state"),x.getString("stage"),x.getString("message"),
                    x.getLong("started"),x.getLong("sourceUpdated"),x.getString("dll"),x.optString("apkSha"),x.optString("appName"),x.getString("plan"),x.getString("channel"),x.getLong("targetUpdated"))
            }.getOrNull()
        }
    }
}
