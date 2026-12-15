package com.anapocket.auto

/**
 * B18J-RETRY-FLOW-02: pure ordering decision. This does not accept/bind an Android retry ticket,
 * know a current official count, inspect an app, suppress any work, or persist a business result.
 */
internal object RetryFlowPolicy {
    enum class Entry { MANUAL, DAILY, VALIDATED_AUTO_RETRY, RECOVERY, UNKNOWN }
    enum class Route { ORIGINAL_ORDER, VERIFY_DAILY_ADS_FIRST_KEEP_OTHER_WORK_OPEN }
    enum class Next { KEEP_OTHER_WORK_OPEN, RECHECK_OPEN_WORK }
    enum class AdHold { RECORDED_RECEIPT_UNCONFIRMED_NO_REPLAY, OTHER }
    enum class Opportunity { SAFE_FOR_SHORT_REORDER, DUE_OR_NEW, UNKNOWN }

    /** Strictly read back from the finished source run, not from the last arbitrary day row. */
    data class Terminal(
        val runId: String,
        val day: String,
        val finishedAtMs: Long,
        val scopeKey: String,
        val persistedTerminalAndReport: Boolean,
        val adHold: AdHold,
        val officialCountAtReport: Int?
    )

    data class Input(
        val entry: Entry,
        val currentRunId: String,
        val day: String,
        val deliveredSourceRun: String?,
        val nowMs: Long,
        // A short, same-day expiry derived by the caller from actual opportunities. Unknown means no reorder.
        val safeReorderUntilMs: Long?,
        val scopeKey: String,
        val ordinaryTodayEnabled: Boolean,
        val adsEnabled: Boolean,
        val noCompetingAdOrUnsafeSurface: Boolean,
        val travel: Opportunity,
        val limited: Opportunity
    )

    fun plan(i: Input, source: Terminal?): Route {
        if (source == null ||
            i.entry != Entry.VALIDATED_AUTO_RETRY ||
            i.day.isBlank() || i.day != source.day ||
            i.deliveredSourceRun.isNullOrBlank() || i.deliveredSourceRun != source.runId ||
            i.currentRunId.isBlank() || i.currentRunId == source.runId ||
            i.scopeKey.isBlank() || i.scopeKey != source.scopeKey ||
            !source.persistedTerminalAndReport ||
            i.nowMs <= source.finishedAtMs || source.finishedAtMs <= 0 ||
            i.safeReorderUntilMs == null || i.nowMs >= i.safeReorderUntilMs ||
            !i.ordinaryTodayEnabled || !i.adsEnabled || !i.noCompetingAdOrUnsafeSurface ||
            source.adHold != AdHold.RECORDED_RECEIPT_UNCONFIRMED_NO_REPLAY ||
            source.officialCountAtReport == null || source.officialCountAtReport !in 0..24 ||
            i.travel != Opportunity.SAFE_FOR_SHORT_REORDER ||
            i.limited != Opportunity.SAFE_FOR_SHORT_REORDER
        ) return Route.ORIGINAL_ORDER

        // Prior evidence just changes which read happens first. It does not replay, mark complete, or
        // license skipping a card when the current official view, time or eligibility has changed.
        return Route.VERIFY_DAILY_ADS_FIRST_KEEP_OTHER_WORK_OPEN
    }

    fun afterAdReview(route: Route, sameDay: Boolean, safeToLeaveAds: Boolean): Next =
        if (route == Route.VERIFY_DAILY_ADS_FIRST_KEEP_OTHER_WORK_OPEN && sameDay && safeToLeaveAds)
            Next.RECHECK_OPEN_WORK else Next.KEEP_OTHER_WORK_OPEN
}
