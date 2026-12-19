package com.anapocket.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.time.Instant

class DailyAdTaskTest {

    private fun attempt(
        index: Int,
        state: AdState = AdState.REWARD_CONFIRMED,
        completed: Boolean = true,
        reward: Boolean = true
    ) = AdAttempt(
        runId = "R1",
        date = "2026-10-27",
        index = index,
        startedAt = 1_000L + index,
        state = state,
        completed = completed,
        rewardConfirmed = reward,
        finishedAt = 2_000L + index
    )

    @Test
    fun tokyoDateRollsAtJstMidnightNotUtc() {
        assertEquals("2026-10-26", TokyoDate.of(Instant.parse("2026-10-26T14:59:59Z").toEpochMilli()))
        assertEquals("2026-10-27", TokyoDate.of(Instant.parse("2026-10-26T15:00:00Z").toEpochMilli()))
    }

    @Test
    fun limitIsFixedAt25Starts() {
        val attempts = (1..25).map { attempt(it) }
        assertFalse(AdDayLogic.canStart(attempts))
        assertEquals(0, AdDayLogic.counters("2026-10-27", attempts).remaining)
    }

    @Test
    fun countersKeepStartedCompletedRewardFailedAndUnconfirmedSeparate() {
        val list = listOf(
            attempt(1),
            attempt(2, AdState.UNCONFIRMED, completed = true, reward = false),
            attempt(3, AdState.FAILED, completed = false, reward = false),
            attempt(4, AdState.REWARD_CONFIRMED, completed = true, reward = true)
        )
        val c = AdDayLogic.counters("2026-10-27", list)
        assertEquals(4, c.started)
        assertEquals(3, c.completed)
        assertEquals(2, c.rewardConfirmed)
        assertEquals(1, c.failed)
        assertEquals(1, c.unconfirmed)
        assertEquals(21, c.remaining)
    }

    @Test
    fun interruptedAttemptBecomesUnconfirmedAndIsNotCompleted() {
        val inflight = AdAttempt(
            runId = "R1", date = "2026-10-27", index = 1,
            startedAt = 1000L, state = AdState.AD_PLAYING
        )
        val out = AdDayLogic.reconcileInterrupted(listOf(inflight), now = 5000L)
        assertEquals(AdState.UNCONFIRMED, out[0].state)
        assertEquals("process_interrupted", out[0].failureReason)
        assertFalse(out[0].completed)
        assertEquals(0, AdDayLogic.counters("2026-10-27", out).completed)
    }

    @Test
    fun finishingSameAttemptTwiceDoesNotDoubleCount() {
        val base = listOf(AdAttempt("R1", "2026-10-27", 1, 1000L, AdState.AD_PLAYING))
        val once = AdDayLogic.finish(
            base, "R1", 1, AdState.REWARD_CONFIRMED, true, true,
            "", 1, 2, "e1", now = 5000L
        )
        val twice = AdDayLogic.finish(
            once, "R1", 1, AdState.REWARD_CONFIRMED, true, true,
            "", 1, 2, "e2", now = 6000L
        )
        assertEquals(1, AdDayLogic.counters("2026-10-27", twice).completed)
        assertEquals(1, AdDayLogic.counters("2026-10-27", twice).rewardConfirmed)
        assertEquals("e1", twice[0].evidence)
    }

    @Test fun unknownStillBlocksAutomaticStart() {
        val old = listOf(attempt(1, AdState.UNCONFIRMED, false, false))
        assertFalse(AdDayLogic.canStart(old))
        assertEquals(0, AdDayLogic.counters("2026-10-27", old).completed)
    }
    @Test fun finishingNewAttemptPreservesUnknownAndDoesNotReopenAutomaticRun() {
        val unknown = attempt(1, AdState.UNCONFIRMED, false, false)
        val fresh = attempt(2, AdState.AD_OPENING, false, false).copy(runId = "NEW", finishedAt = 0)
        val out = AdDayLogic.finish(listOf(unknown, fresh), "NEW", 2, AdState.REWARD_CONFIRMED, true, true, "", 2, 3, "real", now = 6000)
        assertEquals(unknown, out[0])
        assertEquals(2, AdDayLogic.counters("2026-10-27", out).started)
        assertEquals(1, AdDayLogic.counters("2026-10-27", out).unconfirmed)
        assertEquals(1, AdDayLogic.counters("2026-10-27", out).rewardConfirmed)
        assertFalse(AdDayLogic.canStart(out))
    }
}
