package com.anapocket.auto
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
class RoutineSequenceTest{
 private class P:RoutinePort{
  val calls=mutableListOf<String>();val events=mutableListOf<String>();var stop=false;var day=true
  var afterStartup:()->Unit={};var afterChallenge:()->Unit={};var afterAds:()->Unit={}
  var a=RoutineStepResult("NOT_PRESENT","not_seen");var c=RoutineStepResult("DONE","four_max");var d=RoutineStepResult("LIMIT_REACHED","25starts")
  override fun stopped()=stop;override fun sameDate()=day
  override suspend fun progress(stage:String,result:RoutineStepResult){events.add(stage+":"+result.state)}
  override suspend fun startup():RoutineStepResult{calls.add("startup");afterStartup();return a}
  override suspend fun challenges():RoutineStepResult{calls.add("challenges");afterChallenge();return c}
  override suspend fun ads():RoutineStepResult{calls.add("ads");afterAds();return d}
  var deferred=emptyMap<String,RoutineStepResult>()
  override suspend fun afterAds(travel:RoutineStepResult?):Map<String,RoutineStepResult>{
   if(deferred.isNotEmpty())calls.add("deferred")
   return deferred
  }
 }
 @Test fun resumeGuardEvidenceSeparatesCombinedBudgetFromNativePromptAndIdentity(){
  val limit=ResumeGuardEvidence.rejectedBudget(2,3)
  assertEquals(ResumeGuardEvidence.Reason.BUDGET_LIMIT,limit.reason)
  assertEquals(ResumeGuardEvidence.Bucket.TWO,limit.local);assertEquals(ResumeGuardEvidence.Bucket.THREE,limit.anonymous)
  assertEquals(ResumeGuardEvidence.Bucket.AT_LEAST_LIMIT,limit.combined)
  assertEquals(ResumeGuardEvidence.Reason.BUDGET_REFUSED_OTHER,ResumeGuardEvidence.rejectedBudget(1,2).reason)
  assertEquals(ResumeGuardEvidence.Reason.BUDGET_UNAVAILABLE,ResumeGuardEvidence.rejectedBudget(null,3).reason)
  assertEquals(ResumeGuardEvidence.Reason.BUDGET_INVALID,ResumeGuardEvidence.rejectedBudget(-1,3).reason)
  assertEquals(ResumeGuardEvidence.Reason.BUDGET_LIMIT,ResumeGuardEvidence.rejectedBudget(Int.MAX_VALUE,Int.MAX_VALUE).reason)
  assertTrue(limit.log(ResumeGuardEvidence.Route.STARTUP).contains("route=STARTUP reason=BUDGET_LIMIT"))
  val button=ResumeGuardEvidence(ResumeGuardEvidence.Reason.NATIVE_BUTTON_UNVERIFIED)
  val identity=ResumeGuardEvidence(ResumeGuardEvidence.Reason.OFFICIAL_PANEL_UNPROVEN)
  assertNotEquals(button.log(ResumeGuardEvidence.Route.SHARED_CHALLENGES),identity.log(ResumeGuardEvidence.Route.SHARED_CHALLENGES))
  assertFalse(button.log(ResumeGuardEvidence.Route.SHARED_CHALLENGES).contains("local="))
 }
 @Test fun sharedResumeNeverRestartsWhenAnyPossibleOwnerIsAlreadyRefused()=runBlocking{
  val capped=ResumeGuardEvidence.rejectedBudget(2,3)
  val unknown=ResumeGuardEvidence(ResumeGuardEvidence.Reason.OWNER_ANCHOR_MISSING)
  var rereads=0;var restarts=0
  suspend fun check(route:ResumeGuardEvidence.Route?,hold:ResumeGuardEvidence?,accepted:Boolean)=
   ResumeGuardEvidence.beforeExistingRestart(route,{rereads++;hold},{restarts++;accepted})
  assertEquals(capped,check(ResumeGuardEvidence.Route.SHARED_CHALLENGES,capped,true))
  assertEquals(unknown,check(ResumeGuardEvidence.Route.SHARED_CHALLENGES,unknown,true))
  assertEquals(2,rereads);assertEquals(0,restarts)
  assertEquals(ResumeGuardEvidence.Reason.EXISTING_RESTART_UNVERIFIED,check(ResumeGuardEvidence.Route.SHARED_CHALLENGES,null,false)?.reason)
  assertNull(check(null,capped,true));assertEquals(3,rereads);assertEquals(2,restarts)
 }
 @Test fun sharedPreflightUsesAllOwnersCurrentAndPriorDayAndFailsClosedOnReadError()=runBlocking{
  val day="2026-12-11";val yesterday="2026-12-10";val g=ResumeGuardEvidence.Reason.BUDGET_UNAVAILABLE
  fun attempt(name:String,start:Int,count:Int,anchored:Boolean=true):org.json.JSONObject {
   val a=org.json.JSONObject().put("runId","fixture").put("index",2).put("startedAt",start)
             .put("dispatchPhase","DISPATCHED").put("officialPromptResumeRequests",count)
   return org.json.JSONObject().put("date",day).put("key",name).put("ads",org.json.JSONArray().apply{if(anchored)put(a)})
  }
  val a=attempt("WALK|a",100,0);val b=attempt("MOV|b",200,2);val all=listOf(a,b,a)
  val original=all.map{it.toString()}
  val anchor=day+"|MOV|b|fixture|2|200";val oldAnchor=day+"|MOV|b|fixture|2|199"
  fun counts(key:String,count:Int)=org.json.JSONObject().put(key,count).toString()
  val readDays=mutableListOf<String>();var restarts=0
  suspend fun probe(rows:List<org.json.JSONObject> = all,read:(String)->String?)=ResumeGuardEvidence.beforeExistingRestart(
   ResumeGuardEvidence.Route.SHARED_CHALLENGES,{UnassignedResumeBudget.snapshotRefusal(day,rows){scope->readDays.add(scope);read(scope)}},
   {restarts++;true})
  val capped=probe{scope->if(scope==day)counts(anchor,1)else counts(anchor,2)}
  assertEquals(ResumeGuardEvidence.Reason.BUDGET_LIMIT,capped?.reason)
  assertEquals(ResumeGuardEvidence.Bucket.THREE,capped?.anonymous);assertEquals(listOf(day,yesterday),readDays);assertEquals(0,restarts)
  assertEquals(ResumeGuardEvidence.Reason.BUDGET_LIMIT,probe{scope->if(scope==day)null else counts(anchor,3)}?.reason)
  assertNull(probe{scope->if(scope==day)null else counts(oldAnchor,100)})
  assertNull(probe{null});assertEquals(2,restarts)
  assertEquals(g,probe{scope->if(scope==day)null else throw IllegalStateException("fixture read failure")}?.reason)
  assertEquals(g,probe{"not json"}?.reason)
  assertEquals(ResumeGuardEvidence.Reason.OWNER_ANCHOR_MISSING,probe(listOf(attempt("BIKE|c",300,0,false))){error("must not read without anchor")}?.reason)
  assertEquals(2,restarts);assertEquals(original,all.map{it.toString()})
 }
 @Test fun unifiedSequenceUsesRequiredOrder()=runBlocking{val p=P();val r=RoutineSequence(p).run();assertEquals(listOf("startup","challenges","ads"),p.calls);assertEquals("DONE",r.state);assertEquals(listOf("STARTUP","CHALLENGES","ADS","REWARDS"),r.steps.keys.toList())}
 @Test fun loginUnknownStopsBeforeAnyChallengeOrDailyAd()=runBlocking{val p=P();p.a=RoutineStepResult("UNCONFIRMED","receipt_missing",false);assertEquals("BLOCKED",RoutineSequence(p).run().state);assertEquals(listOf("startup"),p.calls)}
 @Test fun challengeUnknownNeverNavigatesToDailyAd()=runBlocking{val p=P();p.c=RoutineStepResult("BLOCKED","unknown",false);assertEquals("BLOCKED",RoutineSequence(p).run().state);assertEquals(listOf("startup","challenges"),p.calls)}
 @Test fun userStopBetweenStagesPreventsNewViewings()=runBlocking{val p=P();p.afterStartup={p.stop=true};assertEquals("STOPPED",RoutineSequence(p).run().state);assertEquals(listOf("startup"),p.calls)}
 @Test fun phoneDateRolloverStopsBeforeNextModule()=runBlocking{val p=P();p.afterChallenge={p.day=false};assertEquals("BLOCKED",RoutineSequence(p).run().state);assertEquals(listOf("startup","challenges"),p.calls)}
 @Test fun blockedBeforeStartMakesNoCalls()=runBlocking{val p=P();p.stop=true;assertEquals("STOPPED",RoutineSequence(p).run().state);assertTrue(p.calls.isEmpty())}
 @Test fun skippedOrAlreadyCappedStagesDoNotClaim25Rewards()=runBlocking{val p=P();p.d=RoutineStepResult("LIMIT_REACHED","25starts21complete4unknown");val r=RoutineSequence(p).run();assertEquals("NOT_PRESENT",r.steps["STARTUP"]!!.state);assertEquals("25starts21complete4unknown",r.steps["ADS"]!!.detail)}
 @Test fun progressPersistsBeforeAndAfterEachStage()=runBlocking{val p=P();RoutineSequence(p).run();assertEquals(listOf("STARTUP:RUNNING","STARTUP:NOT_PRESENT","CHALLENGES:RUNNING","CHALLENGES:DONE","ADS:RUNNING","ADS:LIMIT_REACHED","REWARDS:RUNNING","REWARDS:DISABLED"),p.events)}
 @Test fun stopDuringFinalStageIsNeverReportedDone()=runBlocking{val p=P();p.afterAds={p.stop=true};assertEquals("STOPPED",RoutineSequence(p).run().state)}
 @Test fun dateChangesDuringFinalStageCannotFinishOldDay()=runBlocking{val p=P();p.afterAds={p.day=false};assertEquals("BLOCKED",RoutineSequence(p).run().state)}
 @Test fun deferredStepsAreUpdatedAfterAdsAndBeforeRewards()=runBlocking{
  val p=P();p.a=RoutineStepResult("DEFERRED","original_ad")
  p.deferred=linkedMapOf("STARTUP" to RoutineStepResult("NOT_PRESENT","reviewed"),
   "LIMITED" to RoutineStepResult("DONE","none"))
  val r=RoutineSequence(p).run()
  assertEquals(listOf("startup","challenges","ads","deferred"),p.calls)
  assertEquals("NOT_PRESENT",r.steps["STARTUP"]?.state)
  assertEquals("DONE",r.steps["LIMITED"]?.state)
  assertTrue(r.steps.containsKey("REWARDS"))
 }
 @Test fun sameRetainedNativeHoldAfterAdsNeverStartsRewardsDespiteOfficialAdsCompletion()=runBlocking{
  val p=P()
  p.a=RoutineStepResult("DEFERRED","original_ad")
  val hold=NativeResumeEpisode.hold().copy(continueRun=true) // Typed safety result controls, not a generic stage flag.
  p.deferred=mapOf("STARTUP" to hold)
  val r=RoutineSequence(p).run()
  assertEquals("BLOCKED",r.state)
  assertEquals(hold,r.steps["STARTUP"])
  assertEquals(p.d,r.steps["ADS"])
  assertFalse(r.steps.containsKey("REWARDS"))
  assertFalse(p.events.any{it.startsWith("REWARDS:")})
 }
 @Test fun blockedDailyAdsCannotRevisitDeferredSteps()=runBlocking{
  val p=P();p.a=RoutineStepResult("DEFERRED","original_ad")
  p.d=RoutineStepResult("BLOCKED","ad_still_open",false)
  p.deferred=mapOf("STARTUP" to RoutineStepResult("NOT_PRESENT","too_early"))
  val r=RoutineSequence(p).run()
  assertFalse("deferred" in p.calls)
  assertEquals("DEFERRED",r.steps["STARTUP"]?.state)
 }
 @Test fun cappedRunWithNewUnknownRequiresReview(){assertFalse(RoutineAdCompletion.allowed(true,"",listOf(false to false)))}
 @Test fun preexistingCapWithNoNewStartsCanFinish(){assertTrue(RoutineAdCompletion.allowed(true,"",emptyList()))}
 @Test fun freshReceiptsCompleteAndNoStartsWithoutCapDoNot(){assertTrue(RoutineAdCompletion.allowed(false,"",listOf(true to true)));assertFalse(RoutineAdCompletion.allowed(false,"",emptyList()));assertFalse(RoutineAdCompletion.allowed(false,"network",listOf(true to true)))}
}
