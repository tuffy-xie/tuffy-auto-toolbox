package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test

class TodayWrappedCardControlTest {
    private class Tree(
        val owner:Map<Int,Int> = mapOf(2 to 1,3 to 2,4 to 3,5 to 3),
        val children:Map<Int,List<Int>> = mapOf(1 to listOf(2),2 to listOf(3),3 to listOf(4,5)),
        val titles:Set<Int> = setOf(4),
        val periods:Set<Int> = setOf(5),
        val possibleClick:Set<Int> = setOf(2),
        val native:Set<Int> = setOf(2,3,4,5),
        val unreadable:Set<Int> = emptySet(),
        val advertised:Boolean = true,
        val staleList:Boolean=false
    ) {
        fun action()=CardOwnershipPolicy.readWrappedTodayAction{
            CardOwnershipPolicy.singleWrappedTodayAction(4,5,3,1,owner::get,
                {list,row->
                    if(staleList)error("native mounted list disappeared before input")
                    val refs=children[list].orEmpty()
                    CardOwnershipPolicy.uniquelyMounted(row,refs.size,refs::get)
                },
                {if(it in unreadable)null else children[it].orEmpty()},native::contains,titles::contains,periods::contains,
                possibleClick::contains,{it==2&&it in possibleClick&&advertised})
        }
    }

    @Test fun trustedDirectNativeSameRowDoesNotNeedTheTransparentBodyClickableAndUsesOneRealEdge()=runBlocking {
        val tree=Tree()
        assertNull(CardOwnershipPolicy.exactAction(4,3){it==2})
        assertEquals(3,CardOwnershipPolicy.exactAction(4,3){it==3})
        var emitted=0
        val ctx=Any()
        val result=OrdinaryCardOpen.observe(owner={ctx},ownsExactUi={tree.action()==2},
            beforeEmit={OrdinaryCardOpen.Edge(8,9L,10L,0L,11L,12L,"same service")},send={_,boundary->boundary({tree.action()==2},{emitted++;true})},
            observeAndBind={_,_->"same exact mounted details"},audit={})
        assertEquals(1,emitted)
        assertEquals(OrdinaryCardOpen.Result.BOUND,result.result)
        assertEquals("same exact mounted details",result.binding)
    }

    @Test fun anotherControlAppearingBeforeRealEmitKeepsItAtZeroInput()=runBlocking {
        var tree=Tree()
        var emitted=0
        val ctx=Any()
        assertEquals(2,tree.action())
        val result=OrdinaryCardOpen.observe(owner={ctx},ownsExactUi={tree.action()==2},
            beforeEmit={OrdinaryCardOpen.Edge(8,9L,10L,0L,11L,12L,"same service")},
            send={_,boundary->
                tree=Tree(possibleClick=setOf(2,4))
                boundary({tree.action()==2},{emitted++;true})
            },
            observeAndBind={_,_->assertEquals(0,emitted);"must not be bound"},audit={})
        assertTrue(result.result.provesNoCardInput())
        assertEquals(0,emitted)
    }

