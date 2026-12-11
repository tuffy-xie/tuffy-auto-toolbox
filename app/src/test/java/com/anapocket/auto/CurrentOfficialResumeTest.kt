package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Policy tests only; the Android production adapter/entry matrix is verified independently. */
class CurrentOfficialResumeTest {
    private val day="2026-12-11"
    private val scope=CurrentOfficialResume.Scope(day,day,"rt-current",CurrentOfficialResume.Rail.TODAY,true)
    private val proof=CurrentOfficialResume.Card(day,Cat.CAR,"車や電車を使わず10km移動しよう！",10_000)
    private fun offer(count:Int,scopeCard:CurrentOfficialResume.Card=proof)=CurrentOfficialResume.Offer(
        40+count,10L+count,scopeCard,count,50+count*50,List(5){50},count<5,count==5,true)
    private fun ticket(n:Int=1)=CurrentOfficialResume.Ticket("token-$n",scope,
        CurrentOfficialResume.Prompt(3+n,"android.app.AlertDialog",8+n.toLong(),true),110L+n)

    @Test fun currentNativeOfferIsNotOwnedByAnUnrelatedHistoricalResumeReceipt()=runBlocking{
        val legacy=JSONObject().put("title","徒歩で1km移動しよう！").put("date","2026-12-10")
            .put("oldOrdinal",5).put("oldFinish","UNCONFIRMED")
        val unchanged=legacy.toString()
        val audit=CurrentOfficialResume.Audit("2026-12-10",legacy.getString("title"),1000,8L,9L,
            "old#5|start","UNCONFIRMED")
        val inputs=mutableListOf<String>()
        var current=offer(2)
        val port=object:CurrentOfficialResume.Port{
            override fun live()=true
            override suspend fun action()=NativeResumeHandler.Dispatch.SENT.also{inputs+="resume"}
            override suspend fun nativeOffer()=current
            override suspend fun watch(offer:CurrentOfficialResume.Offer):CurrentOfficialResume.Offer {
                inputs+="watch:${offer.count+1}";current=this@CurrentOfficialResumeTest.offer(offer.count+1);return current
            }
            override suspend fun finishMax(offer:CurrentOfficialResume.Offer)=true.also{inputs+="max"}
            override suspend fun nativeList()=CurrentOfficialResume.ListReturn(55,day,Cat.CAR,"official selected category")
            override suspend fun pause(ms:Long)=Unit
            override fun rememberBaseline(offer:CurrentOfficialResume.Offer)=
                audit.differences(offer.card).containsAll(listOf("day","title","meters"))
            override fun rememberReceipt(before:CurrentOfficialResume.Offer,after:CurrentOfficialResume.Offer)=true.also{
                inputs+="receipt:${after.count}"
            }
            override fun rememberRouted(at:CurrentOfficialResume.ListReturn)=true.also{inputs+="list"}
        }
        assertEquals(CurrentOfficialResume.Outcome.ROUTED,CurrentOfficialResume.run(scope,port))
        assertEquals(listOf("resume","watch:3","receipt:3","watch:4","receipt:4","watch:5","receipt:5","max","list"),inputs)
        assertEquals(unchanged,legacy.toString())
    }

