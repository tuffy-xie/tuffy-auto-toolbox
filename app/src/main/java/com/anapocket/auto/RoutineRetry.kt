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
    private val independent=Regex("(AD|CH|FX)[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    enum class Wait { EARLY, INDEPENDENT, TOMORROW, CHECKIN }
    enum class Admission { STARTED, STALE, EXPIRED, SERVICE_LOST, SERVICE_REPLACED, INDEPENDENT_LATE, OTHER_BUSY, DEBIT_UNVERIFIED, PUBLICATION_LOST }

    fun ticketRefusal(sameDay:Boolean,exact:Boolean,clockValid:Boolean,tooLate:Boolean):Admission?=when{
        !sameDay||!exact||!clockValid->Admission.STALE
        tooLate->Admission.EXPIRED
        else->null
    }

    /** Publish is the synchronous controller state change; only actual OS lifecycle loss can refuse a committed claim. */
    fun admit(latch:Any,refusal:()->Admission?,owner:()->String?,debit:()->Boolean,publish:()->Boolean):Admission=synchronized(latch){
        val active=owner()
        refusal()?.let{return@synchronized it}
        if(active!=null)return@synchronized if(independent.matches(active))Admission.INDEPENDENT_LATE else Admission.OTHER_BUSY
        if(!debit())return@synchronized Admission.DEBIT_UNVERIFIED
        if(publish())Admission.STARTED else Admission.PUBLICATION_LOST
    }

    /** Original 1005 preference transaction; nothing here starts a routine or creates a retry. */
    fun debit(p:android.content.SharedPreferences,date:String,waitingForService:Boolean,noFill:Boolean):Boolean =
        p.edit().remove("pending_$date").putInt("count_$date",p.getInt("count_$date",0)+if(waitingForService||noFill)0 else 1)
            .putInt("nofill_count_$date",p.getInt("nofill_count_$date",0)+if(noFill)1 else 0).putBoolean("nofill_$date",false).commit()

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

    /** Non-authoritative or partial travel reads do not reset the existing no-progress bound. */
    fun progress(c:Context,date:String):String {
        val s=Prefs.loadBlocking(c)
        val menu=TravelSelectionPolicy.queue(TravelSelectionPolicy.categoryOrder,s).joinToString(","){cat->
            val scope=TodayMenuProof.Scope(date,cat,s.kmOf(cat)*1000)
            cat.name+":"+scope.cap+":"+(ChallengeScanStore.todayMenuFingerprint(scope)?:"?")
        }
        val official=runCatching{DayReceiptFacts.counter(c,date).official}.getOrNull()
        return listOf("menu-v1",menu,maxOf(DailyAggregatePass.retryCounter(date)?:-1,official?:-1),
            DayReceiptFacts.login(date,LoginBonusStore.readForDisplay(c,date)).displayState).joinToString("|")
    }

    internal fun comparableProgress(previous:String?,current:String)=
        previous?.split("|")?.let{it.size==4&&it[0]=="menu-v1"}==true&&
            current.split("|").let{it.size==4&&it[0]=="menu-v1"}
    internal fun noProgressStalls(prior:Int,previous:String?,current:String,maintenance:Boolean,runGain:Boolean):Int=
        if(maintenance||runGain||!comparableProgress(previous,current)||nativeProgress(checkNotNull(previous),current))0
        else prior+1
    internal fun nativeProgress(previous:String,current:String):Boolean {
        val old=previous.split("|");val new=current.split("|")
        if(old.size!=4||new.size!=4||old[0]!="menu-v1"||new[0]!="menu-v1")return false
        fun columns(v:String)=v.split(",").mapNotNull{x->
            val parts=x.split(":");if(parts.size==3)(parts[0]+":"+parts[1]) to parts[2] else null
        }.toMap()
        val a=columns(old[1]);val b=columns(new[1])
        if(a.keys==b.keys&&a.any{(k,value)->TodayMenuProof.disappeared(value,b[k])})return true
        val before=old[2].toIntOrNull()?:-1;val after=new[2].toIntOrNull()?:-1
        return DailyAggregatePass.retryObservedGain(before,after)||(old[3]!="REWARD_CONFIRMED"&&new[3]=="REWARD_CONFIRMED")
    }

    /** Called when a routine run ends; schedules the next retry or records why there is none. */
    @Synchronized fun afterRun(c:Context,run:String,state:String,detail:String,runDay:String=TokyoDate.of()) {
        try {
            // H14 X3 (Codex X1 review a4): the run's own day; a run that ended after midnight closes its own day's keys and
            // never queues a retry, which would fire as the next day's run (RoutineRetryPolicy.crossedMidnight).
            val date=runDay;val p=sp(c);val crossed=RoutineRetryPolicy.crossedMidnight(runDay,TokyoDate.of())
            val last=p.getString("fp_$date",null)
            val current=progress(c,date).split("|").toMutableList()
            val old=last?.split("|")?.takeIf{it.size==current.size}
            val previousAd=old?.takeIf{it.firstOrNull()=="menu-v1"}?.getOrNull(2)?.toIntOrNull()?.takeIf{it in 0..DAILY_AD_LIMIT}
            val observedAd=current[2].toIntOrNull()?.takeIf{it in 0..DAILY_AD_LIMIT}
            // An unknown reading after Android restarted must not erase the last proven same-day baseline.
            current[2]=maxOf(previousAd?:-1,observedAd?:-1).toString()
            val fp=current.joinToString("|")
            val maintenance=RoutineRetryPolicy.maintenance(detail)
            val attempts=p.getInt("count_$date",0)
            // The first stop of the day has nothing to compare with; later ones count only when nothing moved.
            // Maintenance never counts as a stall, and resets the run of stalls before it.
            val stalls=noProgressStalls(p.getInt("stall_$date",0),last,fp,maintenance,DailyAggregatePass.provedRunGain(date,run))
            val selection=Prefs.retrySettingsBlocking(c);val safety=AccountSafetyStore.pending(c)!=null;val on=selection.selected;val userStopped=AnaProcessRecovery.userStoppedRun(c)==run
            val normal=RoutineRetryPolicy.nextDelay(state,detail,watchdogRun==run,attempts,stalls,nowMinute(),safety,on,userStopped)
            val reward=RewardClaimStore.read(c,date)
            val noFill=if(normal!=null)null else RoutineRetryPolicy.rewardNoFillDelay(state,reward?.optString("state"),
                reward?.optString("detail"),p.getInt("nofill_count_$date",0),nowMinute(),safety,on,userStopped)
            val delay=if(crossed)null else normal?:noFill
            if(crossed)Logger.i("RETRY","run=$run run_day=$runDay crossed_midnight no_retry")
            // Review I7 + R2: maintenance mark, fingerprint, stall count, no-fill mark and pending retry are ONE commit.
            // The retry that follows a maintenance stop does not take one of the day's attempts (see fire).
            val commit=RoutineRetryPolicy.afterRunCommit(run,maintenance,fp,stalls,delay,noFill!=null)
            write(p,date,commit,selection.epoch)
            if(delay==null){Logger.i("RETRY","run=$run state=$state no_retry attempts=$attempts stalls=$stalls");return}
            if(noFill!=null)Logger.i("RETRY","run=$run reward_no_fill retry="+(p.getInt("nofill_count_$date",0)+1))
            // Codex X3 review b2: the day may have turned during the ledger I/O above; re-check on the same clock as `at`.
            val now=System.currentTimeMillis()
            if(RoutineRetryPolicy.crossedMidnight(runDay,TokyoDate.of(now))){write(p,date,RoutineRetryPolicy.withdrawn(commit),selection.epoch)
                Logger.i("RETRY","run=$run run_day=$runDay crossed_midnight_before_alarm pending_withdrawn");return}
            val at=now+delay*60_000L
            if(!Scheduler.scheduleRoutineRetry(c,at,date,run)){
                write(p,date,RoutineRetryPolicy.withdrawn(commit),selection.epoch)
                Logger.w("RETRY","run=$run alarm_not_set pending_withdrawn no_retry");return
            }
            Logger.i("RETRY","run=$run state=$state next_in=${delay}min attempt=${attempts+1} stalls=$stalls")
        }catch(e:Exception){Logger.w("RETRY","schedule failed: "+e.javaClass.simpleName)}
    }
    private fun write(p:android.content.SharedPreferences,date:String,w:RoutineRetryPolicy.AfterRunCommit,epoch:String){
        check(p.edit().remove("selection_due_$date").remove("selection_armed_$date").remove("selection_timeout_$date").remove("selection_review_$date").apply{if(w.pendingRun==null)remove("selection_epoch_$date") else putString("selection_epoch_$date",epoch)}.remove("ind_source_$date").remove("ind_at_$date").putBoolean("maint_$date",w.maintenance).putString("fp_$date",w.fingerprint).putInt("stall_$date",w.stalls)
            .putBoolean("nofill_$date",w.noFillMark).apply{if(w.pendingRun==null)remove("pending_$date") else putString("pending_$date",w.pendingRun)}.commit())
    }

    /** H14 R5: a same-day retry (normal or reward no-fill) is still queued; the evening tomorrow pass waits for it. */
    internal fun pendingToday(c:Context,selection:RetrySettings):Boolean{
        if(!selection.selected)return false // tomorrow-only never reads the unrelated retry store
        return storeRead {
            val day=TokyoDate.of();val p=sp(c);val src=p.getString("pending_"+day,null)
            src!=null&&RegularRetrySelection.permits(p,day,src,selection)
        }?:true // in BOTH mode, an unreadable owner's state is not proof it is safe to preempt
    }

    internal fun alarmEpoch(c:Context,date:String,source:String)=RegularRetrySelection.ticketEpoch(sp(c),date,source)
    private inline fun <T> storeRead(op:()->T):T?=try{op()}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:java.io.IOException){null}catch(e:SecurityException){null}
        catch(e:ClassCastException){null}catch(e:IllegalStateException){null}

    /** Turning the schedule off withdraws today's queued retry at once, so turning it back on cannot revive it. */
    @Synchronized fun revoke(c:Context,reason:String){
        val date=TokyoDate.of();val p=sp(c);val pending=p.getString("pending_$date",null)?:return
        p.edit().remove("pending_$date").commit();Logger.i("RETRY","revoked: $reason sourceRun=$pending")
    }

    /** The retry alarm: start the same continue a person would, unless something else holds the phone. */
    @Synchronized fun fire(c:Context,date:String?,sourceRun:String?,epoch:String?=null) {
        if(date==null||sourceRun==null||TokyoDate.of()!=date){
            Logger.i("RETRY","alarm without matching business day")
            return
        }
        val p=storeRead{sp(c)}?:return
        if(storeRead{RegularRetrySelection.delivered(p,date,sourceRun,epoch)}!=true){Logger.i("RETRY","stale or unreadable retry delivery day=$date");return}

        fun neutral():String{
            val result=RegularRetrySelection.defer(p,date,sourceRun,{System.currentTimeMillis()},{TokyoDate.of(it)},RegularRetrySelection::endOf){
                Scheduler.scheduleRoutineRetry(c,it,date,sourceRun)
            }
            Logger.i("RETRY","settings_transition_retry="+result+" day="+date)
            return result
        }
        fun deferSelection(){if(storeRead{neutral();true}!=true)Logger.w("RETRY","settings_deferral_unverified")}
        RegularRetrySelection.fence.delivery(::deferSelection){
            val read=storeRead{Pair(true,Prefs.retrySelectionForAlarm(c))}
            if(read==null){Logger.w("RETRY","selection_storage_unavailable manual_review no_new_action");return@delivery}
            val selection=read.second
            if(selection==null){
                val now=System.currentTimeMillis()
                val result=storeRead{RegularRetrySelection.onReadTimeout(p,date,sourceRun,epoch,now,{TokyoDate.of(it)},
                    RegularRetrySelection.endOf(now),::neutral)}
                Logger.w("RETRY","selection_read_timeout result="+(result?:"storage_unavailable")+" day="+date)
                return@delivery
            }
            if(TokyoDate.of()!=date)return@delivery
            val permitted=storeRead{RegularRetrySelection.permits(p,date,sourceRun,selection)}
            if(permitted!=true){
                val cleared=permitted==false&&storeRead{RegularRetrySelection.clearExact(p,date,sourceRun)}==true
                Logger.i("RETRY","old_selection_or_unreadable_ignored day="+date+" withdrawn="+cleared);return@delivery
            }
            val at=storeRead{RegularRetrySelection.due(p,date,sourceRun)}?:return@delivery
            val now=System.currentTimeMillis()
            if(at>0L&&!RegularRetrySelection.validTrackedTime(p,date,sourceRun,now,RegularRetrySelection.endOf(now))){
                storeRead{RegularRetrySelection.clearExact(p,date,sourceRun)};return@delivery
            }
            if(at>now){deferSelection();return@delivery}
            fireSelected(c,p,date,sourceRun,epoch?:RetrySettings.INITIAL,now)
        }
    }
    private fun fireSelected(c:Context,p:android.content.SharedPreferences,date:String,sourceRun:String,receivedEpoch:String,enteredWall:Long){
        val pending=sourceRun
        // Snapshot is published once by the service running setter; never combine a stale id with a second busy read.
        val active=AutoAccessibilityService.activeRunForRetry
        fun marker()=if(p.getString("ind_source_$date",null)==sourceRun)p.getLong("ind_at_$date",0L) else 0L
        val wait=IndependentRetryCollision.wait(active,marker(),System.currentTimeMillis(),CheckinRuntime.activeApp!=null||!AutoAccessibilityService.isConnected())
        fun collisionPort(reason:IndependentRetryCollision.Wait?):IndependentRetryCollision.Port{
            fun current()=TokyoDate.of()==date&&RegularRetrySelection.delivered(p,date,sourceRun,receivedEpoch)
            return object:IndependentRetryCollision.Port{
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
                    return IndependentRetryCollision.Ticket(TokyoDate.of(checkedAt),pend.takeIf{
                        RegularRetrySelection.delivered(p,date,sourceRun,receivedEpoch)
                    },checkedAt,clock.timeInMillis,marker(),reject)
                }
                override fun arm(at:Long)=current()&&at>System.currentTimeMillis()&&Scheduler.scheduleRoutineRetry(c,at,date,sourceRun)
                override fun record(at:Long){if(current()){
                    if(!RegularRetrySelection.recordHandback(p,date,sourceRun,at,System.currentTimeMillis()))Logger.w("RETRY","settings_handoff_marker_unverified")
                    if(!p.edit().putString("ind_source_$date",sourceRun).putLong("ind_at_$date",at).commit())
                        Logger.w("RETRY","independent_alarm_armed_marker_write_failed sourceRun=$sourceRun")
                    else Logger.i("RETRY","independent_defer=$reason due=$at sourceRun=$sourceRun")
                }}
                override fun withdraw(why:String){if(current()){
                    check(p.edit().remove("pending_$date").putBoolean("nofill_$date",false).remove("ind_source_$date").remove("ind_at_$date").commit())
                    Logger.i("RETRY","independent_pending_withdrawn reason=$why sourceRun=$sourceRun")
                }}
            }
        }
        if(wait!=null){IndependentRetryCollision.handle(date,sourceRun,wait,collisionPort(wait));return}
        val trackedIdle=if(active==null&&marker()>0L)collisionPort(null) else null

        // A run is already active; it schedules its own follow-up.
        fun nextHandback(minutes:Int):Long? {
            val now=System.currentTimeMillis()
            val at=RegularRetrySelection.handbackAt(p,date,sourceRun,now,RegularRetrySelection.endOf(now),minutes)
            if(at==null&&TokyoDate.of()==date)RegularRetrySelection.clearExact(p,date,sourceRun)
            return at?.takeIf{TokyoDate.of()==date}
        }
        fun armHandback(at:Long):Boolean{
            if(!Scheduler.scheduleRoutineRetry(c,at,date,sourceRun))return false
            if(!RegularRetrySelection.recordHandback(p,date,sourceRun,at,System.currentTimeMillis()))Logger.w("RETRY","settings_handoff_marker_unverified")
            return true
        }
        // H14 R5 (review P1-2): today's retry always wins over the evening tomorrow pass; stop it and fire again shortly.
        if(active?.startsWith("TM")==true&&AutoAccessibilityService.isRunning&&AutoAccessibilityService.currentRunId==active){
            val at=nextHandback(3)?:return
            if(RegularRetrySelection.due(p,date,sourceRun)>0L){
                val now=System.currentTimeMillis()
                if(TokyoDate.of(now)!=date)return
                if(!RegularRetrySelection.mayStopTrackedTomorrow(now,at,RegularRetrySelection.endOf(now))){
                    RegularRetrySelection.clearExact(p,date,sourceRun);return
                }
            }
            // The handback lookup cannot lengthen the historical final owner-check -> requestStop interval.
            if(AutoAccessibilityService.isRunning&&AutoAccessibilityService.currentRunId==active)
                AutoAccessibilityService.instance?.requestStop("today_retry_wins")
            if(armHandback(at)){Logger.i("RETRY","tomorrow_pass_stopped retry_in=3min sourceRun=$pending");return}
            check(p.edit().remove("pending_$date").putBoolean("nofill_$date",false).commit());Logger.w("RETRY","tomorrow_pass_stopped alarm_not_set pending_withdrawn sourceRun=$pending");return
        }
        if(active!=null){Logger.i("RETRY","alarm_during_active_run left_to_active_run sourceRun=$pending");return}
        val drop=RoutineRetryPolicy.dropReason(pending,Prefs.loadBlocking(c).enabled,AnaProcessRecovery.userStoppedRun(c),
            RoutineRetryPolicy.dayFinished(RoutineStore.read(c,date)?.optString("state"),p.getBoolean("nofill_$date",false)),nowMinute())
        if(drop!=null){p.edit().remove("pending_$date").commit();Logger.i("RETRY","dropped: $drop sourceRun=$pending");return}
        if(CheckinRuntime.activeApp!=null||!AutoAccessibilityService.isConnected()){
            if(trackedIdle!=null){IndependentRetryCollision.handle(date,sourceRun,IndependentRetryCollision.Wait.CHECKIN,trackedIdle);return}
            val at=nextHandback(10)?:return
            if(!armHandback(at)){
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
        val svc=AutoAccessibilityService.instance
        val lost=LegacyRetryServiceLoss.beforeDebit(svc==null,p,date,sourceRun,receivedEpoch,enteredWall)
        if(lost!=null){Logger.w("RETRY","service_missing_at_debit fact="+lost.name+" no_new_start");return}
        if(svc==null)return
        val result=svc.startScheduledRoutineRetry(date,refusal={
            val edge=System.currentTimeMillis()
            IndependentRetryCollision.ticketRefusal(TokyoDate.of(edge)==date,
                RegularRetrySelection.delivered(p,date,sourceRun,receivedEpoch),edge>=enteredWall,
                nowMinute()>RoutineRetryPolicy.LAST_START_MINUTE||trackedIdle!=null&&edge>=RegularRetrySelection.endOf(edge))
        },debit={IndependentRetryCollision.debit(p,date,waitingForService,noFill)})
        // The exact existing ticket remains pending on collision. Revalidation/arming never runs under the service monitor.
        when(result){
            IndependentRetryCollision.Admission.INDEPENDENT_LATE->{
                val late=IndependentRetryCollision.Wait.INDEPENDENT
                IndependentRetryCollision.handle(date,sourceRun,late,collisionPort(late))
            }
            IndependentRetryCollision.Admission.STARTED->
                Logger.i("RETRY","start attempt="+p.getInt("count_$date",0)+if(noFill)" reward_no_fill="+p.getInt("nofill_count_$date",0) else "")
            IndependentRetryCollision.Admission.OTHER_BUSY->
                Logger.i("RETRY","alarm_during_active_run left_to_active_run sourceRun=$pending")
            IndependentRetryCollision.Admission.EXPIRED->collisionPort(null).withdraw("too_late")
            IndependentRetryCollision.Admission.SERVICE_LOST->{
                val retired=LegacyRetryServiceLoss.beforeDebit(true,p,date,sourceRun,receivedEpoch,enteredWall)
                Logger.w("RETRY","service_missing_at_admission fact="+retired?.name+" no_new_start")
            }
            IndependentRetryCollision.Admission.SERVICE_REPLACED->{
                val queue=IndependentRetryCollision.Wait.CHECKIN
                IndependentRetryCollision.handle(date,sourceRun,queue,collisionPort(queue))
            }
            IndependentRetryCollision.Admission.STALE->Logger.i("RETRY","admission_scope_changed no_debit")
            IndependentRetryCollision.Admission.DEBIT_UNVERIFIED->Logger.w("RETRY","admission_debit_unverified no_new_start")
            IndependentRetryCollision.Admission.PUBLICATION_LOST->Logger.w("RETRY","admission_debit_committed_service_lost_before_publish no_rearm")
        }
    }
}
