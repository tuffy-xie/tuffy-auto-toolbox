package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * H14 R4 local reliability checks of the production TaskSupervisor and CheckinStore (offline, synthetic):
 * process death at every commit point, concurrent callers, rows written by the R3 build before a mid-day upgrade, and
 * replays of restart/claim orders taken from two real nights' logs (event types only; no device, no app, no account).
 */
class H14Round4ReliabilityTest {
    @get:Rule val tmp=TemporaryFolder()
    private val date=TokyoDate.of()

    private fun press(f:StoreFixture,task:String,run:String,tap:()->Unit):CheckinPressResult=runBlocking{
        val s=f.store
        fun <T> mutate(block:()->T):T=s.withActiveRun(run,block)?:throw IllegalStateException("checkin_run_replaced")
        CheckinPressPolicy.press(task,{gate->if(gate()){tap();true}else false},{0L},
            {mutate{s.reserve(task,run,date)}},{mutate{s.submitted(task,run,date,preflightVerified=true)}},
            {s.read(task,date)?.optBoolean("reserved")==true},{s.log(run,it)})
    }
    private fun set(f:StoreFixture,task:String,run:String,state:CheckinState,why:String="",evidence:String="")=
        f.store.withActiveRun(run){f.store.update(task,run,state,why,evidence=evidence,date=date)}
    private fun done(f:StoreFixture,task:String)=f.store.read(task,date)?.optString("state") in setOf("SUCCESS","ALREADY_DONE")
    /** One controller run as reserveAndClick + receipt wire it: RUNNING, press, SUCCESS with its own evidence, finish. */
    private fun controllerRun(f:StoreFixture,run:String,tap:()->Unit){
        f.store.beginRun(run,date)
        if(!done(f,"claim")){
            set(f,"claim",run,CheckinState.RUNNING)
            val p=runCatching{press(f,"claim",run,tap)}.getOrElse{if(it is ProcessDeath)throw it;null}
            if(p?.sent==true)set(f,"claim",run,CheckinState.SUCCESS,"claim_done","TIKTOK/$run/tiktok_claim_done")
            else if(f.store.read("claim",date)?.optString("state")=="RUNNING")set(f,"claim",run,CheckinState.UNCONFIRMED,"press_not_sent")
        }
        f.store.finishRun(run)
    }

    @Test fun processDeathAtEveryCommitNeverReplaysOrLeavesHalfState() {
        val clean=StoreFixture(tmp.newFolder("clean"));var cleanTaps=0
        controllerRun(clean,"CI_TIKTOK_c0"){cleanTaps++}
        val commits=clean.prefs.attempts
        assertEquals(1,cleanTaps);assertTrue(commits>=5)
        val tally=sortedMapOf<String,Int>()
        for(k in 1..commits)for(after in listOf(false,true)){
            val f=StoreFixture(tmp.newFolder("k${k}_$after"))
            f.prefs.onCommit={a,applied->if(a==k&&applied==after)throw ProcessDeath("commit $k applied=$after")}
            var first=0
            assertThrows(ProcessDeath::class.java){controllerRun(f,"CI_TIKTOK_k1"){first++}}
            val s=f.restart();s.recover{null}
            val r=s.read("claim",date)
            if(r!=null){
                assertNotEquals("k=$k after=$after: still RUNNING after recovery","RUNNING",r.optString("state"))
                if(r.optBoolean("reserved"))assertTrue("k=$k reservation without phase",r.optString("phase") in setOf("ENTRY_RESERVED","START_SUBMITTED"))
            }
            if(first==1)assertEquals("k=$k a sent tap must be durably marked","START_SUBMITTED",r!!.optString("phase"))
            var second=0
            controllerRun(f,"CI_TIKTOK_k2"){second++}
            assertTrue("k=$k after=$after replayed",first+second<=1)
            val end=f.store.read("claim",date)!!
            if(end.optString("state")=="SUCCESS")assertTrue(end.optString("evidenceId").isNotBlank()&&end.has("settlementAttribution"))
            val kind=when{
                end.optString("state")=="SUCCESS"->"sent_once_and_settled"
                first+second==1->"sent_once_result_unknown_kept"
                end.optString("phase")=="START_SUBMITTED"->"marked_sent_but_tap_never_left_kept_unknown"
                end.optBoolean("reserved")->"reserved_unsent_day_blocked"
                else->"nothing_sent_open"
            }
            tally[kind]=(tally[kind]?:0)+1
        }
        println("H14R4_CRASH_SWEEP commits=$commits deathPoints=${commits*2} tally=$tally")
        assertTrue(tally.keys.all{it in setOf("sent_once_and_settled","sent_once_result_unknown_kept","marked_sent_but_tap_never_left_kept_unknown","reserved_unsent_day_blocked")})
    }