    @Test fun actualSharedWatcherAndMaxProtocolContinueTheQueueWithoutCreditingOldUnknown()=runBlocking{
        val legacyRaw="""{"ordinal":5,"state":"UNCONFIRMED","owner":"old-unrelated","officialReceipt":null}"""
        val legacy=JSONObject(legacyRaw)
        val originalBytes=legacy.toString()
        val recorded=mutableListOf<String>()
        val t=ticket()
        val previousSession=offer(2).copy(card=proof.copy(mission=null,participant=null))
        var current=previousSession
        var saved=JSONObject()
        var nativeList=false
        var stopped=false
        fun nativeWatch(next:CurrentOfficialResume.Offer,adRecorded:(AdState)->Unit):AdInteraction {
            var now=0L
            var reads=0
            return AdInteraction(object:AdInteractionPort{
                override fun now()=now
                override fun stopped()=stopped
                override suspend fun frame()=if(reads++==0)AdFrame(true,false,adSurface=true)
                    else AdFrame(true,true,watched=next.count,receipt=true)
                override suspend fun close()=error("no native close in these test frames")
                override suspend fun dismissReceipt()=Unit
                override suspend fun pause(ms:Long){now+=ms}
                override suspend fun state(state:AdState){adRecorded(state)}
            })
        }
        val port=object:CurrentOfficialResume.Port {
            override fun live()=!stopped
            override suspend fun action():NativeResumeHandler.Dispatch {
                saved=CurrentOfficialResume.prepareState(null,t,null)!!
                saved=CurrentOfficialResume.edgeState(saved,t)!!
                val result=NativeResumeHandler.dispatchEdge({!stopped}){edge->edge().also{if(it)recorded+="official-resume"}}
                saved=CurrentOfficialResume.dispatchState(saved,t,result==NativeResumeHandler.Dispatch.SENT)!!
                return result
            }
            override suspend fun nativeOffer()=current
            override suspend fun watch(offer:CurrentOfficialResume.Offer):CurrentOfficialResume.Offer? {
                val n=offer.count+1
                saved=CurrentOfficialResume.nativeActionState(saved,t,offer,"WATCH")!!
                saved=CurrentOfficialResume.nativeOutcomeState(saved,t,offer,"WATCH","EDGE")!!
                saved=CurrentOfficialResume.nativeOutcomeState(saved,t,offer,"WATCH","ACCEPTED")!!
                recorded+="watch:$n"
                val next=this@CurrentOfficialResumeTest.offer(n)
                val receipt=nativeWatch(next){if(it==AdState.AD_FINISHED)recorded+="watch_return:$n"}.awaitReceipt(offer.count)
                if(!receipt.completed||!receipt.reward||receipt.after!=n)return null
                current=next
                return next
            }
            override suspend fun finishMax(offer:CurrentOfficialResume.Offer):Boolean {
                var tick=0L
                var clicked=false
                var tries=0
                val max=object:MaxBoostCompletionPort{
                    override fun now()=tick
                    override fun allowed()=!stopped
                    override suspend fun ensureDurableBinding(){check(offer.max&&offer.count==5)}
                    override fun persistedAttempts()=tries
                    override suspend fun frame()=if(!clicked)MaxBoostFrame(MaxBoostPage.MAX_DIALOG,offer.window,
                        "measured_native_max",reward=offer.points)
                        else MaxBoostFrame(MaxBoostPage.DETAIL,offer.window,"same native detail")
                    override suspend fun reserveAttempt(number:Int){tries=number;saved=CurrentOfficialResume.nativeActionState(saved,t,offer,"MAX")!!}
                    override suspend fun click(frame:MaxBoostFrame,number:Int):MaxBoostClick{
                        saved=CurrentOfficialResume.nativeOutcomeState(saved,t,offer,"MAX","EDGE")!!
                        saved=CurrentOfficialResume.nativeOutcomeState(saved,t,offer,"MAX","ACCEPTED")!!
                        clicked=true
                        recorded+="official-max";return MaxBoostClick("semantic",true,null)
                    }
                    override suspend fun actionResult(number:Int,result:MaxBoostClick)=Unit
                    override suspend fun dismissed(page:MaxBoostPage)=Unit
                    override suspend fun restoreCategory(cat:String,page:MaxBoostPage)=
                        SharedChallengeContinuation.returnToMeasuredList(page,{true},{
                            nativeList=cat==Cat.CAR.name;nativeList
                        })
                    override suspend fun routed()=Unit
                    override suspend fun failure(code:String,detail:String){error(code+":"+detail)}
                    override suspend fun pause(ms:Long){tick+=ms}
                }
                return MaxBoostCompletionFlow(offer.points,offer.card.cat.name,max).run().page==MaxBoostPage.DETAIL&&nativeList
            }
            override suspend fun nativeList()=if(nativeList)CurrentOfficialResume.ListReturn(155,day,Cat.CAR,"selected list 42") else null
            override suspend fun pause(ms:Long)=Unit
            override fun rememberBaseline(offer:CurrentOfficialResume.Offer):Boolean {
                saved=CurrentOfficialResume.baselineState(saved,t,offer)?:return false
                return true
            }
            override fun rememberReceipt(before:CurrentOfficialResume.Offer,after:CurrentOfficialResume.Offer):Boolean {
                saved=CurrentOfficialResume.receiptState(saved,t,before,after)?:return false
                recorded+="independent-receipt:"+after.count
                return true
            }
            override fun rememberRouted(at:CurrentOfficialResume.ListReturn):Boolean {
                saved=CurrentOfficialResume.routeState(saved,t,at,515L)?:return false
                recorded+="verified-list"
                return true
            }
        }
        val outcome=CurrentOfficialResume.run(scope,port)
        assertEquals(CurrentOfficialResume.Outcome.ROUTED,outcome)
        val route=saved.getJSONObject("active")
        val next=JSONObject().put("kind","ACCEPTED_NEXT_OFFICIAL_INPUT").put("run","CH-next").put("index",1)
            .put("startedAt",518).put("acceptedAt",520).put("title","WALK-next-native").put("category","WALK")
            .put("meters",1000).put("mission",90)
        val actualQueueProgress=TaskRecoveryJournal.nextWitnessValid(TaskRecoveryJournal.Return.Next.ELIGIBLE_IN_SAME_QUEUE,
            next,route.getLong("routedAt"),route.getJSONObject("offer").getJSONObject("card"),560)
        assertTrue(actualQueueProgress)
        recorded+="next-eligible"
        next.put("acceptedAt",514)
        assertFalse(TaskRecoveryJournal.nextWitnessValid(TaskRecoveryJournal.Return.Next.ELIGIBLE_IN_SAME_QUEUE,
            next,route.getLong("routedAt"),route.getJSONObject("offer").getJSONObject("card"),560))
        assertEquals(listOf("official-resume","watch:3","watch_return:3","independent-receipt:3","watch:4",
            "watch_return:4","independent-receipt:4","watch:5","watch_return:5","independent-receipt:5",
            "official-max","verified-list","next-eligible"),recorded)
        assertEquals("ROUTED",saved.getJSONObject("active").getString("phase"))
        assertEquals(originalBytes,legacy.toString())
    }

