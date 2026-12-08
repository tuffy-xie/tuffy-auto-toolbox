package com.anapocket.auto

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LoginHistoryPolicyTest {
    private val date = "2026-12-08"

    @Test fun exactDatedLoginCreditDoesNotAcceptDailyAdsOrOtherDays() {
        assertEquals(20, LoginHistoryPolicy.credit(date,"2026/12/8","ログインボーナス","20pt"))
        assertNull(LoginHistoryPolicy.credit(date,"2026/12/7","ログインボーナス","20pt"))
        assertNull(LoginHistoryPolicy.credit(date,"2026/12/8","広告視聴","20pt"))
        assertNull(LoginHistoryPolicy.credit(date,"2026/12/8","ログインボーナス","0pt"))
    }

    @Test fun onlyOriginalDispatchedUnconfirmedLoginIsEligible() {
        val row = JSONObject().put("date", date).put("state","UNCONFIRMED").put("runId","original")
            .put("startedAt",10L).put("dispatchPhase","DISPATCHED").put("adDepartureObserved",true)
        assertTrue(LoginHistoryPolicy.eligible(row,date))
        assertFalse(LoginHistoryPolicy.eligible(row,"2026-12-09"))
        assertFalse(LoginHistoryPolicy.eligible(row.put("dispatchPhase","RESERVED"),date))
    }
}
