package com.anapocket.auto

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.launch

/**
 * 每日调度：AlarmManager 精确闹钟为主，WorkManager 周期任务兜底。
 * 另提供「调度自检」一次性闹钟，用于验证系统到点真的会执行（不依赖手动触发）。
 */
object Scheduler {
    private const val REQ_DAILY = 1001
    private const val REQ_SELFTEST = 1002
    private const val REQ_RETRY = 1003
    private const val REQ_ROUTINE_RETRY = 1005
    private const val BACKUP_WORK = "ana_backup_daily"

    private fun am(ctx: Context) = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    internal fun scheduleDailyBootstrap(ctx:Context){
        runCatching{AnaProcessRecovery.resumePending(ctx)}
        val st=Prefs.loadBlocking(ctx)
        schedule(ctx,st.hour,st.minute)
    }
    fun schedule(ctx: Context, afterBoot:Boolean=false) {
        val enteredAt=android.os.SystemClock.elapsedRealtime()
        val app=ctx.applicationContext
        FixedSweepScheduler.refresh(app)
        if(android.os.Looper.myLooper()==android.os.Looper.getMainLooper()){
            // Only reconcile the existing TM alarm off-main; do not let a slow unrelated bootstrap consume its budget.
            tmBackground.launch{scheduleTomorrow(app,afterBoot=afterBoot,enteredAt=enteredAt)}
            scheduleDailyBootstrap(ctx)
        }else{
            scheduleDailyBootstrap(ctx)
            scheduleTomorrow(app,afterBoot=afterBoot,enteredAt=enteredAt)
        }
    }

