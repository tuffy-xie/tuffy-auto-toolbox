package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

class StaleSdkWindowTest {
    private val ana = MaxBoostDialogPolicy.PACKAGE
    @Test fun aClosedAdWindowUnderAnasActiveWindowIsStale() {
        assertTrue(StaleSdkWindow.cleared(ana, 41, listOf(7, 12, 30), ana, 30))
    }
    @Test fun aLiveAdWindowIsNeverCleared() {
        assertFalse(StaleSdkWindow.cleared(ana, 41, listOf(7, 41, 30), ana, 30))
        assertFalse(StaleSdkWindow.cleared(ana, 41, listOf(7, 41), ana, 41))
    }
    @Test fun aLockedScreenOrAnotherAppKeepsTheRecord() {
        assertFalse(StaleSdkWindow.cleared(ana, 41, listOf(7), "com.android.systemui", 7))
        assertFalse(StaleSdkWindow.cleared(ana, 41, listOf(7, 30), ana, null))
        assertFalse(StaleSdkWindow.cleared("com.other", 41, listOf(30), ana, 30))
        assertFalse(StaleSdkWindow.cleared(ana, -1, listOf(30), ana, 30))
    }
}
