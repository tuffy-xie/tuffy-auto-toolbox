package com.anapocket.auto

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.io.File

data class CheckinConfig(val enabled:Boolean=false,val hour:Int,val minute:Int,val generation:Long=0)

/**
 * Never opens an ANA ledger, settings file or account safety preference.
 * H14 R4: the preferences and the run-log root are injectable so the JVM tests run this very class (a fresh instance over
 * the same file stands for a restarted process); the device constructs it from a Context exactly as before.
 */
class CheckinStore internal constructor(private val prefs:SharedPreferences,private val filesRoot:()->File,val app:CheckinApp) {
    constructor(ctx:Context,app:CheckinApp):this(ctx.getSharedPreferences("checkin_v1_"+app.name,Context.MODE_PRIVATE),{ctx.filesDir},app)
    companion object {
        private val lock=Any()
        fun taskLabel(task:String)=when(task){"points"->"1ポイントミッション";"garagara_daily"->"ガラガラポン日课";"pickup"->"PICKUP";"bonus"->"三项达成额外抽奖";"lottery1"->"ガラガラポン①";"lottery2"->"ガラガラポン②";"checkin"->"14日连续签到";"claim"->"领取昨日解锁奖励";"unlock"->"解锁明日奖励";"bonus_reward"->"ボーナス報酬（每天1次）";SimpleCheckinPolicy.PEPUP_TASK->"步数积分（ポイント獲得する）";SimpleCheckinPolicy.MILES_TASK->"Miles Challenge 每日访问";SimpleCheckinPolicy.MILES_WEEKLY->"每周挑战答题（周一更新）";else->"每日游戏"}
        fun stateLabel(state:String?)=when(state){"SUCCESS"->"完成";"ALREADY_DONE"->"今日已完成";"UNCONFIRMED"->"待核对";"PREEMPTED"->"已让出给ANA";"NEEDS_USER_ACTION"->"需人工处理";"RUNNING"->"执行中";"BLOCKED"->"受阻";null->"未执行";else->"未完成"}
    }
    fun config()=CheckinConfig(prefs.getBoolean("enabled",false),prefs.getInt("hour",app.defaultHour),prefs.getInt("minute",app.defaultMinute),prefs.getLong("generation",0))
    fun configure(c:CheckinConfig)=synchronized(lock){require(c.hour in 0..23&&c.minute in 0..59);val old=config();val changed=old.enabled!=c.enabled||old.hour!=c.hour||old.minute!=c.minute
        check(prefs.edit().putBoolean("enabled",c.enabled).putInt("hour",c.hour).putInt("minute",c.minute).putLong("generation",old.generation+if(changed)1 else 0).commit())
    }
    /** 12/03: いきなり！ステーキ swapped the free daily darts for a slot; the user picks which one the "darts" task plays. */
    fun steakGame()=SteakGame.of(prefs.getString("steak_game",null))
    fun setSteakGame(g:SteakGame){check(prefs.edit().putString("steak_game",g.name).commit())}
    /** The game the official page last proved in auto mode; a resumed, already-entered day is reviewed with that game's flow. */
    fun steakGameSeen()=SteakGame.of(prefs.getString("steak_game_seen",null)).takeIf{it!=SteakGame.AUTO}?:SteakGame.SLOT
    fun setSteakGameSeen(g:SteakGame){if(g!=SteakGame.AUTO)check(prefs.edit().putString("steak_game_seen",g.name).commit())}
    private fun key(task:String,date:String)="task:$date:$task"
    fun read(task:String,date:String=TokyoDate.of()):JSONObject?=prefs.getString(key(task,date),null)?.let{JSONObject(it).also{r->r.put("rewardStage",RewardVerificationPolicy.stage(r.optString("state") in setOf("SUCCESS","ALREADY_DONE"),r.optString("rewardAmount").takeUnless{it=="null"},r.optBoolean("rewardConfirmed"))).put("creditState",RewardVerificationPolicy.credit(r.optBoolean("rewardConfirmed"),r.optString("failureReason").contains("due_")||r.optString("failureReason").contains("pending_credit")))}}
    fun update(task:String,run:String,state:CheckinState,reason:String="",rewardType:String="",amount:String?=null,confirmed:Boolean=false,evidence:String="",reserved:Boolean?=null,date:String=TokyoDate.of(),extra:(JSONObject)->Unit={}):JSONObject = synchronized(lock) {
        val old=read(task,date)
        // Preserve already proved results, including during cancellation and crash reconciliation.
        if(old?.optString("state") in setOf("SUCCESS","ALREADY_DONE")){
            if(old!!.optString("state")!=state.name)log(run,"WRITE_KEPT_PROVED task=$task proved="+old.optString("state")+" requested="+state)
            return@synchronized old
        }
        if(state==CheckinState.PREEMPTED&&old!=null&&old.optString("runId")!=run){log(run,"WRITE_KEPT_OTHER_RUN task=$task requested=PREEMPTED");return@synchronized old}
        // H14 R4: identity, dispatch reservation and attribution rules (CheckinWriteGuard); every refusal is reported.
        val verdict=CheckinWriteGuard.check(task,date,task in tasks(),old?.let{guardRow(it)},state,run,evidence,reserved)
        if(!verdict.accepted){
            reject(task,date,run,state,verdict.reason)
            return@synchronized old?:JSONObject().put("taskId",task).put("businessDate",date).put("writeRejected",verdict.reason)
        }
        val row=old?:JSONObject().put("appId",app.pkg).put("businessDate",date).put("taskId",task).put("startedAt",System.currentTimeMillis()).put("rewardType",when(app){CheckinApp.RAKUTEN->"楽天ポイント";CheckinApp.TIKTOK->"TikTokポイント";CheckinApp.PEPUP->"Pepポイント";CheckinApp.ANAMILE->"抽選券";else->"肉マネークーポン（円）"}).put("rewardAmount",JSONObject.NULL).put("evidenceId","")
        val history=row.optJSONArray("history")?:org.json.JSONArray()
        history.put(JSONObject().put("runId",run).put("at",System.currentTimeMillis()).put("state",state.name).put("reason",reason)
            .apply{if(verdict.attribution!=null)put("attribution",verdict.attribution).put("dispatchRunId",verdict.dispatchRun)})
        row.put("history",org.json.JSONArray().also{a->for(i in maxOf(0,history.length()-80) until history.length())a.put(history.get(i))})
        row.put("runId",run).put("state",state.name).put("failureReason",reason)
        if(state==CheckinState.RUNNING)row.put("configurationGeneration",config().generation)
        if(state!=CheckinState.RUNNING)row.put("completedAt",System.currentTimeMillis()) else row.remove("completedAt")
        if(rewardType.isNotEmpty())row.put("rewardType",rewardType)
        if(amount!=null)row.put("rewardAmount",amount)
        if(confirmed)row.put("rewardConfirmed",true) else if(!row.has("rewardConfirmed"))row.put("rewardConfirmed",false)
        if(evidence.isNotEmpty())row.put("evidenceId",evidence)
        if(reserved!=null)row.put("reserved",reserved)
        // A settled dispatch names the execution that sent it and the one that settled it (same commit as the state).
        if(verdict.attribution!=null)row.put("settlementAttribution",verdict.attribution).put("attributedDispatchRunId",verdict.dispatchRun).put("settledByRunId",run)
        extra(row)
        check(prefs.edit().putString(key(task,date),row.toString()).putLong("lastAt",System.currentTimeMillis()).commit())
        log(run,"TASK "+task+" "+state+" "+reason)
        row
    }
    fun tasks()=when(app){CheckinApp.RAKUTEN->listOf("points","garagara_daily","pickup","bonus","lottery1","lottery2");CheckinApp.TIKTOK->TikTokCheckinPolicy.TASKS;CheckinApp.PEPUP->listOf(SimpleCheckinPolicy.PEPUP_TASK);CheckinApp.ANAMILE->listOf(SimpleCheckinPolicy.MILES_TASK,SimpleCheckinPolicy.MILES_WEEKLY);else->listOf("darts")}
    fun olderTaskExists(task:String,date:String)=prefs.all.keys.any{k->
        k.startsWith("task:")&&k.endsWith(":"+task)&&k.substringAfter("task:").substringBefore(":").let{it.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))&&it<date}
    }
    fun pickupStep(run:String,date:String,remaining:Int):Boolean=synchronized(lock){
        val row=read("pickup",date)?:return@synchronized false
        val previous=if(row.has("submittedRemaining"))row.optInt("submittedRemaining") else null
        if(!row.optBoolean("reserved")||!CheckinReceiptPolicy.canAdvancePickup(remaining,previous))return@synchronized false
        row.put("submittedRemaining",remaining).put("lastChoiceAt",System.currentTimeMillis()).put("phase","BROWSING_SUBMITTED")
        check(prefs.edit().putString(key("pickup",date),row.toString()).commit());log(run,"PICKUP_CHOICE remainingBefore="+remaining+" neutralSkip=true");true
    }
    fun pickupNext(run:String,date:String,remaining:Int):Boolean=synchronized(lock){
        val row=read("pickup",date)?:return@synchronized false
        val key="PR_NEXT:"+remaining
        if(!row.optBoolean("reserved")||row.optString("submittedNavigation")==key)return@synchronized false
        row.put("submittedNavigation",key).put("navigationAt",System.currentTimeMillis())
        check(prefs.edit().putString(this.key("pickup",date),row.toString()).commit());log(run,"PICKUP_PR_NEXT remaining="+remaining);true
    }
    fun submitDartsPull(run:String,date:String):Boolean=synchronized(lock){
        val row=read("darts",date)?:return@synchronized false
        if(row.optString("phase")!="START_SUBMITTED"||row.optBoolean("pullSubmitted"))return@synchronized false
        row.put("pullSubmitted",true).put("pullSubmittedAt",System.currentTimeMillis()).put("pullRunId",run).put("pullSubmissionSchemaVersion",2)
        check(prefs.edit().putString(key("darts",date),row.toString()).commit());log(run,"DARTS_PULL_SUBMITTED sameStartedGame=true");true
    }
    fun submitBonusStop(run:String,date:String):Boolean=synchronized(lock){
        val row=read("bonus",date)?:return@synchronized false
        if(row.optString("phase")!="START_SUBMITTED"||!row.optBoolean("reserved")||row.optBoolean("stopSubmitted")||row.optString("state") in setOf("SUCCESS","ALREADY_DONE"))return@synchronized false
        row.put("stopSubmitted",true).put("stopSubmittedAt",System.currentTimeMillis()).put("stopRunId",run)
        check(prefs.edit().putString(key("bonus",date),row.toString()).commit());log(run,"BONUS_STOP_SUBMITTED sameStartedDraw=true");true
    }
    /** 12/24: opening the claim page once more. Refused once its own 今すぐ受け取る was sent (also by an older version). */
    fun reopenClaimPage(run:String,date:String):Boolean=synchronized(lock){
        val row=read("claim",date)?:return@synchronized false
        val history=row.optJSONArray("history")
        val sentBefore=history!=null&&(0 until history.length()).any{history.getJSONObject(it).optString("reason")==TikTokCheckinPolicy.COLLECT_NOT_SEEN}
        if(!row.optBoolean("reserved")||row.optBoolean("collectSubmitted")||sentBefore||row.optInt("pageOpens",1)>=TikTokCheckinPolicy.CLAIM_PAGE_OPENS||
            row.optString("state") in setOf("SUCCESS","ALREADY_DONE")){log(run,"CLAIM_REOPEN_REFUSED collectSubmitted="+(row.optBoolean("collectSubmitted")||sentBefore)+" opens="+row.optInt("pageOpens",1));return@synchronized false}
        row.put("pageOpens",row.optInt("pageOpens",1)+1)
        check(prefs.edit().putString(key("claim",date),row.toString()).commit());log(run,"CLAIM_PAGE_REOPEN opens="+row.optInt("pageOpens"));true
    }
    /** Stored before the one press of 今すぐ受け取る; never granted twice. */
    fun submitCollect(run:String,date:String):Boolean=synchronized(lock){
        val row=read("claim",date)?:return@synchronized false
        if(!row.optBoolean("reserved")||row.optBoolean("collectSubmitted")||row.optString("state") in setOf("SUCCESS","ALREADY_DONE"))return@synchronized false
        row.put("collectSubmitted",true).put("collectSubmittedAt",System.currentTimeMillis()).put("submissionRunId",run)
        check(prefs.edit().putString(key("claim",date),row.toString()).commit());log(run,"TIKTOK_COLLECT_PAGE_TAP");true
    }
    /** One known R46 preflight bug: screenshot_3 was thrown before dispatchGesture was reachable. */
    fun reconcileUnissuedDartsPull(run:String,date:String,actualArrowStillReady:Boolean):Boolean=synchronized(lock){
        val row=read("darts",date)?:return@synchronized false
        val history=row.optJSONArray("history")
        val knownFailure=row.optString("failureReason")=="screenshot_3"||(history!=null&&(0 until history.length()).any{val h=history.getJSONObject(it);h.optString("reason")=="screenshot_3"&&h.optString("runId")==row.optString("pullRunId")})
        if(!actualArrowStillReady||row.optInt("pullSubmissionSchemaVersion",1)!=1||!knownFailure||!row.optBoolean("pullSubmitted"))return@synchronized false
        row.put("pullSubmitted",false).put("preflightSnapshotFailureReconciledAt",System.currentTimeMillis())
        check(prefs.edit().putString(key("darts",date),row.toString()).commit());log(run,"RECONCILED screenshot_3_before_dispatch sameGameActualArrowReady=true no_gesture_had_been_issued");true
    }
    fun all(date:String=TokyoDate.of())=tasks().mapNotNull{read(it,date)}
    fun reserve(task:String,run:String,date:String):Boolean {
        // Review R3 (consistency): reserved=true and phase ENTRY_RESERVED are written in ONE commit (they were two). A
        // failed commit throws before any tap; a reservation can no longer exist without its phase.
        synchronized(lock){val r=read(task,date);val state=r?.optString("state")?.let{runCatching{CheckinState.valueOf(it)}.getOrNull()}
            if(task !in tasks()){log(run,"RESERVE_REFUSED task=$task reason=unknown_task_id");return false}
            if(!CheckinReceiptPolicy.maySubmit(state,r?.optBoolean("reserved")==true)){
                log(run,"RESERVE_REFUSED task=$task reason="+(if(state in CheckinReceiptPolicy.done)"already_done" else "already_reserved")+" state="+state+" phase="+r?.optString("phase").orEmpty());return false}
            update(task,run,CheckinState.RUNNING,reserved=true,date=date){row->CheckinReservation.entryFields(run).forEach{(k,v)->row.put(k,v)}}
            // H14 R4: the caller taps only on a reservation that is actually stored for this run (never on a refused write).
            val stored=read(task,date)
            if(stored==null||!stored.optBoolean("reserved")||stored.optString("phase")!="ENTRY_RESERVED"||stored.optString("entryRunId")!=run||stored.optString("state")!="RUNNING"){
                log(run,"RESERVE_REFUSED task=$task reason=reservation_not_stored");return false}
            return true}
    }
    fun submitted(task:String,run:String,date:String,legacyEntry:Boolean=false,preflightVerified:Boolean=false):Boolean=synchronized(lock){
        val row=read(task,date)?:run{log(run,"SUBMIT_REFUSED task=$task reason=no_reservation");return@synchronized false}
        // H14 R4: each refusal names its reason in the run log (the press gate then reports SUBMIT_MARK_FAILED, no tap).
        val refused=when{
            row.optString("state") in setOf("SUCCESS","ALREADY_DONE")->"already_done"
            !row.optBoolean("reserved")->"no_reservation"
            row.optString("phase")=="START_SUBMITTED"->"already_submitted_no_replay"
            else->null
        }
        if(refused!=null){log(run,"SUBMIT_REFUSED task=$task reason=$refused");return@synchronized false}
        val knownLegacy=legacyEntry&&row.optString("phase").isBlank()&&row.optString("failureReason")=="official_remaining_chances_not_readable"
        if(row.optString("phase")!="ENTRY_RESERVED"&&!knownLegacy){log(run,"SUBMIT_REFUSED task=$task reason=phase_not_entry_reserved phase="+row.optString("phase"));return@synchronized false}
        row.put("phase","START_SUBMITTED").put("submittedAt",System.currentTimeMillis()).put("submissionRunId",run)
            .put("submissionSchemaVersion",if(preflightVerified)2 else 1)
        check(prefs.edit().putString(key(task,date),row.toString()).commit());log(run,"SUBMITTED task="+task+" sameReservedOpportunity=true");true
    }
    /** Known R46 bug returned false from click's preflight before any gesture was reachable. */
    private fun unissuedDartsStart(row:JSONObject):Boolean {
        val history=row.optJSONArray("history")
        val why="darts_start_changed_after_reservation"
        val known=row.optString("failureReason")==why&&row.optString("runId")==row.optString("submissionRunId")||
            history!=null&&(0 until history.length()).any{val h=history.getJSONObject(it);h.optString("reason")==why&&h.optString("runId")==row.optString("submissionRunId")}
        return known&&row.optString("phase")=="START_SUBMITTED"&&row.optInt("submissionSchemaVersion",1)==1&&!row.optBoolean("pullSubmitted")
    }
    fun mayLocateUnissuedDartsStart(date:String)=read("darts",date)?.let{unissuedDartsStart(it)}==true
    fun reconcileUnissuedDartsStart(run:String,date:String,actualStartStillReady:Boolean):Boolean=synchronized(lock){
        val row=read("darts",date)?:return@synchronized false
        if(!actualStartStillReady||!unissuedDartsStart(row))return@synchronized false
        row.put("phase","ENTRY_RESERVED").put("unissuedStartSubmittedAt",row.optLong("submittedAt"))
            .put("unissuedStartSubmissionRunId",row.optString("submissionRunId")).put("unissuedStartReconciledAt",System.currentTimeMillis())
        check(prefs.edit().putString(key("darts",date),row.toString()).commit())
        log(run,"RECONCILED_DARTS_START known_preflight_rejection_before_any_gesture actual_same_start_page=true")
        true
    }
    fun markDispatch(date:String,generation:Long?=null):Boolean=synchronized(lock){val k="dispatch:$date"+(generation?.let{":generation:$it"}?:"");if(prefs.getBoolean(k,false))false else {check(prefs.edit().putBoolean(k,true).commit());true}}
    fun acceptDispatch(date:String,scheduledAt:Long,source:String,generation:Long):Boolean=synchronized(lock){
        val c=config();if(!CheckinDispatchPolicy.accepts(c.enabled,c.generation,generation,scheduledAt==0L||CheckinClock.date(scheduledAt)==date))return@synchronized false
        if(!markDispatch(date,generation))return@synchronized false
        noteDispatch(date,scheduledAt,source);pending(date);true
    }
    /** Startup is journaled before clearing pending, even before the first business task exists. */
    fun beginRun(run:String,date:String)=synchronized(lock){
        check(prefs.edit().putString("inflightRun",run).putString("inflightDate",date).putLong("inflightGeneration",config().generation).putLong("lastAt",System.currentTimeMillis()).remove("pending").commit())
    }
    /** Serialize the run check with a business mutation; old callbacks cannot write a newer run. */
    fun <T> withActiveRun(run:String,block:()->T):T?=synchronized(lock){
        if(prefs.getString("inflightRun",null)!=run)return@synchronized null
        block()
    }
    /** A cancelled old controller must never clear a newer controller's startup journal. */
    fun finishRun(run:String,resumeReason:String?=null):Boolean=synchronized(lock){
        if(prefs.getString("inflightRun",null)!=run)return@synchronized false
        val date=prefs.getString("inflightDate",null)
        val runGeneration=prefs.getLong("inflightGeneration",0)
        val edit=prefs.edit().remove("inflightRun").remove("inflightDate").remove("inflightGeneration")
        if(resumeReason!=null&&date!=null&&date==TokyoDate.of()&&config().enabled&&config().generation==runGeneration&&hold().isBlank()){
            val info=dispatchInfo(date)?:JSONObject().put("businessDate",date).put("scheduledAt",0).put("actualTriggerAt",System.currentTimeMillis())
            info.put("waitReason",resumeReason).put("waitingSince",System.currentTimeMillis())
            edit.putString("pending",date).putLong("pendingGeneration",runGeneration).putString("dispatchInfo:$date",info.toString())
        }
        check(edit.commit());true
    }
    fun recover(activeRun:()->String?={null}):Unit=synchronized(lock){
        // Read the live lease inside the same lock as beginRun, rather than using an earlier snapshot.
        // TIME_CHANGED / reconnect restoration must not reconcile a controller that is still alive.
        val live=activeRun()
        for((k,v)in prefs.all){if(k.startsWith("task:")&&v is String){val r=JSONObject(v);if(r.optString("state")=="RUNNING"&&r.optString("runId")!=live){
            val date=r.getString("businessDate")
            update(r.getString("taskId"),r.optString("runId"),CheckinState.UNCONFIRMED,"process_or_service_interrupted",date=date)
            if(date==TokyoDate.of()&&config().enabled&&config().generation==r.optLong("configurationGeneration",0)&&hold().isBlank())pending(date)
        }}}
        val interrupted=prefs.getString("inflightRun",null)
        val date=prefs.getString("inflightDate",null)
        if(interrupted!=null&&interrupted!=live){
            val resume=date==TokyoDate.of()&&config().enabled&&config().generation==prefs.getLong("inflightGeneration",0)&&hold().isBlank()
            val edit=prefs.edit().remove("inflightRun").remove("inflightDate")
            if(resume)edit.putString("pending",date).putLong("pendingGeneration",config().generation)
            check(edit.commit())
            log(interrupted,"RECOVER_STARTUP interruptedDate=$date pendingRestored=$resume no_reward_submission_inferred=true")
        }
    }
    fun pendingDate()=prefs.getString("pending",null)?.takeIf{prefs.getLong("pendingGeneration",0)==config().generation}
    fun dispatchInfo(date:String)=prefs.getString("dispatchInfo:$date",null)?.let{JSONObject(it)}
    fun noteDispatch(date:String,scheduledAt:Long,source:String)=synchronized(lock){
        val info=JSONObject().put("businessDate",date).put("scheduledAt",scheduledAt).put("actualTriggerAt",System.currentTimeMillis()).put("triggerSource",source)
        check(prefs.edit().putString("dispatchInfo:$date",info.toString()).commit())
    }
    fun waiting(date:String,reason:String)=synchronized(lock){
        val info=dispatchInfo(date)?:JSONObject().put("businessDate",date).put("scheduledAt",0).put("actualTriggerAt",System.currentTimeMillis())
        info.put("waitReason",reason).put("waitingSince",System.currentTimeMillis())
        check(prefs.edit().putString("dispatchInfo:$date",info.toString()).putString("pending",date).putLong("pendingGeneration",config().generation).commit())
    }
    fun pending(date:String?){check(prefs.edit().apply{if(date==null){remove("pending");remove("pendingGeneration")} else {putString("pending",date);putLong("pendingGeneration",config().generation)}}.commit())}
    /** Same-day second chances already used, and a later one that is waiting for its alarm. */
    fun retries(date:String)=prefs.getInt("autoRetry:$date",0)
    fun countRetry(date:String,later:Boolean)=synchronized(lock){check(prefs.edit().putInt("autoRetry:$date",retries(date)+1).apply{if(later)putString("retryLater",date) else remove("retryLater")}.commit())}
    fun takeLaterRetry(date:String):Boolean=synchronized(lock){val due=prefs.getString("retryLater",null)==date;if(prefs.contains("retryLater"))check(prefs.edit().remove("retryLater").commit());due}
    fun retryRows(date:String)=all(date).map{CheckinRetryPolicy.Row(it.optString("taskId"),it.optString("state"),it.optBoolean("reserved"),it.optString("phase"),it.optString("failureReason"))}
    fun hold(reason:String){check(prefs.edit().putString("humanHold",reason).commit())}
    fun hold()=prefs.getString("humanHold","").orEmpty()
    fun clearHold(){check(prefs.edit().remove("humanHold").commit())}
    fun lastAt()=prefs.getLong("lastAt",0)
    fun dir(run:String)=File(filesRoot(),"checkins/"+app.name+"/"+run.replace(Regex("[^a-zA-Z0-9_-]"),"_")).apply{mkdirs()}
    /** H14 R4: one redacted line per entry. */
    fun log(run:String,message:String){File(dir(run),"events.log").appendText(TokyoDate.time()+" "+LogRedaction.line(message)+"\n")}
    private fun guardRow(r:JSONObject)=CheckinWriteGuard.Row(r.optString("taskId"),r.optString("businessDate"),r.optString("state"),
        r.optBoolean("reserved"),r.optString("phase"),r.optString("entryRunId"),r.optString("submissionRunId"))
    /** H14 R4: a refused write is kept for the day (last 50) and logged; the row itself is left exactly as it was. */
    private fun reject(task:String,date:String,run:String,state:CheckinState,reason:String){
        val list=rejections(date)
        list.put(JSONObject().put("taskId",task).put("runId",run).put("requested",state.name).put("reason",reason).put("at",System.currentTimeMillis()))
        val kept=org.json.JSONArray().also{a->for(i in maxOf(0,list.length()-50) until list.length())a.put(list.get(i))}
        val durable=prefs.edit().putString("rejected:$date",kept.toString()).commit()
        log(run,"WRITE_REJECTED task=$task requested=$state reason=$reason persisted=$durable")
    }
    fun rejections(date:String=TokyoDate.of()):org.json.JSONArray=
        try{org.json.JSONArray(prefs.getString("rejected:$date","[]")!!)}catch(_:Exception){org.json.JSONArray()}
    fun summary(date:String=TokyoDate.of()):String {
        val refused=rejections(date).length()
        val guard=if(refused>0)"\n记录保护：今日拒绝 $refused 次无归属/无证据的写入（待核对）" else ""
        val rows=all(date);if(rows.isEmpty())return "今日尚未执行"+guard
        return tasks().joinToString("\n",postfix=guard){task->val r=read(task,date);taskLabel(task)+"："+(when(r?.optString("failureReason")){TikTokCheckinPolicy.UNLOCK_NOT_OFFERED->"未见解锁卡（待核对）";TikTokCheckinPolicy.CLAIM_ABSENT->"未见领取卡（待核对）";SimpleCheckinPolicy.PEPUP_NO_STEPS->"昨日无步数，按钮未激活";else->stateLabel(r?.optString("state"))})+(if(r?.optString("failureReason")?.endsWith("_no_prize")==true)" · 未中奖" else if(r!=null&&r.has("rewardAmount")&&!r.isNull("rewardAmount"))" · "+r.optString("rewardAmount")+" "+r.optString("rewardType")+(if(r.optBoolean("rewardConfirmed"))" 已到账" else " 待入账核对") else "")}
    }
}