    @Test fun realReissuedPromptDoesNotGivePermissionToReplayAnAlreadyAcceptedUnknownOrdinal() {
        val t=ticket()
        val first=offer(2)
        var state=CurrentOfficialResume.prepareState(null,t,null)!!
        state=CurrentOfficialResume.edgeState(state,t)!!
        state=CurrentOfficialResume.dispatchState(state,t,true)!!
        state=CurrentOfficialResume.baselineState(state,t,first)!!
        state=CurrentOfficialResume.nativeActionState(state,t,first,"WATCH")!!
        state=CurrentOfficialResume.nativeOutcomeState(state,t,first,"WATCH","EDGE")!!
        state=CurrentOfficialResume.nativeOutcomeState(state,t,first,"WATCH","ACCEPTED")!!
        state=CurrentOfficialResume.watchEndedState(state,t,first,"ad_timeout_95s")!!
        val proposed=ticket(2).copy(openedAt=System.currentTimeMillis()+10_000L)
        val fake=CurrentOfficialResume.Departure(t.token,t.prompt.window,proposed.prompt.window,true,true,"genuine-reopen-1")
        assertNull(CurrentOfficialResume.prepareState(state,proposed,fake))
        val firstBytes=CurrentOfficialResume.recoveredWatchState(state,t,first,"genuine-reopen-1",System.currentTimeMillis())!!
        state=CurrentOfficialResume.prepareState(firstBytes,proposed,fake)!!
        assertEquals(firstBytes.getJSONObject("active").toString(),state.getJSONObject("history").getJSONObject(t.token).toString())
        assertEquals(firstBytes.getJSONObject("active").toString(),
            CurrentOfficialResume.noInput(state,proposed)!!.getJSONObject("active").toString())
        state=CurrentOfficialResume.edgeState(state,proposed)!!
        state=CurrentOfficialResume.dispatchState(state,proposed,true)!!
        assertNull(CurrentOfficialResume.baselineState(state,proposed,first))
        assertNotNull(CurrentOfficialResume.baselineState(state,proposed,offer(3)))
        assertNotNull(CurrentOfficialResume.baselineState(state,proposed,offer(2,proof.copy(cat=Cat.WALK,title="WALK valid case"))))
    }

    @Test fun actualAnonymousNativeBoostHeaderDoesNotPairDifferentCardOrDowngradeKnownIdentity() {
        val liveIds=OfficialChallengeIdentity(41,42,2)
        val otherIds=OfficialChallengeIdentity(88,69,2)
        assertNull(LiveCurrentBoostOffer.attributedCard(scope,null,null,liveIds))
        val previouslyOpened=proof.copy(mission=41,participant=42)
        assertEquals(previouslyOpened,LiveCurrentBoostOffer.attributedCard(scope,null,previouslyOpened,liveIds))
        assertNull(LiveCurrentBoostOffer.attributedCard(scope,null,previouslyOpened,otherIds))
        assertNull(LiveCurrentBoostOffer.attributedCard(scope,proof,previouslyOpened,null))
        assertEquals(proof,LiveCurrentBoostOffer.attributedCard(scope,proof,null,null))
    }

