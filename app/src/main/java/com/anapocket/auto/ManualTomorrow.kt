package com.anapocket.auto

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Passive gate + an explicit user's normal launch of the installed ANA app. No exported action or reserved alarm. */
internal object ManualTomorrow {
    fun awake(c:Context):Boolean=(c.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive&&!(c.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked
    fun claim(c:Context)=ManualTomorrowClaim(c.getSharedPreferences("manual_tm_user_v1",Context.MODE_PRIVATE))
    fun expectedSettings(s:RetrySettings)=DayReviewFacts.sha(DayReviewFacts.scope(s.settings)+"|"+s.epoch+"|"+s.tomorrowEpoch+"|"+s.reviewEpoch)
    private fun text(f:File,limit:Int):String?{
        if(!f.isFile||f.length() !in 1..limit.toLong())return null
        return f.inputStream().use{val out=java.io.ByteArrayOutputStream();val b=ByteArray(4096)
            while(true){val n=it.read(b);if(n<0)break;if(out.size()+n>limit)return null;out.write(b,0,n)}
            out.toString("UTF-8")}
    }
    private fun xml(c:Context,name:String):Map<String,String?>?{
        val f=File(File(c.applicationInfo.dataDir,"shared_prefs"),name+".xml");val bak=File(f.path+".bak")
        if(bak.exists())return null
        val result=if(!f.exists())emptyMap() else text(f,1024*1024)?.let{TomorrowHome.parsePrefsXml(it)}
        return result.takeIf{!bak.exists()}
    }
    fun source(c:Context,day:String,now:Long):ManualTomorrowPolicy.Source? {
        val r=TomorrowReserveLog.displaySnapshot(c)?.get(day)?.let{JSONObject(it)}?:return null
        val run=r.optString("run");if(!UnifiedSweepFacts.id(run,"TM"))return null
        val dir=File(c.getExternalFilesDir(null)?:c.filesDir,"evidence")
        val prefix="tomorrow_"+run+"_"
        val candidates=dir.listFiles{_,name->name.startsWith(prefix)&&name.endsWith(".json")}?:return null
        val f=candidates.singleOrNull()?:return null
        val at=f.name.removePrefix(prefix).removeSuffix(".json").toLongOrNull()?:return null
        val terminal=text(f,196608)?:return null
        val exit=text(File(dir,"exit_"+run+".json"),16384)?:return null
        val hist=xml(c,"ana_runs")?.get("history")?.let{JSONArray(it)}?:return null
        return ManualTomorrowPolicy.source(day,r,JSONObject(terminal),terminal,JSONObject(exit),hist,at,now)
    }
    data class Reading(val context:ManualTomorrowPolicy.Snapshot?,val reason:String)
    /** Called on IO, not inside a service / lease lock. Re-read at each admission boundary; denial has no alarm side effects. */
    fun read(c:Context,svc:AutoAccessibilityService?,ownedRun:String?=null,afterClaim:Boolean=false):Reading{
        fun no(s:String)=Reading(null,s)
        try{
            if(svc==null||AutoAccessibilityService.instance!==svc||!awake(c))return no("设备未解锁或无障碍服务未就绪")
            val owner=CheckinRuntime.ownership.owner()
            if(ownedRun==null){if(AutoAccessibilityService.isRunning||owner!=null)return no("正在运行其他任务")}
            else if(owner?.run!=ownedRun||AutoAccessibilityService.currentRunId!=ownedRun||AutoAccessibilityService.stopRequested)return no("本次设备使用权已失效")
            val st=Prefs.tomorrowSelectionForAlarm(c,1200)?:return no("设置未核实")
            val now=System.currentTimeMillis();val day=TokyoDate.of(now);val s=st.settings
            if(DayFirstReservation.read(c,day,st,entry=!afterClaim).ticket==null)return no("今日正式进度或预约时段未核实")
            val start=TomorrowWindowPolicy.start(s.tomorrowHour,s.tomorrowMinute)
            if(!s.enabled||!s.mode.tomorrow||TomorrowClock.nowMinute(now)<start)return no("未到已配置的明日预约时段或未启用")
            val due=Scheduler.existingTomorrowDueForManual(c,st)?:return no("原预约闹钟未核实，不挤占")
            if(!ManualTomorrowPolicy.room(now,due))return no("离原预约时段太近")
            val src=source(c,day,now)?:return no("没有可核对的本日未完预约及正常收尾")
            if(if(afterClaim)ownedRun==null||!claim(c).matches(src,ownedRun) else !claim(c).available(day))return no("本日手动机会已经使用或待核")
            val review=xml(c,"tm_day_review_local_v1")?:return no("原只读复查状态不明")
            if(!ManualTomorrowPolicy.reviewIdle(day,review["active"]))return no("原只读复查未结束")
            val safety=AccountSafetyStore.safeEpoch(c)?:return no("账户安全状态待核")
            if(AccountSafetyStore.pending(c)!=null)return no("账户保护中")
            val checked=CheckinApp.entries.map{CheckinStore(c,it).config()}
            if(checked.any{it.enabled&&CheckinClock.next(now,it.hour,it.minute)-now<=ManualTomorrowPolicy.MAX_JOB+ManualTomorrowPolicy.GUARD})return no("签到时间需要保留")
            val dispatched=c.getSharedPreferences("ana_ad_schedule",0).getString("dispatched_date","")==day
            val gate=TomorrowGate.decide(s.mode,s.enabled,TomorrowClock.nowMinute(now),start,true,false,
                CheckinRuntime.hasPending(c)||CheckinRuntime.activeApp!=null,RoutineRetry.pendingToday(c,st),
                TomorrowGate.todaySettled(dispatched,RoutineStore.read(c,day)?.optString("state")),false)
            if(gate!=TomorrowGateResult.Start)return no("原有预约准入未通过："+gate.toString())
            return Reading(ManualTomorrowPolicy.Snapshot(src,expectedSettings(st),due,safety,DayReviewFacts.sha(DayReviewFacts.scope(s))),"可核对")
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){return no("本机证据无法读取，未启动")}
    }
    fun launchNormally(c:Context):Boolean{
        val i=c.packageManager.getLaunchIntentForPackage(StartupPolicy.ANA)?:return false
        i.flags=Intent.FLAG_ACTIVITY_NEW_TASK
        return try{c.startActivity(i);true}catch(e:android.content.ActivityNotFoundException){false}catch(e:SecurityException){false}
    }
    internal fun launchFixedFromHome(c:Context,authorized:()->Boolean,probe:()->FixedHomeGate.Result?,last:(FixedHomeGate.Result)->Boolean):Boolean{
        val i=OrdinaryAndroidEntry.anaIntent(c,OrdinaryAndroidEntry.Launch.VERIFIED_FIXED)?:return false
        val safety=AccountSafetyStore.changeSerial
        if(!authorized()||AccountSafetyStore.changeSerial!=safety)return false
        val run=AutoAccessibilityService.currentRunId
        var source:String?=null
        val sent=FixedHomeCommit.run(ReliableLedger,AccountSafetyStore,probe,
            {v->(AccountSafetyStore.changeSerial==safety&&last(v)).also{ok->if(ok)source=FixedHomeGate.source(v)}}){
            try{OrdinaryAndroidEntry.send(c,i);true}catch(e:android.content.ActivityNotFoundException){false}catch(e:SecurityException){false}
        }
        // Only the physical request, not a foreground/scan/card receipt. Keep all logging out of STOP/account locks.
        if(sent)runCatching{Logger.i("FIXED_HOME","run="+run+" phase=official_ana_launch_requested source="+source)}
        return sent
    }
    /** No stored labels or identifiers. Only a single fully focused, non-SDK/native window can be considered. */
    fun landing(svc:AutoAccessibilityService):Int?=nativeShape(svc,false)
    fun quickWindow(svc:AutoAccessibilityService,w:Int):Boolean=AutoAccessibilityService.instance===svc&&awake(svc)&&
        AutoAccessibilityService.foregroundStamp==Triple(VisibleDailyCounter.HOME,StartupPolicy.ANA,w)&&
        svc.rootInActiveWindow?.let{it.windowId==w&&it.packageName?.toString()==StartupPolicy.ANA}==true
    fun navigationFrame(svc:AutoAccessibilityService)=landing(svc)?:nativeShape(svc,false,true)
    fun nativeShape(svc:AutoAccessibilityService,sheet:Boolean,list:Boolean=false):Int?{
        if(!awake(svc)||AutoAccessibilityService.instance!==svc)return null
        val root=svc.rootInActiveWindow?:return null;val w=root.windowId
        val stamp=AutoAccessibilityService.foregroundStamp
        if(w<0||stamp.first!=VisibleDailyCounter.HOME||stamp.second!=StartupPolicy.ANA||stamp.third!=w)return null
        fun one()=svc.windows.filter{it.isActive||it.isFocused}.let{it.size==1&&it[0].id==w&&it[0].isActive&&it[0].isFocused&&it[0].type==AccessibilityWindowInfo.TYPE_APPLICATION}
        if(!one()||!root.refresh())return null
        val labels=ArrayList<String>();val ids=HashSet<String>();var count=0;var editable=false;val ui=Ui(svc)
        fun visit(n:android.view.accessibility.AccessibilityNodeInfo,depth:Int):Boolean{
            if(++count>1200||depth>40||n.windowId!=w)return false
            if(!n.isVisibleToUser)return true
            if(n.packageName?.toString()!=StartupPolicy.ANA||!NativeDailyRewardHandoff.nativeViewClass(n.className))return false
            labels+=ui.label(n);n.viewIdResourceName?.let{ids+=it};editable=editable||n.isEditable
            for(i in 0 until n.childCount)if(!visit(n.getChild(i)?:return false,depth+1))return false
            return true
        }
        val complete=visit(root,0)
        val frame=RiskFrame(StartupPolicy.ANA,false,labels,ids,editable)
        val ok=complete&&if(list)
            !editable&&AccountRiskPolicy.detect(frame)==null&&!AdSignals.receipt(labels)&&!AdSignals.error(labels)&&
                !StartupPolicy.loginContext(StartupPolicy.ANA,labels)&&ids.none{it=="android:id/message"||it.endsWith("/design_bottom_sheet")||
                it.endsWith("/image_close")||it.endsWith("/loadingImage")||it.endsWith("/button_ok")}&&StartupPolicy.ANA+":id/list" in ids&&
                ("参加可能" in labels||"明日" in labels)
        else if(!sheet)ids.none{it.endsWith("/design_bottom_sheet")||it=="android:id/message"}&&HomeNavigationPolicy.nativeHome(StartupPolicy.ANA,labels)&&
            NativeDailyRewardHandoff.landing(stamp.first,true,frame).normalLanding
        else !editable&&AccountRiskPolicy.detect(frame)==null&&!AdSignals.receipt(labels)&&!AdSignals.error(labels)&&
            !StartupPolicy.loginContext(StartupPolicy.ANA,labels)&&setOf("design_bottom_sheet","text_name","text_date").all{key->StartupPolicy.ANA+":id/"+key in ids}

        return w.takeIf{ok&&one()&&AutoAccessibilityService.foregroundStamp==stamp&&svc.rootInActiveWindow?.windowId==w}
    }
    suspend fun verify(svc:AutoAccessibilityService,live:()->Boolean):Int?{
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){ManualTomorrowPolicy.observedWindow({live()&&awake(svc)},{
            try{
                if(svc.rootInActiveWindow?.packageName?.toString()==svc.packageName)ManualTomorrowPolicy.Frame.TuffyTransition
                else landing(svc)?.let{ManualTomorrowPolicy.Frame.Native(it)}?:ManualTomorrowPolicy.Frame.Unsafe
            }catch(e:SecurityException){ManualTomorrowPolicy.Frame.Unsafe}catch(e:IllegalStateException){ManualTomorrowPolicy.Frame.Unsafe}
        },{delay(250)})}
    }
}
