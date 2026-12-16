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
                   val observed:Int?=null,val source:String?=null,val dispatchAt:Long=0,
                   val progress:Int=0) // legacy serialized value retained; no new counter bookkeeping
    data class Page(val window:Int,val count:Int?,val limit:Boolean=false,val watchAvailable:Boolean=true,
                    val source:String?=null)
    enum class Send { SENT, NOT_SENT, UNKNOWN }
    data class Dispatch(val state:Send,val before:Page?=null)
    enum class Reopen { REOPENED, NOT_SENT, UNKNOWN }
    enum class Playback { NORMAL_RETURN, LOAD_REJECTED, OFFICIAL_LIMIT, UNPROVEN }
    data class Result(val completed:Boolean,val why:String="",val started:Int=0,val returned:Int=0)
    private const val STALL=3

    suspend fun awaitWatch(live:()->Boolean,waiting:()->Boolean,read:()->Page?,pause:suspend ()->Unit):Page? {
        while(live()&&waiting()){
            val page=read()
            if(page?.limit==true||page?.watchAvailable==true)return page
            pause()
        }
        return if(live())read() else null
    }

    private fun onPage(day:Day,page:Page):Day {
        val value=page.count?:return day
        val source=page.source?:return day
        if(source!=day.source||day.observed==null)
            return day.copy(flat=0,observed=value,source=source)
        return if(value!=day.observed)day.copy(flat=0,observed=value) else day
    }

    private fun afterReturn(day:Day,before:Page,after:Page):Day {
        val a=before.count?:return day
        val b=after.count?:return day
        val flat=if(b>a)0 else (day.flat+1).coerceAtMost(STALL)
        return day.copy(flat=flat,stopped=flat==STALL&&day.reopened,observed=b)
    }

    interface Port {
        fun live():Boolean
        fun state():Day
        fun save(old:Day,next:Day):Boolean
        suspend fun page():Page?
        fun pageUnavailableReason()="official_daily_page_unavailable"
        fun limitVisible():Boolean
        fun send():Dispatch
        fun retireDispatch(armed:Day):Boolean=save(armed,armed.copy(inFlight=false,dispatchAt=0))
        fun releaseUnissuedReopen(claimed:Day,prior:Day):Boolean=save(claimed,prior)
        suspend fun await():Playback
        suspend fun reopen(expected:Page):Reopen
    }

    suspend fun run(p:Port,maxStarts:Int?=null):Result {
        var starts=0
        var returns=0
        var returnedPage:Page?=null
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

            val page=(returnedPage?:p.page())?:return if(p.limitVisible())finish(day) else no(p.pageUnavailableReason())
            returnedPage=null
            if(page.limit||p.limitVisible())return finish(day)
            val current=onPage(day,page)
            if(current!=day){
                if(!p.save(day,current))return no("daily_state_unavailable")
                day=current
            }
            if(page.count!=null&&page.source!=null&&day.flat==STALL&&!day.reopened){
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
                continue
            }
            if(maxStarts!=null&&starts>=maxStarts)return no("daily_run_start_cap")
            if(!page.watchAvailable)return no("daily_official_watch_not_available")
            val armed=day.copy(inFlight=true,dispatchAt=System.currentTimeMillis())
            if(!p.save(day,armed))return no("daily_state_unavailable")
            val dispatch=p.send()
            when(dispatch.state){
                Send.NOT_SENT->{
                    if(p.limitVisible())return finish(armed)
                    return if(p.retireDispatch(armed))no("daily_watch_not_dispatched") else no("daily_dispatch_outcome_unknown")
                }
                Send.UNKNOWN->return if(p.limitVisible())finish(armed) else no("daily_dispatch_outcome_unknown")
                Send.SENT->Unit
            }
            starts++
            when(p.await()){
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
                    val before=dispatch.before
                    val a=before?.count
                    val b=after?.count
                    val comparable=before!=null&&after!=null&&before.source!=null&&before.source==after.source&&
                        a!=null&&b!=null&&b>=a
                    val next=if(comparable)afterReturn(onPage(settled,before!!),before,after!!) else settled.copy(flat=0)
                    if(next!=settled&&!p.save(settled,next))return no("daily_state_unavailable")
                    if(after==null)return no(p.pageUnavailableReason())
                    // The numeric comparison above cannot authorize or veto the next WATCH.
                    returnedPage=after
                }
            }
        }
        return no("daily_stopped")
    }
}

/** Track only whether two real numeric observations are comparable, and whether a
 * native notice still belongs to the current dispatch. Nothing here permits a WATCH. */
internal class DailyViewingContinuity {
    enum class Change { ORIGINAL, SDK, DIALOG, WINDOW_LIST, CONTENT, CLICK, FOCUS, OTHER_INPUT, HARD }
    private data class Transit(val window:Int,var watchClick:Boolean=false,var sdk:Int?=null,
        var dialog:Int?=null,var receipt:Pair<Int,String>?=null)
    private var epoch=0L
    private var boundary=0L
    private var lifetime=java.util.UUID.randomUUID().toString()
    private var numericWindow:Int?=null
    private var transit:Transit?=null

    @Synchronized fun stamp()=epoch
    @Synchronized fun hardStamp()=boundary
    @Synchronized fun sameHardStamp(old:Long?)=old!=null&&old==boundary
    @Synchronized fun observedSource(window:Int,sample:Long):String? {
        if(window<0||sample!=epoch)return null
        numericWindow=window
        // A native render can replace its window without changing the official observation source.
        return "$lifetime:$boundary"
    }
    @Synchronized fun observeChange(){
        epoch++;boundary++;numericWindow=null;transit=null
    }
    @Synchronized fun ownAppWindowState(isActivity:Boolean) { if(isActivity)observeChange() }
    @Synchronized fun breakConnection(){
        observeChange()
        lifetime=java.util.UUID.randomUUID().toString()
    }
    @Synchronized fun event(change:Change,window:Int,watchLabel:Boolean=false,label:String?=null){
        val trip=transit
        val passive=change in setOf(Change.ORIGINAL,Change.WINDOW_LIST,Change.CONTENT,Change.FOCUS)
        if(trip==null&&passive&&window>=0){
            if(window!=numericWindow){epoch++;numericWindow=window}
            return
        }
        if(trip==null||window<0){observeChange();return}
        when(change){
            Change.SDK->trip.sdk=window
            Change.DIALOG->if(trip.dialog==null||trip.dialog==window)trip.dialog=window else observeChange()
            Change.ORIGINAL->if(window!=trip.window&&window!=numericWindow){epoch++;numericWindow=window}
            Change.WINDOW_LIST,Change.CONTENT,Change.FOCUS->if(window!=trip.window&&window!=trip.sdk&&window!=trip.dialog&&window!=numericWindow){
                epoch++;numericWindow=window
            }
            Change.CLICK->when {
                watchLabel&&!trip.watchClick&&window==trip.window->trip.watchClick=true
                trip.receipt==(window to label)->trip.receipt=null
                window!=trip.sdk->observeChange()
            }
            Change.OTHER_INPUT->if(window!=trip.sdk)observeChange()
            Change.HARD->observeChange()
        }
    }
    @Synchronized fun begin(window:Int){transit=Transit(window)}
    @Synchronized fun finish(){transit=null}
    @Synchronized fun expectReceipt(window:Int,label:String){
        val trip=transit?:return
        if(window==trip.window||window==trip.dialog||window==numericWindow)trip.receipt=window to label
    }
}
