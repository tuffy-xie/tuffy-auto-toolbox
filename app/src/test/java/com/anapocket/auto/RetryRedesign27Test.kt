package com.anapocket.auto

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** #27 ① and ② (user 12/19). */
class RetryRedesign27Test {
    private val day="2026-12-20"
    private fun ad(index:Int,started:Long,vararg extra:Pair<String,Any>)=JSONObject().put("index",index).put("startedAt",started)
        .put("state","UNCONFIRMED").put("reason","ad_timeout_95s").apply{extra.forEach{(k,v)->put(k,v)}}
    private fun row(key:String,state:String,boost:Int,vararg ads:JSONObject)=JSONObject().put("date",day).put("key",key)
        .put("cat","CAR").put("state",state).put("boost",boost).put("joined",true).put("ads",JSONArray().apply{ads.forEach{put(it)}})

    @Test fun onlyAnOpenBoostAttemptHoldsTheDay() {
        val open=row("CAR|a","JOINED",3,ad(1,1,"initialJoin" to true,"confirmed" to true),ad(4,4))
        val rows=listOf(open,
            row("CAR|confirmed","JOINED",4,ad(1,1,"initialJoin" to true,"confirmed" to true),ad(2,2,"confirmed" to true)),
            row("CAR|nogain","JOINED",1,ad(1,1,"confirmed" to true,"initialJoin" to true),ad(2,2,"state" to "FAILED","officialNoGain" to true)),
            row("CAR|aside","AD_BUDGET_REACHED",2,ad(1,1,"confirmed" to true,"initialJoin" to true),ad(3,3,"resumeAbandoned" to true)),
            row("CAR|firstjoin","UNCONFIRMED",0,ad(1,1,"initialJoin" to true)),
            row("CAR|notjoined","UNCONFIRMED",0,ad(1,1,"officialNotJoined" to true)),
            row("CAR|handover","JOINED",2,ad(3,3)).put("reserveRunDay","2026-12-19").put("reserveSource",ReserveDay.SOURCE))
        assertEquals(setOf("CAR|a#4@4"),HeldTravelAdPolicy.holders(rows,day))
    }

    @Test fun twoUnfinishedRunsInARowThenTheThirdSetsItAside() {
        // 12/05 shape: the same open attempt met by the alarm run and each retry.
        val now=setOf("CAR|a#4@4")
        var counts=emptyMap<String,Int>()
        assertTrue(HeldTravelAdPolicy.counts("BLOCKED",travelRan=true))
        counts=HeldTravelAdPolicy.counted(counts,now)
        assertTrue("one run is not enough",HeldTravelAdPolicy.due(counts,now).isEmpty())
        counts=HeldTravelAdPolicy.counted(counts,now)
        assertEquals(now,HeldTravelAdPolicy.due(counts,now))
    }

    @Test fun aRunThatNeverReachedTravelOrFinishedDoesNotCount() {
        assertFalse(HeldTravelAdPolicy.counts("BLOCKED",travelRan=false))
        assertFalse(HeldTravelAdPolicy.counts("STOPPED",travelRan=true))
        assertFalse(HeldTravelAdPolicy.counts("PARTIALLY_COMPLETED",travelRan=true))
        assertFalse(HeldTravelAdPolicy.counts("DONE",travelRan=true))
    }

    @Test fun aSettledAttemptDropsOutAndANewOneStartsFromOne() {
        val first=HeldTravelAdPolicy.counted(emptyMap(),setOf("CAR|a#4@4"))
        val next=HeldTravelAdPolicy.counted(first,setOf("CAR|a#5@5"))
        assertEquals(mapOf("CAR|a#5@5" to 1),next)
        assertTrue(HeldTravelAdPolicy.due(next,setOf("CAR|a#5@5")).isEmpty())
    }

    @Test fun setAsideIsResultUnknownNeverASuccess() {
        val r=row("CAR|a","JOINED",3,ad(1,1,"initialJoin" to true,"confirmed" to true),ad(4,4))
        assertTrue(ChallengeStore.navigationBlockingAd(r))
        assertTrue(HeldTravelAdPolicy.markAside(r,setOf("CAR|a#4@4"),"RTx",1000L))
        val a=r.getJSONArray("ads").getJSONObject(1)
        assertTrue(a.getBoolean("resumeAbandoned"))
        assertEquals(HeldTravelAdPolicy.REASON,a.getString("resumeAbandonReason"))
        assertEquals("ad_timeout_95s",a.getString("previousFailure"))
        assertFalse("never a receipt",a.optBoolean("confirmed"))
        assertEquals("no Boost counted",3,r.getInt("boost"))
        assertEquals("AD_BUDGET_REACHED",r.getString("state"))
        // The other tasks go on: the attempt no longer holds navigation, the startup review or the kept scene.
        assertFalse(ChallengeStore.unconfirmedAd(r))
        assertFalse(ChallengeStore.navigationBlockingAd(r))
        assertFalse(TravelSelection.unresolvedTravelAd(a))
        // Still open on the day: not maxed, so travel is not complete.
        assertTrue(r.getString("state") !in setOf("BOOST_MAX_CONFIRMED","BOOST_MAX_OBSERVED"))
        assertTrue("marked once",HeldTravelAdPolicy.holders(listOf(r),day).isEmpty())
        assertFalse(HeldTravelAdPolicy.markAside(r,setOf("CAR|a#4@4"),"RTy",2000L))
    }

