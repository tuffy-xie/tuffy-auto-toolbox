package com.anapocket.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class H14TomorrowCategoryStartTest {
    // android.R.id.accessibilityActionScrollLeft / Right (API 34 android.jar) and AccessibilityNodeInfo.ACTION_SCROLL_*.
    private val left=16908345; private val right=16908347; private val forward=4096; private val backward=8192
    private val back=setOf(left,backward)

    @Test fun realTomorrowStripAtStartIsAccepted() {
        // 12/05 20:38 evidence: View bounds=(152,409-720,521) scrollable=true actions=[16908347, 64, 4096]
        assertTrue(TomorrowCategoryStart.withoutAllChip(1,false,listOf(listOf(right,64,forward)),back))
    }
    @Test fun todayNeverSkipsTheAllChip() {
        assertFalse(TomorrowCategoryStart.withoutAllChip(0,false,listOf(listOf(right,64,forward)),back))
    }
    @Test fun visibleAllChipKeepsTheOldPath() {
        assertFalse(TomorrowCategoryStart.withoutAllChip(1,true,listOf(listOf(right,forward)),back))
    }
    @Test fun stripThatCanStillScrollBackIsRefused() {
        assertFalse(TomorrowCategoryStart.withoutAllChip(1,false,listOf(listOf(left,right)),back))
        assertFalse(TomorrowCategoryStart.withoutAllChip(1,false,listOf(listOf(backward,forward)),back))
        assertFalse(TomorrowCategoryStart.withoutAllChip(1,false,listOf(listOf(right),listOf(backward)),back))
    }
    @Test fun noObservedStripOrNoBackwardIdsIsRefused() {
        assertFalse(TomorrowCategoryStart.withoutAllChip(1,false,emptyList(),back))
        assertFalse(TomorrowCategoryStart.withoutAllChip(1,false,listOf(listOf(right)),emptySet()))
    }
    @Test fun badDayOffsetIsRefused() {
        assertFalse(TomorrowCategoryStart.withoutAllChip(2,false,listOf(listOf(right)),back))
        assertFalse(TomorrowCategoryStart.withoutAllChip(-1,false,listOf(listOf(right)),back))
    }
    @Test fun alreadySelectedCounts() {
        assertFalse(TomorrowCategoryStart.alreadySelected(0))
        assertTrue(TomorrowCategoryStart.alreadySelected(1))
        val e=runCatching{TomorrowCategoryStart.alreadySelected(2)}.exceptionOrNull()
        assertEquals("category_selected_ambiguous",e?.message)
    }
    @Test fun selectedTileIsNotAnUnselectedIconMatch() {
        // A fully red selected WALK tile must not be tapped as an unselected WALK icon.
        val w=20;val h=20;val red=IntArray(w*h){0xff6969}
        assertTrue(CategoryChipVision.selectedBackground(Cat.WALK,red))
        assertFalse(CategoryChipVision.matches(Cat.WALK,w,h,red))
    }
}
