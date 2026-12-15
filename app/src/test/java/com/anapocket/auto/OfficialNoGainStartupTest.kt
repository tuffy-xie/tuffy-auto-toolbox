package com.anapocket.auto

import java.io.File
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class OfficialNoGainStartupTest {
    private val day="2026-12-15"
    private val t=Instant.parse("2026-12-14T15:28:10Z").toEpochMilli()
    private val identity=OfficialChallengeIdentity(3960,1838863318,4)
    private val steps=listOf(50,50,50,50,100)
    private val labels=listOf("5\u56de\u76ee\u306e\u30d6\u30fc\u30b9\u30c8",
        "\u73fe\u5728\u306e\u30c1\u30e3\u30ec\u30f3\u30b8\u9054\u6210\u5f8c\u306e\u5831\u916c\uff1a250pt")+steps.map{"+${it}pt"}

    private fun parked():JSONObject {
        val key="WALK|1km"
        val ad=JSONObject().put("index",6).put("runId","CH-original").put("startedAt",t)
            .put("state","UNCONFIRMED").put("offeredBefore",250).put("expectedOfferedAfter",350)
            .put("dispatchPhase","DISPATCHED").put("adDepartureObserved",true)
            .put("resumeAbandoned",true).put("previousFailure","ad_timeout_95s")
            .put("resumeAbandonReason","prompt_may_belong_to_another_open_interruption")
            .put("boostSteps",JSONArray().apply{steps.forEach{put(it)}})
            .put("officialBinding",OfficialChallengeBinding.reserve(identity,day,key,"CH-original",6,
                t,"RT-original",4,250,false,t))
        val ads=JSONArray().apply{repeat(5){put(JSONObject().put("confirmed",true))};put(ad)}
        return JSONObject().put("key",key).put("date",day).put("joined",true).put("boost",4)
            .put("state","AD_BUDGET_REACHED").put("offeredReward",250).put("ads",ads)
    }

    @Test fun unchangedOrdinalOnlyBecomesEligibleForNoGainAfterAnOfficialResume() {
        val row=parked()
        assertNull(ChallengeRecoveryPolicy.deferredAdvancedOwner(listOf(row),day,identity))
        assertNull(ChallengeRecoveryPolicy.deferredPanelOwner(listOf(row),day,identity,afterOfficialResume=false))
        assertEquals(row,ChallengeRecoveryPolicy.deferredPanelOwner(listOf(row),day,identity,afterOfficialResume=true))
        assertNull(ChallengeRecoveryPolicy.deferredPanelOwner(listOf(row),day,identity.copy(participationId=999),afterOfficialResume=true))
        assertNull(ChallengeRecoveryPolicy.deferredPanelOwner(listOf(row),day,identity.copy(boostCount=3),afterOfficialResume=true))
        assertEquals("NO_GAIN",OpaqueRecoveryPolicy.outcome(4,250,350,steps,labels).toString())
        assertNull(OpaqueRecoveryPolicy.outcome(4,250,350,steps,emptyList()))
        assertFalse(ChallengeRecoveryPolicy.nextAfterOfficialNoGain(row,day,identity,labels))
        ResumeQuota.anchor(row)!!.put("officialNoGain",true).put("state","FAILED")
            .put("resumeDeferredOutcomeObserved","NO_GAIN")
        row.put("state","JOINED")
        assertTrue(ChallengeRecoveryPolicy.nextAfterOfficialNoGain(row,day,identity,labels))
        assertFalse(ChallengeRecoveryPolicy.nextAfterOfficialNoGain(row,day,identity,emptyList()))
        assertFalse(ChallengeRecoveryPolicy.nextAfterOfficialNoGain(row,day,identity.copy(participationId=999),labels))
    }

    @Test fun actualDispatchTargetAndKnownButCoveredCaptionAreSeparateFromUnchangedPage() {
        val old=ParkedResumeStartup.Target(10,400,300,500,380)
        val shifted=old.copy(top=520,bottom=600)
        assertTrue(ParkedResumeStartup.targetStillMatches(old,old,true,true))
        assertFalse(ParkedResumeStartup.targetStillMatches(old,shifted,true,true))
        assertFalse(ParkedResumeStartup.targetStillMatches(old,old.copy(window=11),true,true))
        assertFalse(ParkedResumeStartup.targetStillMatches(old,old,false,true))
        assertFalse(ParkedResumeStartup.targetStillMatches(old,old,true,false))
        assertEquals(ParkedResumeStartup.Surface.NATIVE_DISABLED_OR_OCCLUDED,
            ParkedResumeStartup.nativeSurface(seenCaption=true,ready=false))
        assertEquals(ParkedResumeStartup.Surface.ABSENT,
            ParkedResumeStartup.nativeSurface(seenCaption=false,ready=false))
        assertTrue(ChallengeRecoveryPolicy.visibleResumeHasRestartProof(0,0,false,0,0))
        assertTrue(ChallengeRecoveryPolicy.visibleResumeHasRestartProof(1,0,false,0,0))
        assertTrue(ChallengeRecoveryPolicy.visibleResumeHasRestartProof(1,0,true,100,200))
        assertFalse(ChallengeRecoveryPolicy.visibleResumeHasRestartProof(1,0,true,200,100))
        assertFalse(ChallengeRecoveryPolicy.visibleResumeHasRestartProof(0,1,false,0,0))
    }

    @Test fun advanceAndFinalMaxRouteWithoutOrdinaryDetailControls() {
        val row=parked().put("state","JOINED").put("boost",2).put("offeredReward",150)
        val ad=ResumeQuota.anchor(row)!!
        ad.put("confirmed",true).put("state","REWARD_CONFIRMED").put("resumeDeferredOutcomeObserved","ADVANCED")
        val normal=labels.map{it.replace("5\u56de\u76ee","3\u56de\u76ee").replace("250pt","150pt")}
        assertEquals(ChallengeRecoveryPolicy.ParkedTravelRoute.NEXT_BOOST,
            ChallengeRecoveryPolicy.parkedTravelRoute(row,day,identity.copy(boostCount=2),normal))
        assertNull(ChallengeRecoveryPolicy.parkedTravelRoute(row,day,identity.copy(boostCount=2,participationId=999),normal))
        row.put("state","BOOST_MAX_CONFIRMED").put("boost",5).put("offeredReward",350).put("maxFinalPending",true)
        val max=listOf("\u30c1\u30e3\u30ec\u30f3\u30b8\u9054\u6210\u5f8c\u306e\u5831\u916c\u304c\u6700\u5927\u5024\u306b\u5230\u9054\u3057\u307e\u3057\u305f\uff01")
        assertEquals(ChallengeRecoveryPolicy.ParkedTravelRoute.FINAL_MAX,
            ChallengeRecoveryPolicy.parkedTravelRoute(row,day,identity.copy(boostCount=5),max))
        assertNull(ChallengeRecoveryPolicy.parkedTravelRoute(row,day,identity.copy(boostCount=5),emptyList()))
    }

    @Test fun archivedDeviceProvesNoGainThenNewOrdinalThenNextCard() {
        val path=System.getProperty("b18j.nogain.fixture")
        assumeTrue(path!=null)
        fun raw(name:String)=File(path!!,name).readLines(Charsets.UTF_8)
        fun json(line:String)=JSONObject(line.substring(line.indexOf('{')))
        assertTrue(raw("travel09.log")[2].contains("relaxed_resume_tap try=1/5"))
        val logs=raw("travel10.log")
        val reviewed=json(logs[0])
        val old=reviewed.getJSONArray("ads").getJSONObject(5)
        assertEquals(4,reviewed.getInt("boost"))
        assertEquals("NO_GAIN",old.getString("officialPromptOutcome"))
        assertTrue(old.getBoolean("officialNoGain"))
        assertFalse(old.getBoolean("confirmed"))
        val dispatched=json(logs[3]).getJSONArray("ads").getJSONObject(6)
        assertEquals(7,dispatched.getInt("index"))
        val completed=json(logs[12])
        assertEquals(5,completed.getInt("boost"))
        assertTrue(completed.getJSONArray("ads").getJSONObject(6).getBoolean("confirmed"))
        assertEquals(2000,json(raw("travel13.log")[8]).getInt("meters"))
    }
}
