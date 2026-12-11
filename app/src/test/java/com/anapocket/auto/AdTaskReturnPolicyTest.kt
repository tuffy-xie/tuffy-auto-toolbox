package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

/** 11/12: ANA swiped away by the user while an ad result was unknown must not stop the rest of the day. */
class AdTaskReturnPolicyTest {
    @Test fun twoExplicitEmptyFramesAreRequiredInTheSameCurrentWindow(){
        val P=AdTaskReturnPolicy
        assertTrue(P.verifiedEmptyEdge(true,55,55,true,true))
        assertFalse(P.verifiedEmptyEdge(true,55,56,true,true))
        assertFalse(P.verifiedEmptyEdge(false,55,55,true,true))
        assertFalse(P.verifiedEmptyEdge(true,55,55,true,false))
        assertFalse(P.verifiedEmptyEdge(true,55,55,false,true))
        assertFalse(P.verifiedEmptyEdge(true,55,null,true,true))
    }
    @Test fun nov20EmptyRecentsMeansAnaIsGone(){
        // 03:39 and 04:39: the #16 ad task had been removed; Recents showed only its empty-state text.
        assertTrue(AdTaskReturnPolicy.emptyRecents("",listOf("近期没有任何内容")))
        assertTrue(AdTaskReturnPolicy.emptyRecents("",listOf(""," No recent items ")))
        assertFalse("first frame, nothing drawn yet",AdTaskReturnPolicy.emptyRecents("",listOf("","")))
        assertFalse("cards are present",AdTaskReturnPolicy.emptyRecents("Play 商店,未加锁",listOf("近期没有任何内容")))
    }
    @Test fun nov20LauncherInFrontMeansTheRecordedAdWindowIsGone(){
        val home="com.miui.home"
        assertFalse(OfficialLoadFailurePolicy.adWindowInFront(true,home,home))
        assertTrue(OfficialLoadFailurePolicy.adWindowInFront(true,StartupPolicy.ANA,home))
        assertTrue("ad handed off to the store",OfficialLoadFailurePolicy.adWindowInFront(true,"com.android.vending",home))
        assertTrue("package unknown",OfficialLoadFailurePolicy.adWindowInFront(true,null,home))
        assertTrue("home unresolved",OfficialLoadFailurePolicy.adWindowInFront(true,home,null))
        assertFalse(OfficialLoadFailurePolicy.adWindowInFront(false,StartupPolicy.ANA,home))
    }
    @Test fun existingRealLockedAndUnlockedCardsCanBeRestoredButNotAnAdOrLabelLookalike(){
        assertTrue(AdTaskReturnPolicy.observedAnaNavigationCard("ANA Pocket,Locked"))
        assertTrue(AdTaskReturnPolicy.observedAnaNavigationCard("ANA Pocket,Unlocked"))
        assertFalse(AdTaskReturnPolicy.observedAnaNavigationCard("ANA Pocket"))
        assertFalse(AdTaskReturnPolicy.observedAnaNavigationCard("ANA Pocket Pro,Unlocked"))
        assertFalse(AdTaskReturnPolicy.observedAnaNavigationCard("Continue"))
        assertFalse(AdTaskReturnPolicy.emptyRecents("",listOf("No recent items","No recent items")))
        val empty=listOf("No recent items")
        assertTrue(AdTaskReturnPolicy.emptyFrame(false,empty,empty))
        assertFalse(AdTaskReturnPolicy.emptyFrame(false,emptyList(),empty)) // Empty copy outside the real card viewport.
        assertTrue(AdTaskReturnPolicy.cardRole("ANA Pocket,未加锁"))
        assertFalse(AdTaskReturnPolicy.emptyFrame(true,empty,empty)) // A disabled or partially drawn card is still present.
    }
}