    @Test fun strangerControllerMayRetireOnlyDefinitelyUnenteredOldPreparation(){
        val t=ticket()
        val prepared=CurrentOfficialResume.prepareState(null,t,null)!!
        assertNull(CurrentOfficialResume.retireOrphanPrepared(prepared,t.token,t.scope.owner))
        val retired=CurrentOfficialResume.retireOrphanPrepared(prepared,t.token,"actual-new-owner")!!
        assertFalse(retired.has("active"))
        assertEquals(prepared.getJSONObject("active").toString(),
            retired.getJSONObject("neverSent").getJSONObject(t.token).toString())
        assertNull(CurrentOfficialResume.retireOrphanPrepared(CurrentOfficialResume.edgeState(prepared,t),t.token,"new-owner"))
    }

    @Test fun genuinelyNeutralNewDayKeepsUnknownOldBytesAndNeedsANewerActualNativeEventBeforeAnotherPrompt(){
        val t=ticket()
        val prepared=CurrentOfficialResume.prepareState(null,t,null)!!
        val edge=CurrentOfficialResume.edgeState(prepared,t)!!
        val unknown=CurrentOfficialResume.dispatchState(edge,t,false)!!
        val nextDay="2026-12-12"
        val next=ticket(2).let{it.copy(scope=it.scope.copy(day=nextDay,target=nextDay,owner="new-owner"))}
        val clean=CurrentOfficialResume.Neutral("observed-runtime",nextDay,12,120,77,"NATIVE_LIST")
        val parked=CurrentOfficialResume.parkNeutral(unknown,t.token,"new-owner",clean)!!
        assertEquals(unknown.getJSONObject("active").toString(),parked.getJSONObject("active").toString())
        val event=CurrentOfficialResume.NativeRenewal("observed-runtime",13,121,next.prompt.window,next.prompt.activity)
        assertNull(CurrentOfficialResume.prepareState(parked,next,null))
        assertNull(CurrentOfficialResume.prepareState(parked,next,null,event.copy(sequence=12)))
        assertNull(CurrentOfficialResume.prepareState(parked,next,null,event.copy(sequence=13,atUptime=118)))
        assertNull(CurrentOfficialResume.prepareState(parked,next,null,event.copy(observationSession="old-runtime")))
        assertNotNull(CurrentOfficialResume.prepareState(parked,next,null,event))
    }

    @Test fun unrelatedInterveningRoutedCardCannotResetTheExactOldCardOrdinal(){
        val t=ticket()
        val a=proof.copy(mission=11L,participant=12L)
        val b=proof.copy(mission=31L,participant=32L)
        val staleA=JSONObject().put("targetDay",day)
            .put("offer",JSONObject().put("card",a.json()).put("count",2))
            .put("nativeActions",JSONObject().put("WATCH_2",JSONObject().put("phase","ACCEPTED").put("endedUnknown","ad_timeout_95s")))
        val routedB=JSONObject().put("targetDay",day).put("offer",JSONObject().put("card",b.json()).put("count",5))
        val history=JSONObject().put("history",JSONObject().put("A-stale",staleA).put("B-routed",routedB))
        assertFalse(CurrentOfficialResume.safeNewOrdinal(history,t,offer(2,a)))
        assertTrue(CurrentOfficialResume.safeNewOrdinal(history,t,offer(3,a)))
        assertTrue(CurrentOfficialResume.safeNewOrdinal(history,t,offer(2,b)))
        assertFalse(CurrentOfficialResume.safeNewOrdinal(history,t,offer(2,proof)))
        assertEquals("ACCEPTED",staleA.getJSONObject("nativeActions").getJSONObject("WATCH_2").getString("phase"))
    }

    @Test fun narrowNativeOfferNeedsIndependentInScopeEvidenceBeforeAnyProviderCanStart(){
        val lane=scope.copy(limits=mapOf(Cat.CAR to 12000))
        assertTrue(lane.permitsInitialNative(true,null))
        assertFalse(lane.permitsInitialNative(false,null))
        assertTrue(lane.permitsInitialNative(false,proof))
        assertFalse(lane.permitsInitialNative(false,proof.copy(meters=13000)))
        val next="2026-12-12"
        val tomorrow=lane.copy(target=next,rail=CurrentOfficialResume.Rail.TOMORROW)
        assertFalse(tomorrow.permitsInitialNative(true,null))
        assertFalse(tomorrow.permitsInitialNative(false,proof))
        assertTrue(tomorrow.permitsInitialNative(false,proof.copy(day=next)))
        assertFalse(tomorrow.copy(limits=mapOf(Cat.FLIGHT to 800000)).permitsInitialNative(
            false,proof.copy(day=next,cat=Cat.FLIGHT)))
    }

