package com.anapocket.auto

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import org.json.JSONObject

data class ReportLine(val mark:String,val title:String,val value:String)
/** [lines] one per column; [joined]/[maxed] of [total] cards. */
data class ReportTravel(val lines:List<ReportLine>,val joined:Int,val maxed:Int,val total:Int)
/** [notes] are problems (⚠️); [closing] is one whole line with its own mark. */
data class ReportSection(val date:String,val before:List<ReportLine>,val travel:ReportTravel,val after:List<ReportLine>,
                         val notes:List<String>,val closing:String="")
data class ReportInput(val date:String,val time:String,val today:ReportSection?,val tomorrow:ReportSection?,
                       val apps:List<ReportLine>,val appNotes:List<String>,val device:List<String>)

/** The day's text report for Telegram (user 12/17, Issue #17): layout only, in Telegram's HTML. */
object DailyReportText {
    const val RULE="━━━━━━━━━━━━━━━━"
    private const val TITLE_EM=6.0
    fun esc(s:String)=s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")
    /** Telegram's font is proportional: titles are padded by their width in em with full- and half-em spaces. */
    fun pad(title:String):String {
        val gap=(TITLE_EM-title.sumOf{if(it.code<0x2E80)0.55 else 1.0}).coerceAtLeast(0.5)
        val halves=Math.round(gap*2).toInt()
        return title+"\u3000".repeat(halves/2)+"\u2002".repeat(halves%2)
    }
    private fun line(l:ReportLine)=l.mark+" "+esc(pad(l.title)+l.value)
    private fun day(date:String)=date.substring(5).replace('-','/')
    fun heading(date:String,time:String):String {
        val d=java.time.LocalDate.parse(date)
        return "📅 ${d.monthValue}月${d.dayOfMonth}日（周"+"一二三四五六日"[d.dayOfWeek.value-1]+"） "+time
    }
    private fun notes(all:List<String>)=all.take(5).map{"⚠️ "+esc(it.take(90)).replace("\n","\n　 ")}
    private fun section(title:String,verb:String,s:ReportSection,dated:Boolean=true):String {
        val parts=mutableListOf("<b>$title"+(if(dated)" · ${day(s.date)}" else "")+"</b>",(s.before+s.travel.lines+s.after).joinToString("\n"){line(it)})
        if(s.travel.total>0)parts.add("🎯 $verb <b>${s.travel.joined}/${s.travel.total}</b> 张\n⚡ Boost 满级 <b>${s.travel.maxed}/${s.travel.total}</b> 张")
        if(s.notes.isNotEmpty())parts.add(notes(s.notes).joinToString("\n"))
        if(s.closing.isNotBlank())parts.add(esc(s.closing))
        return parts.filter{it.isNotBlank()}.joinToString("\n\n")
    }
    fun render(r:ReportInput):String {
        val first="🐈\u200D⬛ <b>Tuffy · 每日任务简报</b>\n$RULE\n"+heading(r.date,r.time)
        val parts=mutableListOf<String>()
        parts.add(first+(r.today?.let{"\n\n"+section("☀️ 今日任务","出行完成",it,dated=false)}.orEmpty()))
        r.tomorrow?.let{parts.add(section("📅 明日预约","预约完成",it))}
        if(r.apps.isNotEmpty())parts.add("<b>🎁 每日签到</b>\n\n"+r.apps.joinToString("\n"){line(it)}+
            (if(r.appNotes.isEmpty())"" else "\n\n"+notes(r.appNotes).joinToString("\n")))
        if(r.device.isNotEmpty())parts.add("<b>📱 设备状态</b>\n\n"+r.device.joinToString("\n"){esc(it)})
        return parts.joinToString("\n\n$RULE\n")
    }
    fun column(title:String,done:Int,total:Int,complete:Boolean,begun:Boolean):ReportLine = when {
        complete&&total==0->ReportLine("✅",title,"无任务")
        complete&&done==total->ReportLine("✅",title,"$done/$total 张")
        !begun&&total==0->ReportLine("⚪",title,"未开始")
        total==0->ReportLine("🔴",title,"未完成")
        else->ReportLine("🔴",title,"$done/$total 张"+(if(done==total)"，未查完" else ""))
    }
    internal fun ads(day:DailyViewing.Day,begun:Boolean):ReportLine = when {
        day.done->ReportLine("✅","每日广告","已达上限")
        !begun&&day.observed==null->ReportLine("⚪","每日广告","未开始")
        else->ReportLine("🔴","每日广告",(day.observed?.toString()?:"—")+"/25")
    }
    /** From the day's latest limited check that finished; a later skip says nothing new. */
    fun limited(rowsNewestFirst:List<JSONObject>,date:String):ReportLine {
        val steps=rowsNewestFirst.filter{it.optString("date")==date}.mapNotNull{it.optJSONObject("steps")?.optJSONObject("LIMITED")}
        val state=LimitedStepReport.dayState(rowsNewestFirst,date)
        if(LimitedStepReport.line(true,state)?.first!=LimitedStepReport.Bucket.DONE)
            return ReportLine(if(state==null)"⚪" else "🔴","限定任务",if(state==null||state=="NOT_STARTED")"未开始" else "未查完")
        val detail=steps.firstOrNull{it.optString("state")=="DONE"}?.optString("detail").orEmpty()
        val joined=Regex("接取 (\\d+)").find(detail)?.groupValues?.get(1)?.toInt()
        return ReportLine("✅","限定任务",when{detail.contains("没有限定卡")->"今日无任务";joined!=null&&joined>0->"已接取 $joined 张";else->"已查完"})
    }
    fun app(title:String,p:DigestApp):ReportLine = when {
        p.hold->ReportLine("🔴",title,"需要人工验证")
        !p.finished->ReportLine("⚪",title,"未执行")
        p.open.isEmpty()->ReportLine("✅",title,"已领取")
        else->ReportLine("🟡",title,"${p.done}/${p.total} 项")
    }
}

