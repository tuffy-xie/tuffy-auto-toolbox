package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test
class OrdinarySlotWakeTest{
    @Test fun sharedNonCredentialSlotMayAskSystemButNoBusyCredentialProfileOrAlreadyOnEpisodeMayStart(){
        val f=OrdinarySlotWake.Facts(true,false,false,false,true,false)
        assertEquals(OrdinarySlotWake.Why.OK,OrdinarySlotWake.admit(f))
        for(bad in listOf(f.copy(owner=false),f.copy(busy=true),f.copy(credentials=true),f.copy(screenOn=true),f.copy(userUnlocked=false),f.copy(managed=true)))
            assertNotEquals(OrdinarySlotWake.Why.OK,OrdinarySlotWake.admit(bad))
    }
}
