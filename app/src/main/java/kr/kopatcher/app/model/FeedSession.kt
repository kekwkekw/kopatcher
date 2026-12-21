package kr.kopatcher.app.model

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*

data class FeedState(
    val entry:GameEntry?=null,
    val app:PatcherRelease?=null,
    val checked:Long=0L,
    val checking:Boolean=false,
    val error:String=""
) {
    val expired get()=(app?.until ?: entry?.release?.expires ?: Long.MAX_VALUE)<=System.currentTimeMillis()/1000
    val confirmed get()=(app!=null || entry?.release!=null) && checked>0 && !checking && error.isBlank() && !expired

    // Rechecking before installation can legitimately replace or pause a listing.
    // Keep those outcomes distinct from an APK whose signature or bytes failed.
    fun patcherChangeNotice(request:PatcherRelease):String? = when {
        error.isNotBlank() -> "패치기 목록을 다시 확인하지 못했습니다. 기존 버전을 유지합니다."
        expired -> "패치기 배포 정보가 만료됐습니다. 업데이트를 다시 확인하세요."
        confirmed && app?.enabled==false -> "패치기 배포가 일시 중지되어 기존 버전을 유지합니다."
        confirmed && app!=null && app!=request -> "배포 정보가 변경됐습니다. 최신 내용을 확인한 뒤 다시 선택하세요."
        else -> null
    }
}

// A second activity can attach to an outstanding transfer, but not to a completed one.
// The monitor guards only the map. Network reads, verification and disk writes run on IO.
internal object FeedRequests {
    private val io=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    class Request(val cached:Deferred<FeedState?>,val result:Deferred<FeedState>)
    private val active=mutableMapOf<FeedKey,Request>()

    fun get(key:FeedKey,load:()->FeedState):Deferred<FeedState> = start(key){load()}.result

    // Both the card and the rollback check use this request's verified disk snapshot.
    @Synchronized fun start(key:FeedKey,load:((FeedState)->Unit)->FeedState):Request {
        active[key]?.takeIf{!it.result.isCompleted}?.let{return it}
        val cached=CompletableDeferred<FeedState?>()
        val result=io.async(start=CoroutineStart.LAZY){load { cached.complete(it) }}
        val request=Request(cached,result)
        active[key]=request
        result.invokeOnCompletion{
            cached.complete(null)
            synchronized(this){active.remove(key,request)}
        }
        result.start()
        return request
    }
}

/** Retained across rotation. A finished activity or a new process gets a new window. */
class FeedSession:ViewModel() {
    private val policy=RefreshPolicy()
    private val states=mutableStateMapOf<FeedKey,FeedState>()
    private val work=mutableMapOf<FeedKey,Deferred<FeedState>>()
    operator fun get(key:FeedKey)=states[key] ?: FeedState()

    fun refresh(context:Context,base:GameEntry?,key:FeedKey,force:Boolean,reason:String):Deferred<FeedState>? {
        val ctx=context.applicationContext
        val before=get(key)
        val decision=policy.begin(key,SystemClock.elapsedRealtime(),force,before.expired)
        val label=key.id+"/"+key.channel
        Log.i("KoRefresh","decision $label $reason $decision")
        if(decision!=RefreshPolicy.Decision.START)return work[key]
        states[key]=before.copy(checking=true,error="")
        val task=viewModelScope.async(start=CoroutineStart.LAZY){
            val result=try {
                val request=FeedRequests.start(key){onCached->
                    Log.i("KoRefresh","request $label")
                    val start=SystemClock.elapsedRealtime()
                    val outcome=if(base==null)PatcherUpdate.refresh(ctx,onCached)
                        else ReleaseChannel.refresh(ctx,base,key.channel,onCached)
                    Log.i("KoRefresh","response $label "+(if(outcome.error.isEmpty())"ok" else "failed")+" ms="+(SystemClock.elapsedRealtime()-start))
                    outcome
                }
                request.cached.await()?.let { states[key]=it.copy(checking=true,error="") }
                request.result.await()
            }catch(ex:Exception){
                if(ex is CancellationException)throw ex
                Log.w("KoRefresh","failed $label "+ex.javaClass.simpleName)
                FeedState(error="저장된 목록을 확인할 수 없습니다.")
            }
            policy.finish(key,SystemClock.elapsedRealtime(),result.error.isEmpty())
            states[key]=result
            work.remove(key)
            result
        }
        work[key]=task
        task.start()
        return task
    }
}
