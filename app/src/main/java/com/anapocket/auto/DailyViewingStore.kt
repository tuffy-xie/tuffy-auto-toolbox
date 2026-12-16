package com.anapocket.auto

import android.content.Context
import org.json.JSONObject

internal object DailyViewingStore {
    private const val AREA="dailyViewing"
    private const val KEY="day"

    fun read(c:Context,day:String):DailyViewing.Day =
        ReliableLedger.read(c,AREA,day,KEY){null}?.let{raw->
            val row=JSONObject(raw)
            DailyViewing.Day(row.getInt("flat"),row.getBoolean("reopened"),row.getBoolean("stopped"),
                row.getBoolean("done"),row.getBoolean("inFlight"),row.getBoolean("reopenPending"),
                row.optInt("observed",-1).takeIf{it in 0..25},row.optLong("dispatchAt",0))
        }?:DailyViewing.Day()

    fun pendingDispatchAt(c:Context,day:String):Long=read(c,day).let{if(it.inFlight)it.dispatchAt else 0}

    /** Only a genuinely possible outstanding send, not an old returned-but-uncounted receipt. */
    fun couldBeInFlight(c:Context,day:String):Boolean{
        val now=read(c,day)
        if(now.inFlight)return true
        // Once today's ads ran under this record, an attempt of the older ledger decides nothing any more.
        if(now!=DailyViewing.Day())return false
        val a=OfficialAdStore.attempts(c,day,readOnly=true).lastOrNull()?:return false
        if(a.completed||a.dispatchPhase=="RESERVED"&&a.dispatchArmedAt==0L&&!a.adDepartureObserved)return false
        if(a.terminal&&a.rewardConfirmed&&a.failureReason in setOf(
            "completion_not_confirmed","counter_jump_ambiguous","reward_receipt_missing"))return false
        return a.dispatchPhase in setOf("ARMED","DISPATCHED")||a.adDepartureObserved
    }

    fun save(c:Context,day:String,old:DailyViewing.Day,next:DailyViewing.Day,live:()->Boolean):Boolean =
        synchronized(ReliableLedger) {
            if(TokyoDate.of()!=day||!live()||read(c,day)!=old)return@synchronized false
            ReliableLedger.put(c,AREA,day,KEY,JSONObject().put("flat",next.flat)
                .put("reopened",next.reopened).put("stopped",next.stopped).put("done",next.done)
                .put("inFlight",next.inFlight).put("reopenPending",next.reopenPending)
                .put("observed",next.observed?:-1).put("dispatchAt",next.dispatchAt).toString())
            true
        }
}
