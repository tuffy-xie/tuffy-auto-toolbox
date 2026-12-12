package com.anapocket.auto

import org.json.JSONObject

/** Lives on one AccessibilityService instance. Never infer an unused action from a persisted row. */
internal class LoginFyberRetry {
    companion object {
        const val SDK="com.fyber.inneractive.sdk.activities.InneractiveFullscreenAdActivity"
        const val TIMEOUT="startup_ad_timeout_300s"
        fun original(row:JSONObject,date:String):Key? {
            if(!LoginHistoryPolicy.eligible(row,date)||row.optString("reason")!=TIMEOUT||
                row.optString("adActivity")!=SDK||row.optBoolean("blankGoogleBackRequested")||
                row.optLong("finishedAt")<row.optLong("startedAt"))return null
            return Key(date,row.getString("runId"),row.getLong("startedAt"),row.getLong("finishedAt"))
        }
    }
    data class Key(val day:String,val run:String,val started:Long,val finished:Long)
    data class Screen(val event:ForegroundActivityEvent,val root:Any,val risk:Long,val continuity:Long) {
        fun same(other:Screen)=event.component==SDK&&event.pkg==StartupPolicy.ANA&&event.window>=0&&
            event.stamp()==other.event.stamp()&&event.sequence<=other.event.sequence&&
            event.atUptime<=other.event.atUptime&&root==other.root&&risk==other.risk&&continuity==other.continuity
    }
    class First(val before:ForegroundActivityEvent,val requestedAt:Long) {
        private var clean=true
        private var first:Screen?=null
        private var since=0L
        fun attempted(){clean=false}

        // The platform's Boolean never proves a return. Keep the same edge across all frames.
        enum class Phase { PREPARED, INPUT_ENTERED, ANA_RETURNED }
        private var prepared:MBridgePlaybackPolicy.EndCardAction?=null
        private var returned=false
        val phase:Phase? get()=when {
            returned->Phase.ANA_RETURNED
            prepared?.entered==true->Phase.INPUT_ENTERED
            prepared!=null->Phase.PREPARED
            else->null
        }
        fun returnedToAna(){if(prepared!=null)returned=true}
        fun dispatch(edge:MBridgePlaybackPolicy.EndCardAction,admitted:()->Boolean,exact:()->Boolean,
                     semantic:(()->Boolean, (()->Boolean,()->Boolean)->Boolean)->Boolean):MBridgePlaybackPolicy.CommonClose {
            if(returned||prepared!=null&&prepared!==edge)return MBridgePlaybackPolicy.CommonClose.REFUSED
            prepared=edge
            // Ui calls exact during preflight and again in allowed(), after its final input fence.
            return edge.dispatch(true,admitted,{true}){enter->
                semantic(exact){allowed,emit->allowed()&&enter()&&emit()}
            }
        }
        fun observe(s:Screen?,now:Long) {
            if(s==null||before.pkg!=StartupPolicy.ANA||before.window<0||s.event.window==before.window||
                before.atUptime>requestedAt||s.event.atUptime<=requestedAt||before.sequence>=s.event.sequence||
                !s.same(s)||first!=null&&!checkNotNull(first).same(s)){clean=false;return}
            if(first==null){first=s;since=now}
        }
        fun unused(now:Long,edge:MBridgePlaybackPolicy.EndCardAction):Screen?=
            first?.takeIf{clean&&!returned&&(prepared==null||prepared===edge)&&!edge.entered&&now-since>=StartupAdSequence.REWARD_VIEW_MS}
    }
    data class Ticket(val key:Key,val screen:Screen,val edge:MBridgePlaybackPolicy.EndCardAction)
    // Generation belongs to this service, not to the ticket: an intervening ANA scene must
    // revoke identity even while the original is playing or the ticket is already checked out.
    @Volatile private var continuity=0L
    private var last:Triple<String,String,Int>?=null
    @Synchronized fun screen(event:ForegroundActivityEvent,root:Any,risk:Long):Screen?=
        if(last==event.stamp())Screen(event,root,risk,continuity) else null
    fun current(t:Ticket)=t.screen.continuity==continuity
    private var ticket:Ticket?=null
    private var admitted:String?=null
    @Synchronized fun publish(run:String,scheduledRetry:Boolean) {
        admitted=run.takeIf{scheduledRetry}
        if(!scheduledRetry)invalidate()
    }
    @Synchronized fun takeAdmission(run:String):Boolean {
        if(run!=admitted)return false
        admitted=null
        return true
    }
    @Synchronized fun remember(key:Key,first:First,edge:MBridgePlaybackPolicy.EndCardAction,now:Long) {
        ticket=first.unused(now,edge)?.takeIf{it.continuity==continuity}?.let{Ticket(key,it,edge)}
    }
    @Synchronized fun changed(e:ForegroundActivityEvent) {
        if(e.pkg!=StartupPolicy.ANA)return
        if(last!=e.stamp()){invalidate();last=e.stamp()}
    }
    @Synchronized fun clicked(window:Int){if(last?.first==SDK&&last?.third==window)invalidate()}
    @Synchronized fun invalidate(){continuity++;ticket=null}
    @Synchronized fun take(key:Key):Ticket? {
        val t=ticket;ticket=null
        return t?.takeIf{it.key==key&&!it.edge.entered}
    }

    /** Existing STARTUP deadline only. A close is neither a reward nor evidence of a return.
     * Six consecutive trusted native frames hand back to the ordinary history check. */
    suspend fun observe(until:Long,t:Ticket?,now:()->Long,live:()->Boolean,
                        sdk:()->Screen?,normalWindow:()->Int?,close:(Ticket,Screen)->Boolean,
                        pause:suspend (Long)->Unit):Boolean {
        var opportunity=t
        var home:Int?=null
        var stable=0
        fun current()=live()&&now()<until
        while(current()){
            val frame=sdk()
            if(!current())return false
            if(frame==null){
                opportunity=null
                val w=normalWindow()
                if(!current())return false
                if(w==null||home!=w)stable=0
                home=w
                if(w!=null&&++stable>=6)return true
            }else{
                home=null;stable=0
                val permit=opportunity
                opportunity=null
                if(permit!=null&&this.current(permit)&&!permit.edge.entered&&permit.screen.same(frame)&&current()&&!close(permit,frame))
                    opportunity=permit // No control observed yet; no dispatch was attempted.
            }
            val left=until-now()
            if(left<=0)return false
            pause(minOf(650L,left))
        }
        return false
    }
}