    @Test fun onlyTheDueAttemptIsMarked() {
        val r=row("CAR|a","JOINED",3,ad(1,1,"initialJoin" to true,"confirmed" to true),ad(4,4))
        assertFalse("a newer attempt of the same card is not the one that held",HeldTravelAdPolicy.markAside(r,setOf("CAR|a#4@9"),"RTx",1000L))
        assertFalse(r.getJSONArray("ads").getJSONObject(1).has("resumeAbandoned"))
        assertEquals("JOINED",r.getString("state"))
        val first=row("CAR|b","UNCONFIRMED",0,ad(1,1,"initialJoin" to true))
        assertFalse("first joins keep their own isolation rules",HeldTravelAdPolicy.markAside(first,setOf("CAR|b#1@1"),"RTx",1000L))
    }

    @Test fun anIsolatedOrHeldAsideRowIsNotCounted() {
        val r=row("CAR|a","JOINED",3,ad(1,1,"initialJoin" to true,"confirmed" to true),ad(4,4))
        assertTrue(HeldTravelAdPolicy.holders(listOf(r),day){it.optString("key")=="CAR|a"}.isEmpty())
    }

    @Test fun aTravelStopTriesTheIsolationOnlyWhenItWouldOtherwiseHoldTheOthers() {
        assertTrue(HeldTravelAdPolicy.tryIsolation(maxBoost=false,challengesOnly=false,openAttempt=true,othersAllowed=false))
        assertFalse("others go on anyway",HeldTravelAdPolicy.tryIsolation(false,false,true,othersAllowed=true))
        assertFalse("nothing open to isolate",HeldTravelAdPolicy.tryIsolation(false,false,openAttempt=false,othersAllowed=false))
        assertFalse("a Max dialog keeps the run",HeldTravelAdPolicy.tryIsolation(maxBoost=true,false,true,false))
        assertFalse("travel-only run",HeldTravelAdPolicy.tryIsolation(false,challengesOnly=true,true,false))
    }

    @Test fun onlyAStuckSceneIsRestarted() {
        val ana=StartupPolicy.ANA
        // 12/19 12:40: the reservation ad on Xiaomi's store page, or its chooser.
        assertEquals("ad_outside_ana",RetryCleanStartPolicy.stuck("com.xiaomi.mipicks",ana,adSurface=false,nativePage=false))
        assertEquals("ad_outside_ana",RetryCleanStartPolicy.stuck("com.android.chrome",ana,false,false))
        assertEquals("ad_outside_ana",RetryCleanStartPolicy.stuck("android",ana,false,false))
        assertEquals("ad_left_in_ana",RetryCleanStartPolicy.stuck(ana,ana,adSurface=true,nativePage=false))
        // ANA's own pages (its 再開 prompt, a Boost dialog, home) continue normally; a stale ad reading over them too.
        assertNull(RetryCleanStartPolicy.stuck(ana,ana,adSurface=false,nativePage=true))
        assertNull(RetryCleanStartPolicy.stuck(ana,ana,adSurface=false,nativePage=false))
        assertNull(RetryCleanStartPolicy.stuck(ana,ana,adSurface=true,nativePage=true))
        // The launcher, Tuffy or another app: the startup opens ANA as usual.
        assertNull(RetryCleanStartPolicy.stuck("com.miui.home",ana,false,false))
        assertNull(RetryCleanStartPolicy.stuck("com.anapocket.auto",ana,false,false))
        assertNull(RetryCleanStartPolicy.stuck(null,ana,false,false))
    }

    @Test fun onlyAnAutomaticRetryStartsFromAClosedAna() {
        assertNull(RetryCleanStartPolicy.skip("auto_retry",limitedHold=false,safety=false))
        assertEquals("not_an_automatic_retry",RetryCleanStartPolicy.skip("alarm",false,false))
        assertEquals("not_an_automatic_retry",RetryCleanStartPolicy.skip("manual",false,false))
        assertEquals("not_an_automatic_retry",RetryCleanStartPolicy.skip("low_memory_reconnect",false,false))
        assertEquals("limited_video_hold",RetryCleanStartPolicy.skip("auto_retry",limitedHold=true,safety=false))
        assertEquals("account_safety",RetryCleanStartPolicy.skip("auto_retry",limitedHold=true,safety=true))
    }
}
