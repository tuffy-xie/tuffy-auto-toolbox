package com.anapocket.auto

import android.content.Context
import androidx.work.*
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.TimeUnit

data class DigestAna(val done:Boolean,val challengesDone:Int,val challengesTotal:Int,val adsOn:Boolean,val login:String,val travelUnknown:Int,val reason:String,val medal:String?=null,val officialLimit:Boolean=false)
data class DigestApp(val title:String,val finished:Boolean,val done:Int,val total:Int,val open:List<String>,val reward:String,val hold:Boolean)

/**
 * One Telegram report per day instead of one per run ([DailyReport]). Automatic retries and resumed runs stay on the phone;
 * an updated report follows when today or tomorrow was still open in it and finishes later. Alerts that need a person are separate.
 */
object DigestPolicy {
    const val DEADLINE_HOUR=10
    /** Codex review B9: the day's own final DONE, fully written (finishedAt last), for this date: anything else is not ✅. */
    fun routineFinished(routine:org.json.JSONObject?,date:String)=routine!=null&&routine.optString("state")=="DONE"&&
        routine.has("finishedAt")&&routine.optString("date")==date
    fun ready(ana:DigestAna?,apps:List<DigestApp>)=(ana!=null||apps.isNotEmpty())&&(ana==null||ana.done)&&apps.all{it.finished}
    /** 10:00, or an hour after the latest enabled check-in when that is later; never after 23:00. */
    fun deadlineMinutes(checkinMinutes:List<Int>)=maxOf(DEADLINE_HOUR*60,(checkinMinutes.maxOrNull()?:0)+60).coerceAtMost(23*60)
    /** With reservations on, the report waits for that pass too, at most 3.5 hours after its start. */
    fun reportMinutes(checkinMinutes:List<Int>,tomorrowStart:Int?)=maxOf(deadlineMinutes(checkinMinutes),(tomorrowStart?:0)+210).coerceAtMost(23*60)
    /** Today is over for the report: done, or ended ten minutes ago with no retry waiting. */
    fun todaySettled(done:Boolean,finishedAt:Long,retryPending:Boolean,now:Long)=done||finishedAt>0&&!retryPending&&now-finishedAt>=10*60_000L
    /** Parts open in the report that went out and finished now. */
    fun closedSince(openThen:Set<String>,openNow:Set<String>)=openThen-openNow
    /** H14 X5: why a finished day is not ✅, from the shared verdict (first missing item, in the run's order). */
    fun openReason(v:DayCompletion.Verdict,limited:String?)=when{
        !v.safety->"账号保护待处理";!v.checkin->"签到结果未确认";!v.travel->"出行未完成："+v.travelOpen.take(3).joinToString("、")
        !v.counter->"每日广告未完成";!v.reward->"报酬未领完";!v.limited->limited?:"限定任务未完成";else->""}
    fun loginLabel(state:String)=when(state){"REWARD_CONFIRMED"->"签到已领";"NOT_PRESENT"->"签到无弹窗";"UNCONFIRMED","FAILED"->"签到待核对";else->"签到未检查"}
    fun anaLine(a:DigestAna):String {
        val parts=mutableListOf<String>()
        if(a.challengesTotal>0)parts.add("挑战 ${a.challengesDone}/${a.challengesTotal}")
        if(a.adsOn)parts.add(HomeStatusPolicy.dailyAdsLabel(true,a.officialLimit))
        parts.add(a.login)
        a.medal?.let{parts.add(it)}
        if(a.travelUnknown>0)parts.add("出行 ${a.travelUnknown} 次结果未确认")
        return (if(a.done)"✅" else "⚠️")+" ANA："+parts.joinToString(" · ")+(if(!a.done&&a.reason.isNotBlank())"\n　"+a.reason else "")
    }
    fun appLine(p:DigestApp):String = when {
        !p.finished -> "➖ ${p.title}：今天还没执行"
        p.open.isEmpty() -> "✅ ${p.title}：${p.done}/${p.total} 完成"+(if(p.reward.isNotBlank())" · ${p.reward}" else "")
        else -> "⚠️ ${p.title}：${p.done}/${p.total} 完成 · "+p.open.joinToString("、")
    }
    private fun day(date:String)=date.substring(5).replace('-','/')
    fun render(date:String,ana:DigestAna?,apps:List<DigestApp>,safety:String?):String {
        val lines=mutableListOf("Tuffy｜"+day(date)+" 日报")
        ana?.let{lines.add(anaLine(it))}
        apps.forEach{lines.add(appLine(it))}
        val todo=mutableListOf<String>()
        safety?.let{todo.add("ANA账号保护（$it）")}
        if(ana!=null&&!ana.done&&safety==null)todo.add("ANA未完成，打开Tuffy查看")
        apps.filter{it.hold}.forEach{todo.add(it.title+"需要人工验证")}
        lines.add(if(todo.isEmpty())"无需处理" else "需要你处理："+todo.joinToString("；"))
        return lines.joinToString("\n")
    }
}

