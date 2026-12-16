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
                    val source:String?=null,val returnedFrom:String?=null)
    enum class Send { SENT, NOT_SENT, UNKNOWN }
    enum class Reopen { REOPENED, NOT_SENT, UNKNOWN }
    enum class Playback { NORMAL_RETURN, LOAD_REJECTED, OFFICIAL_LIMIT, UNPROVEN }
    data class Result(val completed:Boolean,val why:String="",val started:Int=0,val returned:Int=0)
    private const val STALL=3

    private fun onPage(day:Day,page:Page):Day {
        val value=page.count?:return day
        val source=page.source?:return day
        if(source!=day.source||day.observed==null)
            return day.copy(flat=0,observed=value,source=source)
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

            val confirmedReturn=returnedPage
            returnedPage=null
            val page=(confirmedReturn?:p.page())?:return if(p.limitVisible())finish(day) else no(p.pageUnavailableReason())
            if(page.limit||p.limitVisible())return finish(day)
            // A missing measurement cannot authorize an initial send. After a positively
            // retired viewing only the new, current native watch target may authorize the next.
            if(page.source==null)return no("daily_official_count_unknown")
            val n=page.count
            if(n==null&&(confirmedReturn==null||!page.watchAvailable))return no("daily_official_count_unknown")
            if(n!=null&&day.source==page.source&&day.observed?.let{n<it}==true)
                return no("daily_official_count_regressed")
            val current=onPage(day,page)
            if(current!=day){
                if(!p.save(day,current))return no("daily_state_unavailable")
                day=current
            }
            if(n!=null&&day.flat==STALL&&!day.reopened){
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
                    val a=page.count
                    val b=after?.count
                    val sameNative=after!=null&&after.source!=null&&after.source==page.source&&after.window==page.window
                    val comparable=sameNative&&a!=null&&b!=null&&b>=a
                    val next=if(comparable)afterReturn(settled,page,after!!)
                        // Unmeasured is neither an increase nor another equal reading. It
                        // interrupts the proof of a consecutive series, not the restart/STOP flags.
                        else settled.copy(flat=0)
                    if(next!=settled&&!p.save(settled,next))return no("daily_state_unavailable")
                    if(after==null||after.source==null)return no("daily_official_count_unknown")
                    if(!sameNative&&after.returnedFrom!=page.source)return no("daily_official_source_changed")
                    // Keep this fresh official observation rather than sample it a second time.
                    // send() still resolves the actual target under the existing stop/owner lock.
                    returnedPage=after
                }
            }
        }
        return no("daily_stopped")
    }
}

/** A live service owns this UI witness, not the ANA account. A proved return may bridge
 * only event transitions admitted during this particular WATCH; hard changes revoke it. */
internal class DailyViewingContinuity {
    data class Witness(val day:String,val window:Int,val id:String,internal val lifetime:String)
    class Returned internal constructor(internal val witness:Witness,internal val boundary:Long,internal val destination:Int)
    enum class Change { ORIGINAL, SDK, DIALOG, WINDOW_LIST, CONTENT, CLICK, FOCUS, OTHER_INPUT, HARD }
    private data class Transit(val source:Witness,var sent:Boolean=false,var watchClick:Boolean=false,
        var sdk:Int?=null,var dialog:Int?=null,var returningHome:Int?=null,var receipt:Pair<Int,String>?=null)
    private var revision=0L
    private var boundary=0L
    private var lifetime=java.util.UUID.randomUUID().toString()
    private var witness:Witness?=null
    private var transit:Transit?=null
    private var arrived:Returned?=null

