package com.anapocket.auto

internal object DailyViewing {
    const val STOP_REASON="daily_no_growth_after_reopen"
    const val LIMIT_MESSAGE = "1日の視聴回数の上限に達しています。"
    fun limit(labels: List<String>) = labels.any { it.trim() == LIMIT_MESSAGE }
    fun suppressOnlyAdsRetry(reason:String,stopped:Boolean,otherWorkDone:Boolean)=
        reason==STOP_REASON&&stopped&&otherWorkDone
    // The protections belong to the installation/JST day. Only the numeric evidence has a source.
    data class Day(val flat:Int=0,val reopened:Boolean=false,val stopped:Boolean=false,
                   val done:Boolean=false,val inFlight:Boolean=false,val reopenPending:Boolean=false,
                   val observed:Int?=null,val source:String?=null,val dispatchAt:Long=0,val progress:Int=0)
    data class Page(val window:Int,val count:Int?,val limit:Boolean=false,val watchAvailable:Boolean=true,
                    val source:String?=null)
    enum class Send { SENT, NOT_SENT, UNKNOWN }
    enum class Reopen { REOPENED, NOT_SENT, UNKNOWN }
    enum class Playback { NORMAL_RETURN, LOAD_REJECTED, OFFICIAL_LIMIT, UNPROVEN }
    data class Result(val completed:Boolean,val why:String="",val started:Int=0,val returned:Int=0)
    private const val STALL=3

    private fun onPage(day:Day,page:Page):Day {
        val value=page.count?:return day
        val source=page.source?:return day
        if(source!=day.source||day.observed==null)
            return day.copy(observed=value,source=source)
        return if(value>day.observed)day.copy(flat=0,observed=value,progress=day.progress+1) else day
    }

    private fun afterReturn(day:Day,before:Page,after:Page):Day {
        val a=before.count?:return day
        val b=after.count?:return day
        val flat=if(b>a)0 else (day.flat+1).coerceAtMost(STALL)
        return day.copy(flat=flat,stopped=flat==STALL&&day.reopened,observed=b,progress=day.progress+if(b>a)1 else 0)
    }

    interface Port {
        fun live():Boolean
        fun state():Day
        fun save(old:Day,next:Day):Boolean
        suspend fun page():Page?
        fun pageUnavailableReason()="official_daily_page_unavailable"
        fun limitVisible():Boolean
        fun send(expected:Page):Send
        fun retireDispatch(armed:Day):Boolean=save(armed,armed.copy(inFlight=false,dispatchAt=0))
        fun releaseUnissuedReopen(claimed:Day,prior:Day):Boolean=save(claimed,prior)
        suspend fun await(before:Page):Playback
        suspend fun reopen(expected:Page):Reopen
    }

    suspend fun run(p:Port,maxStarts:Int?=null):Result {
        var starts=0
        var returns=0
        var prior:Page?=null
        fun no(why:String)=Result(false,why,starts,returns)
        fun finish(old:Day):Result=if(p.save(old,old.copy(done=true,inFlight=false,reopenPending=false,dispatchAt=0)))
            Result(true,started=starts,returned=returns) else no("daily_state_unavailable")
        while(p.live()){
            var day=p.state()
            if(day.done)return Result(true,started=starts,returned=returns)
            if(p.limitVisible())return finish(day)
            if(day.stopped)return no(STOP_REASON)
            if(day.reopenPending)return no("daily_reopen_outcome_unknown")
            if(day.inFlight)return no("daily_dispatch_outcome_unknown")

            val page=p.page()?:return if(p.limitVisible())finish(day) else no(p.pageUnavailableReason())
            if(page.limit||p.limitVisible())return finish(day)
            if(page.count==null||page.source==null)return no("daily_official_count_unknown")
            if(prior?.let{it.window!=page.window||it.source!=page.source}==true)return no("daily_official_source_changed")
            if(day.source==page.source&&day.observed?.let{page.count<it}==true)
                return no("daily_official_count_regressed")
            val current=onPage(day,page)
            if(current!=day){
                if(!p.save(day,current))return no("daily_state_unavailable")
                day=current
            }
            if(day.flat==STALL&&!day.reopened){
                val claimed=day.copy(reopened=true,reopenPending=true,flat=0)
                if(!p.save(day,claimed))return no("daily_state_unavailable")
                when(p.reopen(page)){
                    Reopen.UNKNOWN->return if(p.limitVisible())finish(claimed) else no("daily_reopen_outcome_unknown")
                    Reopen.NOT_SENT->{
                        if(!p.releaseUnissuedReopen(claimed,day))return no("daily_reopen_outcome_unknown")
                        return if(p.limitVisible())finish(day) else no("daily_reopen_not_dispatched")
                    }
                    Reopen.REOPENED->Unit
                }
                if(!p.save(claimed,claimed.copy(reopenPending=false)))return no("daily_state_unavailable")
                prior=null
                continue
            }
            if(maxStarts!=null&&starts>=maxStarts)return no("daily_run_start_cap")
            if(!page.watchAvailable)return no("daily_official_watch_not_available")
            val armed=day.copy(inFlight=true,dispatchAt=System.currentTimeMillis())
            if(!p.save(day,armed))return no("daily_state_unavailable")
            when(p.send(page)){
                Send.NOT_SENT->{
                    if(p.limitVisible())return finish(armed)
                    return if(p.retireDispatch(armed))no("daily_watch_not_dispatched") else no("daily_dispatch_outcome_unknown")
                }
                Send.UNKNOWN->return if(p.limitVisible())finish(armed) else no("daily_dispatch_outcome_unknown")
                Send.SENT->Unit
            }
            starts++
            when(p.await(page)){
                Playback.OFFICIAL_LIMIT->return finish(armed)
                Playback.UNPROVEN->return if(p.limitVisible())finish(armed) else no("daily_dispatch_outcome_unknown")
                Playback.LOAD_REJECTED->{
                    return if(p.retireDispatch(armed))no("daily_official_load_rejected")
                    else no("daily_dispatch_outcome_unknown")
                }
                Playback.NORMAL_RETURN->{
                    returns++
                    // Retire the verified native return before any second counter read.
                    if(!p.retireDispatch(armed))return no("daily_state_unavailable")
                    val settled=armed.copy(inFlight=false,dispatchAt=0)
                    val after=p.page()
                    if(after?.limit==true||p.limitVisible())return finish(settled)
                    if(after==null||after.count==null||after.source!=page.source||after.window!=page.window||
                        after.count<page.count){
                        // This completed viewing is an unknown link, not another equal pair. It
                        // breaks the proven sequence without changing today's restart or STOP.
                        if(settled.flat>0&&!p.save(settled,settled.copy(flat=0)))return no("daily_state_unavailable")
                        return no("daily_official_count_unknown")
                    }
                    val next=afterReturn(settled,page,after)
                    if(!p.save(settled,next))return no("daily_state_unavailable")
                    prior=after
                }
            }
        }
        return no("daily_stopped")
    }
}
