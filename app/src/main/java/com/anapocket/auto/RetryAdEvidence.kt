package com.anapocket.auto

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * B18J-RETRY-FLOW-02 offline boundary; no production callers or storage.
 * Future producer: bind the returned child to its explicit RT invocation, and commit
 * this payload with that RT's terminal report in the same finish transaction. Read that
 * exact committed RT back, never the movable lastResult pointer, display text, or day totals.
 */
internal object RetryAdEvidence {
    private val tokyo = ZoneId.of("Asia/Tokyo")

    data class Invocation(val day: LocalDate, val parentRt: String, val childAd: String, val startedAtMs: Long)

    data class OfficialRead(
        val invocation: Invocation,
        val count: Int,
        val observedAtMs: Long,
        val observedElapsedMs: Long? = null
    ) // Only the native official counter read made by this child; not the latest counter for the day.

    // Same identity tuple as the durable daily receipt. The original playback may be from an older AD.
    data class PendingReceipt(val day: LocalDate, val originalAd: String, val index: Int, val startedAtMs: Long)

    data class ChildFinish(
        val invocation: Invocation,
        val finishedAtMs: Long,
        val reason: RetryFlowPolicy.AdHold,
        val official: OfficialRead?,
        val unknownReceipt: PendingReceipt?
    )

    // Invocation is independently supplied by the enclosing finish, not copied from the child result.
    data class CommittedFinish(
        val routineDay: LocalDate,
        val routineRt: String,
        val adInvocation: Invocation?,
        val adFinish: ChildFinish?,
        val finishedAtMs: Long,
        val enabledScopeKey: String?
    )

    /** Future retry-owner handoff after validating delivery; never synthesize from reason=auto_retry. */
    data class ValidatedRetryOrigin(val day: LocalDate, val sourceRt: String, val newRt: String)

    // A read-only instruction: this does not grant playback, replay, or a completed receipt/quota.
    data class ReconcileOnly(val originalUnknownReceipt: PendingReceipt, val historicalOfficialRead: OfficialRead)

    fun reconcileFirst(
        input: RetryFlowPolicy.Input,
        origin: ValidatedRetryOrigin?,
        committedSource: CommittedFinish?,
        stillUnknownReceipt: PendingReceipt?
    ): ReconcileOnly? {
        val source = committedSource ?: return null
        val ticket = origin ?: return null
        val invocation = source.adInvocation ?: return null
        val child = source.adFinish ?: return null
        val official = child.official ?: return null
        val pending = child.unknownReceipt ?: return null
        val scope = source.enabledScopeKey ?: return null
        val day = source.routineDay
        if (ticket.day != day || ticket.day.toString() != input.day ||
            ticket.sourceRt != source.routineRt || ticket.sourceRt != input.deliveredSourceRun ||
            ticket.newRt != input.currentRunId ||
            invocation.parentRt != source.routineRt || invocation.childAd.isBlank() ||
            invocation.childAd == invocation.parentRt || invocation.day != day ||
            child.invocation != invocation || official.invocation != invocation ||
            !onDay(invocation.startedAtMs, day) || !onDay(source.finishedAtMs, day) ||
            official.observedAtMs !in invocation.startedAtMs..child.finishedAtMs ||
            child.finishedAtMs > source.finishedAtMs ||
            !onDay(input.nowMs, day) ||
            pending != stillUnknownReceipt || pending.day != day || pending.originalAd.isBlank() ||
            pending.index <= 0 || !onDay(pending.startedAtMs, day) || pending.startedAtMs > official.observedAtMs
        ) return null

        val terminal = RetryFlowPolicy.Terminal(
            source.routineRt, day.toString(), source.finishedAtMs, scope,
            persistedTerminalAndReport = true, adHold = child.reason, officialCountAtReport = official.count
        )
        return if (RetryFlowPolicy.plan(input, terminal) ==
            RetryFlowPolicy.Route.VERIFY_DAILY_ADS_FIRST_KEEP_OTHER_WORK_OPEN
        ) ReconcileOnly(pending, official) else null
    }

    private fun onDay(atMs: Long, day: LocalDate): Boolean =
        atMs > 0 && Instant.ofEpochMilli(atMs).atZone(tokyo).toLocalDate() == day
}
