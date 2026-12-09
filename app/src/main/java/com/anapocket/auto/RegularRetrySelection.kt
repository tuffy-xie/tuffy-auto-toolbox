package com.anapocket.auto

import android.content.SharedPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Calendar
import java.util.TimeZone

/** Process-local ordering only; durable identity lives with the settings and original retry, not in this gate. */
internal class RetrySelectionFence {
    private val writers=Mutex()
    private var saving=false
    private var deliveries=0
    private var drained:CompletableDeferred<Unit>?=null

    suspend fun <T> change(write:suspend ()->T):T=writers.withLock {
        val wait=synchronized(this){
            saving=true
            if(deliveries==0)null else CompletableDeferred<Unit>().also{drained=it}
        }
        try{wait?.await();write()}
        finally{synchronized(this){saving=false;drained=null}}
    }

    fun delivery(whileSaving:()->Unit,ordinary:()->Unit){
        val admitted=synchronized(this){if(saving)false else{deliveries++;true}}
        if(!admitted){whileSaving();return}
        try{ordinary()}finally{
            val wake=synchronized(this){deliveries--;if(deliveries==0)drained else null}
            wake?.complete(Unit) // never run a continuation inside the monitor
        }
    }
}

/** Only settings writers that can replace the daily/tomorrow alarms share this IO lane.
 * No receiver, service, UI thread, or unrelated settings observer waits for its alarm reconciliation. */
internal class ScheduleSelectionWrites {
    private val serial=Mutex()
    data class Key(val enabled:Boolean,val mode:AnaMode,val hour:Int,val minute:Int,val tmHour:Int,val tmMinute:Int)
    companion object{
        val app=ScheduleSelectionWrites()
        fun key(s:AppSettings)=Key(s.enabled,s.mode,s.hour,s.minute,s.tomorrowHour,s.tomorrowMinute)
    }
    suspend fun save(expected:AppSettings,read:suspend ()->AppSettings,write:suspend ()->Unit,
                     apply:(AppSettings,AppSettings)->Unit):AppSettings=serial.withLock{
        val before=read()
        if(key(expected)!=key(before))return@withLock before // stale Activity, no write or alarm action
        var actual = before
        try{write()}finally{
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable){
                actual=read()
                if(key(actual)!=key(before))apply(before,actual)
            }
        }
        actual
    }
}

internal data class RetrySettings(val settings:AppSettings,val epoch:String,val tomorrowEpoch:String=TomorrowSlot.INITIAL,val reviewEpoch:String=DayReviewFacts.INITIAL,val fixedEpoch:String="fixed-initial"){
    val selected get()=settings.enabled&&settings.mode.today
    companion object{const val INITIAL="legacy-initial"}
}

internal object RegularRetrySelection {
    val fence=RetrySelectionFence()
    fun selected(s:AppSettings)=s.enabled&&s.mode.today
    fun ticketEpoch(p:SharedPreferences,day:String,source:String):String?=
        if(p.getString("pending_"+day,null)!=source)null else p.getString("selection_epoch_"+day,null)?:RetrySettings.INITIAL
    fun delivered(p:SharedPreferences,day:String,source:String,epoch:String?)=
        ticketEpoch(p,day,source)==(epoch?:RetrySettings.INITIAL)
    fun permits(p:SharedPreferences,day:String,source:String,settings:RetrySettings)=
        settings.selected&&ticketEpoch(p,day,source)==settings.epoch

    fun clearExact(p:SharedPreferences,day:String,source:String):Boolean {
        if(p.getString("pending_"+day,null)!=source)return false
        return p.edit().remove("pending_"+day).remove("selection_epoch_"+day)
            .remove("selection_timeout_"+day).remove("selection_review_"+day)
            .remove("selection_due_"+day).remove("selection_armed_"+day).remove("ind_source_"+day).remove("ind_at_"+day)
            .putBoolean("nofill_"+day,false).commit()
    }
    /** The save-transition marker does not turn an ordinary ticket into a B201 AD/CH collision ticket. */
    fun due(p:SharedPreferences,day:String,source:String):Long =
        if(p.getString("pending_"+day,null)==source)p.getLong("selection_due_"+day,0L) else 0L

