package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * User acceptance 12/06 02:58 item 2: ANA's own 「再開する」 for one interrupted attempt of one card.
 * The loop under test is the production [ResumeTapLoop] used by ChallengeTaskController.relaxedResume; only ANA and the
 * ledger are simulated. The ledger outlives every run: a new [Port] over the same [Ledger] is an ANA restart crash,
 * a routine retry or a killed process.
 */
class ResumeTapLimitAcceptanceTest {
    private val limit=ChallengeRecoveryPolicy.RESUME_TAP_LIMIT

    /** What survives a restart or a routine retry: the persisted count, and what ANA actually received. */
    class Ledger { var count=0; var tapsSent=0; var abandoned=false; val asides=mutableListOf<Pair<Boolean,String>>() }

    class Port(val l:Ledger, val prompt:()->Boolean={true}, val resolvesAtTap:Int?=null, val restartOk:()->Boolean={true},
        val killAfterConsume:Boolean=false, val retryAtRestart:Int?=null, val otherWriter:((Ledger,Int)->Unit)?=null,
        val other:()->Boolean={false}, val stop:()->Boolean={false}, val writeOk:Boolean=true,
        val tapRefusedForToday:Boolean=false):ResumeTapPort {
        var restarts=0; var promptChecks=0; val notes=mutableListOf<String>()
        override fun used()=l.count
        override fun otherOpen()=other()
        override fun stopped()=stop()
        override suspend fun promptShown():Boolean{promptChecks++;return prompt()}
        override fun consume(used:Int):Boolean{otherWriter?.invoke(l,used)
            if(l.count!=used)return false
            l.count=used+1;return true}
        override suspend fun tapResume():ResumeTapResult{
            if(killAfterConsume)throw IllegalStateException("process_killed_between_count_and_tap")
            if(tapRefusedForToday)return ResumeTapResult.REFUSED_FOR_TODAY
            // Every tap ANA receives was counted first, and never beyond the limit.
            assertTrue("tap ${l.tapsSent+1} was not counted first",l.tapsSent<l.count)
            assertTrue("sixth tap",l.tapsSent<5)
            l.tapsSent++;return ResumeTapResult.SENT
        }
        override suspend fun resolved()=resolvesAtTap!=null&&l.tapsSent>=resolvesAtTap
        override suspend fun restart():Boolean{restarts++
            if(retryAtRestart==restarts)throw IllegalStateException("routine_retry")
            return restartOk()}
        override suspend fun setAside(restart:Boolean,why:String):Boolean{if(!writeOk)return false;l.abandoned=true;l.asides+=restart to why;return true}
        override fun note(tag:String,detail:String){notes+=tag}
    }
    private fun run(p:Port)=runBlocking{ResumeTapLoop.run(p)}

    @Test fun theLimitIsFive(){assertEquals(5,limit)}

    @Test fun dispatchRefusedForTodayLeavesAnaAloneEvenAtTheFifthCount(){
        for(initialCount in listOf(0,4)){
            val ledger=Ledger().apply{count=initialCount}
            val port=Port(ledger,tapRefusedForToday=true)
            assertEquals(ResumeEnd.SET_ASIDE,run(port))
            assertEquals(initialCount+1,ledger.count)
            assertEquals(0,ledger.tapsSent)
            assertEquals(0,port.restarts)
            assertEquals(listOf(false to "prompt_may_belong_to_another_open_interruption"),ledger.asides)
        }
    }

    @Test fun theCountSurvivesAnaRestartsAndWholeRunRetriesAndNeverReachesASixthTap(){
        val l=Ledger()
        // Run 1: two taps, then the routine is retried while ANA restarts (the run throws).
        assertThrows(IllegalStateException::class.java){run(Port(l,retryAtRestart=2))}
        assertEquals(2,l.count);assertEquals(2,l.tapsSent);assertFalse(l.abandoned)
        // Run 2 (whole-run retry, same card, same interruption): continues at tap 3, not at tap 1.
        val p2=Port(l)
        assertEquals(ResumeEnd.SET_ASIDE,run(p2))
        assertEquals(5,l.count);assertEquals(5,l.tapsSent)
        assertEquals(2,p2.restarts) // 3→restart→4→restart→5, then the limit: no restart before a tap that will not come
        assertEquals(listOf(true to "tap_limit_reached"),l.asides)
        // Run 3, 4: any later retry is set aside before looking for the prompt or tapping.
        repeat(2){val p=Port(l);assertEquals(ResumeEnd.SET_ASIDE,run(p));assertEquals(0,p.promptChecks)}
        assertEquals(5,l.tapsSent)
    }

