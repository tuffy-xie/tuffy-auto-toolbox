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


    @Test fun oldDateAloneIsNotNewPromptButProvenDifferentNativeParticipationIs(){
        val here=ticket(2).copy(actualCardBefore=proof.copy(mission=55L,participant=91L))
        fun old(source:String,target:String,mission:Long,participant:Long)=JSONObject().put("active",
            JSONObject().put("token","prior").put("sourceDay",source).put("targetDay",target).put("phase","INPUT_UNCERTAIN")
                .put("currentCardBeforeInput",proof.copy(day=target,mission=mission,participant=participant).json()))
        val yesterday=old("2026-12-10","2026-12-10",55L,91L)
        val prior=yesterday.toString()
        val fresh=CurrentOfficialResume.prepareState(yesterday,here,null)!!
        assertEquals("AFTER_INDEPENDENT_CURRENT_CARD",fresh.getJSONObject("active").getString("admission"))
        assertNull(CurrentOfficialResume.prepareState(yesterday,here.copy(actualCardBefore=null),null))
        assertEquals(prior,yesterday.toString())
        assertNull(CurrentOfficialResume.prepareState(old("2026-12-10",day,55L,91L),here,null))
        assertNull(CurrentOfficialResume.prepareState(old(day,day,55L,91L),here,null))
        assertNull(CurrentOfficialResume.prepareState(old(day,day,55L,0L),here,null))
        assertNotNull(CurrentOfficialResume.prepareState(old(day,day,56L,92L),here,null))
    }

    @Test fun onlySameTicketSameNativeMaxConfirmedZeroCanBeReconsideredOnce(){
        val t=ticket();val max=offer(5)
        var s=CurrentOfficialResume.prepareState(null,t,null)!!
        s=CurrentOfficialResume.edgeState(s,t)!!
        s=CurrentOfficialResume.dispatchState(s,t,true)!!
        s=CurrentOfficialResume.baselineState(s,t,max)!!
        val arm=CurrentOfficialResume.nativeActionState(s,t,max,"MAX")!!
        assertNull(CurrentOfficialResume.nativeActionState(arm,t,max,"MAX"))
        val edge=CurrentOfficialResume.nativeOutcomeState(arm,t,max,"MAX","EDGE")!!
        val unknown=CurrentOfficialResume.nativeOutcomeState(edge,t,max,"MAX","UNCERTAIN")!!
        assertNull(CurrentOfficialResume.nativeActionState(unknown,t,max,"MAX"))
        val list=CurrentOfficialResume.ListReturn(54,day,max.card.cat,"owned native Today list")
        val actual=CurrentOfficialResume.nativeOutcomeState(edge,t,max,"MAX","ENTERED_UNCERTAIN")!!
        assertNull(CurrentOfficialResume.routeState(actual,t,list,999))
        assertNull(CurrentOfficialResume.verifiedUncertainMaxReturn(unknown,t,max,list))
        val returned=CurrentOfficialResume.verifiedUncertainMaxReturn(actual,t,max,list)!!
        assertNotNull(CurrentOfficialResume.routeState(returned,t,list,999))
        assertNull(CurrentOfficialResume.routeState(returned,t,list.copy(id=55),999))
        val knownZero=CurrentOfficialResume.nativeOutcomeState(edge,t,max,"MAX","NOT_ENTERED")!!
        assertNull(CurrentOfficialResume.nativeActionState(knownZero,ticket(2),max,"MAX"))
        assertNull(CurrentOfficialResume.nativeActionState(knownZero,t,max.copy(generation=max.generation+1),"MAX"))
        val rearmed=CurrentOfficialResume.nativeActionState(knownZero,t,max,"MAX")!!
        val lastEdge=CurrentOfficialResume.nativeOutcomeState(rearmed,t,max,"MAX","EDGE")!!
        val lastZero=CurrentOfficialResume.nativeOutcomeState(lastEdge,t,max,"MAX","NOT_ENTERED")!!
        assertNull(CurrentOfficialResume.nativeActionState(lastZero,t,max,"MAX"))
    }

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

    @Test fun measuredHandbackDoesNotEmitAnOpenWhenTheSameWindowChangesAfterIntent(){
        var emitted=0
        var selectedDay=day
        var selectedCategory=Cat.CAR
        var clear=true
        val current={selectedDay==day&&selectedCategory==Cat.CAR&&clear}
        assertFalse(CurrentOfficialResume.dispatchMeasuredOpen(current){fresh->
            selectedCategory=Cat.WALK
            if(fresh())emitted++
            false
        })
        selectedCategory=Cat.CAR
        assertFalse(CurrentOfficialResume.dispatchMeasuredOpen(current){fresh->
            selectedDay="2026-12-12"
            if(fresh())emitted++
            false
        })
        selectedDay=day
        assertFalse(CurrentOfficialResume.dispatchMeasuredOpen(current){fresh->
            clear=false // Late opaque sheet, busy SDK, or a foreign window.
            if(fresh())emitted++
            false
        })
        assertEquals(0,emitted)
        clear=true
        assertTrue(CurrentOfficialResume.dispatchMeasuredOpen(current){fresh->fresh().also{if(it)emitted++}})
        assertEquals(1,emitted)
        assertFalse(TaskRecoveryJournal.incidentCategoryMatches(Cat.WALK,Cat.CAR))
        assertFalse(TaskRecoveryJournal.incidentCategoryMatches(null,Cat.CAR))
        assertTrue(TaskRecoveryJournal.incidentCategoryMatches(Cat.CAR,Cat.CAR))
    }

    @Test fun sameTitleNewMissionCompletesOnlyItsOwnMaxAndRetainsTheOldNavigationLedger()=runBlocking{
        val title="Official-CAR10"
        val canonical="CAR|"+title
        val oldRaw="""{"key":"CAR|Official-CAR10","state":"BOOST_MAX_CONFIRMED","unknownLegacyInput":"retained"}"""
        val old=MaxBoostBinding(day,canonical,"CAR",title,10_000,"CH-old",6,6,350,"old-digest")
        val oldMaxRaw=JSONObject().put("binding",MaxBoostCompletionStore.json(old)).put("phase","DISMISSED").toString()
        val witness=RetiredMaxWitness(old,oldRaw,oldMaxRaw)
        val key=CurrentOfficialResume.officialAliasKey(canonical,10L,OfficialChallengeIdentity(20L,null,null))!!
        val row=JSONObject().put("date",day).put("key",key).put("cat","CAR").put("title",title)
            .put("meters",10000).put("joined",true).put("boost",5).put("state","BOOST_MAX_CONFIRMED")
            .put("offeredReward",350).put("independentOfficialAliasMission",20L)
        val attempts=org.json.JSONArray()
        for(index in 1..6){
            val initial=index==1
            val started=1000L+100L*index
            val count=(index-2).coerceAtLeast(0)
            val reward=if(initial)null else 50+count*50
            val id=if(initial)OfficialChallengeIdentity(20L,null,null) else OfficialChallengeIdentity(20L,200L,count)
            attempts.put(JSONObject().put("runId","CH-fresh").put("index",index).put("startedAt",started)
                .put("initialJoin",initial).put("confirmed",true).put("offeredBefore",reward?:JSONObject.NULL)
                .put("officialBinding",OfficialChallengeBinding.reserve(id,day,key,"CH-fresh",index,started,
                    scope.owner,count,reward,initial,started-1))
                .put("officialReceiptIdentity",JSONObject().put("source",OfficialChallengeBinding.SOURCE)
                    .put("missionId",20L).put("participationId",200L)))
        }
        row.put("ads",attempts)
        val fresh=MaxBoostCompletionStore.fromRow(row,day)!!
        assertEquals(key,fresh.key)
        assertEquals(OfficialChallengeIdentity(20L,200L,5),MaxBoostCompletionStore.verifiedAliasMaxIdentity(row))
        val finalReceipt=attempts.getJSONObject(5).getJSONObject("officialReceiptIdentity")
        finalReceipt.put("participationId",201L)
        assertNull(MaxBoostCompletionStore.fromRow(row,day))
        finalReceipt.put("participationId",200L)
        val secondHistorical=JSONObject().put("key",key).put("unmatchedDiagnostic","keep exactly")
        val archived=mapOf(canonical to oldRaw,key to secondHistorical.toString())
        val activeKey=OrdinaryCardOpen.initialJoinSlot(canonical,20L,archived::containsKey)!!
        val active=JSONObject(row.toString()).put("key",activeKey).put("todayActiveMissionSlot",true)
            .put("ordinaryLiveJoinNonce","new-official-live-edge")
        val activeAttempts=active.getJSONArray("ads")
        for(i in 0 until activeAttempts.length())activeAttempts.getJSONObject(i)
            .getJSONObject("officialBinding").put("key",activeKey)
        val firstActive=activeAttempts.getJSONObject(0)
        assertNull(MaxBoostCompletionStore.fromRow(active,day))
        firstActive.put("ordinaryPhysicalJoinEdge","new-official-live-edge")
        assertEquals(activeKey,MaxBoostCompletionStore.fromRow(active,day)?.key)
        assertEquals(OfficialChallengeIdentity(20L,200L,5),MaxBoostCompletionStore.verifiedAliasMaxIdentity(active))
        assertEquals(oldRaw,archived[canonical]);assertEquals(secondHistorical.toString(),archived[key])
        val fenced=JSONObject().put("measuredQueueSession","owned-correct-list").put("attempts",0)
        assertTrue(MaxBoostCompletionStore.allowsMaxIntent(fenced,"owned-correct-list",1))
        assertFalse(MaxBoostCompletionStore.allowsMaxIntent(fenced,null,1))
        assertFalse(MaxBoostCompletionStore.allowsMaxIntent(fenced,"other-process-scope",1))
        fenced.put("attempts",1)
        assertFalse(MaxBoostCompletionStore.allowsMaxIntent(fenced,null,2))
        assertFalse(MaxBoostCompletionStore.allowsMaxIntent(fenced,"owned-correct-list",2))
        assertTrue(MaxBoostCompletionStore.allowsMaxIntent(JSONObject().put("attempts",1),null,2))
        val marker=MaxBoostCompletionStore.retiredMarker(witness,fresh,"owned-correct-list")!!
        assertTrue(MaxBoostCompletionStore.retiredMarkerMatches(marker,JSONObject(oldRaw),oldMaxRaw,
            MaxBoostCompletionStore.json(fresh),"owned-correct-list"))
        assertFalse(MaxBoostCompletionStore.retiredMarkerMatches(marker,JSONObject(oldRaw),oldMaxRaw,
            MaxBoostCompletionStore.json(fresh),null))
        assertFalse(MaxBoostCompletionStore.retiredMarkerMatches(marker,JSONObject(oldRaw),oldMaxRaw,
            MaxBoostCompletionStore.json(fresh),"different-old-scope"))
        assertFalse(MaxBoostCompletionStore.retiredMarkerMatches(marker,JSONObject(oldRaw).put("lateProgress",true),
            oldMaxRaw,MaxBoostCompletionStore.json(fresh),"owned-correct-list"))
        assertFalse(MaxBoostCompletionStore.retiredMarkerMatches(marker,JSONObject(oldRaw),oldMaxRaw,
            MaxBoostCompletionStore.json(fresh.copy(adStarted=fresh.adStarted+1)),"owned-correct-list"))
        assertFalse(MaxBoostCompletionStore.retiredMarkerMatches(marker,JSONObject(oldRaw),oldMaxRaw+" ",
            MaxBoostCompletionStore.json(fresh),"owned-correct-list"))
        assertNull(MaxBoostCompletionStore.retiredMarker(witness,old,"owned-correct-list"))
        var clock=0L
        var actions=0
        var claimed=0
        var stillHere=true
        var routed=false
        val route=MaxBoostCompletionFlow(fresh,object:MaxBoostCompletionPort{
            override fun now()=clock
            override fun allowed()=true
            override suspend fun ensureDurableBinding(){
                assertEquals(fresh,MaxBoostCompletionStore.fromRow(row,day))
            }
            override fun persistedAttempts()=claimed
            override suspend fun frame()=if(stillHere)MaxBoostFrame(MaxBoostPage.MAX_DIALOG,77,"new-mission",reward=350)
                else MaxBoostFrame(MaxBoostPage.DETAIL,77,"next-owned-detail")
            override suspend fun reserveAttempt(number:Int){assertEquals(1,number);claimed=number}
            override suspend fun click(frame:MaxBoostFrame,number:Int):MaxBoostClick{
                actions++
                stillHere=false
                return MaxBoostClick("NATIVE_ACTION_CLICK",true,null)
            }
            override suspend fun actionResult(number:Int,result:MaxBoostClick)=Unit
            override suspend fun dismissed(page:MaxBoostPage){assertEquals(MaxBoostPage.DETAIL,page)}
            override suspend fun restoreCategory(cat:String,page:MaxBoostPage)=
                SharedChallengeContinuation.returnToMeasuredList(page,{true},{cat=="CAR"})
            override suspend fun routed(){routed=true}
            override suspend fun failure(code:String,detail:String){error(code+":"+detail)}
            override suspend fun pause(ms:Long){clock+=ms}
        }).run()
        assertEquals(MaxBoostPage.DETAIL,route.page)
        assertTrue(routed)
        assertEquals(1,actions)
        assertEquals(oldRaw,witness.row)
        assertEquals(oldMaxRaw,witness.journal)
    }

    @Test fun realColumnRunnerAbandonsItsOldCandidatesAndOpensOnlyOnTheNewMeasuredFrame()=runBlocking{
        suspend fun scenario(allCards:Boolean,lateWrongFrame:Boolean):List<String> {
            val actions=mutableListOf<String>()
            val attempted=mutableSetOf<String>()
            val result=runCatching {
                RebasedColumnSweep.run<String,ColumnSweepResult>(allCards,null,fresh={
                    actions+="same-owned-reopen-measured"
                    RebasedColumnSweep.Route("new-causal-list","fresh-native-list")
                }){plan->
                    val original=plan==null
                    ColumnSweepRunner<String>{it}.run(allCards,attempted,
                        scan={
                            if(original){
                                actions+="ordinary-scan"
                                ColumnScan(listOf("B","stale-queue-entry"))
                            }else{
                                actions+="scoped-scan:"+plan!!.list
                                ColumnScan(listOf("fresh-C"))
                            }
                        },mayRetry={false},exempt={false},live={true},process={card->
                            if(card=="B"){
                                actions+="opened:B"
                                throw CurrentOfficialResume.RoutedCurrentWork()
                            }
                            var actual=plan?.list=="fresh-native-list"
                            val pressed=CurrentOfficialResume.dispatchMeasuredOpen({actual}){before->
                                if(lateWrongFrame)actual=false
                                before().also{if(it)actions+="opened:"+card}
                            }
                            if(!pressed)actions+="refused_changed_native_scene"
                            CardStep.STOP_COLUMN
                        },recheck={actions+="obsolete-recheck"})
                }
            }
            if(!allCards)assertTrue(result.exceptionOrNull() is NativeResumeEpisode.PendingOutcome)
            else assertNull(result.getOrThrow().verdict) // No full-scan coverage from a discarded plan.
            assertEquals(1,actions.count{it=="ordinary-scan"})
            assertFalse("opened:stale-queue-entry" in actions)
            assertFalse("obsolete-recheck" in actions)
            return actions
        }
        assertEquals(listOf("ordinary-scan","opened:B","same-owned-reopen-measured",
            "scoped-scan:fresh-native-list","opened:fresh-C"),scenario(true,false))
        assertEquals(listOf("ordinary-scan","opened:B","same-owned-reopen-measured",
            "scoped-scan:fresh-native-list","refused_changed_native_scene"),scenario(true,true))
        assertEquals(listOf("ordinary-scan","opened:B"),scenario(false,false))
    }

    @Test fun reliableLedgerValidatorsUseTheTransactionConnectionEvenWhenTheRowIsMissing(){
        val routing=LedgerTransactionReads<String>()
        var secondOpens=0
        fun lookup(found:Boolean):String?=routing.read({connection->connection.takeIf{found}}){query->
            secondOpens++
            query("separate-readonly")
        }
        assertEquals("separate-readonly",lookup(true))
        val outer=routing.begin("active-write")
        try{
            assertEquals("active-write",lookup(true))
            assertNull(lookup(false))
            val inner=routing.begin("nested-same-thread")
            try{assertEquals("nested-same-thread",lookup(true))}
            finally{routing.end(inner)}
            assertEquals("active-write",lookup(true))
            assertEquals(1,secondOpens)
        }finally{routing.end(outer)}
        assertEquals("separate-readonly",lookup(true))
        assertEquals(2,secondOpens)
    }

    @Test fun compactVisibleSameTitleCanReadDistinctMissionWithoutCertifyingAWholeColumn(){
        val original="CAR|native visible title"
        val old="""{"state":"UNCONFIRMED","oldOfficialMission":30}"""
        assertFalse(ChallengeScanPolicy.verifiedCurrentListTop(false,false,false,false))
        // Both missing prior and archived mismatch allow the proven current visible list to be used, for different purposes.
        assertEquals(CurrentOfficialResume.VisibleNext.UNTOUCHED,CurrentOfficialResume.visibleNext(false,null,null,false))
        assertEquals(CurrentOfficialResume.VisibleNext.INSPECT_ONLY,CurrentOfficialResume.visibleNext(true,old,old,false))
        assertNull(CurrentOfficialResume.visibleNext(true,old,old,true))
        assertNull(CurrentOfficialResume.visibleNext(false,old+" ",old,false))
        val sent=mutableListOf<String>()
        for(mission in listOf<Long?>(null,30,40)){
            val current=mission?.let{OfficialChallengeIdentity(it,null,null)}
            val fresh=CurrentOfficialResume.officialAliasKey(original,30,current)
            if(fresh!=null)sent+=fresh
        }
        assertEquals(listOf("CAR|native visible title|CURRENT_OFFICIAL_MISSION:40"),sent)
        assertEquals("""{"state":"UNCONFIRMED","oldOfficialMission":30}""",old)
    }

    @Test fun wholeScopeCannotBorrowAColumnScannedBeforeTheLatestRelaunch(){
        val before=TaskRecoveryJournal.QueueEpoch("old-handback",scope.owner,day,day,100L)
        val active=before.copy(token="new-same-owner-handback",after=200L)
        val chosen=mapOf(Cat.WALK to 2_000,Cat.CAR to 10_000)
        val walkTail=NativeColumnTail(SharedChallengeContinuation.ListStamp(12,day,Cat.WALK,"empty walk"),8L,2L,"walk-fields",Cat.WALK)
        val carTail=NativeColumnTail(SharedChallengeContinuation.ListStamp(14,day,Cat.CAR,"empty car"),12L,2L,"car-fields",Cat.CAR)
        val walk=TaskRecoveryJournal.EmptyColumn(active,Cat.WALK,2_000,220L,255L,walkTail)
        val car=TaskRecoveryJournal.EmptyColumn(active,Cat.CAR,10_000,275L,299L,carTail)
        assertFalse(TaskRecoveryJournal.wholeScopeEmpty(active,chosen,listOf(walk.copy(epoch=before),car),350L))
        assertFalse(TaskRecoveryJournal.wholeScopeEmpty(active,chosen,listOf(walk.copy(started=199L),car),350L))
        assertFalse(TaskRecoveryJournal.wholeScopeEmpty(active,chosen,listOf(car),350L))
        assertFalse(TaskRecoveryJournal.wholeScopeEmpty(active,chosen,listOf(walk.copy(cap=4_000),car),350L))
        assertFalse(TaskRecoveryJournal.wholeScopeEmpty(active,chosen,listOf(walk,car.copy(terminal=carTail.copy(
            stamp=SharedChallengeContinuation.ListStamp(-1,day,Cat.CAR,"empty car")))),350L))
        assertFalse(TaskRecoveryJournal.wholeScopeEmpty(active,chosen,listOf(walk,car.copy(terminal=carTail.copy(revision=3))),350L))
        assertFalse(TaskRecoveryJournal.wholeScopeEmpty(active,chosen,listOf(walk,car),70_000L))
        assertFalse(TaskRecoveryJournal.wholeScopeEmpty(active,chosen,listOf(walk,car.copy(terminal=carTail.copy(
            nativeSelection=null))),350L))
        assertFalse(TaskRecoveryJournal.wholeScopeEmpty(active,chosen,listOf(walk,car.copy(terminal=carTail.copy(
            nativeSelection=Cat.BIKE))),350L))
        assertTrue(TaskRecoveryJournal.wholeScopeEmpty(active,chosen,listOf(walk,car),350L))
    }

    @Test fun sameOldCompactCardReturnsWithoutBusinessInputThenFreshViewportCanOpenNext()=runBlocking{
        val attempted=mutableSetOf<String>()
        val emitted=mutableListOf<String>()
        val oldAudit="""{"legacyOfficialMission":30}"""
        var returned=false
        var wholeScans=0
        val result=ColumnSweepRunner<String>{it}.run(true,attempted,scan={
            val compact=(if(returned)listOf("independent-C") else listOf("old-inspect")).filter{key->
                val read=if(key=="old-inspect")oldAudit else null
                CurrentOfficialResume.visibleNext(key in attempted,read,read,key in attempted)!=null
            }
            if(compact.isNotEmpty())ColumnScan(compact) else {
                wholeScans++
                assertFalse(ChallengeScanPolicy.verifiedCurrentListTop(false,false,false,false))
                error("compact viewport is not whole scan evidence")
            }
        },mayRetry={false},exempt={false},live={true},process={card->
            if(card=="old-inspect"){
                assertNull(CurrentOfficialResume.officialAliasKey("CAR|old",30L,OfficialChallengeIdentity(30L,null,null)))
                returned=true
                CardStep.NEXT
            }else{
                assertTrue(CurrentOfficialResume.dispatchMeasuredOpen({returned}){fresh->
                    fresh().also{if(it)emitted+=card}
                })
                CardStep.STOP_COLUMN
            }
        },recheck={assertTrue(returned)})
        assertEquals(listOf("independent-C"),emitted)
        assertEquals(0,wholeScans)
        assertNull(result.verdict)
    }

    @Test fun completeEmptyTailCannotCarryAcrossNewVisibleCardOrScopeChange(){
        val empty=SharedChallengeContinuation.ListStamp(44,day,Cat.CAR,"official empty")
        val tail=NativeColumnTail(empty,31,5,"empty fields")
        val liveCandidate=SharedChallengeContinuation.ListStamp(44,day,Cat.CAR,"independent new card")
        assertTrue(tail.matches(empty,31,5,"empty fields"))
        assertFalse(tail.matches(liveCandidate,31,5,"empty fields"))
        assertFalse(tail.matches(empty,31,5,"same title but new native period"))
        assertFalse(tail.matches(empty,32,5,"empty fields"))
        assertFalse(tail.matches(empty,31,6,"empty fields"))
        val sent=mutableListOf<String>()
        if(!tail.matches(liveCandidate,32,5,"new actual fields"))
            CurrentOfficialResume.dispatchMeasuredOpen({true}){edge->edge().also{if(it)sent+="new visible item"}}
        assertEquals(listOf("new visible item"),sent)
    }

    @Test fun tomorrowSdkEvidenceRequiresAnActualUnobstructedStableNativeInputWindow(){
        val host=MaxBoostDialogPolicy.ACTIVITY
        val native=ForegroundActivityEvent.fromWindowState(host,StartupPolicy.ANA,30,500L){12L}!!
        assertNull(CurrentOfficialResume.WatchEdge.fromFocusedNative(30,null,host,native,true,550L))
        assertNull(CurrentOfficialResume.WatchEdge.fromFocusedNative(30,30,host,native.copy(window=33),true,550L))
        assertNull(CurrentOfficialResume.WatchEdge.fromFocusedNative(30,30,host,native.copy(pkg="foreign.app"),true,550L))
        assertNull(CurrentOfficialResume.WatchEdge.fromFocusedNative(30,30,host,native,false,550L))
        assertNull(CurrentOfficialResume.WatchEdge.fromFocusedNative(30,30,host,null,true,550L))
        assertEquals(CurrentOfficialResume.WatchEdge(30,12,550),
            CurrentOfficialResume.WatchEdge.fromFocusedNative(30,30,host,native,true,550L))
    }

    @Test fun lateRealCandidateAfterTheFinalColumnCanReenterActualScopedRunnerOnce()=runBlocking{
        val seam=RebasedColumnSweep.LateReturn<String>()
        var stillNative=true
        var calls=0
        val actions=mutableListOf<String>()
        suspend fun lateCandidate():String?=seam.take({stillNative}){
            calls++
            "same-JST-CAR-native-list-new-C"
        }
        val fresh=lateCandidate()!!
        RebasedColumnSweep.run<String,ColumnSweepResult>(true,RebasedColumnSweep.Route("owned-recovery",fresh),{null}){route->
            ColumnSweepRunner<String>{it}.run(true,mutableSetOf(),scan={
                assertEquals(fresh,route!!.list)
                ColumnScan(listOf("C"))
            },mayRetry={false},exempt={false},live={stillNative},process={card->
                assertTrue(CurrentOfficialResume.dispatchMeasuredOpen({stillNative}){edge->edge().also{if(it)actions+=card}})
                CardStep.STOP_COLUMN
            },recheck={error("no ordinary planner fallback")})
        }
        assertEquals(listOf("C"),actions)
        assertNull(lateCandidate())
        assertEquals(1,calls)

        val wrong=RebasedColumnSweep.LateReturn<String>()
        assertNull(wrong.take({stillNative}){stillNative=false;"now a foreign/wrong-date list"})
        assertEquals(listOf("C"),actions)
    }

    @Test fun currentForegroundCategoryWinsAndSecondRecoveryDoesNotBorrowLatePosition()=runBlocking{
        val admitted=setOf(Cat.WALK,Cat.CAR)
        val olderEmptyWalk=CurrentOfficialResume.ListReturn(14,day,Cat.WALK,"older-empty-walk")
        val carC=CurrentOfficialResume.ListReturn(14,day,Cat.CAR,"actual-CAR-showing-C")
        val carD=carC.copy(position="new-reopen-CAR-showing-D")
        val asked=mutableListOf<Set<Cat>>()
        val opened=mutableListOf<String>()
        var selected=carC
        var token="first-recovery"
        val admittedToken=token
        var returned=olderEmptyWalk
        val pinned=RebasedColumnSweep.lateRoute(admittedToken,day,admitted,{token==admittedToken},
            measure={cats->asked.add(cats);selected.takeIf{it.cat in cats}},
            hasCandidate={it==carC})
        assertEquals(listOf(admitted,setOf(Cat.CAR)),asked)
        assertEquals(RebasedColumnSweep.Route(admittedToken,carC),pinned)
        val attempted=mutableSetOf<String>()
        fun current()=RebasedColumnSweep.routeFor(token,pinned,returned){it.cat==Cat.CAR}
        RebasedColumnSweep.run(true,current(),fresh={current()}){route->
            assertEquals(selected,route!!.list)
            val candidate=if(route.list==carC)"C" else "D"
            ColumnSweepRunner<String>{it}.run(true,attempted,scan={ColumnScan(listOf(candidate))},
                mayRetry={false},exempt={false},live={true},process={key->
                    assertTrue(CurrentOfficialResume.dispatchMeasuredOpen({route.token==token&&route.list==selected}){
                        edge->edge().also{if(it)opened+=key}
                    })
                    if(key=="C"){
                        // In production this is the fresh acknowledged current watch recovery.
                        token="second-recovery";selected=carD;returned=carD
                        throw CurrentOfficialResume.RoutedCurrentWork()
                    }
                    CardStep.STOP_COLUMN
                },recheck={error("the pre-recovery plan cannot run again")})
        }
        assertEquals(listOf("C","D"),opened)
        assertNull(RebasedColumnSweep.routeFor(token,pinned,olderEmptyWalk){it.cat==Cat.CAR})
        assertNull(RebasedColumnSweep.lateRoute("new",day,admitted,{true},
            measure={carC.copy(day="2026-12-12")},hasCandidate={error("wrong day cannot inspect next")}))
        var changed=carC
        assertNull(RebasedColumnSweep.lateRoute("new",day,admitted,{true},
            measure={changed},hasCandidate={changed=carD;true}))
    }

    @Test fun noPopupAndOfficialMaxHandbacksKeepOnlyExactInactiveWatchRowsAndOpenTheNextTask()=runBlocking{
        suspend fun scenario(change:String):List<String> {
            val own=scope.copy(limits=mapOf(Cat.CAR to 10_000))
            val worker="CH6ef5ed54-50e6-4340-b71d-64a40c639bf4"
            val b=TaskRecoveryJournal.ChallengeEdge(Cat.CAR,"CAR|B",worker,2,100L)
            val c=TaskRecoveryJournal.ChallengeEdge(Cat.CAR,"CAR|C",worker,2,300L)
            val incidentB="7934824d-c720-4d5d-8c59-707458e17300"
            val incidentC="a3a45b7b-405e-4abd-b807-34de82404690"
            fun persistedRow(edge:TaskRecoveryJournal.ChallengeEdge):String {
                val prior=JSONObject().put("state","REWARD_CONFIRMED").put("confirmed",true)
                val last=JSONObject().put("runId",worker).put("index",edge.index).put("startedAt",edge.started)
                    .put("finishedAt",edge.started+20L).put("state","UNCONFIRMED").put("dispatchPhase","DISPATCHED")
                    .put("adDepartureObserved",true).put("officialBinding",JSONObject().put("controllerRun",own.owner))
                return JSONObject().put("key",edge.key).put("cat",edge.category.name).put("date",day).put("meters",1_000)
                    .put("runId",worker).put("state","UNCONFIRMED")
                    .put("ads",org.json.JSONArray().put(prior).put(last)).toString()
            }
            val bRaw=persistedRow(b)
            val cRaw=persistedRow(c)
            val official=mutableMapOf(b.key to bRaw)
            val faults=mutableMapOf<String,String>()
            fun newFault(id:String,edge:TaskRecoveryJournal.ChallengeEdge,whenOpened:Long):String =
                JSONObject().put("state","PROTECTED_PENDING").put("incidentKey",id).put("controller",own.owner)
                    .put("sourceDay",day).put("targetDay",day).put("normalReopenAt",whenOpened)
                    .put("reason",TaskRecoveryJournal.Reason.AD_CANNOT_CLOSE.name)
                    .put("requestedAction",TaskRecoveryJournal.Action.RECENTS.name)
                    .put("task",JSONObject().put("cardKey",edge.key).put("worker",edge.worker).put("index",edge.index)
                        .put("started",edge.started).put("lastAction",TaskRecoveryJournal.Action.WATCH_PROVIDER.name)
                        .put("subject",JSONObject().put("category",edge.category.name))).toString()
            fun actualList(pos:String)=CurrentOfficialResume.ListReturn(50,day,Cat.CAR,pos)
            fun neutral(n:Long)=CurrentOfficialResume.Neutral("one-observer",day,n,n+100,50,"NATIVE_LIST")
            fun readRow(key:String)=official[key]?.let(::JSONObject)
            fun readFault(key:String)=faults[key]?.let(::JSONObject)
            val first=actualList("C")
            val second=actualList("D")
            val started=mutableListOf<String>()
            val officialNative=change.startsWith("official-")
            val attempted=mutableSetOf<String>()
            var shown=first
            var token="B-owned-physical-recovery"
            faults[incidentB]=newFault(incidentB,b,150L)
            var measured=CurrentOfficialResume.navigationReturned(null,own,first,token,160L,null,incidentB,150L,
                neutral(2L),true)!!
            fun blockers()=official.values.map(::JSONObject).filter(ChallengeStore::navigationBlockingAd)
            fun canNavigate(witnesses:Map<String,TaskRecoveryJournal.RecoveredWatch>)=
                CurrentOfficialResume.unchangedAudit(blockers(),witnesses.mapValues{it.value.raw})
            suspend fun finishNativeReturnThroughProductionLoop(){
                val t=CurrentOfficialResume.Ticket(token,own,
                    CurrentOfficialResume.Prompt(63,"android.app.AlertDialog",44L,true),356L)
                val nativeCard=CurrentOfficialResume.Card(day,Cat.CAR,"native current C",1_000,52L,74L)
                fun officialFrame(count:Int)=CurrentOfficialResume.Offer(51,60L+count,nativeCard,count,50+count*50,
                    List(5){50},count<5,count==5,true)
                fun issue(confirmed:CurrentOfficialResume.Offer,kind:String){
                    measured=CurrentOfficialResume.nativeActionState(measured,t,confirmed,kind)!!
                    measured=CurrentOfficialResume.nativeOutcomeState(measured,t,confirmed,kind,"EDGE")!!
                    measured=CurrentOfficialResume.nativeOutcomeState(measured,t,confirmed,kind,"ACCEPTED")!!
                }
                var panel=officialFrame(2)
                var listShown=false
                val result=CurrentOfficialResume.run(own,object:CurrentOfficialResume.Port{
                    override fun live()=true
                    override suspend fun action():NativeResumeHandler.Dispatch {
                        val newerPrompt=CurrentOfficialResume.NativeRenewal("one-observer",8L,192L,63,"android.app.AlertDialog")
                        measured=CurrentOfficialResume.prepareState(measured,t,null,newerPrompt)!!
                        measured=CurrentOfficialResume.edgeState(measured,t)!!
                        measured=CurrentOfficialResume.dispatchState(measured,t,true)!!
                        if(!change.startsWith("official-unlinked"))
                            faults[incidentC]=readFault(incidentC)!!.put("currentSession",t.token).toString()
                        started+="native-RESUME"
                        return NativeResumeHandler.Dispatch.SENT
                    }
                    override suspend fun initialOffer()=panel
                    override suspend fun nativeOffer()=panel
                    override suspend fun watch(offer:CurrentOfficialResume.Offer):CurrentOfficialResume.Offer {
                        issue(offer,"WATCH")
                        panel=officialFrame(offer.count+1)
                        started+="native-Boost-"+panel.count
                        return panel
                    }
                    override suspend fun finishMax(offer:CurrentOfficialResume.Offer):Boolean {
                        issue(offer,"MAX")
                        started+="native-MAX"
                        listShown=true
                        return true
                    }
                    override suspend fun nativeList()=shown.takeIf{listShown}
                    override suspend fun pause(ms:Long){}
                    override fun rememberBaseline(offer:CurrentOfficialResume.Offer):Boolean {
                        measured=CurrentOfficialResume.baselineState(measured,t,offer)!!
                        return true
                    }
                    override fun rememberReceipt(before:CurrentOfficialResume.Offer,after:CurrentOfficialResume.Offer):Boolean {
                        measured=CurrentOfficialResume.receiptState(measured,t,before,after)!!
                        return true
                    }
                    override fun rememberRouted(at:CurrentOfficialResume.ListReturn):Boolean {
                        if(change.startsWith("official-unlinked")){
                            measured=CurrentOfficialResume.routeState(measured,t,at,500L)!!
                        }else{
                            val pair=TaskRecoveryJournal.measuredRouteRecords(measured,readFault(incidentC)!!,incidentC,t,panel.card,at,500L)!!
                            measured=pair.first
                            faults[incidentC]=pair.second.toString()
                        }
                        return true
                    }
                })
                assertEquals(CurrentOfficialResume.Outcome.ROUTED,result)
            }
            val firstToken=token
            val firstWitness=TaskRecoveryJournal.RecoveredWatch(firstToken,incidentB,b,bRaw)
            var accepted=TaskRecoveryJournal.rebaseRecoveredWatches(own,measured,firstToken,null,emptyMap(),firstWitness,
                ::readRow,::readFault)
            assertEquals(setOf(b.key),accepted.keys)
            assertTrue(canNavigate(accepted))
            RebasedColumnSweep.run(true,RebasedColumnSweep.Route(token,first),fresh={
                val latest=TaskRecoveryJournal.RecoveredWatch(token,incidentC,c,cRaw).takeUnless{change=="official-no-old-row"}
                accepted=TaskRecoveryJournal.rebaseRecoveredWatches(own,measured,token,firstToken,accepted,latest,
                    ::readRow,::readFault)
                RebasedColumnSweep.Route(token,shown)
            }){route->
                val actual=route!!
                ColumnSweepRunner<String>{it}.run(true,attempted,scan={ColumnScan(listOf(actual.list.position))},
                    mayRetry={false},exempt={false},live={true},process={key->
                        val sent=CurrentOfficialResume.dispatchMeasuredOpen({
                            actual.token==token&&actual.list==shown&&canNavigate(accepted)
                        }){before->before().also{if(it)started+=key}}
                        if(sent&&key=="C"){
                            if(change!="unsettled-incident"){
                                // Accepted NEXT closes this private navigation incident, not the business row.
                                measured=CurrentOfficialResume.queueDoneState(measured,token,own.owner,250L,
                                    "ELIGIBLE_IN_SAME_QUEUE",JSONObject().put("started","C"))!!
                                faults[incidentB]=readFault(incidentB)!!.put("state","WORK_RETURNED")
                                    .put("closure","NAVIGATION_CLEAR_NOT_OFFICIAL_RECEIPT").put("priorTaskResult","UNVERIFIED")
                                    .put("closureController",own.owner).put("verifiedListCategory","CAR").put("verifiedListDay",day).toString()
                            }
                            official[c.key]=cRaw
                            faults[incidentC]=newFault(incidentC,c,350L)
                            token="C-owned-physical-recovery"
                            shown=second
                            if(officialNative)finishNativeReturnThroughProductionLoop() else {
                                val prior=measured.getJSONObject("active").toString()
                                measured=CurrentOfficialResume.navigationReturned(measured,own,second,token,360L,prior,
                                    incidentC,350L,neutral(3L),true)!!
                            }
                            when(change){
                                "modified-B"->official[b.key]=readRow(b.key)!!.put("lateProgress",true).toString()
                                "new-active-A"->official["CAR|A"]=JSONObject(cRaw).put("key","CAR|A")
                                    .put("state","AD_OPENING").toString()
                                "wrong-prior-route"->measured.getJSONObject("active").put("replaces","unrelated")
                                "wrong-old-incident"->faults[incidentB]=readFault(incidentB)!!.put("targetDay","2026-12-12").toString()
                                "changed-live-C","official-changed-C"->official[c.key]=readRow(c.key)!!.put("state","AD_PLAYING").toString()
                                "official-changed-B"->official[b.key]=readRow(b.key)!!.put("lateProgress",true).toString()
                                "official-wrong-native-list"->faults[incidentC]=readFault(incidentC)!!.put("verifiedListCategory","BIKE").toString()
                                "official-wrong-owner"->faults[incidentC]=readFault(incidentC)!!.put("controller","other owner").toString()
                                "official-unverified-max"->measured.getJSONObject("active").getJSONObject("nativeActions")
                                    .getJSONObject("MAX_5").put("phase","UNCERTAIN")
                                "official-no-old-row","official-unlinked"->official.remove(c.key)
                                "official-unlinked-active-C"->official[c.key]=readRow(c.key)!!.put("state","AD_PLAYING").toString()
                            }
                            throw CurrentOfficialResume.RoutedCurrentWork()
                        }
                        CardStep.STOP_COLUMN
                    },recheck={error("discarded route cannot recheck")})
            }
            assertEquals(change in setOf("modified-B","official-changed-B"),official[b.key]!=bRaw)
            if(change !in setOf("changed-live-C","official-changed-C","official-no-old-row","official-unlinked",
                    "official-unlinked-active-C"))assertEquals(cRaw,official[c.key])
            if(change.startsWith("official-unlinked")){
                val unlinked=readFault(incidentC)!!
                assertEquals("PROTECTED_PENDING",unlinked.optString("state"))
                assertFalse(unlinked.has("verifiedMaxAndListAt"))
            }
            assertFalse(readRow(b.key)!!.getJSONArray("ads").getJSONObject(1).has("officialReceiptIdentity"))
            if(change=="unsettled-incident")assertEquals("PROTECTED_PENDING",readFault(incidentB)!!.optString("state"))
            return started
        }
        assertEquals(listOf("C","D"),scenario("valid"))
        assertEquals(listOf("C","D"),scenario("unsettled-incident"))
        for(conflict in listOf("modified-B","new-active-A","wrong-prior-route","wrong-old-incident","changed-live-C"))
            assertEquals(conflict,listOf("C"),scenario(conflict))
        val nativeCompleted=listOf("C","native-RESUME","native-Boost-3","native-Boost-4","native-Boost-5","native-MAX")
        assertEquals(nativeCompleted+"D",scenario("official-ok"))
        assertEquals(nativeCompleted+"D",scenario("official-no-old-row"))
        assertEquals(nativeCompleted+"D",scenario("official-unlinked"))
        for(conflict in listOf("official-changed-C","official-changed-B","official-wrong-native-list",
            "official-wrong-owner","official-unverified-max","official-unlinked-active-C"))
            assertEquals(conflict,nativeCompleted,scenario(conflict))
    }

    @Test fun actualUnconfirmedOrdinalCannotReplayAfterARealNativeResumeButLaterOrDifferentWorkCanContinue()=runBlocking{
        val owner=TaskRecoveryJournal.Owner(UiOwnership.Token("ANA",scope.owner,1L,99_000L),day,day,null)
        val worker="CH5159bd31-2d72-4d9c-b5e8-fd6dbd5683a0"
        val key="CAR|owned exact C"
        val edge=TaskRecoveryJournal.ChallengeEdge(Cat.CAR,key,worker,4,3_000L)
        val nativeC=proof.copy(mission=66L,participant=88L)
        val binding=OfficialChallengeBinding.reserve(OfficialChallengeIdentity(66L,88L,2),day,key,worker,4,3_000L,
            scope.owner,2,150,false,2_900L)
        val ad=JSONObject().put("state","UNCONFIRMED").put("runId",worker).put("index",4).put("startedAt",3_000L)
            .put("finishedAt",3_700L).put("offeredBefore",150).put("dispatchPhase","DISPATCHED")
            .put("adDepartureObserved",true).put("officialBinding",binding)
        val raw=JSONObject().put("key",key).put("cat","CAR").put("date",day).put("boost",2)
            .put("state","UNCONFIRMED").put("ads",org.json.JSONArray().put(ad)).toString()
        fun capture(record:String?,ordinal:Int=3)=record?.let{TaskRecoveryJournal.physicalWatchFrontier(owner,edge,JSONObject(it),ordinal)}
        val frontier=capture(raw)!! // same exact readable terminal row at the original pre-removal fence
        assertEquals("$worker|4|3000",frontier.attempt)
        assertNull(capture(raw,2))
        val notSent=JSONObject(raw)
        notSent.getJSONArray("ads").getJSONObject(0).put("dispatchPhase","NOT_DISPATCHED")
        assertNull(capture(notSent.toString()))
        val otherOwner=owner.copy(token=owner.token.copy(run="different RT"))
        assertNull(TaskRecoveryJournal.physicalWatchFrontier(otherOwner,edge,JSONObject(raw),3))
        suspend fun run(first:CurrentOfficialResume.Offer,afterLaunchMs:Long=0L,
            laterRead:String?=raw):Pair<CurrentOfficialResume.Outcome,List<String>>{
            // Diagnostic association would be unavailable: the actual WATCH witness must not be re-minted here.
            if(afterLaunchMs>60_000L)assertNull(capture(laterRead))
            val t=ticket().copy(openedAt=4_000L+afterLaunchMs,ownedWatchFrontier=frontier)
            var state=JSONObject()
            var pane=first
            var maximized=false
            val actual=mutableListOf<String>()
            fun send(o:CurrentOfficialResume.Offer,kind:String):Boolean {
                state=CurrentOfficialResume.nativeActionState(state,t,o,kind)?:return false
                state=CurrentOfficialResume.nativeOutcomeState(state,t,o,kind,"EDGE")?:return false
                actual+="$kind-"+(if(kind=="WATCH")o.count+1 else o.count)
                state=CurrentOfficialResume.nativeOutcomeState(state,t,o,kind,"ACCEPTED")!!
                return true
            }
            val result=CurrentOfficialResume.run(scope,object:CurrentOfficialResume.Port{
                override fun live()=true
                override suspend fun action():NativeResumeHandler.Dispatch {
                    state=CurrentOfficialResume.prepareState(null,t,null)!!
                    state=CurrentOfficialResume.edgeState(state,t)!!
                    actual+="native-RESUME"
                    state=CurrentOfficialResume.dispatchState(state,t,true)!!
                    return NativeResumeHandler.Dispatch.SENT
                }
                override suspend fun nativeOffer()=pane
                override suspend fun watch(offer:CurrentOfficialResume.Offer):CurrentOfficialResume.Offer? {
                    if(!send(offer,"WATCH"))return null
                    pane=this@CurrentOfficialResumeTest.offer(offer.count+1,offer.card)
                    return pane
                }
                override suspend fun finishMax(offer:CurrentOfficialResume.Offer)=send(offer,"MAX").also{maximized=it}
                override suspend fun nativeList()=CurrentOfficialResume.ListReturn(53,day,pane.card.cat,"exact list").takeIf{maximized}
                override suspend fun pause(ms:Long){}
                override fun rememberBaseline(offer:CurrentOfficialResume.Offer):Boolean {
                    state=CurrentOfficialResume.baselineState(state,t,offer)!!
                    return true
                }
                override fun rememberReceipt(before:CurrentOfficialResume.Offer,after:CurrentOfficialResume.Offer):Boolean {
                    state=CurrentOfficialResume.receiptState(state,t,before,after)!!
                    return true
                }
                override fun rememberRouted(at:CurrentOfficialResume.ListReturn):Boolean {
                    state=CurrentOfficialResume.routeState(state,t,at,t.openedAt+1_000L)!!
                    return true
                }
            })
            val last=JSONObject(raw).getJSONArray("ads").getJSONObject(0)
            assertEquals("UNCONFIRMED",last.optString("state"))
            assertFalse(last.has("officialReceiptIdentity"))
            return result to actual
        }
        val held=CurrentOfficialResume.Outcome.HELD to listOf("native-RESUME")
        val routed=CurrentOfficialResume.Outcome.ROUTED
        assertEquals(held,run(offer(2,nativeC)))
        assertEquals(held,run(offer(2,nativeC),61_001L,null))
        assertEquals(held,run(offer(2,nativeC.copy(mission=null,participant=null)),61_001L,null))
        assertEquals(routed to listOf("native-RESUME","WATCH-4","WATCH-5","MAX-5"),
            run(offer(3,nativeC),61_001L,null))
        assertEquals(routed to listOf("native-RESUME","WATCH-3","WATCH-4","WATCH-5","MAX-5"),
            run(offer(2,nativeC.copy(mission=67L,participant=99L)),61_001L,null))
        assertEquals(routed to listOf("native-RESUME","MAX-5"),run(offer(5,nativeC)))
    }

    @Test fun nativeEmptyWitnessNeedsTheActualCategoryNameNotTheSameScreenSlot(){
        fun selected(vararg values:NativeColumnCategory.Role)=NativeColumnCategory.selected(values.toList())
        fun role(text:String?=null,desc:String?=null,enabled:Boolean=true)=NativeColumnCategory.Role(enabled,text,desc)
        assertEquals(Cat.CAR,selected(role(text=Cat.CAR.jp,desc=Cat.CAR.jp)))
        assertEquals(Cat.WALK,selected(role(desc=Cat.WALK.jp)))
        assertNull(selected(role()))
        assertNull(selected(role(text=Cat.CAR.jp,desc=Cat.BIKE.jp)))
        assertNull(selected(role(text=Cat.CAR.jp,enabled=false)))
        assertNull(selected(role(text=Cat.CAR.jp),role(text=Cat.BIKE.jp)))
        assertNull(selected(role(text=Cat.CAR.jp+" 10km")))
        val empty=SharedChallengeContinuation.ListStamp(14,day,Cat.CAR,"VERIFIED_NATIVE_EMPTY:CAR")
        val saved=NativeColumnTail(empty,9,5,"native-empty",selected(role(text=Cat.CAR.jp)))
        val newlySelected=selected(role(text=Cat.BIKE.jp))!!
        // Same physical slot/window and unchanged event counter do not equate different semantic roles.
        assertFalse(saved.matches(empty.copy(category=newlySelected),9,5,"native-empty"))
    }

    @Test fun preferenceChangeBeforeFirstScanDoesNotAuthorizeOldCapsOrFalseNoNext(){
        assertTrue(RebasedColumnSweep.frozenScopeValid(17L,17L,true))
        assertFalse(RebasedColumnSweep.frozenScopeValid(17L,18L,true))
        assertFalse(RebasedColumnSweep.frozenScopeValid(17L,17L,false))
    }

    @Test fun normalListUsesOrdinaryOrderButAnExactRecoveredChallengeMayHandBackWithoutItsReceipt(){
        val limits=scope.copy(limits=mapOf(Cat.CAR to 12_000))
        // Absence of old business data is acceptable with real recovery, not a synthetic shortcut for ordinary work.
        assertFalse(CurrentOfficialResume.exceptionalListHandoff(null,limits,false))
        assertTrue(CurrentOfficialResume.exceptionalListHandoff(null,limits,true))
        val prior=JSONObject().put("sourceDay",day).put("targetDay",day)
            .put("rail","TODAY").put("queueKey",limits.queueKey()).put("openedAt",800L)
        assertFalse(CurrentOfficialResume.exceptionalListHandoff(prior.put("phase","PREPARED"),limits,false))
        assertFalse(CurrentOfficialResume.exceptionalListHandoff(prior.put("phase","ROUTED"),limits,false))
        assertTrue(CurrentOfficialResume.exceptionalListHandoff(prior.put("phase","INPUT_UNCERTAIN"),limits,false))
        assertFalse(CurrentOfficialResume.exceptionalListHandoff(prior.put("sourceDay","2026-12-10"),limits,false))

        val worker="CH12345678-1234-4789-8123-123456789012"
        val row=JSONObject().put("date",day).put("cat","CAR").put("key","CAR|same-owned-recovery")
            .put("title","same-owned-recovery").put("meters",10_000).put("state","UNCONFIRMED").put("runId",worker)
        val unknown=JSONObject().put("runId",worker).put("index",3).put("startedAt",950L).put("finishedAt",1050L)
            .put("state","UNCONFIRMED").put("dispatchPhase","DISPATCHED").put("adDepartureObserved",true)
        row.put("ads",org.json.JSONArray().put(unknown))
        val before=row.toString()
        val exact=TaskRecoveryJournal.ChallengeEdge.from(TaskRecoveryJournal.challengeTask(row,unknown))!!
        assertTrue(exact.matchesTerminal(row))
        assertFalse(CurrentOfficialResume.retiredOnMeasuredList(row,scope.owner,worker,1100L)) // cannot take ordinary old exemption
        assertFalse(TaskRecoveryJournal.incidentCategoryMatches(exact.category,Cat.WALK))
        val liveOther=JSONObject(before)
        liveOther.getJSONArray("ads").getJSONObject(0).put("index",4).put("state","AD_PLAYING")
        assertFalse(exact.matchesTerminal(liveOther))
        assertEquals(before,row.toString())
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
        val next=ticket(2).copy(openedAt=400L)
        val old=ticket().copy(scope=scope.copy(owner="rt-older"),openedAt=100L)
        val current=proof.copy(mission=103L,participant=404L)
        val watch=offer(2,current)
        val max=offer(5,current)
        fun dispatched(prior:CurrentOfficialResume.Ticket):JSONObject {
            val prepared=CurrentOfficialResume.prepareState(null,prior,null)!!
            return CurrentOfficialResume.dispatchState(CurrentOfficialResume.edgeState(prepared,prior)!!,prior,true)!!
        }
        fun interrupted(prior:CurrentOfficialResume.Ticket):JSONObject {
            val accepted=dispatched(prior)
            val player=CurrentOfficialResume.observedFirstProvider(accepted,prior,82,
                MBridgePlaybackPolicy.REWARDED_PLAYER,200L)!!
            return CurrentOfficialResume.resumedProviderEnded(player,prior,"provider_timeout")!!
        }
        fun acceptRenewed(prior:JSONObject,priorTicket:CurrentOfficialResume.Ticket=old):JSONObject {
            val neutral=CurrentOfficialResume.Neutral("observed-session",day,10L,260L,92,"NATIVE_LIST")
            val parked=CurrentOfficialResume.parkNeutral(prior,priorTicket.token,scope.owner,neutral)!!
            val newPrompt=CurrentOfficialResume.NativeRenewal("observed-session",11L,350L,next.prompt.window,next.prompt.activity)
            val prepared=CurrentOfficialResume.prepareState(parked,next,null,newPrompt)!!
            assertEquals("AFTER_INDEPENDENT_NATIVE_NEUTRAL",prepared.getJSONObject("active").getString("admission"))
            val edge=CurrentOfficialResume.edgeState(prepared,next)!!
            return CurrentOfficialResume.dispatchState(edge,next,true)!!
        }

        // Even after a real neutral -> renewed official prompt, the unassigned previous actual SDK
        // could have been this same ordinal. The prompt itself can be accepted and MAX is not blocked.
        val anonymous=acceptRenewed(interrupted(old))
        assertNull(CurrentOfficialResume.baselineState(anonymous,next,watch))
        assertNull(CurrentOfficialResume.nativeActionState(anonymous,next,watch,"WATCH"))
        assertNotNull(CurrentOfficialResume.baselineState(anonymous,next,max))
        val pending=CurrentOfficialResume.edgeState(CurrentOfficialResume.prepareState(null,old,null)!!,old)!!
        assertNull(CurrentOfficialResume.baselineState(acceptRenewed(pending),next,watch))
        val acceptedBeforeObservation=dispatched(old)
        assertFalse(acceptedBeforeObservation.getJSONObject("active").has("firstProvider"))
        assertNull(CurrentOfficialResume.baselineState(acceptRenewed(acceptedBeforeObservation),next,watch))

        val same=old.copy(actualCardBefore=current)
        assertNull(CurrentOfficialResume.baselineState(acceptRenewed(interrupted(same),same),next,watch))
        val other=old.copy(actualCardBefore=proof.copy(mission=3L,participant=4L))
        val allowed=CurrentOfficialResume.baselineState(acceptRenewed(interrupted(other),other),next,watch)!!
        assertNotNull(CurrentOfficialResume.nativeActionState(allowed,next,watch,"WATCH"))

        val oldRange=old.scope.copy(limits=mapOf(Cat.CAR to 10_000))
        val measuredFarther=offer(2,current.copy(title=current.title+" updated",meters=12_000))
        val sameNarrow=same.copy(scope=oldRange)
        assertNull(CurrentOfficialResume.baselineState(acceptRenewed(interrupted(sameNarrow),sameNarrow),next,measuredFarther))
        val anonymousNarrow=old.copy(scope=oldRange)
        val oldOutside=interrupted(anonymousNarrow)
        // The general native Resume can start its SDK before any range filter sees the card.
        assertNull(CurrentOfficialResume.baselineState(acceptRenewed(oldOutside,anonymousNarrow),next,measuredFarther))
        val corrupted=JSONObject(oldOutside.toString())
        corrupted.getJSONObject("active").getJSONObject("limits").put("unexpected_category",1)
        assertNull(CurrentOfficialResume.baselineState(acceptRenewed(corrupted,anonymousNarrow),next,measuredFarther))
        val forgedRange=JSONObject(oldOutside.toString())
        forgedRange.getJSONObject("active").getJSONObject("limits").put(Cat.CAR.name,8_000)
        assertNull(CurrentOfficialResume.baselineState(acceptRenewed(forgedRange,anonymousNarrow),next,measuredFarther))

        val yesterday="2026-12-10"
        val otherDay=old.copy(scope=old.scope.copy(day=yesterday,target=yesterday))
        assertNotNull(CurrentOfficialResume.baselineState(acceptRenewed(interrupted(otherDay),otherDay),next,watch))

        val inert=JSONObject().put("active",JSONObject().put("token",old.token).put("owner",old.scope.owner)
            .put("targetDay",day).put("phase","SENT")
            .put("firstProvider",JSONObject().put("endedUnknown","imported_status_without_input_or_player")))
        assertNotNull(CurrentOfficialResume.baselineState(acceptRenewed(inert),next,watch))
        val inertArchive=JSONObject().put("history",JSONObject().put(old.token,inert.getJSONObject("active")))
        val fresh=CurrentOfficialResume.prepareState(inertArchive,next,null)!!
        assertEquals("FRESH_NATIVE",fresh.getJSONObject("active").getString("admission"))
        val freshEdge=CurrentOfficialResume.edgeState(fresh,next)!!
        val freshSent=CurrentOfficialResume.dispatchState(freshEdge,next,true)!!
        assertNotNull(CurrentOfficialResume.baselineState(freshSent,next,watch))

        // A previous real case can be left behind only after official completion and its measured list.
        val complete=CurrentOfficialResume.baselineState(dispatched(same),same,max)!!
        val armed=CurrentOfficialResume.nativeActionState(complete,same,max,"MAX")!!
        val maxEdge=CurrentOfficialResume.nativeOutcomeState(armed,same,max,"MAX","EDGE")!!
        val confirmed=CurrentOfficialResume.nativeOutcomeState(maxEdge,same,max,"MAX","ACCEPTED")!!
        val list=CurrentOfficialResume.ListReturn(94,day,current.cat,"measured official Today list")
        val terminal=CurrentOfficialResume.routeState(confirmed,same,list,300L)!!
        val prepared=CurrentOfficialResume.prepareState(terminal,next,null)!!
        assertEquals("AFTER_VERIFIED_ROUTE",prepared.getJSONObject("active").getString("admission"))
        val edge=CurrentOfficialResume.edgeState(prepared,next)!!
        val sent=CurrentOfficialResume.dispatchState(edge,next,true)!!
        assertNotNull(CurrentOfficialResume.baselineState(sent,next,watch))
    }

    @Test fun actualFirstTodayOrTomorrowJoinCanEnrichTheSameCurrentOpenButCannotReplaceAParticipant(){
        val target="2026-12-12"
        val opened=proof.copy(day=target,mission=194L,participant=null)
        val official=OfficialChallengeIdentity(194L,820L,0)
        assertEquals(opened.copy(participant=820L),TaskRecoveryJournal.promoteCurrentOpen(opened,official,194L,0))
        assertEquals(opened.copy(participant=820L),TaskRecoveryJournal.promoteCurrentOpen(opened,official.copy(boostCount=null),194L,0))
        assertNull(TaskRecoveryJournal.promoteCurrentOpen(opened,official,194L,null))
        assertNull(TaskRecoveryJournal.promoteCurrentOpen(opened,official.copy(missionId=195L),194L,0))
        assertNull(TaskRecoveryJournal.promoteCurrentOpen(opened.copy(participant=79L),official,194L,0))
        assertNull(TaskRecoveryJournal.promoteCurrentOpen(opened,official.copy(boostCount=1),194L,0))
    }

    @Test fun olderV1RawInputNeedsThisRuntimeNeutralThenGenuineNewerWindowEvent(){
        val untouched=JSONObject().put("pending",JSONObject().put("edge",true).put("sent",false).put("token","v1"))
        val before=untouched.toString()
        val fingerprint="ab".repeat(32)
        val saved=CurrentOfficialResume.parkLegacyNeutral(null,fingerprint,
            CurrentOfficialResume.Neutral("this-observer",day,12L,500L,71,"NATIVE_LIST"))!!
        val fresh=CurrentOfficialResume.NativeRenewal("this-observer",13L,501L,72,"android.app.AlertDialog")
        assertTrue(CurrentOfficialResume.legacyRenewed(saved,fingerprint,day,fresh))
        assertFalse(CurrentOfficialResume.legacyRenewed(saved,fingerprint,day,fresh.copy(atUptime=499L)))
        assertFalse(CurrentOfficialResume.legacyRenewed(saved,fingerprint,day,fresh.copy(atUptime=500L)))
        assertFalse(CurrentOfficialResume.legacyRenewed(saved,fingerprint,day,fresh.copy(observationSession="old-observer")))
        assertFalse(CurrentOfficialResume.legacyRenewed(saved,"cd".repeat(32),day,fresh))
        assertFalse(CurrentOfficialResume.legacyRenewed(saved,fingerprint,"2026-12-12",fresh))
        assertEquals(before,untouched.toString())
    }

    @Test fun optOutOfTheActualCardDoesNotBorrowAnotherEnabledCategoryAtTheWatchEdge(){
        val lane=scope.copy(limits=mapOf(Cat.CAR to 12_000,Cat.WALK to 5_000))
        val yes=AppSettings().copy(catEnabled=mapOf(Cat.CAR.name to true,Cat.WALK.name to true),
            catKm=mapOf(Cat.CAR.name to 12,Cat.WALK.name to 5))
        assertTrue(lane.allowsCurrentCard(proof,yes))
        assertFalse(lane.allowsCurrentCard(proof,yes.copy(catEnabled=mapOf(Cat.CAR.name to false,Cat.WALK.name to true))))
        assertFalse(lane.allowsCurrentCard(proof,yes.copy(catKm=mapOf(Cat.CAR.name to 9,Cat.WALK.name to 5))))
        assertFalse(lane.copy(limits=mapOf(Cat.WALK to 5_000)).allowsCurrentCard(proof,yes))
    }

    @Test fun clearCorrectNoPromptListFeedsActualNextColumnAndAdPlayingWithoutAnyOldReceipt()=runBlocking{
        val lane=scope.copy(limits=mapOf(Cat.CAR to 12_000))
        val list=CurrentOfficialResume.ListReturn(27,day,Cat.CAR,"measured native list")
        val freshNext=proof.copy(mission=107L,participant=null)
        fun old(mission:Long,owner:String="retired-run")=JSONObject().put("active",JSONObject()
            .put("token","prior").put("owner",owner).put("phase","SENT").put("sent",true)
            .put("offer",JSONObject().put("card",proof.copy(mission=mission,participant=882L).json()).put("count",2)))
        suspend fun verify(raw:JSONObject?,returned:CurrentOfficialResume.ListReturn=list,blocking:String?=null):Int {
            val pinned=raw?.optJSONObject("active")?.toString()
            val snapshot=raw?.toString()
            val admission=TaskRecoveryJournal.verifiedNavigationList(lane,27,{blocking==null}){returned}
                ?:return 0
            var sealed=CurrentOfficialResume.navigationReturned(raw,lane,admission,"verified-native-list",1500L,pinned)
                ?:return 0
            assertEquals("UNVERIFIED",sealed.getJSONObject("active").getString("officialBusinessResult"))
            assertFalse(sealed.getJSONObject("active").has("offer"))
            var emissions=0
            var observed:JSONObject?=null
            var frames=0
            var time=0L
            ColumnSweepRunner<CurrentOfficialResume.Card>({it.title}).run(false,mutableSetOf(),
                scan={ColumnScan(listOf(freshNext))},mayRetry={false},exempt={false},live={true},process={card->
                    val worker="CH-next"
                    val row=JSONObject().put("date",day).put("key","CAR-next")
                        .put("cat",card.cat.name).put("meters",card.meters).put("title",card.title)
                    val ad=JSONObject().put("index",1).put("startedAt",1510L).put("measuredQueueWatch",true)
                        .put("runId",worker).put("initialJoin",true).put("officialBinding",
                            OfficialChallengeBinding.reserve(OfficialChallengeIdentity(107L,null,null),day,"CAR-next",
                                worker,1,1510L,lane.owner,0,null,true,1505L))
                    var edge:CurrentOfficialResume.WatchEdge?=null
                    assertTrue(AdDispatchProtocol.dispatch({phase->
                        ad.put("dispatchPhase",phase)
                        if(phase=="DISPATCHED")ad.put("dispatchCompletedAt",1520L)
                    },{edge=CurrentOfficialResume.WatchEdge(42,7L,200L);emissions++;true}))
                    val sdk=StalledAdRestart.WatchSdk(45,"com.mbridge.msdk.reward.player.MBRewardVideoActivity",22L,1L)
                    val fresh=ForegroundActivityEvent.fromWindowState(sdk.activity,StartupPolicy.ANA,45,203L){8L}!!
                    AdInteraction(object:AdInteractionPort{
                        override fun now()=time
                        override fun stopped()=false
                        override suspend fun frame()=when(frames++){
                            0,1->AdFrame(true,false,adSurface=true)
                            else->AdFrame(true,true,watched=1,receipt=true)
                        }
                        override suspend fun close()=false
                        override suspend fun dismissReceipt()=Unit
                        override suspend fun pause(ms:Long){time+=ms}
                        override suspend fun state(state:AdState){
                            ad.put("state",state.name)
                            if(state==AdState.AD_PLAYING){
                                val copiedOld=fresh.copy(sequence=6L,atUptime=198L)
                                assertFalse(TaskRecoveryJournal.nextDeparture(ad,edge,copiedOld,sdk,fresh))
                                assertFalse(TaskRecoveryJournal.nextDeparture(ad,edge,fresh.copy(window=42),sdk,fresh))
                                assertFalse(TaskRecoveryJournal.nextDeparture(ad,edge,fresh.copy(pkg="not.ana"),sdk,fresh))
                                assertFalse(TaskRecoveryJournal.nextDeparture(ad,edge,fresh,sdk))
                                val nextComponent="com.google.android.gms.ads.AdActivity"
                                val otherSdk=StalledAdRestart.WatchSdk(69,nextComponent,27,1)
                                val other=ForegroundActivityEvent.fromWindowState(nextComponent,StartupPolicy.ANA,69,207L){9L}!!
                                assertFalse(TaskRecoveryJournal.nextDeparture(ad,edge,other,otherSdk,fresh))
                                assertFalse(TaskRecoveryJournal.nextDeparture(ad,edge,fresh.copy(sequence=10L,atUptime=210L),sdk,fresh))
                                val skippedEvent=fresh.copy(sequence=9L,atUptime=209L)
                                assertFalse(TaskRecoveryJournal.nextDeparture(ad,edge,skippedEvent,sdk,skippedEvent))
                                val tm=JSONObject().put("tmCausalWatch",true)
                                assertFalse(TaskRecoveryJournal.nextDeparture(tm,null,fresh,sdk,fresh))
                                assertFalse(TaskRecoveryJournal.nextDeparture(tm,edge,other,otherSdk,fresh))
                                assertTrue(TaskRecoveryJournal.nextDeparture(tm,edge,fresh,sdk,fresh))
                                val verifiedSdk=TaskRecoveryJournal.nextDeparture(ad,edge,fresh,sdk,fresh)
                                assertTrue(verifiedSdk)
                                ad.put("adDepartureObserved",verifiedSdk)
                                assertNull(TaskRecoveryJournal.actualNextWatchEvidence(row,ad,day,lane.owner,verifiedSdk=false))
                                observed=TaskRecoveryJournal.actualNextWatchEvidence(row,ad,day,lane.owner,verifiedSdk)
                                val back=ForegroundActivityEvent.fromWindowState(MaxBoostDialogPolicy.ACTIVITY,
                                    StartupPolicy.ANA,42,211L){9L}!!
                                assertFalse(edge!!.ownsNativeReturn(back.copy(atUptime=201L),fresh,42))
                                assertFalse(edge!!.ownsNativeReturn(back.copy(window=43),fresh,42))
                                assertFalse(edge!!.ownsNativeReturn(back.copy(sequence=11L),fresh,42))
                                assertTrue(edge!!.ownsNativeReturn(back,fresh,42))
                            }
                        }
                    }).awaitReceipt(0)
                    CardStep.NEXT
                },recheck={})
            val actual=observed?:error("actual next did not enter provider playback")
            assertTrue(TaskRecoveryJournal.nextWitnessValid(TaskRecoveryJournal.Return.Next.ELIGIBLE_IN_SAME_QUEUE,
                actual,1500L,JSONObject(),1600L))
            assertTrue(TaskRecoveryJournal.completeMeasuredQueue(sealed.getJSONObject("active"),independent={
                sealed=CurrentOfficialResume.queueDoneState(sealed,"verified-native-list",lane.owner,1600L,
                    "ELIGIBLE_IN_SAME_QUEUE",actual)!!
                true
            },onlyLinked={error("unassociated native route never touches an incident")}))
            assertEquals("ACCEPTED_NEXT_OFFICIAL_INPUT",sealed.getJSONObject("active").getJSONObject("queueEvidence")
                .getJSONObject("witness").getString("kind"))
            assertEquals(snapshot,raw?.toString())
            if(raw!=null)assertEquals(pinned,sealed.getJSONObject("history").getJSONObject("prior").toString())
            return emissions
        }
        assertEquals(1,verify(null))
        assertEquals(1,verify(old(107L)))
        assertEquals(1,verify(old(999L)))
        assertEquals(0,verify(old(107L,scope.owner)))
        for(blocker in listOf("SDK","LOADING","OVERLAY","ACTUAL_RESUME_PROMPT"))assertEquals(0,verify(null,blocking=blocker))
        assertEquals(0,verify(null,list.copy(day="2026-12-12")))
        assertEquals(0,verify(null,list.copy(cat=Cat.WALK)))
        assertEquals(0,verify(null,list.copy(id=99)))
    }

    @Test fun optionalIncidentHandlingSupportsPersistedAndroidNullButTouchesOnlyOneRealKey(){
        val uuid="119aae8c-8429-48d1-8aa7-146a0d60bc27"
        for(raw in listOf(JSONObject(),JSONObject().put("linkedIncident",JSONObject.NULL),
                JSONObject().put("linkedIncident","null"))){
            assertTrue(TaskRecoveryJournal.completeMeasuredQueue(JSONObject(raw.toString()),{true}){error("unknown incident is not a key")})
        }
        assertTrue(TaskRecoveryJournal.completeMeasuredQueue(JSONObject().put("linkedIncident",uuid),
            {error("no generic write for a linked case")}){it==uuid})
    }

    @Test fun historicRowWithNoControllerStillNeedsEndedPhysicalShapeAndMustRemainByteIdentical(){
        val old=JSONObject().put("key","same-title").put("runId","CH-finished")
            .put("ads",org.json.JSONArray().put(JSONObject().put("runId","CH-finished").put("index",2)
                .put("startedAt",301L).put("finishedAt",800L).put("state","UNCONFIRMED").put("dispatchPhase","DISPATCHED")))
        val controller="RT-current"
        assertTrue(CurrentOfficialResume.retiredOnMeasuredList(old,controller,"CH-current",1100L))
        val quota=JSONObject().put("attempt",ResumeQuota.attempt(old)).put("counted",1)
            .put("sent",org.json.JSONArray().put(1)).put("countedAt",950L)
        val oldDifferent=JSONObject(old.toString()).put(ResumeQuota.FIELD,quota)
        assertTrue(CurrentOfficialResume.retiredOnMeasuredList(oldDifferent,controller,"CH-current",1100L))
        quota.put("countedAt",1101L)
        assertFalse(CurrentOfficialResume.retiredOnMeasuredList(oldDifferent,controller,"CH-current",1100L))
        val snapshot=mapOf(old.getString("key") to old.toString())
        assertTrue(CurrentOfficialResume.unchangedAudit(listOf(old),snapshot))
        val new=JSONObject(old.toString()).put("runId","CH-current")
        new.getJSONArray("ads").getJSONObject(0).put("state","AD_PLAYING").put("finishedAt",0L)
        assertFalse(CurrentOfficialResume.retiredOnMeasuredList(new,controller,"CH-current",1100L))
        assertFalse(CurrentOfficialResume.unchangedAudit(listOf(old,new),snapshot))
        assertFalse(CurrentOfficialResume.unchangedAudit(listOf(JSONObject(old.toString()).put("revision",2)),snapshot))
    }

    @Test fun cleanPhysicalNavigationRequiresLaterActualNativeWindowStateBeforeNewResume(){
        val lane=scope.copy(limits=mapOf(Cat.CAR to 12_000))
        val list=CurrentOfficialResume.ListReturn(27,day,Cat.CAR,"measured")
        val witnessed=CurrentOfficialResume.Neutral("observer",day,8L,701L,27,"NATIVE_LIST")
        val raw=CurrentOfficialResume.navigationReturned(null,lane,list,"native-return",900L,null,neutral=witnessed)!!
        val next=ticket().let{it.copy(scope=lane,openedAt=1001L)}
        val seen=CurrentOfficialResume.NativeRenewal("observer",9L,702L,next.prompt.window,next.prompt.activity)
        assertNull(CurrentOfficialResume.prepareState(raw,next,null))
        assertNull(CurrentOfficialResume.prepareState(raw,next,null,seen.copy(atUptime=701L)))
        assertNull(CurrentOfficialResume.prepareState(raw,next,null,seen.copy(observationSession="restarted-owner")))
        assertNotNull(CurrentOfficialResume.prepareState(raw,next,null,seen))
    }

    @Test fun firstObservedProviderSurvivesAnInterruptedWorkerBeforeAnyTimeoutOrReward(){
        val t=ticket()
        val armed=CurrentOfficialResume.prepareState(null,t,null)!!
        val entered=CurrentOfficialResume.edgeState(armed,t)!!
        assertNull(CurrentOfficialResume.observedFirstProvider(entered,t,82,"sample.sdk.Activity",301L))
        val sent=CurrentOfficialResume.dispatchState(entered,t,true)!!
        val observed=CurrentOfficialResume.observedFirstProvider(sent,t,82,"sample.sdk.Activity",301L)!!
        val interrupted=JSONObject(observed.toString()).getJSONObject("active")
        assertFalse(interrupted.getJSONObject("firstProvider").has("endedUnknown"))
        assertFalse(interrupted.has("offer"))
        val fresh=JSONObject().put("history",JSONObject().put(t.token,interrupted))
        val next=ticket(2)
        assertFalse(CurrentOfficialResume.firstProviderDoesNotReplay(fresh,next,offer(2)))
        assertTrue(CurrentOfficialResume.firstProviderDoesNotReplay(fresh,next,offer(5)))
        fun historical(raw:JSONObject)=JSONObject().put("history",JSONObject().put(t.token,raw.getJSONObject("active")))
        assertTrue(CurrentOfficialResume.firstProviderDoesNotReplay(historical(armed),next,offer(2)))
        assertFalse(CurrentOfficialResume.firstProviderDoesNotReplay(historical(entered),next,offer(2)))
        val uncertain=CurrentOfficialResume.dispatchState(entered,t,false)!!
        assertFalse(CurrentOfficialResume.firstProviderDoesNotReplay(historical(uncertain),next,offer(2)))
        assertTrue(CurrentOfficialResume.firstProviderDoesNotReplay(historical(uncertain),next,offer(5)))
        assertNull(CurrentOfficialResume.observedFirstProvider(observed,t,82,"sample.sdk.Activity",301L))
    }

    @Test fun partialViewportAtEndIsNeverTheWholeOriginalQueueAndDistinctTitleAliasIsNeverHistory(){
        assertFalse(ChallengeScanPolicy.verifiedCurrentListTop(false,true,true,true))
        assertFalse(ChallengeScanPolicy.verifiedCurrentListTop(false,true,false,false))
        assertTrue(ChallengeScanPolicy.verifiedCurrentListTop(false,true,true,false))
        assertTrue(ChallengeScanPolicy.verifiedCurrentListTop(true,false,false,false))
        assertNull(CurrentOfficialResume.officialAliasKey("CAR|alias",null,OfficialChallengeIdentity(2L,null,null)))
        assertNull(CurrentOfficialResume.officialAliasKey("CAR|alias",2L,OfficialChallengeIdentity(2L,null,null)))
        assertNull(CurrentOfficialResume.officialAliasKey("CAR|alias",2L,OfficialChallengeIdentity(3L,5L,0)))
        assertEquals("CAR|alias|CURRENT_OFFICIAL_MISSION:3",CurrentOfficialResume.officialAliasKey("CAR|alias",2L,
            OfficialChallengeIdentity(3L,null,null)))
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
