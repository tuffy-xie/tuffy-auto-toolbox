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
    /** Real usagestats 12/18: Pangle 14:43:15, Chrome 14:43:31-35, system chooser (android) 14:43:35-36, Xiaomi store to 14:48:16. */
    private fun replay(chromeMs: Long): Long? {
        val p = AdLeftAnaPolicy(); var t = 0L
        fun pkg(t: Long) = when {
            t < 16_000 -> ana
            t < 16_000 + chromeMs -> "com.android.chrome"
            t < 17_000 + chromeMs -> "android"
            else -> "com.xiaomi.mipicks"
        }
        while (t < 300_000) {
            val front = pkg(t)
            if (p.shouldReturn(t, AdLeftAnaPolicy.front(front, ana, false), true)) return t
            t += 1_000
        }
        return null
    }
    @Test fun dec18RealPathIsBroughtBackWhileChromeIsStillInFront() {
        val at = replay(4_000)!!; assertTrue("$at", at in 19_000L..20_000L)
    }
    @Test fun dec18PathWithAShortChromeIsBroughtBackOverTheStore() {
        for (chrome in listOf(500L, 1_000L, 2_000L)) {
            val at = replay(chrome)!!
            assertTrue("chrome=$chrome at=$at", at >= 16_000 + chrome + 1_000 && at <= 16_000 + chrome + 4_000)
        }
    }
    @Test fun theSystemChooserAloneNeverBringsAnaBack() {
        val p = AdLeftAnaPolicy()
        assertEquals(Front.PASSING, AdLeftAnaPolicy.front("android", ana, false))
        for (t in 0L..20_000L step 1_000L) assertFalse(p.shouldReturn(t, Front.PASSING, true))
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
    @Test fun dec19StuckAdRestartLooksAtAnaBeforeDecidingTheAdIsGone() {
        // 12:40:12 the timed-out BIKE 2km ad (Pangle) was on the Xiaomi store's chooser: restart skipped, ad left in ANA.
        assertTrue(AdLeftAnaPolicy.lookAtAnaFirst("com.xiaomi.mipicks", ana, false))
        assertTrue(AdLeftAnaPolicy.lookAtAnaFirst("com.android.chrome", ana, false))
        assertTrue(AdLeftAnaPolicy.lookAtAnaFirst("android", ana, false))
        // ANA itself in front: the probes decide as before. Anything else (home, a call, another app, locked): hands off.
        assertFalse(AdLeftAnaPolicy.lookAtAnaFirst(ana, ana, false))
        for (pkg in listOf("com.miui.home", "com.android.incallui", "com.android.systemui", "jp.naver.line.android", null))
            assertFalse(pkg.toString(), AdLeftAnaPolicy.lookAtAnaFirst(pkg, ana, false))
        assertFalse(AdLeftAnaPolicy.lookAtAnaFirst("com.xiaomi.mipicks", ana, true))
    }
}