    @Test fun aKillBetweenTheCountAndTheTapUsesUpTheCountNotASixthTap(){
        val l=Ledger()
        repeat(limit){assertThrows(IllegalStateException::class.java){run(Port(l,killAfterConsume=true))}}
        assertEquals(5,l.count);assertEquals(0,l.tapsSent)
        val p=Port(l)
        assertEquals(ResumeEnd.SET_ASIDE,run(p));assertEquals(0,l.tapsSent);assertEquals(0,p.promptChecks)
    }

    @Test fun startingAtFourGivesExactlyOneTapThenSetAside(){
        val l=Ledger().apply{count=4;tapsSent=4}
        val p=Port(l)
        assertEquals(ResumeEnd.SET_ASIDE,run(p))
        assertEquals(5,l.tapsSent);assertEquals(0,p.restarts);assertEquals(listOf(true to "tap_limit_reached"),l.asides)
    }

    @Test fun aSuccessfulResumeEndsAtOnce(){
        val l=Ledger();val p=Port(l,resolvesAtTap=1)
        assertEquals(ResumeEnd.RESOLVED,run(p))
        assertEquals(1,l.tapsSent);assertEquals(0,p.restarts);assertFalse(l.abandoned)
        val l3=Ledger();val p3=Port(l3,resolvesAtTap=3)
        assertEquals(ResumeEnd.RESOLVED,run(p3))
        assertEquals(3,l3.tapsSent);assertEquals(2,p3.restarts);assertTrue(l3.asides.isEmpty())
        // The fifth tap may still succeed.
        val l5=Ledger();assertEquals(ResumeEnd.RESOLVED,run(Port(l5,resolvesAtTap=5)));assertEquals(5,l5.tapsSent);assertFalse(l5.abandoned)
    }

    @Test fun everyOtherDeadEndSetsOnlyThisCardAsideWithoutLooping(){
        // ANA's prompt is not there: nothing tapped.
        Ledger().let{l->assertEquals(ResumeEnd.SET_ASIDE,run(Port(l,prompt={false})));assertEquals(0,l.tapsSent)
            assertEquals(listOf(false to "prompt_absent"),l.asides)}
        // The restart between taps fails.
        Ledger().let{l->val p=Port(l,restartOk={false});assertEquals(ResumeEnd.SET_ASIDE,run(p))
            assertEquals(1,l.tapsSent);assertEquals(1,p.restarts);assertEquals(listOf(false to "restart_failed"),l.asides)}
        // The count could not be written (ledger row moved backwards / write refused): never tapped uncounted.
        Ledger().let{l->assertEquals(ResumeEnd.SET_ASIDE,run(Port(l,otherWriter={x,_->x.count=-1})));assertEquals(0,l.tapsSent)
            assertEquals(listOf(false to "count_not_recorded"),l.asides)}
        // Another writer counted taps meanwhile: re-read, and the limit still holds.
        Ledger().let{l->val p=Port(l,otherWriter={x,used->if(used==1)x.count=5})
            assertEquals(ResumeEnd.SET_ASIDE,run(p))
            assertEquals(1,l.tapsSent);assertTrue("count_moved" in p.notes);assertEquals(listOf(true to "tap_limit_reached"),l.asides)}
    }

    private fun row(key:String,ad:JSONObject)=JSONObject().put("key",key).put("date","2026-12-06").put("cat","CAR")
        .put("state","AD_BUDGET_REACHED").put("boost",3).put("ads",JSONArray().put(ad))
    private fun failedAd()=JSONObject().put("index",1).put("state","UNCONFIRMED").put("reason","ad_timeout_95s")
        .put("confirmed",false).put("initialJoin",false).put("officialPromptResumeRequests",5)

