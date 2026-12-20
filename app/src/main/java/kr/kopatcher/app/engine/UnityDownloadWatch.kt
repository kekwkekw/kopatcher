package kr.kopatcher.app.engine

import java.io.File

/** The managed resolver's HTTP timeout ends when headers arrive.
 * Only watch its private, in-progress body file; never time the whole build.
 */
internal class UnityDownloadWatch(private val cache:File) {
    private data class Transfer(val name:String,val bytes:Long,val changed:Long)
    private var last:Transfer?=null
    private var since=0L

    private fun transfer(stage:String?):Transfer? {
        if(stage!=STAGE)return null
        val file=partials(cache).singleOrNull() ?: return null
        val sample=Transfer(file.name,file.length(),file.lastModified())
        return sample.takeIf{file.isFile}
    }

    // Caller holds the worker's completion gate throughout this check. Re-read both
    // stage and transfer after the journal write, in case progress resumed during fsync.
    fun poll(now:Long,stage:()->String?,mark:(Boolean)->Unit,stop:()->Unit) {
        val sample=transfer(stage())
        if(sample==null || sample!=last || now<since) {
            since=now
            last=sample
            return
        }
        if(now-since<LIMIT)return
        mark(true)
        if(transfer(stage())!=sample || stage()!=STAGE) {
            last=null
            mark(false)
            return
        }
        stop()
    }

    companion object {
        const val STAGE="DownloadUnityLibs"
        const val TIMED_OUT="UnityDownloadStalled"
        const val MESSAGE="2/7 Unity 다운로드가 5분간 진행되지 않았습니다. 연결을 확인한 뒤 다시 시도하세요."
        const val LIMIT=300_000L
        private val part=Regex("""[.]Managed-[0-9]+[.][0-9]+[.][0-9]+-[0-9a-f]{32}[.]download""")
        private fun partials(cache:File)=cache.listFiles { f -> part.matches(f.name) && f.isFile }.orEmpty()
        // Only while the exclusive worker lock is held and no native download is running.
        fun discardInterrupted(cache:File){ partials(cache).forEach{it.delete()} }
    }
}
