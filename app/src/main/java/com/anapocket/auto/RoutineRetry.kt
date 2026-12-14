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
        return listOf(maxed,a.length(),isolated,scans,OfficialAdStore.counter(c,date)?:-1,LoginBonusStore.read(c,date)?.optString("state").orEmpty(),boosts).joinToString("|")
    }

    /** Called when a routine run ends; schedules the next retry or records why there is none. */
    @Synchronized fun afterRun(c:Context,run:String,state:String,detail:String,runDay:String=TokyoDate.of()) {
        try {
            // H14 X3 (Codex X1 review a4): the run's own day; a run that ended after midnight closes its own day's keys and
            // never queues a retry, which would fire as the next day's run (RoutineRetryPolicy.crossedMidnight).
            val date=runDay;val p=sp(c);val crossed=RoutineRetryPolicy.crossedMidnight(runDay,TokyoDate.of())
            val fp=progress(c,date);val last=p.getString("fp_$date",null)
            val maintenance=RoutineRetryPolicy.maintenance(detail)
            val attempts=p.getInt("count_$date",0)
            // The first stop of the day has nothing to compare with; later ones count only when nothing moved.
            // Maintenance never counts as a stall, and resets the run of stalls before it.
            val stalls=if(maintenance)0 else if(last!=null&&last==fp)p.getInt("stall_$date",0)+1 else 0
            val safety=AccountSafetyStore.pending(c)!=null;val on=Prefs.loadBlocking(c).enabled;val userStopped=AnaProcessRecovery.userStoppedRun(c)==run
            val normal=RoutineRetryPolicy.nextDelay(state,detail,watchdogRun==run,attempts,stalls,nowMinute(),safety,on,userStopped)
            val reward=RewardClaimStore.read(c,date)
            val noFill=if(normal!=null)null else RoutineRetryPolicy.rewardNoFillDelay(state,reward?.optString("state"),
                reward?.optString("detail"),p.getInt("nofill_count_$date",0),nowMinute(),safety,on,userStopped)
            val delay=if(crossed)null else normal?:noFill
            if(crossed)Logger.i("RETRY","run=$run run_day=$runDay crossed_midnight no_retry")
            // Review I7 + R2: maintenance mark, fingerprint, stall count, no-fill mark and pending retry are ONE commit.
            // The retry that follows a maintenance stop does not take one of the day's attempts (see fire).
            val commit=RoutineRetryPolicy.afterRunCommit(run,maintenance,fp,stalls,delay,noFill!=null)
            if(delay==null){
                write(p,date,commit)
                Logger.i("RETRY","run=$run state=$state no_retry attempts=$attempts stalls=$stalls");return
            }
            val now=System.currentTimeMillis()
            val at=now+delay*60_000L
            if(RoutineRetryPolicy.crossedMidnight(runDay,TokyoDate.of(now))||TokyoDate.of(at)!=date){
                write(p,date,RoutineRetryPolicy.withdrawn(commit))
                Logger.i("RETRY","run=$run run_day=$runDay crossed_midnight_before_alarm pending_withdrawn");return
            }
            val ticket=RoutineRetryTicket(date,run,at)
            if(!write(p,date,commit,ticket)||!arm(c,p,ticket))return
            if(noFill!=null)Logger.i("RETRY","run=$run reward_no_fill retry="+(p.getInt("nofill_count_$date",0)+1))
            Logger.i("RETRY","run=$run state=$state next_in=${delay}min attempt=${attempts+1} stalls=$stalls")
        }catch(e:Exception){Logger.w("RETRY","schedule failed: "+e.javaClass.simpleName)}
    }

    private fun arm(c:Context,p:android.content.SharedPreferences,ticket:RoutineRetryTicket):Boolean {
        if(RoutineRetryTicket.read(p,ticket.day)!=ticket)return false
        if(Scheduler.scheduleRoutineRetry(c,ticket))return RoutineRetryTicket.read(p,ticket.day)==ticket
        val withdrawn=ticket.withdraw(p)
        Logger.w("RETRY","alarm_not_set withdrawn=$withdrawn")
        return false
    }

    private fun write(p:android.content.SharedPreferences,date:String,w:RoutineRetryPolicy.AfterRunCommit,
                      ticket:RoutineRetryTicket?=null):Boolean {
        val edit=p.edit().putBoolean("maint_$date",w.maintenance).putString("fp_$date",w.fingerprint)
            .putInt("stall_$date",w.stalls).putBoolean("nofill_$date",w.noFillMark)
        check(w.pendingRun==ticket?.source)
        if(ticket==null){check(RoutineRetryTicket.clear(edit,date).commit());return true}
        val saved=ticket.save(p,edit,null)
        if(!saved)Logger.w("RETRY","registration not confirmed; no alarm issued")
        return saved
    }

    /** Unversioned or malformed rows cannot hold tomorrow's pass. */
    @Synchronized fun pendingToday(c:Context)=RoutineRetryTicket.read(sp(c),TokyoDate.of())!=null

    @Synchronized fun revoke(c:Context,reason:String){
        val p=sp(c)
        val ticket=RoutineRetryTicket.read(p,TokyoDate.of())?:return
        if(ticket.withdraw(p))Logger.i("RETRY","revoked: $reason sourceRun="+ticket.source)
    }

    private fun defer(c:Context,p:android.content.SharedPreferences,old:RoutineRetryTicket,minutes:Int):Boolean {
        val at=System.currentTimeMillis()+minutes*60_000L
        if(TokyoDate.of(at)!=old.day){old.withdraw(p);return false}
        val ticket=RoutineRetryTicket(old.day,old.source,at)
        if(!ticket.save(p,p.edit(),old)){
            Logger.w("RETRY","deferral not confirmed; no alarm issued");return false
        }
        return arm(c,p,ticket)
    }

    /** A retry can only consume the current, due 1005 ticket. */
    @Synchronized internal fun fire(c:Context,ticket:RoutineRetryTicket?,arrived:Long) {
        val p=sp(c)
        val date=TokyoDate.of()
        if(ticket==null||ticket.day!=date||TokyoDate.of(arrived)!=date||ticket!=RoutineRetryTicket.read(p,date))return
        val drop=RoutineRetryPolicy.dropReason(ticket.source,Prefs.loadBlocking(c).enabled,AnaProcessRecovery.userStoppedRun(c),
            RoutineRetryPolicy.dayFinished(RoutineStore.read(c,date)?.optString("state"),p.getBoolean("nofill_$date",false)),nowMinute())
        if(drop!=null){
            if(ticket.withdraw(p))Logger.i("RETRY","dropped: $drop sourceRun="+ticket.source)
            return
        }
        when(ticket.delivery(RoutineRetryTicket.read(p,date),arrived,System.currentTimeMillis())){
            RoutineRetryTicket.Delivery.IGNORE->return
            RoutineRetryTicket.Delivery.REARM_SAME->{arm(c,p,ticket);return}
            RoutineRetryTicket.Delivery.READY->Unit
        }
        val service=AutoAccessibilityService.instance
        if(AutoAccessibilityService.isRunning){
            val owner=AutoAccessibilityService.currentRunId
            if(owner.startsWith("TM")){
                // Keep today's original priority, but do not interrupt anyone until
                // this 3-minute successor is actually scheduled and the owner is unchanged.
                if(defer(c,p,ticket,3)){
                    if(service!=null && AutoAccessibilityService.instance===service &&
                        AutoAccessibilityService.isRunning && AutoAccessibilityService.currentRunId==owner)
                        service.requestStop("today_retry_wins")
                    Logger.i("RETRY","retry_in=3min sourceRun="+ticket.source)
                }
            }else Logger.i("RETRY","alarm_during_active_run left_to_active_run sourceRun="+ticket.source)
            return
        }
        if(CheckinRuntime.activeApp!=null||service==null){
            if(defer(c,p,ticket,10))Logger.i("RETRY","deferred 10min checkin="+CheckinRuntime.activeApp+" connected="+AutoAccessibilityService.isConnected())
            return
        }
        val noFill=p.getBoolean("nofill_$date",false)
        if(!ticket.consume(p)){
            Logger.w("RETRY","retry commit unconfirmed; no start");return
        }
        Logger.i("RETRY","start attempt="+p.getInt("count_$date",0)+if(noFill)" reward_no_fill="+p.getInt("nofill_count_$date",0) else "")
        service.startDailyRoutine("auto_retry",runDay=date)
    }
}
