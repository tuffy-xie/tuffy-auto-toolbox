package com.anapocket.auto

import android.content.Context
import org.json.JSONObject

/** Operational only, two bounded cursors. Never a business receipt or authority to acquire the phone.
 * Kept across process/day changes: collision wins do not follow a per-rail periodic counter. */
internal object FixedScanCursor {
    data class Mark(val at:Long,val run:String,val cat:String)
    fun order(pending:List<Cat>,last:String?):List<Cat>{
        if(pending.size<2)return pending
        require(pending.distinct().size==pending.size)
        val i=pending.indexOfFirst{it.name==last}
        if(i<0)return pending
        return pending.drop(i+1)+pending.take(i+1)
    }
    fun begin(prior:Mark?,at:Long,run:String,cat:Cat,live:Boolean):Mark?{
        if(!live||at<=0||!UnifiedSweepFacts.id(run,"FX")||prior?.let{it.at==at&&it.run!=run}==true)return null
        return Mark(at,run,cat.name)
    }
    internal fun encode(m:Mark)=JSONObject().put("at",m.at).put("run",m.run).put("cat",m.cat).toString()
    internal fun decode(raw:String?):Mark?=raw?.let{
        val j=JSONObject(it)
        Mark(j.getLong("at"),j.getString("run"),j.getString("cat")).also{m->
            require(m.at>0&&UnifiedSweepFacts.id(m.run,"FX")&&Cat.ofName(m.cat)!=null)}
    }
    private fun store(c:Context)=c.getSharedPreferences("fixed_scan_cursor_v1",0)
    private fun read(c:Context,rail:FixedSweepPlan.Rail)=decode(store(c).getString(rail.name,null))
    @Synchronized fun order(c:Context,rail:FixedSweepPlan.Rail,pending:List<Cat>)=order(pending,read(c,rail)?.cat)
    /** Called only under this run's real lease and directly before preparing this category.
     * A crash after commit counts as one admitted category attempt, never as UI/business progress. */
    @Synchronized fun start(c:Context,rail:FixedSweepPlan.Rail,slot:FixedSweepPlan.Slot,run:String,cat:Cat,live:()->Boolean):Boolean {
        if(rail !in slot.rails||!live())return false
        val m=begin(read(c,rail),slot.at,run,cat,live())?:return false
        val raw=encode(m)
        return store(c).edit().putString(rail.name,raw).commit()&&read(c,rail)==m
    }
}
