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

    @Test fun certifiedCloseConsumesBothEdgesOnlyOnPlatformEntry() {
        for(mode in 0..3) {
            val action=MBridgePlaybackPolicy.EndCardAction()
            val once=StandaloneAdsOnly.CloseOnce()
            var inputs=0
            var marks=0
            var verdict=MBridgePlaybackPolicy.CommonClose.NOT_THIS_TYPE
            val boom=if(mode==3)kotlinx.coroutines.CancellationException("cancel") else IllegalStateException("binder")
            fun request(admitted:Boolean=true,clear:Boolean=true,exactReads:Int=2)=once.send({true}){entered->
                var reads=0
                verdict=action.dispatchProtected({admitted},{++reads<=exactReads},{marks++;entered()}){check,atEdge->
                    check()&&ExistingUiInput.send({clear}){
                        atEdge(check){
                            inputs++
                            assertTrue(action.entered)
                            assertFalse(once.available())
                            if(mode>1)throw boom
                            mode==0
                        }
                    }
                }
                verdict==MBridgePlaybackPolicy.CommonClose.SENT
            }
            assertFalse(request(admitted=false))
            assertFalse(request(exactReads=0))
            assertFalse(request(clear=false))
            assertEquals(MBridgePlaybackPolicy.CommonClose.REFUSED,verdict)
            assertFalse(request(exactReads=1))
            assertEquals(MBridgePlaybackPolicy.CommonClose.REFUSED,verdict)
            assertFalse(action.entered)
            assertTrue(once.available())
            assertEquals(0,marks)
            assertEquals(0,inputs)
            val outcome=runCatching{request()}
            if(mode>1)assertSame(boom,outcome.exceptionOrNull()) else {
                assertEquals(mode==0,outcome.getOrThrow())
                assertEquals(if(mode==0)MBridgePlaybackPolicy.CommonClose.SENT else MBridgePlaybackPolicy.CommonClose.UNCERTAIN,verdict)
            }
            assertTrue(action.entered)
            assertFalse(once.available())
            assertFalse(request())
            assertEquals(MBridgePlaybackPolicy.CommonClose.REFUSED,
                action.dispatchProtected({true},{true},{error("remark")}){_,_->error("duplicate")})
            assertEquals(1,marks)
            assertEquals(1,inputs)
        }
    }

    @Test fun measuredCloseRejectsLateFocusLossBeforeBothMarkersAndDoesNotPollAfterEntry() {
        val sdk=StalledAdRestart.WatchSdk(29,MBridgePlaybackPolicy.REWARDED_PLAYER,1,2)
        val scene=StalledAdRestart.WatchEvidence(sdk,"frame")
        val action=MBridgePlaybackPolicy.EndCardAction()
        var focused=sdk
        var measuredCloseEntered=false
        var reads=0
        var inputs=0
        var recorded:StalledAdRestart.WatchEvidence?=null
        fun measuredSdk():StalledAdRestart.WatchSdk {
            check(!action.entered&&!measuredCloseEntered)
            reads++
            return focused
        }
        fun request(loseFocus:Boolean)=action.dispatchProtected({true},{measuredSdk()==sdk},{
            measuredCloseEntered=true
            if(scene.sdk==sdk)recorded=scene
        }){check,atEdge->
            check()&&ExistingUiInput.send({true}){
                if(loseFocus)focused=sdk.copy(window=30)
                atEdge(check){
                    assertTrue(action.entered&&measuredCloseEntered)
                    assertSame(scene,recorded)
                    inputs++
                    true
                }
            }
        }
        assertEquals(MBridgePlaybackPolicy.CommonClose.REFUSED,request(true))
        assertFalse(action.entered||measuredCloseEntered)
        assertNull(recorded)
        assertEquals(0,inputs)
        assertEquals(2,reads)
        focused=sdk
        assertEquals(MBridgePlaybackPolicy.CommonClose.SENT,request(false))
        assertEquals(MBridgePlaybackPolicy.CommonClose.REFUSED,request(false))
        assertEquals(1,inputs)
        assertEquals(4,reads)
    }
}
