package com.anapocket.auto

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TodayResumeOrphanTest {
    private val day="2026-12-12"
    private fun card(mission:Long,participant:Long)=CurrentOfficialResume.Card(day,Cat.WALK,"native task",5000,mission,participant)
    private fun t(token:String,owner:String,at:Long,card:CurrentOfficialResume.Card?=null,
        frontier:CurrentOfficialResume.OwnedWatchFrontier?=null)=CurrentOfficialResume.Ticket(token,
        CurrentOfficialResume.Scope(day,day,owner,CurrentOfficialResume.Rail.TODAY,true,mapOf(Cat.WALK to 5000)),
        CurrentOfficialResume.Prompt(23,"android.app.AlertDialog",16,true),at,card,frontier)
    private fun alreadyArchived(state:JSONObject):JSONObject {
        val active=state.getJSONObject("active")
        return state.put("neverSent",JSONObject().put(active.getString("token"),JSONObject(active.toString()))
            .put("unrelated-archive",JSONObject().put("marker","keep old bytes")))
    }

    @Test fun exactUnenteredArchiveAllowsActualProtectedResumeOnceAndKeepsOriginalAudit() {
        val original=t("unentered","previous-controller",10)
        val fresh=t("new","current-controller",20)
        var store=alreadyArchived(CurrentOfficialResume.prepareState(null,original,null)!!)
        val audit=store.getJSONObject("neverSent").toString()
        val preparedBytes=store.toString()
        assertNull(CurrentOfficialResume.retireOrphanPrepared(store,original.token,fresh.scope.owner))
        assertEquals(preparedBytes,store.toString())
        var realActions=0
        fun input()=NativeResumeHandler.runPreparedPhysicalEdge(
            {CurrentOfficialResume.prepareInputState(store,fresh,null)?.let{store=it}!=null},
            {CurrentOfficialResume.edgeState(store,fresh)?.let{store=it}!=null},
            {realActions++;NativeResumeHandler.Dispatch.SENT},
            {error("no rollback after this successful physical effect")},
            {result->CurrentOfficialResume.dispatchState(store,fresh,result==NativeResumeHandler.Dispatch.SENT)
                ?.let{store=it}!=null})
        assertEquals(NativeResumeHandler.Dispatch.SENT,input())
        assertEquals(NativeResumeHandler.Dispatch.NOT_SENT,input())
        assertEquals(1,realActions)
        assertEquals(audit,store.getJSONObject("neverSent").toString())
        assertEquals("SENT",store.getJSONObject("active").getString("phase"))
    }

    @Test fun exactPhysicalPredecessorStillControlsIndependenceAndIsNeverOverwritten() {
        val real=t("old-physical","old-owner",10,card(41,51))
        val orphan=t("unsent-next","stale-owner",20,card(42,52))
        val oldPhysical=CurrentOfficialResume.edgeState(CurrentOfficialResume.prepareState(null,real,null)!!,real)!!
        val staged=alreadyArchived(CurrentOfficialResume.prepareState(oldPhysical,orphan,null)!!)
        val snapshot=staged.toString()
        val earlier=oldPhysical.getJSONObject("active").toString()
        val audit=staged.getJSONObject("neverSent").toString()
        val oldHistory=staged.getJSONObject("history").toString()
        assertNull(CurrentOfficialResume.prepareInputState(staged,t("same","new-owner",30,card(41,51)),null))
        assertNull(CurrentOfficialResume.prepareInputState(staged,t("anonymous","new-owner",31),null))
        assertEquals(snapshot,staged.toString())
        val independent=CurrentOfficialResume.prepareInputState(staged,t("distinct","new-owner",32,card(43,53)),null)!!
        assertEquals("AFTER_INDEPENDENT_CURRENT_CARD",independent.getJSONObject("active").getString("admission"))
        assertEquals(real.token,independent.getJSONObject("active").getString("replaces"))
        assertEquals(earlier,independent.getJSONObject("history").getJSONObject(real.token).toString())
        assertEquals(oldHistory,independent.getJSONObject("history").toString())
        assertEquals(audit,independent.getJSONObject("neverSent").toString())
        assertEquals(snapshot,staged.toString())
    }

    @Test fun sameTokenPhysicalHistoryContradictsNeverSentAndPreventsActualResumeInput() {
        val original=t("old-token","old-owner",10)
        val fresh=t("fresh","current-owner",20)
        val prepared=CurrentOfficialResume.prepareState(null,original,null)!!
        val oldEdge=CurrentOfficialResume.edgeState(prepared,original)!!
        var old=alreadyArchived(prepared).put("history",JSONObject()
            .put(original.token,JSONObject(oldEdge.getJSONObject("active").toString())))
        val contradictory=old.toString()
        var actionCount=0
        fun physical()=NativeResumeHandler.runPreparedPhysicalEdge(
            {CurrentOfficialResume.prepareInputState(old,fresh,null)?.let{old=it}!=null},
            {CurrentOfficialResume.edgeState(old,fresh)?.let{old=it}!=null},
            {actionCount++;NativeResumeHandler.Dispatch.SENT},
            {error("no commit from a contradicted prior")},
            {sent->CurrentOfficialResume.dispatchState(old,fresh,sent==NativeResumeHandler.Dispatch.SENT)
                ?.let{old=it}!=null})
        assertEquals(NativeResumeHandler.Dispatch.NOT_SENT,physical())
        assertEquals(0,actionCount)
        assertEquals(contradictory,old.toString())
        val inertBytes=old.getJSONObject("active").toString()
        old.put("history",JSONObject().put(original.token,JSONObject(inertBytes)))
        val neutralProof=CurrentOfficialResume.Neutral("same service",day,8L,9L,23,"NATIVE_LIST")
        val recorded=CurrentOfficialResume.parkNeutral(oldEdge,original.token,fresh.scope.owner,neutralProof)!!
        old.put("neutralObserved",JSONObject(recorded.getJSONObject("neutralObserved").toString()))
        val withPhysicalMarker=old.toString()
        assertEquals(NativeResumeHandler.Dispatch.NOT_SENT,physical())
        assertEquals(0,actionCount)
        assertEquals(withPhysicalMarker,old.toString())
        val unrelated=t("unrelated-physical","third-owner",12)
        val unrelatedEdge=CurrentOfficialResume.edgeState(CurrentOfficialResume.prepareState(null,unrelated,null)!!,unrelated)!!
        val unrelatedMarker=CurrentOfficialResume.parkNeutral(unrelatedEdge,unrelated.token,fresh.scope.owner,neutralProof)!!
        old.put("neutralObserved",JSONObject(unrelatedMarker.getJSONObject("neutralObserved").toString()))
        assertEquals(NativeResumeHandler.Dispatch.SENT,physical())
        assertEquals(1,actionCount)
        assertEquals(inertBytes,old.getJSONObject("history").getJSONObject(original.token).toString())
    }

    @Test fun archiveConflictMalformedLinkOrAnyRetainedPhysicalEvidenceCannotUseThisPath() {
        val old=t("pending","past-owner",11)
        val here=t("fresh","current-owner",21)
        fun prepared()=CurrentOfficialResume.prepareState(null,old,null)!!
        fun reject(state:JSONObject){
            val original=state.toString()
            assertNull(CurrentOfficialResume.prepareInputState(state,here,null))
            assertEquals(original,state.toString())
        }
        val conflict=alreadyArchived(prepared())
        conflict.getJSONObject("neverSent").getJSONObject(old.token).put("window",100)
        reject(conflict)
        val missing=prepared()
        missing.getJSONObject("active").put("replaces","missing-in-history")
        reject(alreadyArchived(missing))
        val provider=prepared()
        provider.getJSONObject("active").put("firstProvider",JSONObject().put("observedSdkUptime",40L))
        reject(alreadyArchived(provider))
        val bad=prepared()
        bad.getJSONObject("active").put("accepted",true)
        reject(alreadyArchived(bad))
        val f=CurrentOfficialResume.OwnedWatchFrontier(day,day,old.scope.owner,Cat.WALK,41,51,2,"physical")
        val withFrontier=CurrentOfficialResume.prepareState(null,old.copy(ownedWatchFrontier=f),null)!!
        reject(alreadyArchived(withFrontier))
        reject(alreadyArchived(CurrentOfficialResume.edgeState(prepared(),old)!!))
    }
}
