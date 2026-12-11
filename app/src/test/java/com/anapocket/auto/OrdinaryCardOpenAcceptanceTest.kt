package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OrdinaryCardOpenAcceptanceTest {
    private val day="2026-12-11"
    private val card=OrdinaryCardOpen.Card(day,Cat.CAR,"\u8ECA\u3067 10km",10000)
    private val sameCard=card.copy(title=" \u8ECA\u3067 \uFF11\uFF10\uFF4B\uFF4D ")
    private data class Bound(val card:OrdinaryCardOpen.Card)
    private data class Node(val name:String,val window:Int=4)

    /** The actual ColumnSweepRunner and ordinary open/send/join coordinator, with only Android/SQLite ports replaced. */
    private class Fixture(val desired:OrdinaryCardOpen.Card) {
        val records=mutableMapOf<String,String>()
        var scans=0
        var intents=0
        var clicks=0
        var joins=0
        var starts=0
        var permitIntent=true
        var permitReserve=true
        var stableWindow=true
        var changesAfterReserve=false
        var observes=0
        var response=true
        var uncertainException=false
        var exactDetail:OrdinaryCardOpen.Card?=null
        var readback=true
        var stillBound=true
        var result:OrdinaryCardOpen.Result?=null
        val controller="test-controller"
        fun key(card:OrdinaryCardOpen.Card)=OrdinaryCardOpen.episodeKey(controller,card)

        suspend fun sweep(first:OrdinaryCardOpen.Card,second:OrdinaryCardOpen.Card=first) =
            ColumnSweepRunner<OrdinaryCardOpen.Card>(::key).run(allCards=true,attempted=mutableSetOf(),
                scan={ColumnScan(listOf(if(scans++==0)first else second))},
                mayRetry={OrdinaryCardOpen.mayStart(records[key(it)])},exempt={false},live={true},
                process={ c->
                    starts++
                    var exactReads=0
                    val outcome=OrdinaryCardOpen.execute(
                        intend={
                            val id=key(c)
                            if(!permitIntent||!OrdinaryCardOpen.mayStart(records[id]))null else {
                                intents++
                                records[id]=OrdinaryCardOpen.INTENT
                                id
                            }
                        },
                        reserve={id->
                            if(!permitReserve||records[id]!=OrdinaryCardOpen.INTENT)false else {
                                records[id]=OrdinaryCardOpen.IN_FLIGHT
                                true
                            }
                        },
                        send={_,physicalBoundary->physicalBoundary({stableWindow&&(!changesAfterReserve||exactReads++==0)}){
                            clicks++
                            if(uncertainException)error("binder response gone")
                            response
                        }},
                        observeAndBind={id->
                            observes++
                            exactDetail?.takeIf{OrdinaryCardOpen.matches(c,it)&&records[id]==OrdinaryCardOpen.IN_FLIGHT}
                                ?.let{detail->
                                    records[id]=OrdinaryCardOpen.OPENED
                                    if(readback)Bound(detail) else null
                                }
                        })
                    result=outcome.result
                    OrdinaryCardOpen.join(outcome.binding,{stillBound&&OrdinaryCardOpen.matches(desired,it.card)}){joins++;true}
                    CardStep.NEXT
                },recheck={})
    }

    @Test fun androidInputAndNoDetailDoesNotRepeatInActualColumnRescan()=runBlocking {
        val f=Fixture(card)
        assertEquals(f.key(card),f.key(sameCard))
        val sweep=f.sweep(card,sameCard)
        assertTrue(f.scans>=2)
        assertEquals(1,f.clicks)
        assertEquals(1,f.intents)
        assertEquals(1,f.starts)
        assertEquals(0,f.joins)
        assertTrue(sweep.pendingReview.isNotEmpty())
        assertEquals(OrdinaryCardOpen.Result.DISPATCHED_UNVERIFIED,f.result)
    }

    @Test fun falseAndThrowAtPhysicalBoundaryAreNotProofOfNoInput()=runBlocking {
        for(throws in listOf(false,true)){
            val f=Fixture(card).apply{response=false;uncertainException=throws}
            f.sweep(card)
            assertEquals(1,f.clicks)
            assertEquals(0,f.joins)
            assertEquals(OrdinaryCardOpen.Result.DISPATCH_RESULT_UNKNOWN,f.result)
        }
    }

    @Test fun preInputRefusalCanRetryButNeverTouchesJoinOrAndroid()=runBlocking {
        val fixtures=listOf(Fixture(card).apply{permitIntent=false},Fixture(card).apply{permitReserve=false},
            Fixture(card).apply{stableWindow=false})
        for(f in fixtures){
            f.sweep(card)
            assertEquals(2,f.starts)
            assertEquals(0,f.clicks)
            assertEquals(0,f.joins)
            assertEquals(OrdinaryCardOpen.Result.REFUSED_BEFORE_INPUT,f.result)
        }
    }


    @Test fun retainedFenceWithoutAndroidEntryCannotBorrowLaterOrdinaryDetail()=runBlocking {
        val f=Fixture(card).apply{changesAfterReserve=true;exactDetail=card}
        f.sweep(card,sameCard)
        assertEquals(OrdinaryCardOpen.IN_FLIGHT,f.records[f.key(card)])
        assertEquals(1,f.intents)
        assertEquals(0,f.clicks)
        assertEquals(0,f.observes)
        assertEquals(0,f.joins)
        assertEquals(OrdinaryCardOpen.Result.FENCED_NO_INPUT,f.result)
    }

    @Test fun ordinaryFenceOnlyBlocksSameNewCardInMeasuredQueue(){
        assertTrue(OrdinaryCardOpen.mayStart(null))
        assertTrue(OrdinaryCardOpen.mayStart(OrdinaryCardOpen.INTENT))
        assertFalse(OrdinaryCardOpen.mayStart("unclear_not_an_exact_ordinary_fence"))
        assertFalse(OrdinaryCardOpen.mayStart(OrdinaryCardOpen.IN_FLIGHT))
        assertFalse(OrdinaryCardOpen.mayStart(OrdinaryCardOpen.OPENED))
        assertFalse(OrdinaryCardOpen.mayStart("unreadable_state"))
        // A different controller or business day cannot pick up the prior incident key.
        assertNotEquals(OrdinaryCardOpen.episodeKey("new",card),OrdinaryCardOpen.episodeKey("old",card))
        assertNotEquals(OrdinaryCardOpen.episodeKey("new",card),OrdinaryCardOpen.episodeKey("new",card.copy(day="2026-12-12")))
    }

    @Test fun dailyTargetWithNonDailyNeighborAndTaggedDetailUsesActualNativeParsers(){
        data class Tile(val id:Int,val text:String,val period:String?)
        val tagged=card.copy(title="[\u671F\u9593\u9650\u5B9A] "+card.title)
        val today="2026/12/11\u307E\u3067"
        val valid=Tile(1,tagged.title,today)
        val adjacent=Tile(2,"[\u6BCE\u9031] "+card.title,null)
        val inactive=Tile(3,tagged.title,"2026/12/12\u307E\u3067")
        fun target(vararg nodes:Tile)=OrdinaryCardOpen.uniqueTodayTarget(tagged,nodes.toList(),Tile::text,Tile::period)
        assertNotNull(Cards.fromTodayTitle(tagged.title))
        assertNull(Cards.fromTitle(tagged.title))
        assertEquals(valid,target(valid,adjacent,inactive,valid.copy()))
        assertNull(target(valid,valid.copy(id=4),adjacent))
        assertNull(target(valid,valid.copy(id=4,period=null)))
        assertEquals(tagged,OrdinaryCardOpen.detailCard(day,tagged.title,"2026/12/11",listOf(tagged.title)))
        assertNull(OrdinaryCardOpen.detailCard(day,tagged.title,"2026/12/12",listOf(tagged.title)))
    }

    @Test fun onlyExactDurablyBoundDetailMayJoin()=runBlocking {
        val f=Fixture(card).apply{exactDetail=sameCard}
        f.sweep(card)
        assertEquals(1,f.clicks)
        assertEquals(1,f.joins)
        assertEquals(OrdinaryCardOpen.Result.BOUND,f.result)
        for(refusal in listOf(Fixture(card).apply{exactDetail=card.copy(title="CAR 10km other")},
            Fixture(card).apply{exactDetail=card.copy(day="2026-12-12")},
            Fixture(card).apply{exactDetail=card.copy(category=Cat.WALK)},
            Fixture(card).apply{exactDetail=card.copy(meters=5000)},
            Fixture(card).apply{exactDetail=card;readback=false},
            Fixture(card).apply{exactDetail=card;stillBound=false})){
            refusal.sweep(card)
            assertEquals(1,refusal.clicks)
            assertEquals(0,refusal.joins)
        }
    }

    @Test fun nativeItemCanBeUnderListWrapperButForeignOrAmbiguousControlsAreRejected(){
        val title=Node("title");val item=Node("item");val wrapper=Node("wrapper");val list=Node("list")
        val foreign=Node("foreign",9)
        fun belongs(parents:Map<Node,Node>)=CardOwnershipPolicy.belongsTo(item,list,parents::get){it.window==4}
        assertTrue(belongs(mapOf(item to list)))
        assertTrue(belongs(mapOf(item to wrapper,wrapper to list)))
        assertFalse(belongs(mapOf(item to foreign,foreign to list)))
        assertFalse(belongs(mapOf(item to wrapper,wrapper to item)))
        assertEquals(item,CardOwnershipPolicy.exactAction(title,item){it==item||it==wrapper})
        assertNull(CardOwnershipPolicy.exactAction(title,item){it==wrapper})
        assertNull(CardOwnershipPolicy.exactAction(title,item){true})
        assertEquals(item,CardOwnershipPolicy.unique(listOf(item,item.copy())))
        assertNull(CardOwnershipPolicy.unique(listOf(item,Node("different_item"))))
    }
}