/** Reads Tuffy's own records for [DailyReportText]; writes nothing. */
object DailyReport {
    private val order=listOf(Cat.MOV_ANY,Cat.WALK,Cat.BIKE,Cat.CAR,Cat.SHINKANSEN,Cat.FLIGHT)
    private fun title(c:Cat)=when(c){Cat.WALK->"步行";Cat.CAR->"汽车/电车";else->c.title}
    private fun rows(c:Context,date:String)=ReliableLedger.challengesForDisplay(c,date).let{a->(0 until a.length()).map{a.getJSONObject(it)}}

    private fun today(c:Context,date:String,s:AppSettings):ReportSection? {
        val routine=RoutineStore.read(c,date);val begun=routine!=null
        if(!s.enabled||(!s.mode.today&&!begun))return null
        val facts=DayCompletion.facts(c,date,s);val verdict=DayCompletion.judge(facts);val rows=DayCompletion.inScope(facts)
        fun done(r:JSONObject)=HomeStatusPolicy.rowDone(r,date)
        val before=listOf(when(facts.login){
            "REWARD_CONFIRMED"->ReportLine("✅","ANA签到","已领取");"NOT_PRESENT"->ReportLine("✅","ANA签到","无弹窗")
            ""->ReportLine("⚪","ANA签到","未检查");else->ReportLine("🔴","ANA签到","待核对")})+
            listOfNotNull(MedalVideoStore.label(c,date)?.let{ReportLine(if(it in setOf("未领取","待核对"))"🔴" else "✅","ANA奖章",it)})
        val cats=order.filter{k->s.catOn(k)||rows.any{it.optString("cat")==k.name}}
        val lines=cats.map{k->val rr=rows.filter{it.optString("cat")==k.name}
            DailyReportText.column(title(k),rr.count(::done),rr.size,facts.columns[k.name]!=false,begun)}
        val after=mutableListOf<ReportLine>();val past=LimitedStepReport.rowsNewestFirst(routine,RoutineStore.history(c))
        if(s.limitedEnabled)after.add(DailyReportText.limited(past,date))
        if(s.rewardEnabled){val n=RewardClaimStore.claimed(RewardClaimStore.read(c,date))
            after.add(when{facts.rewardDone->ReportLine("✅","领取报酬",if(n>0)"已领取 $n 条" else "无到期")
                begun->ReportLine("🔴","领取报酬","未领完");else->ReportLine("⚪","领取报酬","未开始")})}
        val daily=DailyViewingStore.read(c,date)
        if(s.adEnabled)after.add(DailyReportText.ads(daily,begun))
        val notes=mutableListOf<String>()
        AccountSafetyStore.pending(c)?.let{notes.add("ANA 账号保护："+it.optString("title")+"，请在手机上处理")}
        if(AutoAccessibilityService.isRunning&&ReserveDay.active==null)notes.add("任务仍在执行")
        verdict.travelOpen.take(3).forEach{notes.add(it)}
        DailyAdRetry.note(c,date)?.let{notes.add(it)}
        val state=routine?.optString("state").orEmpty()
        if(notes.isEmpty()&&!verdict.complete&&state in setOf("BLOCKED","STOPPED","PARTIALLY_COMPLETED"))notes.add(TaskFailureText.short(routine!!.optString("detail")))
        return ReportSection(date,before,ReportTravel(lines,rows.count{it.optBoolean("joined")||done(it)},rows.count(::done),rows.size),after,notes,
            if(verdict.complete&&state=="DONE")"🎉 今日任务已全部完成" else "")
    }
    private fun tomorrow(c:Context,date:String,s:AppSettings,now:Long):ReportSection? {
        val log=TomorrowReserveLog.last(c,date);val target=TomorrowReservePolicy.target(date)
        if(!s.enabled||!s.mode.tomorrow&&log==null)return null
        val complete=log?.optBoolean("complete")==true;val pages=log?.optJSONObject("pages")
        val rows=rows(c,target).filter{it.optString("reserveRunDay")==date}
        fun maxed(r:JSONObject)=r.optInt("boost")>=5
        val lines=order.filter{k->!k.longDistance&&s.catOn(k)||rows.any{it.optString("cat")==k.name}}.map{k->val rr=rows.filter{it.optString("cat")==k.name}
            DailyReportText.column(title(k),rr.count(::maxed),rr.size,complete||pages?.optString(k.name) in setOf("DONE","NOTHING_TO_RESERVE"),log!=null)}
        val next=nextTomorrow(s,c,now);val sameDay=s.mode.tomorrow&&TokyoDate.of(next)==date
        val closing=when{complete->"🎉 明日任务已全部预约完成"
            log==null->if(sameDay)"⏳ 计划 "+hm(next)+" 开始" else "⏳ 今天没有预约"
            sameDay->"⏳ 还没全部约好，"+hm(next)+" 自动补约";else->"⚠️ 没有全部约好，剩下的由明天的任务接着做"}
        return ReportSection(target,emptyList(),ReportTravel(lines,rows.count{it.optBoolean("joined")},rows.count(::maxed),rows.size),emptyList(),emptyList(),closing)
    }
    private fun hm(at:Long)=TokyoDate.time(at).substring(11,16)
    private fun nextTomorrow(s:AppSettings,c:Context,now:Long)=
        TomorrowAlarm.againAt(now,TomorrowWindowPolicy.start(s.tomorrowHour,s.tomorrowMinute),TomorrowReserveLog.last(c))
    private fun device(c:Context,date:String,s:AppSettings,now:Long):List<String> {
        val b=c.registerReceiver(null,IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level=b?.let{val v=it.getIntExtra(BatteryManager.EXTRA_LEVEL,-1);val m=it.getIntExtra(BatteryManager.EXTRA_SCALE,-1);if(v<0||m<=0)null else v*100/m}
        val charge=when(b?.getIntExtra(BatteryManager.EXTRA_STATUS,-1)){BatteryManager.BATTERY_STATUS_CHARGING->"充电中";BatteryManager.BATTERY_STATUS_FULL->"已充满";else->"未充电"}
        val cm=c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager;val net=cm.getNetworkCapabilities(cm.activeNetwork)
        val plans=mutableListOf<Pair<Long,String>>()
        if(s.enabled&&s.mode.today)plans.add(Scheduler.nextTrigger(s.hour,s.minute) to "每日任务")
        if(s.enabled&&s.mode.tomorrow)plans.add(nextTomorrow(s,c,now) to if(TomorrowReserveLog.last(c,date)!=null&&TokyoDate.of(nextTomorrow(s,c,now))==date)"明日补约" else "明日预约")
        CheckinApp.entries.forEach{a->val k=CheckinStore(c,a).config();if(k.enabled)plans.add(CheckinClock.next(now,k.hour,k.minute) to appTitle(a)+"签到")}
        val next=plans.minByOrNull{it.first}
        return listOf("🔋 电量 "+(level?.let{"$it%"}?:"—")+" · "+charge,
            "📶 "+when{net==null->"离线";net.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)->"Wi-Fi · 在线";net.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)->"移动网络 · 在线";else->"在线"},
            "🕐 下次执行 "+(next?.let{(if(TokyoDate.of(it.first)==date)"" else "明天 ")+hm(it.first)+" "+it.second}?:"未安排"),
            "🛠 版本 "+BuildConfig.COMMIT.take(8).ifBlank{BuildConfig.VERSION_NAME})
    }
    private fun appTitle(a:CheckinApp)=when(a){CheckinApp.RAKUTEN->"楽天";CheckinApp.STEAK->"牛排";CheckinApp.TIKTOK->"TikTok Lite";CheckinApp.PEPUP->"Pep Up";CheckinApp.ANAMILE->"ANA Mileage Club"}
    /** Null when nothing chosen has anything to say (today's ANA work off and the optional parts off). */
    fun build(c:Context,date:String=TokyoDate.of(),now:Long=System.currentTimeMillis()):String? {
        val s=Prefs.loadBlocking(c);fun shows(p:DailyDigest.Part)=DailyDigest.shows(c,p)
        val apps=if(!shows(DailyDigest.Part.CHECKINS))emptyList() else CheckinApp.entries.mapNotNull{a->DailyDigest.app(c,date,a)?.let{appTitle(a) to it}}
        val today=today(c,date,s);val tomorrow=if(shows(DailyDigest.Part.TOMORROW))tomorrow(c,date,s,now) else null
        if(today==null&&tomorrow==null&&apps.isEmpty())return null
        return DailyReportText.render(ReportInput(date,hm(now),today,tomorrow,
            apps.map{DailyReportText.app(it.first,it.second)},
            apps.filter{it.second.finished&&!it.second.hold&&it.second.open.isNotEmpty()}.map{it.first+"："+it.second.open.joinToString("、")},if(shows(DailyDigest.Part.DEVICE))device(c,date,s,now) else emptyList()))
    }
}
