package com.anapocket.auto

import android.app.Activity
import android.app.KeyguardManager
import android.content.*
import android.os.*
import android.view.WindowManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** RAM only: a positively observed, accepted Tuffy lock on a neutral screen. Lost on reconnect, screen-on,
 * external activity, expiry or cancellation. A lock proof file is intentionally not an unlock credential. */
internal object FixedSweepWake{
    private var generation=0L
    private val chain=FixedSweepSleepChain()
    internal data class Mark(val svc:AutoAccessibilityService,val run:String,val gen:Long,val launcher:Boolean,val day:String)
    private var candidate:Mark?=null
    private var confirmed:Mark?=null
    private data class Session(val svc:AutoAccessibilityService,val id:String,val expires:Long,val live:()->Boolean,var requested:Boolean=false,var dismissed:Boolean=false)
    @Volatile private var session:Session?=null
    @Volatile private var current:FixedSweepWakeActivity?=null
    private var registration:Pair<AutoAccessibilityService,BroadcastReceiver>?=null
    @Synchronized fun bind(s:AutoAccessibilityService){
        registration?.first?.let{unbind(it)};clearPermit()
        val r=object:BroadcastReceiver(){override fun onReceive(c:Context,i:Intent){
            FixedPlainScene.clear()
            if(i.action==Intent.ACTION_SCREEN_OFF)observeSleep(s) else if(i.action==Intent.ACTION_SCREEN_ON||i.action==Intent.ACTION_USER_PRESENT)clearPermit()
        }}
        try{val filter=IntentFilter(Intent.ACTION_SCREEN_ON).apply{addAction(Intent.ACTION_USER_PRESENT);addAction(Intent.ACTION_SCREEN_OFF)}
            if(Build.VERSION.SDK_INT>=33)s.registerReceiver(r,filter,Context.RECEIVER_NOT_EXPORTED) else s.registerReceiver(r,filter)
            registration=s to r
        }catch(e:RuntimeException){clearPermit()}
    }
    @Synchronized fun unbind(s:AutoAccessibilityService){
        registration?.let{if(it.first===s){runCatching{s.unregisterReceiver(it.second)};registration=null;clearPermit()}}
        session?.takeIf{it.svc===s}?.let{close(it.id)}
    }
    @Synchronized private fun clearPermit(){generation++;candidate=null;confirmed=null;chain.invalidate()}
    @Synchronized fun event(s:AutoAccessibilityService,pkg:String){
        if(pkg!="com.android.systemui"&&pkg!=StartupPolicy.ANA&&pkg!=s.packageName)chain.invalidate()
        val m=(confirmed?:candidate)?:return
        if(m.svc!==s||pkg=="com.android.systemui")return
        // A new app window between observing the source and finishing its lock invalidates this episode.
        clearPermit()
    }
    @Synchronized fun changed(s:AutoAccessibilityService,pkg:String){
        if(registration?.first===s&&chain.watching()){
            val off=!(s.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
            if(!(off&&pkg=="com.android.systemui"))chain.invalidate()
        }
    }
    @Synchronized fun watchEnd(s:AutoAccessibilityService,run:String,allowed:Boolean){
        if(registration?.first!==s||AutoAccessibilityService.currentRunId!=run||!allowed||!nonsecure(s)){chain.invalidate();return}
        val home=FixedSweepExecution.trustedLauncher(s)
        chain.watch(run,TokyoDate.of(),SystemClock.elapsedRealtime(),home,home||ManualTomorrow.navigationFrame(s)!=null)
    }
    @Synchronized private fun observeSleep(s:AutoAccessibilityService){
        val w=chain.ticket(TokyoDate.of(),SystemClock.elapsedRealtime())?:return
        fun asleep()=!(s.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive&&
            (s.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked
        val start=SystemClock.elapsedRealtime();val stable=LockScreenConfirmation()
        val h=Handler(Looper.getMainLooper())
        val poll=object:Runnable{override fun run(){synchronized(this@FixedSweepWake){
            val n=SystemClock.elapsedRealtime();val day=TokyoDate.of()
            val free=registration?.first===s&&AutoAccessibilityService.instance===s&&!AutoAccessibilityService.isRunning&&
                CheckinRuntime.ownership.owner()==null&&CheckinRuntime.activeApp==null&&AccountSafetyStore.safeEpoch(s)!=null
            if(chain.ticket(day,n)!==w||!free||!nonsecure(s)||n-start>10_000)return
            if((s.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive)return
            if(chain.confirm(w,day,n,false,stable.observe(n,true,asleep()),true)){
                clearPermit();confirmed=Mark(s,w.run,generation,w.home,w.day)
            }else h.postDelayed(this,250)
        }}}
        h.post(poll)
    }
    fun before(s:AutoAccessibilityService,run:String):Mark?{
        if(AutoAccessibilityService.currentRunId!=run||!ManualTomorrow.awake(s)||AutoAccessibilityService.stopRequested||
            AccountSafetyStore.safeEpoch(s)==null)return null
        val km=s.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if(km.isDeviceSecure||km.isKeyguardSecure)return null
        val home=FixedSweepExecution.trustedLauncher(s)
        if(!home&&ManualTomorrow.navigationFrame(s)==null)return null
        return synchronized(this){
            if(registration?.first!==s)return@synchronized null
            clearPermit();Mark(s,run,generation,home,TokyoDate.of()).also{candidate=it}
        }
    }
    @Synchronized fun after(m:Mark?,accepted:Boolean,verified:Boolean){
        if(m==null||candidate!==m)return
        candidate=null
        if(accepted&&verified&&generation==m.gen&&AutoAccessibilityService.instance===m.svc&&!AutoAccessibilityService.stopRequested&&
            AutoAccessibilityService.currentRunId==m.run)confirmed=m
    }
    private fun nonsecure(c:Context)=(c.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).let{!it.isDeviceSecure&&!it.isKeyguardSecure}
    @Synchronized private fun close(id:String){
        if(session?.id!=id)return;val a=current;session=null;current=null
        if(a!=null)Handler(Looper.getMainLooper()).post{if(!a.isFinishing)a.finish()}
    }
    suspend fun wake(s:AutoAccessibilityService,live:()->Boolean):String?{
        if(ManualTomorrow.awake(s))return null
        if(!nonsecure(s))return "credential_locked"
        val id=java.util.UUID.randomUUID().toString()
        val m=synchronized(this){
            val m=confirmed
            if(session!=null||m==null||m.svc!==s||m.gen!=generation||m.day!=TokyoDate.of()||!live())return@synchronized null
            // A screen already turned on is not a known sleeping episode; do not dismiss it.
            if((s.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive)return@synchronized null
            clearPermit();session=Session(s,id,SystemClock.elapsedRealtime()+10_000,live);m
        }?:return "sleep_source_unverified"
        return try{
            val ok=withTimeoutOrNull(10_000){
                if(!live()||!nonsecure(s))return@withTimeoutOrNull false
                s.startActivity(Intent(s,FixedSweepWakeActivity::class.java).putExtra("episode",id)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
                while(live()&&nonsecure(s)&&session?.let{it.id==id&&!it.dismissed}==true)delay(150)
                val allowed=session?.let{it.id==id&&it.dismissed}==true&&ManualTomorrow.awake(s)
                if(!allowed)return@withTimeoutOrNull false
                close(id)
                repeat(12){if(!live())return@withTimeoutOrNull false
                    val ok=if(m.launcher)FixedSweepExecution.trustedLauncher(s) else ManualTomorrow.navigationFrame(s)!=null
                    if(ok)return@withTimeoutOrNull true
                    delay(150)}
                false
            }==true
            if(ok){synchronized(this){AutoAccessibilityService.currentRunId?.let{chain.woke(it)}};null} else "ordinary_wake_or_restored_scene_unverified"
        }finally{close(id)}
    }
    @Synchronized fun attach(a:FixedSweepWakeActivity,id:String):Boolean{
        val q=session?:return false
        if(q.id!=id||SystemClock.elapsedRealtime()>=q.expires||!q.live()||!nonsecure(a)||current!=null)return false
        current=a;return true
    }
    @Synchronized fun request(a:FixedSweepWakeActivity,id:String){
        val q=session?:return;if(q.id!=id||current!==a||q.requested||SystemClock.elapsedRealtime()>=q.expires||!q.live()||!nonsecure(a)){a.finish();return}
        q.requested=true
        (a.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).requestDismissKeyguard(a,object:KeyguardManager.KeyguardDismissCallback(){
            override fun onDismissSucceeded(){synchronized(this@FixedSweepWake){if(session===q&&current===a&&q.live()&&nonsecure(a))q.dismissed=true else a.finish()}}
            override fun onDismissCancelled(){close(id)}
            override fun onDismissError(){close(id)}
        })
    }
}
class FixedSweepWakeActivity:Activity(){
    private val id get()=intent.getStringExtra("episode").orEmpty()
    private var requested=false
    override fun onCreate(saved:Bundle?){
        super.onCreate(saved)
        if(!FixedSweepWake.attach(this,id)){finish();return}
        setShowWhenLocked(true);setTurnScreenOn(true);window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        Handler(Looper.getMainLooper()).postDelayed({if(!isFinishing)finish()},10_000)
    }
    override fun onWindowFocusChanged(focus:Boolean){super.onWindowFocusChanged(focus)
        if(focus&&!requested){requested=true;FixedSweepWake.request(this,id)}}
}
