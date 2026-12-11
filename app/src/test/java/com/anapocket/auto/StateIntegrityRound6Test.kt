package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * Codex review of B6 (0c5367b), local synthetic states only: a 待核実 or undated state is never reported as done.
 * - 待核実 is cleared per instance (frame order within one scan), never per title, never across scans.
 * - A card read into a plan or whose processing started stays open until its result.
 * - A card's fields come from one list item, never from the list or a common ancestor.
 * - An absence on 参加中 needs a loaded list with a proved top and end.
 * - A debug exit finishes only on this run's own DONE.
 * - With a binding, the Max DETAIL is decided by the bound gate only.
 */
class StateIntegrityRound6Test {
    @Test fun exactCardActionUsesItsClickableOwnerWithoutFallingThrough() {
        val title = "text_name"
        val item = "one_card_view"
        assertEquals(item, CardOwnershipPolicy.exactAction(title,item) { it == item })
        assertEquals(title, CardOwnershipPolicy.exactAction(title,item) { it == title })
        assertNull(CardOwnershipPolicy.exactAction(title,item) { true })
        assertNull(CardOwnershipPolicy.exactAction(title,item) { it == "foreign_parent" })
    }

    private val date="2026-12-06"
    private val today="2026/12/6まで"
    private val tomorrow="2026/12/7まで"
    private val t="自転車で5km移動しよう！"
    private fun read(vararg e:NativeCardText)=TodayColumnFilter.read(e.toList(),date,Cat.BIKE,5000)
    private fun names(vararg e:NativeCardText)=e.map{Dist.normalize(it.title).trim()}

    /** A card cut at the bottom edge of frame 1 and read whole in frame 2 is the same instance: cleared. */
    @Test fun aCutCardReadLaterInTheSameScanIsCleared(){
        val tr=ScanInstanceTrace()
        val cut=NativeCardText(t,null);val whole=NativeCardText(t,today)
        tr.frame(0,read(cut),names(cut));tr.frame(1,read(whole),names(whole))
        assertTrue(tr.stillUnclear().isEmpty())
    }

    /** Codex B6 (2): today's same title placed above (before) the cut one is another instance: never cleared. */
    @Test fun aSameTitlePlacedBeforeTheCutOneIsAnotherInstance(){
        val tr=ScanInstanceTrace()
        val whole=NativeCardText(t,today);val cut=NativeCardText(t,null)
        tr.frame(0,read(whole),names(whole));tr.frame(1,read(cut),names(cut));tr.frame(2,read(whole),names(whole))
        assertEquals(listOf(t),tr.stillUnclear())
    }

    /** Two nodes of one title on screen at once: no instance is proved, even if the title is placed later. */
    @Test fun twoNodesOfOneTitleOnScreenProveNothing(){
        val tr=ScanInstanceTrace()
        val cut=NativeCardText(t,null);val twin=NativeCardText(t,tomorrow);val whole=NativeCardText(t,today)
        tr.frame(0,read(twin,cut),names(twin,cut));tr.frame(1,read(whole),names(whole))
        assertEquals(listOf(t),tr.stillUnclear())
        // Seen twice in the list (outside the band) counts as well.
        val tr2=ScanInstanceTrace()
        tr2.frame(0,read(cut),names(cut),names(cut,twin));tr2.frame(1,read(whole),names(whole))
        assertEquals(listOf(t),tr2.stillUnclear())
    }

    /** A fixed title (unparsable deadline) is never cleared; a title seen in the list but never read in the band is kept. */
    @Test fun fixedAndNeverReadTitlesStay(){
        val tr=ScanInstanceTrace()
        val odd=NativeCardText(t,"本日まで");val whole=NativeCardText(t,today)
        tr.frame(0,read(odd),names(odd));tr.frame(1,read(whole),names(whole))
        assertEquals(listOf(t),tr.stillUnclear())
        val skipped="自転車で3km移動しよう！"
        val tr2=ScanInstanceTrace()
        tr2.frame(0,read(whole),names(whole),names(whole)+skipped)
        assertEquals(listOf(skipped),tr2.stillUnclear())
        assertTrue(tr2.stillUnclear{false}.isEmpty()) // not a candidate of this column (relevance filter)
    }

    /** Codex B6 (2): a later re-scan of the sweep placing the title clears nothing the first scan left unclear. */
    @Test fun aReScanNeverClearsAnEarlierScansUnclearTitle(){
        var n=0
        val r=runBlocking{ColumnSweepRunner<String>{it}.run(true,mutableSetOf(),
            scan={n++;if(n==1)ColumnScan(emptyList(),listOf(t)) else ColumnScan(listOf("BIKE|$t"))},
            mayRetry={false},exempt={false},live={true},process={CardStep.NEXT},recheck={})}
        assertNotEquals(ColumnSweepPolicy.Verdict.PASS,r.verdict)
        assertTrue(r.pendingReview.contains(ColumnSweepPolicy.UNCLEAR_PREFIX+t))
    }

    private fun row(key:String,outcome:String,reason:String="")=JSONObject().put("key",key).put("cat",key.substringBefore('|')).put("outcome",outcome).put("reason",reason)
    private val a="BIKE|$t"

