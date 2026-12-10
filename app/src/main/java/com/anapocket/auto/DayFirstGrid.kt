package com.anapocket.auto

/** All tomorrow work uses the original 1006 alarm. The persisted ticket, not the receipt minute, distinguishes main/grid. */
internal object DayFirstGrid{
    const val PREFIX="day-first-grid-v2/"
    const val GRACE=300_000L
    private const val PRIMARY="p2-"
    private const val SECONDARY="s2-"
    fun identity(primary:Boolean,nonce:String)=(if(primary)PRIMARY else SECONDARY)+nonce
    fun secondaryIdentity(id:String)=id.startsWith(SECONDARY)&&id.length>SECONDARY.length
    fun correctIdentity(id:String,primary:Boolean)=id.startsWith(if(primary)PRIMARY else SECONDARY)&&id.length>3
    /** Existing transaction cap (300 s) plus 2 minutes for the original receipt. A started unit may finish. */
    fun newUnitRoom(minute:Int)=minute in 0 until FixedSweepPlan.TM_CUTOFF-7
    data class Arrival(val day:String,val at:Long,val primary:Boolean)
    fun minutes(start:Int)=if(start in 0 until FixedSweepPlan.TM_CUTOFF)(start until FixedSweepPlan.TM_CUTOFF step 120).toList() else emptyList()
    fun next(now:Long,start:Int):Long{
        val day=FixedSweepPlan.date(now);val slots=minutes(start);require(slots.isNotEmpty())
        return slots.map{FixedSweepPlan.at(day,it)}.firstOrNull{it>now}?:FixedSweepPlan.at(day.plusDays(1),start)
    }
    fun arrival(at:Long,now:Long,start:Int):Arrival?{
        val day=FixedSweepPlan.date(at)
        if(now-at !in 0..GRACE||FixedSweepPlan.date(now)!=day||!newUnitRoom(TomorrowClock.nowMinute(now)))return null
        val m=TomorrowClock.nowMinute(at)
        if(m !in minutes(start)||at!=FixedSweepPlan.at(day,m))return null
        return Arrival(day.toString(),at,m==start)
    }
}
