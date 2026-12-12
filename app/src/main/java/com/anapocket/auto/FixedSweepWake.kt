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
    private val process=java.util.UUID.randomUUID().toString().take(8)
    @Volatile private var lastExternal=false
    @Volatile private var homePkg:String?=null
    @Volatile private var changes=0L
    private var lastRequestedRun:String?=null
    private fun note(id:String,stage:String){Logger.i("FIXED_SLEEP","process="+process+" episode="+id.take(8)+" "+stage)}
    private fun classify(pkg:String,s:AutoAccessibilityService){
        when{pkg.isBlank()||pkg=="com.android.systemui"->Unit
            pkg==s.packageName||pkg==StartupPolicy.ANA||homePkg!=null&&pkg==homePkg->lastExternal=false
            else->lastExternal=true}
    }
    @Synchronized fun clicked(s:AutoAccessibilityService){
        if(registration?.first!==s)return
        changes++;session?.let{note(it.id,"unexpected_input_aborted");close(it.id)}
    }
    private val chain=FixedSweepSleepChain()
    internal data class Mark(val svc:AutoAccessibilityService,val run:String,val gen:Long,val launcher:Boolean,val day:String,val trace:String=java.util.UUID.randomUUID().toString().take(8))
    private var candidate:Mark?=null
    private var confirmed:Mark?=null
    private data class Session(val svc:AutoAccessibilityService,val id:String,val expires:Long,val live:()->Boolean,val episode:OrdinaryWakeEpisode,var requested:Boolean=false,var dismissed:Boolean=false)
    @Volatile private var session:Session?=null
    @Volatile private var current:FixedSweepWakeActivity?=null
    @Volatile private var retiring:FixedSweepWakeActivity?=null
    private var registration:Pair<AutoAccessibilityService,BroadcastReceiver>?=null
    @Synchronized fun bind(s:AutoAccessibilityService){
        registration?.first?.let{unbind(it)};clearPermit()
        homePkg=runCatching{s.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.takeIf{it.packageName!="android"}?.packageName}.getOrNull()
        lastExternal=false;classify(s.rootInActiveWindow?.packageName?.toString().orEmpty(),s)
        val r=object:BroadcastReceiver(){override fun onReceive(c:Context,i:Intent){
            FixedPlainScene.clear()
            signal(i.action)
            if(i.action==Intent.ACTION_SCREEN_OFF)observeSleep(s) else if(i.action==Intent.ACTION_SCREEN_ON||i.action==Intent.ACTION_USER_PRESENT)clearPermit("screen_or_user_present")
        }}
        try{val filter=IntentFilter(Intent.ACTION_SCREEN_ON).apply{addAction(Intent.ACTION_USER_PRESENT);addAction(Intent.ACTION_SCREEN_OFF)}
            if(Build.VERSION.SDK_INT>=33)s.registerReceiver(r,filter,Context.RECEIVER_NOT_EXPORTED) else s.registerReceiver(r,filter)
            registration=s to r
        }catch(e:RuntimeException){clearPermit()}
    }
    @Synchronized private fun signal(action:String?){
        val q=session?:return
        if(action !in setOf(Intent.ACTION_SCREEN_OFF,Intent.ACTION_SCREEN_ON,Intent.ACTION_USER_PRESENT))return
        val none=!q.episode.initiallyLocked&&nonsecure(q.svc)&&normalProfile(q.svc)&&
            !(q.svc.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked
        val ok=q.episode.screen(action!=Intent.ACTION_SCREEN_OFF,action==Intent.ACTION_USER_PRESENT,none)
        if(!ok){changes++;note(q.id,"unexpected_screen_transition");close(q.id)}
        else if(action==Intent.ACTION_SCREEN_ON)current?.let{a->Handler(Looper.getMainLooper()).post{if(current===a&&a.hasWindowFocus())request(a,q.id)}}
    }
    @Synchronized fun activityInput(a:FixedSweepWakeActivity,id:String){
        val q=session?:return;if(q.id==id&&(current===a||retiring===a)){changes++;q.episode.cancel();note(q.id,"activity_user_input");close(q.id)}
    }
    @Synchronized fun gone(a:FixedSweepWakeActivity,id:String){if(retiring===a)retiring=null;if(current===a&&session?.id==id){changes++;close(id)}}
    @Synchronized fun unbind(s:AutoAccessibilityService){
        registration?.let{if(it.first===s){runCatching{s.unregisterReceiver(it.second)};registration=null;clearPermit("service_disconnected")}}
        session?.takeIf{it.svc===s}?.let{close(it.id)}
    }
    @Synchronized private fun clearPermit(why:String="generation_changed"){
        (confirmed?:candidate)?.let{note(it.trace,"ram_chain_closed="+why)}
        generation++;candidate=null;confirmed=null;chain.invalidate()
    }
    @Synchronized fun event(s:AutoAccessibilityService,pkg:String){
        classify(pkg,s)
        if(lastExternal){changes++;session?.let{note(it.id,"external_window_aborted");close(it.id)}}
        if(pkg!="com.android.systemui"&&pkg!=StartupPolicy.ANA&&pkg!=s.packageName)chain.invalidate()
        val m=(confirmed?:candidate)?:return
        if(m.svc!==s||pkg=="com.android.systemui")return
        // A new app window between observing the source and finishing its lock invalidates this episode.
        clearPermit("new_window")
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
    fun before(s:AutoAccessibilityService,run:String,trace:String=java.util.UUID.randomUUID().toString().take(8)):Mark?{
        if(AutoAccessibilityService.currentRunId!=run||!ManualTomorrow.awake(s)||AutoAccessibilityService.stopRequested||
            AccountSafetyStore.safeEpoch(s)==null)return null
        val km=s.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if(km.isDeviceSecure||km.isKeyguardSecure)return null
        val home=FixedSweepExecution.trustedLauncher(s)
        if(!home&&ManualTomorrow.navigationFrame(s)==null){note(trace,"lock_before=no_neutral_source");return null}
        return synchronized(this){
            if(registration?.first!==s)return@synchronized null
            clearPermit();Mark(s,run,generation,home,TokyoDate.of(),trace).also{candidate=it;note(trace,"lock_before="+if(home)"home" else "ana")}
        }
    }
    @Synchronized fun after(m:Mark?,accepted:Boolean,verified:Boolean){
        if(m==null||candidate!==m)return
        candidate=null
        if(accepted&&verified&&generation==m.gen&&AutoAccessibilityService.instance===m.svc&&!AutoAccessibilityService.stopRequested&&
            AutoAccessibilityService.currentRunId==m.run){confirmed=m;note(m.trace,"ram_permit_issued")}
    }
    private fun normalProfile(c:Context)=(c.getSystemService(Context.USER_SERVICE) as UserManager).let{it.isUserUnlocked&&!it.isManagedProfile}
    private fun nonsecure(c:Context)=(c.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).let{!it.isDeviceSecure&&!it.isKeyguardSecure&&!it.isDeviceLocked}
    @Synchronized private fun finishOnly(id:String):Boolean{
        val q=session?:return false
        if(q.id!=id||!q.live()||!q.episode.restoring())return false
        val a=current?:return false;current=null;retiring=a;Handler(Looper.getMainLooper()).post{if(!a.isFinishing)a.finish()}
        return true
    }
    @Synchronized private fun close(id:String){
        if(session?.id!=id)return;val a=current;session=null;current=null
        if(a!=null)Handler(Looper.getMainLooper()).post{if(!a.isFinishing)a.finish()}
    }
    suspend fun wake(s:AutoAccessibilityService,live:()->Boolean,quick:()->Boolean=live,rail:FixedSweepPlan.Rail?=null):String?{
        if(ManualTomorrow.awake(s))return null
        if(!nonsecure(s))return "credential_locked"
        if(!normalProfile(s))return "profile_locked_or_managed"
        val id=java.util.UUID.randomUUID().toString()
        val startChanges=changes;val run=AutoAccessibilityService.currentRunId
        val risk=AccountSafetyStore.changeSerial
        if(lastExternal||AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)||CheckinRuntime.hasPending(s)||AccountSafetyStore.safeEpoch(s)==null)return "sleep_busy_or_non_neutral"
        if(!live())return "sleep_owner_lost"
        fun valid()=quick()&&changes==startChanges&&!lastExternal&&AccountSafetyStore.changeSerial==risk&&AutoAccessibilityService.instance===s&&
            run!=null&&AutoAccessibilityService.currentRunId==run&&CheckinRuntime.ownership.owner()?.run==run&&CheckinRuntime.activeApp==null&&!AutoAccessibilityService.stopRequested
        val m=synchronized(this){
            val m=confirmed
            if(run!=null&&lastRequestedRun==run)return "ordinary_wake_already_requested"
            val cause=OrdinarySlotWake.admit(OrdinarySlotWake.Facts(
                valid()&&run!=null&&CheckinRuntime.ownership.owner()?.run==run&&AutoAccessibilityService.instance===s,
                session!=null||CheckinRuntime.activeApp!=null||!valid(),
                (s.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive,!nonsecure(s),
                (s.getSystemService(Context.USER_SERVICE) as UserManager).isUserUnlocked,
                (s.getSystemService(Context.USER_SERVICE) as UserManager).isManagedProfile))
            if(cause!=OrdinarySlotWake.Why.OK){Logger.i("FIXED_SLEEP","request_refused reason="+cause.name);return "sleep_source_unverified:"+cause.name}
            lastRequestedRun=run
            val saved=m?.takeIf{it.svc===s&&it.gen==generation&&it.day==TokyoDate.of()}
            clearPermit();session=Session(s,id,SystemClock.elapsedRealtime()+10_000,{valid()&&normalProfile(s)&&nonsecure(s)},OrdinaryWakeEpisode((s.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked))
            saved
        }
        note(id,"run="+run+" standard_request prior_episode="+(m?.trace?:"none"))
        return try{
            val ok=withTimeoutOrNull(10_000){
                if(!valid()||!nonsecure(s)||!normalProfile(s)||session?.id!=id||
                    (s.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive)return@withTimeoutOrNull false
                note(id,"issued=ordinary_display_request");s.startActivity(Intent(s,FixedSweepWakeActivity::class.java).putExtra("episode",id)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS))
                while(valid()&&nonsecure(s)&&session?.let{it.id==id&&!it.dismissed}==true)delay(150)
                val allowed=session?.let{it.id==id&&it.dismissed}==true&&ManualTomorrow.awake(s)
                if(!allowed)return@withTimeoutOrNull false
                if(!finishOnly(id))return@withTimeoutOrNull false
                note(id,"own_window_finish_requested")
                val today=rail==FixedSweepPlan.Rail.TODAY
                fun restoring()=valid()&&session?.let{it.id==id&&it.episode.phase==OrdinaryWakeEpisode.Phase.RESTORING&&
                    (!today||SystemClock.elapsedRealtime()<it.expires)}==true&&nonsecure(s)&&normalProfile(s)&&ManualTomorrow.awake(s)
                val restored=FixedRestoreSamples.read(
                    today=today, live=::restoring, sequence={s.fixedEventSeq.get()},
                    handingOff={
                        val root=s.rootInActiveWindow
                        root==null||root.packageName?.toString()==s.packageName&&
                            AutoAccessibilityService.foregroundStamp==Triple(FixedSweepWakeActivity::class.java.name,s.packageName,root.windowId)
                    },
                    native={GridOriginalFront.shape(s)},home={FixedHomeProbe.observe(s)},
                    homeCurrent={FixedHomeProbe.edge(s,it)==null},pause={delay(180)},
                    finalOwner={if(today)restoring() else valid()}
                )?:return@withTimeoutOrNull false
                if(restored.native!=null)note(id,"two_current_samples=ANA")
                else note(id,"two_current_samples=HOME source="+FixedHomeGate.source(checkNotNull(restored.home)))
                true
            }==true
            Logger.i("FIXED_SLEEP","episode="+id.take(8)+" restored_current_neutral="+ok)
            if(ok){if(m!=null)synchronized(this){AutoAccessibilityService.currentRunId?.let{chain.woke(it)}};null} else "ordinary_wake_or_restored_scene_unverified"
        }finally{close(id)}
    }
    @Synchronized fun attach(a:FixedSweepWakeActivity,id:String):Boolean{
        val q=session?:return false
        if(q.id!=id||SystemClock.elapsedRealtime()>=q.expires||!q.live()||!nonsecure(a)||!normalProfile(a)||current!=null||retiring!=null)return false
        val off=!(a.getSystemService(Context.POWER_SERVICE) as PowerManager).isInteractive
        if(!q.episode.display(off)){changes++;note(id,"activity_late_or_already_awake");close(id);return false}
        // Activity onCreate and broadcast callbacks serialize on the main Looper; don't leave a post between this gate and setTurnScreenOn.
        current=a;a.displayNow();return true
    }
    @Synchronized fun request(a:FixedSweepWakeActivity,id:String){
        val q=session?:return;if(q.id!=id||current!==a||SystemClock.elapsedRealtime()>=q.expires||!q.live()||!nonsecure(a)){a.finish();return}
        if(q.requested)return
        val km=a.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        val pm=a.getSystemService(Context.POWER_SERVICE) as PowerManager
        when(q.episode.focus(pm.isInteractive,km.isKeyguardLocked)){
            OrdinaryWakeEpisode.Phase.CONFIRMED->{q.requested=true;q.dismissed=true;note(id,"interactive_without_initial_keyguard");return}
            OrdinaryWakeEpisode.Phase.DISMISSING->q.requested=true
            OrdinaryWakeEpisode.Phase.CANCELLED->{changes++;close(id);return}
            else->return // onWindowFocus may precede our own expected screen-on; the broadcast retries this gate exactly once
        }
        Logger.i("FIXED_SLEEP","episode="+id.take(8)+" issued=platform_ordinary_keyguard")
        OrdinaryAndroidEntry.askSystemToDismiss(a,km,object:KeyguardManager.KeyguardDismissCallback(){
            override fun onDismissSucceeded(){synchronized(this@FixedSweepWake){if(session===q&&current===a&&q.live()&&nonsecure(a)&&q.episode.callback(true)){q.dismissed=true;note(id,"callback=ordinary_dismissed")} else a.finish()}}
            override fun onDismissCancelled(){note(id,"callback=cancelled");close(id)}
            override fun onDismissError(){note(id,"callback=error");close(id)}
        })
    }
}
class FixedSweepWakeActivity:Activity(){
    private val id get()=intent.getStringExtra("episode").orEmpty()
    override fun onCreate(saved:Bundle?){
        super.onCreate(saved)
        if(!FixedSweepWake.attach(this,id)){finish();return}
        Handler(Looper.getMainLooper()).postDelayed({if(!isFinishing)finish()},10_000)
    }
    internal fun displayNow(){OrdinaryAndroidEntry.showForOrdinaryWake(this);window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)}
    override fun onDestroy(){FixedSweepWake.gone(this,id);super.onDestroy()}
    override fun onUserInteraction(){super.onUserInteraction();FixedSweepWake.activityInput(this,id)}
    override fun onWindowFocusChanged(focus:Boolean){super.onWindowFocusChanged(focus)
        if(focus)FixedSweepWake.request(this,id)}
}
