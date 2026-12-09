package com.anapocket.auto
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
class FixedPlainRollbackTest{
 private val day="2026-12-09"
 private val a=ChallengeCard(Cat.BIKE,"自転車で2km",2000,"自転車で2km")
 @Test fun armedBeforeCrashColdCompatibilityPrimaryDoesNotRejoin(){
   val original=JSONObject().put("open",FixedPlainGuard.key(day,a)).put(FixedPlainGuard.key(day,a),
        JSONObject().put("state","armed_unknown").put("mission",123).put("run","FXx"))
   val cold=JSONObject(original.toString())
   assertTrue(FixedPlainGuard.blockKey(cold,day,a))
   assertFalse(FixedPlainGuard.blockKey(cold,day,a.copy(title="自転車で6km")))
   assertFalse(FixedPlainGuard.blockKey(cold,"2026-12-10",a))
   cold.getJSONObject(FixedPlainGuard.key(day,a)).put("state","native_join_confirmed")
   assertTrue(FixedPlainGuard.blockKey(cold,day,a))
 }
}