    /** Codex B6 (1): PLANNED and INSPECTING without a result are open, listed by name; a result closes them. */
    @Test fun aPlannedOrInterruptedCardStaysOpenUntilItsResult(){
        val j=JSONArray().put(row(a,PreviousPendingPolicy.PLANNED))
        assertEquals(listOf(PreviousPendingPolicy.PLANNED),PreviousPendingPolicy.open(j).map{it.optString("outcome")})
        j.put(row(a,"INSPECTING"))
        assertEquals(listOf("INSPECTING"),PreviousPendingPolicy.open(j).map{it.optString("outcome")})
        val lines=PreviousPendingPolicy.openTitles(j,listOf(Triple(Cat.BIKE,true,5000)))
        assertTrue(lines.single().contains("处理中断"))
        j.put(row(a,"JOINED"));assertTrue(PreviousPendingPolicy.open(j).isEmpty())
        // SKIPPED (nothing dispatched) after a plain step is the card's result.
        assertTrue(PreviousPendingPolicy.open(JSONArray().put(row(a,PreviousPendingPolicy.PLANNED)).put(row(a,"SKIPPED"))).isEmpty())
        // A step never supersedes a business-open failure, and SKIPPED never closes it.
        val f=JSONArray().put(row(a,"LOCAL_FAILURE","x")).put(row(a,PreviousPendingPolicy.PLANNED)).put(row(a,"INSPECTING")).put(row(a,"SKIPPED"))
        assertEquals(listOf("LOCAL_FAILURE"),PreviousPendingPolicy.open(f).map{it.optString("outcome")})
        // A structural row is never written over a planned / interrupted card.
        assertFalse(PreviousPendingPolicy.mayWriteStructural(row(a,"INSPECTING")))
    }

    /** Codex B6 (a): the owner of a title's fields is one list item, never the list or a common ancestor. */
    @Test fun aCardsFieldsComeFromOneListItem(){
        val p="jp.co.ana.android.anapocket"
        fun id(s:String)="$p:id/$s"
        // The list itself, or a node above it, owns nothing (two cut cards: one title, one deadline of another card).
        assertEquals(CardOwnershipPolicy.Owner.NONE,CardOwnershipPolicy.owner(id("list"),false,listOf(id("text_name"),id("text_period")),p))
        assertEquals(CardOwnershipPolicy.Owner.NONE,CardOwnershipPolicy.owner(null,false,listOf(id("list"),id("text_name"),id("text_period")),p))
        // Two titles or two deadlines: two cards.
        assertEquals(CardOwnershipPolicy.Owner.NONE,CardOwnershipPolicy.owner(null,false,listOf(id("text_name"),id("text_name"),id("text_period")),p))
        assertEquals(CardOwnershipPolicy.Owner.NONE,CardOwnershipPolicy.owner(null,true,listOf(id("text_name"),id("text_period"),id("text_period")),p))
        // One title and its deadline at any depth; a list item with no deadline is this card, cut at the edge.
        assertEquals(CardOwnershipPolicy.Owner.CARD,CardOwnershipPolicy.owner(null,false,listOf(null,id("text_name"),null,id("text_period")),p))
        assertEquals(CardOwnershipPolicy.Owner.CARD,CardOwnershipPolicy.owner(null,true,listOf(id("text_name"),id("unit")),p))
        assertEquals(CardOwnershipPolicy.Owner.UP,CardOwnershipPolicy.owner(null,false,listOf(id("text_name"),id("unit")),p))
    }

    /** Codex B6 (5): an absence needs a loaded list, a top proved by ANA and an end. */
    @Test fun anAbsenceNeedsALoadedListWithAProvedTopAndEnd(){
        assertTrue(ParticipatingReadPolicy.exhausted(true,true,3,false,false))
        assertFalse(ParticipatingReadPolicy.exhausted(false,true,3,false,false)) // top only "stable"
        assertFalse(ParticipatingReadPolicy.exhausted(true,false,3,false,false)) // empty shell
        assertFalse(ParticipatingReadPolicy.exhausted(true,true,2,false,false))
        assertFalse(ParticipatingReadPolicy.exhausted(true,true,3,true,false))
        assertFalse(ParticipatingReadPolicy.exhausted(true,true,3,false,true))
    }

    /** Codex B6 (4): a debug entry finishes only on its own DONE with its own scan state; old coverage never does. */
    @Test fun aDebugExitNeedsThisRunsOwnDone(){
        assertTrue(DebugExitPolicy.finished("DONE","CH1","CH1",true,true,true))
        assertFalse(DebugExitPolicy.finished("PARTIALLY_COMPLETED","CH1","CH1",true,true,true))
        assertFalse(DebugExitPolicy.finished("BLOCKED","CH0","CH1",true,true,true)) // stopped before its sweep, old coverage
        assertFalse(DebugExitPolicy.finished("DONE","CH0","CH1",true,true,true))
        assertFalse(DebugExitPolicy.finished("DONE",null,"CH1",true,true,true))
        assertFalse(DebugExitPolicy.finished("DONE","CH1","CH1",true,false,true))
    }

    /** Codex B6 (6): with a binding, a sheet the older reader accepts but with a system button over it is not DETAIL. */
    @Test fun withABindingOnlyTheBoundGateDecidesDetail(){
        val b=MaxBoostBinding(date,"BIKE|$t","BIKE",t,5000,"CHx",6,1L,10,"d")
        val prefix=MaxBoostDialogPolicy.PACKAGE+":id/"
        val ids=setOf("design_bottom_sheet","text_name","text_date","close").map{prefix+it}.toSet()
        val labels=listOf(t,"2026/12/6")
        val fields=mapOf("text_name" to t,"text_date" to "2026/12/6")
        fun page(i:Set<String>,l:List<String> = labels)=MaxBoostDialogPolicy.classify(MaxBoostDialogPolicy.PACKAGE,MaxBoostDialogPolicy.ACTIVITY,true,i,l,fields,b)
        assertEquals(MaxBoostPage.DETAIL,page(ids))
        assertNotEquals(MaxBoostPage.DETAIL,page(ids+"android:id/button1"))
        assertNotEquals(MaxBoostPage.DETAIL,page(ids+"android:id/button2"))
        assertNotEquals(MaxBoostPage.DETAIL,page(ids,listOf("2026/12/6"))) // the bound title not visible
    }
}
