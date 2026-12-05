package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * Codex review of B4 (bd87906), local synthetic reads only: an unknown title whose structure is not its own stays 待核実,
 * a dispatch-free SKIPPED never closes an open card, out-of-scope history holds nothing, an ambiguous 参加中 node is never
 * a proof of absence, and the Max completion recognises the joined card under ANA's own (full-width) title.
 */
class ColumnRecheckRound4Test {
    private val km5=5_000
    private val date="2026-12-06"
    private val today="2026/12/6まで"
    private val tomorrow="2026/12/7まで"
    private val odd="ANAで5km移動して最大200pt"

    /** The first read also holds one joinable card, so the runner processes it and re-scans with the later reads. */
    private fun sweep(reads:List<List<NativeCardText>>):ColumnSweepResult = runBlocking {
        var n=0
        ColumnSweepRunner<ChallengeCard>{it.key}.run(true,mutableSetOf(),
            scan={val first=n==0;val i=minOf(n++,reads.size-1)
                val read=TodayColumnFilter.read(reads[i]+(if(first)listOf(NativeCardText("自転車で2km移動しよう！",today)) else emptyList()),date,Cat.BIKE,km5)
                ColumnScan(CategoryRunSelection.plan(read.cards,km5),TodayColumnFilter.stillUnclear(read.unclear,read.fixed,read.cards.map{it.title}+read.settled),read.settled)},
            mayRetry={false},exempt={false},live={true},process={CardStep.NEXT},recheck={})
    }

