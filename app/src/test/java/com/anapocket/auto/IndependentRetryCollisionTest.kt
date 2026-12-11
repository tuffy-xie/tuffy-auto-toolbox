package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test

class IndependentRetryCollisionTest {
    private val d="2026-12-09";private val src="RT-source"
    private val ad="AD00000000-0000-0000-0000-000000000001"
    private val ch="CH00000000-0000-0000-0000-000000000002"
    private inner class Fake:IndependentRetryCollision.Port{
        var s=IndependentRetryCollision.Ticket(d,src,120_000L,2_000_000L,0L,null)
        var success=true;var atArm:()->Unit={};var onRead:()->Unit={}
        var alarm:Long?=null;val sends=mutableListOf<Long>();val marks=mutableListOf<Long>();val drops=mutableListOf<String>()
        override fun ticket():IndependentRetryCollision.Ticket{onRead();return s}
        override fun arm(at:Long):Boolean{atArm();sends+=at;if(success)alarm=at;return success}
        override fun record(at:Long){marks+=at;s=s.copy(marked=at)}
        override fun withdraw(why:String){drops+=why;s=s.copy(source=null,marked=0)}
        fun fire(owner:String?,otherBusy:Boolean=false):Boolean {
            val w=IndependentRetryCollision.wait(owner,s.marked,s.now,otherBusy)?:return false
            IndependentRetryCollision.handle(d,src,w,this);return true
        }
    }
    @Test fun bothStandaloneOwnersRearmOnlyOriginalTicketAndIdleLaterReachesLegacyStartOnce(){
        for(owner in listOf(ad,ch)){
            val f=Fake();assertTrue(f.fire(owner));assertEquals(300_000L,f.alarm);assertEquals(src,f.s.source)
            f.s=f.s.copy(now=155_000);assertTrue(f.fire(null));assertEquals(300_000L,f.alarm) // duplicate keeps same due
            f.s=f.s.copy(now=300_000);assertFalse(f.fire(null));assertEquals(src,f.s.source)
            assertEquals(listOf(300_000L,300_000L),f.sends);assertTrue(f.drops.isEmpty())
        }
    }
    @Test fun confirmedCollisionThenTomorrowOrThirdPartyCheckinCarriesNewDueAndIgnoresDuplicate(){
        for(tm in listOf(true,false)){
            val f=Fake();f.fire(ad)
            f.s=f.s.copy(now=f.s.marked)
            val next=f.s.now+(if(tm)3 else 10)*60_000L
            assertTrue(f.fire(if(tm)"TM-existing" else null,!tm));assertEquals(next,f.s.marked)
            f.s=f.s.copy(now=f.s.now+10);assertTrue(f.fire("TM-existing"));assertEquals(next,f.alarm)
            assertTrue(f.fire(null));assertEquals(next,f.s.marked)
            f.s=f.s.copy(now=next);assertFalse(f.fire(null));assertEquals(src,f.s.source)
        }
    }
    @Test fun unrelatedAndUnmarkedRetainOriginalArbitration(){
        val f=Fake()
        for(owner in listOf(null,"RT-real","TM-normal","NAV","ADbad","CHother",""))
            assertFalse(f.fire(owner))
        assertFalse(f.fire(null,true));assertTrue(f.sends.isEmpty())
        f.fire(ad);f.s=f.s.copy(now=f.s.marked);assertTrue(f.fire(""));assertTrue(f.s.marked>f.s.now)
    }
    @Test fun cutoffOrInvalidOriginalWithdrawsWithoutAlarmingOrPreemptingTomorrow(){
        for(why in listOf("source_run_stopped_by_user","account_safety","day_finished","schedule_disabled")){
            val f=Fake();f.fire(ad);f.s=f.s.copy(now=f.s.marked,reject=why)
            assertTrue(f.fire("TM-existing"));assertEquals(listOf(why),f.drops);assertNull(f.s.source);assertEquals(1,f.sends.size)
        }
        val f=Fake();f.s=f.s.copy(now=604_000,end=607_000,marked=601_000)
        f.fire("TM-existing");assertEquals(607_000L,f.alarm)
        f.s=f.s.copy(now=608_000);f.fire("TM-existing");assertEquals(listOf("too_late"),f.drops);assertEquals(1,f.sends.size)
    }
    @Test fun staleReplacedOrCrossDayNeverTouchesNewerTicketFailedArmCannotStrandOriginal(){
        val a=Fake();a.s=a.s.copy(source="RT-new");assertTrue(a.fire(ad));assertTrue(a.sends.isEmpty());assertTrue(a.drops.isEmpty())
        val b=Fake();b.s=b.s.copy(day="next");assertTrue(b.fire(ch));assertTrue(b.sends.isEmpty());assertTrue(b.drops.isEmpty())
        val c=Fake();c.success=false;assertTrue(c.fire(ad));assertNull(c.s.source);assertEquals(listOf("alarm_not_set"),c.drops)
        val e=Fake();e.atArm={e.s=e.s.copy(source="RT-new",marked=0)};assertTrue(e.fire(ad));assertTrue(e.marks.isEmpty());assertTrue(e.drops.isEmpty())
    }
    @Test fun duplicateThatCrossesDueDuringValidationDefersRatherThanDroppingValidTicket(){
        val f=Fake();f.s=f.s.copy(now=299_999L,marked=300_000L);var n=0
        f.onRead={if(++n==2)f.s=f.s.copy(now=300_001)}
        assertTrue(f.fire("TM-existing"));assertEquals(600_000L,f.alarm);assertEquals(src,f.s.source)
    }

