package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject

class ManualTomorrowTest{
    @get:Rule val tmp=TemporaryFolder()
    val day="2026-12-09";val target="2026-12-10";val run="TM827250f8-218f-4ae6-b1e7-9f778f330047"
    val now=LocalDate.parse(day).atTime(17,10).atZone(ZoneId.of("Asia/Tokyo")).toInstant().toEpochMilli()
    val ts=now-16_000L
    val d=JSONObject().put("run",run).put("target",target).put("at",ts-100).put("complete",false).put("reserved",0).put("videos",1).put("line","partial")
    val t=JSONObject().put("day",day).put("run",run).put("target",target).put("ran",true).put("complete",false).put("logSaved",true).put("logFirstCommit",true)
        .put("pages",JSONArray().put(JSONObject().put("cat","BIKE").put("result","UNLOCK_STUCK"))).put("outcomes",JSONArray())
    val e=JSONObject().put("runId",run).put("date",day).put("finished",false).put("lockAllowed",true).put("lockConfirmed",true)
        .put("scenePreserved",true).put("returnedHome",false).put("decision","run_not_finished").put("startedAt",ts+1000L).put("finishedAt",ts+5000L)
    val history=JSONArray().put(JSONObject().put("runId",run).put("summary","partial").put("ts",ts+100))
    private fun source(ds:JSONObject=d,term:JSONObject=t,exit:JSONObject=e,h:JSONArray=history,whenAt:Long=ts)=ManualTomorrowPolicy.source(day,ds,term,term.toString(),exit,h,whenAt,now)
    @Test fun terminalIsNotExitNorAccountNorACompletedDay(){
        assertNotNull(source());assertNull(source(h=JSONArray()));assertNull(source(exit=JSONObject(e.toString()).put("lockAllowed",false)))
        assertNull(source(term=JSONObject(t.toString()).put("target",day)));assertNull(source(term=JSONObject(t.toString()).put("complete",true)))
        assertNull(source(ds=JSONObject(d.toString()).put("run","TM_wrong")));assertNull(source(whenAt=now+1))
        assertNull(source(term=JSONObject(t.toString()).put("pages",JSONArray().put(JSONObject().put("cat","WALK").put("result","STOPPED")))))
    }
    @Test fun confirmationCannotBeRestoredAcrossInstanceConfigOrDeadline(){
        val o=Any();val s=ManualTomorrowPolicy.Snapshot(source()!!,"cfg",now+10_000,"risk","scope");val v=ManualTomorrowPolicy.Visit(s,o,100,7)
        assertTrue(ManualTomorrowPolicy.confirm(v,s,o,119_999,true,7));assertFalse(ManualTomorrowPolicy.confirm(v,s,o,120_100,true,7));assertFalse(ManualTomorrowPolicy.confirm(v,s,o,99_000,true,8))
        assertFalse(ManualTomorrowPolicy.confirm(v,s,Any(),105,true,7));assertFalse(ManualTomorrowPolicy.confirm(v,s.copy(safe="changed"),o,105,true,7))
        assertFalse(ManualTomorrowPolicy.confirm(v,s,o,105,false,7));assertFalse(ManualTomorrowPolicy.confirm(null,s,o,106,true,7))
        assertFalse(ManualTomorrowPolicy.confirm(v,s.copy(src=s.src.copy(digest="different")),o,104,true,7))
    }
    @Test fun returnedListIsNotAnExtraClickAndOnlyTheSameTomorrowCategoryIsAccepted(){
        assertTrue(ManualTomorrowPolicy.returnedList(Cat.WALK,Cat.WALK,Cat.WALK,"明日",true))
        assertFalse(ManualTomorrowPolicy.returnedList(Cat.WALK,Cat.WALK,Cat.CAR,"明日",true))
        assertFalse(ManualTomorrowPolicy.returnedList(Cat.WALK,Cat.WALK,Cat.WALK,"今日",true))
        assertFalse(ManualTomorrowPolicy.returnedList(Cat.WALK,Cat.WALK,Cat.WALK,"明日",false))
        var ordinaryStarts=0;var ordinaryHandled=0
        for(businessWasEntered in listOf(false,true)){
            ManualTomorrowPolicy.ordinaryHooks(true,true,{ordinaryStarts++},{ordinaryHandled++})
            ManualTomorrowPolicy.ordinaryHooks(true,false,{ordinaryStarts++},{ordinaryHandled++})
            assertEquals(0,ordinaryStarts);assertEquals(0,ordinaryHandled)
        }
        ManualTomorrowPolicy.ordinaryHooks(false,true,{ordinaryStarts++},{ordinaryHandled++})
        ManualTomorrowPolicy.ordinaryHooks(false,false,{ordinaryStarts++},{ordinaryHandled++})
        assertEquals(1,ordinaryStarts);assertEquals(1,ordinaryHandled)
    }
    @Test fun immutableDayClaimIsNotMadeForRefusedLeaseAndNeverReopensOnProcessRecreation(){
        val f=File(tmp.root,"manual");val src=source()!!;val next="TM00000000-0000-4000-a000-000000000123"
        val c=ManualTomorrowClaim(FileSharedPreferences(f));assertFalse(c.claim(src,next){false});assertTrue(c.available(day))
        assertTrue(c.claim(src,next){true});assertFalse(c.claim(src,next){true})
        assertFalse(ManualTomorrowClaim(FileSharedPreferences(f)).claim(src.copy(digest="later"),next){true})
    }
    @Test fun finalBoostManualRequiresAlreadyCorrectNativeListAndNeverInvokesTheOrdinaryRestore()=kotlinx.coroutines.runBlocking{
        var read=0
        for(page in MaxBoostPage.values().filter{it!=MaxBoostPage.LIST}){
            assertFalse(ManualTomorrowPolicy.observedMaxReturn(page,{true},{read++;true}))
        }
        assertEquals(0,read)
        assertTrue(ManualTomorrowPolicy.observedMaxReturn(MaxBoostPage.LIST,{true},{read++;true}))
        assertFalse(ManualTomorrowPolicy.observedMaxReturn(MaxBoostPage.LIST,{true},{false}))
        var valid=true;assertFalse(ManualTomorrowPolicy.observedMaxReturn(MaxBoostPage.LIST,{valid},{valid=false;true}))
        assertFalse(ManualTomorrowPolicy.observedMaxReturn(MaxBoostPage.LIST,{true},{throw IllegalStateException("unknown")}))
        val m=listOf(File("src/main/java/com/anapocket/auto/MaxBoostCoordinator.kt"),File("app/src/main/java/com/anapocket/auto/MaxBoostCoordinator.kt")).first{it.exists()}.readText()
        val bound="private suspend fun finish(svc:AutoAccessibilityService,engine:AutomationEngine,run:String,binding:MaxBoostBinding"
        assertTrue(m.contains(bound))
        val producer=m.substringAfter(bound)
        assertTrue(producer.contains("override suspend fun restoreCategory("))
        val branch=producer.substringAfter("override suspend fun restoreCategory(").substringBefore("override suspend fun routed()")
        val route="if(manualPass!=null)return ManualTomorrowPolicy.observedMaxReturn(page,::currentManual){engine.manualReturnedCategory(c)}"
        val manual=branch.indexOf(route)
        val ordinary=branch.indexOf("engine.prepareTomorrowCategory(c)")
        assertTrue(manual>=0&&ordinary>manual)
    }

