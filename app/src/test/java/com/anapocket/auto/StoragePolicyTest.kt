package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

/** #28: what the phone removes by itself, and what it never does. */
class StoragePolicyTest {
    private val day = StoragePolicy.DAY_MS
    private val now = 100 * day

    @Test fun evidenceOlderThanFourteenDaysOnly() {
        assertFalse(StoragePolicy.expired(now - 14 * day, now))
        assertTrue(StoragePolicy.expired(now - 14 * day - 1, now))
        assertFalse(StoragePolicy.expired(now - 3600_000L, now))
        assertFalse(StoragePolicy.expired(0L, now))          // an unreadable time is never taken as old
    }

    private fun e(i: Int, valid: Boolean = true, age: Long = (i + 2) * 3600_000L) = StoragePolicy.Export("z$i", now - age, valid)

    @Test fun thirtyNewestReadableExportsAreKept() {
        val all = (0 until 40).map { e(it) }
        val removed = StoragePolicy.exportsToRemove(all.shuffled(), now)
        assertEquals((30 until 40).map { "z$it" }.toSet(), removed.toSet())
    }

    @Test fun anUnreadableExportNeverCountsAndANewerOneIsLeftAlone() {
        // z3 and z10 cannot be read: they do not count, so the line moves two further down.
        val all = (0 until 40).map { e(it, valid = it != 3 && it != 10) }
        val removed = StoragePolicy.exportsToRemove(all, now).toSet()
        assertFalse("z3" in removed); assertFalse("z10" in removed)
        assertEquals((32 until 40).map { "z$it" }.toSet(), removed)
    }

    @Test fun aFreshExportIsNeitherCountedNorRemoved() {
        val fresh = StoragePolicy.Export("new", now - 60_000L, false)
        val all = listOf(fresh) + (0 until 31).map { e(it) }
        val removed = StoragePolicy.exportsToRemove(all, now)
        assertEquals(listOf("z30"), removed)
        assertTrue(StoragePolicy.exportsToRemove(listOf(fresh), now).isEmpty())
    }

    @Test fun fewerThanThirtyRemovesNothing() {
        assertTrue(StoragePolicy.exportsToRemove((0 until 30).map { e(it) }, now).isEmpty())
        assertTrue(StoragePolicy.exportsToRemove(emptyList(), now).isEmpty())
    }

    @Test fun oncePerDayAndNeverWhileThePhoneIsHeld() {
        assertTrue(StoragePolicy.due(null, "2026-12-20", false))
        assertTrue(StoragePolicy.due("2026-12-19", "2026-12-20", false))
        assertFalse(StoragePolicy.due("2026-12-20", "2026-12-20", false))
        assertFalse(StoragePolicy.due(null, "2026-12-20", true))
    }
}
