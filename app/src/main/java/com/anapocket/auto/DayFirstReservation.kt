package com.anapocket.auto

import android.content.Context
import kotlinx.coroutines.CancellationException

/** A read-only business prerequisite, separate from the OS alarm, its delivery and its device lease. */
internal object DayFirstReservation {
    enum class Flag { CONFIRMED, NOT_ENABLED, UNCONFIRMED }
    data class Checklist(val ads:Flag,val login:Flag,val travel:Flag) {
        val ok get()= listOf(ads,login,travel).none{it==Flag.UNCONFIRMED}
        val code get()="ads="+ads.name+",login="+login.name+",travel="+travel.name
    }
    data class Ticket(val day:String,val scope:String,val epoch:String,val revision:Long,val start:Int,val flags:Checklist)
    data class Result(val ticket:Ticket?,val reason:String)
    fun flags(today:Boolean,adOn:Boolean,categories:Boolean,ad:Boolean,sign:Boolean,travel:Boolean):Checklist {
        fun f(enabled:Boolean,done:Boolean)=when{!enabled->Flag.NOT_ENABLED;done->Flag.CONFIRMED;else->Flag.UNCONFIRMED}
        return Checklist(f(today&&adOn,ad),f(today,sign),f(today&&categories,travel))
    }
    fun window(minute:Int,start:Int)=minute>=start&&DayFirstGrid.newUnitRoom(minute)
    fun current(q:Ticket?,entry:Boolean=true):Boolean {
        if(q==null||!q.flags.ok||!Prefs.fixedLive(q.revision))return false
        val n=System.currentTimeMillis()
        return TokyoDate.of(n)==q.day&&(!entry||window(TomorrowClock.nowMinute(n),q.start))
    }
    fun read(c:Context,day:String,selected:RetrySettings?=null,entry:Boolean=true):Result {
        try{
            val rev=Prefs.fixedRevision.get()
            if(!Prefs.fixedLive(rev))return Result(null,"settings_changing")
            // 1006 has no FIXED_EPOCH; only the strict complete current selection may issue authority.
            val v=Prefs.fixedSweepSelection(c)?:return Result(null,"settings_unverified")
            if(selected!=null&&(v.tomorrowEpoch!=selected.tomorrowEpoch||TomorrowSlot.config(v.settings)!=TomorrowSlot.config(selected.settings)))return Result(null,"alarm_scope_changed")
            val s=v.settings
            val n=System.currentTimeMillis()
            val start=TomorrowWindowPolicy.start(s.tomorrowHour,s.tomorrowMinute)
            if(!s.enabled||!s.mode.tomorrow||day!=TokyoDate.of(n))return Result(null,"scope_or_day_changed")
            if(entry&&!window(TomorrowClock.nowMinute(n),start))return Result(null,"outside_reservation_window")
            val data=if(s.mode.today)FixedSweepEvidence.today(c,day,s) else null
            val cats=TravelSelectionPolicy.queue(TravelSelectionPolicy.categoryOrder,s).isNotEmpty()
            val flags=flags(s.mode.today,s.adEnabled,cats,data?.adsDone==true,data?.loginDone==true,data?.scan?.isEmpty()==true)
            if(!flags.ok)return Result(null,"today_not_confirmed:"+flags.code)
            val q=Ticket(day,DayReviewFacts.sha(DayReviewFacts.scope(s)),v.fixedEpoch,rev,start,flags)
            return if(current(q,entry))Result(q,"eligible:"+flags.code) else Result(null,"day_or_selection_changed")
        }catch(e:CancellationException){throw e}catch(e:Exception){return Result(null,"today_evidence_unreadable")}
    }
    fun again(c:Context,q:Ticket?,entry:Boolean=true):Boolean=q!=null&&current(q,entry)&&read(c,q.day,entry=entry).ticket==q&&current(q,entry)
}
