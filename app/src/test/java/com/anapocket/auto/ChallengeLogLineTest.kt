package com.anapocket.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChallengeLogLineTest {
    @Test fun rowKeepsWhatMonitoringReadsEvenWithALongTitle() {
        val row = """{"key":"CAR|${"車".repeat(300)}","date":"2026-12-19","cat":"CAR","title":"${"車".repeat(300)}","joined":true,"boost":4,"state":"AD_OPENING","ads":[{"runId":"CH1"},{"runId":"CH2"}]}"""
        val line = ChallengeLogLine.of(row)
        assertTrue(line.contains("boost=4"))
        assertTrue(line.contains("state=AD_OPENING"))
        assertTrue(line.contains("joined=true"))
        assertTrue(line.endsWith("ads=2"))
        assertFalse(line.contains("title="))
    }

    @Test fun otherTextKeepsItsHead() {
        assertEquals("x".repeat(LOG_DESCRIPTION_CHARS), ChallengeLogLine.of("x".repeat(1000)))
        assertEquals("{not json", ChallengeLogLine.of("{not json"))
        assertEquals("", ChallengeLogLine.of(""))
    }
}