    @Test fun sharedResolverCanReconsiderOnlyTheOriginalUnsettledBoostDeferredForAmbiguity(){
        val attempt = failedAd().put("runId", "CH_original").put("startedAt", 42).put("dispatchPhase", "DISPATCHED")
            .put("officialPromptResumeRequests", 0).put("resumeAbandoned", true).put("adDepartureObserved", true)
            .put("resumeAbandonReason", "prompt_may_belong_to_another_open_interruption")
        val original = row("WALK|1km", attempt)
        val competing = row("MOV_ANY|20km", failedAd().put("state", "FAILED").put("reason", "official_error_dialog"))
        assertTrue(ChallengeRecoveryPolicy.otherOpen(listOf(original, competing), original.getString("key")))
        assertTrue(ChallengeRecoveryPolicy.setAsideForSharedPrompt(original))

        fun changed(field: String, value: Any) =
            row("WALK|1km", JSONObject(attempt.toString()).put(field, value))
        for (reason in listOf("tap_limit_reached", "restart_failed", "prompt_absent")) {
            assertFalse(ChallengeRecoveryPolicy.setAsideForSharedPrompt(changed("resumeAbandonReason", reason)))
        }
        for (field in listOf("initialJoin", "confirmed", "officialNoGain", "resumeCloseTapped", "resumeCloseIntent")) {
            assertFalse(ChallengeRecoveryPolicy.setAsideForSharedPrompt(changed(field, true)))
        }
        assertFalse(ChallengeRecoveryPolicy.setAsideForSharedPrompt(changed("resumeAbandoned", false)))
        assertFalse(ChallengeRecoveryPolicy.setAsideForSharedPrompt(changed("adDepartureObserved", false)))
    }

    @Test fun atTheLimitOnlyThatCardIsLeftPendingAndIndependentTasksGoOn(){
        val held=failedAd()
        val other=failedAd().put("officialPromptResumeRequests",1)
        // Before the set-aside both rows hold navigation, the reward claim and the daily ads (hasUnresolvedAd).
        assertTrue(ChallengeStore.unconfirmedAd(row("CAR|a",held)));assertTrue(TravelSelection.unresolvedTravelAd(held))
        held.put("resumeAbandoned",true)
        assertFalse(ChallengeStore.unconfirmedAd(row("CAR|a",held)))
        assertFalse(ChallengeStore.navigationBlockingAd(row("CAR|a",held)))
        assertFalse(TravelSelection.unresolvedTravelAd(held))
        assertFalse(ChallengeRecoveryPolicy.resumedAwaitingPanel(5,true))
        // Not a blanket pass: another card's open attempt still holds.
        assertTrue(ChallengeStore.unconfirmedAd(row("CAR|b",other)));assertTrue(TravelSelection.unresolvedTravelAd(other))
        // The set-aside card is still not finished: it stays in the pending list (reported, never DONE).
        assertEquals("AD_BUDGET_REACHED",row("CAR|a",held).getString("state"))

        // In one column: card A hits the limit, card B is still processed and the column completes; A is not retried.
        val l=Ledger();val processed=mutableListOf<String>();val joined=mutableSetOf<String>()
        val r=runBlocking{ColumnSweepRunner<String>{it}.run(true,mutableSetOf(),
            scan={ColumnScan(listOf("CAR|a","CAR|b").filter{it !in joined})},mayRetry={false},exempt={false},live={true},
            process={k->processed+=k;joined+=k
                if(k=="CAR|a")assertEquals(ResumeEnd.SET_ASIDE,ResumeTapLoop.run(Port(l)))
                CardStep.NEXT},recheck={})}
        assertEquals(listOf("CAR|a","CAR|b"),processed)
        assertEquals(ColumnSweepPolicy.Verdict.PASS,r.verdict)
        assertEquals(5,l.tapsSent);assertTrue(l.abandoned)
    }

