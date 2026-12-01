package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * H14 R4: the production CheckinStore (file-backed preferences, fresh instance = restarted process) driven through the
 * production press gate exactly as CheckinController.reserveAndClick wires it. Only the tap itself is simulated (a counter).
 */
class H14Round4CheckinIntegrityTest {
    @get:Rule val tmp=TemporaryFolder()
    private val date=TokyoDate.of()
    private var taps=0

    /** CheckinController.reserveAndClick: press(task, click, frameAge, reserve, markSubmitted, reservedAfter, log). */
    private fun press(f:StoreFixture,task:String,run:String,beforeMark:()->Unit={}):CheckinPressResult=runBlocking{
        val s=f.store
        fun <T> mutate(block:()->T):T=s.withActiveRun(run,block)?:throw IllegalStateException("checkin_run_replaced")
        CheckinPressPolicy.press(task,{gate->if(gate()){taps++;true}else false},{0L},
            {mutate{s.reserve(task,run,date)}},{beforeMark();mutate{s.submitted(task,run,date,preflightVerified=true)}},
            {s.read(task,date)?.optBoolean("reserved")==true},{s.log(run,it)})
    }
    private fun set(f:StoreFixture,task:String,run:String,state:CheckinState,why:String="",evidence:String="",reserved:Boolean?=null):JSONObject=
        f.store.withActiveRun(run){f.store.update(task,run,state,why,evidence=evidence,reserved=reserved,date=date)}?:error("run_not_active")
    private fun row(f:StoreFixture,task:String)=f.store.read(task,date)!!

    @Test fun twoExplicitlyUnsentRunsDoNotBlockTheFirstValidAction() {
        val f=StoreFixture(tmp.root)
        // Run 1: the claim card was not on the page (nothing pressed, kept 待核对).
        f.store.beginRun("CI_TIKTOK_r1",date)
        set(f,"claim","CI_TIKTOK_r1",CheckinState.RUNNING)
        set(f,"claim","CI_TIKTOK_r1",CheckinState.UNCONFIRMED,TikTokCheckinPolicy.CLAIM_ABSENT,"TIKTOK/CI_TIKTOK_r1/tiktok_claim_absent_1")
        f.store.finishRun("CI_TIKTOK_r1")
        // Run 2 (after a restart): the button was out of reach, the task failed before any reservation.
        f.restart();f.store.beginRun("CI_TIKTOK_r2",date)
        set(f,"claim","CI_TIKTOK_r2",CheckinState.RUNNING)
        set(f,"claim","CI_TIKTOK_r2",CheckinState.BLOCKED,"claim_button_not_in_reach","TIKTOK/CI_TIKTOK_r2/claim_blocked_2")
        f.store.finishRun("CI_TIKTOK_r2")
        // Run 3 (after another restart): the card is there and eligible; the first valid press goes out exactly once.
        f.restart();f.store.beginRun("CI_TIKTOK_r3",date)
        set(f,"claim","CI_TIKTOK_r3",CheckinState.RUNNING)
        val p=press(f,"claim","CI_TIKTOK_r3")
        assertTrue(p.sent);assertEquals(CheckinPressGate.DISPATCH,p.gate);assertEquals(1,taps)
        assertEquals("START_SUBMITTED",row(f,"claim").optString("phase"));assertEquals("CI_TIKTOK_r3",row(f,"claim").optString("submissionRunId"))
        set(f,"claim","CI_TIKTOK_r3",CheckinState.SUCCESS,"claim_button_claimed","TIKTOK/CI_TIKTOK_r3/tiktok_claim_done_3")
        assertEquals("SUCCESS",row(f,"claim").optString("state"));assertEquals("same_run",row(f,"claim").optString("settlementAttribution"))
        assertEquals(0,f.store.rejections(date).length())
    }

