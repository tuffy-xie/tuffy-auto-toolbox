package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

/** 12/18 14:43: the Pangle ad went to Chrome, then the Xiaomi store; ANA must come back after 3 s, not after 300 s. */
class PangleChromeReturnRegressionTest {
    private val ana = "us.ana_pocket.ANAPocket"
    @Test fun anotherAppForThreeSecondsBringsAnaBack() {
        val p = AdLeftAnaPolicy()
        assertFalse(p.shouldReturn(0, true, true))
        assertFalse(p.shouldReturn(2_900, true, true))
        assertTrue(p.shouldReturn(3_000, true, true))
        assertEquals(1, p.returns)
    }
    @Test fun atMostThreeReturnsPerFlow() {
        val p = AdLeftAnaPolicy(); var t = 0L; var n = 0
        repeat(40) { if (p.shouldReturn(t, true, true)) n++; t += 1_000 }
        assertEquals(AdLeftAnaPolicy.MAX_RETURNS, n)
    }
    @Test fun backInAnaOrFlowEndedResetsTheDwell() {
        val p = AdLeftAnaPolicy()
        assertFalse(p.shouldReturn(0, true, true))
        assertFalse(p.shouldReturn(2_000, false, true))
        assertFalse(p.shouldReturn(4_000, true, true))
        assertFalse(p.shouldReturn(6_000, true, false))
        assertFalse(p.shouldReturn(8_000, true, true))
    }
    @Test fun onlyRealOtherAppsCount() {
        assertTrue(AdLeftAnaPolicy.foreign("com.android.chrome", ana, false))
        assertTrue(AdLeftAnaPolicy.foreign("com.xiaomi.mipicks", ana, false))
        assertTrue(AdLeftAnaPolicy.foreign("com.google.android.gms", ana, false))
        assertTrue(AdLeftAnaPolicy.foreign("com.miui.home", ana, false))
        assertFalse(AdLeftAnaPolicy.foreign(ana, ana, false))
        assertFalse(AdLeftAnaPolicy.foreign("com.anapocket.auto", ana, false))
        assertFalse(AdLeftAnaPolicy.foreign("com.android.systemui", ana, false))
        assertFalse(AdLeftAnaPolicy.foreign("com.android.chrome", ana, true))
        assertFalse(AdLeftAnaPolicy.foreign(null, ana, false))
    }
}
