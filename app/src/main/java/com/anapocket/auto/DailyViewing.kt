package com.anapocket.auto

/**
 * Daily ads, user rules 12/16 and 12/17. ANA's own limit message means done. Three known no-growth viewings reopen ANA and
 * one more ad is tried: growth starts everything afresh, no growth pauses the ads until [DailyAdRetry] comes back. Anything
 * else (an ad that never came back, a missing button, an unreadable count) reopens ANA at most and goes on with the next
 * official button.
 */
internal object DailyViewing {
    const val STOP_REASON="daily_no_growth_after_reopen"
    const val LIMIT_MESSAGE = "1日の視聴回数の上限に達しています。"
    fun limit(labels: List<String>) = labels.any { it.trim() == LIMIT_MESSAGE }
    /** [reopened]: ANA was reopened and no ad has raised the count since. [stopped]: paused until [resumed]. */
    data class Day(val flat:Int=0,val reopened:Boolean=false,val stopped:Boolean=false,
                   val done:Boolean=false,val inFlight:Boolean=false,val reopenPending:Boolean=false,
                   val observed:Int?=null,val dispatchAt:Long=0)
    data class Page(val count:Int?,val limit:Boolean=false,val watchAvailable:Boolean=true)
    enum class Send { SENT, NOT_SENT, UNKNOWN }
    /** ENDED: the ad is over and the daily page is back. NOT_BACK: anything else; ANA is closed before the next ad. */
    enum class Playback { ENDED, NOT_BACK, OFFICIAL_LIMIT }
    data class Result(val completed:Boolean,val why:String="",val started:Int=0,val returned:Int=0)
    private const val STALL=3
    /** Consecutive problems without any known count; the run ends and the normal retry continues later. */
    private const val MISSES=3

    suspend fun awaitWatch(live:()->Boolean,waiting:()->Boolean,read:()->Page?,pause:suspend ()->Unit):Page? {
        while(live()&&waiting()){
            val page=read()
            if(page?.limit==true||page?.watchAvailable==true)return page
            pause()
        }
        return if(live())read() else null
    }

    /** [viewed]: at least one ad was issued since the last known count. An unreadable count changes nothing. */
    fun count(day:Day,n:Int,viewed:Boolean):Day {
        val seen=day.observed
        val grown=seen!=null&&n>seen
        val flat=if(grown)0 else if(viewed&&n==seen)day.flat+1 else day.flat
        val next=day.copy(observed=n,flat=flat,reopened=day.reopened&&!grown)
        return when{
            next.reopened&&flat>0->next.copy(stopped=true)
            flat<STALL->next
            else->next.copy(flat=0,reopened=true,reopenPending=true)
        }
    }
    /** A later return: ANA is reopened, its page read, and one ad decides whether to go on. */
    fun resumed(day:Day)=if(!day.stopped)day else day.copy(flat=0,reopened=true,stopped=false,reopenPending=true,inFlight=false,dispatchAt=0)

    interface Port {
        fun live():Boolean
        fun state():Day
        fun save(old:Day,next:Day):Boolean
        suspend fun page():Page?
        fun pageUnavailableReason()="official_daily_page_unavailable"
        fun limitVisible():Boolean
        fun send():Send
        fun retireDispatch(armed:Day):Boolean=save(armed,armed.copy(inFlight=false,dispatchAt=0))
        suspend fun await():Playback
        /** Close ANA; the next [page] opens it again. Only a clean daily page can lead to another ad. */
        suspend fun restart()
    }

    suspend fun run(p:Port,maxStarts:Int?=null):Result {
        var starts=0
        var returns=0
        var misses=0
        var viewed=false
        var blind=0
        fun no(why:String)=Result(false,why,starts,returns)
        fun lost()=no(if(p.live())"daily_state_unavailable" else "daily_stopped")
        fun finish(old:Day):Result=if(p.save(old,old.copy(done=true,inFlight=false,reopenPending=false,dispatchAt=0)))
            Result(true,started=starts,returned=returns) else lost()
        while(p.live()){
            var day=p.state()
            if(day.done)return Result(true,started=starts,returned=returns)
            if(p.limitVisible())return finish(day)
            if(day.stopped)return no(STOP_REASON)
            if(day.inFlight||day.reopenPending){
                // An ad that never came back (this run or an earlier one), or the reopen after ads without growth.
                viewed=viewed||day.inFlight
                p.restart()
                if(!p.save(day,day.copy(inFlight=false,reopenPending=false,dispatchAt=0)))return lost()
                continue
            }
            val page=p.page()
            if(page?.limit==true||p.limitVisible())return finish(day)
            if(page==null||!page.watchAvailable){
                val why=if(page==null)p.pageUnavailableReason() else "daily_official_watch_not_available"
                if(page==null&&starts==0||++misses>=MISSES)return no(why)
                p.restart()
                continue
            }
            if(page.count!=null){
                val counted=count(day,page.count,viewed)
                if(viewed)misses=0
                viewed=false
                blind=0
                if(counted!=day&&!p.save(day,counted))return lost()
                day=counted
                if(day.stopped||day.reopenPending)continue
            // Ads that return while the count stays unreadable prove nothing either way: leave it to a later return.
            }else if(blind>=MISSES)return no("daily_count_unreadable")
            if(maxStarts!=null&&starts>=maxStarts)return no("daily_run_start_cap")
            val armed=day.copy(inFlight=true,dispatchAt=System.currentTimeMillis())
            if(!p.save(day,armed))return lost()
            when(p.send()){
                Send.NOT_SENT->{
                    if(p.limitVisible())return finish(armed)
                    if(!p.retireDispatch(armed))return lost()
                    if(++misses>=MISSES)return no("daily_watch_not_dispatched")
                    continue
                }
                Send.UNKNOWN->{
                    if(++misses>=MISSES)return no("daily_ad_not_returned")
                    continue
                }
                Send.SENT->starts++
            }
            when(p.await()){
                // The tap met ANA's limit message and no ad played: it is not one of the viewings (12/16: 9 taps, 8 ads).
                Playback.OFFICIAL_LIMIT->{starts--;return finish(armed)}
                Playback.ENDED->{
                    returns++
                    misses=0
                    blind++
                    viewed=true
                    if(!p.retireDispatch(armed))return lost()
                }
                Playback.NOT_BACK->if(!p.limitVisible()&&++misses>=MISSES)return no("daily_ad_not_returned")
            }
        }
        return no("daily_stopped")
    }
}
