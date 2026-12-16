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

    fun schedule(ctx: Context) {
        runCatching{AnaProcessRecovery.resumePending(ctx)}
        val st = Prefs.loadBlocking(ctx)
        schedule(ctx, st.hour, st.minute)
        runCatching { scheduleTomorrow(ctx) }.onFailure { Logger.e("SCHED", "tomorrow alarm failed: ${it.message}", it) }
    }

    private const val REQ_TOMORROW = 1006
    private const val TOMORROW_PLAN = "tomorrow_wakeup_plan"
    private val tomorrowProcess=java.util.UUID.randomUUID().toString()
    private val tomorrowWrites=TomorrowRecheck.PlanWriteGuard()
    private var lastTomorrowBegan:String?=null
    private var lastTomorrowReleased:String?=null

    private fun tomorrowIntent(ctx:Context,at:Long?):Intent =
        Intent(ctx,AlarmReceiver::class.java).putExtra("tomorrowReserve",true).apply {
            // The request code stays 1006. A queued old Intent cannot acquire a new due time via UPDATE_CURRENT.
            if(at!=null)data=android.net.Uri.parse("tuffy://tomorrow-wakeup/$at")
        }

    private fun tomorrowPort(ctx:Context):TomorrowRecheck.Port = object:TomorrowRecheck.Port {
        private val prefs=ctx.getSharedPreferences("ana_ad_schedule",Context.MODE_PRIVATE)
        override val process=tomorrowProcess
        override fun note(message:String){Logger.w("TOMORROW",message)}
        private fun commit(raw:String?):Boolean=runCatching{
            if(raw==null)prefs.edit().remove(TOMORROW_PLAN).commit()
            else prefs.edit().putString(TOMORROW_PLAN,raw).commit()
        }.getOrDefault(false)
        override fun ready():Boolean=tomorrowWrites.ready(::commit).also{
            if(!it)Logger.w("SCHED","tomorrow plan restore unconfirmed; no dispatch or replacement")
        }
        override fun load():TomorrowRecheck.Plan?=TomorrowRecheck.decode(prefs.getString(TOMORROW_PLAN,null))
        override fun save(plan:TomorrowRecheck.Plan?):Boolean=
            when(tomorrowWrites.save(prefs.getString(TOMORROW_PLAN,null),plan?.encode(),::commit)){
                TomorrowRecheck.Write.SAVED->true
                TomorrowRecheck.Write.FAILED_RESTORED->{Logger.w("SCHED","tomorrow write failed; old plan restored");false}
                TomorrowRecheck.Write.RESTORE_UNCONFIRMED->{Logger.w("SCHED","tomorrow write and restore not confirmed");false}
            }
        override fun newHold(deliveredAt:Long,now:Long)=TomorrowRecheck.Hold(deliveredAt,now,
            "TM"+java.util.UUID.randomUUID().toString(),process)
        override fun progress(hold:TomorrowRecheck.Hold):TomorrowRecheck.Progress=when{
            lastTomorrowBegan==hold.run->TomorrowRecheck.Progress.BEGUN
            AutoAccessibilityService.isRunning&&AutoAccessibilityService.currentRunId==hold.run->TomorrowRecheck.Progress.ACTIVE
            lastTomorrowReleased==hold.run->TomorrowRecheck.Progress.NOT_BEGUN
            hold.process==process->TomorrowRecheck.Progress.UNKNOWN // same process may only use a proven controller boundary
            else->TomorrowReserveLog.wakeupBegin(ctx,TokyoDate.of(hold.checkedAt),hold.run)
        }
        override fun arm(previous:Set<Long>,next:Set<Long>) {
            val alm=am(ctx)
            fun cancel(at:Long?){
                runCatching{
                    val pi=PendingIntent.getBroadcast(ctx,REQ_TOMORROW,tomorrowIntent(ctx,at),
                        PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)?:return
                    alm.cancel(pi)
                }.onFailure{Logger.w("SCHED","old tomorrow alarm cancel failed due=$at")}
            }
            // Both obligations use the same request code with distinct immutable Intent data.
            // A registration failure for one must not suppress the other.
            for(at in next.sorted()){
                runCatching{
                    val pi=pending(ctx,REQ_TOMORROW,tomorrowIntent(ctx,at))
                    if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.S&&alm.canScheduleExactAlarms())
                        alm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pi)
                    else alm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,at,pi)
                }.onSuccess{Logger.i("SCHED","tomorrow alarm -> $at "+fmt(at))}
                 .onFailure{Logger.e("SCHED","tomorrow registration failed; retained due="+fmt(at),it)}
            }
            for(at in previous-next)cancel(at)
            if(next.isEmpty())cancel(null)
        }
    }

    /** Same lock as delivery. Reconnection never advances past a valid same-day pending recheck. */
    @Synchronized
    fun scheduleTomorrow(ctx:Context){
        val st=Prefs.loadBlocking(ctx)
        val enabled=st.enabled&&st.mode.tomorrow
        val start=TomorrowWindowPolicy.start(st.tomorrowHour,st.tomorrowMinute)
        if(!TomorrowRecheck.schedule(tomorrowPort(ctx),System.currentTimeMillis(),start,enabled))
            Logger.w("SCHED","tomorrow plan write failed")
        if(!enabled)Logger.i("SCHED","tomorrow alarm off mode=${st.mode} enabled=${st.enabled}")
    }

    /** Today/ANA ownership and result gates are unchanged; claim one real due event before applying them. */
    @Synchronized
    fun dispatchTomorrow(ctx:Context,reason:String,firedAt:Long?){
        val st=Prefs.loadBlocking(ctx);val nowMs=System.currentTimeMillis()
        val now=TomorrowClock.nowMinute(nowMs);val date=TokyoDate.of(nowMs)
        val start=TomorrowWindowPolicy.start(st.tomorrowHour,st.tomorrowMinute)
        val port=tomorrowPort(ctx)
        val claimed=TomorrowRecheck.claim(port,nowMs,start,st.enabled&&st.mode.tomorrow,firedAt)
        if(claimed==null){Logger.i("TOMORROW","unclaimed wakeup due=$firedAt");return}
        if(lastTomorrowReleased==claimed.hold?.run)lastTomorrowReleased=null
        fun finish(deferred:Boolean){
            if(!TomorrowRecheck.finish(port,claimed,System.currentTimeMillis(),deferred))
                Logger.w("SCHED","tomorrow follow-up plan write failed")
        }
        // Completion skips only earlier work; the configured 22:30 rescan still has its own nominal slot.
        if(now<TomorrowWindowPolicy.RESCAN_MINUTE&&TomorrowReserveLog.complete(ctx,date)){
            Logger.i("TOMORROW","skip already_complete $date before rescan");finish(false);return
        }
        val r=runCatching{
            val dispatched=ctx.getSharedPreferences("ana_ad_schedule",Context.MODE_PRIVATE).getString("dispatched_date","")==date
            val settled=TomorrowGate.todaySettled(dispatched,runCatching{RoutineStore.read(ctx,date)?.optString("state")}.getOrNull())
            val checkin=CheckinRuntime.activeApp!=null||runCatching{CheckinRuntime.hasPending(ctx)}.getOrDefault(true)
            TomorrowGate.decide(st.mode,st.enabled,now,start,AutoAccessibilityService.isConnected(),AutoAccessibilityService.isRunning,
                checkin,RoutineRetry.pendingToday(ctx),settled,AccountSafetyStore.pending(ctx)!=null)
        }.getOrElse{
            Logger.w("TOMORROW","gate snapshot unavailable; no start")
            finish(true)
            return
        }
        when(r){
            is TomorrowGateResult.Start->{
                val admission=TomorrowRecheck.admission(checkNotNull(claimed.hold))
                val started=AutoAccessibilityService.triggerTomorrow(reason,admission)
                Logger.i("TOMORROW","gate start reason=$reason started=$started run="+admission.run+" day="+admission.day)
                if(!started)finish(true) // acceptance alone is not a durable business begin
            }
            is TomorrowGateResult.Defer->{
                Logger.i("TOMORROW","gate defer ${r.reason}; planning same-day recheck if there is room")
                finish(true)
            }
            is TomorrowGateResult.Skip->{Logger.i("TOMORROW","gate skip ${r.reason}");finish(false)}
        }
    }

    /** Called only after the actual reservation stage has successfully persisted its existing begin marker. */
    @Synchronized
    internal fun tomorrowBegan(ctx:Context,run:String){
        if(AutoAccessibilityService.currentRunId!=run)return
        lastTomorrowBegan=run
        val port=tomorrowPort(ctx)
        if(!port.ready())return
        val plan=port.load()?.takeIf{it.hold?.run==run}?:return
        if(!TomorrowRecheck.finish(port,plan,System.currentTimeMillis(),false))
            Logger.w("TOMORROW","business begin confirmed; wakeup closure still pending run=$run")
    }

    @Synchronized
    internal fun tomorrowEnded(ctx:Context,run:String,stopped:Boolean,serviceLost:Boolean){
        val port=tomorrowPort(ctx)
        if(port.ready()){
            val plan=port.load()?.takeIf{it.hold?.run==run}
            if(plan!=null&&serviceLost&&lastTomorrowBegan!=run){
                lastTomorrowReleased=run // the old controller ended before business begin; reconnect may rearm the original due
                return
            }
            if(plan!=null&&!TomorrowRecheck.finish(port,plan,System.currentTimeMillis(),!stopped&&lastTomorrowBegan!=run))
                Logger.w("TOMORROW","terminal wakeup closure not confirmed run=$run")
        }
        scheduleTomorrow(ctx)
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
            val intent=Intent(ctx,AlarmReceiver::class.java).putExtra("routineRetry",true)
                .putExtra("retryDay",date).putExtra("retrySourceRun",sourceRun)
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
    @Synchronized
    fun dispatchDaily(ctx: Context, reason: String) {
        val st = Prefs.loadBlocking(ctx)
        if (!st.enabled) { RunStore.clearPendingTrigger(ctx); return }
        // H14 R5: "明日のみ" leaves today's ANA routine unscheduled; check-ins are separate and unaffected.
        if (!st.mode.today) { RunStore.clearPendingTrigger(ctx); Logger.i("SCHED", "daily ANA skipped mode=${st.mode}"); return }
        val now = System.currentTimeMillis()
        if (!DailySchedulePolicy.due(st.hour, st.minute, now)) return
        val date = TokyoDate.of(now)
        val sp = ctx.getSharedPreferences("ana_ad_schedule", Context.MODE_PRIVATE)
        if (sp.getString("dispatched_date", "") == date || AutoAccessibilityService.isRunning) return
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
        check(sp.edit().putString("dispatched_date", date).commit()) { "schedule_write_failed" }
        RunStore.clearPendingTrigger(ctx)
        AutoAccessibilityService.triggerRoutine(reason)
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