    @Test fun dueBoundaryPendingPassiveAndEveningStayDistinct(){
        val span=ManualTomorrowPolicy.MAX_JOB+ManualTomorrowPolicy.GUARD
        assertFalse(ManualTomorrowPolicy.room(now,now+span));assertTrue(ManualTomorrowPolicy.room(now,now+span+1))
        assertFalse(ManualTomorrowPolicy.room(now,now-1));assertFalse(ManualTomorrowPolicy.room(now,now+24*3600_000))
        assertTrue(ManualTomorrowPolicy.reviewIdle(day,null))
        for(x in listOf("ARMED","PREPARED","CLAIMED","UNKNOWN"))assertFalse(ManualTomorrowPolicy.reviewIdle(day,JSONObject().put("day",day).put("phase",x).toString()))
        assertTrue(ManualTomorrowPolicy.reviewIdle(day,JSONObject().put("day",day).put("phase","FINAL").toString()))
    }
    @Test fun realObservationStopsOnForeignLoaderWindowSwitchOrLostOwner()=kotlinx.coroutines.runBlocking{
        val t=ManualTomorrowPolicy.Frame.TuffyTransition;val bad=ManualTomorrowPolicy.Frame.Unsafe
        fun n(w:Int)=ManualTomorrowPolicy.Frame.Native(w)
        suspend fun check(vararg rows:ManualTomorrowPolicy.Frame):Int?{var i=0;return ManualTomorrowPolicy.observedWindow({true},{rows.getOrElse(i++){bad}},{})}
        assertEquals(4,check(t,t,n(4),n(4)));assertNull(check(t,bad,n(4),n(4)));assertNull(check(n(4),n(5),n(5)));assertNull(check(n(4),t,n(4),n(4)))
        var live=true;assertNull(ManualTomorrowPolicy.observedWindow({live},{n(4)},{live=false}))
    }
    @Test fun manualNavigationCannotFallThroughTheOrdinaryListRecoveryOrUseBack(){
        fun src(n:String)=listOf(File("src/main/java/com/anapocket/auto/"+n+".kt"),File("app/src/main/java/com/anapocket/auto/"+n+".kt")).first{it.exists()}.readText()
        val e=src("AutomationEngine");val list=e.substringAfter("private suspend fun ensureListPage(): Boolean {").substringBefore("repeat(4)")
        assertTrue(list.contains("if(ui.manualNativeInput!=null)return"));assertFalse(list.contains("ui.back()"));assertFalse(list.contains("launchApp("))
        val ui=src("Ui")
        val back=ui.substringAfter("fun back(): Boolean =").substringBefore("fun home()")
        assertTrue(back.indexOf("ordinaryNavigation(manualNativeInput!=null") in 0 until back.indexOf("svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)"))
        val launcher=ui.substringAfter("fun launchApp(pkg: String)").substringBefore("导出当前窗口")
        assertTrue(launcher.indexOf("if(manualNativeInput!=null||!inputFenceClear())return false") in 0 until launcher.indexOf("return try"))
        assertEquals(2,launcher.split("ordinaryNavigation(manualNativeInput!=null,::inputFenceClear)").size-1)
        var effects=0;var checked=0
        for (effect in listOf("android_back","launch_ana","launch_other_app")) {
            assertFalse(effect,ExistingUiInput.ordinaryNavigation(true,{checked++;true}){effects++;true})
            assertEquals(0,effects);assertEquals(0,checked)
        }
        assertFalse(ExistingUiInput.ordinaryNavigation(false,{false}){effects++;true})
        assertTrue(ExistingUiInput.ordinaryNavigation(false,{true}){effects++;true})
        assertEquals(1,effects)
        val close=e.substringAfter("suspend fun manualCloseExpected(").substringBefore("private val pkg")
        assertFalse(close.contains("ui.back("));assertFalse(close.contains("ui.tap("));assertTrue(close.contains("ui.clickSemantic(close)"))
    }
    @Test fun realFrontendAndServiceAreNotAlarmOrDailyBackdoors(){
        fun read(n:String)=listOf(File("src/main/java/com/anapocket/auto/"+n+".kt"),File("app/src/main/java/com/anapocket/auto/"+n+".kt")).first{it.exists()}.readText()
        val a=read("ManualTomorrowActivity");val b=read("AutoAccessibilityService").substringAfter("internal fun manualVisitOpen").substringBefore("@Synchronized private fun auxiliary")
        for(s in listOf(a,b)) for(bad in listOf("TaskExit.finish(","dispatchTomorrow(","scheduleTomorrow(","triggerDailyAds(","startDailyRoutine(","scheduleReadinessTest(","DeviceReady.ensure(","issueAfterExit("))assertFalse(bad,s.contains(bad))
        assertTrue(a.contains("原预约账号"));assertTrue(a.contains("ManualTomorrowPolicy.confirm"))
        assertTrue(b.indexOf("ManualTomorrow.verify(") < b.indexOf(".claim(snap.src"));assertTrue(b.indexOf(".claim(snap.src") < b.indexOf("TomorrowReserveStep.runManual("))
    }
}