    @Test fun secondFreeLotteryPlaceholderStillGetsItsOwnFirstDraw() {
        val f=StoreFixture(tmp.root,CheckinApp.RAKUTEN)
        f.store.beginRun("CI_RAKUTEN_r1",date)
        assertTrue(f.store.withActiveRun("CI_RAKUTEN_r1"){f.store.reserve("lottery1","CI_RAKUTEN_r1",date)}!!)
        assertTrue(f.store.withActiveRun("CI_RAKUTEN_r1"){f.store.submitted("lottery1","CI_RAKUTEN_r1",date,preflightVerified=true)}!!)
        set(f,"lottery1","CI_RAKUTEN_r1",CheckinState.SUCCESS,"draw_completed_no_prize","RAKUTEN/CI_RAKUTEN_r1/lottery_result_lottery1")
        // CheckinController 273/281: the second chance is written UNCONFIRMED without any reservation or tap.
        set(f,"lottery2","CI_RAKUTEN_r1",CheckinState.UNCONFIRMED,"second_chance_needs_official_current_control","RAKUTEN/CI_RAKUTEN_r1/lottery_result_lottery1")
        f.store.finishRun("CI_RAKUTEN_r1")
        f.restart();f.store.beginRun("CI_RAKUTEN_r2",date)
        set(f,"lottery2","CI_RAKUTEN_r2",CheckinState.BLOCKED,"current_lottery_card_not_found")
        f.store.finishRun("CI_RAKUTEN_r2")
        f.restart();f.store.beginRun("CI_RAKUTEN_r3",date)
        // CheckinController 225: check(reserve) — must pass; then the start press is marked once.
        assertTrue(f.store.withActiveRun("CI_RAKUTEN_r3"){f.store.reserve("lottery2","CI_RAKUTEN_r3",date)}!!)
        assertTrue(f.store.withActiveRun("CI_RAKUTEN_r3"){f.store.submitted("lottery2","CI_RAKUTEN_r3",date,preflightVerified=true)}!!)
        assertFalse("never twice",f.store.withActiveRun("CI_RAKUTEN_r3"){f.store.submitted("lottery2","CI_RAKUTEN_r3",date,preflightVerified=true)}!!)
        assertEquals(0,f.store.rejections(date).length())
    }

    @Test fun sentButUnknownIsNeitherReplayedNorRecordedAsSuccess() {
        val f=StoreFixture(tmp.root)
        f.store.beginRun("CI_TIKTOK_s1",date)
        set(f,"claim","CI_TIKTOK_s1",CheckinState.RUNNING)
        assertTrue(press(f,"claim","CI_TIKTOK_s1").sent);assertEquals(1,taps)
        // The process dies here: no receipt, no finishRun; the row is still RUNNING on disk.
        val restarted=f.restart();restarted.recover{null}
        val unknown=row(f,"claim")
        assertEquals("UNCONFIRMED",unknown.optString("state"));assertTrue(unknown.optBoolean("reserved"))
        assertEquals("START_SUBMITTED",unknown.optString("phase"));assertEquals("CI_TIKTOK_s1",unknown.optString("submissionRunId"))
        f.store.beginRun("CI_TIKTOK_s2",date)
        // No replay: the same press path refuses before any tap, and a direct submit mark is refused too.
        val again=press(f,"claim","CI_TIKTOK_s2")
        assertFalse(again.sent);assertEquals(CheckinPressGate.ALREADY_RESERVED,again.gate);assertEquals(1,taps)
        assertFalse(f.store.withActiveRun("CI_TIKTOK_s2"){f.store.submitted("claim","CI_TIKTOK_s2",date)}!!)
        // Generic writes cannot turn it into a success or erase the dispatch.
        set(f,"claim","CI_TIKTOK_s2",CheckinState.SUCCESS,"generic_completion")
        set(f,"claim","CI_TIKTOK_s2",CheckinState.ALREADY_DONE,"generic_done")
        set(f,"claim","CI_TIKTOK_s2",CheckinState.UNCONFIRMED,"reset",reserved=false)
        val kept=row(f,"claim")
        assertEquals("UNCONFIRMED",kept.optString("state"));assertTrue(kept.optBoolean("reserved"));assertEquals("START_SUBMITTED",kept.optString("phase"))
        assertFalse(kept.has("settlementAttribution"))
        val reasons=(0 until f.store.rejections(date).length()).map{f.store.rejections(date).getJSONObject(it).optString("reason")}
        assertEquals(listOf("success_without_evidence","cross_run_settlement_without_evidence","dispatch_reservation_cannot_be_cleared"),reasons)
        assertTrue(f.runLog("CI_TIKTOK_s2").contains("WRITE_REJECTED task=claim requested=SUCCESS reason=success_without_evidence persisted=true"))
        assertTrue(f.runLog("CI_TIKTOK_s2").contains("RESERVE_REFUSED task=claim reason=already_reserved"))
        assertTrue(f.store.summary(date).contains("记录保护：今日拒绝 3 次"))
        // Still the same after one more restart.
        f.restart();f.store.beginRun("CI_TIKTOK_s3",date)
        assertFalse(press(f,"claim","CI_TIKTOK_s3").sent);assertEquals(1,taps)
        assertEquals(3,f.store.rejections(date).length())
    }

