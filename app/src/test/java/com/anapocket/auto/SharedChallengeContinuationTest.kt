package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SharedChallengeContinuationTest {
    private val day="2026-12-11"
    private val key="WALK|WALK 1 km"
    private val mission=128L
    private val participation=417L
    private fun ad(index:Int, boostBefore:Int, pid:Long=participation, run:String="CH-real-$index", start:Long=10000L+index) =
        JSONObject().put("runId",run).put("startedAt",start).put("index",index).put("dispatchPhase","DISPATCHED")
            .put("initialJoin",false).put("confirmed",true).put("offeredBefore",20+20*boostBefore)
            .put("expectedOfferedAfter",40+20*boostBefore).put("afterSerial",boostBefore+2)
            .put("officialBinding",OfficialChallengeBinding.reserve(OfficialChallengeIdentity(mission,pid,boostBefore),day,key,
                run,index,start,"RT-real",boostBefore,20+20*boostBefore,false,start-100L))

    private fun row(boost:Int,ad:JSONObject=ad(1,boost-1))=JSONObject()
        .put("date",day).put("key",key).put("title","WALK 1 km").put("cat","WALK").put("meters",1000)
        .put("boost",boost).put("offeredReward",20+20*boost).put("joined",true).put("state","JOINED")
        .put("ads",JSONArray().put(ad))

    private fun finished(row:JSONObject,receiptPid:Long=participation,mismatchedBinding:Boolean=false):JSONObject {
        val final=ad(2,4,if(mismatchedBinding)participation+100 else participation)
        final.put("officialReceiptIdentity",JSONObject().put("missionId",mission).put("participationId",receiptPid)
            .put("source",OfficialChallengeBinding.SOURCE).put("observedAt",20000L))
        return JSONObject(row.toString()).also{
            it.getJSONArray("ads").put(final);it.put("boost",5).put("offeredReward",120).put("state","BOOST_MAX_CONFIRMED")
        }
    }

    private fun journal(v:MaxBoostBinding,phase:String="ROUTED")=JSONObject().put("phase",phase)
        .put("binding",JSONObject().put("date",v.date).put("key",v.key).put("cat",v.cat).put("title",v.title)
            .put("meters",v.meters).put("adRun",v.adRun).put("adIndex",v.adIndex).put("adStarted",v.adStarted)
            .put("reward",v.reward).put("adsDigest",v.adsDigest)).put("verifiedPage","DETAIL")

    @Test fun positiveSameOriginalToOfficialFiveAndExactRoutedAloneUnblocksNext()=runBlocking {
        val current=row(4)
        val pin=checkNotNull(SharedChallengeContinuation.pin(day,current))
        val final=finished(current)
        assertTrue(pin.madeProgress(4,final))
        val binding=checkNotNull(pin.completedBinding(final))
        val persisted=journal(binding)
        val calls=mutableListOf<String>()
        assertTrue(SharedChallengeContinuation.finishOriginal(day,current,{true},
            advance={calls+="original"},read={ k->calls+="read:$k";final },
            routed={v->calls+="exact-route";MaxBoostCompletionStore.isExactlyRouted(persisted,v)}))
        calls+="next"
        assertEquals(listOf("original","read:$key","exact-route","next"),calls)
        assertFalse(MaxBoostCompletionStore.isExactlyRouted(journal(binding,"DISMISSED"),binding))
        assertFalse(MaxBoostCompletionStore.isExactlyRouted(journal(binding.copy(adStarted=binding.adStarted+1)),binding))
        assertFalse(MaxBoostCompletionStore.isExactlyRouted(journal(binding.copy(adsDigest="different-history")),binding))
    }

    @Test fun stableSameIdentityIsNecessaryButPartialAndNoGainNeverAdvance()=runBlocking {
        val partial=row(3)
        val pin=checkNotNull(SharedChallengeContinuation.pin(day,partial))
        assertTrue(pin.acceptsOffer(partial, OfficialChallengeIdentity(mission,participation,3)))
        assertFalse(pin.acceptsOffer(partial, OfficialChallengeIdentity(mission,participation+1,3)))
        assertFalse(pin.acceptsOffer(partial, OfficialChallengeIdentity(mission,participation,2)))
        assertFalse(pin.madeProgress(3,partial))
        assertFalse(SharedChallengeContinuation.finishOriginal(day,partial,{true},{},{partial},{error("no terminal proof")}))
        val loss=row(3,ad(1,2).put("officialNoGain",true).put("confirmed",false).put("officialPromptOutcome","NO_GAIN"))
        assertFalse(SharedChallengeContinuation.finishOriginal(day,loss,{true},
            {error("no another viewing")},{error("no final read")},{error("no route")}))
    }

    @Test fun newAnchorReplacementWrongReceiptAndDayRemainBlocked() {
        val original=row(4)
        val proof=checkNotNull(SharedChallengeContinuation.pin(day,original))
        val replaced=finished(original).also{
            it.getJSONArray("ads").put(0,ad(1,3,start=50000L))
        }
        assertNull(proof.completedBinding(replaced))
        assertNull(proof.completedBinding(finished(original,receiptPid=participation+100)))
        assertNull(proof.completedBinding(finished(original,mismatchedBinding=true)))
        assertNull(proof.completedBinding(finished(original).put("date","2026-12-12")))
        assertNull(proof.completedBinding(finished(original).put("reserveRunDay","2026-12-10").put("reserveSource",ReserveDay.SOURCE)))
        assertFalse(proof.madeProgress(4,finished(original).also { it.getJSONArray("ads").getJSONObject(1).put("officialNoGain",true) }))
        assertFalse(proof.madeProgress(4,finished(original).also { it.getJSONArray("ads").getJSONObject(1).remove("officialReceiptIdentity") }))
    }

    @Test fun armedNewOrdinalRechecksThePriorAndCurrentNativeIdentityWithoutAdvancingOnMismatch() {
        val r=row(4)
        val pin=checkNotNull(SharedChallengeContinuation.pin(day,r))
        val pending=ad(2,4).put("dispatchPhase","ARMED").put("confirmed",false)
        r.getJSONArray("ads").put(pending)
        val exact=OfficialChallengeIdentity(mission,participation,4)
        assertTrue(pin.acceptsDispatch(r,pending,exact))
        assertFalse(pin.acceptsDispatch(r,pending,exact.copy(participationId=participation+1)))
        assertFalse(pin.acceptsDispatch(r,pending,exact.copy(boostCount=3)))
        pending.put("dispatchPhase","DISPATCHED")
        assertTrue(pin.acceptsReceipt(r,pending,exact.copy(boostCount=5),5))
        assertFalse(pin.acceptsReceipt(r,pending,exact.copy(boostCount=null),5))
        assertFalse(pin.acceptsReceipt(r,pending,exact.copy(boostCount=4),5))
        assertFalse(pin.acceptsReceipt(r,pending,exact.copy(boostCount=5,participationId=participation+1),5))
        pending.put("dispatchPhase","ARMED")
        r.getJSONArray("ads").getJSONObject(0).put("officialNoGain",true)
        assertFalse(pin.acceptsDispatch(r,pending,exact))
    }

    @Test fun originalFourToFiveReviewedAdvancedReceiptNeedsItsExactReasonAndRouted() {
        val r=row(5,ad(1,4).put("officialPromptOutcome","ADVANCED")
            .put("reason","bound_official_resume_confirms_boost_advance")).put("state","BOOST_MAX_CONFIRMED")
        val exact=checkNotNull(SharedChallengeContinuation.pin(day,r))
        val binding=checkNotNull(exact.completedBinding(r))
        assertTrue(exact.reachedEnd(r){v->MaxBoostCompletionStore.isExactlyRouted(journal(binding),v)})
        assertFalse(exact.reachedEnd(r){false})
        r.getJSONArray("ads").getJSONObject(0).put("reason","generic_unknown")
        assertNull(exact.completedBinding(r))
    }

    @Test fun protectedCloseOnlySelectsOneNativeControlWithoutStoreOrPlaybackFallback() {
        val ana=StartupPolicy.ANA
        val sdk="com.applovin.adview.AppLovinFullscreenActivity"
        val read=mutableListOf<String>()
        fun pick(pkg:String,activity:String,warning:Boolean,nodes:List<String>)=
            SharedChallengeContinuation.oneNativeClose(pkg,activity,warning,nodes){read+=it;it=="native close"}
        assertNull(pick("com.android.vending",sdk,false,listOf("native close")))
        assertNull(pick(ana,VisibleDailyCounter.HOME,false,listOf("native close")))
        assertNull(pick(ana,sdk,true,listOf("Google swipe","MBridge Continue","native close")))
        assertTrue(read.isEmpty())
        assertNull(pick(ana,sdk,false,listOf("image/unknown","next","store","native close","native close")))
        assertEquals("native close",pick(ana,sdk,false,listOf("native close","unknown")))
    }

    @Test fun protectedMaxReturnNeverUsesGenericNavigationAndRequiresStableAlreadySelectedList()=runBlocking {
        val events=mutableListOf<String>()
        val stamp=SharedChallengeContinuation.ListStamp(51,day,Cat.WALK,"same-visible-list")
        suspend fun route(page:MaxBoostPage,ownedDetail:Boolean,second:SharedChallengeContinuation.ListStamp?):Boolean {
            var reads=0
            return SharedChallengeContinuation.returnToMeasuredList(page,{events+="detail";ownedDetail},{
                SharedChallengeContinuation.stableList(day,Cat.WALK,{true},
                    {events+="sample";if(++reads==1)stamp else second},{ms->events+="wait:$ms"})
            })
        }
        assertFalse(route(MaxBoostPage.HOME,false,stamp))
        assertTrue(events.isEmpty())
        assertFalse(route(MaxBoostPage.DETAIL,false,stamp))
        assertEquals(listOf("detail"),events)
        events.clear()
        assertFalse(route(MaxBoostPage.LIST,true,stamp.copy(window=52)))
        assertEquals(listOf("sample","wait:350","sample"),events)
        events.clear()
        assertTrue(route(MaxBoostPage.DETAIL,true,stamp))
        assertEquals(listOf("detail","sample","wait:350","sample"),events)
    }

    @Test fun exactHoldEndsAdmittedRoutineBeforeLimitedAdsRewardsAndOrdinaryPartialStillRuns()=runBlocking {
        suspend fun run(ch:RoutineStepResult):Pair<RoutineOutcome,List<String>> {
            val calls=mutableListOf<String>()
            val p=object:RoutinePort {
                override fun stopped()=false
                override fun sameDate()=true
                override suspend fun progress(stage:String,result:RoutineStepResult){}
                override suspend fun startup()=RoutineStepResult("DONE","startup")
                override suspend fun challenges()=ch
                override suspend fun limited(travel:RoutineStepResult?):RoutineStepResult? {
                    calls+="limited";return null
                }
                override suspend fun ads():RoutineStepResult { calls+="ads";return RoutineStepResult("DONE","ads") }
                override suspend fun rewards(blockedBefore:Boolean):RoutineStepResult { calls+="reward";return RoutineStepResult("DONE","reward") }
            }
            return RoutineSequence(p).run() to calls
        }
        val (held,calls)=run(SharedChallengeContinuation.hold())
        assertTrue(SharedChallengeContinuation.held(held))
        assertEquals(listOf("STARTUP","CHALLENGES"),held.steps.keys.toList())
        assertEquals("BLOCKED",held.state)
        assertTrue(calls.isEmpty())
        val (partial,oldCalls)=run(RoutineStepResult("PARTIALLY_COMPLETED","different card"))
        assertFalse(SharedChallengeContinuation.held(partial))
        assertEquals(listOf("limited","ads","reward"),oldCalls)
    }
}
