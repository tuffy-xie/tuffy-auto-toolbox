package com.anapocket.auto

import com.anapocket.auto.TomorrowCategoryStart.Action
import com.anapocket.auto.TomorrowCategoryStart.Kind
import com.anapocket.auto.TomorrowCategoryStart.Tile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class H14TomorrowCategoryStartTest {
    // android.R.id.accessibilityActionScrollLeft / Right (API 34 android.jar) and AccessibilityNodeInfo.ACTION_SCROLL_*.
    private val left=16908345; private val right=16908347; private val forward=4096; private val backward=8192
    private val back=setOf(left,backward); private val fwd=setOf(right,forward)
    private fun start(day:Int,all:Boolean,actions:List<List<Int>>,b:Set<Int> = back,f:Set<Int> = fwd)=
        TomorrowCategoryStart.withoutAllChip(day,all,actions,b,f)

    private fun image(name:String):IntArray {
        val bytes=checkNotNull(javaClass.getResourceAsStream("/category/$name.argb-le")).use{it.readBytes()}
        return IntArray(96*96).also{ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(it)}
    }
    private fun cover(p:IntArray,rows:Int,rgb:Int)=p.copyOf().also{for(i in 0 until rows*96)it[i]=rgb}

    @Test fun realTomorrowStripAtStartIsAccepted() {
        // 12/05 20:38 evidence: View bounds=(152,409-720,521) scrollable=true actions=[16908347, 64, 4096]
        assertTrue(start(1,false,listOf(listOf(right,64,forward))))
    }
    @Test fun todayNeverSkipsTheAllChip() = assertFalse(start(0,false,listOf(listOf(right,64,forward))))
    @Test fun visibleAllChipKeepsTheOldPath() = assertFalse(start(1,true,listOf(listOf(right,forward))))
    @Test fun stripThatCanStillScrollBackIsRefused() {
        assertFalse(start(1,false,listOf(listOf(left,right))))
        assertFalse(start(1,false,listOf(listOf(backward,forward))))
        assertFalse(start(1,false,listOf(listOf(right),listOf(backward))))
    }
    @Test fun stripWithoutForwardEvidenceIsRefused() {
        assertFalse(start(1,false,listOf(emptyList())))
        assertFalse(start(1,false,listOf(listOf(64))))
        assertFalse(start(1,false,emptyList()))
        assertFalse(start(1,false,listOf(listOf(right)),b=emptySet()))
        assertFalse(start(1,false,listOf(listOf(right)),f=emptySet()))
    }
    @Test fun badDayOffsetIsRefused() {
        assertFalse(start(2,false,listOf(listOf(right))))
        assertFalse(start(-1,false,listOf(listOf(right))))
    }

    @Test fun realSamplesClassifyStrictly() {
        for((name,cat) in listOf("walk" to Cat.WALK,"bike" to Cat.BIKE,"car" to Cat.CAR,"any" to Cat.MOV_ANY,"bullet" to Cat.SHINKANSEN,"flight" to Cat.FLIGHT))
            assertEquals(name,Tile(Kind.UNSELECTED,cat),TomorrowCategoryStart.tile(96,96,image(name)))
        assertEquals(Tile(Kind.UNSELECTED,null),TomorrowCategoryStart.tile(96,96,image("train")))
        for((name,cat) in listOf("selected-walk" to Cat.WALK,"selected-bike" to Cat.BIKE,"selected-car" to Cat.CAR,"selected-any" to Cat.MOV_ANY))
            assertEquals(name,Tile(Kind.SELECTED,cat),TomorrowCategoryStart.tile(96,96,image(name)))
    }
    @Test fun partlyCoveredSelectedTileIsUnclearNeverAnIcon() {
        // Codex review R5c-1: the selected WALK with its top 54 rows covered fell into the old unselected-icon range.
        val sel=image("selected-walk")
        for(rgb in listOf(0xffffff,0x000000,0x808080,0x333333)) for(rows in listOf(20,40,54,70,80,85,90)) {
            val t=TomorrowCategoryStart.tile(96,96,cover(sel,rows,rgb))
            assertFalse("rows=$rows rgb=$rgb -> $t",t.kind==Kind.UNSELECTED&&t.cat==Cat.WALK)
            assertFalse("rows=$rows rgb=$rgb -> $t",t.kind==Kind.SELECTED&&t.cat!=Cat.WALK)
        }
        assertEquals(Kind.UNCLEAR,TomorrowCategoryStart.tile(96,96,cover(sel,54,0x808080)).kind)
        assertEquals(Kind.UNCLEAR,TomorrowCategoryStart.tile(96,96,cover(sel,54,0xffffff)).kind)
    }
    @Test fun dimmedIconIsUnclear() {
        val dim=image("walk").map{p->((p shr 16 and 255)/2 shl 16) or ((p shr 8 and 255)/2 shl 8) or ((p and 255)/2)}.toIntArray()
        assertEquals(Kind.UNCLEAR,TomorrowCategoryStart.tile(96,96,dim).kind)
        assertEquals(Kind.UNCLEAR,TomorrowCategoryStart.tile(0,0,IntArray(0)).kind)
    }

    private val sel={c:Cat->Tile(Kind.SELECTED,c)}; private val icon={c:Cat?->Tile(Kind.UNSELECTED,c)}
    @Test fun decideAcceptsOnlyTheOneClearlySelectedTarget() {
        // The 12/05 strip: mixed, WALK (selected), BIKE, train.
        val strip=listOf(icon(Cat.MOV_ANY),sel(Cat.WALK),icon(Cat.BIKE),icon(null))
        assertEquals(Action.ACCEPT,TomorrowCategoryStart.decide(Cat.WALK,strip).action)
        assertEquals(1,TomorrowCategoryStart.decide(Cat.WALK,strip).index)
        assertEquals(TomorrowCategoryStart.Decision(Action.TAP,0),TomorrowCategoryStart.decide(Cat.MOV_ANY,strip))
        assertEquals(TomorrowCategoryStart.Decision(Action.TAP,2),TomorrowCategoryStart.decide(Cat.BIKE,strip))
        assertEquals(Action.SCAN_ON,TomorrowCategoryStart.decide(Cat.CAR,strip).action)
    }
    @Test fun decideRefusesAnyUnclearOrConflictingStrip() {
        assertEquals("tile_unclear",TomorrowCategoryStart.decide(Cat.WALK,listOf(icon(Cat.BIKE),TomorrowCategoryStart.UNCLEAR)).reason)
        assertEquals("tile_unclear",TomorrowCategoryStart.decide(Cat.BIKE,listOf(icon(Cat.BIKE),TomorrowCategoryStart.UNCLEAR)).reason)
        assertEquals("multiple_selected",TomorrowCategoryStart.decide(Cat.WALK,listOf(sel(Cat.WALK),sel(Cat.BIKE))).reason)
        assertEquals("target_ambiguous",TomorrowCategoryStart.decide(Cat.CAR,listOf(icon(Cat.CAR),icon(Cat.CAR))).reason)
        assertEquals("no_tiles",TomorrowCategoryStart.decide(Cat.CAR,emptyList()).reason)
        assertEquals(Action.REFUSE,TomorrowCategoryStart.decide(Cat.CAR,emptyList()).action)
    }
    @Test fun afterTapOnlyTheTappedTileMayBeSelected() {
        val ok=listOf(icon(Cat.MOV_ANY),icon(Cat.WALK),sel(Cat.BIKE))
        assertTrue(TomorrowCategoryStart.tappedSelected(Cat.BIKE,ok,2))
        assertFalse(TomorrowCategoryStart.tappedSelected(Cat.BIKE,ok,1))
        assertFalse(TomorrowCategoryStart.tappedSelected(Cat.WALK,ok,2))
        assertFalse(TomorrowCategoryStart.tappedSelected(Cat.BIKE,listOf(icon(Cat.MOV_ANY),sel(Cat.WALK),sel(Cat.BIKE)),2))
        assertFalse(TomorrowCategoryStart.tappedSelected(Cat.BIKE,listOf(TomorrowCategoryStart.UNCLEAR,icon(Cat.WALK),sel(Cat.BIKE)),2))
        assertFalse(TomorrowCategoryStart.tappedSelected(Cat.BIKE,ok,-1))
        assertFalse(TomorrowCategoryStart.tappedSelected(Cat.BIKE,ok,7))
    }
    @Test fun selectionSurvivesTheStripScrollingAfterTheTap() {
        // 12/06 19:53 real run: tapped BIKE at index 3, ANA scrolled the strip; BIKE is selected at another index.
        assertTrue(TomorrowCategoryStart.selectedAfterStripMoved(Cat.BIKE,listOf(icon(Cat.WALK),sel(Cat.BIKE),icon(Cat.CAR),icon(null))))
        assertTrue(TomorrowCategoryStart.selectedAfterStripMoved(Cat.CAR,listOf(icon(Cat.BIKE),sel(Cat.CAR),icon(null))))
        // The old selection still showing, another category selected, two selected, unclear or nothing selected: not accepted.
        assertFalse(TomorrowCategoryStart.selectedAfterStripMoved(Cat.BIKE,listOf(sel(Cat.WALK),icon(Cat.BIKE))))
        assertFalse(TomorrowCategoryStart.selectedAfterStripMoved(Cat.BIKE,listOf(sel(Cat.WALK),sel(Cat.BIKE))))
        assertFalse(TomorrowCategoryStart.selectedAfterStripMoved(Cat.BIKE,listOf(TomorrowCategoryStart.UNCLEAR,sel(Cat.BIKE))))
        assertFalse(TomorrowCategoryStart.selectedAfterStripMoved(Cat.BIKE,listOf(icon(Cat.CAR),icon(null))))
        assertFalse(TomorrowCategoryStart.selectedAfterStripMoved(Cat.BIKE,emptyList()))
    }
    @Test fun unlockAttemptsScrollingThenRequiresFreshNativeLockAndSelectedCategoryAtTheOwnedEdge() {
        // 12/06 20:25 real run: the lock bar was missed at the bottom. A scroll attempt alone is not top or lock proof.
        val src=java.io.File("src/main/java/com/anapocket/auto/AutomationEngine.kt").readText()
        val body=src.substringAfter("suspend fun tomorrowUnlock(").substringBefore("unlock_video_tap_sent")
        val top=body.indexOf("scrollToTop()")
        val lock=body.indexOf("unlockFrame(false,cat)")
        val selected=body.indexOf("TomorrowUnlockClose.originalSelected(cat,tomorrowTiles().second)")
        val click=body.indexOf("clickExactSemanticOwned(open.control,owner)")
        assertTrue(top in 0 until lock);assertTrue(lock in 0 until selected);assertTrue(selected in 0 until click)
        assertTrue(body.indexOf("openEdge.enter(maySend()&&unlockFrame(false,cat)==open)")>click)
        assertTrue(body.indexOf("NativeOverlayTransition.followsOwnedOpen",click)>click)
        val liveOffer=body.indexOf("if(!exactOffer()||!beforeTap())")
        val finalEdge=body.indexOf("dispatch.enter(exactOffer())")
        assertTrue(liveOffer in 0 until finalEdge)
        val selector=src.substringAfter("private fun unlockFrame(").substringBefore("suspend fun tomorrowUnlock(")
        for(proof in listOf("TomorrowReservePolicy.locked", "activeFilteredCategory!=expected",
            "FocusedOwnedWindow.window", "nodes.singleOrNull",
            "AccessibilityNodeInfo.ACTION_CLICK","DetailEvents.generation()==epoch"))assertTrue(proof,selector.contains(proof))
        val walk=TomorrowCategoryStart.tile(96,96,image("selected-walk"))
        val bike=TomorrowCategoryStart.tile(96,96,image("selected-bike"))
        val car=TomorrowCategoryStart.tile(96,96,image("car"))
        assertTrue(TomorrowUnlockClose.originalSelected(Cat.WALK,listOf(walk,car)))
        assertFalse(TomorrowUnlockClose.originalSelected(Cat.BIKE,listOf(walk,car)))
        assertFalse(TomorrowUnlockClose.originalSelected(Cat.WALK,listOf(walk,bike,car)))
        assertFalse(TomorrowUnlockClose.originalSelected(Cat.WALK,listOf(car)))
        val offered=listOf(TomorrowUnlockClose.TITLE,TomorrowUnlockClose.WATCH,TomorrowUnlockClose.CANCEL)
        assertTrue(TomorrowUnlockClose.exactPrompt(offered))
        assertFalse(TomorrowUnlockClose.exactPrompt(offered+TomorrowUnlockClose.WATCH))
        assertFalse(TomorrowUnlockClose.exactPrompt(offered.dropLast(1)))
    }
    @Test fun listMustNotBelongEntirelyToAnotherCategory() {
        assertTrue(TomorrowCategoryStart.listAgrees(Cat.WALK,emptyList()))
        assertTrue(TomorrowCategoryStart.listAgrees(Cat.WALK,listOf(Cat.WALK,Cat.WALK)))
        assertTrue(TomorrowCategoryStart.listAgrees(Cat.WALK,listOf(Cat.BIKE,Cat.WALK)))
        assertFalse(TomorrowCategoryStart.listAgrees(Cat.WALK,listOf(Cat.BIKE,Cat.BIKE)))
    }
    @Test fun clippedEdgeTilesAreIgnoredNotRefused() {
        // 12/05 strip: full chips 96 wide; the right end shows 32 px (already cut by the aspect filter) or e.g. 77 px.
        assertEquals(listOf(0,1,2,3),TomorrowCategoryStart.fullTiles(listOf(96,96,96,96,77)))
        assertEquals(listOf(1,2),TomorrowCategoryStart.fullTiles(listOf(80,96,95)))
        assertEquals(emptyList<Int>(),TomorrowCategoryStart.fullTiles(emptyList()))
        // Codex R5c-2 example: MOV_ANY cut by 19 px on the right is unclear, so it must not be classified at all.
        val cut=image("any").let{p->IntArray(77*96){i->p[(i/77)*96+i%77]}}
        assertEquals(Kind.UNCLEAR,TomorrowCategoryStart.tile(77,96,cut).kind)
    }

    private class LockPort(val cards:List<TomorrowCard>, val lockAfterScan:Boolean?) : TomorrowPort {
        var scanned=false; val lines=mutableListOf<String>()
        override fun stopped()=false
        override suspend fun prepare(cat:Cat)=true
        override suspend fun locked():Boolean? = if(scanned) null else false
        override suspend fun lockedAfterScan(cat:Cat):Boolean? {
            assertTrue(scanned)
            assertEquals(Cat.WALK,cat)
            return lockAfterScan
        }
        override suspend fun unlock(beforeTap:()->Boolean)=UnlockTap.NOT_OFFERED
        override suspend fun scan(cat:Cat):List<TomorrowCard>? { scanned=true; return cards }
        override suspend fun open(card:TomorrowCard)=false
        override suspend fun detail():TomorrowDetail=error("unused")
        override suspend fun reserveAndBoost(card:TomorrowCard, regular:ChallengeCard):ReserveOutcome=error("unused")
        override suspend fun close(){}
        override fun log(line:String){lines.add(line)}
    }
    @get:org.junit.Rule val tmp=org.junit.rules.TemporaryFolder()
    private fun runLock(port:LockPort):Pair<TomorrowSummary,TomorrowReserveStore> {
        val st=TomorrowReserveStore(FileSharedPreferences(java.io.File(tmp.root,"l${System.nanoTime()}.prefs")))
        val s=AppSettings(anaMode="BOTH",catEnabled=Cat.values().associate{it.name to (it==Cat.WALK)},catKm=Cat.values().associate{it.name to 5})
        return kotlinx.coroutines.runBlocking{TomorrowReserveRunner(port,st,s,"2026-12-05","TM_1").run()} to st
    }
    @Test fun noLockTextBeforeTheListLoadedRecordsNothingAboutTheTab() {
        // Codex review R5c-2: the lock layer appears only after the scan.
        val (r,st)=runLock(LockPort(listOf(TomorrowCard(Cat.WALK,"徒歩で2km移動しよう！","2026/12/6まで")),true))
        assertEquals("UNREADABLE",r.pages.single().result); assertFalse(r.complete)
        assertEquals(null,st.tabState("2026-12-06",Cat.WALK)); assertTrue(st.mayUnlock("2026-12-06",Cat.WALK))
        val (r2,st2)=runLock(LockPort(listOf(TomorrowCard(Cat.WALK,"徒歩で2km移動しよう！","2026/12/6まで")),null))
        assertEquals("UNREADABLE",r2.pages.single().result); assertEquals(null,st2.tabState("2026-12-06",Cat.WALK))
    }
    @Test fun anUnlockedEmptyListRecordsNothingAndIsNotDone() {
        val (r,st)=runLock(LockPort(emptyList(),false))
        assertEquals("EMPTY_UNCONFIRMED",r.pages.single().result); assertFalse(r.complete)
        assertEquals(null,st.tabState("2026-12-06",Cat.WALK)); assertTrue(st.mayUnlock("2026-12-06",Cat.WALK))
    }
    @Test fun aStillUnlockedListWithCardsIsRecordedAsObservedUnlocked() {
        val (r,st)=runLock(LockPort(listOf(TomorrowCard(Cat.WALK,"徒歩で7km移動しよう！","2026/12/6まで")),false))
        assertEquals("DONE",r.pages.single().result)
        assertEquals("OBSERVED_UNLOCKED",st.tabState("2026-12-06",Cat.WALK))
    }
    @Test fun realTomorrowWalkTitlesParseAsWalk() {
        // Titles on the 12/05 明日 WALK page.
        for(t in listOf("徒歩で1km移動しよう！","徒歩で2km移動しよう！","徒歩で3km移動しよう！"))
            assertEquals(t,Cat.WALK,Cards.fromTitle(t)?.cat)
    }
}
