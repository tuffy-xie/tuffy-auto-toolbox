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
        var passiveSystem=false
        var rev=1
        var panel=48505
        var fieldFailure:Stop?=null
        var inner:Focus?=null
        var failFinal=false
        var duringRead:()->Unit={}
        var afterPause:()->Unit={}
        fun run(frames:Int=24)=runBlocking {
            OrdinaryCardOpen.observe(owner={Unit},ownsExactUi={true},beforeEmit={Unit},
                send={_,boundary->boundary({true},{sends++;true})},
                observeAndBind={_,_->
                    OrdinaryPanelSettlement.await(frames,{live},{
                        if(pauses<missing)Focus(null,failure,passiveSystem) else Focus(panel)
                    },{!foreign},{rejected,opening->
                        reads++;duringRead()
                        inner?.let{opening?.invoke(it)}
                        if(fieldFailure!=null){rejected(fieldFailure!!);null}
                        else if(inner!=null)null else Detail(panel,rev)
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

    @Test fun passiveSystemCoverAtOpenRequiresTwoFreshFramesAndNeverRepeatsTheInput(){
        for(n in 1..2){
            val p=Probe().apply{missing=n;failure=Failure.SYSTEM_OVERLAP;passiveSystem=true}
            assertEquals(Detail(48505),p.run().binding)
            assertEquals(n+1,p.pauses);assertEquals(1,p.sends);assertEquals(2,p.reads);assertEquals(1,p.binds)
        }
        val p=Probe().apply{missing=3;failure=Failure.SYSTEM_OVERLAP;passiveSystem=true}
        assertEquals(OrdinaryCardOpen.Result.DISPATCHED_UNVERIFIED,p.run().result)
        assertEquals(2,p.pauses);assertEquals(0,p.reads);assertEquals(0,p.binds);assertEquals(1,p.sends)
        val q=Probe().apply{missing=3;failure=Failure.NO_ROOT}
        q.afterPause={q.failure=Failure.SYSTEM_OVERLAP;q.passiveSystem=true}
        assertNull(q.run().binding);assertEquals(2,q.pauses);assertEquals(0,q.reads)
    }
    @Test fun coveredAtFirstSurfaceAndRecheckConsumesOnlyTheExistingGapBudget(){
        fun probe(overlaps:Int)=Probe().apply{
            duringRead={
                inner=if(reads<=overlaps)Focus(null,Failure.SYSTEM_OVERLAP,true) else null
                if(inner!=null){missing=pauses+1;failure=Failure.SYSTEM_OVERLAP;passiveSystem=true}
            }
        }
        for(n in 1..2){
            val p=probe(n)
            assertNotNull(p.run().binding);assertEquals(1,p.sends);assertEquals(1,p.binds)
            assertEquals(n+2,p.reads);assertEquals(n+1,p.pauses)
        }
        val mixed=probe(2).apply{missing=1;failure=Failure.NO_ROOT}
        assertNull(mixed.run().binding);assertEquals(Stop.FOCUS,mixed.stop)
        assertEquals(1,mixed.sends);assertEquals(2,mixed.pauses);assertEquals(0,mixed.binds)
        val p=probe(3)
        assertNull(p.run().binding);assertEquals(2,p.pauses);assertEquals(0,p.binds)
        for(reason in listOf(Stop.TRANSITION,Stop.FIELDS,Stop.SURFACE)){
            val q=probe(1).apply{fieldFailure=reason}
            assertNull(q.run().binding);assertEquals(0,q.pauses);assertEquals(Stop.FOCUS,q.stop)
        }
        val r=probe(1).apply{foreign=true}
        assertNull(r.run().binding);assertEquals(0,r.pauses);assertEquals(0,r.binds)
    }
    @Test fun openingGapDoesNotSurviveFirstReadOrTransferToAnotherOwner(){
        fun covered()=Probe().apply{missing=1;failure=Failure.SYSTEM_OVERLAP;passiveSystem=true}
        val p=covered().apply{foreign=true}
        assertNull(p.run().binding);assertEquals(0,p.pauses);assertEquals(0,p.reads)
        val q=covered()
        q.afterPause={q.live=false}
        assertNull(q.run().binding);assertEquals(Stop.OWNER_OR_CLOCK,q.stop);assertEquals(0,q.reads)
        val r=covered().apply{missing=0;fieldFailure=Stop.FIELDS}
        r.duringRead={r.missing=1}
        assertNull(r.run().binding);assertEquals(Stop.FOCUS,r.stop);assertEquals(0,r.pauses)
        val s=covered().apply{missing=0}
        s.afterPause={s.missing=2}
        assertNull(s.run().binding);assertEquals(Stop.FOCUS,s.stop);assertEquals(1,s.reads);assertEquals(0,s.binds)
        val u=covered().apply{missing=0;failFinal=true}
        u.afterPause={if(u.pauses==1)u.duringRead={u.missing=2}}
        assertNull(u.run().binding);assertEquals(Stop.FOCUS,u.stop);assertEquals(1,u.binds);assertEquals(1,u.sends)
    }

    private fun loading(reason:Stop)=Probe().apply {
        failure=Failure.SYSTEM_OVERLAP;passiveSystem=true
        fieldFailure=reason;inner=Focus(panel)
    }

    @Test fun onlyProvenLoadingRetainsTheGapAtRecheckOrNextFrame(){
        for(reason in listOf(Stop.ORIGINAL_LIST,Stop.REPAINTED_LIST,Stop.LOADING_SHEET)){
            for(immediate in listOf(true,false)){
                val p=loading(reason)
                if(immediate)p.duringRead={if(p.reads==1)p.missing=1}
                p.afterPause={
                    if(!immediate&&p.pauses==1)p.missing=2
                    p.inner=null;p.fieldFailure=null
                    if(reason!=Stop.LOADING_SHEET)p.panel=48506
                }
                assertNotNull(p.run().binding)
                assertEquals(3,p.reads);assertEquals(1,p.binds);assertEquals(1,p.sends)
            }
        }
    }
    @Test fun loadingNeverConfersOwnershipOrBindsAnotherSheet(){
        for(conflict in listOf("inner","foreign","changed","otherOverlay","cancel")){
            val p=loading(Stop.LOADING_SHEET)
            if(conflict=="inner")p.inner=Focus(p.panel+1)
            if(conflict=="foreign")p.foreign=true
            if(conflict=="otherOverlay")p.passiveSystem=false
            p.duringRead={if(p.reads==1)p.missing=1}
            p.afterPause={
                p.inner=null;p.fieldFailure=null
                if(conflict=="changed")p.panel++
                if(conflict=="cancel")p.live=false
            }
            assertNull(conflict,p.run().binding)
            assertEquals(1,p.reads);assertEquals(0,p.binds);assertEquals(1,p.sends)
        }
    }
    @Test fun loadingSharesGapBudgetAndCannotReopenItAfterAnyDetailOrRejection(){
        val a=loading(Stop.ORIGINAL_LIST).apply{missing=1;failure=Failure.NO_ROOT}
        a.afterPause={a.failure=Failure.SYSTEM_OVERLAP}
        a.duringRead={a.missing=4}
        assertNull(a.run().binding);assertEquals(2,a.pauses);assertEquals(1,a.sends)
        for(prior in listOf(null,Stop.FIELDS,Stop.TRANSITION,Stop.SURFACE)){
            val p=Probe().apply{failure=Failure.SYSTEM_OVERLAP;passiveSystem=true;fieldFailure=prior}
            p.afterPause={p.fieldFailure=Stop.LOADING_SHEET;p.inner=Focus(p.panel)}
            p.duringRead={if(p.reads==2)p.missing=2}
            assertNull(p.run().binding);assertEquals(Stop.FOCUS,p.stop)
            assertEquals(2,p.reads);assertEquals(0,p.binds);assertEquals(1,p.sends)
        }
    }
}
