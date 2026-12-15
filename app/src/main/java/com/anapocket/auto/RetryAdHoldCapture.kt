package com.anapocket.auto

/** Evidence from a successful refresh made by this child; never the last result or shared daily total. */
internal class RetryAdHoldCapture(
    private val invocation:RetryAdEvidence.Invocation,
    private val pending:RetryAdEvidence.PendingReceipt,
    private val verifiedPage:((Int,Clock)->VerifiedPage?)?=null,
) {
    data class Clock(val wallMs:Long,val elapsedMs:Long)
    data class VerifiedPage(val invocation:RetryAdEvidence.Invocation,val window:Int,val clock:Clock)
    private data class Signal(val official:RetryAdEvidence.OfficialRead,val window:Int,val clock:Clock,
        val officialDayAndAccountVerified:Boolean)
    private var stable:Signal?=null
    val count:Int? get()=stable?.official?.count
    val diagnostic:RetryAdEvidence.OfficialRead? get()=stable?.official
    fun clear(){stable=null}
    fun observed(count:Int,window:Int,clock:Clock){
        if(count !in 0..24||window<0||clock.elapsedMs<=0||clock.wallMs<invocation.startedAtMs||
            TokyoDate.of(clock.wallMs)!=invocation.day.toString())return
        val qualified=try { verifiedPage?.invoke(window,clock)==VerifiedPage(invocation,window,clock) }
            catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
            catch(_:RuntimeException){false}
        stable=Signal(RetryAdEvidence.OfficialRead(invocation,count,clock.wallMs,clock.elapsedMs),window,clock,qualified)
    }
    fun originalStillHeld(finish:Clock,identity:RetryAdEvidence.PendingReceipt,stillUnconfirmed:Boolean,
        currentWindow:Int?):RetryAdEvidence.ChildFinish? {
        val s=stable?:return null
        val elapsed=finish.elapsedMs-s.clock.elapsedMs
        val wall=finish.wallMs-s.clock.wallMs
        if(!stillUnconfirmed||identity!=pending||currentWindow!=s.window||
            TokyoDate.of(finish.wallMs)!=invocation.day.toString()||
            elapsed !in 0L..15_000L||wall !in 0L..15_000L||kotlin.math.abs(elapsed-wall)>1_000L)return null
        if(!s.officialDayAndAccountVerified)return null
        return RetryAdEvidence.ChildFinish(invocation,finish.wallMs,
            RetryFlowPolicy.AdHold.RECORDED_RECEIPT_UNCONFIRMED_NO_REPLAY,s.official,pending)
    }
}
