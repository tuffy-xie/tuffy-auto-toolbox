package com.anapocket.auto

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class UnifiedSweepJournalTest {
    private val day="2026-12-09";private val target="2026-12-10";private val at=java.time.Instant.parse("2026-12-09T03:32:37Z").toEpochMilli()
    private val uuid="00000000-0000-0000-0000-000000000001";private val rt="RT"+uuid;private val tm="TM"+uuid;private val ch="CH"+uuid;private val ad="AD"+uuid
    private fun h()=UnifiedSweepFacts.Hint(day,rt,at-30000,at,true,"PARTIALLY_COMPLETED","PARTIALLY_COMPLETED")
    private fun source(h:UnifiedSweepFacts.Hint=h())=JSONObject().put("date",day).put("runId",h.run).put("startedAt",h.started)
        .put("updatedAt",h.at).put("finishedAt",h.at).put("state",h.status).put("stage",h.stage).put("stageState",h.status)
        .put("steps",JSONObject().put("ADS",JSONObject().put("state","BLOCKED")).put("STARTUP",JSONObject().put("state","REWARD_CONFIRMED"))
            .put("CHALLENGES",JSONObject().put("state","PARTIALLY_COMPLETED")).put("REWARDS",JSONObject().put("state","DONE")))
    private fun record(h:UnifiedSweepFacts.Hint=h())=UnifiedSweepFacts.routine(h,source(h),UnifiedSweepFacts.Links(),null,emptyMap(),"NORMAL_RETURN")
        .put("sourceHash",UnifiedSweepFacts.hash(source(h).toString()))
    @Test fun eachRTStageIsAReportNotASingleCompletionNorAdReceipt(){
        val h=h();val r=source(h);val x=UnifiedSweepFacts.terminalRow(JSONArray().put(r),h)
        assertNotNull(x);assertNull(UnifiedSweepFacts.terminalRow(JSONArray().put(r).put(r),h))
        val sources=UnifiedSweepFacts.Links(setOf(ad),mapOf(ch to mapOf(Cat.WALK to 10)))
        val total=JSONObject().put("date",day).put("runId",ad).put("checkedAt",at-4).put("watched",0).put("source","official")
        val scan=JSONObject().put("date",day).put("runId",ch).put("committedRun",ch).put("maxKm",10).put("eligible",0)
            .put("cat","WALK").put("state","PARTIALLY_COMPLETED").put("scanBasis","JOINABLE").put("at",at-1)
        fun project()=UnifiedSweepFacts.routine(h,r,sources,total,mapOf(Cat.WALK to scan),"NORMAL_RETURN")
        val p=project();assertEquals(0,p.getInt("displayedTotal"));assertEquals("NOT_ESTABLISHED_HERE",p.getString("loginReceipt"))
        assertEquals(1,p.getJSONArray("attributedScans").length());assertEquals("NOT_ESTABLISHED_HERE",p.getString("perCardReceipt"))
        assertEquals("BLOCKED",p.getJSONObject("reportedStages").getString("ADS"));assertFalse(p.getJSONObject("reportedStages").has("REWARDS"))
        assertEquals("PARTIALLY_COMPLETED",p.getJSONObject("reportedStages").getString("CHALLENGES"))
        for(n in listOf(1,25)){total.put("watched",n);assertEquals(n,project().getInt("displayedTotal"));assertEquals("NOT_ESTABLISHED_HERE",project().getString("specificAdReceipt"))}
        for(n in listOf<Any>(25.9,25.0,"25",26,-1,Long.MAX_VALUE,JSONObject.NULL)){
            total.put("watched",n);assertFalse("malformed quota "+n,project().has("displayedTotal"))
        }
        total.put("watched",0L);assertEquals(0,project().getInt("displayedTotal"))
        total.put("runId",rt);assertFalse(project().has("displayedTotal"));total.put("runId",ad).put("checkedAt",at+1);assertFalse(project().has("displayedTotal"))
        assertEquals("REWARD_CONFIRMED",p.getJSONObject("reportedStages").getString("STARTUP"))
        assertEquals("NOT_ESTABLISHED_HERE",p.getString("loginReceipt"))
        scan.put("committedRun","other");assertEquals(0,project().getJSONArray("attributedScans").length());scan.put("committedRun",ch).put("maxKm",11)
        assertEquals(0,project().getJSONArray("attributedScans").length())
    }
    @Test fun realRoutineMergeAndFinalReceiptDoNotTurnInferredStepsOrCancellationIntoSuccess(){
        for(state in listOf("DONE","STOPPED","BLOCKED","PARTIALLY_COMPLETED")){
            val start=RoutineStore.merged(null,day,rt,"ADS","BLOCKED","fixture",at-100,false)
            val end=RoutineStore.merged(start,day,rt,state,state,"fixture",at,true).put("finishedAt",at)
            val h=UnifiedSweepFacts.hint(end,true);val row=UnifiedSweepFacts.terminalRow(JSONArray().put(end),h)
            assertNotNull(row);val x=UnifiedSweepFacts.routine(h,row!!,UnifiedSweepFacts.Links(),null,emptyMap(),"NORMAL_RETURN")
            assertEquals(state,x.getString("reported"));assertEquals("BLOCKED",x.getJSONObject("reportedStages").getString("ADS"))
            assertEquals("UNKNOWN",x.getJSONObject("reportedStages").getString("STARTUP"));assertFalse(x.has("displayedTotal"))
            assertFalse(x.has("leaseReleased"));assertFalse(x.has("deviceReady"));assertFalse(x.has("ready"))
        }
    }
    @Test fun recoveryOnlyWithExactFinishedHistoryNeverReconciledRunningOrAReplacement(){
        val a=h();val good=source()
        for(change in listOf<(JSONObject)->Unit>({it.remove("finishedAt")},{it.put("runId","RT_recent")},{it.put("date",target)},
            {it.put("stage","BLOCKED")},{it.put("startedAt",a.started+1)},{it.put("updatedAt",at-1)})){
            val v=JSONObject(good.toString());change(v);assertNull(UnifiedSweepFacts.terminalRow(JSONArray().put(v),a))
        }
        val displaced=JSONArray();repeat(20){displaced.put(JSONObject(good.toString()).put("runId","RT"+it))}
        assertNull(UnifiedSweepFacts.terminalRow(displaced,a));assertNull(UnifiedSweepFacts.terminalRow(JSONArray(),a))
        val interrupted=UnifiedSweepFacts.progress(a.copy(terminal=false,stage="ADS",status="BLOCKED"))!!
        assertEquals("STAGE_REPORTED",interrupted.getString("phase"))
        for(st in listOf("RUNNING","DEFERRED","DONE"))assertNull(UnifiedSweepFacts.progress(a.copy(terminal=false,stage="LIMITED",status=st)))
    }
    // Redacted shape and order from b65894f86758... / actual 12:00 slot. No real card titles, IDs, screen or ZIP.
    // A receipt file has a terminal stamp, but not the separate service START, per-card 5/5 proof, lock or lease release.
    private fun tmText()=JSONObject().put("day",day).put("target",target).put("run",tm).put("ran",true).put("complete",false)
        .put("logFirstCommit",true).put("logSaved",true).put("pages",JSONArray().also{a->
            for((c,state) in listOf("MOV_ANY" to "PARTIAL","WALK" to "PARTIAL","BIKE" to "UNLOCK_STUCK"))
                a.put(JSONObject().put("cat",c).put("result",state).put("videos",1))})
        .put("outcomes",JSONArray().also{a->
            val mov=listOf("RESERVED","RESERVED","RESERVED","RESERVED","RESERVED","JOIN_UNCLEAR")
            val walk=listOf("RESERVED","RESERVED","JOIN_UNCLEAR","RESERVED","RESERVED","RESERVED")
            for((page,results) in listOf("MOV_ANY" to mov,"WALK" to walk))for(result in results)
                a.put(JSONObject().put("page",page).put("result",result).put("title","PRIVATE"))
        }).toString()
    private fun tmDay()=JSONObject().put("run",tm).put("target",target).put("complete",false).put("reserved",10).put("videos",3).put("at",at-30)
    @Test fun tomorrowRetainsItsOwnDayCountsAndUnenteredCategoryWithoutInferringSameAdOrDeviceRelease(){
        val txt=tmText();val stamp=tmDay();fun project(s:String?,active:JSONObject?=stamp)=UnifiedSweepFacts.tm(day,target,tm,at,txt,active,s)
        val r=project(txt)!!;assertEquals("TOMORROW",r.getString("family"));assertEquals(target,r.getString("target"))
        assertEquals(10,r.getJSONObject("counts").getInt("newReserved"));assertEquals(2,r.getJSONObject("counts").getInt("joinUnclear"))
        val cats=r.getJSONObject("reportedCategories");assertEquals(3,cats.length())
        assertEquals("PARTIAL",cats.getString("MOV_ANY"));assertEquals("PARTIAL",cats.getString("WALK"))
        assertEquals(12,r.getJSONObject("counts").getInt("reportedOutcomeCount"));assertEquals(0,r.getJSONObject("counts").getInt("otherReportedOutcomes"))
        assertFalse(r.has("confirmedBoost"));assertFalse(r.has("perCardReceipt"))
        assertEquals("UNLOCK_STUCK",r.getJSONObject("reportedCategories").getString("BIKE"));assertFalse(r.getJSONObject("reportedCategories").has("CAR"))
        assertFalse(r.toString().contains("PRIVATE"));assertFalse(r.has("leaseReleased"));assertFalse(r.has("screenLocked"));assertFalse(r.has("sourceStart"));assertEquals(at,r.getLong("sourceAt"))
        assertNull(project(null));assertNull(project(txt+" "));assertNull(project(txt,null));assertNull(project(txt,tmDay().put("run","TMwrong")))
        assertNull(project(txt,tmDay().put("reserved",11)));assertNull(UnifiedSweepFacts.tm(day,day,tm,at,txt,stamp,txt))
        val failed=JSONObject(txt).put("logFirstCommit",false).toString();assertNull(UnifiedSweepFacts.tm(day,target,tm,at,failed,stamp,failed))
    }
    @Test fun bookingOnlyNowAndPreviouslyReportedNeverBecomeBoostOrAnExtraReservation(){
        val attempts=JSONArray().put(JSONObject().put("result","OBSERVED_RESERVED"))
            .put(JSONObject().put("result","ALREADY_RESERVED")).put(JSONObject().put("result","PARTIAL"))
        val raw=JSONObject(tmText()).put("outcomes",attempts).toString()
        val r=UnifiedSweepFacts.tm(day,target,tm,at,raw,tmDay().put("reserved",0),raw)!!
        val counts=r.getJSONObject("counts")
        assertEquals(2,counts.getInt("bookingObservedBoostUnverified"))
        assertEquals(0,counts.getInt("newReserved"));assertFalse(r.has("confirmedBoost"))
        assertEquals("PARTIAL_REPORTED",r.getString("reported"))
    }
    @Test fun actualExtraTomorrowStatusesCannotDisappearIntoAZeroOrImplicitSuccess(){
        val extra=listOf("OPEN_FAILED","DEFERRED","MISMATCH","PERIOD_UNREAD","OTHER_FUTURE_RESULT")
        val dayRow=tmDay().put("reserved",0)
        val f=JSONObject(tmText()).put("outcomes",JSONArray().also{a->extra.forEach{a.put(JSONObject().put("result",it))}})
        fun read():JSONObject?{val s=f.toString();return UnifiedSweepFacts.tm(day,target,tm,at,s,dayRow,s)}
        val o=read()!!;val counts=o.getJSONObject("counts")
        assertEquals(extra.size,counts.getInt("reportedOutcomeCount"));assertEquals(extra.size,counts.getInt("otherReportedOutcomes"))
        assertEquals(0,counts.getInt("newReserved"));assertEquals("PARTIAL_REPORTED",o.getString("reported"))
        for(bad in listOf<Any>("x",JSONObject(),JSONObject().put("result",""),JSONObject().put("result",42))){
            f.put("outcomes",JSONArray().put(bad));assertNull(read())
        }
    }
    @Test fun restartDuplicatesOutOfOrderAndABadDiskNeverDriveDispatchOrReopenAFinal(){
        var disk:String?=null;var saves=0;var fail=false
        fun writer()=UnifiedSweepLedger({disk},{s->if(fail)false else {disk=s;saves++;true}})
        val p=UnifiedSweepFacts.progress(h().copy(at=at-10,terminal=false,stage="ADS",status="BLOCKED"))!!.put("sourceHash","stage")
        val t=record();fail=true;assertEquals("UNAVAILABLE",writer().record(t));assertNull(disk)
        fail=false;assertEquals("SAVED",writer().record(p));assertEquals("SAVED",writer().record(t));assertEquals(2,saves)
        assertEquals("UNCHANGED",writer().record(t));assertEquals("UNCHANGED",writer().record(p));assertEquals(2,saves)
        assertEquals("SAVED",writer().record(JSONObject(t.toString()).put("sourceHash","conflicting-context")));assertEquals("UNCHANGED",writer().record(t))
        val different=record(h().copy(run="RT00000000-0000-0000-0000-000000000002",at=at+1))
        assertEquals("SAVED",writer().record(different));assertTrue(disk!!.contains("SOURCE_CONFLICT"))
        val before=disk;val broken=UnifiedSweepLedger({ "broken" },{error("no overwrite")})
        assertTrue(runCatching{broken.record(t)}.isFailure);assertEquals(before,disk)
    }
    @Test fun boundedRetentionAndFamilyIsolationOnTheSameDevice(){
        var db:String?=null;val s=UnifiedSweepLedger({db},{db=it;true})
        for(i in 1..80)s.record(record(h().copy(run="RT"+java.util.UUID.randomUUID().toString(),at=at+i)))
        var rows=JSONArray(requireNotNull(db));assertTrue(rows.length()<=64&&db!!.toByteArray().size<=65536)
        val t=UnifiedSweepFacts.tm(day,target,tm,at+100,tmText(),tmDay(),tmText())!!.put("sourceHash","tm")
        s.record(t);rows=JSONArray(requireNotNull(db));assertTrue((0 until rows.length()).any{rows.getJSONObject(it).optString("family")=="TOMORROW"})
        assertTrue((0 until rows.length()).any{rows.getJSONObject(it).optString("family")=="TODAY"})
        val next=JSONObject(t.toString()).put("day","2026-12-13").put("target","2026-12-14").put("sourceAt",at+4*86400000L)
        s.record(next);assertEquals(1,JSONArray(requireNotNull(db)).length());assertEquals("UNCHANGED",s.record(t));assertEquals(1,JSONArray(requireNotNull(db)).length())
    }
    @Test fun saturatedWorkerCannotBlockTheOwnerOrRunRejectedWorkOnTheCaller(){
        val q=UnifiedSweepDispatch()
        val entered=java.util.concurrent.CountDownLatch(1)
        val unblock=java.util.concurrent.CountDownLatch(1)
        val touched=java.util.concurrent.atomic.AtomicInteger()
        try{
            assertTrue(q.offer{entered.countDown();unblock.await()})
            assertTrue(entered.await(3,java.util.concurrent.TimeUnit.SECONDS))
            repeat(16){assertTrue(q.offer{touched.incrementAndGet()})}
            assertFalse(q.offer{touched.incrementAndGet()});assertEquals(0,touched.get())
        }finally{q.stopForTest();unblock.countDown()}
    }
    @Test fun productionHooksPostAfterRealCommitsAndHaveNoCallToOldAlarmsOrDevice(){
        val root=listOf(File("src/main/java/com/anapocket/auto"),File("app/src/main/java/com/anapocket/auto")).first{it.exists()}
        fun code(n:String)=File(root,n+".kt").readText()
        val side=code("UnifiedSweepJournal");for(forbidden in listOf("AlarmManager","PendingIntent","requestStop(","DeviceReady","TaskExit.",
            "Ui(","RoutineRetry.","AutoAccessibilityService.","startForeground","Activity(","Notifier.","collect(","ChallengeStore.find(","OfficialAdStore.observe("))
            assertFalse(forbidden,side.contains(forbidden))
        assertTrue(side.contains("ArrayBlockingQueue<Runnable>(16)")&&side.contains("AbortPolicy()")&&!side.contains("CallerRunsPolicy"))
        val rt=code("DailyRoutine");assertEquals(3,"UnifiedSweepJournal.terminal(".toRegex(RegexOption.LITERAL).findAll(rt).count())
        fun normalPostOutside(src:String):Boolean{
            val marker=src.indexOf("val committed=synchronized(ReliableLedger)")
            val open=if(marker<0)-1 else src.indexOf('{',marker);if(open<0)return false
            var depth=0;var close=-1
            for(i in open until src.length){when(src[i]){'{'->depth++;'}'->{depth--;if(depth==0){close=i;break}}}}
            if(close<0)return false
            val commit=src.indexOf("RoutineStore.finish(svc,date,run,saved",open)
            val hook=src.indexOf("UnifiedSweepJournal.terminal(svc,committed",open)
            val after=src.indexOf("Evidence.write(",open)
            return commit in open+1 until close && hook>close && after>hook
        }
        assertTrue("normal terminal must follow the released business lock",normalPostOutside(rt))
        val injected=rt.replace("RoutineStore.finish(svc,date,run,saved", "UnifiedSweepJournal.terminal(svc,committed);RoutineStore.finish(svc,date,run,saved")
        assertFalse("control mutation: detecting a callback moved into the source lock",normalPostOutside(injected))
        val tm=code("TomorrowReserveStep")
        assertTrue(tm.indexOf("Evidence.write(svc,terminalName,terminalText)")<tm.indexOf("UnifiedSweepJournal.tomorrow("))
        assertTrue(tm.contains("if(firstSaved&&saved&&summary.ran)UnifiedSweepJournal.tomorrow"))
        // Even a corrupt business database cannot invoke a framework corruption handler from this optional path.
        for(forbidden in listOf("ReliableLedger","LoginBonusStore","SQLiteDatabase","getDatabasePath","login_history_","startup_"))
            assertFalse(forbidden,side.contains(forbidden))
        assertFalse(code("UnifiedSweepFacts").contains("MATCHING_CONFIRMED_RECORD"))
    }
}
