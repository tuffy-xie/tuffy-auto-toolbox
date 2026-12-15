package com.anapocket.auto

import com.anapocket.auto.RetryAdEvidence.Invocation
import com.anapocket.auto.RetryAdEvidence.OfficialRead
import com.anapocket.auto.RetryAdEvidence.PendingReceipt
import com.anapocket.auto.RetryAdEvidence.ChildFinish
import com.anapocket.auto.RetryAdEvidence.CommittedFinish
import com.anapocket.auto.RetryAdEvidence.ValidatedRetryOrigin
import com.anapocket.auto.RetryAdEvidence.ReconcileOnly
import com.anapocket.auto.RetryFlowPolicy.Entry
import com.anapocket.auto.RetryFlowPolicy.Opportunity
import com.anapocket.auto.RetryFlowPolicy.Input
import com.anapocket.auto.RetryFlowPolicy.AdHold
import com.anapocket.auto.RetryFlowPolicy.Route
import com.anapocket.auto.RetryFlowPolicy.Terminal
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class RetryAdEvidenceTest {
    private val day = LocalDate.parse("2026-12-15")
    private val t = Instant.parse("2026-12-15T13:00:00Z").toEpochMilli()
    private val scope = "walk5,car150,limited=true"
    private val ad = Invocation(day, "RT-source", "AD-review", t)
    private val receipt = PendingReceipt(day, "AD-original", 15, t - 1000)
    private val count = OfficialRead(ad, 14, t + 20)
    private val child = ChildFinish(ad, t + 30, AdHold.RECORDED_RECEIPT_UNCONFIRMED_NO_REPLAY, count, receipt)
    private val report = CommittedFinish(day, ad.parentRt, ad, child, t + 50, scope)
    private val origin = ValidatedRetryOrigin(day, ad.parentRt, "RT-retry")
    private val request = Input(Entry.VALIDATED_AUTO_RETRY, origin.newRt, day.toString(), origin.sourceRt,
        t + 100, t + 200, scope, true, true, true, Opportunity.SAFE_FOR_SHORT_REORDER,
        Opportunity.SAFE_FOR_SHORT_REORDER)

    private fun match(
        i: Input = request, o: ValidatedRetryOrigin? = origin,
        r: CommittedFinish? = report, p: PendingReceipt? = receipt
    ) = RetryAdEvidence.reconcileFirst(i, o, r, p)

    @Test fun exactCommittedSourceOpensOnlyReconciliationAndKeepsOriginalUnknown() {
        val advice = requireNotNull(match())
        assertEquals(ReconcileOnly(receipt, count), advice)
        assertNotEquals(ad.childAd, advice.originalUnknownReceipt.originalAd)
        // Repeat is idempotent evidence selection. It neither mutates UNKNOWN nor returns a playback action.
        assertEquals(advice, match())
        assertNull(match(r = report.copy(adFinish = child.copy(official = null))))
        assertNull(match(r = report.copy(adFinish = child.copy(official = count.copy(count = 25)))))
        assertNull(match(r = report.copy(adFinish = child.copy(reason = AdHold.OTHER))))
    }

    @Test fun priorLooseProjectionCouldNotTellUnrelatedChildWithSameCountFromRealFinish() {
        val unrelated = ad.copy(childAd = "AD-manual")
        val wrong = report.copy(adFinish = child.copy(invocation = unrelated, official = OfficialRead(unrelated, 14, t + 20)))
        fun priorProjection(row: CommittedFinish) = Terminal(row.routineRt, day.toString(), row.finishedAtMs,
            scope, true, requireNotNull(row.adFinish).reason, row.adFinish.official?.count)
        assertEquals(priorProjection(report), priorProjection(wrong))
        assertEquals(Route.VERIFY_DAILY_ADS_FIRST_KEEP_OTHER_WORK_OPEN, RetryFlowPolicy.plan(request, priorProjection(wrong)))
        assertNull(match(r = wrong))
        assertNotNull(match(r = report))
    }

    @Test fun looseLastResultOrFinishMissingExplicitChildLinkDoesNotAuthorizeReorder() {
        val manual = ad.copy(parentRt = "RT-manual", childAd = "AD-manual")
        val overwritten = child.copy(invocation = manual, official = OfficialRead(manual, 14, t + 60))
        assertNull(match(r = null)) // A mutable lastResult cannot stand in for a committed source finish.
        assertNull(match(r = report.copy(adInvocation = null, adFinish = overwritten)))
        assertNull(match(r = report.copy(adFinish = overwritten)))
        assertEquals(ReconcileOnly(receipt, count), match()) // The exact linked finish is independent of the pointer.
    }

    @Test fun differentParentChildAndRetryOwnerAllFallBack() {
        assertNull(match(r = report.copy(adInvocation = ad.copy(parentRt = "RT-other"))))
        assertNull(match(r = report.copy(adFinish = child.copy(official = count.copy(invocation = ad.copy(childAd = "AD-other"))))))
        assertNull(match(r = report.copy(adFinish = child.copy(official = count.copy(invocation = ad.copy(parentRt = "RT-other"))))))
        assertNull(match(r = report.copy(adFinish = null)))
        assertNull(match(o = null))
        assertNull(match(o = origin.copy(sourceRt = "RT-other")))
        assertNull(match(o = origin.copy(newRt = "RT-other")))
        assertNull(match(i = request.copy(entry = Entry.MANUAL)))
        assertNull(match(i = request.copy(entry = Entry.DAILY)))
        assertNull(match(i = request.copy(entry = Entry.RECOVERY)))
    }

    @Test fun jstNotUtcAndOfficialReadMustBeInsideLinkedChild() {
        val midnightJst = Instant.parse("2026-12-15T15:00:00Z").toEpochMilli()
        assertNull(match(i = request.copy(nowMs = midnightJst, safeReorderUntilMs = midnightJst + 1)))
        assertNull(match(o = origin.copy(day = day.plusDays(1))))
        assertNull(match(r = report.copy(routineDay = day.minusDays(1))))
        assertNull(match(r = report.copy(adFinish = child.copy(official = count.copy(invocation = ad.copy(day = day.minusDays(1)))))))
        assertNull(match(r = report.copy(finishedAtMs = midnightJst)))
        assertNull(match(r = report.copy(adFinish = child.copy(official = count.copy(observedAtMs = t - 1)))))
        assertNull(match(r = report.copy(adFinish = child.copy(official = count.copy(observedAtMs = midnightJst)))))
        assertNull(match(r = report.copy(adFinish = child.copy(finishedAtMs = t + 60))))
    }

    @Test fun disappearingOrChangedUnknownIdentityNothingToInferFromCounter() {
        assertNull(match(p = null))
        assertNull(match(p = receipt.copy(originalAd = "")))
        assertNull(match(p = receipt.copy(index = 16)))
        assertNull(match(p = receipt.copy(startedAtMs = receipt.startedAtMs + 1)))
        assertNull(match(r = report.copy(adFinish = child.copy(unknownReceipt = null))))
        val bad = receipt.copy(day = day.minusDays(1))
        assertNull(match(r = report.copy(adFinish = child.copy(unknownReceipt = bad)), p = bad))
    }

    @Test fun scopeAndExistingOpportunityPolicyStillControlOrdering() {
        assertNull(match(r = report.copy(enabledScopeKey = null)))
        assertNull(match(i = request.copy(scopeKey = "")))
        assertNull(match(i = request.copy(scopeKey = "walk10,car150,limited=true")))
        assertNull(match(i = request.copy(adsEnabled = false)))
        assertNull(match(i = request.copy(limited = Opportunity.DUE_OR_NEW)))
        assertNull(match(i = request.copy(travel = Opportunity.UNKNOWN)))
        assertNull(match(i = request.copy(safeReorderUntilMs = null)))
        assertNull(match(i = request.copy(noCompetingAdOrUnsafeSurface = false)))
        assertNotNull(match()) // Proper facts can yield reconciliation again; no global/sticky block.
    }
}