    @Test fun confirmationsAreAttributedToTheExecutionAndTask() {
        val f=StoreFixture(tmp.root)
        f.store.beginRun("CI_TIKTOK_a1",date)
        set(f,"unlock","CI_TIKTOK_a1",CheckinState.RUNNING)
        assertTrue(press(f,"unlock","CI_TIKTOK_a1").sent)
        f.restart().recover{null}
        f.store.beginRun("CI_TIKTOK_a2",date)
        // A later run reads the official result with its own evidence: accepted, bound to the run that sent the tap.
        set(f,"unlock","CI_TIKTOK_a2",CheckinState.SUCCESS,"official_unlock_done","TIKTOK/CI_TIKTOK_a2/tiktok_unlock_card_done")
        val settled=row(f,"unlock")
        assertEquals("SUCCESS",settled.optString("state"))
        assertEquals("cross_run_official_review",settled.optString("settlementAttribution"))
        assertEquals("CI_TIKTOK_a1",settled.optString("attributedDispatchRunId"));assertEquals("CI_TIKTOK_a2",settled.optString("settledByRunId"))
        val last=settled.getJSONArray("history").let{it.getJSONObject(it.length()-1)}
        assertEquals("CI_TIKTOK_a1",last.optString("dispatchRunId"))
        // Same run: attributed to itself.
        set(f,"checkin","CI_TIKTOK_a2",CheckinState.RUNNING)
        assertTrue(press(f,"checkin","CI_TIKTOK_a2").sent)
        set(f,"checkin","CI_TIKTOK_a2",CheckinState.SUCCESS,"checkin_receipt","TIKTOK/CI_TIKTOK_a2/tiktok_checkin_receipt")
        assertEquals("same_run",row(f,"checkin").optString("settlementAttribution"));assertEquals("CI_TIKTOK_a2",row(f,"checkin").optString("attributedDispatchRunId"))
        // Unknown task id: no row, no reservation, explicit refusal.
        set(f,"darts","CI_TIKTOK_a2",CheckinState.SUCCESS,"wrong_app_task","TIKTOK/x")
        assertNull(f.store.read("darts",date))
        assertFalse(f.store.withActiveRun("CI_TIKTOK_a2"){f.store.reserve("darts","CI_TIKTOK_a2",date)}!!)
        // A row whose own identity is another task is never overwritten.
        val alien=JSONObject().put("taskId","claim").put("businessDate",date).put("state","UNCONFIRMED").put("runId","CI_TIKTOK_a1")
        check(f.prefs.edit().putString("task:$date:bonus_reward",alien.toString()).commit())
        set(f,"bonus_reward","CI_TIKTOK_a2",CheckinState.ALREADY_DONE,"official_bonus_count_1_today","TIKTOK/y")
        assertEquals("UNCONFIRMED",row(f,"bonus_reward").optString("state"))
        val reasons=(0 until f.store.rejections(date).length()).map{f.store.rejections(date).getJSONObject(it).optString("reason")}
        assertEquals(listOf("unknown_task_id","row_identity_mismatch"),reasons)
        assertTrue(f.runLog("CI_TIKTOK_a2").contains("RESERVE_REFUSED task=darts reason=unknown_task_id"))
    }

