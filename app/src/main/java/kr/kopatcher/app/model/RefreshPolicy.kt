package kr.kopatcher.app.model

data class FeedKey(val id:String,val channel:String) {
    companion object { val APP=FeedKey("patcher","stable") }
}

/** One instance per user entry. Only elapsed time is used for throttling. */
class RefreshPolicy {
    enum class Decision { START, JOIN, RECENT, BACKOFF }
    private data class Clock(var success:Long?=null,var failure:Long?=null,var running:Boolean=false)
    private val clocks=mutableMapOf<FeedKey,Clock>()

    fun begin(key:FeedKey,now:Long,force:Boolean,expired:Boolean=false):Decision {
        val clock=clocks.getOrPut(key){Clock()}
        if(clock.running)return Decision.JOIN
        if(!force){
            // Failed attempts never move the last success. Avoid hammering on rotation.
            if(clock.failure?.let{ now-it in 0L until 10_000L }==true)return Decision.BACKOFF
            if(!expired && clock.success?.let{ now-it in 0L until 60_000L }==true)return Decision.RECENT
        }
        clock.running=true
        return Decision.START
    }

    fun finish(key:FeedKey,now:Long,success:Boolean){
        val clock=clocks.getValue(key)
        clock.running=false
        if(success){clock.success=now;clock.failure=null}
        else clock.failure=now
    }
}
