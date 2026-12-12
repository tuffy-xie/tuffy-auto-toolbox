package com.anapocket.auto

import kotlinx.coroutines.runBlocking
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
