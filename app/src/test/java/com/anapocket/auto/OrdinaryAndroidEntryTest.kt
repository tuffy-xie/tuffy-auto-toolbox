package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

class OrdinaryAndroidEntryTest {
    data class Fake(val component:String?)
    @Test fun sameOfficialResolverSuppliesBothCallersWithoutStartingAnything(){
        val x=Fake(StartupPolicy.ANA);val modes=mutableListOf<OrdinaryAndroidEntry.Launch>();var reads=0
        for(m in OrdinaryAndroidEntry.Launch.values()){
            assertSame(x,OrdinaryAndroidEntry.prepare(m,{reads++;x},{it.component}){_,mode->modes+=mode})
        }
        assertEquals(2,reads);assertEquals(OrdinaryAndroidEntry.Launch.values().toList(),modes)
    }
    @Test fun fixedNeverBorrowsOriginalBroaderResolverOrFlags(){
        for(pkg in listOf(null,"external")){
            var flags=0
            assertNull(OrdinaryAndroidEntry.prepare(OrdinaryAndroidEntry.Launch.VERIFIED_FIXED,{Fake(pkg)},{it.component}){_,_->flags++})
            assertEquals(0,flags)
        }
    }
    @Test fun noLaunchIntentNeverSelectsDifferentPackage(){
        for(m in OrdinaryAndroidEntry.Launch.values()){
            var prepare=0
            assertNull(OrdinaryAndroidEntry.prepare<Fake>(m,{null},{error("no component")}){_,_->prepare++})
            assertEquals(0,prepare)
        }
    }
}
