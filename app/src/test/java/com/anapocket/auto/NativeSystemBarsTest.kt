package com.anapocket.auto

import com.anapocket.auto.NativeSystemBars.Block
import com.anapocket.auto.NativeSystemBars.Box
import com.anapocket.auto.NativeSystemBars.Frame
import com.anapocket.auto.NativeSystemBars.Proof
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NativeSystemBarsTest {
    // Reconstruct different observations. This is not a simultaneous 13:18 screenshot.
    private val full=Box(0,0,720,1650)
    private val frame=Frame(full,49,94)
    private val nav=Box(0,1556,720,1650)
    private val status=Box(0,0,720,49)
    private val row=Box(0,523,720,803)
    private val sys="com.android.systemui"
    private fun Proof.read(r:Box)=check(r,sys,true,true)

    @Test fun onlyTodayRoutineInSameNativeActivityCanUseTheProof(){
        val day="2026-12-13"
        val event=ForegroundActivityEvent(MaxBoostDialogPolicy.ACTIVITY,StartupPolicy.ANA,42,9,123)
        assertTrue(NativeSystemBars.scope("RT1",day,day,false,event,42))
        for(id in listOf("FX1","AD1","TM1","CH1",""))
            assertFalse(NativeSystemBars.scope(id,day,day,false,event,42))
        assertFalse(NativeSystemBars.scope("RT1",day,day,true,event,42))
        assertFalse(NativeSystemBars.scope("RT1",day,"2026-12-14",false,event,42))
        for(e in listOf(null,event.copy(window=43),event.copy(component="android.app.AlertDialog"),
                event.copy(component="AdActivity"),event.copy(pkg="other")))
            assertFalse(NativeSystemBars.scope("RT1",day,day,false,e,42))
    }
    @Test fun noExemptionForOtherLayersOrDisplays(){
        fun valid(type:Int=3,active:Boolean=false,focused:Boolean=false,layer:Int=1,display:Int=0,app:Int=0)=
            NativeSystemBars.systemLayer(type,active,focused,layer,0,display,app)
        assertTrue(valid())
        for(t in listOf(1,2,4,5,6))assertFalse(valid(type=t))
        assertFalse(valid(active=true))
        assertFalse(valid(focused=true))
        assertFalse(valid(layer=0))
        assertFalse(valid(display=1))
        assertFalse(valid(app=1))
        assertFalse(valid(display=1,app=1))
    }

    @Test fun historicalFullScreenRejectsEitherBarButNativeRowClearsBothOrders(){
        assertEquals(FixedHomeGate.Why.SYSTEM_BLOCKS_WORKSPACE,
            FixedHomeGate.obstruction(FixedHomeGate.Layer.SYSTEM,false,true,true,true))
        for(order in listOf(listOf(nav,status),listOf(status,nav))){
            val p=Proof(frame,row)
            order.forEach{assertNull(p.read(it))}
            assertEquals(Block.DUPLICATE,p.read(order.first()))
        }
    }
    @Test fun neverAcceptOtherSurfacesOrUnknownGeometry(){
        for(r in listOf(full,row,status.copy(bottom=50),nav.copy(top=1557),status.copy(right=719),
                status.copy(bottom=0),Box(0,49,720,98),Box(0,0,720,350))){
            assertEquals(Block.NOT_BAR,Proof(frame,row).read(r))
        }
        for(owner in listOf(null,"android","com.android.systemui.other"))
            assertEquals(Block.NOT_SYSTEM_UI,Proof(frame,row).check(nav,owner,true,true))
        assertEquals(Block.NOT_SYSTEM_UI,Proof(frame,row).check(nav,sys,false,true))
        assertEquals(Block.NOT_BAR,Proof(frame,row).check(nav,sys,true,false))
        assertEquals(Block.NOT_BAR,Proof(Frame(full,0,0),row).read(nav))
        assertEquals(Block.NOT_BAR,Proof(Frame(full,350,94),row).read(status.copy(bottom=350)))
        assertEquals(Block.NOT_BAR,Proof(Frame(full.copy(right=1080),49,94),row).read(status))
    }
    @Test fun requireWholeClickableParentInContentNotJustItsCenter(){
        assertFalse(frame.contains(Box(360,1600,361,1601)))
        assertFalse(frame.contains(Box(360,48,361,49)))
        assertTrue(frame.contains(Box(360,1555,361,1556)))
        for(r in listOf(row.copy(top=48),row.copy(bottom=1557),row.copy(left=-1),
                row.copy(right=721),row.copy(bottom=row.top))){
            assertEquals(Block.TARGET_OVERLAP,Proof(frame,r).read(nav))
        }
        assertNull(Proof(frame,Box(0,49,720,1556)).read(status))
        assertNull(Proof(Frame(Box(0,0,1080,2200),86,108),row).read(Box(0,2092,1080,2200)))
    }
    @Test fun noSendWhenAnAdditionalSurfaceAppearsAtTheLastCheck()=runBlocking {
        for(extra in listOf(null,full,status,Box(0,80,720,300))){
            var sent=0
            fun visible(late:Boolean):Boolean {
                val proof=Proof(frame,row)
                return proof.read(status)==null&&proof.read(nav)==null&&(!late||extra==null||proof.read(extra)==null)
            }
            val result=OrdinaryCardOpen.observe(owner={Unit},ownsExactUi={visible(false)},beforeEmit={Unit},
                send={_,boundary->boundary({visible(true)},{sent++;true})},
                observeAndBind={_,_->"offline-only"},audit={})
            assertEquals(if(extra==null)1 else 0,sent)
            if(extra!=null)assertTrue(result.result.provesNoCardInput())
        }
    }
    @Test fun rejectionDetailsAreOnlyBoundedTags(){
        val s=OrdinaryOpenRejectionDiagnostics.Sample(OrdinaryOpenRejectionDiagnostics.Gate.FOCUSED_WINDOW_NOT_OWNED,
            focusFailure=FocusedOwnedWindow.Failure.SYSTEM_OVERLAP,barBlock=Block.NOT_BAR)
        assertTrue(s.fields(OrdinaryOpenRejectionDiagnostics.Stage.INITIAL,Cat.WALK)
            .endsWith("focus_gate=SYSTEM_OVERLAP bar_check=NOT_BAR"))
    }
}
