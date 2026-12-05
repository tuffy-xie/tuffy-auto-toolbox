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
        val killAfterConsume:Boolean=false, val retryAtRestart:Int?=null, val otherWriter:((Ledger,Int)->Unit)?=null):ResumeTapPort {
        var restarts=0; var promptChecks=0; val notes=mutableListOf<String>()
        override fun used()=l.count
        override suspend fun promptShown():Boolean{promptChecks++;return prompt()}
        override fun consume(used:Int):Boolean{otherWriter?.invoke(l,used)
            if(l.count!=used)return false
            l.count=used+1;return true}
        override suspend fun tapResume():Boolean{
            if(killAfterConsume)throw IllegalStateException("process_killed_between_count_and_tap")
            // Every tap ANA receives was counted first, and never beyond the limit.
            assertTrue("tap ${l.tapsSent+1} was not counted first",l.tapsSent<l.count)
            assertTrue("sixth tap",l.tapsSent<5)
            l.tapsSent++;return true
        }
        override suspend fun resolved()=resolvesAtTap!=null&&l.tapsSent>=resolvesAtTap
        override suspend fun restart():Boolean{restarts++
            if(retryAtRestart==restarts)throw IllegalStateException("routine_retry")
            return restartOk()}
        override suspend fun setAside(restart:Boolean,why:String){l.abandoned=true;l.asides+=restart to why}
        override fun note(tag:String,detail:String){notes+=tag}
    }
    private fun run(p:Port)=runBlocking{ResumeTapLoop.run(p)}

    @Test fun theLimitIsFive(){assertEquals(5,limit)}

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

    @Test fun aPromptOverAJoinedCardNeverGivesASetAsideCardASixthTap(){
        // A card set aside today may own the anonymous prompt: close it, never 「再開する」.
        assertEquals(JoinedPromptAction.CLOSE_FOR_SET_ASIDE,ChallengeRecoveryPolicy.joinedPromptAction(true,true))
        assertEquals(JoinedPromptAction.CLOSE_FOR_SET_ASIDE,ChallengeRecoveryPolicy.joinedPromptAction(true,false))
        // Over this card's own detail it is resumed; otherwise only this card is set aside (no run stop).
        assertEquals(JoinedPromptAction.RESUME_BOUND,ChallengeRecoveryPolicy.joinedPromptAction(false,true))
        assertEquals(JoinedPromptAction.SET_ASIDE,ChallengeRecoveryPolicy.joinedPromptAction(false,false))
        assertTrue(ChallengeRecoveryPolicy.resumeCloseLabel("やめる"));assertFalse(ChallengeRecoveryPolicy.resumeCloseLabel("再開する"))
    }
}
