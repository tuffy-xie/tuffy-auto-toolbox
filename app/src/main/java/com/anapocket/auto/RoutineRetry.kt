package com.anapocket.auto

import android.content.Context
import java.util.Calendar
import java.util.TimeZone

/**
 * From Oct 29 to Nov 8 every 00:03 run ended BLOCKED on a one-off fault (ad timeout, page not ready,
 * category strip missing) and the rest of each day waited for a person to press continue. A retry is the
 * same continue: every persisted record, and every no-replay rule, is evaluated again inside the run.
 */
object RoutineRetryPolicy {
    val delaysMinutes=listOf(10,20,30,45,60,90,120,120)
    const val LAST_START_MINUTE=23*60
    const val STALL_LIMIT=2
    /** H14 X3: the run began on [runDay] and is finishing on [today] (JST): it may not queue a retry for the new day. */
    fun crossedMidnight(runDay:String,today:String)=runDay!=today
    /** Only another daily routine queues its own follow-up; any other run just delays the queued retry. */
    fun leftToRun(activeRun:String)=activeRun.startsWith("RT")
    /** Faults only a person can clear; retrying cannot change them. */
    fun humanRequired(detail:String,safetyPending:Boolean)=safetyPending||
        Regex("account_safety|secure_lock|账号保护|安全锁屏|本人解锁").containsMatchIn(detail)
    /**
     * Minutes until the next retry, or null for none. [attempts] retries already made today; [stalls] retries
     * in a row that changed nothing; [watchdog] a stop the run watchdog requested rather than the user.
     */
    fun nextDelay(state:String,detail:String,watchdog:Boolean,attempts:Int,stalls:Int,nowMinute:Int,safetyPending:Boolean,scheduleOn:Boolean,userStopped:Boolean=false):Int? {
        val retryable=state=="BLOCKED"||(state=="STOPPED"&&watchdog)
        // A run the user stopped can still end BLOCKED (a step refused its next tap); the stop decides, not the step.
        if(userStopped||!scheduleOn||!retryable||humanRequired(detail,safetyPending))return null
        if(maintenance(detail))return if(nowMinute+MAINTENANCE_DELAY>LAST_START_MINUTE)null else MAINTENANCE_DELAY
        if(attempts>=delaysMinutes.size||stalls>=STALL_LIMIT)return null
        val delay=delaysMinutes[attempts]
        return if(nowMinute+delay>LAST_START_MINUTE)null else delay
    }
    /**
     * 11/20: ANA's own maintenance (resume time not announced). Waiting is not a stall and not one of the day's
     * retries: check every [MAINTENANCE_DELAY] minutes until [LAST_START_MINUTE], then the normal budget applies again.
     */
    const val MAINTENANCE_DELAY=60
    fun maintenance(detail:String)=detail.contains(StartupPolicy.MAINTENANCE_TAG)
    /**
     * 11/27 (user-approved): the reward step paused because no reward ad would load. A later run picks the rewards up again;
     * the rest of the day is already finished, so this is its own small budget and never one of the day's normal retries.
     */
    val noFillDelaysMinutes=listOf(45,60,90)
    fun rewardNoFillDelay(state:String,rewardState:String?,rewardDetail:String?,noFillRetries:Int,nowMinute:Int,
        safetyPending:Boolean,scheduleOn:Boolean,userStopped:Boolean):Int? {
        if(userStopped||!scheduleOn||safetyPending||state!="PARTIALLY_COMPLETED")return null
        // 11/28: the unclaimed list not reached is the same kind of pause and shares this budget.
        if(rewardState!="PARTIAL"||!RewardClaimPolicy.laterRetry(rewardDetail))return null
        if(noFillRetries !in noFillDelaysMinutes.indices)return null
        val delay=noFillDelaysMinutes[noFillRetries]
        return if(nowMinute+delay>LAST_START_MINUTE)null else delay
    }
    /**
     * Review R2 (atomic scheduling): everything one routine end writes to the retry state, decided first and then written
     * in ONE commit, so a process death can never leave half of it (a maintenance mark or stall count without the
     * matching pending retry, or the reverse).
     */
    data class AfterRunCommit(val maintenance:Boolean,val fingerprint:String,val stalls:Int,val noFillMark:Boolean,val pendingRun:String?)
    fun afterRunCommit(run:String,maintenance:Boolean,fingerprint:String,stalls:Int,delay:Int?,noFill:Boolean)=
        // A finished day waiting for reward ads is not a stall of the normal retries.
        AfterRunCommit(maintenance,fingerprint,if(noFill)0 else stalls,noFill,if(delay==null)null else run)
    /**
     * The alarm could not be set: the pending mark is withdrawn in one commit (no pending without an alarm, no no-fill
     * mark that would keep the finished day's other retries alive). Nothing about any task or ad attempt is touched.
     */
    fun withdrawn(c:AfterRunCommit)=c.copy(noFillMark=false,pendingRun=null)
    /** A finished day still lets its queued no-fill retry fire; any other retry of a finished day is dropped. */
    fun dayFinished(routineState:String?,noFillPending:Boolean)=routineState in setOf("DONE","PARTIALLY_COMPLETED")&&!noFillPending
    /**
     * How a routine actually ended, for the retry decision. A coroutine cancellation is not a business BLOCKED:
     * the watchdog's cancel stays a watchdog stop (retryable), a service teardown or user stop is a plain stop.
     */
    fun terminalState(state:String,stopReason:String,cancelled:Boolean)=when{
        stopReason=="user"->"STOPPED"
        cancelled->"STOPPED"
        else->state
    }
    /**
     * Whether a queued retry may start now. Queued is not authorized: the schedule switch, a user stop of the
     * run that queued it, and the business day are read again when the alarm fires. Null means fire.
     */
    fun dropReason(pendingRun:String?,scheduleOn:Boolean,userStoppedRun:String?,dayFinished:Boolean,nowMinute:Int):String?=when{
        pendingRun==null->"no_pending_retry_for_today"
        !scheduleOn->"schedule_disabled"
        userStoppedRun!=null&&userStoppedRun==pendingRun->"source_run_stopped_by_user"
        dayFinished->"day_finished"
        nowMinute>LAST_START_MINUTE->"too_late"
        else->null
    }
}