object DailyDigest {
    private fun sp(c:Context)=c.getSharedPreferences("tuffy_daily_digest_v1",Context.MODE_PRIVATE)
    private val travel=listOf(Cat.WALK,Cat.BIKE,Cat.CAR,Cat.MOV_ANY,Cat.SHINKANSEN,Cat.FLIGHT)
    private val maxed=setOf("BOOST_MAX_CONFIRMED","BOOST_MAX_OBSERVED")

    fun ana(c:Context,date:String):DigestAna? {
        // H14 R5: "只做明日" schedules no ANA run today, so the 11:00 digest leaves ANA out the same way as when it is off —
        // unless a today run did happen (manual start, or the mode was switched after it ran): that run is reported (review P2).
        val s=Prefs.loadBlocking(c);if(!s.enabled||(!s.mode.today&&RoutineStore.read(c,date)==null))return null
        val cats=travel.filter{s.catOn(it)}
        val all=ChallengeStore.rows(c,date);val rows=(0 until all.length()).map{all.getJSONObject(it)}.filter{r->cats.any{it.name==r.optString("cat")}}
        val login=LoginBonusStore.read(c,date)?.optString("state").orEmpty()
        val safety=AccountSafetyStore.pending(c)
        val routine=RoutineStore.read(c,date)
        // H14 X5: 「ANA 已完成」 is the shared evidence verdict (DayCompletion: check-in REWARD_CONFIRMED/NOT_PRESENT, travel incl.
        // last evening's reservations of any category, official 25, rewards, limited step, no safety hold) — the same as the
        // home page and the routine summary. An unconfirmed check-in is no longer ✅; the digest still goes out at its
        // deadline (ready() waits only until then), so 「日报可发」 and 「ANA 已完成」 are separate.
        val facts=DayCompletion.facts(c,date,s);val verdict=DayCompletion.judge(facts)
        // Codex review B8 (2) / B9: the day's own fully written final DONE; a running day is never ✅ (when to send, not evidence).
        val routineFinished=DigestPolicy.routineFinished(routine,date)
        // H14 X6: the shared threshold (DayCompletion.shownComplete), same as the home page and the routine summary.
        val done=DayCompletion.shownComplete(verdict.complete,routine?.optString("state"),routineFinished,AutoAccessibilityService.isRunning)
        val limitedHold=LimitedStepReport.dayHold(s.limitedEnabled,LimitedStepReport.rowsNewestFirst(routine,RoutineStore.history(c)),date)
        val reason=when{AutoAccessibilityService.isRunning||routine?.optString("state")=="RUNNING"->"仍在执行";routine==null->"今天还没运行"
            routineFinished&&verdict.complete->"";routineFinished->DigestPolicy.openReason(verdict,limitedHold);else->TaskFailureText.short(routine.optString("detail"))}
        return DigestAna(done,rows.count{it.optString("state") in maxed},rows.size,s.adEnabled,DigestPolicy.loginLabel(login),
            rows.count{ChallengeStore.unconfirmedAd(it)},reason,MedalVideoStore.label(c,date),facts.officialAdLimitObserved)
    }
    fun app(c:Context,date:String,app:CheckinApp):DigestApp? {
        val st=CheckinStore(c,app);if(!st.config().enabled)return null
        val rows=st.all(date)
        val finished=rows.isNotEmpty()&&rows.none{it.optString("state")=="RUNNING"}&&CheckinRuntime.activeApp!=app&&st.pendingDate()!=date
        val open=st.tasks().mapNotNull{t->st.read(t,date)?.optString("state").takeIf{it !in setOf("SUCCESS","ALREADY_DONE")}?.let{CheckinStore.taskLabel(t)+CheckinStore.stateLabel(it)}}
        val reward=rows.filter{!it.isNull("rewardAmount")&&it.optString("rewardAmount") !in setOf("","0","null")}.joinToString("、"){it.optString("rewardAmount")+" "+it.optString("rewardType")+(if(it.optBoolean("rewardConfirmed"))"（已到账）" else "（次日入账）")}
        return DigestApp(app.title,finished,st.tasks().size-open.size,st.tasks().size,open,reward,st.hold().isNotBlank())
    }
    private fun nowMinutes()=Calendar.getInstance(TimeZone.getTimeZone("Asia/Tokyo")).let{it.get(Calendar.HOUR_OF_DAY)*60+it.get(Calendar.MINUTE)}

