package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

/** 12/19: one log line when ANA updated itself, nothing otherwise. */
class AnaVersionPolicyTest {
    @Test fun loggedOnlyWhenTheInstalledAnaChanged() {
        assertEquals("version 2.3.9/239 was=unknown", AnaVersionPolicy.line(null, "2.3.9/239"))
        assertNull(AnaVersionPolicy.line("2.3.9/239", "2.3.9/239"))
        assertEquals("version 2.4.0/240 was=2.3.9/239", AnaVersionPolicy.line("2.3.9/239", "2.4.0/240"))
    }
}
