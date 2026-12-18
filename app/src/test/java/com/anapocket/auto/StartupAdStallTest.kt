package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** 12/18: the startup/login ad follows the agreed stall rule (65 s, 30 s still, one Back at ~95 s, then the restart). */
class StartupAdStallTest {
    private class P(val moving: Boolean = false, val receiptAt: Long = Long.MAX_VALUE, val backWorksAt: Long = Long.MAX_VALUE,
                    val close: Boolean = false) : StartupAdPort {
        var time = 0L; var backs = 0; var backAt = -1L; var closes = 0
        override fun now() = time
        override fun stopped() = false
        override fun sameDate() = true
        override suspend fun frame(): StartupAdFrame = when {
            time >= receiptAt -> StartupAdFrame(receipt = true)
            backAt >= 0 && time >= backWorksAt -> StartupAdFrame(receipt = true)
            else -> StartupAdFrame(ad = true, close = close)
        }
        override suspend fun close() { closes++ }
        override suspend fun observedAd() {}
        override suspend fun pause(ms: Long) { time += ms }
        override suspend fun stallKey() = if (moving) "tree:${time / 8_000}" else "tree:static"
        override suspend fun stallBack(): Boolean { backs++; backAt = time; return true }
    }

    @Test fun aStillLoginAdGetsOneBackAtAboutNinetyFiveSecondsThenEnds() = runBlocking {
        val p = P(); val r = StartupAdSequence(p).run(true)
        assertEquals("UNCONFIRMED", r.state); assertEquals(StartupAdSequence.STALLED, r.reason)
        assertEquals(1, p.backs); assertTrue(p.backAt in 95_000L..97_000L); assertTrue(p.time in 105_000L..108_000L)
    }
    @Test fun aBackThatWorksStillNeedsTheOfficialReceipt() = runBlocking {
        val p = P(backWorksAt = 97_000); val r = StartupAdSequence(p).run(true)
        assertEquals("REWARD_CONFIRMED", r.state); assertEquals(1, p.backs)
    }
    @Test fun aMovingAdIsNeverSentBackAndKeepsThe300sCap() = runBlocking {
        val p = P(moving = true); val r = StartupAdSequence(p).run(true)
        assertEquals("startup_ad_timeout_300s", r.reason); assertEquals(0, p.backs)
    }
    @Test fun aLongAdThatFinishesIsUntouched() = runBlocking {
        val p = P(moving = true, receiptAt = 140_000); val r = StartupAdSequence(p).run(true)
        assertEquals("REWARD_CONFIRMED", r.state); assertEquals(0, p.backs)
    }
    @Test fun aCloseThatDoesNothingFallsBackToTheStallRule() = runBlocking {
        val p = P(close = true); val r = StartupAdSequence(p).run(true)
        assertEquals(StartupAdSequence.STALLED, r.reason); assertEquals(3, p.closes); assertEquals(1, p.backs)
    }
    @Test fun noProbeMeansTheOld300sBehaviour() = runBlocking {
        val p = object : StartupAdPort {
            var time = 0L
            override fun now() = time
            override fun stopped() = false
            override fun sameDate() = true
            override suspend fun frame() = StartupAdFrame(ad = true)
            override suspend fun close() {}
            override suspend fun observedAd() {}
            override suspend fun pause(ms: Long) { time += ms }
        }
        assertEquals("startup_ad_timeout_300s", StartupAdSequence(p).run(true).reason)
    }
    @Test fun theStalledStartupAttemptMayRestartAfterNinetyFiveSeconds() {
        val d = "2026-12-18"; val s = 1_000_000L
        assertTrue(StalledAdRestartPolicy.eligible(d, d, "STARTUP", "UNCONFIRMED", StartupAdSequence.STALLED, s, s + 106_000, false, false, 0, true, true))
        assertFalse(StalledAdRestartPolicy.eligible(d, d, "STARTUP", "UNCONFIRMED", StartupAdSequence.STALLED, s, s + 90_000, false, false, 0, true, true))
        // The 300 s reason keeps its 300 s minimum.
        assertFalse(StalledAdRestartPolicy.eligible(d, d, "STARTUP", "UNCONFIRMED", "startup_ad_timeout_300s", s, s + 106_000, false, false, 0, true, true))
    }
}