    private fun checkinMinutes(c:Context)=CheckinApp.entries.map{CheckinStore(c,it).config()}.filter{it.enabled}.map{it.hour*60+it.minute}
    /** Today's work is due: its report went out, or the check-ins' own deadline has passed. */
    fun sent(c:Context,date:String)=sp(c).contains("sent_$date")||date==TokyoDate.of()&&nowMinutes()>=DigestPolicy.deadlineMinutes(checkinMinutes(c))
    /** Called after every ANA, reservation or check-in run and hourly; sends the day's report at most once. */
    @Synchronized fun evaluate(c:Context) {
        CloudStatus.check(c)
        try {
            val date=TokyoDate.of();val ana=ana(c,date);val apps=CheckinApp.entries.mapNotNull{app(c,date,it)}
            val settings=Prefs.loadBlocking(c);val tomorrowOn=settings.enabled&&settings.mode.tomorrow
            if(ana==null&&apps.isEmpty()&&!tomorrowOn||AutoAccessibilityService.isRunning||CheckinRuntime.activeApp!=null)return
            val open=setOfNotNull("today".takeIf{ana!=null&&!ana.done},"tomorrow".takeIf{tomorrowOn&&!TomorrowReserveLog.complete(c,date)})
            val p=sp(c);val sentKey="sent_$date"
            if(!p.contains(sentKey)){
                val todaySettled=ana==null||DigestPolicy.todaySettled(ana.done,RoutineStore.read(c,date)?.optLong("finishedAt")?:0,RoutineRetry.pendingToday(c),System.currentTimeMillis())
                val ready=todaySettled&&apps.all{it.finished}&&"tomorrow" !in open
                val start=if(tomorrowOn)TomorrowWindowPolicy.start(settings.tomorrowHour,settings.tomorrowMinute) else null
                if(!ready&&nowMinutes()<DigestPolicy.reportMinutes(checkinMinutes(c),start))return
                val text=DailyReport.build(c,date)
                check(p.edit().putBoolean(sentKey,open.isEmpty()).putStringSet("open_$date",open).commit())
                TelegramNotifier.enqueue(c,"DIGEST_$date",text,html=true)
                Logger.i("DIGEST","sent date=$date open=$open ready=$ready")
            }else{
                val before=p.getStringSet("open_$date",emptySet()).orEmpty().toSet();val closed=DigestPolicy.closedSince(before,open)
                if(closed.isEmpty())return
                val text=DailyReport.build(c,date)
                check(p.edit().putStringSet("open_$date",before-closed).commit())
                TelegramNotifier.enqueue(c,"DIGEST_"+closed.sorted().joinToString("_")+"_$date",text,html=true)
                Logger.i("DIGEST","updated date=$date closed=$closed")
            }
        }catch(e:Exception){Logger.w("DIGEST","check failed: "+e.javaClass.simpleName)}
    }
    /** Something only a person can fix; the delivery ledger keeps it to one message per kind per day. */
    fun alert(c:Context,kind:String,text:String)=TelegramNotifier.enqueue(c,"ALERT_"+kind+"_"+TokyoDate.of(),text)
    fun schedule(c:Context) {
        runCatching{WorkManager.getInstance(c).enqueueUniquePeriodicWork("tuffy_daily_digest",ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<DigestWorker>(1,TimeUnit.HOURS).build())}
    }
}

class DigestWorker(ctx:Context,params:WorkerParameters):Worker(ctx,params){
    override fun doWork():Result{DailyDigest.evaluate(applicationContext);return Result.success()}
}