    @Test fun actualDurableEdgeProtocolDoesNotEmitOnFailedSaveOrMovedWindow(){
        fun run(prepared:Boolean,edge:Boolean,windowIntact:Boolean,accepted:Boolean,laterWrite:Boolean):Pair<NativeResumeHandler.Dispatch,List<String>> {
            val events=mutableListOf<String>()
            val d=NativeResumeHandler.runPreparedPhysicalEdge(
                {events+="prepare";prepared},{events+="writeEdge";edge},
                {NativeResumeHandler.dispatchEdge({windowIntact}){permit->
                    if(!permit())false else {events+="performAction";accepted}
                }},{entered->events+=if(entered)"physicallyNotInvoked" else "refusedPreparation"},
                {events+="persistOutcome:"+it.name;laterWrite})
            return d to events
        }
        assertEquals(NativeResumeHandler.Dispatch.NOT_SENT to listOf("prepare"),run(false,true,true,true,true))
        assertEquals(NativeResumeHandler.Dispatch.NOT_SENT to listOf("prepare","writeEdge","refusedPreparation"),
            run(true,false,true,true,true))
        assertEquals(NativeResumeHandler.Dispatch.NOT_SENT to listOf("prepare","writeEdge","physicallyNotInvoked"),
            run(true,true,false,true,true))
        assertEquals(NativeResumeHandler.Dispatch.INPUT_UNCERTAIN to listOf("prepare","writeEdge","performAction","persistOutcome:SENT"),
            run(true,true,true,true,false))
        assertEquals(NativeResumeHandler.Dispatch.INPUT_UNCERTAIN to listOf("prepare","writeEdge","performAction","persistOutcome:INPUT_UNCERTAIN"),
            run(true,true,true,false,true))
    }

    @Test fun anEnteredUncertainEdgeCannotBeReplayedFromAHigherGenerationOrNewlyNumberedWindow(){
        val first=ticket()
        val prepared=CurrentOfficialResume.prepareState(null,first,null)!!
        val edge=CurrentOfficialResume.edgeState(prepared,first)!!
        val unsure=CurrentOfficialResume.dispatchState(edge,first,false)!!
        assertNull(CurrentOfficialResume.prepareState(edge,ticket(2),null))
        assertNull(CurrentOfficialResume.prepareState(unsure,ticket(2),
            CurrentOfficialResume.Departure(first.token,4,5,true,true)))
        assertNull(CurrentOfficialResume.noInput(edge,first))
        assertNotNull(CurrentOfficialResume.noInput(edge,first,edgeNotPhysicallyInvoked=true))
    }

    @Test fun exactDayCategoryAndRealValuesAreNotRelaxedWhenInternalIdsAreUnavailable(){
        val before=offer(2)
        assertTrue(offer(3).follows(before))
        assertFalse(offer(3).copy(points=199).follows(before))
        assertFalse(offer(3).copy(steps=listOf(50,50,25,50,50)).follows(before))
        assertFalse(offer(3,proof.copy(cat=Cat.BIKE)).follows(before))
        assertFalse(offer(3,proof.copy(day="2026-12-12")).follows(before))
        assertFalse(offer(3,proof.copy(mission=3,participant=4)).follows(before.copy(card=proof.copy(mission=3,participant=5))))
        assertFalse(offer(3).copy(sameLiveNativeEpisode=false).valid(scope))
        assertFalse(offer(2).copy(allowsNext=false).nextAllowed())
        assertFalse(scope.copy(rail=CurrentOfficialResume.Rail.TOMORROW).valid())
        assertFalse(scope.copy(permitted=false).valid())
    }

