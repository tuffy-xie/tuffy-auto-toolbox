
package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class StandaloneAdsJournalTest {
    private val day="2026-12-11"
    private val run="AD00000000-0000-4000-8000-000000000011"

    private class Fixture(val day:String,val run:String) {
        var wall=1000L
        var date=day
        var live=true
        var allowWrite=true
        var beforeCommit:()->Unit={}
        var writes=0
        var legacyReads=0
        var raw:String?=null
        var legacy=emptyList<AdAttempt>()
        var local=emptyList<AdAttempt>()
        val journal=StandaloneAdsJournal(day,run,{live},{date},{wall++},{raw},
            {legacyReads++;legacy},{local},{old,next,guard->
                beforeCommit()
                if(!allowWrite||raw!=old||!guard())false else {writes++;raw=next;true}
            },{null},{before,rows->OfficialAdQuota.canReserve(before,null,date==day,false,rows)})
    }

    @Test fun legacyOnlyDataAndWrongFocusCannotImportOrWrite(){
        val f=Fixture(day,run)
        val previous=AdAttempt("ADlegacy",day,1,1,state=AdState.AD_PLAYING,finishedAt=0)
        f.legacy=listOf(previous)
        val before=f.legacy.single().toJson().toString()
        assertNull(f.journal.snapshot())
        assertNull(f.journal.reserve(0){true})
        assertEquals(0,f.writes)
        assertEquals(before,f.legacy.single().toJson().toString())
        assertNull(f.raw)
        f.legacy=emptyList()
        f.local=listOf(previous)
        assertNull(f.journal.reserve(0){true})
        f.local=emptyList();f.live=false
        assertNull(f.journal.reserve(0){true})
        f.live=true
        assertNull(f.journal.reserve(0){false})
        assertNull(f.journal.reserve(25){true})
        f.date="2026-12-12"
        assertNull(f.journal.reserve(0){true})
        assertEquals(0,f.writes)
    }

    @Test fun onlyOwnedTailChangesAndHistoricalRawBytesStayExact(){
        val f=Fixture(day,run)
        val historic=AdAttempt("ADold",day,1,1,state=AdState.REWARD_CONFIRMED,completed=true,rewardConfirmed=true,finishedAt=2)
        val old=historic.toJson().put("extraUnknownField","escaped , { [ ] } old").toString()
        val prefix="[  "+old+"  "
        f.raw=prefix+"]"
        val a=checkNotNull(f.journal.reserve(1){true})
        assertTrue(f.raw!!.startsWith(prefix))
        assertEquals(2,a.index)
        assertFalse(f.journal.fence(a.copy(runId="other"),"ARMED"))
        assertTrue(f.journal.fence(a,"ARMED"))
        assertFalse(f.journal.fence(a,"ARMED"))
        assertTrue(f.journal.fence(a,"DISPATCHED"))
        assertTrue(f.journal.transition(a,AdState.AD_PLAYING,true))
        assertTrue(f.journal.finish(a,AdState.UNCONFIRMED,1,-1,"unknown","same-own-row"))
        assertTrue(f.raw!!.startsWith(prefix))
        assertEquals(old,JSONArray(f.raw!!).getJSONObject(0).toString())
        assertNull(f.journal.reserve(1){true}) // terminal unknown is not a positive original credit
        assertEquals(0,f.legacyReads) // canonical authority never imports the fallback
    }


    @Test fun actualFullNativeRouteNeedsRealOwnedCounterAndNeverHasAWatchPort()=runBlocking {
        var writes=0
        var reads=0
        var owner=true
        var official:Int?=25
        val full=StandaloneAdsOnly.nativeDailyShape(25,limitCopy=true)!!
        val cap:(Int)->Boolean={v->assertEquals(25,v);writes++;true}
        suspend fun read(shape:String=full)=StandaloneAdsOnly.observeFullWithoutWatch(shape,{owner},
            {reads++;official},{official},cap)
        assertNull(StandaloneAdsOnly.nativeDailyShape(null,limitCopy=true))
        assertNull(StandaloneAdsOnly.nativeDailyShape(9,limitCopy=true))
        assertFalse(read("NATIVE_DAILY"))
        assertEquals(0,reads)
        owner=false
        assertFalse(read())
        assertEquals(0,writes)
        owner=true;official=null
        assertFalse(read())
        assertEquals(0,writes)
        official=25
        assertTrue(read())
        assertEquals(1,writes)
        assertFalse(StandaloneAdsOnly.observeFullWithoutWatch(full,{owner},{25},{owner=false;25},cap))
        assertEquals(1,writes) // same window lost after the last apparent 25: publication is never entered
        owner=true
        assertFalse(StandaloneAdsOnly.observeFullWithoutWatch(full,{owner},{25},{25},{false}))
        assertEquals(1,writes) // publication boundary can refuse independently after earlier witness checks
    }

    @Test fun exactOwnPlusOneNeverClaimsARewardAndLateFocusInvalidatesFinalCas(){
        val f=Fixture(day,run)
        f.wall=java.time.LocalDate.parse(day).atTime(1,10).atZone(java.time.ZoneId.of("Asia/Tokyo")).toInstant().toEpochMilli()
        val a=checkNotNull(f.journal.reserve(0){true})
        assertTrue(f.journal.fence(a,"ARMED"))
        assertTrue(f.journal.fence(a,"DISPATCHED"))
        assertTrue(f.journal.transition(a,AdState.AD_PLAYING,true))
        var focused=true
        val before=f.raw
        f.beforeCommit={focused=false}
        assertFalse(f.journal.recordUnattributedAdvance(a,1){focused})
        assertEquals(before,f.raw)
        f.beforeCommit={}
        focused=true
        assertTrue(f.journal.recordUnattributedAdvance(a,1){focused})
        val terminal=checkNotNull(f.journal.snapshot()).rows.last()
        assertEquals(1,terminal.officialAfter)
        assertEquals(AdState.UNCONFIRMED,terminal.state)
        assertFalse(terminal.rewardConfirmed)
        assertNull(f.journal.reserve(25){focused})
    }

    @Test fun freshUnfinishedSameDayRowAndForeignEpochAfterOwnClaimRefuse(){
        val f=Fixture(day,run)
        val a=checkNotNull(f.journal.reserve(0){true})
        val raw=f.raw
        assertNull(f.journal.reserve(0){true})
        f.live=false
        assertFalse(f.journal.fence(a,"ARMED"))
        assertEquals(raw,f.raw)
        val leases=UiOwnership()
        val seen=StandaloneAdsOnly.Focused("ANA", "session", 12L)
        var epoch=12L
        val claimed=StandaloneAdsOnly.claim(day,seen,{leases.owner()==it},
            {seen.copy(foreignEpoch=epoch)},
            {leases.reserveIdleDailyAds(run).also{epoch++}},
            {leases.release(it)})
        assertNull(claimed)
        assertNull(leases.owner())
    }
}
