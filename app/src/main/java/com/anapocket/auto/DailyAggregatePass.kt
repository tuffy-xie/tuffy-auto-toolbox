package com.anapocket.auto

import org.json.JSONObject

/** One daily run counts only an official, current Today counter. A renderer completion is not a reward. */
internal object DailyAggregatePass {
    const val TWO_COMPLETED_NO_RISE="official_counter_flat_after_two_verified_views"
    private const val EFFECT_AREA="daily_official_current_watch_v1"
    private const val ID="one_current_edge"
    const val GRACE_MS=15_000L
    data class Return(val accepted:Boolean,val causalNative:Boolean,val rendererComplete:Boolean)
    data class Outcome(val count:Int?,val watch:Int,val done:Boolean,val reason:String)
    interface Port {
        fun live():Boolean
        suspend fun starting():Int?
        suspend fun watch(before:Int):Return
        suspend fun counter(graceMs:Long):Int?
        fun settled(value:Int):Boolean
        suspend fun cap():Boolean
    }
    suspend fun run(port:Port,budget:Int):Outcome {
        var count=port.starting()?.takeIf{it in 0..DAILY_AD_LIMIT}
        var starts=0
        var flat=0
        fun held(reason:String)=Outcome(count,starts,false,reason)
        while(port.live()){
            val before=count?:return held("fresh_official_counter_unavailable")
            if(before==DAILY_AD_LIMIT)
                return if(port.cap())Outcome(before,starts,true,"official_limit")else held("official_full_counter_unverified")
            if(starts>=budget.coerceIn(1,DAILY_AD_LIMIT))return held("bounded_daily_views")
            val view=port.watch(before)
            if(view.accepted)starts++
            if(!view.accepted||!view.causalNative||!port.live())return held("daily_watch_outcome_unverified")
            var next=port.counter(0L)
            if(next==before&&view.rendererComplete)next=port.counter(GRACE_MS)
            if(!port.live()||next==null||next<before||next>DAILY_AD_LIMIT)return held("official_return_counter_unverified")
            if(next==before&&!view.rendererComplete)return held("daily_renderer_completion_unverified")
            if(!port.settled(next))return held("daily_current_watch_settlement_unverified")
            count=next
            if(next>before)flat=0 else if(++flat>=2)return held(TWO_COMPLETED_NO_RISE)
        }
        return held("daily_current_scope_lost")
    }

    data class Edge(val day:String,val run:String,val before:Int,val nonce:String)
    internal fun edgeState(old:JSONObject?,edge:Edge):JSONObject? {
        if(edge.nonce.isBlank()||edge.run.isBlank()||edge.before !in 0 until DAILY_AD_LIMIT||
            old?.optString("phase")=="EDGE")return null
        return JSONObject().put("phase","EDGE").put("nonce",edge.nonce).put("before",edge.before)
            .put("run",edge.run).put("day",edge.day)
    }
    internal fun settleState(old:JSONObject?,edge:Edge,value:Int?,noInput:Boolean):JSONObject? {
        if(old==null||old.optString("phase")!="EDGE"||old.optString("nonce")!=edge.nonce||
            old.optString("run")!=edge.run||old.optString("day")!=edge.day||old.optInt("before",-1)!=edge.before||
            (!noInput&&(value==null||value !in edge.before..DAILY_AD_LIMIT)))return null
        return JSONObject(old.toString()).put("phase",if(noInput)"NO_INPUT" else "RETURNED")
            .put("nativeCount",value?:JSONObject.NULL)
    }
    private fun read(c:android.content.Context,day:String)=
        ReliableLedger.readForDisplay(c,EFFECT_AREA,day,ID)?.let(::JSONObject)
    fun arm(c:android.content.Context,edge:Edge,live:()->Boolean):Boolean =
        ReliableLedger.mutate(c,EFFECT_AREA,edge.day,ID){old->if(live())edgeState(old,edge) else null}!=null
    fun pending(c:android.content.Context,day:String):Edge?=read(c,day)?.takeIf{it.optString("phase")=="EDGE"}?.let{
        Edge(day,it.optString("run"),it.optInt("before",-1),it.optString("nonce"))
    }
    fun settle(c:android.content.Context,edge:Edge,value:Int?,noInput:Boolean=false,live:()->Boolean):Boolean =
        ReliableLedger.mutate(c,EFFECT_AREA,edge.day,ID){old->if(live())settleState(old,edge,value,noInput) else null}!=null
}
