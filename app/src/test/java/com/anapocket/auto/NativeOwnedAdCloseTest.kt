package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

class NativeOwnedAdCloseTest {
    private val P=NativeOwnedAdClose
    @Test fun sameExactCloseRoleIsSharedWithoutMergingNativeAndWebOrCreative(){
        val prefix=StartupPolicy.ANA+":id/"
        val mb=prefix+"mbridge_full_iv_close";val fy=prefix+"ia_clickable_close_button"
        assertEquals(NativeOwnedAdClose.Family.MBRIDGE to mb,P.unique(listOf("m-playable-skip",mb)){it})
        assertEquals(NativeOwnedAdClose.Family.FYBER to fy,P.unique(listOf("creative_cta",fy)){it})
        assertNull(P.unique(listOf(mb,mb)){it});assertNull(P.unique(listOf(fy,mb)){it})
        assertNull(P.unique(listOf("close","wrong.pkg:id/mbridge_full_iv_close","creative_cta")){it})
        fun match(f:NativeOwnedAdClose.Family,host:String,owned:Boolean=true,label:String="",
            clickable:Boolean=true,action:Boolean=true,nested:Boolean=true,warning:Boolean=false)=
            P.eligible(f,host,owned,label,clickable,action,true,nested,warning)
        val m=NativeOwnedAdClose.Family.MBRIDGE
        val f=NativeOwnedAdClose.Family.FYBER
        val mHost=MBridgePlaybackPolicy.REWARDED_PLAYER
        val fHost="com.fyber.inneractive.sdk.activities.InneractiveFullscreenAdActivity"
        assertTrue(match(m,mHost));assertTrue(match(f,fHost))
        assertFalse(match(f,mHost));assertFalse(match(m,"unrelated.activity"))
        assertFalse(match(m,mHost,owned=false));assertFalse(match(m,mHost,warning=true))
        assertFalse(match(m,mHost,action=false));assertFalse(match(f,fHost,nested=false))
        assertFalse(match(f,fHost,label="Install"))
    }
}