    @Test fun supervisorProcessDeathAtEveryCommitNeverAllowsMoreThanTheLimit() {
        for(k in 1..5)for(after in listOf(false,true)){
            val file=File(tmp.newFolder("s${k}_$after"),"sup.prefs")
            val p=FileSharedPreferences(file);p.onCommit={a,applied->if(a==k&&applied==after)throw ProcessDeath("sup $k")}
            var performed=0
            try{repeat(5){if(TaskSupervisor(p).beforeRestart(date,TaskSupervisor.REWARD_RESTART,"claimed=4","RT_A").allowed)performed++}}catch(_:ProcessDeath){}
            val again=FileSharedPreferences(file)
            repeat(5){if(TaskSupervisor(again).beforeRestart(date,TaskSupervisor.REWARD_RESTART,"claimed=4","RT_B").allowed)performed++}
            assertTrue("k=$k after=$after performed=$performed",performed<=TaskSupervisor.MAX_RESTARTS_WITHOUT_PROGRESS)
            assertTrue(TaskSupervisor(FileSharedPreferences(file)).snapshot(date,TaskSupervisor.REWARD_RESTART).exited)
        }
    }

    @Test fun concurrentRestartRequestsNeverExceedTheLimit() {
        val p=FileSharedPreferences(File(tmp.root,"sup.prefs"));val allowed=AtomicInteger();val go=CountDownLatch(1)
        val pool=Executors.newFixedThreadPool(16)
        repeat(64){pool.submit{go.await();if(TaskSupervisor(p).beforeRestart(date,TaskSupervisor.ANA_RESTART,"fp","RT_X").allowed)allowed.incrementAndGet()}}
        go.countDown();pool.shutdown();assertTrue(pool.awaitTermination(60,TimeUnit.SECONDS))
        assertEquals(TaskSupervisor.MAX_RESTARTS_WITHOUT_PROGRESS,allowed.get())
    }

    @Test fun concurrentPressesAndARunTakeoverSendAtMostOneTap() {
        repeat(20){round->
            val f=StoreFixture(tmp.newFolder("race$round"));val taps=AtomicInteger();var tapper:String?=null
            f.store.beginRun("CI_TIKTOK_r1",date);set(f,"claim","CI_TIKTOK_r1",CheckinState.RUNNING)
            val go=CountDownLatch(1);val pool=Executors.newFixedThreadPool(12)
            repeat(24){i->pool.submit{go.await()
                val run=if(i%2==0)"CI_TIKTOK_r1" else "CI_TIKTOK_r2"
                if(i==11)f.store.beginRun("CI_TIKTOK_r2",date) // a newer controller takes over mid-race
                runCatching{press(f,"claim",run){synchronized(taps){taps.incrementAndGet();tapper=run}}}}}
            go.countDown();pool.shutdown();assertTrue(pool.awaitTermination(60,TimeUnit.SECONDS))
            assertTrue("round $round taps=${taps.get()}",taps.get()<=1)
            if(taps.get()==1)assertEquals(tapper,f.store.read("claim",date)!!.optString("submissionRunId"))
        }
    }

