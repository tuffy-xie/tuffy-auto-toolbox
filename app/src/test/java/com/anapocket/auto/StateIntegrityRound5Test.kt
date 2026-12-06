package com.anapocket.auto

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * Codex review of B5 (c066275), local synthetic states only: a 待核実 or undated state is never reported as done.
 * A structural 待核実 never overwrites or closes a business-open one; the ledger's own join proof closes a journal row.
 * Open rows are listed one by one; one snapshot decides result/status/coverage; only DONE finishes an exit.
 * Only a FULL sweep is reusable; the Max detail of a tagged title is read through classify().
 */
class StateIntegrityRound5Test {
    private val date="2026-12-06"
    private fun row(key:String,outcome:String,reason:String="")=JSONObject().put("key",key).put("cat",key.substringBefore('|')).put("outcome",outcome).put("reason",reason)
    private val a="BIKE|自転車で5km移動しよう！"

    /** B5 (3): a provisional or final not_placed never overwrites a LOCAL_FAILURE; CLEARED never closes it. */
    @Test fun aStructuralRowNeverOverwritesOrClosesABusinessOne(){
        val failure=row(a,"LOCAL_FAILURE","category_filter_after_sdk_recovery_unreachable_BIKE")
        assertFalse(PreviousPendingPolicy.mayWriteStructural(failure))
        assertFalse(PreviousPendingPolicy.mayClear(failure))
        // A kept attempt (UNCERTAIN with a business reason) is business-open as well.
        val kept=row(a,"UNCERTAIN","recorded_attempt_kept_no_rejoin")
        assertFalse(PreviousPendingPolicy.mayWriteStructural(kept));assertFalse(PreviousPendingPolicy.mayClear(kept))
        val still=row(a,"UNCERTAIN","column_recheck_still_joinable_PENDING_REVIEW")
        assertFalse(PreviousPendingPolicy.mayClear(still))
        // Structural rows: written over nothing / closed rows / each other, and cleared by a later placement.
        for(s in listOf(row(a,"UNCERTAIN",PreviousPendingPolicy.PROVISIONAL),row(a,"UNCERTAIN","column_recheck_not_placed_PENDING_REVIEW"))){
            assertTrue(PreviousPendingPolicy.structural(s));assertTrue(PreviousPendingPolicy.mayWriteStructural(s));assertTrue(PreviousPendingPolicy.mayClear(s))
        }
        assertTrue(PreviousPendingPolicy.mayWriteStructural(null))
        assertTrue(PreviousPendingPolicy.mayWriteStructural(row(a,"JOINED")))
        assertFalse(PreviousPendingPolicy.mayClear(null))
        // The journal sequence the guard prevents: failure → not_placed → CLEARED used to close the failure.
        val j=JSONArray().put(failure)
        if(PreviousPendingPolicy.mayWriteStructural(PreviousPendingPolicy.last(j,a)))j.put(row(a,"UNCERTAIN","column_recheck_not_placed_PENDING_REVIEW"))
        if(PreviousPendingPolicy.mayClear(PreviousPendingPolicy.last(j,a)))j.put(row(a,PreviousPendingPolicy.CLEARED))
        assertEquals(listOf("LOCAL_FAILURE"),PreviousPendingPolicy.open(j).map{it.optString("outcome")})
    }

    /** B5 (3): the ledger's join proof closes the journal row (JOINED), so the column it let pass is not open afterwards. */
    @Test fun aLedgerJoinedRowIsClosedAsJoined(){
        val j=JSONArray().put(row(a,"UNCERTAIN","absent_from_fresh_joinable_list_state_unverified"))
        val joined=PreviousPendingPolicy.carried(j,emptySet()){true}
        assertEquals(listOf(a),joined.map{it.key})
        j.put(row(a,"JOINED","ledger_joined_or_max_observed"))
        assertTrue(PreviousPendingPolicy.openInScope(j,listOf(Triple(Cat.BIKE,true,5000))).isEmpty())
        // Without the ledger proof it stays carried (not joined, not dropped).
        val k=JSONArray().put(row(a,"UNCERTAIN"))
        assertTrue(PreviousPendingPolicy.carried(k,emptySet()){false}.isEmpty())
        assertEquals(1,PreviousPendingPolicy.open(k).size)
    }

    /** B5 (1): every open in-scope row is listed by name, one line each; closed and out-of-scope rows are not. */
    @Test fun openRowsAreListedOneByOne(){
        val walk="WALK|ANAで5km移動して最大200pt"
        val far=row("BIKE|自転車で8km移動しよう！","UNCERTAIN").put("meters",8000)
        val j=JSONArray().put(row(a,"LOCAL_FAILURE")).put(row(walk,"UNCERTAIN",PreviousPendingPolicy.PROVISIONAL)).put(far)
            .put(row("BIKE|自転車で3km移動しよう！","UNCERTAIN")).put(row("BIKE|自転車で3km移動しよう！","JOINED"))
        val lines=PreviousPendingPolicy.openTitles(j,listOf(Triple(Cat.BIKE,true,5000),Triple(Cat.WALK,true,5000)))
        assertEquals(2,lines.size)
        assertTrue(lines.any{it.contains("自転車で5km")&&it.contains("LOCAL_FAILURE")&&it.contains("待核实")})
        assertTrue(lines.any{it.contains("ANAで5km移動して最大200pt")&&it.contains("UNCERTAIN")})
        assertTrue(lines.none{it.contains("8km")||it.contains("3km")})
        // A column switched off lists nothing of it.
        assertEquals(1,PreviousPendingPolicy.openTitles(j,listOf(Triple(Cat.BIKE,false,5000),Triple(Cat.WALK,true,5000))).size)
    }