    @Test fun staleParentOrPeriodFromASiblingCannotProduceAPhysicalInput()=runBlocking {
        val shape=mapOf(1 to listOf(2),2 to listOf(3),3 to listOf(4,5))
        assertEquals(2,Tree(children=shape+(1 to listOf(7,2,8))).action())
        val refs=(100..220).toList()+2+(221..235)
        assertEquals(2,Tree(children=shape+(1 to refs)).action())
        val inaccessible=refs.map{it.takeIf{x->x%2==0}}.toMutableList()
        assertTrue(CardOwnershipPolicy.uniquelyMounted(2,inaccessible.size,inaccessible::get))
        inaccessible.add(2)
        assertFalse(CardOwnershipPolicy.uniquelyMounted(2,inaccessible.size,inaccessible::get))
        assertFalse(CardOwnershipPolicy.uniquelyMounted(2,2001){error("beyond the supported frame; do not probe")})
        val orphan=Tree(children=shape+(1 to listOf(7)))
        val doubleMount=Tree(children=shape+(1 to listOf(2,2)))
        val outsideField=Tree(owner=mapOf(2 to 1,3 to 2,4 to 3,5 to 2),
            children=mapOf(1 to listOf(2),2 to listOf(3,5),3 to listOf(4)))
        val unreadableNative=Tree(staleList=true)
        try{
            CardOwnershipPolicy.readWrappedTodayAction<Int>{throw kotlinx.coroutines.CancellationException("stopped")}
            fail("cancellation should not be interpreted as a missing native node")
        }catch(e:kotlinx.coroutines.CancellationException){assertEquals("stopped",e.message)}
        for(tree in listOf(orphan,doubleMount,outsideField,unreadableNative)){
            assertNull(tree.action())
            var physicalCalls=0
            val opened=OrdinaryCardOpen.observe(owner={Unit},ownsExactUi={tree.action()==2},beforeEmit={Unit},
                send={_,boundary->boundary({tree.action()==2},{physicalCalls++;true})},
                observeAndBind={_,_->"must not observe as an opened card"},audit={})
            assertEquals(0,physicalCalls)
            assertNull(opened.binding)
            assertTrue(opened.result.provesNoCardInput())
        }
    }

    @Test fun historicalDailyLabelsStillResolveOnlyTheirOwnNativeRow() {
        for(card in listOf(OrdinaryCardOpen.Card("2026-12-10",Cat.CAR,"車、電車、モノレールで5km移動しよう！",5000),
            OrdinaryCardOpen.Card("2026-12-11",Cat.WALK,"徒歩で2km移動しよう！",2000),
            OrdinaryCardOpen.Card("2026-12-12",Cat.WALK,"徒歩で500m移動しよう！",500))){
            val period=card.day.replace('-','/')+"まで"
            fun find(expected:OrdinaryCardOpen.Card,ids:List<Int>)=
                OrdinaryCardOpen.uniqueTodayTarget(expected,ids,{card.title},{period})
            assertEquals(4,find(card,listOf(4)))
            assertNull(find(card,listOf(4,6)))
            assertNull(find(card.copy(day="2026-12-13"),listOf(4)))
            assertNull(find(card.copy(category=Cat.BIKE),listOf(4)))
            assertNull(find(card.copy(meters=10000),listOf(4)))
            assertEquals(2,Tree().action())
            assertNull(Tree(possibleClick=setOf(2,3)).action())
        }
    }

    @Test fun refusedInitialOverlapCanOnlyReturnToTheSameFreshStableList()=runBlocking {
        val noInput=OrdinaryCardOpen.Result.REFUSED_BEFORE_INPUT
        for(scene in listOf("clear","otherWindow","lostOwner","unstable","uncertain","expired")){
            var now=0L;var live=true;var reads=0
            val gate=OrdinaryCardOpen.InitialFocus{now}
            val attempt=gate.open<Unit>{f->
                assertNull(f.initial<Unit>({live},{},48303){head->
                    reads++;head(FocusedOwnedWindow.Failure.SYSTEM_OVERLAP);null
                })
                OrdinaryCardOpen.Outcome(noInput)
            }
            assertEquals(2,reads)
            assertTrue(gate.awaitingList())
            if(scene=="expired")now=20_000L
            val result=if(scene=="uncertain")OrdinaryCardOpen.Result.DISPATCH_RESULT_UNKNOWN else attempt.result
            val list=gate.verifyList(result,{live},{if(scene=="otherWindow")48304 else 48303}){check->
                assertTrue(check())
                if(scene=="lostOwner")live=false
                if(scene=="unstable")null else 48303
            }
            assertEquals(scene,scene=="clear",list)
            assertFalse(gate.verifyList(noInput,{true},{48303}){error("spent")})
            assertEquals(when(scene){
                "clear"->CardStep.NO_CARD_INPUT
                "uncertain"->CardStep.CARD_INPUT_UNCERTAIN_STOP
                else->CardStep.NO_CARD_INPUT_STOP
            },todayCardOpenStep(result,list))
        }
        val stop=OrdinaryCardOpen.listStop()
        assertTrue(OrdinaryCardOpen.stoppedAtList(stop))
        assertFalse(stop.continueRun)
        assertFalse(NativeResumeEpisode.held(stop))
        assertFalse(OrdinaryCardOpen.stoppedAtList(NativeResumeEpisode.hold()))
    }