    @Test fun rowsWrittenByTheR3BuildBeforeAMidDayUpgradeKeepTheirMeaning() {
        val f=StoreFixture(tmp.root,CheckinApp.RAKUTEN)
        fun r3(task:String)=JSONObject().put("appId",CheckinApp.RAKUTEN.pkg).put("businessDate",date).put("taskId",task)
            .put("startedAt",1L).put("rewardType","楽天ポイント").put("rewardAmount",JSONObject.NULL).put("evidenceId","").put("history",JSONArray())
        val sent=r3("lottery1").put("state","UNCONFIRMED").put("runId","CI_RAKUTEN_old").put("reserved",true).put("phase","START_SUBMITTED")
            .put("entryRunId","CI_RAKUTEN_old").put("submissionRunId","CI_RAKUTEN_old").put("submissionSchemaVersion",2).put("failureReason","lottery_result_missing")
        val legacy=r3("lottery2").put("state","UNCONFIRMED").put("runId","CI_RAKUTEN_old").put("reserved",true).put("failureReason","official_remaining_chances_not_readable")
        val noIdentity=JSONObject().put("state","BLOCKED").put("runId","CI_RAKUTEN_older").put("failureReason","earn_entry_unavailable")
        check(f.prefs.edit().putString("task:$date:lottery1",sent.toString()).putString("task:$date:lottery2",legacy.toString())
            .putString("task:$date:points",noIdentity.toString()).commit())
        val s=f.restart();s.beginRun("CI_RAKUTEN_new",date)
        assertFalse(s.summary(date).contains("记录保护"))
        // The sent-unknown R3 row: no replay; settled only with evidence, bound to the R3 run that sent it.
        assertFalse(s.withActiveRun("CI_RAKUTEN_new"){s.reserve("lottery1","CI_RAKUTEN_new",date)}!!)
        assertFalse(s.withActiveRun("CI_RAKUTEN_new"){s.submitted("lottery1","CI_RAKUTEN_new",date)}!!)
        set(f,"lottery1","CI_RAKUTEN_new",CheckinState.SUCCESS,"generic")
        assertEquals("UNCONFIRMED",s.read("lottery1",date)!!.optString("state"))
        set(f,"lottery1","CI_RAKUTEN_new",CheckinState.SUCCESS,"draw_completed_official_result_page_amount_not_read","RAKUTEN/new/late_result")
        assertEquals("CI_RAKUTEN_old",s.read("lottery1",date)!!.optString("attributedDispatchRunId"))
        // The R3 legacy entry keeps its one known path (blank phase, known failure).
        assertTrue(s.withActiveRun("CI_RAKUTEN_new"){s.submitted("lottery2","CI_RAKUTEN_new",date,legacyEntry=true)}!!)
        // A row without identity fields is tolerated and never reserved: its first action still goes through.
        assertTrue(s.withActiveRun("CI_RAKUTEN_new"){s.reserve("points","CI_RAKUTEN_new",date)}!!)
        assertEquals(1,s.rejections(date).length())
    }

    /** R = an ANA restart request, C = a newly claimed reward (or, for the ANA scope, a routine progress change). */
    private data class Replay(val allowed:Int,val refused:Int,val progressWhileExited:Int)
    private fun replay(order:String,scope:String,limit:Int=TaskSupervisor.MAX_RESTARTS_WITHOUT_PROGRESS):Replay {
        val s=TaskSupervisor(FileSharedPreferences(tmp.newFile()),limit);var progress=0;var allowed=0;var refused=0;var exited=false;var during=0
        for(e in order)when(e){
            'C'->{progress++;if(exited)during++}
            'R'->{val d=s.beforeRestart(date,scope,"p=$progress","RT_REPLAY");if(d.allowed){allowed++;exited=false}else{refused++;exited=true}}
        }
        return Replay(allowed,refused,during)
    }
    // 11/29 02:57-03:15 (local log copy): every restart soon followed by a claim, until the daily restart cap.
    private val nov29="CRCCRCRCRRCRCRCCRCRRCCCCC"
    // 12/1 04:04-04:19 (local log copy, ends 04:19:52): four restarts in a row without a claim, then claims again.
    private val dec1Reward="RCRCRRRRCCRRCR"
    // 12/1 00:21-03:46 open-ad/blank restarts with a travel boost between them (approximates the routine fingerprint).
    private val dec1Ana="RCRCRRCRCRCRCR"

    @Test fun realNightOrdersReplayedThroughTheSupervisor() {
        val a=replay(nov29,TaskSupervisor.REWARD_RESTART);val b=replay(dec1Reward,TaskSupervisor.REWARD_RESTART);val c=replay(dec1Ana,TaskSupervisor.ANA_RESTART)
        val sens=(2..4).associateWith{replay(dec1Reward,TaskSupervisor.REWARD_RESTART,it)}
        println("H14R4_REPLAY nov29=$a dec1Reward=$b dec1Ana=$c dec1RewardByLimit=$sens")
        assertEquals("a productive night is never interrupted",Replay(10,0,0),a)
        assertEquals("open-ad restarts with progress between them are never refused",0,c.refused)
        assertEquals(Replay(7,2,2),b)
        assertEquals(1,sens.getValue(3).refused);assertEquals(0,sens.getValue(4).refused)
    }
}
