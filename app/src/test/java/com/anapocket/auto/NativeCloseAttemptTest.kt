package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

class NativeCloseAttemptTest {
    @Test fun deniedFinalInputFenceDoesNotUseUpTheClose() {
        val once=StandaloneAdsOnly.CloseOnce()
        var inputs=0
        val result=once.send({true}){
            ExistingUiInput.send({false}){inputs++;true}
        }
        assertFalse(result)
        assertEquals(0,inputs)
        assertTrue("no platform input must not consume this close", once.available())
    }

    @Test fun anUnsentActionCanBeRecheckedButAnEnteredOneCannotBeRepeated() {
        for(mode in 0..3) {
            val once=StandaloneAdsOnly.CloseOnce()
            var inputs=0
            val boom=if(mode==3)kotlinx.coroutines.CancellationException("cancel") else IllegalStateException("binder")
            fun request(owned:Boolean,clear:Boolean,exact:Boolean)=once.send({owned}){entered->
                ExistingUiInput.send({clear}){
                    if(!exact)false else {
                        entered()
                        inputs++
                        assertFalse(once.available())
                        if(mode>1)throw boom
                        mode==0
                    }
                }
            }
            assertFalse(request(false,true,true))
            assertFalse(request(true,false,true))
            assertFalse(request(true,true,false))
            assertEquals(0,inputs)
            assertTrue(once.available())
            val outcome=runCatching{request(true,true,true)}
            if(mode>1)assertSame(boom,outcome.exceptionOrNull())
            else assertEquals(mode==0,outcome.getOrThrow())
            assertFalse(once.available())
            assertFalse(request(true,true,true))
            assertEquals(1,inputs)
        }
    }
}
