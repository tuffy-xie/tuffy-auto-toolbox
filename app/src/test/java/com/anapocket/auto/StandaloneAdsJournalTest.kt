
package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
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



    @Test fun actualFullNativeRouteNeedsSameDayFreshProofAndNeverHasAWatchPort()=runBlocking {
        var writes=0
        var reads=0
        var trips=0
        var owner=true
        var official:Int?=25
        var refreshed:Int?=null
        val full=StandaloneAdsOnly.nativeDailyShape(25,limitCopy=true)!!
        fun saved(d:String,source:String)=JSONObject().put("date",d).put("watched",25).put("runId",run)
            .put("checkedAt",java.time.LocalDate.parse(d).atStartOfDay(java.time.ZoneId.of("Asia/Tokyo")).toInstant().toEpochMilli())
            .put("source",source)
        val source="fresh_native_reopened_entry_stable_4samples_3seconds"
        var prior=saved("2026-12-10",source)
        val cap:(Int)->Boolean={v->assertEquals(25,v);writes++;true}
        suspend fun read(shape:String=full)=StandaloneAdsOnly.observeFullWithoutWatch(shape,{owner},
            {StandaloneAdsOnly.sameDayFreshCap(day,prior)},{reads++;official},{trips++;refreshed},{official},cap)
        assertNull(StandaloneAdsOnly.nativeDailyShape(null,limitCopy=true))
        assertNull(StandaloneAdsOnly.nativeDailyShape(9,limitCopy=true))
        assertFalse(StandaloneAdsOnly.sameDayFreshCap(day,saved(day,"stable_native_daily_quota_cap")))
        assertFalse(read("NATIVE_DAILY"))
        assertEquals(0,reads+trips)
        owner=false
        assertFalse(read())
        assertEquals(0,writes)
        owner=true
        assertFalse(read()) // retained previous-day 25 wasn't refreshed, even if both visible trees would repeat it
        assertEquals(1,trips)
        assertEquals(0,writes)
        refreshed=24
        assertFalse(read())
        assertEquals(0,writes)
        refreshed=25
        assertTrue(read()) // approved native alternate-tab return, no Watch port
        assertEquals(1,writes)
        assertEquals(3,trips)
        prior=saved(day,source)
        assertTrue(read())
        assertEquals(1,reads)
        assertEquals(3,trips) // previously trusted same-day 25 needs no fresh tab action
        assertEquals(2,writes)
        assertFalse(StandaloneAdsOnly.observeFullWithoutWatch(full,{owner},{true},{25},{error("no tab")},{owner=false;25},cap))
        assertEquals(2,writes) // same window lost after the last apparent 25: never enter publication
        owner=true
        assertFalse(StandaloneAdsOnly.observeFullWithoutWatch(full,{owner},{true},{25},{error("no tab")},{25},{false}))
        assertEquals(2,writes) // pretend write got the lock only after foreign focus; final publication can refuse
    }

    @Test fun strictCapLosingFocusAfterKeySelectionNeverCommitsButPostCommitLossDoesNotUndoProof(){
        var live=true
        var selected=0
        var commits=0
        var reads=0
        var raw:String?="earlier unchanged"
        val verified="today trusted 25"
        val rejected=StandaloneAdsOnly.commitProvenCap(
            {live},
            {selected++;live=false;{commits++;raw=verified;true}},
            {reads++;raw==verified}
        )
        assertFalse(rejected)
        assertEquals(1,selected)
        assertEquals(0,commits)
        assertEquals(0,reads)
        assertEquals("earlier unchanged",raw)

        live=true
        val written=StandaloneAdsOnly.commitProvenCap(
            {live},
            {selected++;{commits++;raw=verified;live=false;true}},
            {reads++;raw==verified}
        )
        assertTrue(written)
        assertEquals(2,selected)
        assertEquals(1,commits)
        assertEquals(1,reads)
        assertEquals(verified,raw)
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
