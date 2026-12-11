package com.anapocket.auto

data class RoutineStepResult(
    val state:String,
    val detail:String,
    val continueRun:Boolean=true,
    val blockedReason:String=""
)
data class RoutineOutcome(val state:String,val detail:String,val steps:Map<String,RoutineStepResult>)
interface RoutinePort {
    fun connected():Boolean = true
    fun stopped():Boolean
    fun sameDate():Boolean
    suspend fun progress(stage:String,result:RoutineStepResult)
    suspend fun startup():RoutineStepResult
    suspend fun challenges():RoutineStepResult
    /** R4h (user 12/03): limited tasks right after the regular travel step, before the 25 daily ads. Null = not run this time.
     *  It never stops the day and never makes it BLOCKED. */
    suspend fun limited(travel:RoutineStepResult?):RoutineStepResult? = null
    suspend fun ads():RoutineStepResult
    /** Revisit stages held by the original ad only after the official daily quota is verified. */
    suspend fun afterAds(travel:RoutineStepResult?):Map<String,RoutineStepResult> = emptyMap()
    /** Observational handoff only; a waiting reward step has not begun and must not navigate. */
    fun nativeDailyRewardDeferral():RoutineStepResult?=null
    /** Last, after every other task (user, 11/23). Earlier stopped stages defer it; it never blocks the day. */
    suspend fun rewards(blockedBefore:Boolean):RoutineStepResult = RoutineStepResult("DISABLED","")
}
class RoutineSequence(private val port:RoutinePort) {
    suspend fun run(observedDaily:RoutineStepResult?=null):RoutineOutcome {
        val results=linkedMapOf<String,RoutineStepResult>()
        var halted:RoutineStepResult?=null
        for(stage in listOf("STARTUP","CHALLENGES","LIMITED","ADS","REWARDS")){
            // 11/24: a stopped daily-ad stage (UNKNOWN kept, no replay) lasts all day; the reward stage still runs and checks itself.
            if(halted!=null&&!(stage=="REWARDS"&&results["ADS"]===halted))break
            if(!port.connected())return RoutineOutcome("BLOCKED","accessibility_disconnected",results)
            if(port.stopped())return RoutineOutcome("STOPPED","已按请求停止",results)
            if(!port.sameDate())return RoutineOutcome("BLOCKED","手机任务日期已变化，下次使用新日期",results)
            if(stage=="LIMITED"){
                val r=port.limited(results["CHALLENGES"])?:continue
                if(DailyNativePosition.waiting(r)){
                    results[stage]=r;port.progress(stage,r);halted=r;break
                }
                val kept=r.copy(state=if(r.state=="BLOCKED")"UNCONFIRMED" else r.state,continueRun=true)
                results[stage]=kept;port.progress(stage,kept);continue
            }
            if(stage=="REWARDS"&&results["ADS"]?.state=="BLOCKED"){
                val hold=port.nativeDailyRewardDeferral()
                if(hold!=null){
                    results[stage]=hold;port.progress(stage,hold);continue
                }
            }
            port.progress(stage,RoutineStepResult("RUNNING",RoutinePolicy.stageLabel(stage)))
            val result=when(stage){"STARTUP"->port.startup();"CHALLENGES"->port.challenges();"ADS"->observedDaily?:port.ads()
                else->port.rewards(results.values.any{it.state=="BLOCKED"}).let{if(it.continueRun||RewardClaimPolicy.waiting(it))it else it.copy(continueRun=true)}}
            results[stage]=result;port.progress(stage,result)
            if(NativeResumeEpisode.held(result)||DailyNativePosition.waiting(result)||RewardClaimPolicy.waiting(result)){halted=result;break}
            if(!port.connected())return RoutineOutcome("BLOCKED","accessibility_disconnected",results)
            if(stage=="ADS"&&result.continueRun&&!port.stopped()&&port.sameDate()){
                val reviewed=port.afterAds(results["CHALLENGES"])
                results.putAll(reviewed)
                val retained=reviewed.values.firstOrNull{NativeResumeEpisode.held(it)||DailyNativePosition.waiting(it)||RewardClaimPolicy.waiting(it)}
                if(retained!=null){halted=retained;break}
            }
            if(!result.continueRun){if(port.stopped())return RoutineOutcome("STOPPED",result.detail,results);halted=result}
        }
        halted?.let{return RoutineOutcome(if(port.stopped())"STOPPED" else "BLOCKED",it.detail,results)}
        if(port.stopped())return RoutineOutcome("STOPPED","已按请求停止",results)
        if(!port.sameDate())return RoutineOutcome("BLOCKED","手机任务日期已变化，下次使用新日期",results)
        // A stage may stop yet let a later, independent stage run (travel blocked, daily ads still done); the day stays unfinished.
        results.values.firstOrNull{it.state=="BLOCKED"}?.let{return RoutineOutcome("BLOCKED",it.detail,results)}
        if(results.values.any{it.state=="PARTIALLY_COMPLETED"})return RoutineOutcome("PARTIALLY_COMPLETED","独立任务已处理；部分接取或Boost仍待核对，原回执保留",results)
        return RoutineOutcome("DONE","今日流程已处理",results)
    }
}

/**
 * Codex review B7: the day's result is decided again right before it is saved. Work that ran after the sequence (the badge
 * video) may have been stopped, or the date may have changed meanwhile: a finished-looking result is then never saved as one.
 */
object RoutineFinalPolicy {
    fun settle(o:RoutineOutcome,stopped:Boolean,sameDay:Boolean):RoutineOutcome = when{
        o.state !in setOf("DONE","PARTIALLY_COMPLETED")->o
        stopped->o.copy(state="STOPPED",detail="收尾前已按请求停止；"+o.detail)
        !sameDay->o.copy(state="BLOCKED",detail="收尾前手机任务日期已变化；"+o.detail)
        else->o
    }
    /** A result changed by the last check never carries the summary built for the finished-looking one. */
    // Codex review B10: never carries the earlier (finished-looking) detail text, only the state and the reason of the change.
    fun changedSummary(o:RoutineOutcome)="今日流程未完成（"+o.state+"）："+
        (if(o.state=="STOPPED")"收尾前已按请求停止" else "收尾前手机任务日期已变化")+"\n逐项结果见各阶段记录，原观看记录保留，未重播"
}

/** Old unknown rows do not block a capped day; unknowns created by this run do. */
object RoutineAdCompletion {
    fun allowed(limitReached:Boolean, blockedReason:String, own:List<Pair<Boolean,Boolean>>):Boolean =
        own.all{it.first && it.second} && (limitReached || (blockedReason.isBlank() && own.isNotEmpty()))
}
