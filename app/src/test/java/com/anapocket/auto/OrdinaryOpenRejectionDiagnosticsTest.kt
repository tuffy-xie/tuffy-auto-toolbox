package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

class OrdinaryOpenRejectionDiagnosticsTest {
    @Test fun focusTelemetryUsesOnlyTheExistingPolicyResultAndDoesNotInferAnOverlayOwner(){
        val high=FocusedOwnedWindow.obstructionFailure(FixedHomeGate.Why.OTHER_APP_ABOVE)
        assertEquals(FocusedOwnedWindow.Failure.HIGH_APPLICATION_WINDOW,high)
        assertEquals(FocusedOwnedWindow.Failure.SYSTEM_OVERLAP,
            FocusedOwnedWindow.obstructionFailure(FixedHomeGate.Why.SYSTEM_BLOCKS_WORKSPACE))
        assertEquals(FocusedOwnedWindow.Failure.OVERLAP_UNKNOWN,
            FocusedOwnedWindow.obstructionFailure(FixedHomeGate.Why.OVERLAP_UNKNOWN))
        val s=OrdinaryOpenRejectionDiagnostics.Sample(OrdinaryOpenRejectionDiagnostics.Gate.FOCUSED_WINDOW_NOT_OWNED,
            focusFailure=high)
        assertTrue(s.fields(OrdinaryOpenRejectionDiagnostics.Stage.INITIAL,Cat.BIKE).contains("focus_gate=HIGH_APPLICATION_WINDOW"))
    }
    @Test fun thePhysicalOutcomeRatherThanAnEarlierRecheckDecidesWhetherTheLogMayClaimNoInput(){
        val noInput=setOf(OrdinaryCardOpen.Result.REFUSED_BEFORE_INPUT,OrdinaryCardOpen.Result.FENCED_NO_INPUT)
        OrdinaryCardOpen.Result.values().forEach{r->
            assertEquals(r in noInput,OrdinaryOpenRejectionDiagnostics.isPreInputRefusal(r))
        }
    }

    @Test fun enhancedEventsAreBoundedPerControllerAndRepeatedCategoryReason(){
        val limit=OrdinaryOpenRejectionDiagnostics.Limit(perRun=3,perReason=1)
        val initial=OrdinaryOpenRejectionDiagnostics.Stage.INITIAL
        val recheck=OrdinaryOpenRejectionDiagnostics.Stage.FINAL_RECHECK
        val focus=OrdinaryOpenRejectionDiagnostics.Gate.FOCUSED_WINDOW_NOT_OWNED
        assertFalse(limit.allow("",initial,Cat.BIKE,focus))
        assertTrue(limit.allow("rt-one",initial,Cat.BIKE,focus))
        assertFalse(limit.allow("rt-one",initial,Cat.BIKE,focus))
        assertTrue(limit.allow("rt-one",recheck,Cat.BIKE,focus))
        assertTrue(limit.allow("rt-one",initial,Cat.WALK,focus))
        assertFalse(limit.allow("rt-one",initial,Cat.CAR,focus))
        assertTrue(limit.allow("rt-two",initial,Cat.BIKE,focus))
    }

    @Test fun summaryCarriesOnlyFixedTagsAndBoundedObservedCounts(){
        val sample=OrdinaryOpenRejectionDiagnostics.Sample(
            OrdinaryOpenRejectionDiagnostics.Gate.MULTIPLE_NATIVE_ACTIONS,
            lists=1,visibleTitles=900,matchingTitles=1,candidateActions=2)
        assertEquals(
            " check=INITIAL category=BIKE reject=MULTIPLE_NATIVE_ACTIONS"+
                " list_nodes=1 visible_titles=31 title_candidates=1 candidate_actions=2 clickable_fields=-1 focus_gate=NOT_EVALUATED",
            sample.fields(OrdinaryOpenRejectionDiagnostics.Stage.INITIAL,Cat.BIKE))
    }
}
