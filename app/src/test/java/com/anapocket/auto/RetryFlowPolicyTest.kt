package com.anapocket.auto

import com.anapocket.auto.RetryFlowPolicy.AdHold
import com.anapocket.auto.RetryFlowPolicy.Entry
import com.anapocket.auto.RetryFlowPolicy.Input
import com.anapocket.auto.RetryFlowPolicy.Next
import com.anapocket.auto.RetryFlowPolicy.Opportunity
import com.anapocket.auto.RetryFlowPolicy.Route
import com.anapocket.auto.RetryFlowPolicy.Terminal
import org.junit.Assert.*
import org.junit.Test

class RetryFlowPolicyTest {
    private val day="2026-12-15"
    private val report=Terminal("RT-old",day,100,"walk5,car150,limited=true",true,
        AdHold.RECORDED_RECEIPT_UNCONFIRMED_NO_REPLAY,14)
    private val input=Input(Entry.VALIDATED_AUTO_RETRY,"RT-new",day,"RT-old",200,250,
        report.scopeKey,true,true,true,Opportunity.SAFE_FOR_SHORT_REORDER,Opportunity.SAFE_FOR_SHORT_REORDER)
    private fun old(i:Input=input,s:Terminal?=report) =
        assertEquals(Route.ORIGINAL_ORDER,RetryFlowPolicy.plan(i,s))

    @Test fun sameDaySameSourceMayCheckAdsFirstButKeepsEveryOtherObligation() {
        val route=RetryFlowPolicy.plan(input,report)
        assertEquals(Route.VERIFY_DAILY_ADS_FIRST_KEEP_OTHER_WORK_OPEN,route)
        assertEquals(Next.RECHECK_OPEN_WORK,RetryFlowPolicy.afterAdReview(route,true,true))
        assertEquals(Next.KEEP_OTHER_WORK_OPEN,RetryFlowPolicy.afterAdReview(route,true,false))
        assertEquals(Next.KEEP_OTHER_WORK_OPEN,RetryFlowPolicy.afterAdReview(route,false,true))
    }
    @Test fun ordinaryAndRecoveryEntrypointsAreNeverReordered() {
        for(e in Entry.values().filterNot{it==Entry.VALIDATED_AUTO_RETRY})old(input.copy(entry=e))
    }
    @Test fun noTrustedTerminalOrCrossDayOrCrossSourceKeepsOrdinaryRoute() {
        old(s=null)
        old(s=report.copy(persistedTerminalAndReport=false))
        old(s=report.copy(day="2026-12-14"))
        old(input.copy(deliveredSourceRun=null))
        old(input.copy(deliveredSourceRun="RT-unrelated"))
        old(input.copy(currentRunId=report.runId))
        old(input.copy(nowMs=report.finishedAtMs))
    }
    @Test fun unknownScopeOrChangedScopeOrEndOfShortWindowDoesNotSuppressWork() {
        old(input.copy(scopeKey="walk10,car150,limited=true"))
        old(input.copy(scopeKey=""))
        old(input.copy(nowMs=250))
        old(input.copy(safeReorderUntilMs=null))
        old(input.copy(ordinaryTodayEnabled=false))
        old(input.copy(adsEnabled=false))
    }
    @Test fun recoverableTravelOfficialResumeOrNewLimitedOpportunityWins() {
        for(o in listOf(Opportunity.DUE_OR_NEW,Opportunity.UNKNOWN)) {
            old(input.copy(travel=o))
            old(input.copy(limited=o))
        }
        old(input.copy(noCompetingAdOrUnsafeSurface=false))
    }
    @Test fun noSpecificDailyHoldOrNoVerifiedIncompleteCountKeepsOrdinaryRoute() {
        old(s=report.copy(adHold=AdHold.OTHER))
        for(v in listOf(null,-1,25,26))old(s=report.copy(officialCountAtReport=v))
    }
}
