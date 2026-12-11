package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.json.JSONObject
import org.json.JSONArray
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
        var controller="test-controller"
        var transitionProven=true
        var sameAfterIdentitySuspend=true
        var watchesAtIdentityRead=0
        fun key(card:OrdinaryCardOpen.Card)=OrdinaryCardOpen.episodeKey(card)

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
                        beforeEmit={controller},
                        send={_,physicalBoundary->physicalBoundary({stableWindow&&(!changesAfterReserve||exactReads++==0)}){
                            clicks++
                            if(uncertainException)error("binder response gone")
                            response
                        }},
                        observeAndBind={id,accepted->
                            assertEquals(controller,accepted.edge)
                            observes++
                            exactDetail?.takeIf{transitionProven&&OrdinaryCardOpen.matches(c,it)&&records[id]==OrdinaryCardOpen.IN_FLIGHT}
                                ?.let{detail->
                                    watchesAtIdentityRead=joins
                                    if(!sameAfterIdentitySuspend)return@let null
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
            val f=Fixture(card).apply{response=false;uncertainException=throws;exactDetail=card}
            f.sweep(card)
            assertEquals(1,f.clicks)
            assertEquals(0,f.observes)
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
        // A different business day (but not simply a fresh controller) starts a new scope.
        assertNotEquals(OrdinaryCardOpen.episodeKey(card),OrdinaryCardOpen.episodeKey(card.copy(day="2026-12-12")))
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
            Fixture(card).apply{exactDetail=card;transitionProven=false},
            Fixture(card).apply{exactDetail=card;sameAfterIdentitySuspend=false},
            Fixture(card).apply{exactDetail=card;stillBound=false})){
            refusal.sweep(card)
            assertEquals(1,refusal.clicks)
            assertEquals(0,refusal.joins)
        }
    }


    @Test fun newControllerCannotReemitSameDayButAnotherProvedCardCanJoin()=runBlocking {
        val f=Fixture(card)
        f.sweep(card)
        f.controller="fresh-rt"
        f.exactDetail=card
        f.sweep(sameCard)
        assertEquals(1,f.clicks)
        assertEquals(0,f.joins)

        val different=card.copy(title=card.title+" [different actual course]")
        val differentFixture=Fixture(different).apply{records.putAll(f.records);exactDetail=different}
        differentFixture.sweep(different)
        assertEquals(1,differentFixture.clicks)
        assertEquals(1,differentFixture.joins)
    }


    @Test fun ordinaryObservationIsLiveOnlyEvenIfItsOptionalAuditSinkFails()=runBlocking {
        var physical=0
        var watched=0
        suspend fun observe(focus:Boolean,accept:Boolean)=OrdinaryCardOpen.observe(
            owner={"owned Today"},
            ownsExactUi={focus},
            beforeEmit={card},
            send={_,edge->edge({focus}){physical++;accept}},
            observeAndBind={_,receipt->Bound(receipt.edge)},
            audit={error("optional logging unavailable")})
        val refused=observe(false,true)
        assertEquals(OrdinaryCardOpen.Result.REFUSED_BEFORE_INPUT,refused.result)
        val uncertain=observe(true,false)
        assertEquals(OrdinaryCardOpen.Result.DISPATCH_RESULT_UNKNOWN,uncertain.result)
        assertNull(uncertain.binding)
        val visible=observe(true,true)
        assertEquals(OrdinaryCardOpen.Result.BOUND,visible.result)
        assertTrue(OrdinaryCardOpen.join(visible.binding,{it.card==card}){watched++;true})
        assertEquals(2,physical)
        assertEquals(1,watched)
    }


    @Test fun ordinaryJoinOnlyCountsRealCurrentMissionEdges(){
        val edges=OrdinaryCardOpen.JoinEdges()
        assertFalse(edges.seen("service",day,8L))
        assertFalse(edges.enter("service",day,0L))
        assertTrue(edges.enter("service",day,8L))
        assertTrue(edges.seen("service",day,8L))
        assertFalse(edges.enter("service",day,8L))
        assertTrue(edges.enter("service",day,9L))
        edges.settle("other service",day,8L)
        assertFalse(edges.enter("service",day,8L))
        edges.settle("service",day,8L)
        assertTrue(edges.enter("service",day,8L))
        val canonical="CAR|"+card.title
        assertEquals(canonical,OrdinaryCardOpen.initialJoinSlot(canonical,8L){false})
        assertEquals(canonical+"|CURRENT_OFFICIAL_MISSION:8",OrdinaryCardOpen.initialJoinSlot(canonical,8L){it==canonical})
        assertEquals("TODAY_LIVE_MISSION:8",OrdinaryCardOpen.initialJoinSlot(canonical,8L){it!= "TODAY_LIVE_MISSION:8"})
        assertNull(OrdinaryCardOpen.initialJoinSlot(canonical,8L){true})
        assertFalse(edges.seen("service","2026-12-12",8L))
    }

    @Test fun acceptedEdgeRequiresFreshFocusNativeHostAndGeneration(){
        val home=MaxBoostDialogPolicy.ACTIVITY
        val edge=OrdinaryCardOpen.Edge(7,11,1,2,15,100L,"svc")
        assertFalse(edge.permits(7,home,11,1,2,null,120L,"svc"))
        assertFalse(edge.permits(7,home,12,1,2,null,120L,"new-svc"))
        assertFalse(edge.permits(7,home,12,2,2,null,120L,"svc"))
        assertFalse(edge.permits(7,home,12,1,3,null,120L,"svc"))
        assertFalse(edge.permits(7,"foreign.Activity",12,1,2,null,120L,"svc"))
        assertFalse(edge.permits(8,home,12,1,2,null,120L,"svc"))
        assertTrue(edge.permits(7,home,12,1,2,null,120L,"svc"))
        val next=ForegroundActivityEvent("androidx.activity.ComponentDialog",StartupPolicy.ANA,8,16,110L)
        assertTrue(edge.permits(8,next.component,12,1,2,next,120L,"svc"))
    }

    @Test fun confirmedSameNonceJoinCanFeedLegitimateOfficialResumeWithoutChangingSealedFacts(){
        val initial=JSONObject().put("title",card.title).put("mission",123L)
        val row=JSONObject().put("state",OrdinaryCardOpen.OPENED).put("nonce","same-open")
            .put("actual",initial).put("targetDay",day)
        val immutable=OrdinaryCardOpen.immutableOpened(row)
        val old=JSONObject().put("nonce","prior-unconfirmed").put("state","UNCONFIRMED")
        val oldBytes=old.toString()
        val signed=JSONObject(initial.toString()).put("participant",456L)
        assertNull(OrdinaryCardOpen.addConfirmedJoin(row,"other-open",signed,"CH|1|300"))
        assertNotNull(OrdinaryCardOpen.addConfirmedJoin(row,"same-open",signed,"CH|1|300"))
        assertEquals(immutable,OrdinaryCardOpen.immutableOpened(row))
        val continuation=OrdinaryCardOpen.observedOpenFacts(row)!!
        assertEquals(123L,continuation.optLong("mission"))
        assertEquals(456L,continuation.optLong("participant"))
        assertEquals(oldBytes,old.toString())
    }


    @Test fun exactlyZeroAfterFenceCanBeReconsideredOnlyOnceWithCurrentDurableAck()=runBlocking {
        var state:String?=null
        var acknowledge=false
        var reconsidered=false
        var reads=0
        var enters=0
        fun eligible()=OrdinaryCardOpen.mayStart(state,acknowledge,reconsidered)
        suspend fun open(exact:Boolean,durableAck:Boolean)=OrdinaryCardOpen.execute(
            intend={if(!eligible())null else {
                reconsidered=state==OrdinaryCardOpen.NO_INPUT
                state=OrdinaryCardOpen.INTENT
                "same attempt"
            }},
            reserve={state=OrdinaryCardOpen.IN_FLIGHT;true},
            beforeEmit={true},
            recordNoInput={state=OrdinaryCardOpen.NO_INPUT;acknowledge=durableAck},
            send={_,fence->
                var n=0
                fence({n++==0||exact}){enters++;true}
            },
            observeAndBind={_,_->reads++;"bound"})
        assertEquals(OrdinaryCardOpen.Result.FENCED_NO_INPUT,open(false,true).result)
        assertEquals(0,enters)
        assertEquals(0,reads)
        assertTrue(eligible())
        acknowledge=false // an unacknowledged readback or new session cannot reuse the persisted zero
        assertFalse(eligible())
        acknowledge=true
        assertEquals(OrdinaryCardOpen.Result.FENCED_NO_INPUT,open(false,true).result)
        assertFalse(eligible())
        assertEquals(OrdinaryCardOpen.Result.REFUSED_BEFORE_INPUT,open(true,true).result)
        assertEquals(0,enters)
        assertEquals(0,reads)
    }

    @Test fun confirmedParticipatingAbsenceAllowsOneRejoinWithoutSpendingMarkerPrematurely(){
        val c=ChallengeCard(card.category,card.title,card.meters,card.title)
        val run="CH00000000-0000-4000-8000-000000000001"
        val ctrl="RT00000000-0000-4000-8000-000000000001"
        val started=1000L
        val mission=123L
        val ad=JSONObject().put("runId",run).put("index",1).put("initialJoin",true).put("startedAt",started)
            .put("state","UNCONFIRMED").put("confirmed",false).put("adDepartureObserved",true).put("dispatchPhase","DISPATCHED")
            .put("officialBinding",OfficialChallengeBinding.reserve(OfficialChallengeIdentity(mission,null,null),
                day,c.key,run,1,started,ctrl,0,null,true,started-1))
        val old=JSONObject().put("key",c.key).put("date",day).put("runId",run).put("cat",card.category.name).put("meters",card.meters)
            .put("title",card.title).put("joined",false).put("state","UNCONFIRMED").put("ads",JSONArray().put(ad))
        old.put("submittedUnknownIsolation",JSONObject().put("date",day).put("key",c.key).put("runId",run).put("startedAt",started)
            .put("index",1).put("count",1).put("observedAt",started+1).put("officialKey",c.key).put("receiptState","UNKNOWN")
            .put("kind",SubmittedUnknownIsolationPolicy.KIND_ABSENT))
        val oldBytes=old.toString()
        val verified=checkNotNull(OrdinaryCardOpen.verifiedRejoin(old,day,c))
        val prior=JSONObject().put("state",OrdinaryCardOpen.OPENED).put("nonce","old-fence").put("sourceDay",day).put("targetDay",day)
            .put("controller",ctrl).put("worker",run).put("actual",JSONObject().put("title",card.title)
                .put("category",card.category.name).put("meters",card.meters).put("mission",mission))
        assertTrue(OrdinaryCardOpen.mayRetireForExactRejoin(prior,verified))
        // Old app had no prior ordinary archive; after an entered rejoin whose public CAS did not publish,
        // the new OPENED nonce alone must prohibit another same-worker/controller click.
        val alreadyAuthorized=JSONObject(prior.toString()).put("nonce","new-fence").put("authorizedRejoinFrom",verified.attempt)
        assertFalse(alreadyAuthorized.has("priorOrdinaryOpen"))
        var secondInputs=0
        val actual=OrdinaryCardOpen.JoinBasisGate(true){true}
        assertFalse(actual.atEdge({true},{OrdinaryCardOpen.mayRetireForExactRejoin(alreadyAuthorized,verified)},{}){secondInputs++;true})
        assertEquals(0,secondInputs)
        assertEquals(oldBytes,old.toString())
        val unknownFence=JSONObject(prior.toString()).put("state",OrdinaryCardOpen.IN_FLIGHT)
        assertFalse(OrdinaryCardOpen.mayRetireForExactRejoin(unknownFence,verified))
        assertNull(verified.prepareForJoin("next",started+2,old,false))
        assertNull(verified.prepareForJoin("next",started+2,JSONObject(oldBytes).put("state","JOINED"),true))
        assertFalse(verified.current(OfficialChallengeIdentity(mission+1,null,null)))
        assertEquals(oldBytes,old.toString())
        val toReserve=checkNotNull(verified.prepareForJoin("next",started+2,old,true))
        assertEquals(1,toReserve.getJSONObject("rejoin").getInt("count"))
        assertTrue(toReserve.getJSONArray("ads").getJSONObject(0).getBoolean("officialNotJoined"))
        assertFalse(toReserve.getJSONArray("ads").getJSONObject(0).getBoolean("confirmed"))
        assertEquals(oldBytes,old.toString()) // only the actual authorized watch reservation saves the new row
    }


    @Test fun actualJoinBasisAndPrivateBoundaryVetoNeverSpendOriginalPublicMarker(){
        data class JoinBasis(val window:Int,val generation:Long,val card:String,val ownNode:String)
        val exact=JoinBasis(14,127L,"original","sheet button")
        var current:JoinBasis?=exact
        val guard=OrdinaryCardOpen.JoinBasisGate(exact){current}
        var original="original exact unconfirmed bytes"
        val initial=original
        var privatePhase="JOIN_RESERVED"
        var publishes=0
        var input=0
        fun send(outer:Boolean=true,changeAfterArm:Boolean=false,failPublish:Boolean=false,throws:Boolean=false):Boolean {
            return guard.atEdge({outer},{
                if(original!=initial)false else {
                    privatePhase="EDGE_ARMED"
                    if(changeAfterArm)current=exact.copy(card="different in same host generation")
                    true
                }
            },{privatePhase="JOIN_NO_INPUT"},{
                OrdinaryCardOpen.emitThenPublish({
                    input++
                    if(throws)error("Android response unknown")
                    true
                }){
                    if(!failPublish&&original==initial){publishes++;original="one public marker + original bytes retained"}
                }
            })
        }
        current=exact.copy(card="other card")
        assertFalse(send())
        current=null // sibling with same button id is not an owned same-sheet basis
        assertFalse(send())
        current=exact
        original="old row changed during queue"
        assertFalse(send())
        assertEquals("old row changed during queue",original)
        original=initial
        assertFalse(send(outer=false))
        assertFalse(send(changeAfterArm=true))
        assertEquals("JOIN_NO_INPUT",privatePhase)
        assertEquals(initial,original)
        assertEquals(0,input)
        assertEquals(0,publishes)
        current=exact
        try{send(failPublish=true,throws=true);fail("expected uncertain native exception")}catch(_:IllegalStateException){Unit}
        assertEquals(1,input)
        assertEquals(0,publishes)
        assertEquals("EDGE_ARMED",privatePhase)  // possible real call persisted even though public CAS did not succeed
        assertEquals(initial,original)
        // One independent successful call (different fixture nonce, not a redispatch of the armed unknown).
        privatePhase="JOIN_RESERVED"
        assertTrue(send())
        assertEquals(2,input)
        assertEquals(1,publishes)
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
