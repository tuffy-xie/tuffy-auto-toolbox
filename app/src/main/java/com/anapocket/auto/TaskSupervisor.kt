package com.anapocket.auto

import android.content.Context
import android.content.SharedPreferences

/** What the supervisor decided for one requested ANA restart. Only [allowed] lets the caller go on to remove/reopen ANA. */
data class SupervisorDecision(val allowed:Boolean,val reason:String,val restartsWithoutProgress:Int,val scope:String,val date:String) {
    fun logLine(run:String)=LogRedaction.line("SUPERVISOR "+(if(allowed)"ALLOW" else "EXIT")+" scope=$scope date=$date run=$run"+
        " restartsWithoutProgress=$restartsWithoutProgress reason=$reason")
}

/**
 * H14 R4 (task supervisor). 12/1 night: ANA was removed from Recents and reopened again and again (reward ad not started,
 * one restart per card, up to the daily cap) while nothing new was claimed. The supervisor sits in front of every ANA
 * restart entry and counts restarts that follow each other with an unchanged progress value (claimed rewards for the
 * reward step; the routine progress fingerprint for the other restarts).
 *
 * - At most [MAX_RESTARTS_WITHOUT_PROGRESS] restarts in a row may share one progress value; the next request makes the
 *   supervisor EXIT for that scope and business day: it is refused and the exit is written down with its reason.
 * - The exit is durable and survives process death and a new controller; it lifts only when the progress value changes.
 * - Write-ahead: a restart is allowed only after its count is committed. A failed commit refuses the restart (fail closed).
 * - It only ever refuses. It never taps, claims, views or infers anything, and never changes a task or ad ledger.
 */
class TaskSupervisor(private val prefs:SharedPreferences,private val limit:Int=MAX_RESTARTS_WITHOUT_PROGRESS,private val now:()->Long={System.currentTimeMillis()}) {
    companion object {
        const val MAX_RESTARTS_WITHOUT_PROGRESS=2
        const val REWARD_RESTART="reward_restart"
        const val ANA_RESTART="ana_restart"
        const val EXIT_REASON="no_progress_after_restarts"
        const val EXITED_REASON="supervisor_exited_no_progress"
        const val NOT_DURABLE_REASON="supervisor_state_not_durable"
        private val lock=Any()
        fun of(c:Context)=TaskSupervisor(c.getSharedPreferences("ana_task_supervisor_v1",Context.MODE_PRIVATE))
    }
    data class Snapshot(val progress:String?,val restartsWithoutProgress:Int,val exited:Boolean,val reason:String?,val lastRun:String?)
    private fun key(date:String,scope:String,field:String)="sup:$date:$scope:$field"
    fun snapshot(date:String,scope:String)=synchronized(lock){Snapshot(prefs.getString(key(date,scope,"progress"),null),prefs.getInt(key(date,scope,"count"),0),
        prefs.getBoolean(key(date,scope,"exited"),false),prefs.getString(key(date,scope,"reason"),null),prefs.getString(key(date,scope,"lastRun"),null))}

    /** Called right before a restart that has passed its own budget and safety checks; refusal means no restart. */
    fun beforeRestart(date:String,scope:String,progress:String,run:String):SupervisorDecision=synchronized(lock){
        require(date.isNotBlank()&&scope.isNotBlank()){"supervisor_identity_missing"}
        val old=snapshot(date,scope)
        val same=old.progress!=null&&old.progress==progress
        val count=if(same)old.restartsWithoutProgress else 0
        if(same&&old.exited)return@synchronized SupervisorDecision(false,EXITED_REASON,count,scope,date)
        if(count>=limit){
            val durable=prefs.edit().putBoolean(key(date,scope,"exited"),true).putString(key(date,scope,"reason"),EXIT_REASON)
                .putString(key(date,scope,"exitRun"),run).putLong(key(date,scope,"exitAt"),now()).commit()
            return@synchronized SupervisorDecision(false,if(durable)EXIT_REASON else EXIT_REASON+";"+NOT_DURABLE_REASON,count,scope,date)
        }
        val durable=prefs.edit().putString(key(date,scope,"progress"),progress).putInt(key(date,scope,"count"),count+1)
            .putBoolean(key(date,scope,"exited"),false).remove(key(date,scope,"reason")).putString(key(date,scope,"lastRun"),run)
            .putLong(key(date,scope,"lastAt"),now()).commit()
        if(!durable)SupervisorDecision(false,NOT_DURABLE_REASON,count,scope,date)
        else SupervisorDecision(true,if(same)"restart_without_progress" else "progress_changed_or_first",count+1,scope,date)
    }
}

/** The production wiring: the progress values the supervisor compares, and its one log line per decision. */
object AnaRestartSupervision {
    fun rewardProgress(c:Context,date:String)="claimed="+RewardClaimStore.claimed(RewardClaimStore.read(c,date))
    fun routineProgress(c:Context,date:String)=RoutineRetry.progress(c,date)
    fun gate(c:Context,date:String,scope:String,run:String,progress:String):Boolean {
        val d=try{TaskSupervisor.of(c).beforeRestart(date,scope,progress,run)}
            catch(e:Exception){SupervisorDecision(false,"supervisor_error_"+e.javaClass.simpleName,0,scope,date)}
        if(d.allowed)Logger.i("SUPERVISOR",d.logLine(run)) else Logger.w("SUPERVISOR",d.logLine(run))
        return d.allowed
    }
}