object RoutineRetry {
    private fun sp(c:Context)=c.getSharedPreferences("ana_routine_retry_v1",Context.MODE_PRIVATE)
    @Volatile var watchdogRun=""
    private fun nowMinute()=Calendar.getInstance(TimeZone.getTimeZone("Asia/Tokyo")).let{it.get(Calendar.HOUR_OF_DAY)*60+it.get(Calendar.MINUTE)}

    /** What a retry could change: travel rows, set-aside attempts, scans complete, official ads, login. */
    fun progress(c:Context,date:String):String {
        val s=Prefs.loadBlocking(c);val a=ChallengeStore.rows(c,date)
        val maxed=(0 until a.length()).count{a.getJSONObject(it).optString("state") in setOf("BOOST_MAX_CONFIRMED","BOOST_MAX_OBSERVED")}
        val scans=Cat.values().filter{s.catOn(it)}.count{ChallengeScanStore.complete(c,date,it,s.kmOf(it))}
        // A new task row or a set-aside attempt is progress even when nothing reached max yet.
        val isolated=(0 until a.length()).count{PendingInitialJoinStore.isolated(a.getJSONObject(it),date)}
        // 11/19 (Gemini review D): a retry that moved a task from Boost 1/5 to 4/5 is progress too.
        val boosts=(0 until a.length()).sumOf{a.getJSONObject(it).optInt("boost",0).coerceIn(0,5)}
        return listOf(maxed,a.length(),isolated,scans,DailyViewingStore.read(c,date).observed?:OfficialAdStore.counter(c,date)?:-1,LoginBonusStore.read(c,date)?.optString("state").orEmpty(),boosts).joinToString("|")
    }

