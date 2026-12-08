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


/** Neutral deferral only: this port cannot start/stop a task, issue UI or charge a real attempt. */
internal object IndependentRetryCollision {
    private const val SLOT=5*60_000L
    private val independent=Regex("(AD|CH)[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    enum class Wait { EARLY, INDEPENDENT, TOMORROW, CHECKIN }
    fun wait(owner:String?,mark:Long,now:Long,otherBusy:Boolean):Wait?=when{
        mark>now->Wait.EARLY // before every owner decision; even a duplicate during TM cannot preempt it
        owner!=null&&independent.matches(owner)->Wait.INDEPENDENT
        mark>0&&owner?.startsWith("TM")==true->Wait.TOMORROW // actual stop cannot certify eligibility without blocking
        mark>0&&owner==""->Wait.INDEPENDENT // published busy with no identifiable owner: never stop/charge
        mark>0&&owner==null&&otherBusy->Wait.CHECKIN
        else->null // RT, unknown ordinary owner, or a real idle opportunity keep their original arbitration
    }
    data class Ticket(val day:String,val source:String?,val now:Long,val end:Long,val marked:Long,val reject:String?)
    interface Port {fun ticket():Ticket; fun arm(at:Long):Boolean; fun record(at:Long);fun withdraw(why:String)}

    /** Final read immediately before a tracked due ticket re-enters legacy debit/start; no grant is stored. */
    fun release(day:String,source:String,p:Port,owner:()->Pair<String?,Boolean>):Boolean{
        val t=p.ticket()
        if(t.day!=day||t.source!=source||t.marked<=0L)return false
        if(t.reject!=null||t.now>=t.end){p.withdraw(t.reject?:"too_late");return false}
        val (active,otherBusy)=owner()
        val waiting=wait(active,t.marked,t.now,otherBusy)
        if(waiting!=null){handle(day,source,waiting,p);return false}
        return active==null
    }
    fun handle(day:String,source:String,wait:Wait,p:Port){
        fun same(t:Ticket)=t.day==day&&t.source==source
        val t=p.ticket();if(!same(t))return
        if(t.reject!=null){p.withdraw(t.reject);return}

        fun slot(v:Ticket)=minOf(v.now-v.now%SLOT+SLOT,v.end)
        val v=p.ticket();if(!same(v))return
        if(v.reject!=null||v.now>=v.end){p.withdraw(v.reject?:"too_late");return}
        val at=when(wait){
            Wait.EARLY->v.marked.takeIf{it>v.now}?:slot(v) // an early delivery crossed its slot while validating
            Wait.TOMORROW->minOf(v.now+3*60_000L,v.end)
            Wait.CHECKIN->minOf(v.now+10*60_000L,v.end)
            Wait.INDEPENDENT->slot(v)
        }
        if(at>v.end){p.withdraw("invalid_due");return}
        // Arm first. Death before the optional dedup bookkeeping still leaves an alarm plus the original pending source.
        var due=at;var armed=p.arm(due)
        val edge=p.ticket();if(!same(edge))return
        if(edge.reject!=null){p.withdraw(edge.reject);return}
        if(!armed&&due<=edge.now&&edge.now<edge.end){due=slot(edge);armed=p.arm(due)}
        val last=p.ticket();if(!same(last))return
        if(last.reject!=null)p.withdraw(last.reject) else if(armed)p.record(due) else p.withdraw("alarm_not_set")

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
            write(p,date,commit)
            if(delay==null){Logger.i("RETRY","run=$run state=$state no_retry attempts=$attempts stalls=$stalls");return}
            if(noFill!=null)Logger.i("RETRY","run=$run reward_no_fill retry="+(p.getInt("nofill_count_$date",0)+1))
            // Codex X3 review b2: the day may have turned during the ledger I/O above; re-check on the same clock as `at`.
            val now=System.currentTimeMillis()
            if(RoutineRetryPolicy.crossedMidnight(runDay,TokyoDate.of(now))){write(p,date,RoutineRetryPolicy.withdrawn(commit))
                Logger.i("RETRY","run=$run run_day=$runDay crossed_midnight_before_alarm pending_withdrawn");return}
            val at=now+delay*60_000L
            if(!Scheduler.scheduleRoutineRetry(c,at,date,run)){
                write(p,date,RoutineRetryPolicy.withdrawn(commit))
                Logger.w("RETRY","run=$run alarm_not_set pending_withdrawn no_retry");return
            }
            Logger.i("RETRY","run=$run state=$state next_in=${delay}min attempt=${attempts+1} stalls=$stalls")
        }catch(e:Exception){Logger.w("RETRY","schedule failed: "+e.javaClass.simpleName)}
    }
    private fun write(p:android.content.SharedPreferences,date:String,w:RoutineRetryPolicy.AfterRunCommit){
        check(p.edit().remove("ind_source_$date").remove("ind_at_$date").putBoolean("maint_$date",w.maintenance).putString("fp_$date",w.fingerprint).putInt("stall_$date",w.stalls)
            .putBoolean("nofill_$date",w.noFillMark).apply{if(w.pendingRun==null)remove("pending_$date") else putString("pending_$date",w.pendingRun)}.commit())
    }

