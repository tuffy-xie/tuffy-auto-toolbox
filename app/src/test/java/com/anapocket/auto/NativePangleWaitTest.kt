package com.anapocket.auto
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** 12/18: one stall rule for every ad (REQUIREMENTS): watched from 65 s, 30 s unchanged -> one Back at ~95 s -> still there -> restart. */
class NativePangleWaitTest {
    private class Port(val moving: Boolean?, val closeAt: Long = Long.MAX_VALUE, val backReturns: Boolean = false,
                       val stopAt: Long = Long.MAX_VALUE) : AdInteractionPort {
        var time = 0L; var closes = 0; var backAt = -1L; var probes = 0
        override fun now() = time
        override fun stopped() = time >= stopAt
        override suspend fun pause(ms: Long) { time += ms }
        override suspend fun state(state: AdState) {}
        override suspend fun stallProgressKey(): String? = when (moving) { null -> null; true -> "k${probes++}"; false -> "still" }
        override suspend fun stallBack(animated: Boolean): Boolean { backAt = time; return true }
        override suspend fun frame() = when {
            closes > 0 || backReturns && backAt >= 0 -> AdFrame(true, true, 1, receipt = true)
            else -> AdFrame(true, false, closeAvailable = time >= closeAt, adSurface = true)
        }
        override suspend fun close(): Boolean { closes++; return true }
        override suspend fun dismissReceipt() {}
    }
    @Test fun aPlayingAdIsWatchedToItsOwnClose() = runBlocking {
        val p = Port(moving = true, closeAt = 110_000); val r = AdInteraction(p).awaitReceipt(0)
        assertTrue(r.reward); assertEquals(1, p.closes); assertEquals(-1L, p.backAt); assertTrue(p.time >= 110_000)
    }
    @Test fun aStillAdGetsOneBackAtNinetyFiveSecondsThenTheRestart() = runBlocking {
        val p = Port(moving = false); val r = AdInteraction(p).awaitReceipt(0)
        assertTrue(p.backAt in 95_000..97_000)
        assertEquals("ad_timeout_95s", r.reason); assertFalse(r.reward); assertTrue(p.time in 105_000..110_000)
    }
    @Test fun theBackThatWorksEndsInTheReceipt() = runBlocking {
        val p = Port(moving = false, backReturns = true); val r = AdInteraction(p).awaitReceipt(0)
        assertTrue(r.reward); assertTrue(p.backAt in 95_000..97_000)
    }
    @Test fun withoutAnyProbeTheAttemptEndsAtNinetyFiveSeconds() = runBlocking {
        val p = Port(moving = null); val r = AdInteraction(p).awaitReceipt(0)
        assertEquals("ad_timeout_95s", r.reason); assertEquals(-1L, p.backAt); assertTrue(p.time in 95_000..97_000)
    }
    @Test fun stoppingCreatesNoReceipt() = runBlocking {
        val p = Port(moving = true, stopAt = 50_000); val r = AdInteraction(p).awaitReceipt(0)
        assertEquals("user_stopped", r.reason); assertFalse(r.reward); assertEquals(0, p.closes)
    }
}