    /** Called when a routine run ends; schedules the next retry or records why there is none. */
    @Synchronized fun afterRun(c:Context,run:String,state:String,detail:String,runDay:String=TokyoDate.of()) {
        try {
            // H14 X3 (Codex X1 review a4): the run's own day; a run that ended after midnight closes its own day's keys and
            // never queues a retry, which would fire as the next day's run (RoutineRetryPolicy.crossedMidnight).
            val date=runDay;val p=sp(c);val crossed=RoutineRetryPolicy.crossedMidnight(runDay,TokyoDate.of())
            val userStopped=AnaProcessRecovery.userStoppedRun(c)==run
            if(!crossed&&state=="BLOCKED"&&!userStopped&&!RoutineRetryPolicy.maintenance(detail)){
                val adsOnly=runCatching{
                    val v=DayCompletion.judge(DayCompletion.facts(c,date,Prefs.loadBlocking(c)))
                    !v.counter&&v.checkin&&v.travel&&v.reward&&v.limited&&v.safety
                }.getOrDefault(false)
                // The daily ads come back on their own; the routine is retried only for other work.
                if(adsOnly||DailyViewingStore.read(c,date).stopped)DailyAdRetry.after(c,date)
                if(adsOnly){
                    // A retry queued by an earlier run has nothing left to do; left behind, it would hold tomorrow's pass.
                    check(p.edit().remove("pending_$date").putBoolean("nofill_$date",false).commit())
                    Logger.i("RETRY","run=$run only_daily_ads_left")
                    return
                }
            }
            val fp=progress(c,date);val last=p.getString("fp_$date",null)
            val maintenance=RoutineRetryPolicy.maintenance(detail)
            val attempts=p.getInt("count_$date",0)
            // The first stop of the day has nothing to compare with; later ones count only when nothing moved.
            // Maintenance never counts as a stall, and resets the run of stalls before it.
            val stalls=if(maintenance)0 else if(last!=null&&last==fp)p.getInt("stall_$date",0)+1 else 0
            val safety=AccountSafetyStore.pending(c)!=null;val on=Prefs.loadBlocking(c).enabled
            val normal=RoutineRetryPolicy.nextDelay(state,detail,watchdogRun==run,attempts,stalls,nowMinute(),safety,on,userStopped)
            val reward=RewardClaimStore.read(c,date)
            val noFill=if(normal!=null)null else RoutineRetryPolicy.rewardNoFillDelay(state,reward?.optString("state"),
                reward?.optString("detail"),p.getInt("nofill_count_$date",0),nowMinute(),safety,on,userStopped)
            val delay=if(crossed)null else normal?:noFill
            if(crossed)Logger.i("RETRY","run=$run run_day=$runDay crossed_midnight no_retry")
            // Review I7 + R2: maintenance mark, fingerprint, stall count, no-fill mark and pending retry are ONE commit.
            // The retry that follows a maintenance stop does not take one of the day's attempts (see fire).
            val commit=RoutineRetryPolicy.afterRunCommit(run,maintenance,fp,stalls,delay,noFill!=null)
            write(p,date,commit)
            if(delay==null){Logger.i("RETRY","run=$run state=$state no_retry attempts=$attempts stalls=$stalls");return}
            if(noFill!=null)Logger.i("RETRY","run=$run reward_no_fill retry="+(p.getInt("nofill_count_$date",0)+1))
            // Codex X3 review b2: the day may have turned during the ledger I/O above; re-check on the same clock as `at`.
            val now=System.currentTimeMillis()
            if(RoutineRetryPolicy.crossedMidnight(runDay,TokyoDate.of(now))){write(p,date,RoutineRetryPolicy.withdrawn(commit))
                Logger.i("RETRY","run=$run run_day=$runDay crossed_midnight_before_alarm pending_withdrawn");return}
            val at=now+delay*60_000L
            if(!Scheduler.scheduleRoutineRetry(c,at,date,run)){
                // Kept: the hourly check sets it once more ([rearm]) or drops it.
                Logger.w("RETRY","run=$run alarm_not_set pending_kept");return
            }
            Logger.i("RETRY","run=$run state=$state next_in=${delay}min attempt=${attempts+1} stalls=$stalls")
        }catch(e:Exception){Logger.w("RETRY","schedule failed: "+e.javaClass.simpleName)}
    }
    private fun write(p:android.content.SharedPreferences,date:String,w:RoutineRetryPolicy.AfterRunCommit){
        check(p.edit().putBoolean("maint_$date",w.maintenance).putString("fp_$date",w.fingerprint).putInt("stall_$date",w.stalls)
            .putBoolean("nofill_$date",w.noFillMark).apply{if(w.pendingRun==null)remove("pending_$date") else putString("pending_$date",w.pendingRun)}.commit())
    }

    /** H14 R5: a same-day retry (normal or reward no-fill) is still queued; the evening tomorrow pass waits for it. */
    fun pendingToday(c:Context)=sp(c).getString("pending_"+TokyoDate.of(),null)!=null
    fun startedToday(c:Context)=sp(c).getInt("count_"+TokyoDate.of(),0)

    /** After a reboot or a failed registration the queued retry has no alarm: set it again, or drop it so tomorrow's pass does not wait for it. */
    @Synchronized fun rearm(c:Context){
        val date=TokyoDate.of();val p=sp(c);val pending=p.getString("pending_$date",null)?:return
        if(Scheduler.routineRetryArmed(c))return
        val set=Scheduler.scheduleRoutineRetry(c,System.currentTimeMillis()+10*60_000L,date,pending)
        if(!set)check(p.edit().remove("pending_$date").putBoolean("nofill_$date",false).commit())
        Logger.i("RETRY","rearmed=$set sourceRun=$pending")
    }

