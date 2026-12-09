package com.anapocket.auto

import android.content.SharedPreferences
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

class DayReviewChainTest{
    @get:Rule val tmp=TemporaryFolder()
    private val day="2026-12-09";private val target="2026-12-10"
    private val base=AppSettings(anaMode=AnaMode.BOTH.name,enabled=true,tomorrowHour=12,tomorrowMinute=0)
    private val cfg=RetrySettings(base,"rt","tm","review")
    private fun ms(h:Int,m:Int)=LocalDate.parse(day).atTime(h,m).atZone(ZoneId.of("Asia/Tokyo")).toInstant().toEpochMilli()
    private fun end(at:Long=ms(12,32)+37_000)=DayReviewFacts.End("TM00000000-0000-0000-0000-000000000001",day,target,at,
        "terminal-file","terminal-sha",10,3,listOf("WALK|fixture"))
    private val device=DayReviewFacts.Device(1,10,20,"no-risk")
    private inner class Harness(name:String,val terminal:DayReviewFacts.End=end()){
        val file=File(tmp.root,name);val q=mutableListOf<Triple<Int,String,Long>>();var n=0
        var wall=terminal.at+3_000;var mono=9_000_000L;var budget=true;var armOK=true;var commitOK=true;var probes=0;var ids=0
        val source=DayReviewFacts.origin("regular1006",true,false,ms(12,0),cfg,ms(12,0))!!
        fun db()=FileSharedPreferences(file)
        fun port():DayReviewChain{
            val db=db()
            val prefs=object:SharedPreferences by db{
                override fun edit():SharedPreferences.Editor{
                    val ed=db.edit()
                    return object:SharedPreferences.Editor by ed{
                        override fun putString(k:String?,v:String?):SharedPreferences.Editor{ed.putString(k,v);return this}
                        override fun commit()=commitOK&&ed.commit()
                    }
                }
            }
            return DayReviewChain(prefs,{DayReviewFacts.Time(wall,mono)},{id,stage,at->
                if(armOK){q+=Triple(stage,id,at);true}else false
            },{"private-"+(++ids)},{budget})
        }
        var chain=port()
        fun issue()=chain.issue(source,terminal,"durable",device,emptyList())
        fun to(t:Long){mono+=t-wall;wall=t}
        fun fire(rec:Triple<Int,String,Long>,effect:DayReviewFacts.Check=DayReviewFacts.Check.NO_ORIGINAL_BOUND_RECORD)=
            chain.deliver(rec.second,rec.first){_,_,_->probes++;effect}
    }
    @Test fun primaryReceiptOnlyFromModernAdmittedNominalWhileBothExistingAlarmIdentitiesStaySeparate(){
        var clock=ms(11,59);var alarm:Pair<Long,String>?=null;var nominalCount=0;var ordinaryStarts=0
        val p=FileSharedPreferences(File(tmp.root,"nominal"))
        val slot=TomorrowSlot(p,{clock},{cfg},{t,id->nominalCount++;alarm=t to id},{},{"tm-"+nominalCount})
        val seen=mutableListOf<DayReviewFacts.Origin?>()
        fun dispatch(s:TomorrowGateResult){
            slot.delivery(alarm?.second,{s},{ordinaryStarts++;true},{seen+=it})
        }
        slot.refresh();clock=ms(12,0);dispatch(TomorrowGateResult.Start)
        assertEquals(ms(12,0),seen.single()!!.planned);assertEquals("tm",seen.single()!!.tmEpoch)
        assertEquals(ms(22,30),alarm!!.first)
        clock=ms(22,30);dispatch(TomorrowGateResult.Start);assertNull(seen.last());assertEquals(2,ordinaryStarts)
        val secondDay=alarm!!.first;clock=secondDay;dispatch(TomorrowGateResult.Defer("service_not_connected"));assertEquals(2,seen.size)
        clock=secondDay+900_000;dispatch(TomorrowGateResult.Start);assertNull(seen.last());assertEquals(3,ordinaryStarts)
        assertNull(DayReviewFacts.origin(null,false,false,ms(12,0),cfg,ms(12,0)))
        assertNull(DayReviewFacts.origin("bad",true,true,ms(12,15),cfg,ms(12,15)))
        assertNull(DayReviewFacts.origin("late",true,false,ms(12,0),cfg,ms(22,30)))
        assertEquals(1006,TomorrowSlot.REQUEST);assertEquals(1007,DayReviewFacts.REQUEST)
        assertNotEquals(1005,DayReviewFacts.REQUEST)
    }
    @Test fun sameTerminalGetsExactlyOneLocalReportAfterFifteenMinutesAndNoDuplicateWarmup(){
        val x=Harness("single");assertTrue(x.issue());val first=x.q.single()
        assertEquals(x.terminal.at+15*60_000,first.third);assertEquals(1,first.first)
        assertNull(x.chain.deliver("unknown",1){_,_,_->error("wrong id")});assertNull(x.fire(first));assertEquals(0,x.probes)
        x.chain=x.port();assertFalse(x.issue());assertEquals(1,x.q.size)
        x.to(first.third);val report=JSONObject(x.fire(first)!!)
        assertEquals("NO_ORIGINAL_BOUND_RECORD",report.getString("localCheck"));assertEquals("LOCAL_SAME_RUN",report.getString("source"))
        assertFalse(report.getBoolean("accountVerified"));assertFalse(report.getBoolean("resumeEligible"))
        assertEquals(1,x.probes);x.chain=x.port();assertNull(x.fire(first));assertEquals(1,x.probes)
        assertEquals(1,x.q.size);assertEquals(report.toString(),x.db().getString("summary:"+day,null))
        assertFalse(report.has("anchors"));assertFalse(report.has("key"));assertFalse(report.has("run"))
    }
    @Test fun onlyQualifyingFirstChecksGetThirtyFromActualFirstCheckAndNeverAnotherAfterSecond(){
        for(reason in listOf(DayReviewFacts.Check.TEMP_LOCKED,DayReviewFacts.Check.TEMP_OTHER,DayReviewFacts.Check.NEW_BOUND_LOCAL)){
            val x=Harness("conditional"+reason.name);x.issue();val first=x.q.single();x.to(first.third+20_000)
            assertNull(x.fire(first,reason));val second=x.q.last()
            assertEquals(2,x.q.size);assertEquals(2,second.first);assertNotEquals(first.second,second.second)
            assertEquals(x.wall+30*60_000,second.third);assertNull(x.fire(first,reason));assertEquals(1,x.probes)
            x.chain=x.port();assertNull(x.fire(second));x.to(second.third);val note=JSONObject(x.fire(second,reason)!!)
            assertEquals(2,note.getInt("stage"));assertEquals(2,x.q.size);assertEquals(2,x.probes)
            x.chain=x.port();assertNull(x.fire(second));assertEquals(2,x.probes)
        }
    }
    @Test fun invalidOriginalClockEnvironmentAndTheFixedEveningSlotHaveNoBusinessEffect(){
        val a=Harness("end",end(ms(22,15)));assertFalse(a.issue());assertTrue(a.q.isEmpty())
        val b=Harness("secondAtEvening",end(ms(21,45)));b.issue();val f=b.q.single();b.to(f.third)
        assertTrue(JSONObject(b.fire(f,DayReviewFacts.Check.TEMP_LOCKED)!!).getBoolean("secondNotArmed"));assertEquals(1,b.q.size)
        val c=Harness("late");c.issue();val old=c.q.single();c.to(ms(22,30));assertNull(c.fire(old));assertEquals(0,c.probes)
        val d=Harness("changed");d.issue();val due=d.q.single();d.to(due.third);assertNull(d.fire(due,DayReviewFacts.Check.INVALID))
        assertNull(d.db().getString("summary:"+day,null));assertEquals(1,d.q.size);assertNull(d.fire(due))
        val e=Harness("clock");e.issue();val ef=e.q.single();e.to(ef.third);e.wall+=10000
        assertNull(e.fire(ef));assertEquals(0,e.probes)
        val g=Harness("event");g.issue();val gf=g.q.single();g.chain.invalidateAt(g.mono-1);g.chain.invalidateAt(g.mono)
        g.to(gf.third);assertNull(g.fire(gf));assertEquals(0,g.probes)
    }
    @Test fun ordinaryInexactDeliveryHasStrictPerStageThirtyMinuteAndEveningCutoffs(){
        for(stage in 1..2)for(late in listOf(1_799_999L,1_800_000L,1_800_001L)){
            val h=Harness("late-"+stage+"-"+late);h.issue();var q=h.q.last()
            if(stage==2){h.to(q.third);assertNull(h.fire(q,DayReviewFacts.Check.TEMP_LOCKED));q=h.q.last()}
            val probes=h.probes;h.to(q.third+late);val summary=h.fire(q);assertEquals(late<1_800_000,summary!=null)
            assertEquals(probes+if(late<1_800_000)1 else 0,h.probes);assertEquals(stage,h.q.size)
            if(late>=1_800_000){assertNull(h.db().getString("summary:"+day,null));assertNull(h.fire(q))}
        }
        val next=Harness("daily0003");next.issue();val q=next.q.single();next.to(ms(0,3)+86_400_000L)
        assertNull(next.fire(q));assertEquals(0,next.probes);assertEquals(1,next.q.size);assertNull(next.db().getString("summary:"+day,null))
        val before=Harness("slotBoundary",end(ms(22,14)));before.issue();val original=before.q.single();before.to(ms(22,30))
        assertNull(before.fire(original));assertEquals(0,before.probes);assertEquals(1,before.q.size)
    }
    @Test fun unavailableWritesOrAlarmNeverGrantAnInspectionOrWarmup(){
        val x=Harness("commit");x.commitOK=false;assertFalse(x.issue());assertTrue(x.q.isEmpty())
        val y=Harness("am");y.armOK=false;assertFalse(y.issue());y.chain=y.port()
        assertNull(y.chain.deliver("private-1",1){_,_,_->error("not armed")});assertTrue(y.q.isEmpty())
        val z=Harness("deadline");z.issue();val r=z.q.single();z.to(r.third);z.budget=false
        assertNull(z.fire(r));assertEquals(0,z.probes);assertEquals(1,z.q.size)
    }
    @Test fun locallyConfirmedLateReceiptMustMatchExactlyThePreExistingSubattemptAndNeverMutatesIt(){
        val e=end();val key=e.keys.single();val start=e.at-60_000;val identity=OfficialChallengeIdentity(41,88,2)
        val bind=OfficialChallengeBinding.reserve(identity,target,key,"child",2,start,e.run,2,15,false,start-1)
        val ad=JSONObject().put("runId","child").put("index",2).put("startedAt",start).put("initialJoin",false)
            .put("dispatchPhase","DISPATCHED").put("dispatchArmedAt",start+1).put("dispatchCompletedAt",start+3)
            .put("offeredBefore",15).put("officialBinding",bind).put("confirmed",false)
        val row=JSONObject().put("date",target).put("key",key).put("reserveRun",e.run).put("reserveRunDay",day)
            .put("reserveSource",ReserveDay.SOURCE).put("ads",JSONArray().put(ad)).put("boost",2).put("state","PARTIAL")
        for(phase in listOf("RESERVED","ARMED","REJECTED")){
            val x=JSONObject(row.toString());x.getJSONArray("ads").getJSONObject(0).put("dispatchPhase",phase)
            assertNull(DayReviewFacts.anchor(x,e))
        }
        for(field in listOf("dispatchArmedAt","dispatchCompletedAt")){
            val x=JSONObject(row.toString());x.getJSONArray("ads").getJSONObject(0).remove(field)
            assertNull(DayReviewFacts.anchor(x,e))
        }
        val original=row.toString();val anchor=DayReviewFacts.anchor(row,e)!!
        fun inspect(r:JSONObject?)=DayReviewFacts.localEvidence(e,listOf(anchor),e.at+10_000){assertEquals(key,it);r}
        assertEquals(DayReviewFacts.Check.ORIGINAL_LOCAL_RECORD_UNCHANGED,inspect(row))
        assertEquals(DayReviewFacts.Check.ORIGINAL_RECORD_UNAVAILABLE,inspect(null))
        assertEquals(DayReviewFacts.Check.NO_ORIGINAL_BOUND_RECORD,DayReviewFacts.localEvidence(e,emptyList(),e.at+10_000){error("no original")})
        val other=JSONObject(original);other.getJSONArray("ads").getJSONObject(0).put("runId","new-child")
        assertEquals(DayReviewFacts.Check.ORIGINAL_RECORD_DIFFERENT,inspect(other))
        assertEquals(DayReviewFacts.Check.ORIGINAL_RECORD_CHANGED_UNVERIFIED,inspect(JSONObject(original).put("state","changed")))
        val halted=listOf(inspect(row),inspect(null),inspect(other),inspect(JSONObject(original).put("state","changed")),DayReviewFacts.Check.NO_ORIGINAL_BOUND_RECORD)
        for(outcome in halted){val h=Harness("halt-"+outcome);h.issue();val q=h.q.single();h.to(q.third)
            val note=JSONObject(h.fire(q,outcome)!!);assertEquals(outcome.name,note.getString("localCheck"))
            assertFalse(note.getBoolean("resumeEligible"));assertNull(h.fire(q,outcome));assertEquals(1,h.q.size)}
        assertFalse(DayReviewFacts.genuinelyNewLocal(row,e,anchor,e.at+10_000));assertEquals(original,row.toString())
        ad.put("confirmed",true).put("state",AdState.REWARD_CONFIRMED.name).put("receiptObservedAt",e.at+1500)
            .put("officialReceiptIdentity",JSONObject().put("source",OfficialChallengeBinding.SOURCE).put("missionId",41)
                .put("participationId",88).put("observedAt",e.at+1000))
        val good=row.toString()
        assertEquals(DayReviewFacts.Check.NEW_BOUND_LOCAL,inspect(row))
        val successor=JSONObject(good);val replaced=successor.getJSONArray("ads").getJSONObject(0)
        replaced.put("runId","next-subattempt");replaced.getJSONObject("officialBinding").put("runId","next-subattempt")
        assertEquals(DayReviewFacts.Check.ORIGINAL_RECORD_DIFFERENT,inspect(successor))
        assertTrue(DayReviewFacts.genuinelyNewLocal(row,e,anchor,e.at+10_000));assertEquals(good,row.toString())
        assertNull(DayReviewFacts.anchor(row,e));assertFalse(DayReviewFacts.genuinelyNewLocal(row,e,anchor,e.at+500))
        for(bad in listOf<(JSONObject)->Unit>({it.put("date",day)},{it.put("reserveRun","other")},{it.put("boost",5)},
            {it.getJSONArray("ads").getJSONObject(0).put("index",3)},
            {it.getJSONArray("ads").getJSONObject(0).getJSONObject("officialReceiptIdentity").put("participationId",999)},
            {it.getJSONArray("ads").getJSONObject(0).getJSONObject("officialReceiptIdentity").put("observedAt",e.at)})){
            val copy=JSONObject(good);bad(copy);val before=copy.toString()
            assertFalse(DayReviewFacts.genuinelyNewLocal(copy,e,anchor,e.at+10_000));assertEquals(before,copy.toString())
        }
    }
    @Test fun categoryOffAndOnRotatesOnlyTheLocalScopeAndCannotReviveAnOldTicket():Unit=runBlocking{
        val worker=CoroutineScope(Dispatchers.IO+SupervisorJob())
        try{
            val store=PreferenceDataStoreFactory.create(scope=worker,produceFile={File(tmp.root,"scope.preferences_pb")})
            Prefs.saveInStore(store,base,true);val before=Prefs.retrySettings(store)
            Prefs.setCategoryInStore(store,Cat.WALK,!base.catOn(Cat.WALK));Prefs.setCategoryInStore(store,Cat.WALK,base.catOn(Cat.WALK))
            val again=Prefs.retrySettings(store);assertNotEquals(before.reviewEpoch,again.reviewEpoch)
            assertEquals(before.tomorrowEpoch,again.tomorrowEpoch);assertEquals(before.epoch,again.epoch)
        }finally{worker.coroutineContext[Job]!!.cancelAndJoin()}
    }
    @Test fun realTerminalReleaseHooksAndPrivateReceiverHaveNoBusinessOrExternalDispatchCapability(){
        val root=listOf(File("src/main"),File("app/src/main")).first{it.isDirectory};val pkg=File(root,"java/com/anapocket/auto")
        fun file(n:String)=File(pkg,n+".kt").readText()
        val adapter=file("DayReviewLocal")
        for(forbidden in listOf("startTomorrowReserve","triggerTomorrow","DeviceReady","TaskExit.","startActivity","resumeBeforeDaily",
            "EngineTomorrowPort","foregroundNodes","launchApp","Telegram","ChallengeStore.find","release(","setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP"))
            assertFalse(forbidden,adapter.contains(forbidden))
        assertTrue(adapter.contains("DayReviewFacts.REQUEST,Intent(c,DayReviewReceiver::class.java)"))
        assertTrue(adapter.contains("setAction(DayReviewFacts.ACTION)"))
        assertTrue(adapter.contains("am.set(AlarmManager.RTC,at,pi)"))
        for(f in listOf("AndAllowWhileIdle","setExact","canScheduleExactAlarms","RTC_WAKEUP","setAlarmClock","setWindow("))assertFalse(f,adapter.contains(f))
        assertTrue(adapter.contains("DayReviewFacts.localEvidence(e,anchors,"))
        assertTrue(File(root,"AndroidManifest.xml").readText().contains(".DayReviewReceiver\" android:exported=\"false"))
        val service=file("AutoAccessibilityService").substringAfter("fun startTomorrowReserve(").substringBefore("fun startSafetyReview(")
        assertTrue(service.indexOf("normallyExited=true")>service.indexOf("TaskExit.finish("))
        assertTrue(service.indexOf("DayReviewLocal.issueAfterExit")>service.indexOf("isRunning=false;"))
        assertTrue(file("TomorrowReserveStep").contains("onPartial!=null&&firstSaved&&saved&&summary.ran&&!summary.complete"))
        val exact=file("ReliableLedger").substringAfter("internal fun existingDayReviewRow(").substringBefore("@Synchronized fun challenge(")
        assertTrue(exact.contains("readExisting(c)")&&exact.contains("scope=? AND identity=?"))
        assertFalse(exact.contains("importChallenges"));assertTrue(file("ReliableLedger").contains("SQLiteDatabase.OPEN_READONLY"))
        assertTrue(file("Scheduler").contains("private const val REQ_ROUTINE_RETRY = 1005"));assertEquals(1006,TomorrowSlot.REQUEST)
    }
}