    /** Codex review rounds 3–4: the JOINED entry is counted and held to the same five; its row count never authorises a close. */
    @Test fun aPromptOverAJoinedCardIsCountedAndNeverGivesAnyCardASixthTap(){
        // Another card's open interruption may own the anonymous prompt: nothing tapped or closed.
        for(used in 0..6)for(bound in listOf(true,false))
            assertEquals(JoinedPromptAction.SET_ASIDE,ChallengeRecoveryPolicy.joinedPromptAction(true,bound,used))
        // Not over this card's own detail: only this card is set aside (no run stop, nothing tapped).
        assertEquals(JoinedPromptAction.SET_ASIDE,ChallengeRecoveryPolicy.joinedPromptAction(false,false,0))
        // Over its own detail, run after run (the count lives on the row): five taps, never a close, then only set aside.
        var used=0;var taps=0
        repeat(9){if(ChallengeRecoveryPolicy.joinedPromptAction(false,true,used)==JoinedPromptAction.RESUME_BOUND){used++;taps++}}
        assertEquals(5,taps)
        // A joined card that took a tap and is still JOINED is an open interruption for every other card's anonymous prompt.
        assertTrue(ChallengeRecoveryPolicy.openInterruption(JSONObject().put("key","CAR|j").put("state","JOINED").put("joinedPromptResumeRequests",1)))
        assertFalse(ChallengeRecoveryPolicy.openInterruption(JSONObject().put("key","CAR|j").put("state","JOINED")))
        // Once its panel was seen settled at that count it owns no prompt; a later counted tap opens it again.
        assertFalse(ChallengeRecoveryPolicy.openInterruption(JSONObject().put("key","CAR|j").put("state","JOINED")
            .put("joinedPromptResumeRequests",2).put("joinedPromptResumeSettled",2)))
        assertTrue(ChallengeRecoveryPolicy.openInterruption(JSONObject().put("key","CAR|j").put("state","JOINED")
            .put("joinedPromptResumeRequests",3).put("joinedPromptResumeSettled",2)))
        assertTrue(ChallengeRecoveryPolicy.resumeCloseLabel("やめる"));assertFalse(ChallengeRecoveryPolicy.resumeCloseLabel("再開する"))
    }

    /** Codex review rounds 3–4: A used its five, B is the only card left to recover, the prompt on screen is still A's. */
    @Test fun aCardAtItsLimitNeverLendsItsPromptToAnotherCard(){
        val a=row("CAR|a",failedAd().put("resumeAbandoned",true).put("resumeAbandonReason","tap_limit_reached"))
        val b=row("CAR|b",failedAd().put("officialPromptResumeRequests",0))
        assertTrue(ChallengeRecoveryPolicy.otherOpen(listOf(a,b),"CAR|b"))
        // Round 5: B's unresolved attempt may own the prompt even untapped, so it holds A too (A is at its limit anyway).
        assertTrue(ChallengeRecoveryPolicy.otherOpen(listOf(a,b),"CAR|a"))
        // Even before A's set-aside was written (a failed write), its unresolved taps hold every other card.
        assertTrue(ChallengeRecoveryPolicy.otherOpen(listOf(row("CAR|a",failedAd()),b),"CAR|b"))
        // A resolved (receipt or ANA's no-gain) no longer owns any prompt.
        assertFalse(ChallengeRecoveryPolicy.otherOpen(listOf(row("CAR|a",failedAd().put("confirmed",true)),b),"CAR|b"))
        assertFalse(ChallengeRecoveryPolicy.otherOpen(listOf(row("CAR|a",failedAd().put("officialNoGain",true)),b),"CAR|b"))
        // B's loop: nothing is looked for, counted or tapped; only B is set aside, without a restart or a close.
        val la=Ledger().apply{count=5;tapsSent=5;abandoned=true};val lb=Ledger()
        val p=Port(lb,other={ChallengeRecoveryPolicy.otherOpen(listOf(a,b),"CAR|b")})
        assertEquals(ResumeEnd.SET_ASIDE,run(p))
        assertEquals(0,lb.count);assertEquals(0,lb.tapsSent);assertEquals(0,p.promptChecks);assertEquals(0,p.restarts)
        assertEquals(listOf(false to "prompt_may_belong_to_another_open_interruption"),lb.asides)
        assertEquals(5,la.count);assertEquals(5,la.tapsSent) // no sixth tap reached A through B
        // A's own later entries: set aside at the limit before any prompt is looked for.
        val pa=Port(la);assertEquals(ResumeEnd.SET_ASIDE,run(pa));assertEquals(0,pa.promptChecks);assertEquals(5,la.tapsSent)
    }

    /**
     * Codex review round 4 (split count): A took three taps and was set aside (its restart failed); ANA keeps showing A's
     * prompt while B is recovered. B never taps, so A's interruption can never reach a sixth tap through B's count.
     */
    @Test fun aSetAsideCardBelowTheLimitNeverHasItsCountSplitWithAnother(){
        val la=Ledger()
        assertEquals(ResumeEnd.SET_ASIDE,run(Port(la,restartOk={la.tapsSent<3})))
        assertEquals(3,la.tapsSent);assertEquals(listOf(false to "restart_failed"),la.asides)
        val a=row("CAR|a",failedAd().put("officialPromptResumeRequests",3).put("resumeAbandoned",true).put("resumeAbandonReason","restart_failed"))
        val b=row("CAR|b",failedAd().put("officialPromptResumeRequests",0))
        val lb=Ledger();val p=Port(lb,other={ChallengeRecoveryPolicy.otherOpen(listOf(a,b),"CAR|b")})
        assertEquals(ResumeEnd.SET_ASIDE,run(p));assertEquals(0,lb.tapsSent);assertEquals(0,p.promptChecks)
        assertEquals(3,la.tapsSent+lb.tapsSent) // the interruption ANA keeps showing received exactly A's three
    }