    /** Turning the schedule off withdraws today's queued retry at once, so turning it back on cannot revive it. */
    @Synchronized fun revoke(c:Context,reason:String){
        val date=TokyoDate.of();val p=sp(c);val pending=p.getString("pending_$date",null)?:return
        p.edit().remove("pending_$date").commit();Logger.i("RETRY","revoked: $reason sourceRun=$pending")
    }

    /** The retry alarm: start the same continue a person would, unless something else holds the phone. */
    @Synchronized fun fire(c:Context,date:String?,sourceRun:String?) {
        if(date==null||sourceRun==null||TokyoDate.of()!=date){
            Logger.i("RETRY","alarm without matching business day")
            return
        }
        val p=sp(c);val pending=p.getString("pending_$date",null)
        if(pending!=sourceRun){Logger.i("RETRY","alarm without matching pending retry for $date");return}
        // A run is already active; it schedules its own follow-up.
        // H14 R5 (review P1-2): today's retry always wins over the evening tomorrow pass; stop it and fire again shortly.
        if(AutoAccessibilityService.isRunning&&AutoAccessibilityService.currentRunId.startsWith("TM")){
            AutoAccessibilityService.instance?.requestStop("today_retry_wins")
            if(Scheduler.scheduleRoutineRetry(c,System.currentTimeMillis()+3*60_000L,date,sourceRun)){Logger.i("RETRY","tomorrow_pass_stopped retry_in=3min sourceRun=$pending");return}
            check(p.edit().remove("pending_$date").putBoolean("nofill_$date",false).commit());Logger.w("RETRY","tomorrow_pass_stopped alarm_not_set pending_withdrawn sourceRun=$pending");return
        }
        if(AutoAccessibilityService.isRunning&&RoutineRetryPolicy.leftToRun(AutoAccessibilityService.currentRunId)){Logger.i("RETRY","alarm_during_active_run left_to_active_run sourceRun=$pending");return}
        val drop=RoutineRetryPolicy.dropReason(pending,Prefs.loadBlocking(c).enabled,AnaProcessRecovery.userStoppedRun(c),
            RoutineRetryPolicy.dayFinished(RoutineStore.read(c,date)?.optString("state"),p.getBoolean("nofill_$date",false)),nowMinute())
        if(drop!=null){p.edit().remove("pending_$date").commit();Logger.i("RETRY","dropped: $drop sourceRun=$pending");return}
        if(AutoAccessibilityService.isRunning||CheckinRuntime.activeApp!=null||!AutoAccessibilityService.isConnected()){
            if(!Scheduler.scheduleRoutineRetry(c,System.currentTimeMillis()+10*60_000L,date,sourceRun)){
                // Review R2: no pending retry is left without an alarm to fire it.
                check(p.edit().remove("pending_$date").putBoolean("nofill_$date",false).commit())
                Logger.w("RETRY","deferral alarm_not_set pending_withdrawn sourceRun=$pending");return
            }
            Logger.i("RETRY","deferred 10min checkin="+CheckinRuntime.activeApp+" connected="+AutoAccessibilityService.isConnected());return
        }
        val waitingForService=p.getBoolean("maint_$date",false)
        // A no-fill retry takes one of its own three, never one of the day's normal attempts.
        val noFill=p.getBoolean("nofill_$date",false)
        // 12/17: started first, counted after (afterRun waits for this lock): a retry that could not start uses no attempt.
        if(AutoAccessibilityService.instance?.startDailyRoutine("auto_retry",runDay=date)!=true){
            Logger.w("RETRY","not_started attempt_kept sourceRun=$pending")
            if(!Scheduler.scheduleRoutineRetry(c,System.currentTimeMillis()+10*60_000L,date,sourceRun))
                check(p.edit().remove("pending_$date").putBoolean("nofill_$date",false).commit())
            return
        }
        check(p.edit().remove("pending_$date").putInt("count_$date",p.getInt("count_$date",0)+if(waitingForService||noFill)0 else 1)
            .putInt("nofill_count_$date",p.getInt("nofill_count_$date",0)+if(noFill)1 else 0).putBoolean("nofill_$date",false).commit())
        Logger.i("RETRY","start attempt="+p.getInt("count_$date",0)+if(noFill)" reward_no_fill="+p.getInt("nofill_count_$date",0) else "")
    }
}
