
package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

class NativeDailyLoadingRestartTest {
    private val row=AdAttempt("AD-source","2026-12-09",1,100_000L,AdState.UNCONFIRMED,
        finishedAt=195_000L,failureReason=AdSignals.NATIVE_LOADING_TIMEOUT,officialBefore=0,
        dispatchPhase="DISPATCHED")
    @Test fun onlyFreshUnconfirmedNativeTimeoutIsARecoveryCandidate() {
        assertTrue(StalledAdRestartPolicy.nativeLoadingCandidate(row,215_000L))
        listOf(row.copy(dispatchPhase="ARMED"),row.copy(adDepartureObserved=true),
            row.copy(rewardConfirmed=true),row.copy(completed=true),row.copy(finishedAt=0),
            row.copy(officialBefore=25),row.copy(failureReason="ad_timeout_95s")).forEach{
            assertFalse(StalledAdRestartPolicy.nativeLoadingCandidate(it,215_000L))
        }
        assertFalse(StalledAdRestartPolicy.nativeLoadingCandidate(row,194_999L))
        assertFalse(StalledAdRestartPolicy.nativeLoadingCandidate(row,795_000L))
    }
    @Test fun onlyOriginalLiveWindowOfSameAttemptAndControllerCanAuthorizeNativeRecovery() {
        val key=StalledAdRestart.dailyKey(row.date,row)
        val proof=StalledAdRestartPolicy.NativeLoadingProof("routine-A",key,NativeLoadingObservation(81,100_000L))
        fun allows(p:StalledAdRestartPolicy.NativeLoadingProof?,window:Int?=81,controller:String="routine-A",
                   attempt:AdAttempt=row,elapsed:Long=110_000L)=
            p?.matches(controller,StalledAdRestart.dailyKey(attempt.date,attempt),window,elapsed)==true
        assertTrue(allows(proof))
        assertTrue(allows(proof,elapsed=160_000L))
        assertFalse(allows(null)) // fresh process / different routine invocation has no observation
        assertFalse(allows(proof,window=null))
        assertFalse(allows(proof,window=82)) // identical-looking loader replaced the timed-out window
        assertFalse(allows(proof,controller="routine-retry"))
        for(other in listOf(row.copy(runId="another-ad"),row.copy(index=2),row.copy(startedAt=row.startedAt+1),row.copy(date="2026-12-10")))
            assertFalse(allows(proof,attempt=other))
        assertFalse(allows(proof,elapsed=99_999L))
        assertFalse(allows(proof,elapsed=160_001L))
        assertFalse(allows(StalledAdRestartPolicy.NativeLoadingProof("routine-A",key,NativeLoadingObservation(-1,100_000L)),window=-1))
    }
    @Test fun reservationRaceRefusesAllSystemActionsAndValidCleanupDoesNotRequireTheLoaderInsideRecents() {
        val key=StalledAdRestart.dailyKey(row.date,row)
        val proof=StalledAdRestartPolicy.NativeLoadingProof("routine",key,NativeLoadingObservation(81,100_000L))
        fun actions(swap:Boolean,ownerRuns:Boolean=true,osAccepts:Boolean=true):List<String>{
            val actions=mutableListOf<String>()
            var window:Int?=81
            fun original()=proof.matches("routine",key,window,100_001L)
            assertTrue(original()) // pre-reservation check has passed
            val opened=ManagedCleanupPolicy.openOnOriginalSurface({block->
                if(swap)window=82 // changed after reservation and before the actual owned action
                if(ownerRuns)block()
                true // an ownership callback can report true even when it did not execute the block
            },::original){
                actions+="Recents";window=null;osAccepts
            }
            if(!opened)return actions
            actions+="swipe";actions+="HOME";return actions
        }
        assertTrue(actions(true).isEmpty())
        assertTrue(actions(false,ownerRuns=false).isEmpty())
        assertEquals(listOf("Recents"),actions(false,osAccepts=false))
        assertEquals(listOf("Recents","swipe","HOME"),actions(false))
    }
    @Test fun nativeCleanupRefusalReturnsBeforeCardAndHomeActions(){
        val roots=listOf(java.io.File("src/main/java/com/anapocket/auto"),java.io.File("app/src/main/java/com/anapocket/auto"))
        val file=roots.map{java.io.File(it,"ManagedAppCleanup.kt")}.first{it.isFile}
        val run=file.readText().substringAfter("suspend fun run(svc:").substringBefore("suspend fun clearOthers(")
        val guard=run.indexOf("ManagedCleanupPolicy.openOnOriginalSurface(::act,originalBeforeRecents)")
        val abort=run.indexOf("return out.put(\"removalStage\",\"ORIGINAL_SURFACE_OR_RECENTS_NOT_CONFIRMED\")")
        assertTrue(guard>=0&&abort>guard)
        assertTrue(run.indexOf("val cards=nodes.filter")>abort)
        assertTrue(run.indexOf("GLOBAL_ACTION_HOME")>abort)
    }
    @Test fun sameIncidentSharesFenceAndNeverAllowsReplacement() {
        var committed=false
        fun claim()=StalledAdRestartPolicy.reserve(committed,if(committed)1 else 0){committed=true;true}
        assertTrue(claim())
        assertFalse(claim())
        assertFalse(OfficialLoadFailurePolicy.reviewable(row))
        assertFalse(OfficialLoadFailurePolicy.canReserve(0,0,true,false,listOf(row),setOf(OfficialLoadFailurePolicy.key(row))))
        assertFalse(OfficialLoadFailurePolicy.mayReviewBlank(listOf(row),row.date,row.date,0,true,false,2_000_000L,emptySet(),true))
    }
}