    fun validTrackedTime(p:SharedPreferences,day:String,source:String,now:Long,end:Long)=
        due(p,day,source)<=0L||(now<end&&now>=p.getLong("selection_armed_"+day,0L))
    /** Original TM/check-in retain +3/+10 and their own priority. Only this previously deferred chain
     * needs its real next due recorded and capped; all calls run under the existing per-retry dispatch monitor. */
    fun handbackAt(p:SharedPreferences,day:String,source:String,now:Long,end:Long,minutes:Int):Long?{
        if(p.getString("pending_"+day,null)!=source||!validTrackedTime(p,day,source,now,end))return null
        val requested=now+minutes*60_000L
        val tracked=due(p,day,source)>0L
        // A tracked ticket cannot run at or after end; do not interrupt TM for an impossible +3 handback.
        if(tracked&&minutes==3&&requested>=end)return null
        return if(tracked)minOf(requested,end) else requested
    }
    fun mayStopTrackedTomorrow(now:Long,at:Long,end:Long)=now<at&&at<end
    fun recordHandback(p:SharedPreferences,day:String,source:String,at:Long,now:Long):Boolean{
        if(due(p,day,source)<=0L)return true
        return p.edit().putLong("selection_due_"+day,at).putLong("selection_armed_"+day,now).commit()
    }

    /** A timed-out authoritative read, never a generic I/O exception. Only an exact modern-issued or
     * already observed transition ticket gets a single bounded neutral opportunity, never an admission. */
    fun onReadTimeout(p:SharedPreferences,day:String,source:String,epoch:String?,now:Long,dayOf:(Long)->String,end:Long,
                      defer:()->String):String{
        if(dayOf(now)!=day||!delivered(p,day,source,epoch))return "stale"
        val at=due(p,day,source)
        if(!p.contains("selection_epoch_"+day)&&at<=0L)return "legacy_timeout_unbound_review"
        if(now>=end||!validTrackedTime(p,day,source,now,end)){clearExact(p,day,source);return "cutoff"}
        if(at>now)return "future_slot_already_armed"
        if(p.getString("selection_timeout_"+day,null)==source){
            if(p.getString("selection_review_"+day,null)!=source)
                p.edit().putString("selection_review_"+day,source).commit()
            return "second_timeout_review_no_alarm"
        }
        if(!p.edit().putString("selection_timeout_"+day,source).commit())return "timeout_claim_unverified"
        return defer()
    }

    /** Only an overlapping real save, or a duplicate of its recorded slot, uses this neutral B201 time slot.
     * No DataStore read, new alarm ID, business action, attempt debit, or extension past the same day cutoff. */
    fun defer(p:SharedPreferences,day:String,source:String,clock:()->Long,dayOf:(Long)->String,endOf:(Long)->Long,
              arm:(Long)->Boolean):String {
        fun matches(now:Long)=dayOf(now)==day&&p.getString("pending_"+day,null)==source
        val at=clock();if(!matches(at))return "stale"
        val end=endOf(at);val mark=maxOf(due(p,day,source),
            if(p.getString("ind_source_"+day,null)==source)p.getLong("ind_at_"+day,0L) else 0L)
        if(at>=end||mark>end||p.getLong("selection_armed_"+day,0L)>at){clearExact(p,day,source);return "cutoff"}
        val planned=if(mark>at)mark else minOf(at-at%300_000L+300_000L,end)
        val checked=clock();if(!matches(checked))return "stale"
        if(checked<at||checked>=end){clearExact(p,day,source);return "clock_or_cutoff"}
        val dueAt=if(planned>checked)planned else minOf(checked-checked%300_000L+300_000L,end)
        if(!arm(dueAt)){if(matches(clock()))clearExact(p,day,source);return "alarm_not_set"}
        if(!matches(clock()))return "stale_after_arm"
        return if(p.edit().putLong("selection_due_"+day,dueAt).putLong("selection_armed_"+day,checked).commit())"deferred" else "armed_marker_unverified"
    }
    fun endOf(now:Long)=Calendar.getInstance(TimeZone.getTimeZone("Asia/Tokyo")).apply{
        timeInMillis=now;set(Calendar.HOUR_OF_DAY,RoutineRetryPolicy.LAST_START_MINUTE/60)
        set(Calendar.MINUTE,RoutineRetryPolicy.LAST_START_MINUTE%60);set(Calendar.SECOND,0);set(Calendar.MILLISECOND,0)
    }.timeInMillis
}
