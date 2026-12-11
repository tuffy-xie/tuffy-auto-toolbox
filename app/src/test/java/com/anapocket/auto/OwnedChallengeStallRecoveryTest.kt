package com.anapocket.auto

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OwnedChallengeStallRecoveryTest {
    private val P=StalledAdRestartPolicy
    @Test fun primaryReservationCanOnlyRecoverItsAlreadyOpenedTargetThroughExistingStop() {
        val day="2026-12-11";val target="2026-12-12";val run="TMprimary"
        val pass=ReserveDay.Pass(day,target,run)
        fun eligible(p:ReserveDay.Pass=pass,ledger:String=target,phone:String=day,
            minute:Int=TomorrowWindowPolicy.STOP_MINUTE-1,controller:String?=run)=
            P.primaryReservationWatch(p,ledger,phone,minute,controller)
        assertTrue(eligible())
        assertFalse(DayFirstGrid.newUnitRoom(TomorrowWindowPolicy.STOP_MINUTE-1))
        assertFalse(eligible(minute=TomorrowWindowPolicy.STOP_MINUTE))
        assertFalse(eligible(phone=target));assertFalse(eligible(ledger=day));assertFalse(eligible(controller="TMother"))
        assertFalse(eligible(pass.copy(target=day),ledger=day))
        assertFalse(eligible(pass.copy(manualUnit={true})))
        assertFalse(eligible(pass.copy(gridQuick={true},gridContinue={true})))
        assertFalse(eligible(pass.copy(run="RTwrong"),controller="RTwrong"))
    }
    @Test fun sameTerminalRowIsIneligibleWithoutThisWatchAndFreshPhysicalDeparture() {
        fun may(reason:String="ad_timeout_95s",live:Boolean=true,dispatch:Boolean=true,departure:Boolean=true,
            unknown:Boolean=true,prior:Boolean=false)=P.ownedWatchTimeout(reason,live,dispatch,departure,unknown,prior)
        assertTrue(may())
        assertTrue(may("ad_part_timeout_95s"))
        assertTrue(may("ad_timeout_300s"))
        assertFalse(may(live=false))
        assertFalse(may(dispatch=false))
        assertFalse(may(departure=false))
        assertFalse(may(unknown=false))
        assertFalse(may(prior=true))
        listOf("official_limit","user_stopped","account_safety_human_required","completion_not_confirmed","dispatch_interrupted")
            .forEach{assertFalse(it,may(it))}
    }
    @Test fun sameInWatchQuietEvidenceCannotBeBorrowedFromAnEarlierGeneration() {
        val t=StallQuietTracker()
        val measured=StalledAdRestart.WatchSdk(22,"provider",30,4)
        val key=measured.digest("tree:quiet")
        assertFalse(t.observe(0,key))
        assertFalse(t.observe(29_999,key))
        assertFalse(t.observe(30_000,measured.copy(generation=31).digest("tree:quiet")))
        assertFalse(t.observe(31_000,measured.copy(window=23).digest("tree:quiet")))
        assertFalse(t.observe(32_000,measured.copy(safety=5).digest("tree:quiet")))
        assertFalse(t.observe(33_000,null))
        assertFalse(t.observe(63_000,key))
        assertTrue(t.observe(93_000,key))
    }
    @Test fun changedCanvasOrUnknownCloseNeverQualifiesForRecents() {
        assertTrue(P.sameMeasuredQuiet("tree+canvas1","tree+canvas1"))
        assertFalse(P.sameMeasuredQuiet("tree+canvas1","tree+canvas2"))
        assertFalse(P.sameMeasuredQuiet(null,null))
        assertFalse(P.sameMeasuredQuiet("tree+canvas1",null))
        assertTrue(P.mayRemoveAfterClose(true,true,true,true))
        assertFalse(P.mayRemoveAfterClose(false,true,true,true)) // Null/ambiguous/other control isn't absence.
        assertFalse(P.mayRemoveAfterClose(true,false,true,true)) // First chance belongs to the real X.
        assertFalse(P.mayRemoveAfterClose(true,true,false,true))
        assertFalse(P.mayRemoveAfterClose(true,true,true,false))
    }
    @Test fun crashOrWindowChangeAfterClaimNeverLeadsToAnotherSystemAction() {
        var present=true
        var used=false
        var recents=0
        fun round(moveDuringCommit:Boolean):Boolean {
            if(!P.attemptRemoval({present}){
                    P.reserve(used,if(used)1 else 0){used=true;if(moveDuringCommit)present=false;true}
                })return false
            return ManagedCleanupPolicy.openOnOriginalSurface({action->action();true},{present}){recents++;true}
        }
        assertFalse(round(true))
        assertTrue(used)
        present=true
        assertFalse(round(false))
        assertEquals(0,recents)
        used=false
        assertTrue(round(false))
        assertEquals(1,recents)
        assertFalse(round(false))
    }
    @Test fun realReservationSeamDoesNotAuthorizeRecentsWhenPixelsChangeDuringDurableClaim()=runBlocking {
        val proof="same tree/canvas-0"
        var canvas=proof
        var claims=0
        var recents=0
        val order=mutableListOf<String>()
        fun claim()=P.reserve(claims>0,claims){order+="persist";claims++;canvas="same tree/canvas-1";true}
        repeat(2){
            val ready=P.decideAfterClaim({true},::claim){
                order+="crop";canvas.takeIf{P.sameMeasuredQuiet(proof,it)}
            }
            if(ready!=null)recents++
        }
        assertEquals(listOf("persist","crop"),order);assertEquals(1,claims);assertEquals(0,recents)
        assertTrue(P.recentOwnedProbe(100,2100));assertFalse(P.recentOwnedProbe(100,2101));assertFalse(P.recentOwnedProbe(100,99))
    }
    @Test fun noHomeOrLaunchWithoutOwnedSuccessfulRemoval() {
        assertFalse(ManagedCleanupPolicy.mayReturnHome(strict=true))
        assertTrue(ManagedCleanupPolicy.mayReturnHome(strict=false))
        for(a in listOf(false,true))for(b in listOf(false,true))for(c in listOf(false,true))
            assertEquals(a&&b&&c,P.mayLaunchAfterRemoval(a,b,c))
    }
    @Test fun newlyAvailableCertifiedCloseUsesExistingWatcherBeforeTimeout() = runBlocking {
        class Watch(val strict:Boolean):AdInteractionPort {
            var ticks=0L;var closes=0;var receipts=0;var terminal=0
            var last:AdFrame?=null
            override fun now()=ticks
            override fun stopped()=false
            override fun preferFirstCertifiedCloseAtTimeout()=strict
            override suspend fun frame()=(if(closes==0)AdFrame(true,false,closeAvailable=ticks>=95_000L,adSurface=true)
                else AdFrame(true,true,watched=4,receipt=true)).also{last=it}
            override fun timeoutFrame(last:AdFrame,frameAt:Long){assertSame(this.last,last);assertEquals(ticks,frameAt);terminal++}
            override suspend fun close():Boolean{closes++;return true}
            override suspend fun receiptObserved(frame:AdFrame,before:Int){receipts++}
            override suspend fun dismissReceipt(){}
            override suspend fun state(state:AdState){}
            override suspend fun pause(ms:Long){ticks+=ms}
        }
        val old=Watch(false)
        assertEquals("ad_timeout_95s",AdInteraction(old).awaitReceipt(3).reason)
        assertEquals(0,old.closes)
        assertEquals(1,old.terminal)
        val new=Watch(true)
        assertTrue(AdInteraction(new).awaitReceipt(3).completed)
        assertEquals(1,new.closes)
        assertEquals(1,new.receipts)
        assertEquals(0,new.terminal)
    }
    @Test fun freshReceiptWindowOrCloseAppearingAtOwnedEdgeBlocksRecentsAndWeakerFallback() {
        for(change in listOf("receipt","replaced_window","fresh_close")){
            var current=true
            var actions=0
            var savedAsStrict=true
            try{
                val armed=P.attemptRemoval({current}){true}
                assertTrue(armed)
                val opened=ManagedCleanupPolicy.openOnOriginalSurface({block->
                    current=false // The deciding view changed after claim, inside the real original-surface gate.
                    block();true
                },{current}){actions++;true}
                assertFalse(change,opened)
                P.keepOwnedHold(required=savedAsStrict)
                if(P.genericMayUse(savedAsStrict))actions++
                fail(change)
            }catch(e:StalledAdRestartPolicy.OwnedWatchUnverified){
                assertTrue(NativeResumeEpisode.held(RoutineStepResult("BLOCKED","diagnostic",false,e.message.orEmpty())))
            }
            assertFalse(P.genericMayUse(savedAsStrict))
            assertEquals(change,0,actions)
        }
        assertTrue(P.genericMayUse(false)) // no change for an unrelated ordinary watchdog row
    }
    @Test fun sameTerminalWatchWiresToCommonExecutorButCanOnlyObserveItsOriginalAfterLaunch() {
        fun source(name:String)=listOf(File("src/main/java/com/anapocket/auto"),File("app/src/main/java/com/anapocket/auto"))
            .map{File(it,name)}.first{it.isFile}.readText()
        val restart=source("StalledAdRestart.kt")
        val owned=restart.substringAfter("suspend fun recoverOwnedChallengeWatch").substringBefore("suspend fun recover(svc")
        assertTrue(owned.contains("removeTaskAndRelaunch(svc,date,run,b,ui,owner,live=::live"))
        assertTrue(owned.contains("strictAdRecovery=originalSdk!=null"))
        assertTrue(owned.contains("stallVerified(svc,date,run,b,::sdk,forceQuietReview=true,ownedProbe=progressProbe"))
        assertTrue(owned.contains("enteredExactCloseStillStuck()&&scene.sdk.current(svc)"))
        assertTrue(owned.contains("sameMeasuredQuiet(measured,progressProbe(true))&&sdk()"))
        assertTrue(owned.contains("if(originalSdk!=null)mark(svc,b,\"RECENTS_REMOVAL_VERIFIED\")"))
        val boost=source("ChallengeBoost.kt")
        assertTrue(boost.contains("observed.first===last"))
        assertTrue(boost.contains("terminalSdk?.takeIf{stallScene()==it}"))
        val watch=boost.substringAfter("val restartSdk=").substringBefore("private suspend fun reserveFreshKey")
        val handback=watch.substringAfter("StalledAdRestart.recoverOwnedChallengeWatch").substringBefore("}catch(e:kotlinx.coroutines.CancellationException)")
        assertTrue(watch.contains("active===a&&activeRow===row"))
        assertTrue(watch.contains("matchedCurrent(current,panel,date)===latest"))
        assertTrue(handback.contains("MatchedOutcome.OFFICIAL_ADVANCED"))
        assertTrue(handback.contains("matchedFrame(panel,::live)!=first"))
        assertTrue(handback.contains("port.receiptObserved("))
        assertTrue(handback.contains("if(officialResumePrompt()!=null)throw StalledAdRestartPolicy.OwnedWatchUnverified()"))
        listOf("recoverOpaque(","awaitResumedBoost(","tapSent(","watch("," boost(").forEach{assertFalse(it,it in handback)}
    }
}
