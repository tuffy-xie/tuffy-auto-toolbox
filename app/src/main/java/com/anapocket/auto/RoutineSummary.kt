package com.anapocket.auto

import android.content.Context
import org.json.JSONObject

object RoutineMessage {
 /** H14 X5: [complete] is [DayCompletion]'s verdict, the only source of 「今日任务完成」 (same as the home page and the digest). */
 fun render(date:String,completed:List<String>,pending:List<String>,disabled:List<String>,unknown:List<String>,ads:String,login:String,reason:String,stopped:Boolean,complete:Boolean):String{
  val lines=mutableListOf("Tuffy｜ANA "+(if(complete)"今日任务完成" else if(unknown.isNotEmpty())"结果待核对" else if(stopped)"任务暂停" else "本次任务结束")+"｜"+date)
  if(completed.isNotEmpty())lines.add("✅ 已完成："+completed.joinToString("、"))
  if(pending.isNotEmpty())lines.add("⏳ 待完成："+pending.joinToString("、"))
  if(unknown.isNotEmpty())lines.add("⚠ 待核对："+unknown.joinToString("、"))
  if(login!="已领取")lines.add("签到："+login)
  lines.add("🎬 每日广告："+ads)
  if(disabled.isNotEmpty())lines.add("➖ 未开启："+disabled.joinToString("、"))
  if(reason.isNotBlank())lines.add("原因："+reason.take(100))
  return lines.joinToString("\n")
 }
}
object RoutineSummary {
 fun display(row:JSONObject,running:Boolean):String{
  val text=row.optString("summary",row.optString("detail"))
  if(!row.has("evidenceComplete"))return text
  val complete=DayCompletion.shownComplete(row.optBoolean("evidenceComplete"),row.optString("state"),row.has("finishedAt"),running)
  return if(complete&&text.startsWith("Tuffy｜ANA "))
   "Tuffy｜ANA 今日任务完成｜"+row.optString("date")+text.substringAfter('\n',"").let{if(it.isBlank())"" else "\n"+it}
  else text
 }
 fun build(c:Context,date:String,outcome:RoutineOutcome,runId:String):String{
  val s=Prefs.loadBlocking(c);val a=ChallengeStore.rows(c,date);val rows=(0 until a.length()).map{a.getJSONObject(it)}
  val done=mutableListOf<String>();val pending=mutableListOf<String>();val disabled=mutableListOf<String>();val unknown=mutableListOf<String>()
  for(cat in listOf(Cat.WALK,Cat.BIKE,Cat.CAR,Cat.MOV_ANY,Cat.SHINKANSEN,Cat.FLIGHT)){
   val rr=rows.filter{it.optString("cat")==cat.name};val unresolved=rr.any{!HomeStatusPolicy.rowDone(it,date)}
   // H14 X6 (Codex X5 review b2): the same scope as DayCompletion.inScope — an enabled column, or a reservation handed over.
   if(rr.any{(s.catOn(cat)||ReserveDay.handedOver(it,date))&&ChallengeStore.unconfirmedAd(it)})unknown.add(cat.title+"广告回执")
   when{!s.catOn(cat)->disabled.add(cat.title);unresolved->pending.add(cat.title);ChallengeScanStore.complete(c,date,cat,s.kmOf(cat))->done.add(cat.title+if(rr.isEmpty())"（可接取列表范围内无候选）" else "（本机记录均5/5）");else->pending.add(cat.title)}
  }
  // H14 X5: the shared verdict. Its open items (last evening's unsettled reservations of any category, today's cards
  // below 5/5, every open journal entry — Codex review B5 (1)) are listed by name; open columns are already in `pending`.
  val verdict=DayCompletion.judge(DayCompletion.facts(c,date,s))
  val openCols=verdict.travelOpen.filter{it.endsWith("（栏目未扫完）")}.toSet()
  verdict.travelOpen.filter{it !in openCols&&it !in unknown}.forEach{unknown.add(it)}
  // 12/03 review: the limited step, read back from this run's persisted steps (absent = this run never reached it).
  LimitedStepReport.line(s.limitedEnabled,LimitedStepReport.persistedState(RoutineStore.read(c,date),runId))?.let{(b,t)->
   when(b){LimitedStepReport.Bucket.DONE->done.add(t);LimitedStepReport.Bucket.PENDING->pending.add(t);LimitedStepReport.Bucket.UNKNOWN->unknown.add(t);LimitedStepReport.Bucket.DISABLED->disabled.add(t)}}
  val safety=AccountSafetyStore.pending(c)
  if(safety!=null)unknown.add(safety.optString("title"))
  val ls=DayReceiptFacts.login(date,LoginBonusStore.readForDisplay(c,date)).displayState;val login=when(ls){"REWARD_CONFIRMED"->"已领取";"NOT_PRESENT"->"本次未出现弹窗";"UNCONFIRMED","FAILED"->"领奖结果待核对";else->"未检查"}
  if(ls=="REWARD_CONFIRMED")done.add(0,"签到") else if(ls in setOf("UNCONFIRMED","FAILED"))unknown.add("签到")
  val counts=DailyAdStore.counters(c,date);val official=DayReceiptFacts.counter(c,date).official;val own=DailyAdStore.allAttempts(c,date).filter{it.runId==runId||it.runId==RoutineStore.read(c,date)?.optString("adRunId")}
  val ads=if(!s.adEnabled){disabled.add("每日广告");"未开启"} else {
   if(official!=25)pending.add("每日广告")
   if(counts.unconfirmed>0)unknown.add("广告"+counts.unconfirmed+"次")
   (official?.let{"官方"+it+"/25"}?:"官方次数未核对")+"；本机确认"+counts.completed+"次"
  }
  if(!s.rewardEnabled)disabled.add("领取报酬") else {
   val range=RewardRange.of(s.rewardRange);val n=RewardClaimStore.claimed(RewardClaimStore.read(c,date))
   if(RewardClaimStore.done(c,date,range))done.add("领取报酬（"+range.label+"，"+n+"条）") else pending.add("领取报酬（"+range.label+"，已领"+n+"条）")
  }
  return RoutineMessage.render(date,done,pending,disabled,unknown,ads,login,if(safety!=null)"请手动处理后回Tuffy复核" else if(outcome.state in setOf("BLOCKED","STOPPED","PARTIALLY_COMPLETED"))TaskFailureText.short(outcome.detail) else "",outcome.state in setOf("BLOCKED","STOPPED","PARTIALLY_COMPLETED"),false)
 }
}
