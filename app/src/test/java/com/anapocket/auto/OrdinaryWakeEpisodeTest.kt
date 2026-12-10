package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test
class OrdinaryWakeEpisodeTest{
    @Test fun manuallyLitBeforeActivityAndLateCallbacksNeverAuthorizeBusiness(){
        for(present in listOf(true,false)){val e=OrdinaryWakeEpisode(true);assertFalse(e.screen(true,present));assertFalse(e.display(true));assertFalse(e.callback(true))}
        val e=OrdinaryWakeEpisode(true);assertFalse(e.display(false));assertFalse(e.callback(true))
        val x=OrdinaryWakeEpisode(true);assertTrue(x.display(true));assertTrue(x.screen(true,false));assertFalse(x.screen(true,true));assertFalse(x.callback(true))
        val y=OrdinaryWakeEpisode(true);assertTrue(y.display(true));assertTrue(y.screen(true,false));assertEquals(OrdinaryWakeEpisode.Phase.CANCELLED,y.focus(true,false))
    }
    @Test fun finishingOurWindowDoesNotEndTheListenerOrAuthorizeSecondPowerCycle(){
        fun restored():OrdinaryWakeEpisode=OrdinaryWakeEpisode(true).apply{display(true);screen(true,false);focus(true,true);callback(true);assertTrue(restoring())}
        val off=restored();assertFalse(off.screen(false,false));assertEquals(OrdinaryWakeEpisode.Phase.CANCELLED,off.phase)
        val twice=restored();assertFalse(twice.screen(true,false))
        val expected=restored();assertTrue(expected.screen(true,true));assertFalse(expected.screen(true,true))
        val late=OrdinaryWakeEpisode(true);late.display(true);assertEquals(OrdinaryWakeEpisode.Phase.DISPLAY,late.focus(false,true))
        late.screen(true,false);assertEquals(OrdinaryWakeEpisode.Phase.DISMISSING,late.focus(true,true));assertTrue(late.callback(true))
    }
    @Test fun androidNonePresentMayArriveAfterOurDisplayBeforeOnButItIsNotProof(){
        val n=OrdinaryWakeEpisode(false);assertFalse(OrdinaryWakeEpisode(false).screen(true,true,true))
        assertTrue(n.display(true));assertTrue(n.screen(true,true,true))
        assertEquals(OrdinaryWakeEpisode.Phase.DISPLAY,n.focus(true,false));assertTrue(n.screen(true,false,true))
        assertEquals(OrdinaryWakeEpisode.Phase.CONFIRMED,n.focus(true,false));assertTrue(n.restoring())
        assertFalse(n.screen(true,true,true))
        val x=OrdinaryWakeEpisode(false);x.display(true);assertFalse(x.screen(true,true,false))
    }
    @Test fun ownerRechecksEachTimeAndOneShotDismissNeverCrossesAUserScroll(){
        repeat(2){val x=OrdinaryWakeEpisode(true);assertTrue(x.display(true));assertEquals(OrdinaryWakeEpisode.Phase.DISPLAY,x.focus(true,true))
            assertTrue(x.screen(true,false));assertEquals(OrdinaryWakeEpisode.Phase.DISMISSING,x.focus(true,true));assertTrue(x.callback(true))}
        val y=OrdinaryWakeEpisode(true);y.display(true);y.screen(true,false);y.focus(true,true);y.cancel();assertFalse(y.callback(true))
        val n=OrdinaryWakeEpisode(false);n.display(true);n.screen(true,false);assertEquals(OrdinaryWakeEpisode.Phase.CONFIRMED,n.focus(true,false))
    }
}
