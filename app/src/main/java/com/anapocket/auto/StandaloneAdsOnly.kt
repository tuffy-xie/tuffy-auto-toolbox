package com.anapocket.auto

/** The public Ads button is not an RT, a challenge recovery, a login, or a Tomorrow lease. */
internal data class StandaloneAdsOnly(val day:String,val lease:UiOwnership.Token,val budget:Budget?=null) {
    data class Request(val reason:String,val maxAttempts:Int=DAILY_AD_LIMIT)
    data class Focused<T:Any>(val scene:T,val session:String,val foreignEpoch:Long)

    fun owns(currentDay:String,currentRun:String,owner:UiOwnership.Token?,now:Long)=
        day==currentDay&&lease.app=="ANA"&&lease.run==currentRun&&lease==owner&&now<lease.expires

    enum class OwnEdge(val phase:String) { WATCH("ARMED"), CLOSE("DISPATCHED") }
    data class Budget(val revision:Long,val wall:Long,val elapsed:Long,val deadline:Long,val registered:Long?) {
        /** Never borrow time by stepping the wall clock backward during this request. */
        fun fits(now:Long,monotonic:Long,need:Long):Boolean =
            now>=wall&&monotonic>=elapsed&&deadline>wall&&deadline-now>=need&&deadline-wall-(monotonic-elapsed)>=need
    }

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
        // A preflight refusal is not an input. Entering Android consumes the close, even on false/throw.
        fun send(live:()->Boolean,dispatch:(entered:()->Unit)->Boolean):Boolean {
            if(attempted||!live())return false
            return dispatch { attempted=true }
        }
    }

    companion object {

        const val NATIVE_DAILY_FULL="NATIVE_DAILY_FULL"
        fun nativeDailyShape(official:Int?,limitCopy:Boolean):String? = when {
            official==DAILY_AD_LIMIT->NATIVE_DAILY_FULL
            limitCopy||official==null||official !in 0 until DAILY_AD_LIMIT->null
            else->"NATIVE_DAILY"
        }


        fun sameDayFreshCap(day:String,row:org.json.JSONObject?):Boolean =
            DayReceiptFacts.counter(day,row).complete&&row?.optString("source") in setOf(
                "fresh_native_reopened_entry_stable_4samples_3seconds",
                "new_reserved_ad_fresh_receipt_and_exact_plus_one",
                "standalone_fresh_current_day_cap_without_watch","native_official_aggregate_daily_cap")

        /** Settings 25/25 display has no day stamp. If not already trusted, anchor it by authentic same-day
         * native tab return. There is deliberately no Watch port at this boundary. */
        suspend fun observeFullWithoutWatch(shape:String,stillOwned:()->Boolean,knownFresh:()->Boolean,
            stable:suspend ()->Int?,roundTrip:suspend ()->Int?,fresh:()->Int?,publish:(Int)->Boolean):Boolean {
            if(shape!=NATIVE_DAILY_FULL||!stillOwned())return false
            val observed=if(knownFresh())stable() else roundTrip()
            if(observed!=DAILY_AD_LIMIT||!stillOwned()||fresh()!=DAILY_AD_LIMIT||!stillOwned())return false
            return publish(DAILY_AD_LIMIT)
        }

        /** Nothing is committed by stage. The final ownership check is after key/value selection, just before commit.
         * Once committed, exact readback, not subsequent focus, determines whether the publication actually persisted. */
        fun commitProvenCap(live:()->Boolean,stage:()->()->Boolean,exactReadback:()->Boolean):Boolean {
            if(!live())return false
            val commit=stage()
            if(!live()||!commit())return false
            return exactReadback()
        }

        // Existing watcher: up to 300s. Allow 120s for native verification/refresh,
        // durable official receipt handling, bounded return waits and local release.
        internal const val WATCH_BUDGET_MS=420_000L
        internal const val ADMISSION_BUDGET_MS=WATCH_BUDGET_MS+45_000L

        /** Any unresolved physical attempt outside the exact armed/dispatched own edge forbids native input. */
        internal fun journalClear(day:String,rows:List<AdAttempt>,own:AdAttempt?=null,edge:OwnEdge?=null):Boolean {
            if(rows.any{it.date!=day})return false
            val open=rows.filterNot{it.terminal}
            if(own==null||edge==null)return own==null&&edge==null&&open.isEmpty()
            return own.date==day&&open.singleOrNull()?.let{
                it.runId==own.runId&&it.index==own.index&&it.startedAt==own.startedAt&&
                    it.officialBefore==own.officialBefore&&it.officialBinding.isNotBlank()&&
                    it.officialBinding==own.officialBinding&&it.dispatchPhase==edge.phase
            }==true
        }


        /** Do not invoke any retained-work/journal read without a truly focused ANA window. */
        internal fun <T:Any> inspectFocused(focused:()->Int?,onFocusLost:(()->Unit)?=null,inspect:(Int)->Probe<T>):Probe<T> {
            val window=focused()?:return Probe.WaitForAna
            val found=inspect(window)
            if(focused()==window)return found
            onFocusLost?.invoke()
            return Probe.Blocked
        }

        /** No UI ownership, no busy flag and no input port while the user brings ANA to the foreground. */
        internal suspend fun <T:Any> awaitNative(
            live:()->Boolean,inspect:()->Probe<T>,pause:suspend ()->Unit,onDifferent:((T,T)->Unit)?=null,
            onLivenessTerminated:(()->Unit)?=null
        ):T? {
            var previous:T?=null
            repeat(30) {
                if(!live()){onLivenessTerminated?.invoke();return null}
                when(val next=inspect()){
                    Probe.Blocked->return null
                    Probe.WaitForAna->previous=null
                    is Probe.Clean->{
                        val before=previous
                        val same=next.frame==before
                        if(same&&live())return next.frame
                        if(!same&&before!=null)onDifferent?.invoke(before,next.frame)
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
