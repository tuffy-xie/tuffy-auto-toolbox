package com.anapocket.auto
/** RAM-only sleeping episode. Never adopted on process or user hand-off; renewal is passive, not a forced lock. */
internal class FixedSweepSleepChain{
    data class Watch(val run:String,val day:String,val gen:Long,val deadline:Long,val home:Boolean)
    private var gen=0L;private var woke:String?=null;private var watch:Watch?=null
    fun woke(run:String){invalidate();woke=run}
    fun invalidate(){gen++;woke=null;watch=null}
    fun watch(run:String,day:String,now:Long,home:Boolean,safe:Boolean):Watch?{
        if(woke!=run||!safe){invalidate();return null}
        woke=null;return Watch(run,day,gen,now+15*60_000,home).also{watch=it}
    }
    fun watching()=watch!=null
    fun ticket(day:String,now:Long)=watch?.takeIf{it.gen==gen&&it.day==day&&now<=it.deadline}
    fun confirm(w:Watch,day:String,now:Long,secure:Boolean,stable:Boolean,ownerFree:Boolean):Boolean{
        if(watch!==w||ticket(day,now)!==w||secure||!stable||!ownerFree)return false
        invalidate();return true
    }
}
