package com.anapocket.auto

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.delay
import org.json.JSONObject

/** Emulator check of other phones against the stand-in apps of :phonestub. It refuses to touch the real ones. */
object PhoneCheck {
    private fun stub(ctx:Context,pkg:String)=runCatching{ctx.packageManager.getPackageInfo(pkg,0).versionName=="1"&&
        ctx.packageManager.getLaunchIntentForPackage(pkg)?.component?.className=="com.tuffy.phonestub.LauncherActivity"}.getOrDefault(false)
    suspend fun run(svc:AutoAccessibilityService){
        val m=svc.resources.displayMetrics
        val out=JSONObject().put("android",android.os.Build.VERSION.SDK_INT).put("width",m.widthPixels).put("height",m.heightPixels)
            .put("density",m.density.toDouble()).put("language",svc.resources.configuration.locales[0].toLanguageTag())
        val failures=org.json.JSONArray()
        fun expect(name:String,ok:Boolean){out.put(name,ok);if(!ok)failures.put(name)}
        try{
            check(stub(svc,StartupPolicy.ANA)&&stub(svc,CheckinApp.STEAK.pkg)){"stand_in_apps_required"}
            check(!PhoneSystem.miuiRecents(svc)){"not_for_xiaomi"}
            close(svc,out,::expect);checkin(svc,out,::expect)
        }catch(t:Throwable){failures.put(t.toString().take(300))}
        out.put("failures",failures).put("ok",failures.length()==0)
        java.io.File(svc.filesDir,"phone_check.json").writeText(out.toString(2))
        Logger.i("PHONE_CHECK",out.toString())
    }
    private suspend fun session(ui:Ui):String {
        repeat(40){delay(300);ui.refreshCache()
            if(ui.currentPackage()==StartupPolicy.ANA)ui.foregroundNodes().firstNotNullOfOrNull{it.contentDescription?.toString()?.takeIf{d->d.startsWith("session ")}}?.let{return it}}
        return ""
    }
    private suspend fun close(svc:AutoAccessibilityService,out:JSONObject,expect:(String,Boolean)->Unit){
        val ui=Ui(svc);val run=AutoAccessibilityService.currentRunId;val date=TokyoDate.of()
        ui.launchApp(StartupPolicy.ANA);val first=session(ui);expect("ana_opened",first.isNotBlank())
        val token=checkNotNull(CheckinRuntime.ownership.acquire("ANA",run,SystemClock.elapsedRealtime(),Long.MAX_VALUE,false)){"owner_busy"}
        try{
            ui.home();delay(1500)
            expect("existing_task_brought_back",AdTaskReturn.restore(svc,date,run)&&session(ui)==first)
            // The task is gone but the app was never stopped: opening it again must not pass for the old page.
            var gone=ui.find(listOf("SENDAI"));for(i in 0 until 20){if(gone!=null)break;delay(300);ui.refreshCache();gone=ui.find(listOf("SENDAI"))}
            expect("task_closed_by_itself",gone!=null&&ui.click(gone));delay(1500);ui.home();delay(1500)
            expect("closed_task_is_not_called_restored",!PhoneSystem.stopped(svc,StartupPolicy.ANA)&&!AdTaskReturn.restore(svc,date,run))
            out.put("windows",AutoAccessibilityService.anaWindowIds.joinToString()+" launch_page_event="+(SystemClock.elapsedRealtime()-AutoAccessibilityService.anaLaunchPageAt))
            session(ui)
            val closed=ManagedAppCleanup.run(svc,StartupPolicy.ANA,{true})
            out.put("close",closed)
            expect("app_stopped_by_system",PhoneSystem.stopped(svc,StartupPolicy.ANA)&&closed.optBoolean("recentTaskRemoved"))
            expect("returned_home",closed.optBoolean("returnedHome"))
            expect("stopped_app_is_not_called_restored",!AdTaskReturn.restore(svc,date,run))
            ui.launchApp(StartupPolicy.ANA);val second=session(ui)
            expect("reopened_as_new",second.isNotBlank()&&second!=first)
            val end=ManagedAppCleanup.clearOthers(svc,StartupPolicy.ANA,{true})
            out.put("end",end);expect("closed_at_the_end",PhoneSystem.stopped(svc,StartupPolicy.ANA))
        }finally{CheckinRuntime.ownership.release(token)}
    }
    private suspend fun checkin(svc:AutoAccessibilityService,out:JSONObject,expect:(String,Boolean)->Unit){
        val now=SystemClock.elapsedRealtime()
        val token=checkNotNull(CheckinRuntime.ownership.acquire(CheckinApp.STEAK.name,"CI_PHONE_CHECK",now,now+300_000,false)){"owner_busy"}
        val ui=CheckinUi(svc,CheckinApp.STEAK,token,TokyoDate.of(),true)
        try{
            ui.launch();delay(2500)
            val f=ui.frame();out.put("read",f.lines.joinToString("|"){it.text+"@"+it.x+","+it.y}).put("ruleWidth",ui.screenWidth).put("ruleHeight",ui.screenHeight)
            // Rules see 2 px per dp whatever the screen: the first word's centre is 12+70 dp from the left.
            val tokyo=f.lines.firstOrNull{it.text.contains("TOKYO")}
            expect("positions_in_rule_units",tokyo!=null&&kotlin.math.abs(tokyo.x-164)<=10)
            for((word,done) in listOf("TOKYO" to "APPLE","OSAKA" to "LEMON","KOBE" to "MELON")){
                val now2=ui.frame();val line=now2.lines.firstOrNull{it.text.contains(word)}
                val sent=line!=null&&ui.click(now2,line);delay(600)
                expect("tap_"+word.lowercase(),sent&&ui.nativeText().contains(done))
            }
            val native=ui.nativeLabel("APPLE");val seen=ui.frame().lines.firstOrNull{it.text.contains("APPLE")}
            expect("control_and_picture_agree",native!=null&&seen!=null&&kotlin.math.abs(native.x-seen.x)<=10&&kotlin.math.abs(native.y-seen.y)<=10)
            var found:CheckinLine?=null
            for(i in 0 until 8){ui.swipe((ui.screenHeight*.72).toInt(),(ui.screenHeight*.42).toInt(),900);val p=ui.frame();found=p.lines.firstOrNull{it.text.contains("SAPPORO")}
                if(found!=null){ui.click(p,found);delay(600);break}}
            expect("scrolled_and_tapped",found!=null&&ui.nativeText().contains("GRAPE"))
        }finally{CheckinRuntime.ownership.release(token)}
    }
}
