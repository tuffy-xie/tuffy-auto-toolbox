package com.anapocket.auto

import com.anapocket.auto.AdLeftAnaPolicy.Front
import org.junit.Assert.*
import org.junit.Test

/** 12/18 14:43: the Pangle ad went to Chrome, then the Xiaomi store; ANA must come back after 3 s, not after 300 s. */
class PangleChromeReturnRegressionTest {
    private val ana = "us.ana_pocket.ANAPocket"
    @Test fun aJumpFromAnaToABrowserOrStoreBringsAnaBackAfterThreeSeconds() {
        val p = AdLeftAnaPolicy()
        assertFalse(p.shouldReturn(0, Front.ANA, true))
        assertFalse(p.shouldReturn(500, Front.AD_DESTINATION, true))     // Chrome
        assertFalse(p.shouldReturn(2_000, Front.AD_DESTINATION, true))   // then the Xiaomi store
        assertTrue(p.shouldReturn(3_500, Front.AD_DESTINATION, true))
        assertEquals(1, p.returns)
    }
    @Test fun atMostThreeReturnsPerAd() {
        val p = AdLeftAnaPolicy(); var t = 0L; var n = 0
        repeat(40) { if (p.shouldReturn(t, Front.AD_DESTINATION, true)) n++; t += 1_000 }
        assertEquals(AdLeftAnaPolicy.MAX_RETURNS, n)
    }
    @Test fun theUserOrTheSystemInBetweenMeansHandsOff() {
        // Home, a call or a system dialog first, then Chrome: the user has the phone; nothing until ANA is back.
        val p = AdLeftAnaPolicy()
        assertFalse(p.shouldReturn(0, Front.OTHER, true))
        for (t in 1_000L..30_000L step 1_000L) assertFalse(p.shouldReturn(t, Front.AD_DESTINATION, true))
        assertFalse(p.shouldReturn(31_000, Front.ANA, true))
        assertFalse(p.shouldReturn(32_000, Front.AD_DESTINATION, true))
        assertTrue(p.shouldReturn(35_000, Front.AD_DESTINATION, true))
    }
    @Test fun anEndedFlowDoesNothing() {
        val p = AdLeftAnaPolicy()
        for (t in 0L..10_000L step 1_000L) assertFalse(p.shouldReturn(t, Front.AD_DESTINATION, false))
    }
    @Test fun onlyKnownAdDestinationsCount() {
        assertEquals(Front.AD_DESTINATION, AdLeftAnaPolicy.front("com.android.chrome", ana, false))
        assertEquals(Front.AD_DESTINATION, AdLeftAnaPolicy.front("com.xiaomi.mipicks", ana, false))
        assertEquals(Front.AD_DESTINATION, AdLeftAnaPolicy.front("com.android.vending", ana, false))
        assertEquals(Front.AD_DESTINATION, AdLeftAnaPolicy.front("com.google.android.gms", ana, false))
        assertEquals(Front.ANA, AdLeftAnaPolicy.front(ana, ana, false))
        for (pkg in listOf("com.miui.home", "com.android.incallui", "com.android.phone", "com.android.systemui",
                "com.google.android.permissioncontroller", "com.anapocket.auto", "jp.naver.line.android", null))
            assertEquals(pkg.toString(), Front.OTHER, AdLeftAnaPolicy.front(pkg, ana, false))
        assertEquals(Front.OTHER, AdLeftAnaPolicy.front("com.android.chrome", ana, true))
    }
}
