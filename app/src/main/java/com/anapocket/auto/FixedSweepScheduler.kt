package com.anapocket.auto

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.AtomicFile
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*

/** Independent component/identity, including on a cold rollback to an APK that never declared this receiver.
 * No action from this path is ever sent to the old generic AlarmReceiver or the three check-ins. */
class FixedSweepReceiver:BroadcastReceiver(){
    override fun onReceive(c:Context,i:Intent){
        val entered=SystemClock.elapsedRealtime()
        val app=c.applicationContext
        val u=i.data
        if(i.action!=FixedSweepScheduler.ACTION||u?.scheme!="tuffy-fixed"||u.host!="v1"||u.pathSegments.size!=2)return
        val at=u.pathSegments[0].toLongOrNull()?:return
        val token=u.pathSegments[1];if(!FixedSweepScheduler.token.matches(token))return
        val pending=goAsync()
        TomorrowReceiveReceipt.startBounded(entered,7_000L,{pending.finish()},{
            FixedSweepScheduler.deliver(app,at,token,entered)
        })
    }
}
class FixedSweepRestoreReceiver:BroadcastReceiver(){
    override fun onReceive(c:Context,i:Intent){
        if(i.action !in setOf(Intent.ACTION_BOOT_COMPLETED,Intent.ACTION_MY_PACKAGE_REPLACED,Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,"android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"))return
        val pending=goAsync();val ended=java.util.concurrent.atomic.AtomicBoolean()
        val finish=Runnable{if(ended.compareAndSet(false,true))pending.finish()}
        val h=android.os.Handler(android.os.Looper.getMainLooper())
        h.postDelayed(finish,7_500)
        FixedSweepScheduler.refresh(c,restore=true,clockCorrected=i.action==Intent.ACTION_TIME_CHANGED).invokeOnCompletion{h.removeCallbacks(finish);finish.run()}
    }
}
internal object FixedSweepScheduler{
    const val ACTION="com.anapocket.auto.FIXED_SWEEP_V1"
    val token=Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val lock=Any()
    private val registered=mutableSetOf<Pair<Long,String>>()
    private fun intent(ctx:Context,at:Long,t:String)=Intent(ctx,FixedSweepReceiver::class.java)
        .setAction(ACTION).setData(Uri.parse("tuffy-fixed://v1/$at/$t"))
    fun config(s:RetrySettings):FixedSweepPlan.Config{
        val a=s.settings
        return FixedSweepPlan.Config(FixedSweepPlan.Anchor(a.hour*60+a.minute,a.enabled&&a.mode.today),
            FixedSweepPlan.Anchor(a.tomorrowHour*60+a.tomorrowMinute,a.enabled&&a.mode.tomorrow),
            DayReviewFacts.sha(DayReviewFacts.scope(a)+"|"+s.epoch+"|"+s.tomorrowEpoch+"|"+s.reviewEpoch+"|"+s.fixedEpoch+"|"+a.adEnabled))
    }
    private fun book(ctx:Context):FixedSweepBook{
        val f=AtomicFile(File(ctx.noBackupFilesDir,"fixed_sweep_slots_v1.json"))
        return FixedSweepBook({
            try{f.openRead().use{if(it.channel.size()>32768)throw java.io.IOException("bounds");it.readBytes().toString(Charsets.UTF_8)}}
            catch(e:java.io.FileNotFoundException){if(f.baseFile.exists()||File(f.baseFile.path+".bak").exists())throw e else null}
        },{s->val out=f.startWrite();try{out.write(s.toByteArray(Charsets.UTF_8));f.finishWrite(out)}catch(e:Exception){f.failWrite(out);throw e}
            // AtomicFile may log a rename failure without throwing.
            check(f.openRead().use{it.readBytes().contentEquals(s.toByteArray(Charsets.UTF_8))}){"arm_book_unverified"}
        },{UUID.randomUUID().toString()})
    }
    fun refresh(ctx:Context,restore:Boolean=false,clockCorrected:Boolean=false):Job{val app=ctx.applicationContext;return scope.launch{
        try{synchronized(lock){
            if(restore)registered.clear()
            val selected=Prefs.fixedSweepSelection(app)?:return@synchronized
            val cfg=config(selected);val now=System.currentTimeMillis();val am=app.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            book(app).refresh(cfg,now,arm@{a->
                if((a.slot.at to a.token) in registered)return@arm
                val pi=PendingIntent.getBroadcast(app,0,intent(app,a.slot.at,a.token),PendingIntent.FLAG_IMMUTABLE)
                // No shared UID idle quota taken from original 1001/1006.
                if(Build.VERSION.SDK_INT<31||am.canScheduleExactAlarms())am.setExact(AlarmManager.RTC_WAKEUP,a.slot.at,pi)
                else am.set(AlarmManager.RTC_WAKEUP,a.slot.at,pi)
                registered.add(a.slot.at to a.token)
            },{at,t->registered.remove(at to t);PendingIntent.getBroadcast(app,0,intent(app,at,t),PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)?.let{am.cancel(it);it.cancel()}},clockCorrected)
        }}catch(e:CancellationException){throw e}catch(e:Exception){Logger.w("FIXED_SWEEP","arm_unverified "+e.javaClass.simpleName)}
    }}
    fun deliver(c:Context,at:Long,t:String,entered:Long){
        try{
            val now=System.currentTimeMillis()
            Logger.i("FIXED_SWEEP","received due=$at actual=$now delayMs="+(now-at))
            val pair=synchronized(lock){
                val bk=book(c)
                if(!bk.everIssued(at,t)||!FixedSweepTrace.put(c,at,"SLOT","received"))return@synchronized null
                if(SystemClock.elapsedRealtime()-entered !in 0..5_500){FixedSweepTrace.put(c,at,"SLOT","blocked","delivery_timeout");return@synchronized null}
                val s=Prefs.fixedSweepSelection(c)?:return@synchronized null
                val slot=bk.consume(config(s),at,t,System.currentTimeMillis())?:run{FixedSweepTrace.put(c,at,"SLOT","blocked","duplicate_stale_or_outside_window");return@synchronized null}
                slot to s
            }
            if(pair==null){Logger.i("FIXED_SWEEP","due=$at stale_duplicate_or_unverified no_start");return}
            if(SystemClock.elapsedRealtime()-entered !in 0..5_500){FixedSweepTrace.put(c,at,"SLOT","blocked","post_claim_delivery_timeout");Logger.w("FIXED_SWEEP","due=$at delivery_timeout no_start");return}
            FixedSweepExecution.receive(c,pair.first,pair.second,entered)
        }catch(e:CancellationException){throw e}catch(e:Exception){Logger.w("FIXED_SWEEP","due=$at unavailable no_verified_start "+e.javaClass.simpleName)}
        finally{refresh(c)}
    }
}
