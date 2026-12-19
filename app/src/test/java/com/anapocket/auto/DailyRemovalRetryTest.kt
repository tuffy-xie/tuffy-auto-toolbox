package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

/** 11/23 03:00: the Recents wait of the ANA task removal. (The old per-attempt daily retry it went with was removed, #8.) */
class DailyRemovalRetryTest {
    @Test fun recentsWaitMatchesTheTravelRecovery() {
        // 24 x 300 ms, as ChallengeBoost's recentsNodes() that removed the task at 01:12 the same night.
        assertEquals(24,ManagedCleanupPolicy.RECENTS_POLLS)
        assertTrue(ManagedCleanupPolicy.REMOVAL_CHECKS*450>=2000)
    }
}