    /** Codex review round 4: the last restart and close belong only to five sent taps of an interruption no one else can own. */
    @Test fun theFinalCloseNeedsFiveSentTapsAndAUniqueOwnerAndHappensOnce(){
        assertTrue(ChallengeRecoveryPolicy.mayCloseAtLimit(5,false,false))
        assertFalse(ChallengeRecoveryPolicy.mayCloseAtLimit(4,false,false)) // counted five, sent four (a kill before a tap)
        assertFalse(ChallengeRecoveryPolicy.mayCloseAtLimit(0,false,false)) // five counted, none sent
        assertFalse(ChallengeRecoveryPolicy.mayCloseAtLimit(5,true,false))  // B's interruption may be the one shown
        assertFalse(ChallengeRecoveryPolicy.mayCloseAtLimit(5,false,true))  // a close was already attempted for it
    }

    /** Codex review A4: sent taps are counted one ordinal at a time; tap 2 counted but its button gone leaves four sent. */
    @Test fun sentTapsAreCountedPerOrdinalNotByTheHighestOne(){
        val ad=failedAd().put("officialPromptResumeRequests",5)
        for(o in listOf(1,3,4,5))ChallengeRecoveryPolicy.addSentOrdinal(ad,o)
        assertEquals(4,ChallengeRecoveryPolicy.sentTaps(ad));assertEquals(4,ad.optInt("officialPromptResumeTapsSent"))
        assertFalse(ChallengeRecoveryPolicy.mayCloseAtLimit(ChallengeRecoveryPolicy.sentTaps(ad),false,false))
        ChallengeRecoveryPolicy.addSentOrdinal(ad,5) // a repeated record of the same tap adds nothing
        assertEquals(4,ChallengeRecoveryPolicy.sentTaps(ad))
        ChallengeRecoveryPolicy.addSentOrdinal(ad,2)
        assertTrue(ChallengeRecoveryPolicy.mayCloseAtLimit(ChallengeRecoveryPolicy.sentTaps(ad),false,false))
    }

    /** Codex review A4: the official loop, the Max final dialog and the joined detail spend one quota per row's last attempt. */
    @Test fun everyEntrySpendsOneQuotaAndNoEntryGetsASixthTap(){
        // Three official taps resumed the attempt (now confirmed); the joined detail may take only the remaining two.
        val r=row("CAR|a",failedAd().put("officialPromptResumeRequests",3).put("confirmed",true)).put("state","JOINED")
        assertEquals(3,ChallengeRecoveryPolicy.rowTaps(r))
        var taps=0
        repeat(9){if(ChallengeRecoveryPolicy.joinedPromptAction(false,true,ChallengeRecoveryPolicy.rowTaps(r))==JoinedPromptAction.RESUME_BOUND){
            r.put("joinedPromptResumeRequests",r.optInt("joinedPromptResumeRequests")+1);taps++}}
        assertEquals(2,taps);assertTrue(ChallengeRecoveryPolicy.atResumeLimit(r))
        // The Max final dialog's bound attempt is confirmed: five official taps on it still close its quota.
        assertTrue(ChallengeRecoveryPolicy.atResumeLimit(row("CAR|m",failedAd().put("confirmed",true).put("officialPromptResumeRequests",5))))
        assertFalse(ChallengeRecoveryPolicy.atResumeLimit(row("CAR|m",failedAd().put("confirmed",true).put("officialPromptResumeRequests",4))))
        // A second joined tap needs an ANA restart after the first.
        assertFalse(ChallengeRecoveryPolicy.joinedNeedsRestart(0,0))
        assertTrue(ChallengeRecoveryPolicy.joinedNeedsRestart(1,0));assertFalse(ChallengeRecoveryPolicy.joinedNeedsRestart(1,1))
        assertTrue(ChallengeRecoveryPolicy.joinedNeedsRestart(2,1))
    }