    /** H14 R5: a same-day retry (normal or reward no-fill) is still queued; the evening tomorrow pass waits for it. */
    fun pendingToday(c:Context)=sp(c).getString("pending_"+TokyoDate.of(),null)!=null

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

        // Snapshot is published once by the service running setter; never combine a stale id with a second busy read.
        val active=AutoAccessibilityService.activeRunForRetry
        fun marker()=if(p.getString("ind_source_$date",null)==sourceRun)p.getLong("ind_at_$date",0L) else 0L
        val wait=IndependentRetryCollision.wait(active,marker(),System.currentTimeMillis(),CheckinRuntime.activeApp!=null||!AutoAccessibilityService.isConnected())
        var trackedIdle:IndependentRetryCollision.Port?=null
        if(wait!=null||active==null&&marker()>0L){
            fun current()=TokyoDate.of()==date&&p.getString("pending_$date",null)==sourceRun
            val port=object:IndependentRetryCollision.Port{
                override fun ticket():IndependentRetryCollision.Ticket {
                    val now=System.currentTimeMillis()
                    val clock=Calendar.getInstance(TimeZone.getTimeZone("Asia/Tokyo")).apply{timeInMillis=now}
                    val minute=clock.get(Calendar.HOUR_OF_DAY)*60+clock.get(Calendar.MINUTE)
                    clock.set(Calendar.HOUR_OF_DAY,RoutineRetryPolicy.LAST_START_MINUTE/60);clock.set(Calendar.MINUTE,RoutineRetryPolicy.LAST_START_MINUTE%60)
                    clock.set(Calendar.SECOND,0);clock.set(Calendar.MILLISECOND,0)
                    val pend=p.getString("pending_$date",null)
                    val settings=Prefs.loadBlocking(c)
                    val reject=RoutineRetryPolicy.dropReason(pend,settings.enabled&&settings.mode.today,AnaProcessRecovery.userStoppedRun(c),
                        RoutineRetryPolicy.dayFinished(RoutineStore.read(c,date)?.optString("state"),p.getBoolean("nofill_$date",false)),minute)
                        ?:if(AccountSafetyStore.pending(c)!=null)"account_safety" else null
                    val checkedAt=System.currentTimeMillis()
                    return IndependentRetryCollision.Ticket(TokyoDate.of(checkedAt),pend,checkedAt,clock.timeInMillis,marker(),reject)
                }
                override fun arm(at:Long)=current()&&at>System.currentTimeMillis()&&Scheduler.scheduleRoutineRetry(c,at,date,sourceRun)
                override fun record(at:Long){if(current()){
                    if(!p.edit().putString("ind_source_$date",sourceRun).putLong("ind_at_$date",at).commit())
                        Logger.w("RETRY","independent_alarm_armed_marker_write_failed sourceRun=$sourceRun")
                    else Logger.i("RETRY","independent_defer=$wait due=$at sourceRun=$sourceRun")
                }}
                override fun withdraw(why:String){if(current()){
                    check(p.edit().remove("pending_$date").putBoolean("nofill_$date",false).remove("ind_source_$date").remove("ind_at_$date").commit())
                    Logger.i("RETRY","independent_pending_withdrawn reason=$why sourceRun=$sourceRun")
                }}
            }
            if(wait!=null){IndependentRetryCollision.handle(date,sourceRun,wait,port);return}
            trackedIdle=port
        }