    private val tmBackground=kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()+kotlinx.coroutines.Dispatchers.IO)
    private val tmLane=TomorrowDispatchLane(android.os.SystemClock::elapsedRealtime)
    private var tmSlots:TomorrowSlot?=null
    // All writes/dispatches of 1006 use only its bounded lane, never the global daily Scheduler monitor.
    private fun tmSlots(ctx:Context):TomorrowSlot{
        tmSlots?.let{return it}
        val app=ctx.applicationContext
        return TomorrowSlot(app.getSharedPreferences("ana_tm_alarm_receipt_v1",Context.MODE_PRIVATE),System::currentTimeMillis,
            {Prefs.tomorrowSelectionForAlarm(app,tmLane.remaining())},{at,id->
                val alm=am(app)
                val exact=Build.VERSION.SDK_INT>=Build.VERSION_CODES.S&&alm.canScheduleExactAlarms()
                check(tmLane.remaining()>0L){"tm_arm_budget_expired"}
                val pi=pending(app,TomorrowSlot.REQUEST,Intent(app,AlarmReceiver::class.java).putExtra("tomorrowReserve",true).putExtra("tmSlotId",id))
                check(tmLane.remaining()>0L){"tm_arm_budget_expired"}
                if(DayFirstGrid.secondaryIdentity(id)){
                    if(exact)alm.setExact(AlarmManager.RTC_WAKEUP,at,pi) else alm.set(AlarmManager.RTC_WAKEUP,at,pi)
                }else if(exact)alm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pi)
                else alm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pi)
                Logger.i("SCHED","tomorrow alarm -> "+fmt(at))
            },{
                check(tmLane.remaining()>0L){"tm_cancel_budget_expired"}
                val pi=pending(app,TomorrowSlot.REQUEST,Intent(app,AlarmReceiver::class.java).putExtra("tomorrowReserve",true))
                check(tmLane.remaining()>0L){"tm_cancel_budget_expired"}
                am(app).cancel(pi)
            },withinBudget={tmLane.remaining()>0L},dayFirstGrid=true).also{tmSlots=it}
    }
    private fun tmOperation(ctx:Context,context:String,enteredAt:Long,received:String?=null,detail:()->String={""},op:()->String){
        var warning=false
        fun refused(s:String):String{warning=true;return s}
        TomorrowWakeEvidence.capture(decide={
            try{tmLane.run({
                if(received!=null)TomorrowSlot.noteUnadmittedDelivery(ctx.getSharedPreferences("ana_tm_alarm_receipt_v1",Context.MODE_PRIVATE),
                    received,System.currentTimeMillis())
            },op,enteredAt)}
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:InterruptedException){Thread.currentThread().interrupt();refused("interrupted_no_dispatch")}
            catch(e:java.io.IOException){refused("io_unverified")}
            catch(e:org.json.JSONException){refused("slot_unreadable")}
            catch(e:ClassCastException){refused("slot_type_unreadable")}
            catch(e:SecurityException){refused("permission_unverified")}
            catch(e:IllegalArgumentException){refused("slot_or_alarm_unavailable")}
            catch(e:IllegalStateException){refused("storage_or_alarm_unavailable")}
        },detail=detail,prepareLocal={Logger.init(ctx)},emit={line->
            if(warning)Logger.w("TOMORROW",context+" "+line) else Logger.i("TOMORROW",context+" "+line)
        })
    }
    internal fun existingTomorrowDueForManual(c:Context,s:RetrySettings):Long?{
        var due:Long?=null
        tmLane.run({},{due=tmSlots(c).futureManualGuard(s,System.currentTimeMillis());"read_only"})
        return due
    }
    /** A stale callback's configuration is never used to overwrite the authoritative current alarm. */
    fun scheduleTomorrow(ctx:Context,@Suppress("UNUSED_PARAMETER") st:AppSettings?=null,afterBoot:Boolean=false,enteredAt:Long=android.os.SystemClock.elapsedRealtime()){
        tmOperation(ctx,"refresh",enteredAt){tmSlots(ctx).refresh(afterBoot)}
    }
    fun dispatchTomorrow(ctx: Context, reason: String,id:String?=null,enteredAt:Long=android.os.SystemClock.elapsedRealtime()) {
        var trace="gate=not_entered"
        var dayReviewOrigin:DayReviewFacts.Origin?=null
        var dayProof:DayFirstReservation.Ticket?=null
        var arrival:DayFirstGrid.Arrival?=null
        tmOperation(ctx,"delivery",enteredAt,id,detail={trace}){tmSlots(ctx).delivery(id,{selection->
            val st=selection.settings;val ms=System.currentTimeMillis();val now=TomorrowClock.nowMinute(ms);val date=TokyoDate.of(ms)
            val start=TomorrowWindowPolicy.start(st.tomorrowHour,st.tomorrowMinute)
            val proof=DayFirstReservation.read(ctx,date,selection);dayProof=proof.ticket
            if(proof.ticket==null)TomorrowGateResult.Skip(proof.reason) // consume just this old OS delivery, no +15 min retry for incomplete today
            else if(try{FixedSweepEvidence.tomorrow(ctx,date,st).complete}catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}catch(e:Exception){return@delivery TomorrowGateResult.Skip("tomorrow_source_unreadable")})TomorrowGateResult.Skip("verified_tomorrow_complete")
            else{
                val settled=proof.ticket!=null // formal three-part receipt, not a merely ended RT
                val retry=RoutineRetry.pendingToday(ctx,selection);val safety=AccountSafetyStore.pending(ctx)!=null
                // Pending check-in is the LAST storage read; a check-in acquiring its UI lease thereafter is rejected
                // atomically at startTomorrowReserve. An RT/AD/CH already running keeps its normal service admission.
                val checkin=runCatching{CheckinRuntime.hasPending(ctx)}.getOrDefault(true)||CheckinRuntime.activeApp!=null
                TomorrowGate.decide(st.mode,st.enabled,now,start,AutoAccessibilityService.isConnected(),AutoAccessibilityService.isRunning,
                    checkin,retry,settled,safety)
            }.also{decision->
                trace=when(decision){
                    is TomorrowGateResult.Defer->"gate=defer/"+decision.reason
                    is TomorrowGateResult.Skip->"gate=skip/"+decision.reason
                    TomorrowGateResult.Start->"gate=eligible"
                }
                when(decision){
                is TomorrowGateResult.Defer->Logger.i("TOMORROW","gate defer "+decision.reason+if(TomorrowWindowPolicy.hasRoom(now+TomorrowWindowPolicy.RECHECK_MINUTES))" recheck_in="+TomorrowWindowPolicy.RECHECK_MINUTES+"min" else " no_room_left; left to 00:03")
                is TomorrowGateResult.Skip->Logger.i("TOMORROW","gate skip "+decision.reason)
                TomorrowGateResult.Start->Unit
            }}
        },{AutoAccessibilityService.triggerTomorrow(reason,dayReviewOrigin,dayProof,arrival){tmLane.remaining()>0L}.also{trace="gate=start/admitted="+it;Logger.i("TOMORROW","gate start reason=$reason started=$it")}},{dayReviewOrigin=it},protectNext=true,arrival={arrival=it})}
    }

    fun schedule(ctx: Context, hour: Int, minute: Int) {
        val alm = am(ctx)
        val next = nextTrigger(hour, minute)
        try {
            val pi = pending(ctx, REQ_DAILY, Intent(ctx, AlarmReceiver::class.java))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && alm.canScheduleExactAlarms()) {
                alm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
                Logger.i("SCHED", "exact daily alarm -> ${fmt(next)}")
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi)
                Logger.i("SCHED", "inexact daily alarm -> ${fmt(next)}")
            } else {
                alm.set(AlarmManager.RTC_WAKEUP, next, pi)
                Logger.i("SCHED", "legacy daily alarm -> ${fmt(next)}")
            }
        } catch (t: Throwable) {
            Logger.e("SCHED", "daily alarm failed: ${t.message}", t)
        }

        try {
            val req = PeriodicWorkRequestBuilder<DailyWorker>(24, TimeUnit.HOURS)
                .setInitialDelay(12, TimeUnit.HOURS)
                .build()
            WorkManager.getInstance(ctx)
                .enqueueUniquePeriodicWork(BACKUP_WORK, ExistingPeriodicWorkPolicy.UPDATE, req)
            Logger.i("SCHED", "backup worker enqueued")
        } catch (t: Throwable) {
            Logger.e("SCHED", "worker enqueue failed: ${t.message}", t)
        }
    }

    /** 一次性自检闹钟：delayMs 后由系统触发，用于验证「到点真的执行」。 */
    fun scheduleSelfTest(ctx: Context, delayMs: Long = 90_000L): Long {
        val at = System.currentTimeMillis() + delayMs
        try {
            val i = Intent(ctx, AlarmReceiver::class.java).putExtra("selftest", true)
            val pi = pending(ctx, REQ_SELFTEST, i)
            val alm = am(ctx)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && alm.canScheduleExactAlarms()) {
                alm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                alm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
            Logger.i("SCHED", "selftest alarm at ${fmt(at)} (in ${delayMs / 1000}s)")
        } catch (t: Throwable) {
            Logger.e("SCHED", "selftest alarm failed: ${t.message}", t)
        }
        return at
    }

    fun scheduleReadinessTest(ctx:Context,delayMs:Long=90_000L){
        val at=System.currentTimeMillis()+delayMs
        val intent=Intent(ctx,AlarmReceiver::class.java).putExtra("readinessSelftest",true)
        val pi=pending(ctx,1004,intent);val alarm=am(ctx)
        if(Build.VERSION.SDK_INT>=31&&alarm.canScheduleExactAlarms())alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pi)
        else alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pi)
        Logger.i("READY_TEST","scheduled at "+TokyoDate.time(at)+";native alarm;no ad dispatch")
    }

    /** 服务未连接时的重试闹钟。 */
    fun scheduleRetry(ctx: Context, delayMs: Long = 120_000L) {
        val at = System.currentTimeMillis() + delayMs
        try {
            val pi = pending(ctx, REQ_RETRY, Intent(ctx, AlarmReceiver::class.java))
            val alm = am(ctx)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && alm.canScheduleExactAlarms()) {
                alm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            } else {
                alm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            }
            Logger.i("SCHED", "retry alarm at ${fmt(at)}")
        } catch (t: Throwable) {
            Logger.w("SCHED", "retry alarm failed: ${t.message}")
        }
    }

    /** Same-day retry of a stopped routine (see RoutineRetry). */
    /** True only when the alarm was handed to AlarmManager (review R2: callers withdraw their pending mark otherwise). */
    fun scheduleRoutineRetry(ctx: Context, at: Long, date:String, sourceRun:String): Boolean {
        if(TokyoDate.of()!=date||TokyoDate.of(at)!=date)return false
        return try {
            val epoch=RoutineRetry.alarmEpoch(ctx,date,sourceRun)?:return false
            val intent=Intent(ctx,AlarmReceiver::class.java).putExtra("routineRetry",true)
                .putExtra("retryDay",date).putExtra("retrySourceRun",sourceRun).putExtra("regularRetryEpoch",epoch)
            val pi = pending(ctx, REQ_ROUTINE_RETRY, intent)
            val alm = am(ctx)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && alm.canScheduleExactAlarms()) alm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else alm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            Logger.i("SCHED", "routine retry alarm at ${fmt(at)}")
            true
        } catch (t: Throwable) {
            Logger.w("SCHED", "routine retry alarm failed: ${t.message}")
            false
        }
    }

    fun nextTrigger(hour: Int, minute: Int): Long =
        DailySchedulePolicy.next(hour, minute, System.currentTimeMillis())

    /** Shared gate for AlarmManager, WorkManager and accessibility reconnect. */
    @Volatile internal var dailyEntering=false
        private set
    @Synchronized fun dispatchDaily(ctx:Context,reason:String){
        dailyEntering=true
        try{dispatchDailyOwned(ctx,reason)}finally{dailyEntering=false}
    }
    /** Only a real original alarm/worker already delivered during FX may request this deferred original entry. */
    @Synchronized internal fun finishFixed(ctx:Context){
        val sp=ctx.getSharedPreferences("ana_ad_schedule",Context.MODE_PRIVATE)
        if(sp.getString("primary_interrupted_by_fixed","")!=TokyoDate.of()||AutoAccessibilityService.isRunning)return
        dispatchDaily(ctx,"original_delivery_deferred_by_fixed")
    }
    private fun dispatchDailyOwned(ctx: Context, reason: String) {
        val st = Prefs.loadBlocking(ctx)
        if (!st.enabled) { RunStore.clearPendingTrigger(ctx); return }
        // H14 R5: "明日のみ" leaves today's ANA routine unscheduled; check-ins are separate and unaffected.
        if (!st.mode.today) { RunStore.clearPendingTrigger(ctx); Logger.i("SCHED", "daily ANA skipped mode=${st.mode}"); return }
        val now = System.currentTimeMillis()
        if (!DailySchedulePolicy.due(st.hour, st.minute, now)) return
        val date = TokyoDate.of(now)
        val sp = ctx.getSharedPreferences("ana_ad_schedule", Context.MODE_PRIVATE)
        if (sp.getString("dispatched_date", "") == date)return
        if(AutoAccessibilityService.isRunning){
            if(UnifiedSweepFacts.id(AutoAccessibilityService.currentRunId,"FX"))check(sp.edit().putString("primary_interrupted_by_fixed",date).commit())
            return
        }
        if (!AutoAccessibilityService.isConnected()) {
            RunStore.setPendingTrigger(ctx, reason)
            Notifier.needService(ctx)
            val retry = sp.getInt("retry_" + date, 0)
            if (retry < 3) {
                check(sp.edit().putInt("retry_" + date, retry + 1).commit())
                scheduleRetry(ctx)
            }
            return
        }
        // The real service monitor covers both the receipt and the actual routine admission.
        // Otherwise an FX (or any existing owner) may win after isRunning was sampled above.
        val svc=AutoAccessibilityService.instance?:return
        synchronized(svc){
            if(AutoAccessibilityService.instance!==svc||TokyoDate.of()!=date)return
            if(AutoAccessibilityService.isRunning){if(UnifiedSweepFacts.id(AutoAccessibilityService.currentRunId,"FX"))check(sp.edit().putString("primary_interrupted_by_fixed",date).commit());return}
            check(sp.edit().putString("dispatched_date", date).remove("primary_interrupted_by_fixed").commit()) { "schedule_write_failed" }
            RunStore.clearPendingTrigger(ctx)
            svc.startDailyRoutine(reason,runDay=date)
        }
    }

    fun describeNext(hour: Int, minute: Int): String = fmt(nextTrigger(hour, minute))

    private fun fmt(ts: Long): String =
        TokyoDate.time(ts) + " JST"

    private fun pending(ctx: Context, req: Int, i: Intent): PendingIntent {
        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags = flags or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getBroadcast(ctx, req, i, flags)
    }
}
