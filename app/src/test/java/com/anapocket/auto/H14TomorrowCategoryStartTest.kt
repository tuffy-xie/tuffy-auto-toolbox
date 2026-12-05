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
    @Test fun listMustNotBelongEntirelyToAnotherCategory() {
        assertTrue(TomorrowCategoryStart.listAgrees(Cat.WALK,emptyList()))
        assertTrue(TomorrowCategoryStart.listAgrees(Cat.WALK,listOf(Cat.WALK,Cat.WALK)))
        assertTrue(TomorrowCategoryStart.listAgrees(Cat.WALK,listOf(Cat.BIKE,Cat.WALK)))
        assertFalse(TomorrowCategoryStart.listAgrees(Cat.WALK,listOf(Cat.BIKE,Cat.BIKE)))
    }
    @Test fun realTomorrowWalkTitlesParseAsWalk() {
        // Titles on the 12/05 明日 WALK page.
        for(t in listOf("徒歩で1km移動しよう！","徒歩で2km移動しよう！","徒歩で3km移動しよう！"))
            assertEquals(t,Cat.WALK,Cards.fromTitle(t)?.cat)
    }
}