        // A run is already active; it schedules its own follow-up.
        // H14 R5 (review P1-2): today's retry always wins over the evening tomorrow pass; stop it and fire again shortly.
        if(active?.startsWith("TM")==true&&AutoAccessibilityService.isRunning&&AutoAccessibilityService.currentRunId==active){
            AutoAccessibilityService.instance?.requestStop("today_retry_wins")
            if(Scheduler.scheduleRoutineRetry(c,System.currentTimeMillis()+3*60_000L,date,sourceRun)){Logger.i("RETRY","tomorrow_pass_stopped retry_in=3min sourceRun=$pending");return}
            check(p.edit().remove("pending_$date").putBoolean("nofill_$date",false).commit());Logger.w("RETRY","tomorrow_pass_stopped alarm_not_set pending_withdrawn sourceRun=$pending");return
        }
        if(active!=null){Logger.i("RETRY","alarm_during_active_run left_to_active_run sourceRun=$pending");return}
        val drop=RoutineRetryPolicy.dropReason(pending,Prefs.loadBlocking(c).enabled,AnaProcessRecovery.userStoppedRun(c),
            RoutineRetryPolicy.dayFinished(RoutineStore.read(c,date)?.optString("state"),p.getBoolean("nofill_$date",false)),nowMinute())
        if(drop!=null){p.edit().remove("pending_$date").commit();Logger.i("RETRY","dropped: $drop sourceRun=$pending");return}
        if(CheckinRuntime.activeApp!=null||!AutoAccessibilityService.isConnected()){
            if(trackedIdle!=null){IndependentRetryCollision.handle(date,sourceRun,IndependentRetryCollision.Wait.CHECKIN,trackedIdle);return}
            if(!Scheduler.scheduleRoutineRetry(c,System.currentTimeMillis()+10*60_000L,date,sourceRun)){
                // Review R2: no pending retry is left without an alarm to fire it.
                check(p.edit().remove("pending_$date").putBoolean("nofill_$date",false).commit())
                Logger.w("RETRY","deferral alarm_not_set pending_withdrawn sourceRun=$pending");return
            }
            Logger.i("RETRY","deferred 10min checkin="+CheckinRuntime.activeApp+" connected="+AutoAccessibilityService.isConnected());return
        }
        // Only a previously collision-deferred ticket needs revalidation here. Do not debit from an unbound observation.
        if(trackedIdle!=null&&!IndependentRetryCollision.release(date,sourceRun,trackedIdle){
                AutoAccessibilityService.activeRunForRetry to (CheckinRuntime.activeApp!=null||!AutoAccessibilityService.isConnected())
            })return
        val waitingForService=p.getBoolean("maint_$date",false)
        // A no-fill retry takes one of its own three, never one of the day's normal attempts.
        val noFill=p.getBoolean("nofill_$date",false)
        check(p.edit().remove("pending_$date").putInt("count_$date",p.getInt("count_$date",0)+if(waitingForService||noFill)0 else 1)
            .putInt("nofill_count_$date",p.getInt("nofill_count_$date",0)+if(noFill)1 else 0).putBoolean("nofill_$date",false).commit())
        Logger.i("RETRY","start attempt="+p.getInt("count_$date",0)+if(noFill)" reward_no_fill="+p.getInt("nofill_count_$date",0) else "")
        AutoAccessibilityService.instance?.startDailyRoutine("auto_retry",runDay=date)
    }
}
