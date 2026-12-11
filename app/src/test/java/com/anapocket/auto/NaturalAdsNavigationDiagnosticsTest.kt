package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

class NaturalAdsNavigationDiagnosticsTest {
    @Test fun pendingRecheckIsDistinctAndNoExtraNavigationHappens(){
        val d=NaturalAdsNavigationDiagnostics()
        assertNull(d.summary())
        assertFalse(d.reject(NaturalAdsNavigationDiagnostics.Reason.CURRENT_DAILY_EDGE))
        assertFalse(d.reject(NaturalAdsNavigationDiagnostics.Reason.EXISTING_INPUT_VETO))
        assertEquals("daily_navigation_rejected before_watch=true reason=CURRENT_DAILY_EDGE"+
            " focus_gate=NOT_EVALUATED polls=0 semantic_invocations=0 last_control=NOT_EVALUATED",d.summary())
    }

    @Test fun noInvocationAndFrameworkFalseAreNotConfused(){
        val denied=NaturalAdsNavigationDiagnostics()
        denied.beginControl()
        assertFalse(denied.controlResult(false))
        assertTrue(denied.summary()!!.contains("reason=CONTROL_NOT_INVOKED"))
        assertTrue(denied.summary()!!.contains("semantic_invocations=0"))
        val uncertain=NaturalAdsNavigationDiagnostics()
        var calls=0
        uncertain.beginControl()
        assertFalse(uncertain.controlResult(uncertain.invokeControl{calls++;false}))
        assertEquals(1,calls)
        assertTrue(uncertain.summary()!!.contains("reason=CONTROL_OUTCOME_UNVERIFIED"))
        assertTrue(uncertain.summary()!!.contains("semantic_invocations=1 last_control=INVOKED_RESULT_UNKNOWN"))
    }

    @Test fun aSuccessfulControlIsNotTheOfficialPaneAndDoesNotLogByItself(){
        val d=NaturalAdsNavigationDiagnostics()
        repeat(12){d.poll()}
        d.beginControl()
        assertTrue(d.controlResult(d.invokeControl{true}))
        assertNull(d.summary())
        assertFalse(d.paneUnproven(foundRole=true))
        assertTrue(d.summary()!!.contains("reason=OFFICIAL_PANE_NOT_REACHED"))
        assertTrue(d.summary()!!.contains("polls=12 semantic_invocations=1 last_control=INVOKED_ACCEPTED"))
        val missing=NaturalAdsNavigationDiagnostics()
        assertFalse(missing.paneUnproven(foundRole=false))
        assertTrue(missing.summary()!!.contains("reason=NAVIGATION_ROLE_NOT_PROVEN"))
    }

    @Test fun existingFocusFailureIsTypedAndTheOriginalFrameworkExceptionPropagates(){
        val focus=NaturalAdsNavigationDiagnostics()
        assertFalse(focus.reject(NaturalAdsNavigationDiagnostics.Reason.FOCUSED_WINDOW_INVALID,
            FocusedOwnedWindow.Failure.OVERLAP_UNKNOWN))
        assertTrue(focus.summary()!!.contains("focus_gate=OVERLAP_UNKNOWN"))
        val d=NaturalAdsNavigationDiagnostics()
        d.beginControl()
        val failure=IllegalStateException("synthetic native exception")
        assertSame(failure,runCatching{d.invokeControl{throw failure}}.exceptionOrNull())
        assertNull(d.summary())
    }
}
