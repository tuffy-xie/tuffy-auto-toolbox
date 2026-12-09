package com.anapocket.auto

import android.os.Bundle
import android.os.SystemClock
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.*

/** Non-exported. No Intent data/extras can create authorization. The visiting proof is deliberately not restored. */
class ManualTomorrowActivity:AppCompatActivity(){
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var visit:ManualTomorrowPolicy.Visit?=null
    private var busy=false
    private var shown=false
    private var userApproval:ManualTomorrowPolicy.Visit?=null
    override fun onWindowFocusChanged(focus:Boolean){super.onWindowFocusChanged(focus);if(focus&&shown){val a=userApproval;userApproval=null;if(a!=null)confirm(a)}}
    private lateinit var status:TextView
    private lateinit var first:Button
    private lateinit var second:Button
    private fun buttons(){first.isEnabled=!busy;second.isEnabled=!busy&&visit!=null}
    private fun front()=shown&&hasWindowFocus()&&!isFinishing&&!isDestroyed&&ManualTomorrow.awake(this)
    private fun say(s:String){status.text=s;buttons()}
    override fun onCreate(b:Bundle?){super.onCreate(b)
        val box=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(32,40,32,24)}
        val date=TokyoDate.of()
        status=TextView(this).apply{text="目标："+TomorrowReservePolicy.target(date)+"（日本时间明日）。先打开 ANA，只核对画面。请本人核实当前仍为本日原预约账号，再返回此页。不会显示或保存账号。"}
        first=Button(this).apply{text="1. 打开 ANA，仅核对";setOnClickListener{inspect()}}
        second=Button(this).apply{text="2. 本人确认并继续明日预约";setOnClickListener{ask()}}
        box.addView(status);box.addView(first);box.addView(second);setContentView(box);buttons()
    }
    override fun onResume(){super.onResume();shown=true;buttons()}
    override fun onPause(){shown=false;userApproval=null;super.onPause()}
    override fun onDestroy(){scope.cancel();super.onDestroy()}
    private fun inspect(){
        if(!front()||busy)return
        busy=true;visit=null;say("核对原预约、时间及设备占用…")
        val svc=AutoAccessibilityService.instance
        scope.launch{
            try{
                val read=withContext(Dispatchers.IO){ManualTomorrow.read(this@ManualTomorrowActivity,svc)}
                val snap=read.context
                if(svc==null||snap==null||!front()||AutoAccessibilityService.instance!==svc){say("未开始："+read.reason);return@launch}
                val start=SystemClock.elapsedRealtime()
                val ok=svc.manualVisitOpen(this@ManualTomorrowActivity){front()&&ManualTomorrowPolicy.timely(start,SystemClock.elapsedRealtime())}
                if(!ok){say("未开始：前台或使用权变化");return@launch}
                val w=ManualTomorrow.verify(svc){AutoAccessibilityService.instance===svc&&!AutoAccessibilityService.isRunning&&
                    CheckinRuntime.ownership.owner()==null&&CheckinRuntime.activeApp==null&&AccountSafetyStore.pending(svc)==null}
                if(w==null){say("未确认 ANA 原生首页。没有接卡，也不会关闭旧广告。");return@launch}
                visit=ManualTomorrowPolicy.Visit(snap,svc,start,w)
                Logger.i("TM_MANUAL","native_visit_verified day="+snap.src.day+" target="+snap.src.target+" no_business_action")
                say("已看到 ANA 原生首页。本人确认账号无误后，返回点第二步；两分钟后失效。")
            }catch(e:CancellationException){throw e}catch(e:Exception){say("未开始：本地核对不可用")}
            finally{busy=false;buttons()}
        }
    }
    private fun ask(){
        val v=visit?:return
        if(!front()||busy||!ManualTomorrowPolicy.timely(v.started,SystemClock.elapsedRealtime())){visit=null;say("核对已过期，请从第一步开始。");return}
        AlertDialog.Builder(this).setTitle("需要本人核对")
            .setMessage("我已亲自在 ANA 确认当前是本日原预约账号。只继续 "+v.snapshot.src.target+" 的出行预约；只处理已开放分类；仍锁的分类留待核对，不重播结果不明的广告。")
            .setNegativeButton("不确定，不启动",null).setPositiveButton("是，我本人已确认"){_,_->userApproval=v;if(hasWindowFocus()){userApproval=null;confirm(v)}}.show()
    }
    private fun confirm(v:ManualTomorrowPolicy.Visit){
        if(!front()||busy||visit!==v)return
        visit=null;busy=true;say("正在检查本次准入…")
        val svc=AutoAccessibilityService.instance
        scope.launch{
            try{
                val read=withContext(Dispatchers.IO){ManualTomorrow.read(this@ManualTomorrowActivity,svc)}
                if(svc==null||!front()||!ManualTomorrowPolicy.readyForReturn(v,read.context,svc,SystemClock.elapsedRealtime(),true)){say("未启动："+read.reason+"；请重新核对。");return@launch}
                if(!svc.manualVisitOpen(this@ManualTomorrowActivity){front()&&ManualTomorrowPolicy.timely(v.started,SystemClock.elapsedRealtime())}){
                    say("未启动：无法返回原生首页");return@launch}
                val w=ManualTomorrow.verify(svc){AutoAccessibilityService.instance===svc&&!AutoAccessibilityService.isRunning&&CheckinRuntime.ownership.owner()==null&&
                    CheckinRuntime.activeApp==null&&AccountSafetyStore.pending(svc)==null&&ManualTomorrowPolicy.timely(v.started,SystemClock.elapsedRealtime())}
                if(w==null){say("未启动：ANA 前台未通过复查");return@launch}
                val fresh=withContext(Dispatchers.IO){ManualTomorrow.read(this@ManualTomorrowActivity,svc)}
                val ok=ManualTomorrowPolicy.confirm(v,fresh.context,svc,SystemClock.elapsedRealtime(),true,w)&&svc.startManualTomorrow(v,w)
                say(if(ok)"已受理：会在 ANA 再核现场后才开始。未核实不会接卡。" else "未启动：现场或使用权已有变化。")
            }catch(e:CancellationException){throw e}catch(e:Exception){say("未启动：现场无法核对")}
            finally{busy=false;buttons()}
        }
    }
}
