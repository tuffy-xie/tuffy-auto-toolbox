package com.anapocket.auto

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** No implicit clock, callbacks or store. Only configured anchors generate a slot. */
internal object FixedSweepPlan {
    enum class Rail { TODAY, TOMORROW }
    enum class State { COMPLETE, VERIFY, ACTIONABLE }
    data class Anchor(val minute:Int, val enabled:Boolean) { init { require(minute in 0..1439) } }
    data class Config(val today:Anchor,val tomorrow:Anchor,val generation:String)
    data class Slot(val at:Long,val rails:List<Rail>,val day:String,val generation:String)
    val zone:ZoneId=ZoneId.of("Asia/Tokyo")
    const val STEP=120
    const val TM_CUTOFF=22*60+30
    const val LATE_MS=5*60_000L
    fun date(t:Long):LocalDate=Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
    fun at(d:LocalDate, minute:Int):Long=d.atStartOfDay(zone).plusMinutes(minute.toLong()).toInstant().toEpochMilli()
    fun slots(config:Config,day:LocalDate):List<Slot> {
        val map=sortedMapOf<Int,MutableList<Rail>>()
        for((rail,anchor) in listOf(Rail.TODAY to config.today,Rail.TOMORROW to config.tomorrow)){
            if(!anchor.enabled)continue
            val end=if(rail==Rail.TOMORROW)TM_CUTOFF else 1440
            for(m in (anchor.minute+STEP) until end step STEP)map.getOrPut(m){mutableListOf()}.add(rail)
        }
        return map.map{Slot(at(day,it.key),it.value,day.toString(),config.generation)}
    }
    /** No retroactive alarm on install, midnight or settings changes. Same-day main runs remain original. */
    fun future(config:Config,now:Long):List<Slot> {
        val d=date(now)
        return (slots(config,d)+slots(config,d.plusDays(1))).filter{it.at>now}
    }
    fun valid(slot:Slot,cfg:Config,now:Long):Boolean {
        if(slot.generation!=cfg.generation||now<slot.at||now-slot.at>LATE_MS)return false
        val day=date(now)
        return slot.day==day.toString()&&slots(cfg,day).any{it==slot}
    }
    /** Strict subset when a combined ticket arrives at/after the tomorrow cutoff. */
    fun liveRails(s:Slot,now:Long)=s.rails.filter{
        it!=Rail.TOMORROW||now<at(date(s.at),TM_CUTOFF)
    }
    data class Decision(val run:Rail?,val result:Map<Rail,String>)
    fun choose(rails:List<Rail>,known:Map<Rail,State>,busy:Boolean,protected:Boolean,verifyFirst:Rail=Rail.TODAY):Decision {
        val states=rails.distinct().sortedBy{it.ordinal}.associateWith{known[it]?:State.VERIFY}
        val result=states.mapValues{if(it.value==State.COMPLETE)"official_complete" else "awaiting_evidence"}.toMutableMap()
        if(busy||protected){
            for((r,s) in states)if(s!=State.COMPLETE)result[r]=if(busy)"busy_skip" else "protected_skip"
            return Decision(null,result)
        }
        // A due actionable tomorrow is not starved by a today that can only inspect.
        val winner=states.entries.firstOrNull{it.value==State.ACTIONABLE}?.key?:
            verifyFirst.takeIf{states[it]==State.VERIFY}?:states.entries.firstOrNull{it.value==State.VERIFY}?.key
        for((r,s) in states)if(r==winner)result[r]="selected" else if(s!=State.COMPLETE)result[r]="collision_skip"
        return Decision(winner,result)
    }
}
