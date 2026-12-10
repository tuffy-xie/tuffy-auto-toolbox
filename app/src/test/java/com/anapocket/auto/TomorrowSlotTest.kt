package com.anapocket.auto

import android.content.SharedPreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

class TomorrowSlotTest {
    @get:Rule val tmp=TemporaryFolder()
    private fun ms(h:Int,m:Int,offset:Long=0)=LocalDate.of(2026,12,9).plusDays(offset).atTime(h,m).atZone(ZoneId.of("Asia/Tokyo")).toInstant().toEpochMilli()
    private val base=AppSettings(enabled=true,anaMode=AnaMode.BOTH.name,tomorrowHour=12,tomorrowMinute=0)
    private inner class Fixture(file:String,val grid:Boolean=false){
        val f=File(tmp.root,file);var clock=ms(11,0);var sel:RetrySettings?=RetrySettings(base,"daily")
        var pi:Pair<Long,String>?=null;val arms=mutableListOf<Pair<Long,String>>()
        var hasBudget=true;var unavailable=false;var failArm=false;var writes=0;var failCommitAt=0
        var started=0;var gates=0;var choice:TomorrowGateResult=TomorrowGateResult.Start;var whenRead:()->Unit={}
        private var sequence=0
        fun port():TomorrowSlot{
            val backing=FileSharedPreferences(f)
            val guarded=object:SharedPreferences by backing {
                override fun edit():SharedPreferences.Editor {
                    val editor=backing.edit()
                    return object:SharedPreferences.Editor by editor{
                        override fun putString(k:String?,v:String?):SharedPreferences.Editor {editor.putString(k,v);return this}
                        override fun commit():Boolean {writes++;if(writes==failCommitAt)return false;return editor.commit()}
                    }
                }
            }
            return TomorrowSlot(guarded,{clock},{whenRead();if(unavailable)null else sel},{due,id->
                if(failArm)throw SecurityException("not scheduled");pi=due to id;arms+=due to id
            },{pi=null},{"ticket-"+(++sequence)},{hasBudget},dayFirstGrid=grid)
        }
        var manager=port()
        fun wake(id:String?=pi?.second)=manager.delivery(id,{gates++;choice},{started++;true})
    }
    @Test fun authenticatedGridKeepsTheFutureAnchorAcrossMissingFlagsDuplicateAndRestart(){
        val x=Fixture("df",true);x.sel=RetrySettings(base.copy(tomorrowMinute=37),"daily","changed-from-default")
        x.manager.refresh();val main=x.pi!!;assertEquals(ms(12,37),main.first);assertTrue(DayFirstGrid.correctIdentity(main.second,true))
        fun run(id:String,flag:Boolean):String=x.manager.delivery(id,{if(flag)TomorrowGateResult.Start else TomorrowGateResult.Skip("today_incomplete")},
            {x.started++;true},{},protectNext=true)
        x.clock=main.first;run(main.second,false);val next=x.pi!!;assertEquals(0,x.started);assertEquals(ms(14,37),next.first)
        assertTrue(DayFirstGrid.secondaryIdentity(next.second));x.manager=x.port();x.manager.refresh();assertEquals(next,x.pi)
        x.clock=next.first;run(next.second,true);run(next.second,true);assertEquals(1,x.started);assertEquals(ms(16,37),x.pi!!.first)
        assertFalse(DayFirstGrid.newUnitRoom(22*60+23));assertTrue(DayFirstGrid.newUnitRoom(22*60+22))
    }
    @Test fun atReal1800OneShotAllBusinessBranchesRecordReasonAndLeave2000Untouched() {
        val results=listOf(TomorrowGateResult.Skip("today_not_confirmed:ads=CONFIRMED,login=CONFIRMED,travel=UNCONFIRMED"),
            TomorrowGateResult.Skip("verified_tomorrow_complete"),TomorrowGateResult.Skip("tomorrow_source_unreadable"),
            TomorrowGateResult.Defer("another_run_active"),TomorrowGateResult.Start)
        for((i,decision) in results.withIndex()){
            val x=Fixture("real1800-"+i,true);x.clock=ms(17,30);assertEquals("armed",x.manager.refresh());val os=x.pi!!
            assertEquals(ms(18,0),os.first);assertTrue(DayFirstGrid.secondaryIdentity(os.second));val lines=mutableListOf<String>()
            val trace=TomorrowGateTrace{lines+=it};var seen=0;var sends=0
            fun receive(id:String)=x.manager.delivery(id,{trace.evaluate{seen++;decision}},{sends++;trace.admitted(true);true},{},protectNext=true)
            x.clock=os.first-1;assertEquals("early_restored_same_slot",receive(os.second));assertEquals("gate=not_entered",trace.detail)
            x.clock=os.first+75;assertEquals("nominal_armed",receive(os.second));assertEquals(ms(20,0),x.pi!!.first)
            val finalized=trace.detail
            when(decision){
                is TomorrowGateResult.Skip->{assertEquals("gate=skip/"+decision.reason,finalized);assertEquals(listOf("gate skip "+decision.reason),lines)}
                is TomorrowGateResult.Defer->{assertEquals("gate=defer/"+decision.reason,finalized);assertEquals(listOf("gate defer "+decision.reason+" next=fixed_schedule"),lines)}
                TomorrowGateResult.Start->assertEquals("gate=start/admitted=true",finalized)
            }
            assertEquals(if(decision===TomorrowGateResult.Start)2 else 1,seen)
            assertEquals(if(decision===TomorrowGateResult.Start)1 else 0,sends)
            val next=x.pi!!;assertEquals("stale_or_early",receive(os.second));assertEquals(next,x.pi);assertEquals(finalized,trace.detail)
        }
    }
    @Test fun gateThatThrowsIsNotReportedAsNeverEnteredOrAsSuccessful() {
        val t=TomorrowGateTrace { fail("no completed decision to emit") }
        assertThrows(kotlinx.coroutines.CancellationException::class.java){t.evaluate{throw kotlinx.coroutines.CancellationException("stop")}}
        assertEquals("gate=evaluating",t.detail)
    }
    @Test fun rollbackOffNonceNeverAwaitsAnAlreadyCancelledAlarm(){
        for((h,m) in listOf(11 to 59,12 to 1,17 to 25)){
            val x=Fixture("off-"+h,true);x.manager.refresh();val old=x.pi!!;val p=FileSharedPreferences(x.f)
            val row=org.json.JSONObject(p.getString("plan","").orEmpty());p.edit().putString("plan",row.put("phase","OFF").toString()).commit()
            x.pi=null;x.clock=ms(h,m);x.manager=x.port();assertEquals("armed",x.manager.refresh());assertNotEquals(old.second,x.pi!!.second)
            assertEquals(DayFirstGrid.next(x.clock,720),x.pi!!.first);assertEquals("stale_or_early",x.wake(old.second));assertEquals(0,x.started)
        }
    }
    @Test fun yesterdayDeliveredTodayDoesNotScheduleTheObsolete2230(){
        val x=Fixture("df-old-day",true);x.manager.refresh();val old=x.pi!!
        x.clock=ms(13,0,1);x.wake(old.second);assertEquals(0,x.started);assertEquals(ms(14,0,1),x.pi!!.first)
    }
    @Test fun noonAndEveningActualDeliveryKeepTheSame1006TicketAcrossRestoresAndDuplicates(){
        assertEquals(1006,TomorrowSlot.REQUEST)
        for((hour,minute) in listOf(12 to 0,22 to 30)){
            val x=Fixture("restore-"+hour);x.clock=ms(hour,minute)-60_000;x.manager.refresh()
            val nominal=x.pi!!;assertEquals(ms(hour,minute),nominal.first)
            x.clock=nominal.first;x.choice=TomorrowGateResult.Defer("service_not_connected");x.wake()
            val retry=x.pi!!;assertEquals(nominal.first+900_000,retry.first);assertNotEquals(nominal.second,retry.second)
            for(shift in listOf(300_000L,480_000L)){x.clock=nominal.first+shift;x.manager=x.port()
                assertEquals("restored_same_slot",x.manager.refresh());assertEquals(retry,x.pi)
                assertEquals("stale_or_early",x.wake(nominal.second));assertEquals("early_restored_same_slot",x.wake(retry.second))}
            x.clock=retry.first;x.choice=TomorrowGateResult.Defer("checkin_pending");x.wake();val second=x.pi!!
            assertEquals(retry.first+900_000,second.first);assertEquals(0,x.started)
            assertEquals("stale_or_early",x.wake(retry.second));x.clock=second.first;x.choice=TomorrowGateResult.Start
            x.wake();assertEquals(1,x.started);assertEquals(if(hour==12)ms(22,30) else ms(12,0,1),x.pi!!.first)
            assertEquals("stale_or_early",x.wake(second.second));assertEquals(4,x.gates)
        }
    }
    @Test fun disabledChangedTimeAndReenableDoNotResurrectAnOldTicket(){
        val x=Fixture("epoch");x.manager.refresh();x.clock=ms(12,0);x.choice=TomorrowGateResult.Defer("occupied");x.wake();val old=x.pi!!
        x.sel=RetrySettings(base.copy(enabled=false),"daily","off");x.manager.refresh();assertNull(x.pi)
        x.sel=RetrySettings(base,"daily","on");x.manager=x.port();x.manager.refresh();val newer=x.pi!!
        assertEquals(ms(22,30),newer.first);x.clock=old.first;assertEquals("stale_or_early",x.wake(old.second));assertEquals(newer,x.pi)
        x.sel=RetrySettings(base.copy(tomorrowHour=14),"daily","time");x.manager.refresh();assertEquals(ms(14,0),x.pi!!.first)
        assertEquals("stale_or_early",x.wake(null));assertEquals(0,x.started)
    }
    @Test fun noPastAlarmOnBootstrapAndAlreadyDueActualReceiptIsNeverConvertedIntoEarlyWork(){
        val x=Fixture("late");x.manager.refresh();x.clock=ms(12,0);x.choice=TomorrowGateResult.Defer("busy");x.wake();val due=x.pi!!
        x.clock=ms(12,17);x.manager=x.port();val arms=x.arms.size
        assertEquals("awaiting_already_due_os_delivery",x.manager.refresh());assertEquals(arms,x.arms.size)
        x.choice=TomorrowGateResult.Start;x.wake(due.second);assertEquals(1,x.started)
        val y=Fixture("boot");y.manager.refresh();y.clock=ms(12,0);y.choice=TomorrowGateResult.Defer("busy");y.wake()
        val stale=y.pi!!;y.clock=ms(12,17);y.manager=y.port();y.manager.refresh(boot=true);assertEquals(ms(22,30),y.pi!!.first)
        assertEquals("stale_or_early",y.wake(stale.second));assertEquals(0,y.started)
        val z=Fixture("rollback");z.manager.refresh();z.clock=ms(12,0);z.choice=TomorrowGateResult.Defer("busy");z.wake()
        val old=z.pi!!;z.clock=ms(11,59);z.manager.refresh();assertEquals(ms(12,0),z.pi!!.first);assertNotEquals(old,z.pi)
        z.clock=old.first;assertEquals("stale_or_early",z.wake(old.second))
    }
    @Test fun cutoffAndDurableCompletionRetainExistingGateAndEveningSweep(){
        for((minute,expected) in listOf(5 to ms(23,20),6 to ms(12,0,1))){
            val x=Fixture("cutoff"+minute);x.clock=ms(22,29);x.manager.refresh()
            x.clock=ms(23,minute);x.choice=TomorrowGateResult.Defer("occupied");x.wake();assertEquals(expected,x.pi!!.first)
        }
        val y=Fixture("complete");y.manager.refresh();y.clock=ms(12,0);y.choice=TomorrowGateResult.Skip("already_complete")
        y.wake();assertEquals(ms(22,30),y.pi!!.first);assertEquals(0,y.started)
        y.clock=ms(22,30);y.choice=TomorrowGateResult.Start;y.wake();assertEquals(1,y.started)
    }
    @Test fun slotWriteOrArmFailureNeverAuthorizesBusinessAndRecreationRestoresTheSameFuturePlan(){
        val x=Fixture("io");x.failCommitAt=1;assertEquals("prepare_unverified",x.manager.refresh());assertNull(x.pi)
        val y=Fixture("ack");y.failCommitAt=2;assertEquals("ack_unverified",y.manager.refresh());val planned=y.pi!!
        y.clock=planned.first;assertEquals("untrusted_or_disabled",y.wake());y.manager=y.port();assertEquals("stale_or_early",y.wake());assertEquals(0,y.started)
        val z=Fixture("os");z.failArm=true;assertTrue(runCatching{z.manager.refresh()}.exceptionOrNull() is SecurityException)
        assertNull(z.pi);z.failArm=false;z.manager=z.port();assertEquals("armed",z.manager.refresh());assertEquals(ms(12,0),z.pi!!.first)
        z.unavailable=true;val unchanged=z.pi;z.clock=ms(12,0);assertEquals("settings_unavailable",z.wake());assertEquals(unchanged,z.pi)
    }
    @Test fun legacyBridgeIsOnlyVirginNominalMinuteAndNoChangeOfBusinessDate(){
        val x=Fixture("legacy");x.clock=ms(12,15);assertEquals("unbound_legacy",x.wake(null));assertEquals(0,x.started)
        x.clock=ms(12,0);x.wake(null);assertEquals(1,x.started);assertEquals("stale_or_early",x.wake(null))
        val y=Fixture("day");y.manager.refresh();val old=y.pi!!;y.clock=ms(12,0,1);assertEquals("old_day_armed",y.wake(old.second));assertEquals(ms(22,30,1),y.pi!!.first)
        assertEquals(0,y.started)
    }
    @Test fun malformedAuthoritativeSettingsNeverCancelNewerConfirmedAlarm(){
        val x=Fixture("bad_json");x.manager.refresh();val kept=x.pi
        for(raw in listOf("not json","{}",org.json.JSONObject(base.toJson()).put("enabled","yes").toString(),base.toJson().replace("BOTH","unknown"))){
            x.sel=Prefs.strictTomorrowSelection(raw,"regular","modern")
            assertNull(x.sel);assertEquals("settings_unavailable",x.manager.refresh());assertEquals(kept,x.pi)
        }
        assertNull(Prefs.strictTomorrowSelection(null,"regular","modern"))
        assertEquals(base,Prefs.strictTomorrowSelection(base.toJson(),"regular","modern")?.settings)
    }
    @Test fun bothTransitionFencesRegisterWithoutBlockingCallerAndReleaseAfterDurableWrite():Unit=runBlocking{
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        val finish=java.util.concurrent.CountDownLatch(1)
        try{
            val ds=PreferenceDataStoreFactory.create(scope=scope,produceFile={File(tmp.root,"contention.preferences_pb")})
            val regular=RetrySelectionFence();Prefs.saveInStore(ds,base,true,regular)
            val inTm=CompletableDeferred<Unit>()
            val reader=launch(Dispatchers.IO){TomorrowSlot.configFence.delivery({fail("unexpected deferral")},{
                inTm.complete(Unit);check(finish.await(5,java.util.concurrent.TimeUnit.SECONDS))})}
            withTimeout(5000){inTm.await()}
            val writer=async(start=CoroutineStart.UNDISPATCHED){Prefs.saveInStore(ds,base.copy(enabled=false),true,regular)}
            assertFalse(writer.isCompleted);var refused=0
            regular.delivery({refused++},{fail("RT overlap")});TomorrowSlot.configFence.delivery({refused++},{fail("TM overlap")})
            assertEquals(2,refused);assertTrue(Prefs.retrySettings(ds).settings.enabled)
            finish.countDown();reader.join();withTimeout(5000){writer.await()}
            assertFalse(Prefs.retrySettings(ds).settings.enabled)
            var free=0;regular.delivery({fail("stale RT fence")},{free++});TomorrowSlot.configFence.delivery({fail("stale TM fence")},{free++})
            assertEquals(2,free)
        }finally{finish.countDown();scope.coroutineContext[Job]!!.cancelAndJoin()}
    }
    @Test fun activeConfigurationWriterCanOnlyGetTheExistingStartRefusedDeferral():Unit=runBlocking{
        val x=Fixture("fence");x.manager.refresh();x.clock=ms(12,0)
        val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
        val save=launch(start=CoroutineStart.UNDISPATCHED){TomorrowSlot.configFence.change{entered.complete(Unit);release.await()}}
        try{entered.await();assertEquals("recheck_armed",x.wake());assertEquals(0,x.started);assertEquals(ms(12,15),x.pi!!.first)}
        finally{release.complete(Unit);save.join()}
        x.clock=ms(12,15);x.wake();assertEquals(1,x.started)
    }
    @Test fun recheckWhichAlreadyCrossesEveningBoundaryIsNotResetOrDuplicatedByRefresh(){
        val x=Fixture("boundary");x.manager.refresh();x.clock=ms(22,20);x.choice=TomorrowGateResult.Defer("another_run_active")
        x.wake();val due=x.pi!!;assertEquals(ms(22,35),due.first)
        x.clock=ms(22,25);x.manager.refresh();assertEquals(due,x.pi)
        x.clock=ms(22,30);assertEquals("early_restored_same_slot",x.wake());assertEquals(0,x.started)
        x.clock=ms(22,35);x.choice=TomorrowGateResult.Start;x.wake();assertEquals(1,x.started);assertEquals(ms(12,0,1),x.pi!!.first)
    }
    @Test fun delayedRealDeliveryVersusRepeatedReconnectProtectsOnlyAnExistingFutureEveningAppointment(){
        fun overdue(tag:String):Fixture{
            val x=Fixture(tag);x.manager.refresh();x.clock=ms(12,0);x.choice=TomorrowGateResult.Defer("busy");x.wake()
            assertEquals(ms(12,15),x.pi!!.first);return x
        }
        val x=overdue("lateReal");val original=x.pi!!
        for(t in listOf(ms(12,31),ms(22,14))){x.clock=t;x.manager=x.port();assertEquals("awaiting_already_due_os_delivery",x.manager.refresh());assertEquals(original,x.pi)}
        x.choice=TomorrowGateResult.Start;x.wake(original.second);assertEquals(1,x.started);assertEquals(ms(22,30),x.pi!!.first)
        for(t in listOf(ms(22,15),ms(22,29))){
            val y=overdue("protect"+t);val old=y.pi!!;y.clock=t;y.manager.refresh()
            assertEquals(ms(22,30),y.pi!!.first);assertNotEquals(old.second,y.pi!!.second)
            assertEquals("stale_or_early",y.wake(old.second));assertEquals(0,y.started)
            y.clock=ms(22,30);y.manager.refresh();y.choice=TomorrowGateResult.Start;y.wake();assertEquals(1,y.started)
        }
        val z=overdue("exactEvening");val id=z.pi!!.second;z.clock=ms(22,30);assertEquals("awaiting_already_due_os_delivery",z.manager.refresh())
        z.clock=ms(23,20);assertEquals("awaiting_already_due_os_delivery",z.manager.refresh());z.clock=ms(23,21)
        z.manager.refresh();assertEquals(ms(12,0,1),z.pi!!.first);assertEquals("stale_or_early",z.wake(id))
        assertTrue(TomorrowSlot.freshBoot("android.intent.action.BOOT_COMPLETED"))
        for(action in listOf(null,"android.intent.action.MY_PACKAGE_REPLACED","android.intent.action.QUICKBOOT_POWERON",
            "android.intent.action.TIME_SET","android.intent.action.TIMEZONE_CHANGED","android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"))
            assertFalse(TomorrowSlot.freshBoot(action))
    }
    @Test fun rejectedActualWakeIsNotMistakenForAnUndeliveredOsWakeAndCannotDamageNewerOne(){
        val x=Fixture("seen");x.manager.refresh();x.clock=ms(12,0);x.choice=TomorrowGateResult.Defer("busy");x.wake()
        val due=x.pi!!;x.clock=due.first;x.unavailable=true;assertEquals("settings_unavailable",x.wake());assertEquals(0,x.started)
        x.unavailable=false;x.clock+=60_000;x.manager=x.port();x.manager.refresh();val fixed=x.pi!!
        assertEquals(ms(22,30),fixed.first);assertNotEquals(due.second,fixed.second);assertEquals("stale_or_early",x.wake(due.second))
        val store=FileSharedPreferences(x.f);assertFalse(TomorrowSlot.noteUnadmittedDelivery(store,due.second,x.clock))
        assertFalse(TomorrowSlot.noteUnadmittedDelivery(store,fixed.second,x.clock)) // exact future alarm was not due
        x.clock=fixed.first;assertTrue(TomorrowSlot.noteUnadmittedDelivery(store,fixed.second,x.clock));x.manager=x.port()
        x.clock+=60_000;x.manager.refresh();assertEquals(ms(12,0,1),x.pi!!.first);assertEquals(0,x.started)
    }
    @Test fun finalEligibilityFollowsSlowReadAndActualOwnerCannotBePreemptedAtTheServiceBoundary(){
        val x=Fixture("newCheckin");x.manager.refresh();x.clock=ms(12,0);var first=false;var nowBusy=false
        x.whenRead={if(first)nowBusy=true}
        val result=x.manager.delivery(x.pi!!.second,{cfg->
            val busy=nowBusy;first=true
            TomorrowGate.decide(cfg.settings.mode,true,720,720,true,false,busy,false,true,false)
        },{fail("newly pending check-in must not start TM");false})
        assertEquals("recheck_armed",result);assertEquals(ms(12,15),x.pi!!.first)
        val owner=UiOwnership();val active=owner.acquire("RAKUTEN","CI",10,1000,false)!!
        assertNull(owner.reserveIdleTomorrow("TM-rejected"));assertTrue(owner.valid(active,20))
        owner.release(active);val tm=owner.reserveIdleTomorrow("TM-accepted")!!
        assertNull(owner.acquire("STEAK","CI-next",20,2000,false));assertEquals(tm,owner.owner())
        owner.release(tm);assertNull(owner.reserveIdleTomorrow("RT"))
    }
    @Test fun dispatchLaneDoesNotBlockMainOrExtendItsDeadlineOnRepeatedReads():Unit=runBlocking{
        var t=100L;val budget=TomorrowDispatchLane({t},50)
        budget.run({fail("failed to enter")},{assertEquals(50L,budget.remaining());t+=40;assertEquals(10L,budget.remaining());t+=20;assertEquals(0L,budget.remaining());"ok"})
        val busy=TomorrowDispatchLane({System.nanoTime()/1_000_000},50)
        val entered=CompletableDeferred<Unit>();val finish=java.util.concurrent.CountDownLatch(1)
        val holder=launch(Dispatchers.IO){busy.run({fail("first refused")},{entered.complete(Unit);check(finish.await(5,java.util.concurrent.TimeUnit.SECONDS));"held"})}
        try{withTimeout(5000){entered.await()};var denied=0
            assertEquals("admission_wait_expired",busy.run({denied++},{fail("busy lane ran");"unexpected"}));assertEquals(1,denied)
        }finally{finish.countDown();holder.join()}
    }
    @Test fun genuineBootCrossingDueRestoresStrictlyFutureOnceForArmedPreparedAndBrandNewCases(){
        for(kind in listOf("armed","prepared","virgin")){
            val x=Fixture("cross_"+kind)
            if(kind!="virgin"){
                if(kind=="prepared")x.failCommitAt=2
                x.manager.refresh();x.failCommitAt=0;x.manager=x.port()
            }
            x.clock=ms(12,0)-100;x.pi=null // physical alarm does NOT survive true BOOT
            var n=0
            x.whenRead={if(++n==2)x.clock=ms(12,0)+200}
            val before=x.arms.size
            assertEquals(kind,"boot_next_nominal_armed",x.manager.refresh(true))
            assertEquals(kind,ms(22,30),x.pi!!.first);assertEquals(before+1,x.arms.size);assertEquals(0,x.started)
        }
        val r=Fixture("ordinary_cross");r.manager.refresh();r.clock=ms(12,0)-100
        var n=0;r.whenRead={if(++n==2)r.clock=ms(12,0)+1};val original=r.pi
        assertEquals("awaiting_already_due_os_delivery",r.manager.refresh(false));assertEquals(original,r.pi)
        val z=Fixture("second_cross");z.clock=ms(12,0)-100
        var i=0;z.whenRead={i++;if(i==2)z.clock=ms(12,0)+1;if(i==4)z.clock=ms(22,30)+1}
        assertEquals("boot_next_nominal_due_during_prepare_no_dispatch",z.manager.refresh(true))
        assertNull(z.pi);assertEquals(0,z.started);assertTrue(i<=6)
    }
    @Test fun trustedConfigReadFinishingAfterCutoffDoesNotReplaceAnExistingPlan(){
        val x=Fixture("expired_with_config");x.manager.refresh();val old=x.pi;val writes=x.writes
        x.sel=RetrySettings(base.copy(tomorrowHour=13),"daily","new-time")
        var n=0;x.whenRead={if(++n==2)x.hasBudget=false}
        assertEquals("stale_configuration",x.manager.refresh())
        assertEquals(old,x.pi);assertEquals(writes,x.writes);assertEquals(0,x.started)
    }
    @Test fun actualReceiverBudgetIncludesQueueAndReleasesExactlyOnceWithoutWaitingForBlockedWorkers(){
        var t=1_000L;val lane=TomorrowDispatchLane({t},100)
        val receipt=TomorrowReceiveReceipt({t},100)
        val queue=mutableListOf<()->Unit>();var at=-1L;var timer:(()->Unit)?=null
        var finished=0;var closed=0;var business=0;var held=0;var independent=0
        receipt.dispatch(1_000,{finished++},{delay,f->at=t+delay;timer=f;val cancel:()->Unit={closed++};cancel},
            {q->queue+=q},{
                val result=lane.run({held++},{business++;"started"},1_000L)
                assertEquals("admission_wait_expired",result)
            },{independent++})
        assertEquals(1_100,at);t=1_101;timer!!() // receiver finished despite neither worker running
        assertEquals(1,finished);assertEquals(0,independent);queue.forEach{it()};timer!!()
        assertEquals(1,finished);assertEquals(1,closed);assertEquals(1,held);assertEquals(0,business);assertEquals(1,independent)
        t=1_070;var timely=0
        assertEquals("ok",lane.run({fail("part of original budget remains")},{
            assertEquals(30L,lane.remaining());timely++;"ok"
        },1_000L));assertEquals(1,timely)
    }
    @Test fun realBootEntryRetainsDailyProtectionAfterReservationTimeoutAndFinishesOnlyOnce(){
        fun scenario(tag:String,runDailyAt:Long?,expectAt:Long,expectDaily:Boolean){
            val dailyAlarm=File(tmp.root,"daily-bootstrap-"+tag)
            val jobs=mutableListOf<()->Unit>();val timers=mutableMapOf<Long,()->Unit>()
            var elapsed=0L;var finishAt=-1L;var completions=0;var tmStarts=0;var tmDenied=0
            val lane=TomorrowDispatchLane({elapsed},3000L)
            BootReceiptProtection.start({completions++;finishAt=elapsed},{budget,release,work->
                TomorrowReceiveReceipt({elapsed},budget).dispatch(0,release,{delay,cb->timers[delay]=cb;val cancel:()->Unit={};cancel},
                    {job->jobs+=job},work)
            },daily={dailyAlarm.writeText("00:03 ordinary bootstrap completed")},tm={
                lane.run({tmDenied++},{tmStarts++;"ok"},0L)
            })
            assertEquals(setOf(3000L,8000L),timers.keys);assertEquals(2,jobs.size)
            if(runDailyAt!=null&&runDailyAt<3000L){elapsed=runDailyAt;jobs[0]();assertEquals(0,completions)}
            elapsed=3000;timers[3000L]!!()
            if(runDailyAt==null||runDailyAt>3000){assertEquals(0,completions);assertFalse(dailyAlarm.exists())}
            if(runDailyAt!=null&&runDailyAt>3000){elapsed=runDailyAt;jobs[0]()}
            jobs[1]();assertEquals(0,tmStarts);assertEquals(1,tmDenied)
            elapsed=8000;timers[8000L]!!();timers[3000L]!!()
            assertEquals(1,completions);assertEquals(expectAt,finishAt);assertEquals(expectDaily,dailyAlarm.exists())
        }
        scenario("cold-four-seconds",4000,4000,true)
        scenario("daily-early",1000,3000,true)
        scenario("both-unavailable",null,8000,false) // explicit protection bound, not a guarantee past it
    }
    @Test fun cold1006WritesFinalLocalGateAndOutcomeWithoutRenewingTheOriginalBusinessDeadline(){
        for(late in listOf(false,true)){
            val x=Fixture("cold"+late);x.manager.refresh();x.clock=ms(12,0)
            val evidence=File(tmp.root,"cold-1006-"+late+".log")
            var mono=if(late)4000L else 40L;val lane=TomorrowDispatchLane({mono},3000L)
            var gate="gate=not_entered";var decisions=0;var prep=0;val before=x.arms.size
            TomorrowWakeEvidence.capture(decide={
                decisions++
                lane.run({},{
                    x.manager.delivery(x.pi!!.second,{
                        gate="gate=defer/service_not_connected";TomorrowGateResult.Defer("service_not_connected")
                    },{fail("must not start reservation");false})
                },0L)
            },detail={gate},prepareLocal={prep++;mono+=4000;evidence.createNewFile()},emit={
                assertTrue(evidence.exists());evidence.appendText(it)
            })
            assertEquals(1,prep);assertEquals(1,decisions);assertEquals(0,x.started)
            assertEquals(if(late)"admission_wait_expired gate=not_entered" else "recheck_armed gate=defer/service_not_connected",evidence.readText())
            assertEquals(if(late)before else before+1,x.arms.size)
        }
        var line="";TomorrowWakeEvidence.capture({"settings_unavailable"},{"gate=not_entered"},
            {throw java.io.IOException("private log inaccessible")},{line=it})
        assertEquals("settings_unavailable gate=not_entered local_sink_unavailable",line)
    }
    @Test fun realSettingsTransactionRotatesOnlyTomorrowRelevantGenerationAndProductionUsesOneSink():Unit=runBlocking{
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        try{
            val ds=PreferenceDataStoreFactory.create(scope=scope,produceFile={File(tmp.root,"generation.preferences_pb")})
            val regular=RetrySelectionFence();Prefs.saveInStore(ds,base,true,regular)
            val a=Prefs.retrySettings(ds);Prefs.saveInStore(ds,base.copy(rewardEnabled=true),true,regular)
            assertEquals(a.tomorrowEpoch,Prefs.retrySettings(ds).tomorrowEpoch)
            Prefs.saveInStore(ds,base.copy(tomorrowHour=13),true,regular);val b=Prefs.retrySettings(ds)
            assertNotEquals(a.tomorrowEpoch,b.tomorrowEpoch);assertEquals(a.epoch,b.epoch)
            Prefs.saveInStore(ds,base.copy(enabled=false),true,regular);Prefs.saveInStore(ds,base,false,regular)
            assertNotEquals(a.tomorrowEpoch,Prefs.retrySettings(ds).tomorrowEpoch)
        }finally{scope.coroutineContext[Job]!!.cancelAndJoin()}
        val dir=listOf("src/main/java/com/anapocket/auto","app/src/main/java/com/anapocket/auto").map{File(it)}.first{it.isDirectory}
        fun s(n:String)=File(dir,n+".kt").readText()
        assertTrue(s("Scheduler").contains("tmSlots(ctx).delivery(id"));assertTrue(s("Scheduler").contains("tmSlots(ctx).refresh(afterBoot)"))
        assertTrue(s("Scheduler").contains("tmBackground.launch"));assertTrue(s("BootReceiver").contains("goAsync()"))
        for(n in listOf("BootReceiver","AlarmReceiver"))assertTrue(s(n).substringAfter("override fun onReceive")
            .let{it.indexOf("val enteredAt=android.os.SystemClock.elapsedRealtime()") in 0 until it.indexOf("goAsync()")&&(it.contains("TomorrowReceiveReceipt.start(enteredAt")||it.contains("TomorrowReceiveReceipt.startBounded(enteredAt"))})
        assertTrue(s("BootReceiver").contains("BootReceiptProtection.start("))
        assertTrue(s("Scheduler").contains("TomorrowWakeEvidence.capture(decide=")&&s("Scheduler").contains("prepareLocal={Logger.init(ctx)}"))
        assertTrue(s("AlarmReceiver").contains("dispatchTomorrow(app,\"alarm\",id,enteredAt)"))
        assertTrue(s("BootReceiver").contains("enteredAt=enteredAt"))
        assertTrue(s("AutoAccessibilityService").contains("if(!canStart()||CheckinRuntime.activeApp"))
        assertTrue(s("AutoAccessibilityService").substringAfter("fun startTomorrowReserve(").substringBefore("val untilStop").let{
            it.indexOf("reserveIdleTomorrow(run)") in 0 until it.indexOf("isRunning=true")})
        assertTrue(s("Scheduler").contains("pending(app,TomorrowSlot.REQUEST"));assertTrue(s("AlarmReceiver").contains("intent.getStringExtra(\"tmSlotId\")"))
        assertTrue(s("BootReceiver").contains("afterBoot=TomorrowSlot.freshBoot(action)"));assertTrue(s("AutoAccessibilityService").contains("Scheduler.schedule(this)"))
    }
}
