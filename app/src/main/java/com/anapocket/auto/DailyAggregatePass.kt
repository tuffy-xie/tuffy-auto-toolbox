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
    enum class Entry { ORDINARY, OBSERVE_NATIVE_FIRST, ACTIVE_WATCH_NO_AD_AUTHORITY }
    fun entry(adsAllowed:Boolean,pending:Boolean,realNative:Boolean):Entry=when{
        !adsAllowed&&pending->Entry.ACTIVE_WATCH_NO_AD_AUTHORITY
        adsAllowed&&(pending||realNative)->Entry.OBSERVE_NATIVE_FIRST
        else->Entry.ORDINARY
    }
    /** A previously sent unknown current edge may be inspected only. It cannot authorize any navigation. */
    suspend fun starting(pending:Boolean,alreadyFreshCap:suspend ()->Boolean,refresh:suspend ()->Int?):Int? =
        if(alreadyFreshCap())DAILY_AD_LIMIT else if(pending)null else refresh()
    fun mayClose(sent:Boolean,owned:Boolean,hasControl:Boolean)=sent&&owned&&hasControl
    private var lastNative:Pair<String,Int>?=null
    private var actualRunGain:Pair<String,String>?=null
    @Synchronized fun rememberGain(day:String,run:String,before:Int,after:Int){
        if(day==TokyoDate.of()&&UnifiedSweepFacts.id(run,"RT")&&retryObservedGain(before,after))actualRunGain=day to run
    }
    @Synchronized fun provedRunGain(day:String,run:String)=day==TokyoDate.of()&&actualRunGain==(day to run)
    internal fun protectIssuedEdge(edge:Edge?,day:String)=edge?.let{
        it.day==day&&UnifiedSweepFacts.id(it.run,"AD")&&it.nonce.isNotBlank()&&it.before in 0 until DAILY_AD_LIMIT
    }==true
    fun protectsNativeInput(c:android.content.Context,day:String)=day==TokyoDate.of()&&
        runCatching{protectIssuedEdge(pending(c,day),day)}.getOrDefault(true)
    @Synchronized fun rememberCounter(day:String,count:Int){
        if(day!=TokyoDate.of()||count !in 0..DAILY_AD_LIMIT)return
        val previous=lastNative?.takeIf{it.first==day}?.second
        if(previous==null||count>previous)lastNative=day to count
    }
    @Synchronized fun retryCounter(day:String):Int?=lastNative?.takeIf{it.first==day&&TokyoDate.of()==day}?.second
    fun retryObservedGain(before:Int?,after:Int?)=before!=null&&before in 0 until DAILY_AD_LIMIT&&
        after!=null&&after in 1..DAILY_AD_LIMIT&&after>before
    interface Port {
        fun live():Boolean
        suspend fun starting():Int?
        suspend fun watch(before:Int):Return
        suspend fun counter(before:Int,graceMs:Long):Int?
        fun settled(value:Int):Boolean
        fun safelyReturned():Boolean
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
            val next=port.counter(before,if(view.rendererComplete)GRACE_MS else 4_000L)
            if(!port.live()||next==null||next<before||next>DAILY_AD_LIMIT){
                if(port.live())port.safelyReturned()
                return held("official_return_counter_unverified")
            }
            if(next==before&&!view.rendererComplete){
                port.safelyReturned()
                return held("daily_renderer_completion_unverified")
            }
            if(!port.settled(next))return held("daily_current_watch_settlement_unverified")
            count=next
            if(next>before)flat=0 else if(++flat>=2)return held(TWO_COMPLETED_NO_RISE)
        }
        return held("daily_current_scope_lost")
    }

    data class Edge(val day:String,val run:String,val before:Int,val nonce:String)
    data class PureCounter(val day:String,val window:Int,val count:Int,val sameDayAnchor:Boolean)
    fun pendingRise(edge:Edge,count:Int,anchored:Boolean)=anchored&&count in edge.before+1..DAILY_AD_LIMIT
    suspend fun observePending(edge:Edge,sample:suspend ()->PureCounter?,
        exact:(PureCounter)->Boolean,settle:(PureCounter)->Boolean,cap:(PureCounter)->Boolean):Outcome {
        val seen=sample()?.takeIf{it.day==edge.day&&it.window>=0&&it.sameDayAnchor&&it.count in edge.before+1..DAILY_AD_LIMIT}
            ?:return Outcome(null,0,false,"daily_current_watch_waiting_for_fresh_unattributed_progress")
        if(!exact(seen)||!settle(seen))return Outcome(null,0,false,"daily_current_watch_settlement_unverified")
        if(seen.count==DAILY_AD_LIMIT){
            return if(cap(seen))Outcome(seen.count,0,true,"official_limit")
                else Outcome(null,0,false,"official_full_counter_unverified")
        }
        return Outcome(seen.count,0,false,"official_daily_advanced_no_input_until_scheduled_retry")
    }
    private data class LiveDeparture(val edge:Edge,val session:String,val foreign:Long,val safety:Long,
        val proof:CurrentOfficialResume.WatchEdge,val before:ForegroundActivityEvent,val sdk:ForegroundActivityEvent)
    @Volatile private var latestDeparture:LiveDeparture?=null
    fun rememberDeparture(edge:Edge,s:AutoAccessibilityService,foreign:Long,safety:Long,
        proof:CurrentOfficialResume.WatchEdge,before:ForegroundActivityEvent,sdk:ForegroundActivityEvent){
        latestDeparture=LiveDeparture(edge,s.resumeObservationSession,foreign,safety,proof,before,sdk)
    }
    internal fun exactCausalReturn(proof:CurrentOfficialResume.WatchEdge,before:ForegroundActivityEvent,
        sdk:ForegroundActivityEvent,returned:ForegroundActivityEvent?,window:Int)=
        proof.ownsNativeReturn(returned,sdk,window)&&DailyNativePosition.actualNativeReturn(before,proof.uptime,sdk,returned)
    fun currentCausalReturn(s:AutoAccessibilityService,edge:Edge,event:ForegroundActivityEvent?,window:Int)=
        latestDeparture?.let{p->p.edge==edge&&s.resumeObservationSession==p.session&&
            s.anaForeignWindowSequence.get()==p.foreign&&AccountSafetyStore.changeSerial==p.safety&&
            exactCausalReturn(p.proof,p.before,p.sdk,event,window)}==true
    private fun sameEdge(old:JSONObject?,edge:Edge)=old!=null&&old.optString("phase")=="EDGE"&&
        old.optString("nonce")==edge.nonce&&old.optString("run")==edge.run&&old.optString("day")==edge.day&&
        old.optInt("before",-1)==edge.before
    // Only two stable owned native samples after a true SDK return can carry day/counter proof
    // into a replacement controller; this records no individual viewing/receipt or reward.
    fun recordPositiveReturn(c:android.content.Context,edge:Edge,count:Int,live:()->Boolean):Boolean=
        ReliableLedger.mutate(c,EFFECT_AREA,edge.day,ID){old->
            if(!live()||!sameEdge(old,edge)||count !in edge.before+1..DAILY_AD_LIMIT)return@mutate null
            old?.put("verifiedNativeReturnPosition",count)?.put("verifiedNativeReturnDay",edge.day)
        }!=null
    fun verifiedReturnPosition(c:android.content.Context,edge:Edge):Int?=
        read(c,edge.day)?.takeIf{sameEdge(it,edge)&&it.optString("verifiedNativeReturnDay")==edge.day}
            ?.optInt("verifiedNativeReturnPosition")?.takeIf{it in edge.before+1..DAILY_AD_LIMIT}
    data class Renderer(val seconds:Int?,val terminal:Boolean,val contaminated:Boolean=false)
    class Playback {
        private var start:Pair<Int,Long>?=null
        private var last:Pair<Int,Long>?=null
        private var tainted=false
        fun invalidate(){tainted=true}
        fun observe(frame:Renderer,at:Long):Boolean {
            if(frame.contaminated){tainted=true;return false}
            if(tainted)return false
            val n=frame.seconds
            if(n!=null&&n>=0){
                if(start==null&&n>=2)start=n to at
                if(last?.let{n>it.first}==true){tainted=true;return false}
                if(last?.first!=n)last=n to at
            }
            val a=start?:return false
            val b=last?:return false
            return frame.terminal&&a.first>b.first&&b.first<=1&&
                at-a.second>=a.first*1000L&&at-b.second>=b.first*1000L
        }
    }
    internal fun sameProvider(anchor:StalledAdRestart.WatchSdk,fresh:StalledAdRestart.WatchSdk)=
        anchor.window==fresh.window&&anchor.activity==fresh.activity&&anchor.safety==fresh.safety
    internal fun edgeState(old:JSONObject?,edge:Edge):JSONObject? {
        if(edge.nonce.isBlank()||edge.run.isBlank()||edge.before !in 0 until DAILY_AD_LIMIT||
            old?.optString("phase")=="EDGE")return null
        return JSONObject().put("phase","EDGE").put("nonce",edge.nonce).put("before",edge.before)
            .put("run",edge.run).put("day",edge.day)
    }
    internal fun settleState(old:JSONObject?,edge:Edge,value:Int?,noInput:Boolean,safeReturn:Boolean=false):JSONObject? {
        if(old==null||old.optString("phase")!="EDGE"||old.optString("nonce")!=edge.nonce||
            old.optString("run")!=edge.run||old.optString("day")!=edge.day||old.optInt("before",-1)!=edge.before||
            (!noInput&&!safeReturn&&(value==null||value !in edge.before..DAILY_AD_LIMIT)))return null
        return JSONObject(old.toString()).put("phase",if(noInput)"NO_INPUT" else if(value==null)"RETURNED_UNMEASURED" else "RETURNED")
            .put("nativeCount",value?:JSONObject.NULL)
    }
    private fun read(c:android.content.Context,day:String)=
        ReliableLedger.readForDisplay(c,EFFECT_AREA,day,ID)?.let(::JSONObject)
    fun arm(c:android.content.Context,edge:Edge,live:()->Boolean):Boolean =
        ReliableLedger.mutate(c,EFFECT_AREA,edge.day,ID){old->if(live())edgeState(old,edge) else null}!=null
    fun pending(c:android.content.Context,day:String):Edge?=read(c,day)?.takeIf{it.optString("phase")=="EDGE"}?.let{
        Edge(day,it.optString("run"),it.optInt("before",-1),it.optString("nonce"))
    }
    fun settle(c:android.content.Context,edge:Edge,value:Int?,noInput:Boolean=false,safeReturn:Boolean=false,live:()->Boolean):Boolean =
        ReliableLedger.mutate(c,EFFECT_AREA,edge.day,ID){old->if(live())settleState(old,edge,value,noInput,safeReturn) else null}!=null
}