    @Test fun trackedDueIdleRefusesModeRiskStopCompletionCutoffAndWrongTicketWithoutDebit(){
        fun release(f:Fake)=IndependentRetryCollision.release(d,src,f){null to false}
        for(reason in listOf("schedule_disabled","account_safety","day_finished","source_run_stopped_by_user")){
            val f=Fake();f.fire(ad);f.s=f.s.copy(now=f.s.marked,reject=reason)
            assertFalse(release(f));assertEquals(listOf(reason),f.drops);assertNull(f.s.source);assertEquals(1,f.sends.size)
        }
        val late=Fake();late.fire(ch);late.s=late.s.copy(now=late.s.end)
        assertFalse(release(late));assertEquals(listOf("too_late"),late.drops)
        val stale=Fake();stale.fire(ad);stale.s=stale.s.copy(source="RT-new",now=stale.s.marked)
        assertFalse(release(stale));assertEquals("RT-new",stale.s.source);assertTrue(stale.drops.isEmpty())
        val ok=Fake();ok.fire(ad);ok.s=ok.s.copy(now=ok.s.marked)
        assertTrue(release(ok));assertEquals(src,ok.s.source);assertEquals(1,ok.sends.size)
    }
    @Test fun trackedDueFinalOwnerCheckDefersInsteadOfConsumingIfAnotherTaskAppears(){
        for((owner,checkin,ms) in listOf(Triple(ad,false,300_000L),Triple("TM-real",false,180_000L),Triple(null,true,600_000L))){
            val f=Fake();f.fire(ch);f.s=f.s.copy(now=f.s.marked);val now=f.s.now
            assertFalse(IndependentRetryCollision.release(d,src,f){owner to checkin})
            assertEquals(now+ms,f.alarm);assertEquals(src,f.s.source);assertTrue(f.drops.isEmpty())
        }
    }
    private val fx="FX00000000-0000-0000-0000-000000000003"
    @get:org.junit.Rule val disk=org.junit.rules.TemporaryFolder()
    private fun prefs(name:String)=FileSharedPreferences(disk.newFile(name)).apply{
        check(edit().putString("pending_$d",src).putString("selection_epoch_$d","epoch")
                .putInt("count_$d",2).putInt("nofill_count_$d",1).putBoolean("nofill_$d",false).commit())
    }
    @Test fun freshOrTrackedRetryLosesToLateFixedOwnerWithoutDebitAndRearmsOnlyOriginal(){
        for(tracked in listOf(false,true)){
            val p=prefs("fixed-"+tracked);val latch=Any();var owner:String?=null
            val f=Fake();if(tracked){assertTrue(f.fire(ad));f.s=f.s.copy(now=f.s.marked)}
            assertNull(owner) // receiver captured idle just before FX published under the same service monitor
            val other=Thread {synchronized(latch){owner=fx}}
            other.start();other.join(5000);assertFalse(other.isAlive)
            val original=p.all
            val decision=IndependentRetryCollision.admit(latch,{
                IndependentRetryCollision.ticketRefusal(true,RegularRetrySelection.delivered(p,d,src,"epoch"),true,false)
            },
                {owner},{error("must not debit a fixed owner")},{error("must not start")})
            assertEquals(IndependentRetryCollision.Admission.INDEPENDENT_LATE,decision)
            f.atArm={assertFalse(Thread.holdsLock(latch));assertEquals(src,p.getString("pending_$d",null))}
            IndependentRetryCollision.handle(d,src,IndependentRetryCollision.Wait.INDEPENDENT,f)
            assertEquals(original,p.all)
            assertEquals(f.s.now-f.s.now%300_000+300_000,f.alarm)
            f.s=f.s.copy(now=f.s.now+5);assertTrue(f.fire(null))
            assertEquals(src,f.s.source);assertTrue(f.drops.isEmpty())
        }
    }
    @Test fun retryDebitAndOriginalStartAreAtomicAgainstFixedAdmissionAndConsumeExactlyOnce(){
        for(mode in 0..2){
            val p=prefs("retry-"+mode);val latch=Any();var owner:String?=null;var starts=0
            val entering=java.util.concurrent.CountDownLatch(1)
            val releasedDebit=java.util.concurrent.CountDownLatch(1)
            val competitor=java.util.concurrent.CountDownLatch(1)
            val waited=java.util.concurrent.atomic.AtomicBoolean()
            val other=Thread {
                if(entering.await(5,java.util.concurrent.TimeUnit.SECONDS)){
                    competitor.countDown()
                    synchronized(latch){waited.set(releasedDebit.count==0L&&owner==src);if(owner==null)owner=fx}
                }
            }
            other.start()
            fun attempt()=IndependentRetryCollision.admit(latch,{
                IndependentRetryCollision.ticketRefusal(true,RegularRetrySelection.delivered(p,d,src,"epoch"),true,false)
            },
                {owner},{
                    assertTrue(Thread.holdsLock(latch));entering.countDown()
                    assertTrue(competitor.await(5,java.util.concurrent.TimeUnit.SECONDS))
                    IndependentRetryCollision.debit(p,d,mode==1,mode==2)
                },{
                    assertTrue(Thread.holdsLock(latch));starts++;owner=src;releasedDebit.countDown();true
                })
            try{assertEquals(IndependentRetryCollision.Admission.STARTED,attempt())}
            finally{entering.countDown();other.join(5000)}
            assertTrue(waited.get());assertEquals(1,starts)
            assertNull(p.getString("pending_$d",null));assertEquals(2+if(mode==0)1 else 0,p.getInt("count_$d",0))
            assertEquals(1+if(mode==2)1 else 0,p.getInt("nofill_count_$d",0));assertFalse(p.getBoolean("nofill_$d",true))
            assertEquals(IndependentRetryCollision.Admission.STALE,attempt());assertEquals(1,starts)
        }
    }
    @Test fun lateReplacementEpochMidnightOrUnverifiedDebitDoesNotStartOrTouchReplacement(){
        for(reason in listOf("epoch","source","midnight","disk")){
            val p=prefs("late-"+reason);var edgeDay=d
            when(reason){
                "epoch"->p.edit().putString("selection_epoch_$d","different").commit()
                "source"->p.edit().putString("pending_$d","RT-new").commit()
                "midnight"->edgeDay="2026-12-10"
                "disk"->p.failCommits=1
            }
            val original=p.all
            val result=IndependentRetryCollision.admit(Any(),{
                IndependentRetryCollision.ticketRefusal(edgeDay==d,RegularRetrySelection.delivered(p,d,src,"epoch"),true,false)
            },
                {null},{IndependentRetryCollision.debit(p,d,false,false)},{error("must not start")})
            assertEquals(if(reason=="disk")IndependentRetryCollision.Admission.DEBIT_UNVERIFIED else IndependentRetryCollision.Admission.STALE,result)
            assertEquals(original,p.all)
        }
    }
    @Test fun finalGateRefusalAfterIdleDoesNotDebitAndOnlyExactCutoffWithdrawsOutsideLock(){
        for(edge in listOf(IndependentRetryCollision.Admission.EXPIRED,IndependentRetryCollision.Admission.SERVICE_LOST,
                           IndependentRetryCollision.Admission.SERVICE_REPLACED,IndependentRetryCollision.Admission.STALE)){
            val p=prefs("validation-"+edge.name);val latch=Any()
            val original=p.all
            val refused=IndependentRetryCollision.admit(latch,{
                if(edge==IndependentRetryCollision.Admission.EXPIRED)
                    IndependentRetryCollision.ticketRefusal(true,RegularRetrySelection.delivered(p,d,src,"epoch"),true,true)
                else edge
            },{null},{error("refusal cannot consume")},{error("refusal cannot publish")})
            assertEquals(edge,refused);assertEquals(original,p.all)
        }
        assertEquals(IndependentRetryCollision.Admission.STALE,IndependentRetryCollision.ticketRefusal(false,true,true,true))
        assertEquals(IndependentRetryCollision.Admission.STALE,IndependentRetryCollision.ticketRefusal(true,false,true,true))
    }
    @Test fun serviceLostDuringCommittedDebitDoesNotPublishOrDebitAgain(){
        val p=prefs("loss-during-commit");val latch=Any();var serviceLive=true;var owner:String?=null
        var publications=0
        p.onCommit={_,applied->if(applied)serviceLive=false}
        fun admit()=IndependentRetryCollision.admit(latch,{
            IndependentRetryCollision.ticketRefusal(true,RegularRetrySelection.delivered(p,d,src,"epoch"),true,false)
        },{owner},{IndependentRetryCollision.debit(p,d,false,false)},{
            if(!serviceLive)false else{publications++;owner=src;true}
        })
        assertEquals(IndependentRetryCollision.Admission.PUBLICATION_LOST,admit())
        assertNull(owner);assertEquals(0,publications);assertEquals(3,p.getInt("count_$d",0))
        assertNull(p.getString("pending_$d",null));val commits=p.commits
        serviceLive=true
        assertEquals(IndependentRetryCollision.Admission.STALE,admit())
        assertEquals(commits,p.commits);assertEquals(0,publications);assertNull(owner)
    }
    @Test fun productionBusyBranchHasNoAttemptDebitTaskAdmissionOrDeviceEffect(){
        val folder=listOf("src/main/java/com/anapocket/auto","app/src/main/java/com/anapocket/auto").map{java.io.File(it)}.first{it.isDirectory}
        val service=java.io.File(folder,"AutoAccessibilityService.kt").readText()
        val own=service.substringAfter("internal var activeRunForRetry").substringBefore("var foregroundActivity")
        assertTrue(own.contains("if(value)activeRunForRetry=currentRun.id"));assertTrue(own.contains("if(!value)activeRunForRetry=null"))
        val retry=java.io.File(folder,"RoutineRetry.kt").readText()
        val fire=retry.substringAfter("@Synchronized fun fire(")
        val b=fire.substringAfter("val active=AutoAccessibilityService.activeRunForRetry").substringBefore("// A run is already active;")
        assertTrue(b.contains("IndependentRetryCollision.handle(date,sourceRun,wait"));assertTrue(b.contains("current()&&at>System.currentTimeMillis()&&Scheduler.scheduleRoutineRetry(c,at,date,sourceRun)"))
        for(x in listOf("putInt(","startDailyRoutine(","requestStop(","ownership.","OfficialAdStore.","ReliableLedger."))assertFalse(x,b.contains(x))
        assertTrue(fire.indexOf("if(wait!=null)")<fire.indexOf("today_retry_wins"));assertTrue(fire.contains("if(active!=null)"))
        assertTrue(fire.contains("settings.enabled&&settings.mode.today"));assertTrue(fire.contains("AccountSafetyStore.pending(c)!=null"));
        assertTrue(fire.indexOf("!IndependentRetryCollision.release") in 0 until fire.indexOf("svc.startScheduledRoutineRetry(date"))
        assertTrue(fire.contains("RegularRetrySelection.delivered(p,date,sourceRun,receivedEpoch)"))
        assertTrue(fire.contains("debit={IndependentRetryCollision.debit(p,date,waitingForService,noFill)}"))
        assertTrue(service.contains("@Synchronized internal fun startFixedSweep"))
        assertTrue(service.contains("@Synchronized internal fun startScheduledRoutineRetry"))
        val actual=service.substringAfter("private fun startDailyRoutineLocked").substringBefore("val main=scope.launch")
        assertTrue(actual.contains("IndependentRetryCollision.admit(this,refusal="))
        assertTrue(actual.contains("publish={"))
        assertTrue(actual.contains("if(instance!==this||scope.coroutineContext[kotlinx.coroutines.Job]?.isActive!=true)false"))
        assertTrue(actual.contains("else{publish();true}"))
        assertTrue(fire.contains("admission_debit_committed_service_lost_before_publish no_rearm"))
        assertTrue(actual.contains("fun publish(){currentRun=ActiveRun(run,runDay,exitFence,admitsGeneralNativeResume=!mode.challengesOnly);stopRequested=false;stopReason=\"\";isRunning=true}"))
        assertTrue(fire.contains("Admission.EXPIRED->collisionPort(null).withdraw(\"too_late\")"))
        assertTrue(fire.contains("LegacyRetryServiceLoss.beforeDebit(true,p,date,sourceRun,receivedEpoch,enteredWall)"))
        assertTrue(retry.contains("publish:()->Boolean):Admission=synchronized(latch)"))
        assertTrue(retry.contains("if(waitingForService||noFill)0 else 1"));assertTrue(retry.contains("if(noFill)1 else 0"))
    }
}
