package com.anapocket.auto

/** The public Ads button is not an RT, a challenge recovery, a login, or a Tomorrow lease. */
internal data class StandaloneAdsOnly(val day:String,val lease:UiOwnership.Token) {
    data class Request(val reason:String,val maxAttempts:Int=DAILY_AD_LIMIT)

    fun owns(currentDay:String,currentRun:String,owner:UiOwnership.Token?,now:Long)=
        day==currentDay&&lease.app=="ANA"&&lease.run==currentRun&&lease==owner&&now<lease.expires

    /** The resolved native-role consumer rechecks this predicate at the real owned semantic edge. */
    internal fun <T:Any> nativeEdge(expected:T,live:()->Boolean,current:()->T?,send:((()->Boolean)->Boolean)):Boolean =
        live()&&send{live()&&current()==expected}

    internal sealed interface Probe<out T> {
        data object WaitForAna:Probe<Nothing>
        data object Blocked:Probe<Nothing>
        data class Clean<T:Any>(val frame:T):Probe<T>
    }
    internal class CloseOnce {
        private var attempted=false
        fun available()=!attempted
        fun send(live:()->Boolean,emit:()->Boolean):Boolean {
            if(attempted||!live())return false
            attempted=true
            return emit()
        }
    }

    companion object {
        /** No UI ownership, no busy flag and no input port while the user brings ANA to the foreground. */
        internal suspend fun <T:Any> awaitNative(
            live:()->Boolean,inspect:()->Probe<T>,pause:suspend ()->Unit
        ):T? {
            var previous:T?=null
            repeat(30) {
                if(!live())return null
                when(val next=inspect()){
                    Probe.Blocked->return null
                    Probe.WaitForAna->previous=null
                    is Probe.Clean->{
                        if(next.frame==previous&&live())return next.frame
                        previous=next.frame
                    }
                }
                pause()
            }
            return null
        }

        /** Caller holds the same monitor used by original scheduled admission; only the exact winner gets a lease. */
        internal fun <T:Any> claim(day:String,expected:T,admissible:(UiOwnership.Token?)->Boolean,
            current:()->T?,reserve:()->UiOwnership.Token?,release:(UiOwnership.Token)->Unit):StandaloneAdsOnly? {
            if(!admissible(null)||current()!=expected||!admissible(null))return null
            val lease=reserve()?:return null
            var keep=false
            try {
                if(!admissible(lease)||current()!=expected||!admissible(lease))return null
                keep=true
                return StandaloneAdsOnly(day,lease)
            } finally {
                if(!keep)release(lease)
            }
        }
    }
}
