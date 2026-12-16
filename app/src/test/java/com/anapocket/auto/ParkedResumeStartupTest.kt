package com.anapocket.auto

import com.anapocket.auto.ParkedResumeStartup.Outcome
import com.anapocket.auto.ParkedResumeStartup.Surface
import java.time.Instant
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ParkedResumeStartupTest {
    private val day="2026-12-16"
    private val t=Instant.parse("2026-12-15T15:51:00Z").toEpochMilli()

    private fun actualShape(key:String,mission:Long,participation:Long,boost:Int,parked:Boolean):JSONObject {
        val started=if(parked)t else t-8_000_000
        val index=if(parked)3 else 7
        val run=if(parked)"CH7586acbd" else "CH19eb52c2"
        val controller=if(parked)"RT72f71def" else "TMf8b22001"
        val before=if(parked)100 else 250
        val item=JSONObject().put("index",index).put("runId",run).put("startedAt",started)
            .put("state","UNCONFIRMED").put("offeredBefore",before).put("dispatchPhase","DISPATCHED")
            .put("adDepartureObserved",true).put("nativeRecoveryStage","REMOVE_ONLY_OBSERVED_ANA_TASK")
            .put("nativeRecoveryRunId",run).put("nativeRecoveryStartedAt",started+5_000)
            .put("nativeRecoveryRemovedAt",started+10_000)
            .put("officialBinding",OfficialChallengeBinding.reserve(OfficialChallengeIdentity(mission,participation,boost),
                day,key,run,index,started,controller,boost,before,false,started))
        if(parked)item.put("resumeAbandoned",true).put("previousFailure","ad_timeout_95s")
            .put("resumeAbandonReason","prompt_may_belong_to_another_open_interruption")
        val ads=JSONArray().apply { repeat(index-1){put(JSONObject().put("confirmed",true))};put(item) }
        val row=JSONObject().put("key",key).put("title",key.substringAfter('|')).put("date",day).put("joined",true)
            .put("boost",boost).put("state",if(parked)"AD_BUDGET_REACHED" else "JOINED").put("ads",ads)
        if(!parked){
            row.put("reserveSource",ReserveDay.SOURCE).put("reserveRunDay","2026-12-15")
            row.put(ReserveHandoverMax.FIELD,requireNotNull(ReserveHandoverMax.observation(row,day,
                OfficialChallengeIdentity(mission,participation,5),350,t-1000)).put("runId","RT72f71def"))
        }
        return row
    }

    private inner class Scene :ParkedResumeStartup.Port {
        val old=actualShape("WALK|2km",3959,1840273380,4,false)
        val parked=actualShape("WALK|4km",3957,1840424881,1,true)
        val counters=mutableMapOf<String,Int>()
        val touched=mutableListOf<String>()
        var frame=Surface.NATIVE_READY
        var nativePanel:OfficialChallengeIdentity?=null
        var existing=false
        var safeHome=false
        var returnsHome=false
        var opens=0
        var observes=0
        val owners get()=listOf(old,parked).filter{ChallengeRecoveryPolicy.openInterruption(it,day)}
        override fun surface()=frame
        override suspend fun readExistingPanel():Boolean {
            observes++
            return existing&&ChallengeRecoveryPolicy.deferredAdvancedOwner(owners,day,nativePanel)==parked
        }
        override fun canUseOriginalQuota()=
            ChallengeRecoveryPolicy.parkedOwnersAllowProbe(owners,parked,day){counters[it.optString("key")]?:0}
        override suspend fun requestOneExistingResume():Boolean {
            opens++
            // Port models the existing two-owner charge followed by exact native matching.
            for(row in owners){
                val key=row.optString("key").orEmpty()
                touched.add(key);counters[key]=(counters[key]?:0)+1
            }
            safeHome=returnsHome
            return ChallengeRecoveryPolicy.deferredAdvancedOwner(owners,day,nativePanel)==parked
        }
        override suspend fun leaveVerifiedDetail():Boolean = safeHome
        override fun navigable()=safeHome
    }

    @Test fun legacyMaxWithoutReturnPlusParkedAndAnonymousWindowEnterOneGuardedAttempt()=runBlocking {
        val s=Scene()
        val original=s.old.toString()
        assertEquals(2,s.owners.size)
        assertEquals(Outcome.SHARED_WAIT,ParkedResumeStartup.run(s))
        assertEquals(1,s.observes)
        assertEquals(1,s.opens)
        assertEquals(listOf("WALK|2km","WALK|4km"),s.touched)
        assertEquals(original,s.old.toString())
        // Restart/process retry cannot repeat the probe for this old parked attempt.
        assertEquals(Outcome.SHARED_WAIT,ParkedResumeStartup.run(s))
        assertEquals(1,s.opens)
    }

    @Test fun fullOldOwnerQuotaOrCoveredModalNeverTouchesEitherOwner()=runBlocking {
        val missingRemoval=Scene().apply{ResumeQuota.anchor(parked)?.remove("nativeRecoveryRemovedAt")}
        for(s in listOf(Scene().apply{counters["WALK|2km"]=5},
            Scene().apply{frame=Surface.NATIVE_DISABLED_OR_OCCLUDED},missingRemoval)){
            assertEquals(Outcome.SHARED_WAIT,ParkedResumeStartup.run(s))
            assertTrue(s.touched.isEmpty())
            assertEquals(0,s.opens)
        }
    }

    @Test fun historicContenderWithoutNativeIdDoesNotBlockNormalOfficialResumeBudget()=runBlocking {
        val s=Scene()
        // The actual archived legacy vote keeps its attempt key and budget even if its UI identity is absent.
        ResumeQuota.anchor(s.old)?.remove("officialBinding")
        assertEquals(Outcome.SHARED_WAIT,ParkedResumeStartup.run(s))
        assertEquals(1,s.opens)
        assertEquals(2,s.touched.size)
        assertNull(ChallengeRecoveryPolicy.deferredAdvancedOwner(s.owners,day,OfficialChallengeIdentity(3959,1840273380,5)))
    }

    @Test fun productionSequenceReportsOneSharedWaitInsteadOfFourFailedColumnsOrDailyAds()=runBlocking {
        val s=Scene().apply{counters["WALK|2km"]=5}
        val actions=mutableListOf<String>()
        val actual=RoutineSequence(object:RoutinePort{
            override fun sameDate()=true
            override fun stopped()=false
            override suspend fun progress(stage:String,result:RoutineStepResult){actions.add(stage+":"+result.state)}
            override suspend fun startup()=ParkedResumeStartup.waitStep(ParkedResumeStartup.run(s))
                ?:RoutineStepResult("DEFERRED","original travel-first order")
            override suspend fun challenges()=error("Do not enter four blocked columns")
            override suspend fun ads()=error("Do not enter ads through the same blocked surface")
            override suspend fun rewards(blockedBefore:Boolean)=error("Do not operate rewards behind the modal")
        }).run()
        assertEquals(listOf("STARTUP:RUNNING","STARTUP:BLOCKED"),actions)
        assertEquals(ParkedResumeStartup.WAIT_REASON,actual.detail)
        assertEquals(setOf("STARTUP"),actual.steps.keys)
        assertEquals(0,s.opens)
    }

    @Test fun latePromptAtInventoryDecisionUsesSameHandlerAndDiscardsOldOwners()=runBlocking {
        val s=Scene().apply{frame=Surface.ABSENT;returnsHome=true}
        assertEquals(Surface.ABSENT,s.surface()) // Earlier startup observation saw nothing.
        s.frame=Surface.NATIVE_READY             // The prompt arrives during MAX/old-task review.
        var reads=0
        val owners=ParkedResumeStartup.inventoryForArbitration({
            reads++
            ParkedResumeStartup.Inventory(if(s.frame==Surface.ABSENT)emptyList() else s.owners,
                s.frame!=Surface.ABSENT,true)
        },{
            val accepted=ParkedResumeStartup.run(s)==Outcome.PAGE_READY
            if(accepted)s.frame=Surface.ABSENT
            accepted
        })
        assertEquals(emptyList<JSONObject>(),owners)
        assertEquals(1,s.opens)
        assertEquals(2,reads)
        assertEquals(listOf("WALK|2km","WALK|4km"),s.touched)
    }

    @Test fun persistentCaptionAfterOneHandlerNeverFallsBackToOldArbitration()=runBlocking {
        var calls=0
        var reads=0
        try {
            ParkedResumeStartup.inventoryForArbitration({
                reads++
                ParkedResumeStartup.Inventory(listOf("unproven-older","parked-worker"),true,true)
            },{calls++;true})
            fail("persistent caption must be reported as shared wait")
        }catch(e:IllegalStateException){assertEquals(ParkedResumeStartup.WAIT_REASON,e.message)}
        assertEquals(1,calls)
        assertEquals(2,reads)
        var navigations=0
        try {
            ParkedResumeStartup.recheckNavigationOnce{
                navigations++
                StartupResult(false,"UNCONFIRMED",0,StartupAdSequence.CHALLENGE_RESUME)
            }
            fail("second native gate must report shared wait")
        }catch(e:IllegalStateException){assertEquals(ParkedResumeStartup.WAIT_REASON,e.message)}
        assertEquals(1,navigations)
    }

    @Test fun exactNativeResultIsNotPageReleaseAndAbsentSurfaceLeavesNormalOrder()=runBlocking {
        val exact=OfficialChallengeIdentity(3957,1840424881,2)
        val s=Scene().apply{nativePanel=exact}
        assertEquals(Outcome.SHARED_WAIT,ParkedResumeStartup.run(s))
        val page=Scene().apply{returnsHome=true}
        assertEquals(Outcome.PAGE_READY,ParkedResumeStartup.run(page))
        val existing=Scene().apply{frame=Surface.ABSENT;nativePanel=exact;this.existing=true;safeHome=true}
        assertEquals(Outcome.PAGE_READY,ParkedResumeStartup.run(existing));assertEquals(0,existing.opens)
        val unrelated=Scene().apply{frame=Surface.ABSENT;nativePanel=exact.copy(participationId=999);this.existing=true}
        assertEquals(Outcome.UNCHANGED,ParkedResumeStartup.run(unrelated));assertEquals(0,unrelated.opens)
    }
}