    @Synchronized fun stamp()=revision
    @Synchronized fun hardStamp()=boundary
    @Synchronized fun sameHardStamp(old:Long?)=old!=null&&old==boundary
    private fun invalidatePage(){revision++;witness=null}
    @Synchronized fun observeChange(){
        invalidatePage()
        boundary++
        arrived=null
        transit=null
    }
    @Synchronized fun ownAppWindowState(isActivity:Boolean) {
        if(isActivity)observeChange()
    }
    @Synchronized fun breakConnection(){
        observeChange()
        lifetime=java.util.UUID.randomUUID().toString()
    }
    @Synchronized fun event(change:Change,window:Int,watchLabel:Boolean=false,label:String?=null){
        // Ordinary rendering in the exact proved native destination is not another navigation.
        if(arrived?.destination==window&&change in setOf(Change.ORIGINAL,Change.WINDOW_LIST,Change.CONTENT,Change.FOCUS))return
        val trip=transit
        val known=trip!=null&&window>=0&&window in setOf(trip.source.window,trip.sdk,trip.dialog,trip.returningHome)
        val soft=trip!=null&&window>=0&&when(change){
            Change.ORIGINAL->window==trip.source.window||
                if(trip.sdk!=null&&(trip.returningHome==null||trip.returningHome==window)){
                    trip.returningHome=window;true
                }else false
            Change.SDK->{trip.sdk=window;true}
            Change.DIALOG->if(trip.dialog==null||trip.dialog==window){trip.dialog=window;true}else false
            Change.WINDOW_LIST,Change.CONTENT->known||trip.sdk!=null
            Change.FOCUS->known
            Change.CLICK->when {
                watchLabel&&!trip.watchClick&&window==trip.source.window->{trip.watchClick=true;true}
                trip.receipt==(window to label)->{trip.receipt=null;true}
                else->trip.sdk==window
            }
            Change.OTHER_INPUT->trip.sdk==window
            Change.HARD->false
        }
        if(soft)invalidatePage() else observeChange()
    }
    @Synchronized fun prepare(old:Witness):Boolean {
        if(!current(old))return false
        arrived=null
        transit=Transit(old)
        return true
    }
    @Synchronized fun acknowledge(old:Witness,sent:Boolean) {
        val trip=transit?.takeIf{it.source==old}?:return
        if(sent)trip.sent=true else transit=null
    }
    @Synchronized fun expectReceipt(window:Int,label:String) {
        val trip=transit?.takeIf{it.sent}?:return
        if(window==trip.source.window||window==trip.dialog||window==trip.returningHome)trip.receipt=window to label
    }
    @Synchronized fun finish(old:Witness?,normalReturn:Boolean,nativeDestination:Int?=old?.window):Returned?{
        val trip=transit
        transit=null
        val dest=nativeDestination?.takeIf{it>=0}?:return null
        return trip?.takeIf{it.sent&&it.source==old&&normalReturn&&
            // The actual official return frame can precede its asynchronous Home event.
            // An already observed competing destination, however, cannot be substituted.
            (dest==it.source.window||it.sdk!=null&&(it.returningHome==null||it.returningHome==dest))}
            ?.let{Returned(it.source,boundary,dest)}.also{arrived=it}
    }
    /** Receipt + native daily return authorizes only this proved destination, not its counter. */
    @Synchronized fun returnedFrom(day:String,window:Int,sample:Long,r:Returned?):String? =
        r?.takeIf{it===arrived&&sample==revision&&it.boundary==boundary&&it.destination==window&&
            it.witness.day==day&&it.witness.lifetime==lifetime}?.witness?.id
    @Synchronized fun prove(day:String,window:Int,sample:Long,returned:Returned?=null):Witness?{
        if(sample!=revision||window<0)return null
        fun eligible(old:Witness?)=old?.takeIf{it.day==day&&it.window==window&&it.lifetime==lifetime}
        val carry=returned?.takeIf{it.boundary==boundary&&it.destination==window}?.witness
        val proved=eligible(witness)?:eligible(carry)?:Witness(day,window,java.util.UUID.randomUUID().toString(),lifetime)
        witness=proved
        return proved
    }
    @Synchronized fun current(old:Witness?)=old!=null&&old==witness
    @Synchronized fun withCurrent(old:Witness,send:()->Unit):Boolean {
        if(!current(old))return false
        send()
        return true
    }
}
