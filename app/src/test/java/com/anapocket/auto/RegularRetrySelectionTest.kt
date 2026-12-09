package com.anapocket.auto

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RegularRetrySelectionTest {
    @get:Rule val tmp=TemporaryFolder()
    private val day="2026-12-09";private val source="RT-old"
    private val both=AppSettings(anaMode=AnaMode.BOTH.name)
    private val tomorrow=both.copy(anaMode=AnaMode.TOMORROW.name)
    private fun seed(p:FileSharedPreferences,src:String=source,epoch:String?=null){
        val e=p.edit().putString("pending_"+day,src).putInt("count_"+day,3).putInt("nofill_count_"+day,1)
        if(epoch!=null)e.putString("selection_epoch_"+day,epoch) else e.remove("selection_epoch_"+day)
        assertTrue(e.commit())
    }
    private fun make(scope:CoroutineScope,file:File)=PreferenceDataStoreFactory.create(scope=scope,produceFile={file})
    private suspend fun useStore(work:suspend (DataStore<Preferences>,RetrySelectionFence)->Unit){
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        try{work(make(scope,File(tmp.root,"settings.preferences_pb")),RetrySelectionFence())}finally{scope.coroutineContext[Job]!!.cancelAndJoin()}
    }
    private suspend fun holdDuringWrite(base:DataStore<Preferences>,entered:CompletableDeferred<Unit>,release:CompletableDeferred<Unit>,after:Boolean=false,fail:Boolean=false):DataStore<Preferences> =
        object:DataStore<Preferences> by base{
            override suspend fun updateData(transform:suspend (Preferences)->Preferences):Preferences{
                if(after){val saved=base.updateData(transform);entered.complete(Unit);release.await();return saved}
                entered.complete(Unit);release.await()
                if(fail)throw java.io.IOException("injected write failure")
                return base.updateData(transform)
            }
        }
    @Test fun realSaveAndActualFenceKeepOneExactDeliveryOnFailureOrInvalidateItOnSuccess():Unit=runBlocking{
        useStore{ds,fence->
            for(succeeds in listOf(false,true)){
                val read=Prefs.retrySettings(ds)
                val p=FileSharedPreferences(File(tmp.root,"pending"));seed(p,epoch=read.epoch)
                val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
                val staging=holdDuringWrite(ds,entered,release,fail=!succeeds)
                val save=async(Dispatchers.Default){runCatching{Prefs.saveInStore(staging,tomorrow,true,fence)}}
                withTimeout(5000){entered.await()}
                val alarms=linkedSetOf<Long>();var effects=0
                repeat(2){fence.delivery({
                    val r=RegularRetrySelection.defer(p,day,source,{100_000L},{day},{1_000_000L}){alarms.add(it);true}
                    assertEquals("deferred",r)
                },{effects++})}
                assertEquals(setOf(300_000L),alarms);assertEquals(0,effects)
                release.complete(Unit);assertEquals(succeeds,save.await().isSuccess)
                val effective=Prefs.retrySettings(ds)
                fence.delivery({fail("save is over")},{
                    if(RegularRetrySelection.permits(p,day,source,effective))effects++
                    else RegularRetrySelection.clearExact(p,day,source)
                })
                assertEquals(if(succeeds)0 else 1,effects);assertEquals(3,p.getInt("count_"+day,0))
                assertEquals(1,p.getInt("nofill_count_"+day,0))
            }
        }
    }
    @Test fun bothCommitSidesOfCancelledSaveReadAuthoritativeFileAndRejectUntaggedAfterReenable():Unit=runBlocking{
        val file=File(tmp.root,"real.preferences_pb");val p=FileSharedPreferences(File(tmp.root,"legacy"));seed(p)
        val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO);val fence=RetrySelectionFence()
        try{
            val ds=make(scope,file)
            for(after in listOf(false,true)){
                val entered=CompletableDeferred<Unit>();val release=CompletableDeferred<Unit>()
                val store=holdDuringWrite(ds,entered,release,after=after)
                val job=launch(Dispatchers.Default){Prefs.saveInStore(store,tomorrow,true,fence)}
                withTimeout(5000){entered.await()};job.cancelAndJoin()
                assertEquals(!after,RegularRetrySelection.permits(p,day,source,Prefs.retrySettings(ds)))
            }
        }finally{scope.coroutineContext[Job]!!.cancelAndJoin()}
        val newScope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
        try{
            val reopened=make(newScope,file);val later=RetrySelectionFence()
            assertFalse(Prefs.retrySettings(reopened).selected)
            Prefs.saveInStore(reopened,both,false,later);val now=Prefs.retrySettings(reopened)
            assertTrue(now.selected);assertFalse(RegularRetrySelection.permits(p,day,source,now))
            seed(p,source,now.epoch)
            assertFalse(RegularRetrySelection.delivered(p,day,source,null))
            assertFalse(RegularRetrySelection.delivered(p,day,source,"obsolete-generation"))
            assertTrue(RegularRetrySelection.delivered(p,day,source,now.epoch))
            seed(p,"RT-new",now.epoch);assertFalse(RegularRetrySelection.clearExact(p,day,source))
            assertTrue(RegularRetrySelection.permits(p,day,"RT-new",now))
        }finally{newScope.coroutineContext[Job]!!.cancelAndJoin()}
    }
    @Test fun inFlightAdmissionPublishesBeforeSettingsCommitAndExistingActiveTaskIsUntouched():Unit=runBlocking{
        useStore{ds,fence->
            val admitted=CompletableDeferred<Unit>();val finish=java.util.concurrent.CountDownLatch(1)
            val order=java.util.concurrent.CopyOnWriteArrayList<String>();val owns=java.util.concurrent.atomic.AtomicBoolean()
            val receive=launch(Dispatchers.IO){fence.delivery({fail("unexpected deferral")},{
                admitted.complete(Unit);check(finish.await(5,java.util.concurrent.TimeUnit.SECONDS))
                owns.set(true);order.add("admitted") // the normal service publishes the runner before its synchronous entry returns
            })}
            withTimeout(5000){admitted.await()}
            val writer=async(start=CoroutineStart.UNDISPATCHED){Prefs.saveInStore(ds,tomorrow,true,fence);order.add("saved")}
            assertFalse(writer.isCompleted);var deferred=false
            fence.delivery({deferred=true},{fail("newly admitted while changing")});assertTrue(deferred)
            finish.countDown();receive.join();writer.await()
            assertEquals(listOf("admitted","saved"),order);assertTrue(owns.get())
            assertFalse(Prefs.retrySettings(ds).selected)
        }
    }
    @Test fun staleSourceDayCutoffClockAndDuplicateNeverScheduleAnotherTicketsAlarm(){
        val p=FileSharedPreferences(File(tmp.root,"retry"));seed(p);var alarm=0L;var calls=0
        fun defer(id:String=source,t:Long=1_000L,d:String=day,end:Long=500_000L)=
            RegularRetrySelection.defer(p,day,id,{t},{d},{end}){alarm=it;calls++;true}
        assertEquals("stale",defer("RT-wrong"));assertEquals("stale",defer(d="2026-12-10"));assertEquals(0,calls)
        assertEquals("deferred",defer());assertEquals(300_000L,alarm)
        assertEquals("deferred",defer(t=2_000L));assertEquals(300_000L,alarm)
        assertEquals("cutoff",defer(t=999L));assertEquals(2,calls)
        seed(p);assertEquals("cutoff",defer(t=500_000L));assertEquals(2,calls)
    }
    @Test fun realDueOfFollowingTomorrowOrCheckinDoesNotPermitEarlyDuplicateOrAlterUntrackedPriority(){
        for(minutes in listOf(3,10)){
            val p=FileSharedPreferences(File(tmp.root,"chain"+minutes));seed(p)
            assertEquals(0L,RegularRetrySelection.due(p,day,source))
            val end=2_000_000L;var at=100_000L
            fun neutral()=RegularRetrySelection.defer(p,day,source,{at},{day},{end}){true}
            assertEquals("deferred",neutral())
            at=300_000L
            val due=RegularRetrySelection.handbackAt(p,day,source,at,end,minutes)!!
            assertEquals(at+minutes*60_000L,due)
            assertTrue(RegularRetrySelection.recordHandback(p,day,source,due,at))
            at+=1_000L;assertTrue(RegularRetrySelection.due(p,day,source)>at)
            assertEquals("deferred",neutral());assertEquals(due,RegularRetrySelection.due(p,day,source))
            assertFalse(p.contains("ind_source_"+day))
            assertNull(RegularRetrySelection.handbackAt(p,day,source,end,end,minutes))
            val fresh=FileSharedPreferences(File(tmp.root,"normal"+minutes));seed(fresh)
            val normal=RegularRetrySelection.handbackAt(fresh,day,source,at,end,minutes)!!
            assertTrue(RegularRetrySelection.recordHandback(fresh,day,source,normal,at))
            assertEquals(0L,RegularRetrySelection.due(fresh,day,source))
        }
    }
    @Test fun trackedTomorrowNeverStoppedForHandbackThatCannotRunBy2300(){
        val end=23*60*60_000L
        val p=FileSharedPreferences(File(tmp.root,"evening"));seed(p)
        fun stops(now:Long):Int{
            p.edit().putLong("selection_due_"+day,now-1).putLong("selection_armed_"+day,now-300_000L).commit()
            val at=RegularRetrySelection.handbackAt(p,day,source,now,end,3)?:return 0
            return if(RegularRetrySelection.mayStopTrackedTomorrow(now,at,end))1 else 0
        }
        assertEquals(1,stops(end-180_001L))
        for(now in listOf(end-180_000L,end-90_000L,end-60_000L,end-1L,end))assertEquals(0,stops(now))
        assertFalse(RegularRetrySelection.mayStopTrackedTomorrow(end,end-1,end))
        val ordinary=FileSharedPreferences(File(tmp.root,"normalDeadline"));seed(ordinary)
        assertEquals(end+90_000L,RegularRetrySelection.handbackAt(ordinary,day,source,end-90_000L,end,3))
        assertEquals(3,p.getInt("count_"+day,0))
    }
    @Test fun productionReadDistinguishesTimedOutDataStoreFromOrdinaryStorageFailure():Unit=runBlocking{
        useStore{ds,_->
            val slow=object:DataStore<Preferences> by ds{
                override val data=kotlinx.coroutines.flow.flow<Preferences>{awaitCancellation()}
            }
            assertNull(Prefs.timedSelection(slow,40))
            val broken=object:DataStore<Preferences> by ds{
                override val data=kotlinx.coroutines.flow.flow<Preferences>{throw java.io.IOException("injected")}
            }
            val error=runCatching{Prefs.timedSelection(broken,5000)}.exceptionOrNull()
            assertTrue(error is java.io.IOException)
            assertTrue(Prefs.timedSelection(ds,5000)!!.selected)
        }
    }
    @Test fun timeoutBoundToIssuedGenerationOnlyOneSlotSurvivesDuplicatesAndRestart(){
        val f=File(tmp.root,"timeout");var p=FileSharedPreferences(f);var now=100_000L
        val epoch="fresh-scope";var arms=0
        fun timeout(e:String?)=RegularRetrySelection.onReadTimeout(p,day,source,e,now,{day},900_000L){
            RegularRetrySelection.defer(p,day,source,{now},{day},{900_000L}){arms++;true}
        }
        seed(p);assertEquals("legacy_timeout_unbound_review",timeout(null));assertEquals(0,arms)
        seed(p,epoch=epoch);assertEquals("stale",timeout(null));assertEquals("deferred",timeout(epoch))
        assertEquals(1,arms);p=FileSharedPreferences(f);now+=1000
        assertEquals("future_slot_already_armed",timeout(epoch));assertEquals(1,arms)
        now=300_000L;assertEquals("second_timeout_review_no_alarm",timeout(epoch))
        assertEquals(source,p.getString("selection_review_"+day,null));assertEquals(1,arms);assertEquals(3,p.getInt("count_"+day,0))
        // A subsequently readable disabled selection still cannot start the original.
        assertFalse(RegularRetrySelection.permits(p,day,source,RetrySettings(tomorrow,"rotated")))
    }
    @Test fun oldActivityCannotCancelTheNewerSettingsAlarmDuringCancellationOrRecreation():Unit=runBlocking{
        useStore{ds,fence->
            Prefs.saveInStore(ds,both,true,fence)
            val lane=ScheduleSelectionWrites();val applying=CompletableDeferred<Unit>()
            val unlock=java.util.concurrent.CountDownLatch(1);val events=java.util.concurrent.CopyOnWriteArrayList<String>()
            val a=launch(Dispatchers.IO){
                lane.save(both,{Prefs.loadFromStore(ds)},{Prefs.saveInStore(ds,tomorrow,true,fence)},
                    {_,current->applying.complete(Unit);check(unlock.await(5,java.util.concurrent.TimeUnit.SECONDS));events.add(current.mode.name)})
            }
            withTimeout(5000){applying.await()};a.cancel()
            val b=async(start=CoroutineStart.UNDISPATCHED){
                lane.save(tomorrow,{Prefs.loadFromStore(ds)},{Prefs.saveInStore(ds,both,false,fence)},
                    {_,current->events.add(current.mode.name)})
            }
            assertFalse(b.isCompleted);assertEquals(AnaMode.TOMORROW,Prefs.loadFromStore(ds).mode)
            unlock.countDown();a.join();assertEquals(AnaMode.BOTH,b.await().mode)
            assertEquals(listOf("TOMORROW","BOTH"),events)
            lane.save(tomorrow,{Prefs.loadFromStore(ds)},{fail("stale Activity must not write")},
                {_,_->fail("stale Activity must not cancel the current alarm")})
            assertEquals(listOf("TOMORROW","BOTH"),events)
        }
    }
    @Test fun actualReceiverDataStoreAndNoonWireTheProductionGatesBeforeEffects(){
        val dir=listOf("src/main/java/com/anapocket/auto","app/src/main/java/com/anapocket/auto").map{File(it)}.first{it.isDirectory}
        fun src(name:String)=File(dir,name+".kt").readText()
        val fire=src("RoutineRetry").substringAfter("@Synchronized fun fire(")
        assertTrue(src("AlarmReceiver").contains("RoutineRetry.fire(context,"))
        assertTrue(fire.indexOf("RegularRetrySelection.fence.delivery") in 0 until fire.indexOf("fireSelected(c,p"))
        assertTrue(fire.indexOf("val permitted=storeRead{RegularRetrySelection.permits") in 0 until fire.indexOf("fireSelected(c,p"))
        assertTrue(src("MainActivity").contains("ScheduleSelectionWrites.app.save(old,{Prefs.load(app)}"))
        assertTrue(src("MainActivity").contains("Prefs.save(app,next,allowed,ScheduleSelectionWrites.key(old))"))
        assertTrue(src("Scheduler").contains("RoutineRetry.pendingToday(ctx,selection)"))
        assertEquals(TomorrowGateResult.Start,TomorrowGate.decide(AnaMode.TOMORROW,true,720,720,true,false,false,true,false,false))
        assertEquals(TomorrowGateResult.Defer("today_retry_pending"),TomorrowGate.decide(AnaMode.BOTH,true,720,720,true,false,false,true,true,false))
    }
}
