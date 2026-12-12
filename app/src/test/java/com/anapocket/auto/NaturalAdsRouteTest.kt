package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

class NaturalAdsRouteTest {
    private val earn=NaturalAdsRoute.Control.EARN
    private val adTab=NaturalAdsRoute.Control.ADS

    @Test fun nativeHomeEarnThenFreshOwnedAdsNeverReturnsToEarn() {
        val route=NaturalAdsRoute()
        val sent=mutableListOf<NaturalAdsRoute.Control>()
        fun choice(generation:Long,hasAd:Boolean,hasHome:Boolean)=route.next(
            38,generation,{if(hasAd)"original ad tab" else null},{if(hasHome)38 else null},{"original home earn"})
        fun click(role:NaturalAdsRoute.Control,generation:Long)=route.dispatch(role,38,generation){sent.add(role);true}
        assertNull(choice(10,false,false))
        assertEquals(earn,choice(10,false,true)?.first)
        assertTrue(click(earn,10))
        assertNull(choice(10,true,true))
        assertNull(choice(11,false,true))
        assertEquals(adTab,choice(12,true,true)?.first)
        assertTrue(click(adTab,12))
        assertTrue(route.sentControl)
        assertNull(choice(13,true,true))
        assertNull(choice(14,false,true))
        assertFalse(click(earn,14))
        assertEquals(listOf(earn,adTab),sent)
    }

    @Test fun exactExistingEarnAdsRoleDoesNotPressEarnAgain() {
        val route=NaturalAdsRoute()
        val role=route.next(38,7,{"observed native ads role"},{error("no need to prove the Home/list origin")},{error("no return from authenticated Earn")})!!
        assertEquals(adTab,role.first)
        assertTrue(route.dispatch(role.first,38,7){true})
        assertNull(route.next(38,8,{error("only observe the official pane now")},{error("never fall back")},{error("no home earn")}))
    }

    @Test fun nativeSelectedAdsWinsAgainstSimultaneousClickableGroupAtEntryAndAfterEarn() {
        for(afterEarn in listOf(false,true)){
            val route=NaturalAdsRoute()
            if(afterEarn)assertTrue(route.dispatch(earn,38,8){true})
            var clickableReads=0
            assertNull(route.next(38,9,{clickableReads++;"old clickable Ads group still visible"},
                {error("selected tab must stay put")},{error("must not return to Earn")},{true}))
            assertEquals(0,clickableReads)
            assertTrue(route.waitingForPane)
            assertEquals(afterEarn,route.sentControl)
            assertTrue(route.acceptsWindow(38))
            assertFalse(route.acceptsWindow(39))
            assertNull(route.next(38,10,{error("old ads control must not be replayed")},{error("no home fallback")},{error("no Earn")}))
        }
    }

    @Test fun alreadySelectedAdsWithLoadingCounterNeverPressesAnotherTab() {
        val route=NaturalAdsRoute()
        assertNull(route.next(38,9,{null},{error("selected tab must stay put")},{error("must not return to Earn")},{true}))
        assertTrue(route.waitingForPane)
        assertFalse(route.sentControl)
        assertTrue(route.acceptsWindow(38))
        assertFalse(route.acceptsWindow(39))
        assertNull(route.next(38,10,{error("old ads control must not be replayed")},{error("no home fallback")},{error("no Earn")}))
    }

    @Test fun certifiedNativeListMustOwnSameWindowThroughEarnAdsAndOfficialPane() {
        val route=NaturalAdsRoute()
        val window=38
        val replacement=39
        var inputs=0
        assertNull(route.next(window,31,{null},{replacement},{error("different native list window cannot provide Earn")}))
        val fromRealList=route.next(window,31,{null},{window},{"certified original native list Earn"})!!
        assertEquals(earn,fromRealList.first)
        assertTrue(route.dispatch(fromRealList.first,window,31){inputs++;true})
        assertNull(route.next(replacement,34,{"new same-package Ads"},{replacement},{"new same-package Earn"}))
        assertFalse(route.dispatch(adTab,replacement,34){inputs++;true})
        assertFalse(route.acceptsWindow(replacement))
        val newer=route.next(window,34,{"verified Ads on original native window"},{error("Earn already dispatched")},{error("no backward click")})!!
        assertEquals(adTab,newer.first)
        assertTrue(route.dispatch(newer.first,window,34){inputs++;true})
        assertTrue(route.acceptsWindow(window))
        assertFalse(route.acceptsWindow(replacement))
        assertEquals(2,inputs)
    }

    @Test fun falseAndThrownSemanticResultsNeverTryAnotherRole() {
        for(throwAtEdge in listOf(false,true)){
            val route=NaturalAdsRoute()
            var inputs=0
            val result=runCatching{route.dispatch(adTab,38,7){inputs++;if(throwAtEdge)error("framework uncertain");false}}
            if(throwAtEdge)assertTrue(result.isFailure) else assertFalse(result.getOrThrow())
            assertFalse(route.sentControl)
            assertNull(route.next(38,8,{error("no role re-read after uncertainty")},{error("no fallback")},{error("no Earn")}))
            assertFalse(route.dispatch(earn,38,8){inputs++;true})
            assertEquals(1,inputs)
        }
    }
}