    @Test fun legitimateLaterWritesAreNotOverBlocked() {
        val f=StoreFixture(tmp.root,CheckinApp.RAKUTEN)
        f.store.beginRun("CI_RAKUTEN_l1",date)
        set(f,"lottery1","CI_RAKUTEN_l1",CheckinState.RUNNING)
        assertTrue(press(f,"lottery1","CI_RAKUTEN_l1").sent)
        f.restart().recover{null}
        f.store.beginRun("CI_RAKUTEN_l2",date)
        // Non-final writes on the unknown row keep working (review notes, preemption, human hold).
        set(f,"lottery1","CI_RAKUTEN_l2",CheckinState.UNCONFIRMED,"submitted_lottery_result_not_proved_no_replay","RAKUTEN/l2/review")
        set(f,"lottery1","CI_RAKUTEN_l2",CheckinState.NEEDS_USER_ACTION,"login_required","RAKUTEN/l2/login")
        assertEquals("NEEDS_USER_ACTION",row(f,"lottery1").optString("state"))
        // CheckinController.reviewSubmittedLottery: the official result page read by a later run settles it.
        set(f,"lottery1","CI_RAKUTEN_l2",CheckinState.SUCCESS,"draw_completed_official_result_page_amount_not_read","RAKUTEN/l2/lottery_late_result_page_lottery1")
        assertEquals("SUCCESS",row(f,"lottery1").optString("state"))
        // An official "already done" card on a task this app never reserved.
        set(f,"garagara_daily","CI_RAKUTEN_l2",CheckinState.ALREADY_DONE,"official_daily_card_done_draw_count_not_inferred","RAKUTEN/l2/garagara")
        assertEquals("ALREADY_DONE",row(f,"garagara_daily").optString("state"))
        // Pickup browsing (BROWSING_SUBMITTED) settled by the run that browsed.
        assertTrue(f.store.withActiveRun("CI_RAKUTEN_l2"){f.store.reserve("pickup","CI_RAKUTEN_l2",date)}!!)
        assertTrue(f.store.pickupStep("CI_RAKUTEN_l2",date,5))
        set(f,"pickup","CI_RAKUTEN_l2",CheckinState.SUCCESS,"official_pickup_card_done_no_points_inferred","RAKUTEN/l2/pickup")
        assertEquals("same_run",row(f,"pickup").optString("settlementAttribution"))
        // A proved result is kept, and that is written down.
        set(f,"lottery1","CI_RAKUTEN_l2",CheckinState.UNCONFIRMED,"late_noise")
        assertEquals("SUCCESS",row(f,"lottery1").optString("state"))
        assertTrue(f.runLog("CI_RAKUTEN_l2").contains("WRITE_KEPT_PROVED task=lottery1 proved=SUCCESS requested=UNCONFIRMED"))
        assertEquals(0,f.store.rejections(date).length())
    }

    @Test fun failedCommitsLeaveNoHalfStateAndSendNothing() {
        val f=StoreFixture(tmp.root)
        f.store.beginRun("CI_TIKTOK_c1",date)
        // The reservation commit fails: the press throws before any tap, nothing is stored.
        f.prefs.failCommits=1
        assertThrows(IllegalStateException::class.java){press(f,"bonus_reward","CI_TIKTOK_c1")}
        assertEquals(0,taps);assertNull(f.store.read("bonus_reward",date))
        // The reservation is stored but the submit mark fails: still no tap, never START_SUBMITTED.
        assertThrows(IllegalStateException::class.java){press(f,"bonus_reward","CI_TIKTOK_c1"){f.prefs.failCommits=1}}
        assertEquals(0,taps)
        val half=f.restart().read("bonus_reward",date)!!
        assertTrue(half.optBoolean("reserved"));assertEquals("ENTRY_RESERVED",half.optString("phase"));assertFalse(half.has("submittedAt"))
        // A rejection whose own record cannot be written is still refused and says so in the run log.
        f.store.beginRun("CI_TIKTOK_c2",date)
        f.prefs.failCommits=1
        set(f,"bonus_reward","CI_TIKTOK_c2",CheckinState.SUCCESS,"no_evidence")
        assertNotEquals("SUCCESS",f.restart().read("bonus_reward",date)!!.optString("state"))
        assertTrue(f.runLog("CI_TIKTOK_c2").contains("reason=success_without_evidence persisted=false"))
    }

    @Test fun runLogLinesAreRedacted() {
        val f=StoreFixture(tmp.root)
        f.store.beginRun("CI_TIKTOK_g1",date)
        set(f,"checkin","CI_TIKTOK_g1",CheckinState.BLOCKED,"mail someone@example.com tel 090-1234-5678\nserial=fakeserial0000x1")
        val log=f.runLog("CI_TIKTOK_g1")
        assertFalse(log.contains("someone@example.com"));assertFalse(log.contains("090-1234-5678"));assertFalse(log.contains("fakeserial0000x1"))
        assertEquals(1,log.lines().count{it.contains("TASK checkin BLOCKED")})
        // The run id is the log's own folder; the entry keeps task, state and the non-identifying words.
        assertTrue(log,log.contains("TASK checkin BLOCKED mail [REDACTED_EMAIL] tel [REDACTED_PHONE] serial=[REDACTED]"))
    }
}