    private enum class Scene { CLEAR, TRANSIENT, PERSISTENT, UNKNOWN, LATE_FOCUS, CHANGED_CARD,
        STALE_RUN, STALE_GENERATION, CHANGED_WINDOW, STOP, FINAL_MISMATCH, TIMEOUT_WAIT, TIMEOUT_EDGE,
        FALSE, THROW, TIMEOUT_AFTER }

    private suspend fun scenario(scene:Scene):OrdinaryCardOpen.Result {
        var reads=0;var refreshed=0;var sent=0;var now=0L;var checks=0
        val tree=Tree()
        val target=OrdinaryCardOpen.Card("2026-12-12",Cat.WALK,"Walk 5km",5000)
        val timeout=when(scene){Scene.TIMEOUT_WAIT->120L;Scene.TIMEOUT_AFTER->850L;else->20_000L}
        val result=OrdinaryCardOpen.InitialFocus(timeout){now}.open<String>{focus->
            val exact=focus.initial(stillCurrent={
                ++checks==1||scene !in setOf(Scene.STALE_RUN,Scene.STALE_GENERATION,Scene.STOP)
            },refresh={refreshed++}){head->
                ++reads
                when {
                    scene==Scene.UNKNOWN->{head(FocusedOwnedWindow.Failure.OVERLAP_UNKNOWN);null}
                    scene==Scene.LATE_FOCUS->null // tail failure cannot signal the first-check callback
                    scene==Scene.PERSISTENT||reads==1&&scene!=Scene.CLEAR->{
                        head(FocusedOwnedWindow.Failure.SYSTEM_OVERLAP);null
                    }
                    scene==Scene.CHANGED_WINDOW->{head(FocusedOwnedWindow.Failure.OWNED_DIFFERENT_WINDOW);null}
                    else->{
                        val current=if(scene==Scene.CHANGED_CARD)target.copy(meters=4000) else target
                        tree.action()?.takeIf{OrdinaryCardOpen.matches(target,current)}
                    }
                }
            }?:return@open OrdinaryCardOpen.Outcome(OrdinaryCardOpen.Result.REFUSED_BEFORE_INPUT)
            OrdinaryCardOpen.observe(owner={Unit},ownsExactUi={tree.action()==exact},
                beforeEmit={if(scene==Scene.TIMEOUT_EDGE)now=20_000L;Unit},
                send={_,boundary->boundary({scene!=Scene.FINAL_MISMATCH&&tree.action()==exact}){
                    focus.emit{sent++;if(scene==Scene.THROW)error("unreturned");scene!=Scene.FALSE}
                }},observeAndBind={_,_->if(scene==Scene.TIMEOUT_AFTER)awaitCancellation();"bound"},audit={})
        }
        val once=scene in setOf(Scene.CLEAR,Scene.TRANSIENT,Scene.FALSE,Scene.THROW,Scene.TIMEOUT_AFTER)
        assertEquals(scene.name,if(once)1 else 0,sent)
        assertEquals(scene.name,if(scene in setOf(Scene.CLEAR,Scene.UNKNOWN,Scene.LATE_FOCUS,Scene.STALE_RUN,
            Scene.STALE_GENERATION,Scene.STOP,Scene.TIMEOUT_WAIT))0 else 1,refreshed)
        assertEquals(scene.name,1+refreshed,reads)
        return result.result
    }

