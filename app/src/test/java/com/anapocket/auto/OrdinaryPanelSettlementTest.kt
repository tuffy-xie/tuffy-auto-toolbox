package com.anapocket.auto

import com.anapocket.auto.FocusedOwnedWindow.Failure
import com.anapocket.auto.OrdinaryPanelSettlement.Focus
import com.anapocket.auto.OrdinaryPanelSettlement.Stop
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OrdinaryPanelSettlementTest {
    private data class Detail(val window:Int,val revision:Int=1)
    private class Probe {
        var sends=0
        var reads=0
        var binds=0
        var pauses=0
        var stop:Stop?=null
        var live=true
        var foreign=false
        var failure:Failure?=null
        var missing=0
        var rev=1
        var panel=48505
        var fieldFailure:Stop?=null
        var failFinal=false
        var duringRead:()->Unit={}
        var afterPause:()->Unit={}
        fun run(frames:Int=24)=runBlocking {
            OrdinaryCardOpen.observe(owner={Unit},ownsExactUi={true},beforeEmit={Unit},
                send={_,boundary->boundary({true},{sends++;true})},
                observeAndBind={_,_->
                    OrdinaryPanelSettlement.await(frames,{live},{
                        if(pauses<missing)Focus(null,failure) else Focus(panel)
                    },{!foreign},{rejected->
                        reads++;duringRead()
                        if(fieldFailure!=null){rejected(fieldFailure!!);null}else Detail(panel,rev)
                    },{it.window},{d->binds++;if(failFinal&&binds==1)null else d},
                    {reason,_->stop=reason},{pauses++;afterPause()})
                },audit={})
        }
    }
    @Test fun transientMissingFocusThenTwoMatchingFramesOneListAction(){
        for(reason in listOf(Failure.NO_ROOT,Failure.ROOT_NOT_VISIBLE,Failure.FOCUS_WINDOW_NOT_OWNED)){
            val p=Probe().apply{missing=1;failure=reason}
            assertEquals(OrdinaryCardOpen.Result.BOUND,p.run().result)
            assertEquals(1,p.sends);assertEquals(2,p.reads);assertEquals(1,p.binds)
        }
    }
    @Test fun noTransientAuthorityForOtherFocusFailuresOrForeignEvidence(){
        for(reason in Failure.values().filterNot{OrdinaryPanelSettlement.transient(it)}){
            val p=Probe().apply{missing=1;failure=reason}
            assertEquals(OrdinaryCardOpen.Result.DISPATCHED_UNVERIFIED,p.run().result)
            assertEquals(0,p.pauses);assertEquals(0,p.binds);assertEquals(1,p.sends)
        }
        val p=Probe().apply{missing=1;failure=Failure.NO_ROOT;foreign=true}
        assertNull(p.run().binding);assertEquals(0,p.pauses);assertEquals(0,p.reads)
    }
    @Test fun neverReuseAFrameFromBeforeTheGap(){
        val p=Probe()
        p.afterPause={if(p.pauses==1){p.failure=Failure.NO_ROOT;p.missing=2}}
        assertEquals(Detail(48505),p.run().binding)
        assertEquals(3,p.reads);assertEquals(3,p.pauses);assertEquals(1,p.sends)
    }
    @Test fun changedFinalReadNeedsAnotherFullPairAndNoNewInput(){
        val p=Probe().apply{failFinal=true}
        p.afterPause={if(p.binds==1)p.rev=2}
        assertEquals(Detail(48505,2),p.run().binding)
        assertEquals(4,p.reads);assertEquals(2,p.binds);assertEquals(1,p.sends)
    }
    @Test fun doNotCountAWindowTransitionInsideTheFirstRead(){
        val p=Probe()
        p.duringRead={if(p.reads==1)p.panel++}
        assertEquals(Detail(48506),p.run().binding)
        assertEquals(3,p.reads);assertEquals(1,p.binds)
    }
    @Test fun failedReadRechecksOwnershipAndRejectsAnInterveningOverlay(){
        val p=Probe().apply{fieldFailure=Stop.FIELDS}
        p.duringRead={p.missing=1;p.failure=Failure.SYSTEM_OVERLAP}
        assertNull(p.run().binding);assertEquals(Stop.FOCUS,p.stop);assertEquals(0,p.pauses)
        val q=Probe().apply{fieldFailure=Stop.SURFACE}
        q.duringRead={q.live=false}
        assertNull(q.run().binding);assertEquals(Stop.OWNER_OR_CLOCK,q.stop);assertEquals(0,q.pauses)
    }
    @Test fun noRebindingAnotherPanelOrOwnerAfterFinalCheck(){
        val q=Probe().apply{failFinal=true}
        q.afterPause={if(q.binds==1)q.panel++}
        assertNull(q.run().binding);assertEquals(Stop.WINDOW_CHANGED,q.stop);assertEquals(1,q.sends)
        val p=Probe().apply{missing=1;failure=Failure.NO_ROOT}
        p.afterPause={p.live=false}
        assertNull(p.run().binding);assertEquals(Stop.OWNER_OR_CLOCK,p.stop);assertEquals(0,p.reads)
    }
    @Test fun absenceOfTransitionOrIdentityNeverBecomesAnApproval(){
        for(n in listOf(14,24))for(reason in listOf(Stop.TRANSITION,Stop.FIELDS,Stop.SURFACE)){
            val p=Probe().apply{fieldFailure=reason}
            assertNull(p.run(n).binding)
            assertEquals(reason,p.stop);assertEquals(n,p.reads);assertEquals(n-1,p.pauses)
            assertEquals(0,p.binds);assertEquals(1,p.sends)
        }
        val p=Probe().apply{missing=9;failure=Failure.NO_ROOT}
        assertNull(p.run().binding);assertEquals(2,p.pauses);assertEquals(0,p.binds)
    }
}
