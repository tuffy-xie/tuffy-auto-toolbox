package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

/** 11/12: ANA swiped away by the user while an ad result was unknown must not stop the rest of the day. */
class AdTaskReturnPolicyTest {
    @org.junit.Test fun nativeRecentsUsesClippedTaskPeersAndRejectsIncompleteRemoval(){
        val ana="ANA Pocket,Unlocked"
        val guard="Manager,Unlocked";val tuffy="Tuffy,Unlocked"
        fun result(before:List<String>?,after:List<String>?)=
            NativeRecentsSurface.sameObservedRemoval(before,after){it.startsWith("ANA Pocket,")}
        val pre=listOf(tuffy,guard,ana)
        org.junit.Assert.assertTrue(result(pre,listOf(guard,tuffy))) // visible positions can change
        org.junit.Assert.assertFalse(result(pre,listOf(tuffy))) // missing clipped peer is not a full read
        org.junit.Assert.assertFalse(result(pre,listOf(tuffy,guard,"ANA Pocket,Disabled")))
        org.junit.Assert.assertFalse(result(pre,null))
        org.junit.Assert.assertFalse(result(listOf(ana),emptyList())) // no attested native empty shape
        assertTrue(AdTaskReturnPolicy.exactOriginalCount(pre))
        assertFalse(AdTaskReturnPolicy.exactOriginalCount(pre+"ANA Pocket,Disabled"))
        assertFalse(AdTaskReturnPolicy.exactOriginalCount(null))
    }
    @Test fun archiveTreeKeepsClippedNeighborsAndRejectsATruncatedRole(){
        data class N(val kind:String,val id:String?=null,val label:String?=null,val kids:List<N?> = emptyList())
        val ns="com.miui.home:id/"
        fun card(name:String,missingHeader:Boolean=false)=N("android.widget.FrameLayout",label=name,kids=
            listOf(N("android.view.View",ns+"task_view_thumbnail"),
                if(missingHeader)null else N("android.widget.FrameLayout",ns+"task_view_header")))
        val ana=card("ANA Pocket,未加锁")
        val neighbor=card("手机管家,未加锁")
        val clipped=card("Tuffy的自动百宝箱,未加锁")
        fun frame(vararg c:N)=N("android.widget.FrameLayout",ns+"recents_view",kids=
            listOf(N("android.widget.ScrollView",kids=c.toList())))
        fun roles(n:N)=NativeRecentsSurface.readTaskRoles(n,{it.kids.size},{p,i->p.kids[i]},{it.kind},{it.id},{it.label}){p,v->v in p.kids}
        val before=roles(frame(clipped,neighbor,ana))
        assertEquals(3,before?.size)
        assertTrue(AdTaskReturnPolicy.exactOriginalCount(before))
        assertFalse(AdTaskReturnPolicy.exactOriginalCount(roles(frame(clipped,neighbor,ana,card("ANA Pocket,Locked")))))
        assertNull(roles(frame(clipped,card("ANA Pocket,未加锁",missingHeader=true))))
        assertTrue(NativeRecentsSurface.sameObservedRemoval(before,roles(frame(clipped,neighbor)),AdTaskReturnPolicy::possibleAnaCard))
        assertFalse(NativeRecentsSurface.sameObservedRemoval(before,roles(frame(neighbor)),AdTaskReturnPolicy::possibleAnaCard))
    }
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