    @Test fun onlyTransientHeadOverlapMayReachOneFreshBoundEdge()=runBlocking {
        for(s in listOf(Scene.CLEAR,Scene.TRANSIENT))assertEquals(OrdinaryCardOpen.Result.BOUND,scenario(s))
    }

    @Test fun rejectedOrExpiredReadsSpendNothingAndCannotProveEmpty()=runBlocking {
        for(s in listOf(Scene.PERSISTENT,Scene.UNKNOWN,Scene.LATE_FOCUS,Scene.CHANGED_CARD,Scene.CHANGED_WINDOW,
            Scene.STALE_RUN,Scene.STALE_GENERATION,Scene.STOP,Scene.FINAL_MISMATCH,Scene.TIMEOUT_WAIT,Scene.TIMEOUT_EDGE)){
            val actual=mutableSetOf<String>()
            val r=ColumnSweepRunner<String>{it}.run(true,actual,scan={ColumnScan(listOf("A"))},
                mayRetry={true},exempt={false},live={true},process={todayCardOpenStep(scenario(s),false)},
                recheck={error("not a verified list")},todayCardInputs=TodayCardInputs())
            assertEquals(s.name,0,r.firstAttempts)
            assertTrue(actual.isEmpty())
            assertNull(r.verdict)
        }
    }

    @Test fun realEdgeWithoutResultStaysHeldAcrossScans()=runBlocking {
        for(s in listOf(Scene.FALSE,Scene.THROW,Scene.TIMEOUT_AFTER)){
            val actual=mutableSetOf<String>();var processed=0
            val r=ColumnSweepRunner<String>{it}.run(true,actual,scan={ColumnScan(listOf("A"))},
                mayRetry={true},exempt={false},live={true},process={
                    processed++
                    val result=scenario(s)
                    assertEquals(OrdinaryCardOpen.Result.DISPATCH_RESULT_UNKNOWN,result)
                    todayCardOpenStep(result,true)
                },recheck={},todayCardInputs=TodayCardInputs())
            assertEquals(1,processed);assertEquals(1,r.firstAttempts)
            assertEquals(listOf("A"),r.pendingReview)
            assertEquals(ColumnSweepPolicy.Verdict.PENDING_REVIEW,r.verdict)
        }
    }

    @Test fun parentCancellationIsNotAChildRefusal()=runBlocking {
        var entered=false
        val outcome=withTimeoutOrNull(120L){
            OrdinaryCardOpen.InitialFocus().open<String>{focus->
                focus.initial<Unit>({true},{error("no refresh")}){head->
                    entered=true;head(FocusedOwnedWindow.Failure.SYSTEM_OVERLAP);null
                }
                error("parent cancellation must escape")
            }
        }
        assertTrue(entered);assertNull(outcome)
    }

    @Test fun uncertainRowStructureOtherCardOrAnotherControlNeverPicksAnAncestor() {
        val base=mapOf(2 to 1,3 to 2,4 to 3,5 to 3)
        val kids=mapOf(1 to listOf(2),2 to listOf(3,6),3 to listOf(4,5))
        assertNull(Tree(owner=base+(2 to 7)).action())
        assertNull(Tree(owner=base+(6 to 2),children=kids,titles=setOf(4,6),native=setOf(2,3,4,5,6)).action())
        assertNull(Tree(possibleClick=setOf(2,4)).action())
        assertNull(Tree(advertised=false).action())
        assertNull(Tree(owner=base+(6 to 2),children=kids,periods=setOf(5,6),native=setOf(2,3,4,5,6)).action())
        assertNull(Tree(native=setOf(2,3,4)).action())
        assertNull(Tree(unreadable=setOf(3)).action())
        assertNull(Tree(owner=base+(5 to 2)).action())
    }
}