    /** Codex review A4: any unresolved attempt may own an anonymous prompt, tapped or not; resolved ones never. */
    @Test fun anUntappedUnresolvedAttemptStillOwnsTheAnonymousPrompt(){
        val b=row("CAR|b",failedAd().put("officialPromptResumeRequests",0))
        assertTrue(ChallengeRecoveryPolicy.openInterruption(b))
        assertTrue(ChallengeRecoveryPolicy.otherOpen(listOf(b),"CAR|a"))
        assertFalse(ChallengeRecoveryPolicy.otherOpen(listOf(b),"CAR|b"))
        assertFalse(ChallengeRecoveryPolicy.openInterruption(row("CAR|b",failedAd().put("confirmed",true))))
        assertFalse(ChallengeRecoveryPolicy.openInterruption(row("CAR|b",failedAd().put("officialNoGain",true))))
        // The anonymous loop of A therefore taps nothing while B is unresolved.
        val la=Ledger().apply{count=0};val p=Port(la,other={ChallengeRecoveryPolicy.otherOpen(listOf(b),"CAR|a")})
        assertEquals(ResumeEnd.SET_ASIDE,run(p));assertEquals(0,la.tapsSent);assertEquals(0,p.promptChecks)
    }

    /** Codex review A4: a set-aside whose write failed is held for the whole process and day, by every caller. */
    @Test fun anUnrecordedSetAsideIsHeldForTheDayInThisProcess(){
        ResumeSetAsideMemory.clear()
        assertFalse(ResumeSetAsideMemory.has("2026-12-06","CAR|a"))
        ResumeSetAsideMemory.add("2026-12-06","CAR|a")
        assertTrue(ResumeSetAsideMemory.has("2026-12-06","CAR|a"))
        assertFalse(ResumeSetAsideMemory.has("2026-12-07","CAR|a"));assertFalse(ResumeSetAsideMemory.has("2026-12-06","CAR|b"))
        ResumeSetAsideMemory.clear()
    }

    /** Codex review round 3: a stop while waiting for the prompt (or before any set-aside) is a stop, never a set-aside. */
    @Test fun aStopIsNeverRecordedAsASetAside(){
        var stop=false
        val l=Ledger()
        assertThrows(IllegalStateException::class.java){run(Port(l,prompt={stop=true;false},stop={stop}))}
        assertTrue(l.asides.isEmpty());assertFalse(l.abandoned)
        // A stop at the limit leaves the final restart and close for the next run; nothing is written now.
        val l5=Ledger().apply{count=5;tapsSent=5}
        assertThrows(IllegalStateException::class.java){run(Port(l5,stop={true}))}
        assertTrue(l5.asides.isEmpty())
        // A stop between taps (restart refused because of it) is not "restart_failed".
        var stopped=false;val l2=Ledger()
        assertThrows(IllegalStateException::class.java){run(Port(l2,restartOk={stopped=true;false},stop={stopped}))}
        assertEquals(1,l2.tapsSent);assertTrue(l2.asides.isEmpty())
    }

    /** Codex review round 3: only this interruption's own limit restarts ANA and closes its prompt. */
    @Test fun onlyTheTapLimitClosesThePrompt(){
        val l=Ledger();run(Port(l));assertEquals(listOf(true to "tap_limit_reached"),l.asides)
        for((port,why) in listOf(Port(Ledger(),prompt={false}) to "prompt_absent",Port(Ledger(),restartOk={false}) to "restart_failed",
                Port(Ledger(),other={true}) to "prompt_may_belong_to_another_open_interruption")){
            run(port);assertEquals(listOf(false to why),port.l.asides)
        }
    }

    /** Codex review round 3: a set-aside that could not be written is its own named outcome, and still never a sixth tap. */
    @Test fun aSetAsideThatCannotBeWrittenIsReportedByName(){
        val l=Ledger()
        assertEquals(ResumeEnd.SET_ASIDE_NOT_RECORDED,run(Port(l,writeOk=false)))
        assertEquals(5,l.tapsSent);assertFalse(l.abandoned)
        // The next entry (a retry) still stops at the count: no tap, and the write is tried again.
        val p=Port(l);assertEquals(ResumeEnd.SET_ASIDE,run(p));assertEquals(5,l.tapsSent);assertEquals(0,p.promptChecks)
    }
}
