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
        runCatching { RoutineRetry.rearm(ctx) }.onFailure { Logger.w("SCHED", "retry rearm failed: ${it.message}") }
        runCatching { DailyAdRetry.rearm(ctx) }.onFailure { Logger.w("SCHED", "daily ad rearm failed: ${it.message}") }
        runCatching { LoginApproval.rearm(ctx) }.onFailure { Logger.w("SCHED", "login approval rearm failed: ${it.message}") }
        runCatching { scheduleReport(ctx) }.onFailure { Logger.w("SCHED", "report alarm failed: ${it.message}") }
        runCatching { scheduleTomorrowAgain(ctx, st) }.onFailure { Logger.e("SCHED", "tomorrow alarm failed: ${it.message}", it) }
    }

    private const val REQ_TOMORROW = 1006
    private const val REQ_REPORT = 1007
    private const val REQ_DAILY_ADS = 1008
    private const val REQ_LOGIN = 1009

    /** The daily ads alone, after a pause ([DailyAdRetry]). */
    fun scheduleDailyAdRetry(ctx: Context, at: Long, date: String) {
        val alm = am(ctx)
        val pi = pending(ctx, REQ_DAILY_ADS, Intent(ctx, AlarmReceiver::class.java).putExtra("dailyAdRetry", true).putExtra("retryDay", date))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && alm.canScheduleExactAlarms()) alm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else alm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        Logger.i("SCHED", "daily ad retry alarm -> ${fmt(at)}")
    }

    /** The next look at an open sign-in question ([LoginApproval]); set only while one is open. */
    fun scheduleLoginApproval(ctx: Context, at: Long) {
        val alm = am(ctx); val pi = pending(ctx, REQ_LOGIN, Intent(ctx, AlarmReceiver::class.java).putExtra("loginApproval", true))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && alm.canScheduleExactAlarms()) alm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else alm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    /** The day's Telegram report; the hourly digest check is the fallback. */
    fun scheduleReport(ctx: Context) {
        val at = nextTrigger(DigestPolicy.REPORT_HOUR, 0); val alm = am(ctx)
        val pi = pending(ctx, REQ_REPORT, Intent(ctx, AlarmReceiver::class.java).putExtra("dailyReport", true))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && alm.canScheduleExactAlarms()) alm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else alm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        Logger.i("SCHED", "report alarm -> ${fmt(at)}")
    }

    /** H14 R5: the evening pass's next slot (start, then 22:30); cancelled when the mode has no tomorrow part. */
    fun scheduleTomorrow(ctx: Context, st: AppSettings = Prefs.loadBlocking(ctx), atOverride: Long? = null) {
        val pi = pending(ctx, REQ_TOMORROW, Intent(ctx, AlarmReceiver::class.java).putExtra("tomorrowReserve", true))
        val alm = am(ctx)
        if (!st.enabled || !st.mode.tomorrow) { alm.cancel(pi); Logger.i("SCHED", "tomorrow alarm off mode=${st.mode} enabled=${st.enabled}"); return }
        val at = atOverride ?: TomorrowAlarm.nextAt(System.currentTimeMillis(), TomorrowWindowPolicy.start(st.tomorrowHour, st.tomorrowMinute))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && alm.canScheduleExactAlarms()) alm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else alm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        Logger.i("SCHED", "tomorrow alarm -> ${fmt(at)}")
    }

    /** After a pass, a boot or an update: an unfinished pass that still made progress goes on soon. */
    fun scheduleTomorrowAgain(ctx: Context, st: AppSettings = Prefs.loadBlocking(ctx)) = scheduleTomorrow(ctx, st,
        TomorrowAlarm.againAt(System.currentTimeMillis(), TomorrowWindowPolicy.start(st.tomorrowHour, st.tomorrowMinute), TomorrowReserveLog.last(ctx),
            schedulePrefs(ctx).getLong(TOMORROW_RECHECK, 0L)))
    private const val TOMORROW_RECHECK = "tomorrow_recheck"
    private fun schedulePrefs(ctx: Context) = ctx.getSharedPreferences("ana_ad_schedule", Context.MODE_PRIVATE)

    /** Gate for the evening pass. Today's work always wins; a deferred pass looks again in 15 minutes while there is room. */
    @Synchronized
    fun dispatchTomorrow(ctx: Context, reason: String) {
        schedulePrefs(ctx).edit().remove(TOMORROW_RECHECK).commit()
        val st = Prefs.loadBlocking(ctx); val nowMs = System.currentTimeMillis(); val now = TomorrowClock.nowMinute(nowMs); val date = TokyoDate.of(nowMs)
        val start = TomorrowWindowPolicy.start(st.tomorrowHour, st.tomorrowMinute)
        // REQUIREMENTS: 22:30 runs only when the day's reservation is not done. A complete day is never swept again: the 12/17
        // and 12/18 22:30 sweeps found nothing new, and a card ANA might add later is still joined by the next 00:45 routine.
        // Complete means every regular category read to the end with nothing left open, for the categories and km limits set now.
        if (TomorrowReserveLog.complete(ctx, date, TomorrowLogPolicy.scope(st))) { Logger.i("TOMORROW", "skip already_complete $date"); scheduleTomorrow(ctx, st); return }
        val dispatched = ctx.getSharedPreferences("ana_ad_schedule", Context.MODE_PRIVATE).getString("dispatched_date", "") == date
        val settled = TomorrowGate.todaySettled(dispatched, runCatching { RoutineStore.read(ctx, date)?.optString("state") }.getOrNull())
        // Review P1-3: a check-in that is running OR still pending today keeps the phone.
        val checkin = CheckinRuntime.activeApp != null || runCatching { CheckinRuntime.hasPending(ctx) }.getOrDefault(true)
        val r = TomorrowGate.decide(st.mode, st.enabled, now, start, AutoAccessibilityService.isConnected(), AutoAccessibilityService.isRunning,
            checkin, RoutineRetry.pendingToday(ctx), settled, AccountSafetyStore.pending(ctx) != null)
        when (r) {
            is TomorrowGateResult.Start -> {
                val started = AutoAccessibilityService.triggerTomorrow(reason)
                Logger.i("TOMORROW", "gate start reason=$reason started=$started")
                if (started) scheduleTomorrow(ctx, st) else recheckTomorrow(ctx, st, now, "start_refused")
            }
            is TomorrowGateResult.Defer -> recheckTomorrow(ctx, st, now, r.reason)
            is TomorrowGateResult.Skip -> { Logger.i("TOMORROW", "gate skip ${r.reason}"); scheduleTomorrow(ctx, st) }
        }
    }

    private fun recheckTomorrow(ctx: Context, st: AppSettings, now: Int, why: String) {
        if (TomorrowWindowPolicy.hasRoom(now + TomorrowWindowPolicy.RECHECK_MINUTES)) {
            Logger.i("TOMORROW", "gate defer $why recheck_in=${TomorrowWindowPolicy.RECHECK_MINUTES}min")
            val at = System.currentTimeMillis() + TomorrowWindowPolicy.RECHECK_MINUTES * 60_000L
            schedulePrefs(ctx).edit().putLong(TOMORROW_RECHECK, at).commit()
            scheduleTomorrow(ctx, st, at)
        } else { Logger.i("TOMORROW", "gate defer $why no_room_left; left to 00:03"); scheduleTomorrow(ctx, st) }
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

    /** A set alarm keeps its PendingIntent; a reboot drops both. */
    fun routineRetryArmed(ctx: Context) = PendingIntent.getBroadcast(ctx, REQ_ROUTINE_RETRY, Intent(ctx, AlarmReceiver::class.java),
        PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE) != null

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