    /** B5 (4): one snapshot; PASS only for a complete all-cards sweep that passed with nothing carried. */
    @Test fun oneSnapshotDecidesResultStatusAndCoverage(){
        assertTrue(ColumnFinishSnapshot.take(false,true,false).live)
        assertFalse(ColumnFinishSnapshot.take(true,true,false).live)
        assertFalse(ColumnFinishSnapshot.take(false,false,false).live) // date changed
        assertFalse(ColumnFinishSnapshot.take(false,true,true).live)
        assertTrue(ColumnFinishSnapshot.pass(true,true,ColumnSweepPolicy.Verdict.PASS,0))
        assertFalse(ColumnFinishSnapshot.pass(false,true,ColumnSweepPolicy.Verdict.PASS,0)) // stopped at the snapshot
        assertFalse(ColumnFinishSnapshot.pass(true,false,ColumnSweepPolicy.Verdict.PASS,0)) // single-card pilot
        assertFalse(ColumnFinishSnapshot.pass(true,true,ColumnSweepPolicy.Verdict.PASS,1)) // a carried card
        assertFalse(ColumnFinishSnapshot.pass(true,true,null,0)) // no final re-scan
        for(v in ColumnSweepPolicy.Verdict.values().filter{it!=ColumnSweepPolicy.Verdict.PASS})
            assertFalse(v.name,ColumnFinishSnapshot.pass(true,true,v,0))
    }

    /** B5 (4): only DONE finishes a routine exit; a kept scene never records finished. */
    @Test fun onlyDoneFinishesAndAKeptSceneIsNeverFinished(){
        assertTrue(TaskExitPolicy.routineFinished("DONE"))
        for(s in listOf("PARTIALLY_COMPLETED","BLOCKED","STOPPED","DEFERRED",""))assertFalse(s,TaskExitPolicy.routineFinished(s))
        assertEquals("run_not_finished",TaskExitPolicy.keptDecision(false,false,false))
        assertEquals("stop_requested",TaskExitPolicy.keptDecision(true,true,true))
        assertEquals("open_or_unverified_state",TaskExitPolicy.keptDecision(true,false,true))
        // A pending (e.g. open journal) state never allows the cleanup exit, finished or not.
        assertFalse(TaskExitPolicy.allowed(true,false,true,false,true))
    }

    /** B5 (4): an old projection without the FULL sweep marker (B3/B4 single-card) is never reused or complete. */
    @Test fun onlyAFullSweepIsReusable(){
        assertTrue(ChallengeScanStore.fullSweep(JSONObject().put("sweep","FULL").put("runId","r1").put("committedRun","r1")))
        // Codex review B7 (4): a FULL row whose run never committed (killed or stopped before the coverage) is not reusable.
        assertFalse(ChallengeScanStore.fullSweep(JSONObject().put("sweep","FULL").put("runId","r1")))
        assertFalse(ChallengeScanStore.fullSweep(JSONObject().put("sweep","FULL").put("runId","r2").put("committedRun","r1")))
        assertFalse(ChallengeScanStore.fullSweep(JSONObject().put("scanBasis","JOINABLE").put("state","NO_ELIGIBLE_TASK")))
        assertFalse(ChallengeScanStore.fullSweep(JSONObject().put("sweep","")))
        assertFalse(ChallengeScanStore.fullSweep(null))
    }

    /** B5 (6): the bound card's detail sheet with a tagged title is DETAIL through classify(); others are not. */
    @Test fun theMaxDetailOfATaggedTitleIsClassifiedThroughClassify(){
        val shown="【クーポン】自転車で３km移動しよう！"
        val stored=Dist.normalize(shown).trim()
        val b=MaxBoostBinding(date,"BIKE|$stored","BIKE",stored,3000,"CHx",6,1L,10,"d")
        val prefix=MaxBoostDialogPolicy.PACKAGE+":id/"
        val ids=setOf("design_bottom_sheet","text_name","text_date","close").map{prefix+it}.toSet()
        val labels=listOf(shown,"2026/12/6")
        val fields=mapOf("text_name" to shown,"text_date" to "2026/12/6")
        fun page(f:Map<String,String> = fields,bound:MaxBoostBinding?=b,i:Set<String> = ids,l:List<String> = labels)=
            MaxBoostDialogPolicy.classify(MaxBoostDialogPolicy.PACKAGE,MaxBoostDialogPolicy.ACTIVITY,true,i,l,f,bound)
        assertEquals(MaxBoostPage.DETAIL,page())
        // Another card's title, another day, a receipt overlay, or no binding: never this card's detail.
        assertNotEquals(MaxBoostPage.DETAIL,page(f=fields+("text_name" to "自転車で3km移動しよう！"),l=listOf("自転車で3km移動しよう！","2026/12/6")))
        assertNotEquals(MaxBoostPage.DETAIL,page(f=fields+("text_date" to "2026/12/5"),l=listOf(shown,"2026/12/5")))
        assertNotEquals(MaxBoostPage.DETAIL,page(i=ids+(prefix+"image_close")))
        assertNotEquals(MaxBoostPage.DETAIL,page(bound=null))
        // A system dialog over the sheet, or the title not among the visible labels: not the detail.
        assertNotEquals(MaxBoostPage.DETAIL,page(i=ids+"android:id/message",l=listOf("ホーム","ためる","OK")))
        assertNotEquals(MaxBoostPage.DETAIL,page(i=ids+"android:id/button1"))
        assertFalse(MaxBoostDialogPolicy.boundDetailShape(ids,listOf("2026/12/6"),fields,b))
        assertTrue(MaxBoostDialogPolicy.boundDetailShape(ids,labels,fields,b))
    }
}
