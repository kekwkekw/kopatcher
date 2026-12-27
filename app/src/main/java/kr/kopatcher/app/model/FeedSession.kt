package kr.kopatcher.app.model

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException

sealed interface PatcherDownloadState {
    data object Idle : PatcherDownloadState
    data class Running(val target: PatcherRelease, val received: Long, val total: Long) : PatcherDownloadState
    data class Ready(val target: PatcherRelease, val apk: File) : PatcherDownloadState
    data class Failed(val target: PatcherRelease, val message: String) : PatcherDownloadState
}

// A failed download belongs to exactly one still-offered release.
fun PatcherDownloadState.forOffer(feed: FeedState, due: Boolean): PatcherDownloadState =
    if (this is PatcherDownloadState.Failed &&
        (due || !feed.confirmed || target != feed.app || !target.newer)
    ) PatcherDownloadState.Idle else this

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
    // Retain the approved request across a configuration change, never across a cold start.
    var awaitingPermission: PatchRequest? = null
    var returnedRequest by mutableStateOf<PatchRequest?>(null)
        private set

    fun permissionReturned() {
        val request = awaitingPermission ?: return
        awaitingPermission = null
        returnedRequest = request
    }

    fun consumeRequest(request: PatchRequest): Boolean {
        if (returnedRequest !== request) return false
        returnedRequest = null
        return true
    }
    private val policy=RefreshPolicy()
    private val states=mutableStateMapOf<FeedKey,FeedState>()
    private val work=mutableMapOf<FeedKey,Deferred<FeedState>>()
    var patcherDownload by mutableStateOf<PatcherDownloadState>(PatcherDownloadState.Idle)
        private set
    private var downloadJob:Job?=null
    operator fun get(key:FeedKey)=states[key] ?: FeedState()

    fun startPatcherDownload(context:Context,target:PatcherRelease) {
        if(downloadJob?.isActive==true && (patcherDownload as? PatcherDownloadState.Running)?.target==target)return
        downloadJob?.cancel()
        val appCtx=context.applicationContext
        patcherDownload=PatcherDownloadState.Running(target,0L,target.size)
        downloadJob=viewModelScope.launch {
            try {
                val apk=withContext(Dispatchers.IO) {
                    PatcherUpdate.download(appCtx,target,this@FeedSession) { got,total ->
                        viewModelScope.launch(Dispatchers.Main.immediate) {
                            if((patcherDownload as? PatcherDownloadState.Running)?.target==target)
                                patcherDownload=PatcherDownloadState.Running(target,got,total)
                        }
                    }
                }
                val current=get(FeedKey.APP)
                check(current.confirmed && current.app==target && target.newer)
                patcherDownload=PatcherDownloadState.Ready(target,apk)
            }catch(e:Exception){
                if(e is CancellationException)throw e
                ensureActive()
                val msg=get(FeedKey.APP).patcherChangeNotice(target) ?: when(e){
                    is PatcherUpdate.StorageException -> "패치기 저장 공간이 부족합니다. 공간을 확보한 뒤 다시 시도하세요."
                    is IOException -> "패치기 다운로드 실패 · 연결과 저장 공간을 확인한 뒤 다시 시도하세요."
                    else -> "패치기 검증 실패 · 기존 설치를 유지합니다. 업데이트를 다시 확인하세요."
                }
                patcherDownload=PatcherDownloadState.Failed(target,msg)
            }
        }
    }

    fun clearPatcherDownload() {
        if(patcherDownload !is PatcherDownloadState.Running)patcherDownload=PatcherDownloadState.Idle
    }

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
                    val outcome=if(base==null)PatcherUpdate.refresh(ctx,force,onCached)
                        else ReleaseChannel.refresh(ctx,base,key.channel,force,onCached)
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
            if (key == FeedKey.APP && result.confirmed) {
                patcherDownload = patcherDownload.forOffer(result, result.expired)
            }
            work.remove(key)
            result
        }
        work[key]=task
        task.start()
        return task
    }
}