    @Test fun physicalReopenNeverUsesAnUnprovedRecentsSuccessorAndWaitsForDurableNativeReadback()=runBlocking{
        var alive=true
        var removed=true
        var elapsed=0
        var edges=0
        val stages=mutableListOf<String>()
        suspend fun branch(moveBeforeEdge:Boolean=false,durable:Boolean=true)=TaskRecoveryJournal.afterVerifiedRemoval(
            alive={alive},removed={removed},send={gate->
                if(moveBeforeEdge)removed=false
                if(!gate())null else{edges++;stages+="launch";400L}
            },await={elapsed++;stages+="await"},observed={edge->
                if(elapsed<2)null else{assertEquals(400L,edge);stages+="durable";durable}
            },polls=3)
        assertFalse(branch(moveBeforeEdge=true))
        assertEquals(0,edges)
        removed=true
        assertTrue(branch())
        assertEquals(listOf("launch","await","await","durable"),stages)
        elapsed=0;stages.clear()
        assertFalse(branch(durable=false))
        assertEquals(listOf("launch","await","await","durable"),stages)
        removed=true;alive=false
        assertFalse(branch())
        assertEquals(2,edges)
    }

    @Test fun directCurrentCardIgnoresStaleOpenButAKnownParticipationCannotDrift(){
        val old=proof.copy(mission=11L,participant=12L)
        val newCurrent=proof.copy(title="independent current card")
        assertEquals(newCurrent,LiveCurrentBoostOffer.attributedCard(scope,newCurrent,null,null,old))
        assertNull(LiveCurrentBoostOffer.attributedCard(scope,newCurrent,old,null))
        assertNull(LiveCurrentBoostOffer.attributedCard(scope,null,null,null,old))
    }

    @Test fun anUnknownPriorProviderIsNotAGlobalVetoOrPermissionToReplaySameCurrentWatch(){
        val resumed=ticket()
        fun inProgress(priorDay:String,admission:String):JSONObject {
            val old=JSONObject().put("targetDay",priorDay)
                .put("firstProvider",JSONObject().put("endedUnknown","provider_timeout"))
            val raw=CurrentOfficialResume.prepareState(null,resumed,null)!!
            val armed=CurrentOfficialResume.dispatchState(CurrentOfficialResume.edgeState(raw,resumed)!!,resumed,true)!!
            armed.put("history",JSONObject().put("older",old))
            armed.getJSONObject("active").put("replaces","older").put("admission",admission)
            return armed
        }
        val direct="AFTER_CONTROLLED_CURRENT_REOPEN"
        assertNull(CurrentOfficialResume.baselineState(inProgress(day,direct),resumed,offer(2)))
        assertNotNull(CurrentOfficialResume.baselineState(inProgress(day,direct),resumed,offer(5)))
        assertNotNull(CurrentOfficialResume.baselineState(inProgress("2026-12-10",direct),resumed,offer(2)))
        val independentlyVisible=offer(2,proof.copy(mission=103L,participant=404L))
        assertNotNull(CurrentOfficialResume.baselineState(inProgress(day,"AFTER_INDEPENDENT_NATIVE_NEUTRAL"),resumed,independentlyVisible))
    }

    @Test fun twoCardsInOneWorkerWithSameOrdinalDoNotShareALinkedRecoveryOutcome(){
        fun openIncident(id:String,key:String,started:Long)=JSONObject().put("state","PROTECTED_PENDING")
            .put("incidentKey",id).put("sourceDay",day).put("targetDay",day).put("controller",scope.owner)
            .put("at",started).put("worker","same-worker").put("ordinal",1).put("key",key)
        val a=openIncident("open-a","WALK|1km",120L)
        val b=openIncident("open-b","WALK|2km",160L)
        val success=TaskRecoveryJournal.Return(true,true,TaskRecoveryJournal.Return.Next.ELIGIBLE_IN_SAME_QUEUE)
        val closed=TaskRecoveryJournal.returnedState(a,"open-a",day,day,scope.owner,success,false,220L)!!
        assertEquals("WORK_RETURNED",closed.getString("state"))
        assertEquals("UNVERIFIED",closed.getString("priorTaskResult"))
        assertEquals("PROTECTED_PENDING",a.getString("state"))
        assertEquals("PROTECTED_PENDING",b.getString("state"))
        assertNull(TaskRecoveryJournal.returnedState(b,"open-a",day,day,scope.owner,success,false,220L))
        assertNull(TaskRecoveryJournal.returnedState(a,"open-a",day,day,scope.owner,
            success.copy(next=TaskRecoveryJournal.Return.Next.UNKNOWN),false,220L))
        assertNull(TaskRecoveryJournal.returnedState(a,"open-a",day,day,scope.owner,
            success.copy(matchesList=false),false,220L))
    }
}