    /** B-A: unit/icons read outside a verified own container never drop a candidate; it stays clearable 待核実. */
    @Test fun anUnknownTitleWithoutItsOwnStructureIsKept(){
        // A neighbour's second icon or missing unit used to drop it (modeIcons != 1 / no unit).
        for((unit,icons) in listOf(false to 1,true to 2,false to 0)){
            val read=TodayColumnFilter.read(listOf(NativeCardText(odd,null,unit,icons,structureVerified=false)),date,Cat.WALK,km5)
            assertEquals("unit=$unit icons=$icons",listOf(odd),read.unclear);assertTrue(read.settled.isEmpty())
        }
        // Weekly/compound titles stay out by their title even without structure.
        assertTrue(TodayColumnFilter.read(listOf(NativeCardText("徒歩や自転車で合計2kmのエコ移動をしよう！",null,false,2,structureVerified=false)),date,Cat.WALK,km5).unclear.isEmpty())
        // Unclear in every read of the sweep: never a PASS.
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,sweep(listOf(listOf(NativeCardText(odd,null,false,2,structureVerified=false)))).verdict)
        // A sweep without it (the control): the joinable card is processed and the column passes.
        assertEquals(ColumnSweepPolicy.Verdict.PASS,sweep(listOf(emptyList())).verdict)
    }

    /** A later read of the same title with its own verified structure and today's deadline settles or fixes it. */
    @Test fun aVerifiedTodayReadSettlesOrFixesTheTitle(){
        val cut=NativeCardText(odd,null,false,2,structureVerified=false)
        // Verified and not daily-like (no distance unit): settled, the column may pass.
        assertEquals(ColumnSweepPolicy.Verdict.PASS,sweep(listOf(listOf(cut),listOf(NativeCardText(odd,today,false,1)))).verdict)
        // Verified and daily-like: fixed 待核実.
        val fixed=sweep(listOf(listOf(cut),listOf(NativeCardText(odd,today,true,1))))
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,fixed.verdict);assertEquals(listOf(ColumnSweepPolicy.UNCLEAR_PREFIX+odd),fixed.pendingReview)
        // Tomorrow's verified twin settles nothing; a later scan that simply misses it proves nothing.
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,sweep(listOf(listOf(cut),listOf(NativeCardText(odd,tomorrow,false,1)))).verdict)
        assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,sweep(listOf(listOf(cut),emptyList())).verdict)
        // Within one read: settled only for today's verified reading.
        assertEquals(listOf(odd),TodayColumnFilter.read(listOf(NativeCardText(odd,today,false,1)),date,Cat.WALK,km5).settled)
        assertTrue(TodayColumnFilter.read(listOf(NativeCardText(odd,tomorrow,false,1)),date,Cat.WALK,km5).settled.isEmpty())
    }

    private fun row(key:String,outcome:String,reason:String="")=JSONObject().put("key",key).put("cat",key.substringBefore('|')).put("outcome",outcome).put("reason",reason)

    /** A SKIPPED that dispatched nothing never closes an open card; CLEARED and JOINED do. */
    @Test fun aDispatchFreeSkipNeverClosesAnOpenCard(){
        val a="BIKE|自転車で5km移動しよう！"
        assertEquals(1,PreviousPendingPolicy.open(JSONArray().put(row(a,"UNCERTAIN")).put(row(a,"SKIPPED","selection_changed_no_dispatch"))).size)
        assertEquals(1,PreviousPendingPolicy.open(JSONArray().put(row(a,"LOCAL_FAILURE")).put(row(a,"INSPECTING")).put(row(a,"SKIPPED"))).size)
        assertTrue(PreviousPendingPolicy.open(JSONArray().put(row(a,"SKIPPED"))).isEmpty())
        assertTrue(PreviousPendingPolicy.open(JSONArray().put(row(a,"UNCERTAIN",PreviousPendingPolicy.PROVISIONAL)).put(row(a,PreviousPendingPolicy.CLEARED))).isEmpty())
        assertTrue(PreviousPendingPolicy.open(JSONArray().put(row(a,"UNCERTAIN")).put(row(a,"SKIPPED")).put(row(a,"JOINED"))).isEmpty())
        assertEquals("UNCERTAIN",PreviousPendingPolicy.last(JSONArray().put(row(a,"UNCERTAIN")).put(row(a,"SKIPPED")),a)?.optString("outcome"))
    }

    /** Out-of-scope history (column off, distance over the current limit) stays in the journal but holds nothing. */
    @Test fun outOfScopeHistoryHoldsNothingButIsKept(){
        val far=row("BIKE|自転車で8km移動しよう！","UNCERTAIN").put("meters",8000)
        val near=row("BIKE|自転車で3km移動しよう！","UNCERTAIN").put("meters",3000)
        val unknown=row("WALK|$odd","UNCERTAIN")
        val j=JSONArray().put(far).put(near).put(unknown)
        assertFalse(PreviousPendingPolicy.inScope(far,Cat.BIKE,true,5000))
        assertTrue(PreviousPendingPolicy.inScope(near,Cat.BIKE,true,5000))
        assertFalse(PreviousPendingPolicy.inScope(near,Cat.BIKE,false,5000)) // column switched off
        assertFalse(PreviousPendingPolicy.inScope(near,Cat.WALK,true,5000))
        assertTrue(PreviousPendingPolicy.inScope(unknown,Cat.WALK,true,5000)) // distance of an unknown title: kept in scope
        assertEquals(listOf(near.optString("key")),PreviousPendingPolicy.openInScope(j,listOf(Triple(Cat.BIKE,true,5000))).map{it.optString("key")})
        assertEquals(2,PreviousPendingPolicy.openInScope(j,listOf(Triple(Cat.BIKE,true,10000))).size)
        assertEquals(3,PreviousPendingPolicy.open(j).size) // nothing is dropped from the journal
    }

    /** B-C: a 参加中 node with an unreadable date, or a title several required columns share, proves nothing. */
    @Test fun anAmbiguousParticipatingNodeIsNeverAbsence(){
        val t="自転車で5km移動しよう！";val req=setOf("BIKE|$t")
        assertEquals(req,ParticipatingKeyPolicy.ambiguous(t,null,date,req))
        assertEquals(req,ParticipatingKeyPolicy.ambiguous(t,"本日まで",date,req))
        assertTrue(ParticipatingKeyPolicy.ambiguous(t,today,date,req).isEmpty())
        assertTrue(ParticipatingKeyPolicy.ambiguous(t,tomorrow,date,req).isEmpty()) // another day's card: not this one
        val two=setOf("MOV_ANY|$t","BIKE|$t")
        assertEquals(two,ParticipatingKeyPolicy.ambiguous(t,today,date,two))
        assertTrue(ParticipatingKeyPolicy.ambiguous("自転車で3km移動しよう！",null,date,req).isEmpty())
        // Full-width digits are the same title.
        assertEquals(req,ParticipatingKeyPolicy.ambiguous("自転車で５km移動しよう！",null,date,req))
    }

    /** B4 regression: a card joined as 「３km」 (stored 3km) is still its own detail after the Max dialog. */
    @Test fun theMaxCompletionReadsTheFullWidthTitleAsTheSameCard(){
        val stored=Dist.normalize("【クーポン】自転車で３km移動しよう！").trim()
        val b=MaxBoostBinding(date,"BIKE|$stored","BIKE",stored,3000,"CHx",6,1L,10,"d")
        assertTrue(MaxBoostDialogPolicy.sameTitle(mapOf("text_name" to "【クーポン】自転車で３km移動しよう！"),b))
        assertTrue(MaxBoostDialogPolicy.resumeIdentity(mapOf("text_name" to "【クーポン】自転車で３km移動しよう！","text_date" to "2026/12/6","text_attended" to "参加日：2026/12/6"),b))
        assertFalse(MaxBoostDialogPolicy.sameTitle(mapOf("text_name" to "自転車で3km移動しよう！"),b))
        assertFalse(MaxBoostDialogPolicy.sameTitle(emptyMap(),b))
    }
}
