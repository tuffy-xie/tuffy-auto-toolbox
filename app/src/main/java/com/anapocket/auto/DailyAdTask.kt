package com.anapocket.auto

import android.content.Context
import android.os.PowerManager
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 每日广告固定上限；不是用户参数。 */
const val DAILY_AD_LIMIT = 25

/** 广告流程显式状态，禁止把点击、关闭、返回混成完成或奖励。 */
enum class AdState {
    IDLE,
    AD_ENTRY_READY,
    AD_OPENING,
    AD_PLAYING,
    AD_FINISHED,
    AD_CLOSE_AVAILABLE,
    AD_RETURNED,
    REWARD_CONFIRMED,
    UNCONFIRMED,
    FAILED,
    BLOCKED,
    LIMIT_REACHED
}

object TokyoDate {
    private val tz = TimeZone.getTimeZone("Asia/Tokyo")

    fun of(nowMs: Long = System.currentTimeMillis()): String {
        val f = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        f.timeZone = tz
        return f.format(Date(nowMs))
    }

    fun time(nowMs: Long = System.currentTimeMillis()): String {
        val f = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        f.timeZone = tz
        return f.format(Date(nowMs))
    }
}

data class AdAttempt(
    val runId: String,
    val date: String,
    val index: Int,
    val startedAt: Long,
    val state: AdState = AdState.AD_OPENING,
    val completed: Boolean = false,
    val rewardConfirmed: Boolean = false,
    val finishedAt: Long = 0L,
    val failureReason: String = "",
    val officialBefore: Int = -1,
    val officialAfter: Int = -1,
    val evidence: String = "",
    val startState: String = "AD_OPENING",
    val dispatchPhase:String="",
    val dispatchArmedAt:Long=0,
    val dispatchCompletedAt:Long=0,
    val adDepartureObserved:Boolean=false,
    val officialBinding:String=""
) {
    val terminal: Boolean
        get() = finishedAt > 0L

    fun toJson(): JSONObject = JSONObject().apply {
        put("startState", startState)
        if(officialBinding.isNotBlank())put("officialBinding",JSONObject(officialBinding))
        if(adDepartureObserved)put("adDepartureObserved",true)
        if(dispatchPhase.isNotBlank()){put("dispatchPhase",dispatchPhase);put("dispatchArmedAt",dispatchArmedAt);put("dispatchCompletedAt",dispatchCompletedAt)}
        put("runId", runId)
        put("date", date)
        put("index", index)
        put("startedAt", startedAt)
        put("state", state.name)
        put("completed", completed)
        put("rewardConfirmed", rewardConfirmed)
        put("finishedAt", finishedAt)
        put("failureReason", failureReason)
        put("officialBefore", officialBefore)
        put("officialAfter", officialAfter)
        put("evidence", evidence)
    }

    companion object {
        fun fromJson(o: JSONObject): AdAttempt = AdAttempt(
            runId = o.optString("runId"),
            date = o.optString("date"),
            index = o.optInt("index"),
            startedAt = o.optLong("startedAt"),
            state = runCatching { AdState.valueOf(o.optString("state").let { if (it in listOf("ENTRY_READY", "OPENING", "PLAYING", "FINISHED", "CLOSE_AVAILABLE", "RETURNED")) "AD_$it" else it }) }.getOrDefault(AdState.FAILED),
            completed = o.optBoolean("completed"),
            rewardConfirmed = o.optBoolean("rewardConfirmed"),
            finishedAt = o.optLong("finishedAt"),
            failureReason = o.optString("failureReason"),
            officialBefore = o.optInt("officialBefore", -1),
            officialAfter = o.optInt("officialAfter", -1),
            evidence = o.optString("evidence"),
            startState = o.optString("startState", "AD_OPENING"),
            dispatchPhase=o.optString("dispatchPhase"),dispatchArmedAt=o.optLong("dispatchArmedAt"),dispatchCompletedAt=o.optLong("dispatchCompletedAt"),adDepartureObserved=o.optBoolean("adDepartureObserved"),officialBinding=o.optJSONObject("officialBinding")?.toString().orEmpty()
        )
    }
}

data class AdCounters(
    val date: String,
    val started: Int,
    val completed: Int,
    val rewardConfirmed: Int,
    val failed: Int,
    val unconfirmed: Int
) {
    val remaining: Int get() = (DAILY_AD_LIMIT - started).coerceAtLeast(0)
}

data class DailyAdResult(
    val runId: String,
    val date: String,
    val started: Int,
    val completed: Int,
    val rewardConfirmed: Int,
    val failed: Int,
    val unconfirmed: Int,
    val limitReached: Boolean,
    val stopped: Boolean,
    val blockedReason: String,
    val detail: String
) {
    fun line(): String =
        "started=$started completed=$completed reward=$rewardConfirmed failed=$failed unconfirmed=$unconfirmed " +
            "limit=$limitReached stopped=$stopped" + (if (blockedReason.isNotEmpty()) " blocked=$blockedReason" else "")

    fun toJson(): JSONObject = JSONObject().apply {
        put("runId", runId)
        put("date", date)
        put("started", started)
        put("completed", completed)
        put("rewardConfirmed", rewardConfirmed)
        put("failed", failed)
        put("unconfirmed", unconfirmed)
        put("limitReached", limitReached)
        put("stopped", stopped)
        put("blockedReason", blockedReason)
        put("detail", detail)
        put("finishedAt", System.currentTimeMillis())
    }

    companion object {
        fun fromJson(s: String?): DailyAdResult? {
            if (s.isNullOrBlank()) return null
            return try {
                val o = JSONObject(s)
                DailyAdResult(
                    o.optString("runId"), o.optString("date"), o.optInt("started"),
                    o.optInt("completed"), o.optInt("rewardConfirmed"), o.optInt("failed"),
                    o.optInt("unconfirmed"), o.optBoolean("limitReached"),
                    o.optBoolean("stopped"), o.optString("blockedReason"), o.optString("detail")
                )
            } catch (_: Throwable) {
                null
            }
        }
    }
}

/** 纯逻辑：便于单测上限、分计数和中断恢复。 */
object AdDayLogic {
    fun counters(date: String, attempts: List<AdAttempt>): AdCounters = AdCounters(
        date = date,
        started = forDate(date, attempts).size,
        completed = forDate(date, attempts).count { it.completed },
        rewardConfirmed = forDate(date, attempts).count { it.rewardConfirmed },
        failed = forDate(date, attempts).count { it.state == AdState.FAILED },
        unconfirmed = forDate(date, attempts).count { it.state == AdState.UNCONFIRMED }
    )

    fun canStart(attempts: List<AdAttempt>): Boolean = attempts.size < DAILY_AD_LIMIT &&
        attempts.none { !it.terminal || it.state == AdState.UNCONFIRMED || it.state == AdState.BLOCKED }

    /** A deliberate new manual run may reserve one NEW attempt; never retry an old RUN_ID. */
    fun canStartFreshManual(attempts: List<AdAttempt>, runId: String, haltReason: String): Boolean =
        attempts.size < DAILY_AD_LIMIT && attempts.any { it.state == AdState.UNCONFIRMED } &&
        attempts.all { it.terminal && it.runId != runId && it.state in setOf(AdState.UNCONFIRMED, AdState.REWARD_CONFIRMED, AdState.AD_FINISHED) } &&
        haltReason in setOf("", "ad_timeout_95s", "ad_part_timeout_95s", "ad_timeout_300s", "completion_not_confirmed", "reward_receipt_missing", "user_stopped", "interrupted_attempt")

    /** Explicitly authorized batch: old unknown records remain immutable; this run only advances after proven success. */
    fun canContinueManualBatch(attempts: List<AdAttempt>, runId: String, haltReason: String): Boolean =
        attempts.size < DAILY_AD_LIMIT && haltReason in setOf("", "ad_timeout_95s", "ad_part_timeout_95s", "ad_timeout_300s", "completion_not_confirmed", "reward_receipt_missing", "user_stopped", "interrupted_attempt") &&
        attempts.all { it.terminal && if (it.runId == runId)
            it.state == AdState.REWARD_CONFIRMED && it.completed && it.rewardConfirmed
        else it.state in setOf(AdState.UNCONFIRMED, AdState.REWARD_CONFIRMED, AdState.AD_FINISHED) }

    fun forDate(date: String, attempts: List<AdAttempt>): List<AdAttempt> = attempts.filter { it.date == date }

    /** 进程被杀时，未终结的尝试只能记 UNCONFIRMED，不能自动当成完成或重复提交。 */
    fun reconcileInterrupted(attempts: List<AdAttempt>, now: Long): List<AdAttempt> {
        return attempts.map { a ->
            if (!a.terminal && a.finishedAt == 0L) {
                a.copy(
                    state = AdState.UNCONFIRMED,
                    finishedAt = now,
                    failureReason = "process_interrupted"
                )
            } else a
        }
    }

    fun finish(
        attempts: List<AdAttempt>,
        runId: String,
        index: Int,
        state: AdState,
        completed: Boolean,
        reward: Boolean,
        failure: String,
        officialBefore: Int,
        officialAfter: Int,
        evidence: String,
        now: Long = System.currentTimeMillis()
    ): List<AdAttempt> {
        return attempts.map { a ->
            if (a.runId == runId && a.index == index && !a.terminal) {
                a.copy(
                    state = state,
                    completed = completed,
                    rewardConfirmed = reward,
                    finishedAt = now,
                    failureReason = failure,
                    officialBefore = officialBefore,
                    officialAfter = officialAfter,
                    evidence = evidence
                )
            } else a
        }
    }
}

/** 独立持久化：每天最多 25 条尝试记录，计数从记录派生，避免双写漂移。 */
object DailyAdStore {
    private const val PREF = "ana_daily_ads"
    private const val KEY_LAST_RESULT = "last_result"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    @Synchronized
    fun attempts(ctx: Context, date: String, readOnly:Boolean=false): List<AdAttempt> {
        val raw = sp(ctx).getString("day_$date", null)
        if (raw == null) {
            val legacy = RunStore.adDone(ctx, date)
            check(legacy == 0) { "legacy_counter_requires_review:$date:$legacy" }
            return emptyList()
        }
        return try {
            val a = JSONArray(raw)
            val out = ArrayList<AdAttempt>(a.length())
            for (i in 0 until a.length()) out.add(AdAttempt.fromJson(a.getJSONObject(i)))
            check(out.size <= DAILY_AD_LIMIT && out.map { it.index }.distinct().size == out.size &&
                out.all { it.date == date && it.runId.isNotBlank() && it.index in 1..DAILY_AD_LIMIT }) { "invalid_ledger" }
            if (sp(ctx).getInt("schema_$date", 0) < 2) {
                val migrated = out.map { it.copy(state = AdState.UNCONFIRMED, completed = false, rewardConfirmed = false,
                    finishedAt = if(readOnly)it.finishedAt.coerceAtLeast(it.startedAt) else System.currentTimeMillis(),
                    failureReason = "legacy_evidence_requires_review:" + it.failureReason) }
                if(!readOnly)save(ctx, date, migrated)
                migrated
            } else out
        } catch (t: Throwable) {
            throw IllegalStateException("ledger_corrupt:$date", t)
        }
    }

    @Synchronized
    fun save(ctx: Context, date: String, list: List<AdAttempt>) {
        val a = JSONArray()
        for (x in list) a.put(x.toJson())
        check(sp(ctx).edit().putString("day_$date", a.toString()).putInt("schema_$date", 2).commit()) { "ledger_write_failed" }
    }

    @Synchronized
    fun reconcileInterrupted(ctx: Context, date: String): Int {
        val before = attempts(ctx, date)
        val after = AdDayLogic.reconcileInterrupted(before, System.currentTimeMillis())
        if (after != before) save(ctx, date, after)
        return after.count { it.failureReason == "process_interrupted" }
    }

    @Synchronized
    fun beginAttempt(ctx: Context, date: String, runId: String, freshManual: Boolean = false, refreshedCounter: Int? = null, officialBefore: Int = -1): AdAttempt? {
        val list = attempts(ctx, date).toMutableList()
        if (TokyoDate.of() != date) return null
        val permitted = if (freshManual && refreshedCounter != null) DailyAdCounterRefreshPolicy.canContinue(list, runId, haltReason(ctx, date), refreshedCounter)
            else if (freshManual) AdDayLogic.canContinueManualBatch(list, runId, haltReason(ctx, date))
            else !isHalted(ctx, date) && AdDayLogic.canStart(list)
        if (!permitted) return null
        val a = AdAttempt(
            runId = runId,
            date = date,
            index = list.size + 1,
            startedAt = System.currentTimeMillis(),
            officialBefore = officialBefore,
            state = AdState.AD_OPENING
        )
        list.add(a)
        save(ctx, date, list)
        return a
    }

    @Synchronized
    fun finishAttempt(
        ctx: Context,
        date: String,
        runId: String,
        index: Int,
        state: AdState,
        completed: Boolean,
        reward: Boolean,
        failure: String,
        officialBefore: Int,
        officialAfter: Int,
        evidence: String
    ): AdCounters {
        val list = attempts(ctx, date)
        val after = AdDayLogic.finish(
            list, runId, index, state, completed, reward, failure,
            officialBefore, officialAfter, evidence
        )
        save(ctx, date, after)
        return AdDayLogic.counters(date, after)
    }

    @Synchronized
    fun transition(ctx: Context, date: String, runId: String, index: Int, state: AdState) {
        val list = attempts(ctx, date).map {
            if (it.runId == runId && it.index == index && !it.terminal) it.copy(state = state) else it
        }
        save(ctx, date, list)
    }

    fun haltReason(ctx: Context, date: String): String = sp(ctx).getString("halt_$date", "") ?: ""
    fun isHalted(ctx: Context, date: String): Boolean = sp(ctx).contains("halt_$date")
    fun halt(ctx: Context, date: String, reason: String) {
        check(sp(ctx).edit().putString("halt_$date", reason).commit()) { "halt_write_failed" }
    }
    fun state(ctx: Context): String = if (sp(ctx).getString("state_date", "") == TokyoDate.of())
        sp(ctx).getString("current_state", "IDLE") ?: "IDLE" else "IDLE"
    fun setState(ctx: Context, state: AdState, date: String = TokyoDate.of()) {
        check(sp(ctx).edit().putString("current_state", state.name).putString("state_date", date).commit()) { "state_write_failed" }
    }

    fun allAttempts(ctx:Context,date:String,readOnly:Boolean=false):List<AdAttempt> =
        attempts(ctx,date,readOnly)+OfficialAdStore.attempts(ctx,date,readOnly)

    fun counters(ctx: Context, date: String, readOnly:Boolean=false): AdCounters =
        AdDayLogic.counters(date, allAttempts(ctx, date, readOnly))

    fun saveResult(ctx: Context, result: DailyAdResult) {
        check(sp(ctx).edit().putString(KEY_LAST_RESULT, result.toJson().toString()).commit()) { "result_write_failed" }
    }

    fun lastResult(ctx: Context): DailyAdResult? =
        DailyAdResult.fromJson(sp(ctx).getString(KEY_LAST_RESULT, null))

    fun history(ctx: Context, date: String, limit: Int = 30, readOnly:Boolean=false): List<AdAttempt> =
        allAttempts(ctx, date, readOnly).takeLast(limit).reversed()
}


/** Independent daily controller. No challenge engine or Boost operations are called. */
internal object DailyWatchControlPolicy {
    fun page(before:Int,labels:List<String>,ids:Set<String>)=
        before in 0 until DAILY_AD_LIMIT&&labels.count{it=="広告視聴"}==1&&
            labels.count{it.startsWith("今日の視聴済み回数") }==1&&AdSignals.watched(labels)==before&&
            StartupPolicy.ANA+":id/collecting_view_pager" in ids&&
            !AdSignals.limit(labels)&&!AdSignals.error(labels)&&!AdSignals.receipt(labels)
    fun exactParent(kind:String?,enabled:Boolean,clickable:Boolean,action:Boolean,ownWindow:Boolean,nestedLabel:Boolean,nativeButtonChild:Boolean)=
        kind=="android.view.View"&&enabled&&clickable&&action&&ownWindow&&nestedLabel&&nativeButtonChild
}
class DailyAdTaskController(private val svc: AutoAccessibilityService) {
    private val ui = Ui(svc)
    private val pkg = "us.ana_pocket.ANAPocket"
    private val overlay = OverlayKeeper(svc)
    private val copyVeto=DailyNativePosition.CopyVeto{NativeDailySurface.unverifiedReceiptCopy(svc,ui)}
    private fun labels() = if (ui.currentPackage() == pkg) ui.foregroundNodes().filter { it.isVisibleToUser }.map { ui.label(it) }.filter { it.isNotBlank() } else emptyList()
    private fun nativeCounter(owner:UiOwnership.Token?=CheckinRuntime.ownership.owner(),date:String=TokyoDate.of()):NativeDailySurface.Sample? {
        val token=owner?:return null
        val controller=AutoAccessibilityService.currentRunId
        return NativeDailySurface.read(svc,ui){
            token.app=="ANA"&&token.run==controller&&CheckinRuntime.ownership.valid(token,android.os.SystemClock.elapsedRealtime())&&
                AutoAccessibilityService.instance===svc&&AutoAccessibilityService.isRunning&&AutoAccessibilityService.currentRunId==controller&&
                !blocked()&&!AutoAccessibilityService.stopRequested&&TokyoDate.of()==date&&AccountSafetyStore.pending(svc)==null
        }
    }
    private fun entry():Boolean=nativeCounter()!=null
    internal fun onCurrentAggregatePane(date:String)=nativeCounter(date=date)!=null
    private val closeDriver = AdUiClose(svc)
    private var admittedSourceDay: String?=null
    private var standalone:StandaloneAdsOnly?=null
    private var standaloneSdkFence:(()->Boolean)?=null
    private var standaloneAdmission:StandaloneAdsOnly.Focused<CurrentOfficialResume.Neutral>?=null
    private data class FreshStandalonePosition(val day:String,val window:Int,val value:Int)
    private var freshStandalonePosition:FreshStandalonePosition?=null
    private fun standaloneLease(only:StandaloneAdsOnly)=AutoAccessibilityService.instance===svc&&AutoAccessibilityService.isRunning&&
        only.owns(TokyoDate.of(),AutoAccessibilityService.currentRunId,CheckinRuntime.ownership.owner(),
            android.os.SystemClock.elapsedRealtime())
    private fun standaloneEpoch(only:StandaloneAdsOnly)=standaloneLease(only)&&standaloneAdmission?.let{
        it.session==svc.resumeObservationSession&&it.foreignEpoch==svc.anaForeignWindowSequence.get()
    }==true
    private fun standaloneLive(only:StandaloneAdsOnly)=
        standaloneEpoch(only)&&!blocked()&&!AutoAccessibilityService.stopRequested&&AccountSafetyStore.pending(svc)==null
    // Do not start a new own view across the existing ANA priority window; never interrupt one already sent.
    private fun standaloneMayStartView(only:StandaloneAdsOnly)=standaloneLive(only)&&
        !Scheduler.dailyEntering&&!CheckinRuntime.anaPriorityWindow()&&only.budget?.let{b->
            Prefs.fixedLive(b.revision)&&(b.registered==null||CheckinRuntime.anaDue()==b.registered)&&
                b.fits(System.currentTimeMillis(),android.os.SystemClock.elapsedRealtime(),StandaloneAdsOnly.WATCH_BUDGET_MS)
        }==true


    private fun standaloneJournal(day:String,only:StandaloneAdsOnly?=null)=StandaloneAdsJournal(
        day,only?.lease?.run.orEmpty(),{only?.let(::standaloneLease)==true},{TokyoDate.of()},System::currentTimeMillis,
        {ReliableLedger.readForDisplay(svc,"officialAds",day,"day")},
        {OfficialAdStore.attemptsInLedger(svc,day,readOnly=true)},
        {DailyAdStore.attempts(svc,day,readOnly=true)},
        {old,next,live->ReliableLedger.compareStandaloneAdsDay(svc,day,old,next,live)},
        {OfficialAdStore.counter(svc,day)},
        {before,rows->
            val reviewed=OfficialAdStore.reviewedKeys(svc,day,readOnly=true)
            val saved=OfficialAdStore.counter(svc,day)
            val stopped=AutoAccessibilityService.stopRequested
            OfficialAdQuota.canReserve(before,saved,TokyoDate.of()==day,stopped,rows)||
                OfficialLoadFailurePolicy.canReserve(before,saved,TokyoDate.of()==day,stopped,rows,reviewed)||
                OfficialAdQuota.canReservePastUnresolvedPositions(rows,reviewed,day,TokyoDate.of(),saved,before,stopped)
        })

    private fun standaloneJournalClear(day:String,own:AdAttempt?=null,edge:StandaloneAdsOnly.OwnEdge?=null):Boolean =
        TokyoDate.of()==day&&try{
            val rows=standaloneJournal(day).snapshot()?.rows
            rows!=null&&StandaloneAdsOnly.journalClear(day,rows,own,edge)
        }catch(e:kotlinx.coroutines.CancellationException){throw e}catch(_:Exception){false}


    private fun existingDailyInput():Boolean {
        val source=admittedSourceDay?:AutoAccessibilityService.activeRoutineDay()?:return false
        return DailyNativePosition.sourceDayClear(source,TokyoDate.of())&&
            standalone?.let(::standaloneLive)!=false&&standaloneSdkFence?.invoke()!=false&&
            copyVeto.clear()&&!RewardClaimPolicy.nativeRetained(svc,source)
    }
    init{ui.existingInputFence=::existingDailyInput;closeDriver.existingInputFence(::existingDailyInput)}
    private val observedStoreOverlay get() = closeDriver.observedStoreOverlay
    private var observedClose: android.view.accessibility.AccessibilityNodeInfo? = null
    private suspend fun identifyClose(allowUnityRightPlayableAdvance:Boolean=false,allowOwnedWarningPlayback:(()->Boolean)?=null) =
        closeDriver.identifyClose(allowUnityRightPlayableAdvance,allowOwnedWarningPlayback)
    private data class WatchControl(val node:android.view.accessibility.AccessibilityNodeInfo,val window:Int,
        val bounds:android.graphics.Rect,val generation:Long,val risk:Long,val activityEvent:ForegroundActivityEvent?)
    private fun dailyWatchControl(date:String,before:Int,owner:UiOwnership.Token):WatchControl? {
        val now=android.os.SystemClock.elapsedRealtime()
        val run=AutoAccessibilityService.currentRunId
        if(AutoAccessibilityService.instance!==svc||!AutoAccessibilityService.isRunning||owner.app!="ANA"||owner.run!=run||
            !CheckinRuntime.ownership.valid(owner,now)||
            AutoAccessibilityService.stopRequested||blocked()||TokyoDate.of()!=date||
            LimitedVideoHold.active(svc,date)||AccountSafetyStore.pending(svc)!=null)return null
        ui.refreshCache()
        val risk=AccountSafetyStore.changeSerial
        val generation=DetailEvents.generation()
        val window=FocusedOwnedWindow.window(svc,pkg)?:return null
        val activityEvent=svc.activityEvent?.takeIf{it.stamp()==Triple(VisibleDailyCounter.HOME,pkg,window)}
        fun current()=svc.activityEvent==activityEvent&&DetailEvents.generation()==generation&&AccountSafetyStore.changeSerial==risk&&
            AutoAccessibilityService.foregroundStamp==Triple(MaxBoostDialogPolicy.ACTIVITY,pkg,window)&&
            FocusedOwnedWindow.window(svc,pkg)==window
        val counter=nativeCounter(owner,date)?:return null
        if(!current()||counter.window!=window||counter.generation!=generation||counter.safety!=risk||counter.value!=before||
            closeDriver.isRecoverableSurface())return null
        val ns=ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{it.windowId==window&&it.isVisibleToUser&&it.packageName?.toString()==pkg}
        val copy=ns.map{ui.label(it).trim()}
        if(!DailyWatchControlPolicy.page(before,copy,ns.mapNotNull{it.viewIdResourceName}.toSet())||
            ns.any{it.viewIdResourceName in setOf("android:id/message","android:id/button1","$pkg:id/title_count","$pkg:id/design_bottom_sheet")})return null
        val text=ns.singleOrNull{it.isEnabled&&ui.label(it).trim()=="視聴する"&&it.className?.toString()=="android.widget.TextView"}?:return null
        val node=text.parent?:return null
        val title=ns.singleOrNull{ui.label(it).trim()==VisibleDailyCounter.TITLE}?:return null
        val count=ns.singleOrNull{ui.label(it).trim()=="$before/25"}?:return null
        val counterCaption=ns.singleOrNull{ui.label(it).trim().startsWith("今日の視聴済み回数")}?:return null
        val pane=title.parent?.takeIf{it.className?.toString()==VisibleDailyCounter.SCROLL&&it==count.parent&&it==counterCaption.parent}
            ?:return null
        val pager=ns.singleOrNull{it.viewIdResourceName=="$pkg:id/collecting_view_pager"}?:return null
        fun inside(n:android.view.accessibility.AccessibilityNodeInfo,wanted:android.view.accessibility.AccessibilityNodeInfo):Boolean {
            var cur=n.parent
            repeat(10){
                val p=cur?:return false
                if(p.windowId!=window||p.packageName?.toString()!=pkg)return false
                if(p==wanted)return true
                cur=p.parent
            }
            return false
        }
        if(!inside(node,pane)||!inside(pane,pager))return null
        val bounds=android.graphics.Rect().also{node.getBoundsInScreen(it)}
        val textArea=android.graphics.Rect().also{text.getBoundsInScreen(it)}
        val inner=List(node.childCount){index->node.getChild(index)}
        if(!DailyWatchControlPolicy.exactParent(node.className?.toString(),node.isVisibleToUser&&node.isEnabled,node.isClickable,
                node.actionList.any{it.id==android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK},node.windowId==window&&node.packageName?.toString()==pkg,
                !bounds.isEmpty&&!textArea.isEmpty&&bounds.contains(textArea),
                inner.count{it?.className?.toString()=="android.widget.Button"&&it.isVisibleToUser&&
                    android.graphics.Rect().also{r->it.getBoundsInScreen(r)}==bounds}==1))return null
        return WatchControl(node,window,bounds,generation,risk,activityEvent).takeIf{current()}
    }
    private fun blocked(): Boolean {
        val km = svc.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager
        return !AutoAccessibilityService.isConnected() || km.isKeyguardLocked
    }
    private suspend fun evidence(runId: String, suffix: String, state: String) {
        val name = "ad_" + runId + "_" + suffix
        val note="state="+state+"\ndateJst="+TokyoDate.of()+"\n"
        if(standalone!=null){Evidence.write(svc,name+".txt",note);return}
        Evidence.write(svc, name + ".txt", note + ui.dump())
        Evidence.capture(svc,ui,name+".png")
    }
    private fun standaloneRejected(diagnostic:StandaloneAdsProbeDiagnostics?,reason:StandaloneAdsProbeGate):Boolean {
        diagnostic?.reject(reason)
        return false
    }
    private fun standaloneScene(day:String,diagnostic:StandaloneAdsProbeDiagnostics?=null):CurrentOfficialResume.Neutral? {
        val found=FocusedOwnedWindow.window(svc,pkg,diagnostic?.let{it::rejectFocus})?:return null
        return CurrentResumeUiConflict.nativeForStandaloneAds(svc,day,diagnostic)?.takeIf{
            (it.window==found||standaloneRejected(diagnostic,StandaloneAdsProbeGate.FOCUS_CHANGED))&&
                (copyVeto.clear()||standaloneRejected(diagnostic,StandaloneAdsProbeGate.UNVERIFIED_RECEIPT))&&
                (FocusedOwnedWindow.window(svc,pkg,diagnostic?.let{it::rejectFocus})==found||
                    standaloneRejected(diagnostic,StandaloneAdsProbeGate.FOCUS_CHANGED))
        }
    }

    internal fun standaloneCandidate(day:String,diagnostic:StandaloneAdsProbeDiagnostics?=null)=standaloneScene(day,diagnostic)?.takeIf{
        FocusedOwnedWindow.window(svc,pkg,diagnostic?.let{it::rejectFocus})==it.window||standaloneRejected(diagnostic,StandaloneAdsProbeGate.FOCUS_CHANGED)
    }


    internal fun standaloneRequestCandidate(day:String,diagnostic:StandaloneAdsProbeDiagnostics?=null):StandaloneAdsOnly.Focused<CurrentOfficialResume.Neutral>? {
        val session=svc.resumeObservationSession
        val before=svc.anaForeignWindowSequence.get()
        val measured=standaloneCandidate(day,diagnostic)?:return null
        return StandaloneAdsOnly.Focused(measured,session,before).takeIf{
            (svc.anaForeignWindowSequence.get()==before&&svc.resumeObservationSession==session)||
                standaloneRejected(diagnostic,StandaloneAdsProbeGate.SESSION_OR_EPOCH_CHANGED)
        }
    }

    private fun standaloneNative(only:StandaloneAdsOnly)=
        standaloneCandidate(only.day)?.takeIf{standaloneLive(only)}

    private fun standaloneArmedPage(only:StandaloneAdsOnly,own:AdAttempt)=
        standaloneScene(only.day)?.takeIf{standaloneMayStartView(only)&&
            standaloneJournalClear(only.day,own,StandaloneAdsOnly.OwnEdge.WATCH)}


    internal suspend fun awaitStandaloneRequest(day:String,diagnostic:StandaloneAdsProbeDiagnostics?=null,
        live:()->Boolean):StandaloneAdsOnly.Focused<CurrentOfficialResume.Neutral>? {
        var lastLivenessFailure=StandaloneAdsProbeGate.NOT_EVALUATED
        fun lostAdmission(reason:StandaloneAdsProbeGate):Boolean {lastLivenessFailure=reason;return false}
        fun stillAdmitted():Boolean {
            if(!live())return lostAdmission(StandaloneAdsProbeGate.NO_IDLE_ADMISSION)
            if(!NativeDailyLaunchRecovery.awakeUnlocked(svc))return lostAdmission(StandaloneAdsProbeGate.DEVICE_NOT_AWAKE)
            if(blocked())return lostAdmission(StandaloneAdsProbeGate.SERVICE_OR_KEYGUARD)
            return true
        }
        fun denied(reason:StandaloneAdsProbeGate):StandaloneAdsOnly.Probe.Blocked {
            diagnostic?.endEarly(reason)
            return StandaloneAdsOnly.Probe.Blocked
        }
        return StandaloneAdsOnly.awaitNative(::stillAdmitted,{
            diagnostic?.beginSample()
            StandaloneAdsOnly.inspectFocused(
                {FocusedOwnedWindow.window(svc,pkg,diagnostic?.let{it::rejectFocus})?.also{diagnostic?.sawFocus()}},
                {diagnostic?.endEarly(StandaloneAdsProbeGate.FOCUS_CHANGED)}){window->
                val measured=standaloneRequestCandidate(day,diagnostic)?.takeIf{
                    it.scene.window==window||standaloneRejected(diagnostic,StandaloneAdsProbeGate.FOCUS_CHANGED)
                }
                when{
                    measured!=null->StandaloneAdsOnly.Probe.Clean(measured)
                    StalledAdRestart.watchSdk(svc)!=null->denied(StandaloneAdsProbeGate.CURRENT_SDK)
                    !copyVeto.clear()->denied(StandaloneAdsProbeGate.UNVERIFIED_RECEIPT)
                    RewardClaimPolicy.nativeRetained(svc,day)->denied(StandaloneAdsProbeGate.NATIVE_REWARD_SCENE)
                    NativeResumeHandler.read(svc,NativeResumeHandler.Scope(NativeResumeHandler.Entry.OBSERVE_ONLY){
                        live()&&NativeDailyLaunchRecovery.awakeUnlocked(svc)&&FocusedOwnedWindow.window(svc,pkg)==window
                    })!=null->denied(StandaloneAdsProbeGate.CURRENT_RESUME)
                    else->StandaloneAdsOnly.Probe.WaitForAna
                }
            }.also{diagnostic?.sample(it)}
        },{delay(500L)},onDifferent={prior,next->
            diagnostic?.noteEpochChange(prior.session!=next.session||prior.foreignEpoch!=next.foreignEpoch)
        },onLivenessTerminated={diagnostic?.endEarly(lastLivenessFailure)})
    }

    private suspend fun confirmStandaloneNative(only:StandaloneAdsOnly,expected:StandaloneAdsOnly.Focused<CurrentOfficialResume.Neutral>):Boolean {
        // Re-observe under our own idle lease. No state from a prior challenge is copied, retired or neutralized.
        val frame=StandaloneAdsOnly.awaitNative({standaloneLive(only)},{
            if(standaloneLive(only)&&standaloneRequestCandidate(only.day)==expected)
                StandaloneAdsOnly.Probe.Clean(expected) else StandaloneAdsOnly.Probe.Blocked
        },{delay(350L)})?:return false
        return frame==expected&&standaloneLive(only)&&standaloneRequestCandidate(only.day)==expected
    }

    private suspend fun navigateStandalone(only:StandaloneAdsOnly):Boolean {
        val sent=mutableSetOf<String>()
        repeat(12){
            val frame=standaloneNative(only)?:return false
            if(frame.shape in setOf("NATIVE_DAILY",StandaloneAdsOnly.NATIVE_DAILY_FULL)&&
                nativeCounter(only.lease,only.day)!=null)return true
            val gen=DetailEvents.generation()
            val role=listOf("広告視聴","ためる").firstNotNullOfOrNull{label->
                NativeEarnNavigation.read(ui,frame.window,label)?.let{label to it}
            }
            if(role!=null&&sent.add(role.first)){
                val (label,node)=role
                val bounds=android.graphics.Rect().also{node.getBoundsInScreen(it)}.takeUnless{it.isEmpty}?:return false
                if(!only.nativeEdge(frame,{standaloneMayStartView(only)},{standaloneNative(only)}){same->
                    ui.clickExactSemanticOwned(node,only.lease){
                        same()&&DetailEvents.generation()==gen&&
                            NativeEarnNavigation.read(ui,frame.window,label)==node&&
                            android.graphics.Rect().also{node.getBoundsInScreen(it)}==bounds
                    }
                })return false
            }
            delay(500L)
        }
        return false
    }

    private suspend fun navigate(runId:String,reviewOnly:Boolean=false):Boolean {
        standalone?.let{return navigateStandalone(it)}
        val date=admittedSourceDay?:AutoAccessibilityService.activeRoutineDay()?:return false
        val owner=CheckinRuntime.ownership.owner()?:return false
        fun live()=existingDailyInput()&&!blocked()&&!AutoAccessibilityService.stopRequested&&TokyoDate.of()==date&&
            owner.app=="ANA"&&owner.run==AutoAccessibilityService.currentRunId&&
            CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())&&AccountSafetyStore.pending(svc)==null
        if(!live())return false
        if(ui.currentPackage()!=pkg){
            if(!copyVeto.action{live()&&ui.launchApp(pkg)})return false
            delay(2500L)
        }
        var checkedReservation = false
        repeat(16) {
            if(!live())return false
            val gate = StartupFlow(svc,::existingDailyInput).onSourceDay(date).prepare(runId + "_navigation", launch=false,allowLoginSubmission=!reviewOnly)
            if (!gate.ok) {
                if (!reviewOnly || checkedReservation) return false
                val controller = AutoAccessibilityService.currentRunId ?: return false
                val today = AutoAccessibilityService.activeRoutineDay() ?: return false
                checkedReservation = true
                if (!TomorrowReserveStep.resumeBeforeDaily(svc,Prefs.loadBlocking(svc),today,controller)) return false
                return@repeat
            }
            val l = labels()
            if(MaxBoostCoordinator.visible(svc)||ChallengeSignals.dialog(l)||
                ui.foregroundNodes().any{it.isVisibleToUser&&it.viewIdResourceName?.substringAfterLast('/') in setOf("title_join","title_count","button_see_ad")})return false
            if(AdSignals.receipt(l)){
                if(NativeDailySurface.unverifiedReceiptCopy(svc,ui))copyVeto.hold()
                evidence(runId,"receipt_copy_unverified","receipt_like_copy_not_attributed_no_dismiss")
                return false
            }
            if (entry() || AdSignals.limit(l) || AdSignals.error(l)) return true
            val window=FocusedOwnedWindow.window(svc,pkg)?:return false
            val activity=AutoAccessibilityService.foregroundStamp
            val generation=DetailEvents.generation()
            if(activity!=Triple(VisibleDailyCounter.HOME,pkg,window))return false
            val role=listOf("広告視聴","ためる").firstNotNullOfOrNull{label->
                NativeEarnNavigation.read(ui,window,label)?.let{label to it}
            }
            if(role!=null){
                val (label,node)=role
                val bounds=android.graphics.Rect().also{node.getBoundsInScreen(it)}
                if(!ui.clickExactSemanticOwned(node,owner){
                    copyVeto.action{live()&&generation==DetailEvents.generation()&&AutoAccessibilityService.foregroundStamp==activity&&
                        FocusedOwnedWindow.window(svc,pkg)==window&&NativeEarnNavigation.read(ui,window,label)==node&&
                        android.graphics.Rect().also{node.getBoundsInScreen(it)}==bounds}
                })return false
            }
            delay(800L)
        }
        return false
    }
    private suspend fun stableCounter(date:String,originalOwner:UiOwnership.Token?=CheckinRuntime.ownership.owner(),
        event:ForegroundActivityEvent?=null,accept:(Int)->Boolean={true},scope:()->Boolean={true}):Int? {
        var stable=DailyAdBaseline()
        val owner=originalOwner?:return null
        var window:Int?=null
        val until=android.os.SystemClock.elapsedRealtime()+15_000L
        while(android.os.SystemClock.elapsedRealtime()<until){
            if(!scope()||!copyVeto.clear()||blocked()||AutoAccessibilityService.stopRequested||TokyoDate.of()!=date||
                !CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime()))return null
            if(event!=null&&svc.activityEvent!=event)return null
            val sample=nativeCounter(owner,date)
            if(!copyVeto.clear()||event!=null&&svc.activityEvent!=event)return null
            if(sample?.window!=window){window=sample?.window;stable=DailyAdBaseline()}
            stable.observe(android.os.SystemClock.elapsedRealtime(),sample?.value,sample!=null)?.takeIf{scope()&&accept(it)}?.let{return it}
            delay(750L)
        }
        return null
    }
    private suspend fun refreshOfficialEntry(runId:String,date:String, mayInspect:()->Boolean={true}):Int? {
        val owner=CheckinRuntime.ownership.owner()?:return null
        if(!copyVeto.clear())return null
        val first=nativeCounter(owner,date)?:return null
        fun live()=copyVeto.clear()&&mayInspect()&&TokyoDate.of()==date&&!blocked()&&!AutoAccessibilityService.stopRequested&&
            AutoAccessibilityService.instance===svc&&AutoAccessibilityService.currentRunId==owner.run&&owner.app=="ANA"&&
            CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())&&
            AccountSafetyStore.changeSerial==first.safety&&AccountSafetyStore.pending(svc)==null&&
            AutoAccessibilityService.foregroundStamp==Triple(VisibleDailyCounter.HOME,pkg,first.window)&&
            FocusedOwnedWindow.window(svc,pkg)==first.window&&!closeDriver.isRecoverableSurface()&&copyVeto.clear()&&
            standalone?.let{standaloneMayStartView(it)&&standaloneNative(it)?.window==first.window}!=false
        fun challengePane():Boolean {
            if(!live()||ManualTomorrow.nativeShape(svc,false,list=true)!=first.window)return false
            val generation=DetailEvents.generation()
            val active=ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{it.windowId==first.window&&it.isVisibleToUser}
            return NativeDailySurface.nativeChallengePane(active.map{ui.label(it).trim()},active.mapNotNull{it.viewIdResourceName}.toSet())&&
                NativeDailySurface.challengeListStructure(active,{it.viewIdResourceName},{it.parent}){
                    it.isVisibleToUser&&it.windowId==first.window&&it.packageName?.toString()==pkg
                }&&generation==DetailEvents.generation()&&live()
        }
        fun tapTab(title:String):Boolean {
            ui.refreshCache()
            if(!live())return false
            val gen=DetailEvents.generation()
            val n=NativeEarnNavigation.read(ui,first.window,title)?:return false
            val bounds=android.graphics.Rect().also{n.getBoundsInScreen(it)}.takeUnless{it.isEmpty}?:return false
            return ui.clickExactSemanticOwned(n,owner){
                live()&&DetailEvents.generation()==gen&&NativeEarnNavigation.read(ui,first.window,title)==n&&
                    android.graphics.Rect().also{n.getBoundsInScreen(it)}==bounds&&
                    (title!="広告視聴"||challengePane())
            }
        }
        if(!live()||!NativeEarnNavigation.selected(ui,first.window,"広告視聴"))return null
        evidence(runId,"counter_before_refresh","officialBeforeRefresh="+first.value)
        if(!live()||nativeCounter(owner,date)?.value!=first.value)return null
        if(!DailyNativePosition.exactTabRoundTrip(copyVeto,::live,
                {NativeEarnNavigation.selected(ui,first.window,"広告視聴")},
                ::challengePane,
                {tapTab("チャレンジ")},{tapTab("広告視聴")},{ms->delay(ms);ui.refreshCache()}))return null
        if(!live())return null
        val current=stableCounter(date,owner)?.takeIf{live()&&NativeEarnNavigation.selected(ui,first.window,"広告視聴")&&
            nativeCounter(owner,date)?.value==it}?:return null
        evidence(runId,"counter_after_refresh","officialBeforeRefresh="+first.value+";officialAfterRefresh=$current;old_records_preserved")
        Logger.i("ADBASELINE","run=$runId refreshed="+first.value+"->$current")
        return current.takeIf{live()&&NativeEarnNavigation.selected(ui,first.window,"広告視聴")&&
            nativeCounter(owner,date)?.value==it}?.also{
            if(standalone!=null)freshStandalonePosition=FreshStandalonePosition(date,first.window,it)
        }
    }

    /** Single Settings result gate. A potential cap may stop the loop, but cannot report completion here on text alone. */
    private suspend fun confirmStandaloneCap(only:StandaloneAdsOnly,allowRefresh:Boolean=true):Boolean {
        if(!standaloneLive(only))return false
        val initial=standaloneNative(only)?:return false
        fun scope()=standaloneLive(only)&&FocusedOwnedWindow.window(svc,pkg)==initial.window
        fun sameFull()=scope()&&standaloneNative(only)?.let{
            it.window==initial.window&&it.shape==StandaloneAdsOnly.NATIVE_DAILY_FULL
        }==true&&nativeCounter(only.lease,only.day)?.value==DAILY_AD_LIMIT
        fun previousProof()=StandaloneAdsOnly.sameDayFreshCap(only.day,runCatching{OfficialAdStore.observation(svc,only.day)}.getOrNull())
        fun localProof()=freshStandalonePosition==FreshStandalonePosition(only.day,initial.window,DAILY_AD_LIMIT)
        val verified=StandaloneAdsOnly.observeFullWithoutWatch(initial.shape,::scope,{previousProof()||localProof()},
            {val event=svc.activityEvent;stableCounter(only.day,only.lease,event)},
            {if(allowRefresh&&DailyAggregatePass.pending(svc,only.day)==null)refreshOfficialEntry(only.lease.run,only.day,::scope) else null},
            {nativeCounter(only.lease,only.day)?.value}){
            if(!sameFull())false
            else if(previousProof())sameFull()
            else if(!localProof())false
            else OfficialAdStore.publishStandaloneCap(svc,only.day,only.lease.run,::sameFull)
        }
        if(verified&&sameFull())runCatching{
            DailyAggregatePass.pending(svc,only.day)?.takeIf{it.before<DAILY_AD_LIMIT}?.let{
                DailyAggregatePass.settle(svc,it,DAILY_AD_LIMIT,live=::sameFull)
            }
        }
        return verified
    }

    private fun advancedCounterWindow(date:String):Int? {
        val owner=CheckinRuntime.ownership.owner() ?: return null
        val ownsUi=owner.app=="ANA" && owner.run==AutoAccessibilityService.currentRunId &&
            CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())
        if(!ownsUi || blocked() || AutoAccessibilityService.stopRequested || TokyoDate.of()!=date ||
            LimitedVideoHold.active(svc,date) || AccountSafetyStore.pending(svc)!=null)return null
        val root=ui.root() ?: return null
        if(root.packageName?.toString()!=pkg || closeDriver.isRecoverableSurface() ||
            svc.windows.none{it.id==root.windowId&&it.isActive&&it.isFocused})return null
        val labels=labels()
        if(!BoundAdReviewPolicy.mayInspect(true,true,true,false,true,AutoAccessibilityService.foregroundActivity,labels) ||
            ChallengeSignals.dialog(labels) || MaxBoostCoordinator.visible(svc))return null
        return root.windowId
    }

    private suspend fun inspectAdvancedCounter(runId:String,date:String):Int? {
        // An existing task may still show a suspended ad. Leave that window alone.
        val foreground=ui.currentPackage()
        if(foreground!=pkg && (foreground !in setOf("com.miui.home",svc.packageName) ||
                !AdTaskReturn.restore(svc,date,runId,copyVeto::clear)))return null
        val window=advancedCounterWindow(date) ?: return null
        fun sameWindow()=advancedCounterWindow(date)==window
        if(!copyVeto.clear())return null
        if(!entry()){
            val owner=CheckinRuntime.ownership.owner()?:return null
            val gen=DetailEvents.generation()
            val tab=NativeEarnNavigation.read(ui,window,"広告視聴")?:return null
            val bounds=android.graphics.Rect().also{tab.getBoundsInScreen(it)}
            if(!sameWindow()||!copyVeto.action{ui.clickExactSemanticOwned(tab,owner){
                    sameWindow()&&copyVeto.clear()&&DetailEvents.generation()==gen&&
                        NativeEarnNavigation.read(ui,window,"広告視聴")==tab&&
                        android.graphics.Rect().also{tab.getBoundsInScreen(it)}==bounds
                }})return null
            delay(1500)
        }
        return refreshOfficialEntry(runId,date,::sameWindow)
    }

    /** Debug harness calls this only when no task is running; never reserves or changes a viewing record. */
    suspend fun closeObservedOnly(runId: String): Boolean {
        if (AutoAccessibilityService.isRunning || blocked()) return false
        val n = identifyClose() ?: return false
        if(closeDriver.dispatchCommonMBridgeClose(n){false}!=MBridgePlaybackPolicy.CommonClose.NOT_THIS_TYPE)return false
        evidence(runId, "close_only_before", "existing_ad_cleanup_no_ledger_change")
        val r = closeDriver.controlBounds(n) ?: return false
        Logger.i("ADCLOSE", "probe=" + runId + " store=" + observedStoreOverlay + " label=" + ui.label(n) + " bounds=" + r)
        val ok = if (closeDriver.observedTapOnly && r.width() > 0 && r.height() > 0) ui.tap(r.centerX(), r.centerY()) else ui.click(n)
        delay(1000L)
        evidence(runId, "close_only_after", "clicked=" + ok)
        return ok
    }
    /** Read-only navigation probe, used by the controlled instrumentation harness. */
    suspend fun navigateOnly(runId: String): Boolean {
        val ok = navigate(runId)
        evidence(runId, "navigation", if (ok) "AD_ENTRY_READY" else "BLOCKED")
        return ok
    }
    private fun blockedResult(runId: String, date: String, reason: String): DailyAdResult {
        if(standalone!=null)return standaloneResult(runId,date,reason,false,"",inspectOwned=false)
        val cause=if(copyVeto.clear())reason else DailyNativePosition.COPY_HOLD
        DailyAdStore.setState(svc, AdState.BLOCKED, date)
        val c = DailyAdStore.counters(svc, date)
        val r = DailyAdResult(runId, date, c.started, c.completed, c.rewardConfirmed, c.failed, c.unconfirmed, false, AutoAccessibilityService.stopRequested, cause, "")
        Evidence.write(svc, "ad_result_" + runId + ".json", r.toJson().toString(2))
        return r
    }

    private fun standaloneResult(run:String,day:String,reason:String,limit:Boolean,detail:String,inspectOwned:Boolean):DailyAdResult {
        val rows=if(inspectOwned&&standalone?.let{standaloneLive(it)&&FocusedOwnedWindow.window(svc,pkg)!=null}==true)
            runCatching{standaloneJournal(day).snapshot()?.rows?.filter{it.runId==run}}.getOrNull().orEmpty()
            else emptyList()
        val c=AdDayLogic.counters(day,rows)
        val result=DailyAdResult(run,day,c.started,c.completed,c.rewardConfirmed,c.failed,c.unconfirmed,limit,
            AutoAccessibilityService.stopRequested,reason,detail)
        Evidence.write(svc,"ad_standalone_result_"+run+".json",result.toJson().toString(2))
        return result
    }

    private fun interactionPort(runId:String,date:String,attempt:AdAttempt,
        strictJournal:StandaloneAdsJournal?=null,ownedReturn:()->Boolean={false},ownedDeparture:()->Boolean={false},
        exactDeparture:(StalledAdRestart.WatchSdk)->Unit={}):AdInteractionPort {
        val index=attempt.index.toString()
        val incident=FaultStore.recoveryId(attempt.runId,"daily_ads",index)
        var savedCloseScene=false
        val standaloneClose=StandaloneAdsOnly.CloseOnce()
        var standaloneCloseEpoch=-1L
        var standaloneCloseBounds:android.graphics.Rect?=null
        val owner=CheckinRuntime.ownership.owner()
        return object : AdInteractionPort {
            override fun now() = android.os.SystemClock.elapsedRealtime()
            override fun stopped() = AutoAccessibilityService.stopRequested || !AutoAccessibilityService.isConnected() ||
                TokyoDate.of()!=date||standalone?.let{!standaloneLive(it)}==true
            override fun stopReason() = if (!AutoAccessibilityService.isConnected()) "accessibility_disconnected" else if (TokyoDate.of() != date) "phone_jst_date_changed" else "user_stopped"
            override suspend fun frame(): AdFrame {
                if(!AccountSafety.authorize(svc,"daily_ad"))return AdFrame(ui.currentPackage()==pkg,false,manualRequired=true)
                if(!copyVeto.clear())return AdFrame(true,false,unverifiedNativeDailyCopy=true)
                StalledAdRestart.watchSdk(svc)?.let(exactDeparture)
                if(standalone==null)closeDriver.restoreAdAfterStore()
                ui.refreshCache()
                val ls = labels()
                // Count and receipt are independent. Copy in an ANA-hosted SDK is neither.
                nativeCounter(owner,date)?.let{return AdFrame(true,true,it.value,blocked=blocked())}
                val nativeHome=AutoAccessibilityService.foregroundActivity==VisibleDailyCounter.HOME&&
                    FocusedOwnedWindow.window(svc,pkg)!=null&&!closeDriver.isRecoverableSurface()
                if(!copyVeto.clear())return AdFrame(true,false,unverifiedNativeDailyCopy=true)
                val loading=AdNativeLoadingWindow.find(ui,pkg)
                if(loading!=null)return AdFrame(true,false,blocked=blocked(),nativeLoadingWindow=loading.windowId)
                if(standalone!=null){
                    observedClose=null
                    standaloneCloseBounds=null
                    if(standaloneSdkFence?.invoke()!=true)
                        return AdFrame(ui.currentPackage()==pkg,false,blocked=blocked(),
                            limit=nativeHome&&AdSignals.limit(ls),error=nativeHome&&AdSignals.error(ls))
                    val epoch=DetailEvents.generation()
                    if(standaloneClose.available()){
                        val x=closeDriver.observeProtectedClose(allowMBridgeWebEndCard=true)
                        val bounds=x?.let(closeDriver::controlBounds)
                        if(x!=null&&bounds!=null&&DetailEvents.generation()==epoch&&standaloneSdkFence?.invoke()==true){
                            observedClose=x
                            standaloneCloseBounds=bounds
                            standaloneCloseEpoch=epoch
                        }
                    }
                    return AdFrame(true,false,closeAvailable=observedClose!=null,blocked=blocked(),adSurface=true,
                        part=AdSignals.part(ls))
                }
                observedClose = identifyClose(allowUnityRightPlayableAdvance=true,allowOwnedWarningPlayback={!blocked()&&!stopped()})
                if (observedClose == null && closeDriver.revealIfNeeded())
                    observedClose = identifyClose(allowUnityRightPlayableAdvance=true,allowOwnedWarningPlayback={!blocked()&&!stopped()})
                return AdFrame(ui.currentPackage()==pkg,false,null,false,observedClose!=null,
                    nativeHome&&AdSignals.limit(ls),nativeHome&&AdSignals.error(ls),blocked(),
                    ui.currentPackage() == pkg && (closeDriver.isAdSurface() ||
                        ui.foregroundNodes().any { it.isVisibleToUser && (ui.label(it).contains("Skip Ad") || AdSignals.part(listOf(ui.label(it))) != null) }),
                    part = AdSignals.part(ls), storeOverlay = observedStoreOverlay,
                    nativePangleRender = closeDriver.isNativePangleRender(),
                    unitySkipStoreVideo = ui.currentPackage() == pkg && UnityClosePolicy.skipStoreVideo(AutoAccessibilityService.foregroundActivity, ls),
                    unityRightPlayable=closeDriver.observedUnityRightPlayable,
                    advanceControl=closeDriver.observedAdvanceControl)
            }
            override suspend fun extendedObservationSource(source: String) {
                Logger.i("ADTASK", "run=$runId #" + attempt.index + " extended_observation source=" + source + " cap=300s")
            }
            override suspend fun close(): Boolean {
                val n = observedClose ?: return false
                if(standalone!=null){
                    val token=owner?:return false
                    val bounds=standaloneCloseBounds?:return false
                    fun closeLive()=standaloneSdkFence?.invoke()==true&&!stopped()&&!entry()&&
                        DetailEvents.generation()==standaloneCloseEpoch&&closeDriver.controlBounds(n)==bounds
                    if(!closeLive()||closeDriver.observeProtectedClose(allowMBridgeWebEndCard=true)!=n)return false
                    return standaloneClose.send(::closeLive){entered->
                        closeDriver.sendProtectedAdAction(n,ui,token,::closeLive){entered()}
                    }
                }
                when(val common=closeDriver.dispatchCommonMBridgeClose(n){!stopped()&&!blocked()&&!entry()}){
                    MBridgePlaybackPolicy.CommonClose.NOT_THIS_TYPE->Unit
                    else->return common==MBridgePlaybackPolicy.CommonClose.SENT
                }
                val rightAdvance=closeDriver.observedUnityRightStoreAdvance
                val rightEnd=closeDriver.observedUnityRightEndCross
                if (rightAdvance || rightEnd || !savedCloseScene && System.currentTimeMillis()-attempt.startedAt>=95_000L) {
                    if(!rightAdvance)savedCloseScene=true
                    FaultStore.beforeRecovery(svc,runId,"daily_ads",index,incident,
                        if(rightAdvance)"unity_store_advance" else if(rightEnd)"unity_post_store_close" else "ad_close")
                    ui.refreshCache()
                    if (stopped()||ui.root()?.windowId!=n.windowId) return false
                }
                if (!n.refresh() || !n.isVisibleToUser || !n.isEnabled || entry()) return false
                val r = closeDriver.controlBounds(n) ?: return false
                Logger.i("ADCLOSE", "run=" + runId + " #" + attempt.index + " store=" + observedStoreOverlay + " label=" + ui.label(n) + " bounds=" + r)
                return closeDriver.dispatchUnityRightStoreAction(n) ?:
                    if (closeDriver.observedTapOnly && r.width() > 0 && r.height() > 0) ui.tap(r.centerX(), r.centerY()) else ui.click(n)
            }
            override suspend fun receiptObserved(frame:AdFrame,before:Int) {
                // There is no attested transient native daily-receipt shape; do not promote text to an attempt receipt.
                error("native_daily_receipt_shape_unverified")
            }
            override suspend fun completionObserved(frame:AdFrame,before:Int,reward:Boolean) {
                if(reward&&frame.anaForeground&&frame.watched==before+1){
                    if(strictJournal==null)OfficialAdStore.commitReceipt(svc,date,attempt,before,frame.watched!!)
                    else check(strictJournal.commitReceipt(attempt,before,frame.watched!!,ownedReturn){
                        ReliableLedger.readForDisplay(svc,"dailyReceipt",date,attempt.runId+":"+attempt.index+":"+attempt.startedAt)
                    }){"standalone_same_watch_receipt_not_proven"}
                }
            }
            override suspend fun dismissReceipt()=Unit
            override suspend fun diagnostic(reason:String){
                if(standalone==null)FaultStore.capture(svc,runId,"daily_ads",reason,attempt.index.toString())
                else Logger.i("ADTASK","run=$runId standalone_watch_observation_end=$reason")
            }
            override suspend fun progress(part: AdPart) {
                Logger.i("ADPART", "run=" + runId + " #" + attempt.index + " part=" + part.current + "/" + part.total)
                evidence(runId, attempt.index.toString() + "_part_" + part.current, "ad_part=" + part.current + "/" + part.total)
            }
            override suspend fun state(state: AdState) {
                if(strictJournal==null){
                    OfficialAdStore.transition(svc,date,attempt.runId,attempt.index,state)
                    DailyAdStore.setState(svc,state,date)
                }else strictJournal.transition(attempt,state,ownedDeparture())
                Logger.i("ADTASK", "run=$runId #" + attempt.index + " state=" + state)
                if (state != AdState.AD_CLOSE_AVAILABLE || !closeDriver.recentlyRevealed)
                    evidence(runId, attempt.index.toString() + "_" + state.name, state.name)
            }
        }
    }
    private suspend fun recoverExisting(runId:String,date:String,original:AdAttempt):String? {
        if(!copyVeto.clear())return DailyNativePosition.COPY_HOLD
        val base=java.io.File(svc.getExternalFilesDir(null)?:svc.filesDir,"evidence")
        val departure=java.io.File(base,"ad_"+original.runId+"_"+original.index+"_AD_PLAYING.txt")
        val departed=original.adDepartureObserved||(departure.isFile&&departure.readText().let{it.startsWith("state=AD_PLAYING")&&it.contains("dateJst="+date)})
        suspend fun fail(why:String):String {
            evidence(runId,"recover_existing_"+original.index+"_blocked",why+";original_identity_preserved;no_new_start")
            Logger.w("ADRECOVER","run=$runId originalRun="+original.runId+" index="+original.index+" blocked="+why+" no_new_start=true")
            return why
        }
        evidence(runId,"recover_existing_"+original.index+"_before",original.toJson().toString())
        // Codex B18c gate (1): an unproven limited video join may own whatever ad window is left; an old daily ad never takes it.
        if(LimitedVideoHold.active(svc,date))return fail("limited_video_hold_may_own_window")
        if(!departed)return fail(OfficialAdRecoveryPolicy.ORIGINAL_DEPARTURE_PROOF_MISSING)
        if(ui.currentPackage()!=pkg&&(!copyVeto.clear()||!AdTaskReturn.restoreOrRelaunchIfGone(svc,date,runId,copyVeto::clear)))return fail("original_ana_task_unavailable")
        if(!copyVeto.clear())return DailyNativePosition.COPY_HOLD
        ui.refreshCache();closeDriver.beginFlow()
        if(!closeDriver.isRecoverableSurface()&&!AdSignals.receipt(labels())){
            val token=CheckinRuntime.ownership.owner()
            val mayInspect=BoundAdReviewPolicy.mayInspect(AutoAccessibilityService.isConnected(),TokyoDate.of()==date,
                token?.app=="ANA"&&token.run==AutoAccessibilityService.currentRunId&&CheckinRuntime.ownership.valid(token,android.os.SystemClock.elapsedRealtime()),
                AutoAccessibilityService.stopRequested,ui.currentPackage()==pkg,AutoAccessibilityService.foregroundActivity,labels())
            var fresh:Int?=null
            if(copyVeto.clear()&&mayInspect&&navigate(runId,reviewOnly=true))fresh=refreshOfficialEntry(runId,date)
            if(!copyVeto.clear())return DailyNativePosition.COPY_HOLD
            if(fresh!=null)OfficialAdStore.observe(svc,date,fresh,runId,"original_sdk_missing_fresh_counter_only_unknown_not_resolved")
            return fail(BoundAdReviewPolicy.missingSurfaceReason(original.officialBefore,fresh))
        }
        // Only an actual original SDK/receipt consumes one of the existing two bounded reviews.
        if(!OfficialAdStore.beginBoundRecovery(svc,date,original,departed))return fail("original_ad_recovery_binding_or_budget_rejected")
        RunForegroundService.start(svc,"继续原每日广告 · 未新增观看")
        val receipt=AdInteraction(interactionPort(runId,date,original)).awaitReceipt(original.officialBefore,previousDepartureObserved=true)
        val tag="recover_existing_"+original.index+"_receipt"
        evidence(runId,tag,receipt.toString())
        if(!OfficialAdStore.finishBoundRecovery(svc,date,original,receipt,"ad_"+runId+"_"+tag+".txt"))return fail(
            if(receipt.reason.isNotBlank())receipt.reason else "existing_official_ad_recovery_not_confirmed")
        OfficialAdStore.observe(svc,date,receipt.after,runId,"same_original_ad_fresh_reward_receipt_and_exact_plus_one_after_recovery")
        Logger.i("ADRECOVER","run="+runId+" originalRun="+original.runId+" index="+original.index+" startedAtPreserved="+original.startedAt+" after="+receipt.after+" no_new_start=true")
        return null
    }
    /** Review one explicit native load failure; no advertisement is opened by this method. */
    private suspend fun reviewKnownLoadFailure(runId:String,date:String):Boolean {
        val rows=OfficialAdStore.attempts(svc,date);val a=rows.lastOrNull()?:return false
        if(OfficialLoadFailurePolicy.key(a) in OfficialAdStore.reviewedKeys(svc,date)||
            OfficialAdStore.nativeLoadFailureProof(svc,date,a)==null)return false
        fun live()=TokyoDate.of()==date&&!blocked()&&!AutoAccessibilityService.stopRequested&&AccountSafety.authorize(svc,"daily_load_review")
        if(!live())return false
        ui.refreshCache()
        if(ui.currentPackage()==pkg&&AdSignals.loadFailure(labels())){
            val ok=ui.foregroundNodes().singleOrNull{it.isVisibleToUser&&it.isEnabled&&it.viewIdResourceName=="android:id/button1"&&ui.label(it)=="OK"}?:return false
            evidence(runId,"load_failure_"+a.index+"_before_dismiss",a.toJson().toString())
            if(!live()||!ui.click(ok))return false
            delay(800L)
        }
        val waitMs=(a.finishedAt+30_000L-System.currentTimeMillis()).coerceIn(0L,30_000L)
        repeat(((waitMs+799L)/800L).toInt()){if(!live())return false;delay(800L)}
        if(!live()||!navigate(runId))return false
        val fresh=refreshOfficialEntry(runId,date)?:return false
        if(!live()||!OfficialAdStore.reviewLoadFailure(svc,date,runId,fresh))return false
        OfficialAdStore.observe(svc,date,fresh,runId,"native_load_failure_review_fresh_unchanged_counter_original_failed_kept")
        evidence(runId,"load_failure_"+a.index+"_reviewed_no_gain",a.toJson().toString()+";freshOfficial="+fresh+";original_failed_preserved")
        Logger.i("ADLOAD_REVIEW","run="+runId+" originalRun="+a.runId+" index="+a.index+" unchanged="+fresh+" originalFailedKept=true")
        return true
    }
    /** Review one timed-out ad once its window is gone; no advertisement is opened by this method. */
    private suspend fun reviewBlankStall(runId:String,date:String):Boolean {
        val rows=OfficialAdStore.attempts(svc,date);val a=rows.lastOrNull()?:return false
        val quiet=OfficialLoadFailurePolicy.quietReturn(a)
        ui.refreshCache()
        val home=svc.packageManager.resolveActivity(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME),0)?.activityInfo?.packageName
        if(!OfficialLoadFailurePolicy.blankStall(a)&&!quiet&&!OfficialLoadFailurePolicy.undispatched(a)||OfficialLoadFailurePolicy.key(a) in OfficialAdStore.reviewedKeys(svc,date)||
            OfficialLoadFailurePolicy.adWindowInFront(AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity),ui.currentPackage(),home))return false
        // A quiet return is only reviewed by a later run once 30 minutes have passed; this run does not wait for it.
        if(quiet&&System.currentTimeMillis()-a.finishedAt<OfficialLoadFailurePolicy.QUIET_RETURN_MS){
            Logger.i("ADBLANK","run=$runId quiet_return_wait originalRun="+a.runId+" index="+a.index);return false}
        fun live()=TokyoDate.of()==date&&!blocked()&&!AutoAccessibilityService.stopRequested&&AccountSafety.authorize(svc,"daily_blank_review")
        val waitMs=(a.finishedAt+60_000L-System.currentTimeMillis()).coerceIn(0L,60_000L)
        repeat(((waitMs+799L)/800L).toInt()){if(!live())return false;delay(800L)}
        if(!live()||!navigate(runId,reviewOnly=true))return false
        val fresh=refreshOfficialEntry(runId,date)?:return false
        val adClosed=!AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)
        if(!live()||!OfficialAdStore.reviewBlankStall(svc,date,runId,fresh,adClosed)){
            Logger.w("ADBLANK","run=$runId review_rejected originalRun="+a.runId+" index="+a.index+" before="+a.officialBefore+" fresh="+fresh);return false}
        OfficialAdStore.observe(svc,date,fresh,runId,"blank_ad_review_fresh_unchanged_counter_original_unknown_kept")
        evidence(runId,"blank_ad_"+a.index+"_reviewed",a.toJson().toString()+";freshOfficial="+fresh+";original_unconfirmed_preserved")
        Logger.i("ADBLANK","run=$runId reviewed originalRun="+a.runId+" index="+a.index+" unchanged="+fresh+" originalUnconfirmedKept=true")
        return true
    }
    /**
     * 11/25 (user): the receipt was seen but the official counter stayed at the viewing's baseline. Restart ANA, read the
     * fresh counter, wait, read it again. A counter that moved by exactly one commits the original receipt; two unchanged
     * reads record the viewing as not counted (UNCONFIRMED kept) and free the next official slot. Nothing is replayed here.
     */
    private suspend fun reviewUncountedReceipt(runId:String,date:String,a:AdAttempt):Boolean {
        fun live()=copyVeto.clear()&&TokyoDate.of()==date&&!blocked()&&!AutoAccessibilityService.stopRequested&&AccountSafety.authorize(svc,"daily_uncounted_review")
        if(!OfficialLoadFailurePolicy.mayStartUncounted(OfficialAdStore.attempts(svc,date),date,TokyoDate.of(),OfficialAdStore.hasRecordedReceipt(svc,date,a),
                System.currentTimeMillis()-a.finishedAt,OfficialAdStore.reviewedKeys(svc,date),OfficialAdStore.uncountedReviews(svc,date)))return false
        val controller=AutoAccessibilityService.currentRunId?:return false
        if(!live()||!StalledAdRestart.restartForUncountedDaily(svc,date,controller,a,copyVeto=copyVeto){
                ui.refreshCache()
                ui.currentPackage()==pkg && !closeDriver.isAdSurface() && entry() &&
                    nativeCounter(date=date)?.value==a.officialBefore
            })return false
        fun gained(fresh:Int):Boolean{
            if(fresh!=a.officialBefore+1||!OfficialAdStore.reconcileRecordedReceipt(svc,date,a,fresh))return false
            OfficialAdStore.observe(svc,date,fresh,runId,"uncounted_receipt_counted_after_ana_restart_no_new_start")
            FaultStore.recoveryEvent(runId,FaultStore.recoveryId(a.runId,"daily_ads",a.index.toString()),"official_counter","watched=$fresh")
            Logger.i("ADUNCOUNTED","run=$runId index="+a.index+" counted_after_restart after="+fresh);return true
        }
        if(!live()||!navigate(runId,reviewOnly=true))return false
        val first=refreshOfficialEntry(runId,date)?:return false
        if(first!=a.officialBefore)return gained(first)
        repeat(150){if(!live())return false;delay(800L)}   // two minutes between the reads
        if(!live()||!navigate(runId,reviewOnly=true))return false
        val second=refreshOfficialEntry(runId,date)?:return false
        if(second!=a.officialBefore)return gained(second)
        val adClosed=!AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)
        if(!live()||!OfficialAdStore.reviewUncountedReceipt(svc,date,runId,first,second,adClosed)){
            Logger.w("ADUNCOUNTED","run=$runId review_rejected index="+a.index+" first=$first second=$second");return false}
        OfficialAdStore.observe(svc,date,second,runId,"uncounted_receipt_review_two_fresh_unchanged_counters_original_unconfirmed_kept")
        FaultStore.recoveryEvent(runId,FaultStore.recoveryId(a.runId,"daily_ads",a.index.toString()),"official_counter","unchanged=$second")
        evidence(runId,"uncounted_"+a.index+"_reviewed_not_counted",a.toJson().toString()+";first=$first;second=$second;ana_restarted;original_unconfirmed_preserved")
        Logger.i("ADUNCOUNTED","run=$runId index="+a.index+" not_counted unchanged=$second originalUnconfirmedKept=true")
        return true
    }
    internal suspend fun runStandalone(only:StandaloneAdsOnly,request:StandaloneAdsOnly.Request,
        expected:StandaloneAdsOnly.Focused<CurrentOfficialResume.Neutral>):DailyAdResult {
        check(standalone==null)
        standalone=only
        standaloneAdmission=expected
        admittedSourceDay=only.day
        val runId=only.lease.run
        if(!confirmStandaloneNative(only,expected)||!AccountSafety.authorize(svc,"standalone_daily_ads"))
            return blockedResult(runId,only.day,"standalone_ads_requires_clean_ana_foreground")
        if(DailyAggregatePass.pending(svc,only.day)!=null)return runDailyAggregate(runId,only.day,request.maxAttempts)
        if(!navigateStandalone(only))return blockedResult(runId,only.day,"standalone_ads_requires_clean_ana_foreground")
        val native=standaloneNative(only)?:return blockedResult(runId,only.day,"standalone_ads_scope_lost")
        if(native.shape==StandaloneAdsOnly.NATIVE_DAILY_FULL){
            return if(confirmStandaloneCap(only))standaloneResult(runId,only.day,"",true,"official_limit",inspectOwned=false)
                else blockedResult(runId,only.day,"standalone_full_counter_unverified")
        }
        Logger.i("ADTASK","run=$runId standalone_native_foreground_confirmed old_history_not_credited")
        return runDailyAggregate(runId,only.day,request.maxAttempts)
    }

    /** Natural daily Ads can follow only its own already visible, native navigation; no login/old row reads. */
    private suspend fun navigateAggregateAds(owner:UiOwnership.Token,date:String,live:()->Boolean,
        diagnostic:NaturalAdsNavigationDiagnostics):Boolean {
        fun reject(reason:NaturalAdsNavigationDiagnostics.Reason)=diagnostic.reject(reason)
        val route=NaturalAdsRoute()
        fun reached(pane:NativeDailySurface.Sample):Boolean =
            if(!route.acceptsWindow(pane.window))diagnostic.paneUnproven(true)
            else live()||reject(NaturalAdsNavigationDiagnostics.Reason.ROUND_NOT_LIVE)
        nativeCounter(owner,date)?.let{return reached(it)}
        repeat(12){
            diagnostic.poll()
            if(!live())return reject(NaturalAdsNavigationDiagnostics.Reason.ROUND_NOT_LIVE)
            if(DailyAggregatePass.pending(svc,date)!=null)
                return reject(NaturalAdsNavigationDiagnostics.Reason.CURRENT_DAILY_EDGE)
            if(!existingDailyInput())return reject(NaturalAdsNavigationDiagnostics.Reason.EXISTING_INPUT_VETO)
            if(closeDriver.isRecoverableSurface())return reject(NaturalAdsNavigationDiagnostics.Reason.RECOVERABLE_AD_SURFACE)
            if(NativeDailySurface.unverifiedReceiptCopy(svc,ui))return reject(NaturalAdsNavigationDiagnostics.Reason.UNVERIFIED_RECEIPT)
            ui.refreshCache()
            nativeCounter(owner,date)?.let{return reached(it)}
            var focus:FocusedOwnedWindow.Failure?=null
            val window=FocusedOwnedWindow.window(svc,pkg){focus=it}?:return diagnostic.reject(
                NaturalAdsNavigationDiagnostics.Reason.FOCUSED_WINDOW_INVALID,focus)
            if(!route.acceptsWindow(window))return diagnostic.paneUnproven(true)
            val generation=DetailEvents.generation()
            val labels=ui.foregroundNodes().filter{it.isVisibleToUser&&it.windowId==window}.map(ui::label)
            val host=Triple(VisibleDailyCounter.HOME,pkg,window)
            if(AutoAccessibilityService.foregroundStamp!=host)
                return reject(NaturalAdsNavigationDiagnostics.Reason.HOME_STAMP_MISMATCH)
            if(ChallengeSignals.dialog(labels))return reject(NaturalAdsNavigationDiagnostics.Reason.CHALLENGE_DIALOG)
            if(MaxBoostCoordinator.visible(svc))return reject(NaturalAdsNavigationDiagnostics.Reason.MAX_DIALOG)
            if(NativeResumeHandler.read(svc,NativeResumeHandler.Scope(NativeResumeHandler.Entry.OBSERVE_ONLY,live))!=null)
                return reject(NaturalAdsNavigationDiagnostics.Reason.CURRENT_RESUME)
            val role=route.next(window,generation,
                ads={NativeEarnNavigation.read(ui,window,NaturalAdsRoute.Control.ADS.label)},
                earnFrom={ManualTomorrow.navigationFrame(svc)},
                homeEarn={NativeEarnNavigation.read(ui,window,NaturalAdsRoute.Control.EARN.label)},
                selectedAds={NativeEarnNavigation.selected(ui,window,NaturalAdsRoute.Control.ADS.label)})
            if(role!=null){
                val (control,node)=role
                val bounds=android.graphics.Rect().also(node::getBoundsInScreen).takeUnless{it.isEmpty}
                    ?:return reject(NaturalAdsNavigationDiagnostics.Reason.EMPTY_NAVIGATION_BOUNDS)
                diagnostic.beginControl()
                val sent=route.dispatch(control,window,generation){
                    ui.clickExactSemanticOwnedAtBoundary(node,owner,{
                        live()&&existingDailyInput()&&DailyAggregatePass.pending(svc,date)==null&&
                            (control!=NaturalAdsRoute.Control.EARN||ManualTomorrow.navigationFrame(svc)==window)&&
                            !NativeEarnNavigation.selected(ui,window,NaturalAdsRoute.Control.ADS.label)&&
                            FocusedOwnedWindow.window(svc,pkg)==window&&AutoAccessibilityService.foregroundStamp==host&&
                            DetailEvents.generation()==generation&&NativeEarnNavigation.read(ui,window,control.label)==node&&
                            android.graphics.Rect().also(node::getBoundsInScreen)==bounds
                    }){valid,emit->valid()&&diagnostic.invokeControl(emit)}
                }
                if(!diagnostic.controlResult(sent))return false
            }
            delay(500L)
        }
        val pane=nativeCounter(owner,date)?:return diagnostic.paneUnproven(route.sentControl||route.waitingForPane)
        return reached(pane)
    }

    /** The Settings lane supplies its already admitted own idle lease; the routine supplies its existing controller lease. */
    internal suspend fun runDailyAggregate(runId:String,date:String,maxAttempts:Int=DAILY_AD_LIMIT):DailyAdResult {
        admittedSourceDay=date
        val only=standalone
        val owner=CheckinRuntime.ownership.owner()
        val session=svc.resumeObservationSession
        val foreign=svc.anaForeignWindowSequence.get()
        fun roundLive():Boolean=owner!=null&&owner.app=="ANA"&&owner.run==AutoAccessibilityService.currentRunId&&
            AutoAccessibilityService.instance===svc&&CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())&&
            session==svc.resumeObservationSession&&foreign==svc.anaForeignWindowSequence.get()&&TokyoDate.of()==date&&
            !blocked()&&!AutoAccessibilityService.stopRequested&&AccountSafetyStore.pending(svc)==null&&
            !LimitedVideoHold.active(svc,date)&&copyVeto.clear()&&!RewardClaimPolicy.nativeRetained(svc,date)&&
            only?.let(::standaloneLive)!=false
        fun permitWatch()=roundLive()&&Prefs.loadBlocking(svc).adEnabled&&only?.let(::standaloneMayStartView)!=false&&
            AccountSafety.authorize(svc,"daily_official_current_watch")
        fun failed(reason:String)=DailyAdResult(runId,date,0,0,0,0,0,false,AutoAccessibilityService.stopRequested,reason,"")
        if(owner==null||!roundLive())return failed("daily_current_scope_lost")
        val pendingEdge=DailyAggregatePass.pending(svc,date)
        if(pendingEdge!=null){
            // Resumption of a physical edge is read-only even when the new entry owns the UI lease.
            // An undated retained 今日 pane alone authenticates neither midnight nor an ad result.
            val event=svc.activityEvent
            val positionWindow=FocusedOwnedWindow.window(svc,pkg)
            val priorTrustedCap=StandaloneAdsOnly.sameDayFreshCap(date,runCatching{OfficialAdStore.observation(svc,date)}.getOrNull())
            fun positionIsCurrent(counter:Int):Boolean=roundLive()&&svc.activityEvent==event&&
                FocusedOwnedWindow.window(svc,pkg)==positionWindow&&nativeCounter(owner,date)?.let{
                    it.window==positionWindow&&it.value==counter
                }==true&&StalledAdRestart.watchSdk(svc)==null
            fun anchored(counter:Int):Boolean=
                (counter==DAILY_AD_LIMIT&&priorTrustedCap)||
                DailyAggregatePass.currentCausalReturn(svc,pendingEdge,event,positionWindow?:-1)||
                DailyAggregatePass.verifiedReturnPosition(svc,pendingEdge)==counter
            val result=DailyAggregatePass.observePending(pendingEdge,{
                val initial=nativeCounter(owner,date)
                if(initial==null||!positionIsCurrent(initial.value))null
                else stableCounter(date,owner,event,accept={DailyAggregatePass.pendingRise(pendingEdge,it,anchored(it))},
                    scope={roundLive()&&svc.activityEvent==event&&FocusedOwnedWindow.window(svc,pkg)==positionWindow})
                    ?.takeIf{positionIsCurrent(it)&&anchored(it)}
                    ?.let{DailyAggregatePass.PureCounter(date,initial.window,it,true)}
            },{seen->positionIsCurrent(seen.count)&&anchored(seen.count)},{seen->
                // Shared trusted cap publication uses the same scope guard at the final commit. If
                // it cannot be published yet, retain the causal EDGE and retry reading without input.
                val ok=if(seen.count<DAILY_AD_LIMIT)true else if(priorTrustedCap)positionIsCurrent(seen.count)
                    else OfficialAdStore.publishStandaloneCap(svc,date,runId,{positionIsCurrent(seen.count)&&anchored(seen.count)},
                        aggregateRoutine=only==null)
                val settled=ok&&DailyAggregatePass.settle(svc,pendingEdge,seen.count,live={positionIsCurrent(seen.count)&&anchored(seen.count)})
                if(settled&&only==null){
                    DailyAggregatePass.rememberCounter(date,seen.count)
                    DailyAggregatePass.rememberGain(date,owner.run,pendingEdge.before,seen.count)
                }
                settled
            },{_->DayReceiptFacts.counter(svc,date).complete})
            return DailyAdResult(runId,date,0,0,0,0,0,result.done,AutoAccessibilityService.stopRequested,
                result.reason.takeUnless{result.done}.orEmpty(),"official_count="+(result.count?.toString()?:"unknown"))
        }
        if(only==null){
            if(!Prefs.loadBlocking(svc).adEnabled)return failed("disabled")
            // Never take over an ad, retention or resume modal that belongs to another real active step.
            val scope=NativeResumeHandler.Scope(NativeResumeHandler.Entry.OBSERVE_ONLY,::roundLive)
            if(NativeResumeHandler.read(svc,scope)!=null||StalledAdRestart.watchSdk(svc)!=null)
                return failed("daily_other_current_effect_in_front")
            if(nativeCounter(owner,date)==null){
                val diagnostic=NaturalAdsNavigationDiagnostics()
                val reached=if(DailyAggregatePass.pending(svc,date)!=null)
                    diagnostic.reject(NaturalAdsNavigationDiagnostics.Reason.CURRENT_DAILY_EDGE)
                else navigateAggregateAds(owner,date,::roundLive,diagnostic)
                if(!reached){
                    diagnostic.summary()?.let{summary->runCatching{Logger.i("ADTASK",summary)}}
                    return failed("ads_page_unreachable")
                }
            }
        }
        var ownEdge:DailyAggregatePass.Edge?=null
        var returnEvent:ForegroundActivityEvent?=null
        var returnWindow:Int?=null
        val port=object:DailyAggregatePass.Port {
            override fun live()=roundLive()
            override suspend fun starting():Int? {
                val event=svc.activityEvent
                val start=DailyAggregatePass.starting(DailyAggregatePass.pending(svc,date)!=null,{
                    val prior=runCatching{OfficialAdStore.observation(svc,date)}.getOrNull()
                    StandaloneAdsOnly.sameDayFreshCap(date,prior)&&nativeCounter(owner,date)?.value==DAILY_AD_LIMIT&&
                        stableCounter(date,owner,event)==DAILY_AD_LIMIT&&roundLive()&&svc.activityEvent==event&&
                        nativeCounter(owner,date)?.value==DAILY_AD_LIMIT
                },{
                    refreshOfficialEntry(runId,date){roundLive()&&DailyAggregatePass.pending(svc,date)==null}
                })
                if(only==null&&start!=null&&start<DAILY_AD_LIMIT&&roundLive()&&nativeCounter(owner,date)?.value==start)
                    DailyAggregatePass.rememberCounter(date,start)
                return start
            }
            override suspend fun watch(before:Int):DailyAggregatePass.Return {
                val no=DailyAggregatePass.Return(false,false,false)
                if(!permitWatch())return no
                val target=dailyWatchControl(date,before,owner)?:return no
                if(DailyAggregatePass.pending(svc,date)!=null)return no
                val edge=DailyAggregatePass.Edge(date,runId,before,java.util.UUID.randomUUID().toString())
                fun exact()=permitWatch()&&dailyWatchControl(date,before,owner)==target
                var physical=false
                var acceptedAt=0L
                var causal:CurrentOfficialResume.WatchEdge?=null
                returnEvent=null;returnWindow=null
                closeDriver.beginFlow()
                val sent=try{ui.clickExactSemanticOwnedAtBoundary(target.node,owner,::exact){valid,emit->
                    if(!valid()||!DailyAggregatePass.arm(svc,edge,valid))false
                    else if(!valid()){
                        DailyAggregatePass.settle(svc,edge,null,noInput=true,live={true});false
                    }else{
                        val start=svc.activityEvent
                        val at=android.os.SystemClock.uptimeMillis()
                        val proof=CurrentOfficialResume.WatchEdge.fromFocusedNative(target.window,
                            FocusedOwnedWindow.window(svc,pkg),VisibleDailyCounter.HOME,start,
                            start==target.activityEvent&&valid(),at)
                        if(proof==null){
                            DailyAggregatePass.settle(svc,edge,null,noInput=true,live={true});false
                        }else {
                            acceptedAt=at;causal=proof;ownEdge=edge
                            physical=true
                            emit()
                        }
                    }
                }}catch(e:kotlinx.coroutines.CancellationException){throw e}
                  catch(_:RuntimeException){false}
                if(!physical)return no
                // False/exception at a real Android invocation is not a second chance. Its only next step
                // is observation of the already captured causal edge, with SDK close disabled.
                var failedSdk=false
                var sdk:StalledAdRestart.WatchSdk?=null
                var departure:ForegroundActivityEvent?=null
                var closeNode:android.view.accessibility.AccessibilityNodeInfo?=null
                var closeGeneration=-1L
                var completeRenderer=false
                val playback=DailyAggregatePass.Playback()
                val closeOnce=StandaloneAdsOnly.CloseOnce()
                fun ownedSdk():Boolean {
                    val seen=sdk?:return false
                    val event=departure?:return false
                    val fresh=StalledAdRestart.watchSdk(svc)?:return false
                    return roundLive()&&svc.activityEvent==event&&fresh.current(svc)&&seen.safety==target.risk&&
                        DailyAggregatePass.sameProvider(seen,fresh)&&svc.activityEvent==event
                }
                val observer=object:AdInteractionPort {
                    override fun now()=android.os.SystemClock.elapsedRealtime()
                    override fun stopped()=!roundLive()
                    override suspend fun pause(ms:Long){delay(ms)}
                    override suspend fun dismissReceipt()=Unit
                    override suspend fun state(state:AdState)=Unit
                    override suspend fun frame():AdFrame {
                        if(!roundLive()||failedSdk)return AdFrame(false,false,blocked=true)
                        val event=svc.activityEvent
                        val observed=StalledAdRestart.watchSdk(svc)
                        if(observed!=null&&event!=null){
                            if(departure==null&&causal?.ownsProvider(event,observed)==true&&observed.safety==target.risk&&
                                observed.current(svc)){
                                departure=event;sdk=observed
                                target.activityEvent?.let{beforeEvent->causal?.let{proof->
                                    DailyAggregatePass.rememberDeparture(edge,svc,foreign,target.risk,proof,beforeEvent,event)
                                }}
                            }
                            if(!ownedSdk()){failedSdk=true;return AdFrame(false,false,blocked=true)}
                            val window=observed.window
                            closeNode=closeDriver.observeOwnedDailyClose(window,observed.activity)
                            closeGeneration=DetailEvents.generation()
                            val rendered=closeDriver.dailyRendererSample(window,observed.activity)
                            completeRenderer=if(ownedSdk()&&rendered!=null)playback.observe(rendered,android.os.SystemClock.elapsedRealtime())
                                else {playback.invalidate();false}
                            return AdFrame(true,false,closeAvailable=DailyAggregatePass.mayClose(sent,ownedSdk(),closeNode!=null),adSurface=true)
                        }
                        val current=nativeCounter(owner,date)
                        val realReturn=current!=null&&causal?.ownsNativeReturn(event,departure,current.window)==true&&
                            DailyNativePosition.actualNativeReturn(target.activityEvent,acceptedAt,departure,event)
                        if(realReturn){
                            returnEvent=event;returnWindow=current?.window
                            return AdFrame(true,true,current?.value)
                        }
                        if(departure!=null){playback.invalidate();completeRenderer=false}
                        return AdFrame(ui.currentPackage()==pkg,false)
                    }
                    override suspend fun close():Boolean {
                        if(!sent)return false
                        val n=closeNode?:return false
                        val sdkNow=sdk?:return false
                        fun exactClose()=ownedSdk()&&DetailEvents.generation()==closeGeneration&&
                            closeDriver.observeOwnedDailyClose(sdkNow.window,sdkNow.activity)==n
                        return closeOnce.send(::exactClose){entered->
                            closeDriver.sendProtectedAdAction(n,ui,owner,::exactClose,entered)
                        }
                    }
                }
                try{AdInteraction(observer).awaitReceipt(before)}
                finally{closeDriver.releaseVisualCache()}
                val scopedReturn=returnEvent!=null&&returnWindow!=null&&roundLive()&&svc.activityEvent==returnEvent&&
                    FocusedOwnedWindow.window(svc,pkg)==returnWindow
                return DailyAggregatePass.Return(true,scopedReturn,sent&&completeRenderer)
            }
            private fun sameReturned():Boolean=returnEvent!=null&&roundLive()&&svc.activityEvent==returnEvent&&
                FocusedOwnedWindow.window(svc,pkg)==returnWindow&&!closeDriver.isRecoverableSurface()
            override suspend fun counter(before:Int,graceMs:Long):Int? {
                val baseline=DailyAdBaseline()
                val until=android.os.SystemClock.elapsedRealtime()+graceMs
                var stable:Int?=null
                while(android.os.SystemClock.elapsedRealtime()<=until){
                    if(!sameReturned())return null
                    val sample=nativeCounter(owner,date)
                    if(!sameReturned()||sample==null||sample.window!=returnWindow||sample.value<before)return null
                    val confirmed=baseline.observe(android.os.SystemClock.elapsedRealtime(),sample.value,true)
                    if(sample.value!=stable)stable=null
                    if(confirmed!=null)stable=confirmed
                    if(confirmed!=null&&confirmed>before){
                        val edge=ownEdge
                        if(edge!=null)runCatching{DailyAggregatePass.recordPositiveReturn(svc,edge,confirmed){
                            sameReturned()&&nativeCounter(owner,date)?.value==confirmed
                        }}
                        return confirmed
                    }
                    val left=until-android.os.SystemClock.elapsedRealtime()
                    if(left<=0L)break
                    delay(minOf(500L,left))
                }
                return stable?.takeIf{sameReturned()&&nativeCounter(owner,date)?.value==it}
            }
            override fun settled(value:Int):Boolean {
                val edge=ownEdge?:return false
                fun same()=sameReturned()&&nativeCounter(owner,date)?.value==value
                if(!DailyAggregatePass.settle(svc,edge,value,live=::same))return false
                ownEdge=null
                val current=same()
                if(current&&only==null){
                    if(value<DAILY_AD_LIMIT)DailyAggregatePass.rememberCounter(date,value)
                    DailyAggregatePass.rememberGain(date,owner.run,edge.before,value)
                }
                return current
            }
            override fun safelyReturned():Boolean {
                val edge=ownEdge?:return false
                if(!DailyAggregatePass.settle(svc,edge,null,safeReturn=true,live=::sameReturned))return false
                ownEdge=null
                return true
            }
            override suspend fun cap():Boolean {
                if(only!=null){
                    if(returnEvent!=null&&roundLive()&&nativeCounter(owner,date)?.value==DAILY_AD_LIMIT)
                        returnWindow?.let{freshStandalonePosition=FreshStandalonePosition(date,it,DAILY_AD_LIMIT)}
                    return confirmStandaloneCap(only,allowRefresh=DailyAggregatePass.pending(svc,date)==null)
                }
                val scene=svc.activityEvent?:return false
                val window=FocusedOwnedWindow.window(svc,pkg)?:return false
                fun exact()=roundLive()&&svc.activityEvent==scene&&FocusedOwnedWindow.window(svc,pkg)==window&&
                    nativeCounter(owner,date)?.value==DAILY_AD_LIMIT
                if(stableCounter(date,owner,scene)!=DAILY_AD_LIMIT||!exact()||
                    !OfficialAdStore.publishStandaloneCap(svc,date,runId,::exact,aggregateRoutine=true))return false
                runCatching { DailyAggregatePass.pending(svc,date)?.takeIf{it.before<DAILY_AD_LIMIT}?.let{
                    DailyAggregatePass.settle(svc,it,DAILY_AD_LIMIT,live=::exact)
                } }
                if(exact())DailyAggregatePass.rememberCounter(date,DAILY_AD_LIMIT)
                return true
            }
        }
        val result=DailyAggregatePass.run(port,maxAttempts)
        return DailyAdResult(runId,date,result.watch,0,0,0,0,result.done,
            AutoAccessibilityService.stopRequested,result.reason.takeUnless{result.done}.orEmpty(),
            "official_count="+(result.count?.takeUnless{it==DAILY_AD_LIMIT&&!result.done}?.toString()?:"unknown"))
    }

    suspend fun run(runId: String, reason: String, maxAttempts: Int = DAILY_AD_LIMIT, manualNew: Boolean = false,
                    admittedDay:String?=null,onNativeLoadingTimeout:((AdAttempt,NativeLoadingObservation)->Unit)?=null): DailyAdResult {
        val now=TokyoDate.of()
        val date=admittedDay?:AutoAccessibilityService.activeRoutineDay()?:now
        if(now!=date)return DailyAdResult(runId,date,0,0,0,0,0,false,false,"date_changed","手机日期已变化")
        admittedSourceDay=date
        if(RewardClaimPolicy.nativeRetained(svc,date))return blockedResult(runId,date,RewardClaimPolicy.RETAINED_NATIVE)
        val only=standalone
        val strict=only?.let{standaloneJournal(date,it)}
        fun reviews()=OfficialAdStore.reviewedKeys(svc,date,readOnly=only!=null)
        fun rowsForAdmission()=if(strict==null)OfficialAdStore.attempts(svc,date) else
            checkNotNull(strict.snapshot()){"standalone_unsupported_current_day_history"}.rows
        fun ordinaryState(state:AdState){if(only==null)DailyAdStore.setState(svc,state,date)}
        fun ordinaryHalt(reason:String){if(only==null)DailyAdStore.halt(svc,date,reason)}
        fun officialCounter(value:Int,source:String){if(only==null)OfficialAdStore.observe(svc,date,value,runId,source)}
        if(only==null&&(NativeResumeHandler.read(svc,NativeResumeHandler.Scope(NativeResumeHandler.Entry.OBSERVE_ONLY){
                existingDailyInput()&&NativeDailyLaunchRecovery.awakeUnlocked(svc)
            })!=null||!CurrentResumeUiConflict.permitIndependent(svc,date)))return DailyAdResult(runId,date,0,0,0,0,0,false,
            AutoAccessibilityService.stopRequested,NativeResumeEpisode.HOLD,"原生续领奖励仍待核对，未进入每日广告")
        if(!copyVeto.clear())return blockedResult(runId,date,DailyNativePosition.COPY_HOLD)
        // Codex B18b gate (1): every daily-ad entry (routine or manual): a leftover ad window of an unproven limited video
        // join is never taken over as a daily ad.
        if (LimitedVideoHold.active(svc, date) && AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)) {
            Logger.w("ADTASK", "run=$runId limited_video_hold_ad_window_in_front; nothing started")
            return DailyAdResult(runId, date, 0, 0, 0, 0, 0, false, false, "limited_video_ad_window_in_front", "限定任务留下的广告界面仍在前台；未开始每日广告")
        }
        var detail = ""
        var blockedReason = ""
        var limit = false
        var active: AdAttempt? = null
        var runStartsForResult=0
        val pm = svc.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ana:dailyads")
        try {
            /* No multi-hour wake hold: native readiness and active UI ownership remain bounded. */
            if(only==null){
                DailyAdStore.reconcileInterrupted(svc, date)
                OfficialAdStore.reconcile(svc,date)
            }
            val old=rowsForAdmission()
            val runLimit = maxAttempts.coerceIn(1, DAILY_AD_LIMIT)
            if(only==null)overlay.show()
            val readiness=if(only==null)DeviceReady.ensure(svc,runId) else null
            val challengeStillOwns=only==null&&ChallengeStore.pendingRows(svc,date).any{!NativeResumeEpisode.historicalTail(svc,date,it)}
            val independentIsolation=if(readiness?.ready==true&&existingDailyInput()&&!blocked()&&!AutoAccessibilityService.stopRequested&&
                Prefs.loadBlocking(svc).adEnabled&&AccountSafety.authorize(svc,"daily_ads_isolation")&&challengeStillOwns){
                PendingInitialJoinStore.onlyIsolatedPending(svc,date)||ChallengeTaskController(svc).isolateForIndependentDaily(runId,date)
            }else false
            if(RewardClaimPolicy.nativeRetained(svc,date)){blockedReason=RewardClaimPolicy.RETAINED_NATIVE}
            else if (readiness!=null&&!readiness.ready) { blockedReason=readiness.reason }
            else if (only!=null&&!standaloneLive(only)) { blockedReason="standalone_ads_scope_lost" }
            else if (!AccountSafety.authorize(svc,"daily_ads")){blockedReason="account_safety_human_required"}
            else if (PendingInitialJoinPolicy.blocksDailyNavigation(challengeStillOwns,
                independentIsolation)) { blockedReason = "unfinished_challenge_blocks_daily_navigation" }
            else if (!Prefs.loadBlocking(svc).adEnabled) { detail = "disabled" }
            else if (blocked()) { blockedReason = "accessibility_or_keyguard" }
            else {
                if(only==null)overlay.show()
                if(only==null)reviewBlankStall(runId,date)
                val reviewed=reviews()
                val unresolved=old.filterNot{OfficialLoadFailurePolicy.resolved(it,reviewed)}
                // Use the same verified fresh official daily counter. The tab round-trip never opens a challenge/card.
                val standaloneCounter=if(only!=null)refreshOfficialEntry(runId,date){standaloneLive(only)}
                    ?:return blockedResult(runId,date,"standalone_fresh_official_counter_unavailable") else null
                var advancedCounter=if(unresolved.isNotEmpty() && unresolved.all{OfficialAdQuota.hasBoundUnattributedPosition(it)})
                    (if(only!=null)standaloneCounter else inspectAdvancedCounter(runId,date))?.takeIf{observed->
                        OfficialAdQuota.isPastUnresolvedPositions(old,reviewed,date,observed) &&
                            observed >= (OfficialAdStore.counter(svc,date) ?: 0)
                    }
                    else null
                if(advancedCounter!=null)
                    Logger.i("ADBASELINE","run=$runId advanced_official_position=$advancedCounter original_attempts_preserved=true")
                if(only==null && advancedCounter==null && unresolved.isNotEmpty()){
                    val original=old.lastOrNull()?.takeIf{it in unresolved}
                    if(original!=null&&OfficialAdStore.hasRecordedReceipt(svc,date,original)){
                        if(!navigate(runId,reviewOnly=true))return blockedResult(runId,date,"recorded_daily_receipt_page_unavailable")
                        val fresh=refreshOfficialEntry(runId,date)
                        if(fresh==null)return blockedResult(runId,date,"recorded_daily_receipt_counter_unconfirmed_no_replay")
                        val savedCounter=OfficialAdStore.counter(svc,date)
                        if(savedCounter!=null&&fresh<savedCounter)return blockedResult(runId,date,"official_counter_regressed")
                        val reconciled=OfficialAdStore.reconcileRecordedReceipt(svc,date,original,fresh)
                        // 11/25 08:58: the reviewed #8 was counted late together with #9's own receipt (7 -> 9).
                        val late=!reconciled&&OfficialAdStore.reconcileLateCount(svc,date,original,fresh)
                        // An observed counter is not a receipt for this UNKNOWN. Keep both facts separately.
                        OfficialAdStore.observe(svc,date,fresh,runId,if(reconciled)"original_durable_receipt_fresh_exact_counter_no_new_start"
                            else if(late)"own_durable_receipt_fresh_plus_two_prior_reviewed_uncounted_late_count" else "recorded_receipt_review_counter_only_no_reward_inferred")
                        if(late)Logger.i("ADLATECOUNT","run=$runId originalRun="+original.runId+" index="+original.index+" before="+original.officialBefore+" fresh=$fresh prior_uncounted_counted_late no_new_start=true")
                        else if(!reconciled){
                            // 11/25 (user): restart ANA, read twice; still unchanged, it is recorded as not counted and the ads go on.
                            if(fresh!=original.officialBefore||!reviewUncountedReceipt(runId,date,original))
                                return blockedResult(runId,date,"recorded_daily_receipt_counter_unconfirmed_no_replay")
                        }else Logger.i("ADRECOVER","run=$runId originalRun="+original.runId+" index="+original.index+" recorded_receipt_committed no_new_start=true")
                    }else if(original!=null&&(OfficialAdRecoveryPolicy.mayBind(old,date,TokyoDate.of(),OfficialAdStore.counter(svc,date),true)||
                        ReviewedAdRecoveryPolicy.mayBind(old,date,TokyoDate.of(),OfficialAdStore.counter(svc,date),true,OfficialAdStore.reviewedKeys(svc,date)))){
                        val recoveryFailure=recoverExisting(runId,date,original)
                        if(recoveryFailure!=null)return blockedResult(runId,date,recoveryFailure)
                    }
                }
                if(only==null&&old.lastOrNull()?.state==AdState.FAILED)reviewKnownLoadFailure(runId,date)
                if(only==null&&advancedCounter==null&&!navigate(runId))
                    blockedReason=when{
                        !copyVeto.clear()->DailyNativePosition.COPY_HOLD
                        RewardClaimPolicy.nativeRetained(svc,date)->RewardClaimPolicy.RETAINED_NATIVE
                        else->"ads_page_unreachable"
                    }
                else {
                    // A retained Ads pane (especially around midnight) is display-only until a genuine
                    // different native business pane and new entry were observed by this day and owner.
                    val initialCounter=advancedCounter?:standaloneCounter?:refreshOfficialEntry(runId,date)
                    if(initialCounter==null)return blockedResult(runId,date,
                        if(!copyVeto.clear())DailyNativePosition.COPY_HOLD else "fresh_official_counter_unavailable")
                    val previous=OfficialAdStore.counter(svc,date)
                    if(previous!=null && initialCounter<previous)return blockedResult(runId,date,"official_counter_regressed")
                    officialCounter(initialCounter,if(advancedCounter==null)
                        "fresh_native_reopened_entry_stable_4samples_3seconds"
                        else "fresh_native_counter_past_original_position_no_receipt_attributed")
                    if(initialCounter<25 && advancedCounter==null && !OfficialAdStore.allResolved(svc,date,readOnly=only!=null))
                        return blockedResult(runId,date,"new_official_attempt_requires_review")
                    if(OfficialAdQuota.isComplete(initialCounter)){
                        limit=true;detail="official_limit"
                    }
                    var expectedCounter:Int = initialCounter
                    var runStarts = 0
                    val reviewsAtStart=reviews().size
                    while (!limit && !AutoAccessibilityService.stopRequested) {
                        if(only!=null&&!standaloneMayStartView(only)){blockedReason="standalone_ads_scope_or_priority_hold";break}
                        if(!copyVeto.clear()){blockedReason=DailyNativePosition.COPY_HOLD;break}
                        if(RewardClaimPolicy.nativeRetained(svc,date)){blockedReason=RewardClaimPolicy.RETAINED_NATIVE;break}
                        if (TokyoDate.of() != date) { detail = "jst_date_changed_reschedule_next_run"; break }
                        val l = labels()
                        if (AdSignals.limit(l)) {
                            val cap=stableCounter(date)
                            if(OfficialAdQuota.isComplete(cap)){
                                officialCounter(cap!!,"stable_native_daily_quota_cap")
                                limit=true;detail="official_limit"
                            }else blockedReason="official_limit_counter_unverified"
                            break
                        }
                        if (AdSignals.error(l)) { blockedReason = "official_error_dialog"; ordinaryHalt(blockedReason); break }
                        if (blocked()) { blockedReason = "accessibility_or_keyguard"; break }
                        val rows=rowsForAdmission()
                        val cap=if(only==null)OfficialAdStore.startCap(svc,date) else OfficialLoadFailurePolicy.startCap(reviews().size)
                        if (rows.size >= cap) { blockedReason="official_attempt_safety_limit"; break }
                        if (runStarts >= OfficialLoadFailurePolicy.runCap(runLimit,reviewsAtStart,reviews().size)) { detail = "controlled_run_finished"; break }
                        val before = stableCounter(date)
                        if (before != null && before != expectedCounter && OfficialLoadFailurePolicy.lateCountBeforeNext(rows,reviews(),expectedCounter,before)) {
                            officialCounter(before,"reviewed_uncounted_receipt_counted_late_before_next_start")
                            Logger.i("ADLATECOUNT", "run=$runId baseline=$expectedCounter->$before prior uncounted receipt counted late; original unconfirmed kept")
                            expectedCounter = before
                        }
                        if(before!=null && before>expectedCounter){
                            val window=advancedCounterWindow(date)
                            val fresh=window?.let{refreshOfficialEntry(runId,date){advancedCounterWindow(date)==it}}
                            if(fresh!=null && OfficialAdQuota.mayRebaseIdlePosition(expectedCounter,before,fresh)){
                                officialCounter(fresh,"fresh_native_shared_counter_advance_between_viewings")
                                Logger.i("ADBASELINE","run=$runId shared_counter_advance=$expectedCounter->$fresh receipt_attributed=false")
                                expectedCounter=fresh
                                if(OfficialAdQuota.isComplete(fresh)){limit=true;detail="official_limit"}
                                continue
                            }
                        }
                        if(!copyVeto.clear()){blockedReason=DailyNativePosition.COPY_HOLD;break}
                        if (before != expectedCounter) { blockedReason = "official_baseline_changed_before_start"; break }
                        val owner=CheckinRuntime.ownership.owner()
                        val watch=if(before!=null&&owner!=null)dailyWatchControl(date,before,owner) else null
                        if (!entry() || before == null || watch == null || owner==null || AdSignals.receipt(l)) {
                            blockedReason = "entry_or_official_counter_unavailable"; break
                        }
                        ordinaryState(AdState.AD_ENTRY_READY)
                        // Official quota was explicitly approved by the user; old unknown rows are never resolved or replayed.
                        val advancedWindow=if(advancedCounter!=null)advancedCounterWindow(date) else null
                        if(advancedCounter!=null && (advancedWindow==null || watch.window!=advancedWindow)){
                            blockedReason="advanced_daily_counter_window_changed";break
                        }
                        if(only!=null&&(!standaloneMayStartView(only)||
                                standaloneNative(only)?.let{it.shape=="NATIVE_DAILY"&&it.window==watch.window}!=true)){
                            blockedReason="standalone_ads_scope_lost";break
                        }
                        val attempt=if(strict==null)OfficialAdStore.reserve(svc,date,runId,before,before.takeIf{advancedWindow!=null})
                            else strict.reserve(before){only!=null&&standaloneMayStartView(only)&&dailyWatchControl(date,before,owner)==watch}
                        if(attempt==null){blockedReason="official_reservation_blocked";break}
                        active = attempt
                        RunForegroundService.start(svc,"每日广告 · 正在观看第"+(before+1)+"次")
                        runStarts++
                        runStartsForResult++
                        closeDriver.beginFlow()
                        evidence(runId, attempt.index.toString() + "_start", "AD_OPENING")
                        if (TokyoDate.of() != date || blocked() || AutoAccessibilityService.stopRequested) {
                            detail = "stopped_before_click"; break
                        }
                        var departure:ForegroundActivityEvent?=null
                        var ownSdk:StalledAdRestart.WatchSdk?=null
                        var standaloneWatch:CurrentOfficialResume.WatchEdge?=null
                        var foreignAtWatch=-1L
                        var enteredAt=-1L
                        fun noForeignWindow()=foreignAtWatch>=0&&svc.anaForeignWindowSequence.get()==foreignAtWatch
                        val controller=owner.run
                        fun owned()=AutoAccessibilityService.currentRunId==controller&&AutoAccessibilityService.instance===svc&&
                            CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())&&
                            !blocked()&&!AutoAccessibilityService.stopRequested&&TokyoDate.of()==date&&
                            AccountSafetyStore.changeSerial==watch.risk&&AccountSafetyStore.pending(svc)==null
                        fun strictOwnedReturn()=owned()&&noForeignWindow()&&standaloneWatch?.ownsNativeReturn(svc.activityEvent,departure,
                            FocusedOwnedWindow.window(svc,pkg)?:-1)==true
                        val port=interactionPort(runId,date,attempt,strict,::strictOwnedReturn,{departure!=null&&owned()&&noForeignWindow()}){sdk->
                            val e=svc.activityEvent
                            if(enteredAt>=0L&&e!=null&&owned()&&sdk.safety==watch.risk&&e.stamp()==Triple(sdk.activity,pkg,sdk.window)&&
                                watch.activityEvent?.let{e.sequence>it.sequence}==true&&e.atUptime>=enteredAt&&sdk.current(svc)&&svc.activityEvent==e){
                                if(departure==null&&(only==null||noForeignWindow()&&standaloneWatch?.ownsProvider(e,sdk)==true)){
                                    departure=e
                                    ownSdk=sdk
                                }
                            }
                        }
                        ordinaryState(AdState.AD_OPENING)
                        val edge=AdDispatchProtocol.SemanticEdge()
                        val sent=AdDispatchProtocol.dispatch({phase->
                            if(strict==null)OfficialAdStore.fence(svc,date,attempt,phase)
                            else check(strict.fence(attempt,phase)){"standalone_owned_fence_rejected"}
                        },
                            {
                                val exact=dailyWatchControl(date,before,owner)
                                if(exact!=watch||advancedWindow?.let{advancedCounterWindow(date)!=it}==true)false
                                else ui.clickExactSemanticOwned(watch.node,owner){
                                    val same=!AutoAccessibilityService.stopRequested&&!blocked()&&TokyoDate.of()==date&&
                                        DetailEvents.generation()==watch.generation&&watch.risk==AccountSafetyStore.changeSerial&&
                                        copyVeto.clear()&&dailyWatchControl(date,before,owner)==watch&&
                                        only?.let{standaloneArmedPage(it,attempt)?.window==watch.window}!=false
                                    if(only==null)edge.enter(same).also{if(it)enteredAt=android.os.SystemClock.uptimeMillis()}
                                    else {
                                        val floor=svc.activityEvent
                                        val foreign=svc.anaForeignWindowSequence.get()
                                        val at=android.os.SystemClock.uptimeMillis()
                                        val proof=CurrentOfficialResume.WatchEdge.fromFocusedNative(watch.window,
                                            FocusedOwnedWindow.window(svc,pkg),VisibleDailyCounter.HOME,floor,
                                            same&&floor==watch.activityEvent,at)
                                        val permitted=proof!=null&&svc.anaForeignWindowSequence.get()==foreign&&
                                            svc.activityEvent==floor&&standaloneMayStartView(only)
                                        edge.enter(permitted).also{sentEdge->
                                            if(sentEdge){standaloneWatch=proof;foreignAtWatch=foreign;enteredAt=at}
                                        }
                                    }
                                }
                            })
                        val knownNoInput=!sent&&!edge.entered&&(if(strict==null)OfficialAdStore.recordNotDispatched(svc,date,attempt,edge)
                            else strict.notDispatched(attempt,edge.entered))
                        if(only!=null&&sent)standaloneSdkFence={
                            owned()&&noForeignWindow()&&standaloneJournalClear(date,attempt,StandaloneAdsOnly.OwnEdge.CLOSE)&&
                                departure?.let{svc.activityEvent==it}==true&&ownSdk?.let{first->
                                StalledAdRestart.watchSdk(svc)?.let{current->
                                    current.window==first.window&&current.activity==first.activity&&current.safety==first.safety
                                }==true
                            }==true
                        }
                        var receipt=try{if(sent)AdInteraction(port).awaitReceipt(before)
                            else AdReceipt(AdState.UNCONFIRMED,reason=if(knownNoInput)OfficialLoadFailurePolicy.FRESH_GUARD_NO_INPUT else "watch_dispatch_unconfirmed")}
                        finally{standaloneSdkFence=null;observedClose=null;closeDriver.releaseVisualCache()}
                        // A genuine official new position can be used without claiming the original viewing earned it.
                        val homeReturn=svc.activityEvent
                        val ownedNativeReturn=only==null||noForeignWindow()&&standaloneWatch?.ownsNativeReturn(homeReturn,departure,
                            FocusedOwnedWindow.window(svc,pkg)?:-1)==true
                        if(sent&&ownedNativeReturn&&DailyNativePosition.actualNativeReturn(watch.activityEvent,enteredAt,departure,homeReturn)&&
                            owned()&&receipt.completed&&!receipt.reward&&receipt.reason=="reward_receipt_missing"&&receipt.after==before+1){
                            val returned=stableCounter(date,owner,homeReturn)
                            val now=if(returned==before+1&&owned()&&svc.activityEvent==homeReturn)nativeCounter(owner,date) else null
                            val past=now?.takeIf{svc.activityEvent==homeReturn&&
                                DailyNativePosition.observedNext(before,receipt.after,returned,sent,departure!=null,owned())}
                            fun stillPast()=(only==null||noForeignWindow())&&svc.activityEvent==homeReturn&&copyVeto.clear()&&owned()&&
                                nativeCounter(owner,date)==past&&svc.activityEvent==homeReturn
                            if(past!=null&&(if(strict==null)OfficialAdStore.recordUnattributedAdvance(svc,date,attempt,controller,past.value,::stillPast)
                                else strict.recordUnattributedAdvance(attempt,past.value,::stillPast))){
                                active=null // The exact tail was terminally persisted; do not let generic finally downgrade it.
                                val rowsNow=rowsForAdmission()
                                val reviewsNow=reviews()
                                if(!owned()||svc.activityEvent!=homeReturn||nativeCounter(owner,date)?.value!=past.value||
                                    !OfficialAdQuota.isPastUnresolvedPositions(rowsNow,reviewsNow,date,past.value)){
                                    blockedReason="fresh_official_position_changed_after_unknown_preserved";break
                                }
                                officialCounter(past.value,DailyNativePosition.SOURCE)
                                if(only!=null&&stillPast()){
                                    freshStandalonePosition=freshStandalonePosition?.takeIf{it.day==date&&it.value==before}
                                        ?.let{FreshStandalonePosition(date,past.window,past.value)}
                                    if(past.value<DAILY_AD_LIMIT)OfficialAdStore.observe(svc,date,past.value,runId,DailyNativePosition.SOURCE)
                                }
                                Logger.i("ADBASELINE","run=$runId same_day_position=$before->"+past.value+" original_unconfirmed no_credit=true")
                                expectedCounter=past.value;advancedCounter=past.value
                                if(OfficialAdQuota.isComplete(past.value)){limit=true;detail="official_limit_with_unconfirmed_attempt"}
                                else detail=""
                                continue
                            }
                        }
                        if(only==null&&receipt.reward&&!receipt.completed&&receipt.reason=="completion_not_confirmed"&&
                            !blocked()&&!AutoAccessibilityService.stopRequested&&TokyoDate.of()==date&&entry()&&!closeDriver.isRecoverableSurface()){
                            val fresh=refreshOfficialEntry(runId,date)
                            if(fresh!=null&&OfficialAdStore.reconcileRecordedReceipt(svc,date,attempt,fresh))
                                receipt=AdReceipt(AdState.REWARD_CONFIRMED,completed=true,reward=true,after=fresh)
                        }
                        // 11/25 08:58: own receipt and the counter +2 right after a reviewed uncounted receipt: its late count.
                        if(only==null&&receipt.reward&&receipt.reason=="counter_jump_ambiguous"&&receipt.after==before+2&&
                            !blocked()&&!AutoAccessibilityService.stopRequested&&TokyoDate.of()==date&&entry()&&!closeDriver.isRecoverableSurface()){
                            val fresh=refreshOfficialEntry(runId,date)
                            if(fresh!=null&&OfficialAdStore.reconcileLateCount(svc,date,attempt,fresh)){
                                Logger.i("ADLATECOUNT","run=$runId #"+attempt.index+" before=$before after=$fresh prior_uncounted_counted_late own_receipt_committed")
                                receipt=AdReceipt(AdState.REWARD_CONFIRMED,completed=true,reward=true,after=fresh)
                            }
                        }
                        if(!copyVeto.clear()&&!receipt.reward)
                            receipt=AdReceipt(AdState.UNCONFIRMED,reason=DailyNativePosition.COPY_HOLD)
                        if(!knownNoInput){
                            val note="ad_"+runId+"_"+attempt.index+"_result.txt"
                            if(strict==null)OfficialAdStore.finish(svc,date,runId,attempt.index,receipt.state,
                                receipt.completed,receipt.reward,receipt.reason,before,receipt.after,note)
                            else strict.finish(attempt,receipt.state,before,receipt.after,receipt.reason,note)
                        }
                        if(receipt.reason==AdSignals.NATIVE_LOADING_TIMEOUT)
                            receipt.nativeLoadingObservation?.let{onNativeLoadingTimeout?.invoke(attempt,it)}
                        evidence(runId, attempt.index.toString()+"_result",receipt.toString())
                        active = null
                        ordinaryState(receipt.state)
                        if (receipt.state != AdState.REWARD_CONFIRMED || !receipt.completed) {
                            detail = receipt.reason
                            if(receipt.reason==DailyNativePosition.COPY_HOLD){blockedReason=receipt.reason;break}
                            if(only==null)FaultStore.capture(svc,runId,"daily_ads",receipt.reason,attempt.index.toString())
                            if(only==null&&receipt.state==AdState.FAILED&&receipt.reason=="official_error_dialog"&&reviewKnownLoadFailure(runId,date)){
                                expectedCounter=OfficialAdStore.counter(svc,date)?:expectedCounter
                                continue
                            }
                            if(receipt.reason=="counter_jump_ambiguous" && !AutoAccessibilityService.stopRequested){
                                val window=advancedCounterWindow(date)
                                val fresh=window?.let{refreshOfficialEntry(runId,date){advancedCounterWindow(date)==it}}
                                val currentRows=rowsForAdmission()
                                if(fresh!=null && OfficialAdQuota.isPastUnresolvedPositions(currentRows,reviewed,date,fresh)){
                                    officialCounter(fresh,"fresh_native_shared_counter_advance_original_receipt_unattributed")
                                    Logger.i("ADBASELINE","run=$runId shared_counter_advance_after_viewing=$before->$fresh original_attempt_preserved=true")
                                    expectedCounter=fresh;advancedCounter=fresh
                                    if(OfficialAdQuota.isComplete(fresh)){limit=true;detail="official_limit"} else detail=""
                                    continue
                                }
                            }
                            ordinaryHalt(detail)
                            val afterUnknown=stableCounter(date)
                            if(afterUnknown!=null){
                                officialCounter(afterUnknown,"stable_official_counter_after_unconfirmed_receipt_no_local_credit")
                                if(afterUnknown==DAILY_AD_LIMIT&&(only==null||
                                    standaloneNative(only)?.shape==StandaloneAdsOnly.NATIVE_DAILY_FULL&&
                                    nativeCounter(only.lease,date)?.value==DAILY_AD_LIMIT)){
                                    limit=true;detail="official_limit_with_unconfirmed_attempt"
                                }
                            }
                            // Unknown provider/receipt text is never a verified Settings 25/25 cap.
                            if (only==null&&(receipt.state==AdState.LIMIT_REACHED||receipt.after>=DAILY_AD_LIMIT)) limit=true
                            break
                        }
                        officialCounter(receipt.after,if(receipt.after==before+1)"new_reserved_ad_fresh_receipt_and_exact_plus_one"
                            else "new_reserved_ad_own_receipt_plus_prior_reviewed_late_count")
                        if(only!=null&&strictOwnedReturn()&&nativeCounter(owner,date)?.value==receipt.after&&receipt.after==before+1){
                            freshStandalonePosition=freshStandalonePosition?.takeIf{it.day==date&&it.value==before}
                                ?.let{FreshStandalonePosition(date,watch.window,receipt.after)}
                            if(receipt.after<DAILY_AD_LIMIT)
                                OfficialAdStore.observe(svc,date,receipt.after,runId,"new_reserved_ad_fresh_receipt_and_exact_plus_one")
                        }
                        expectedCounter = receipt.after
                        delay(1200L)
                    }
                }
            }
        } catch (t: kotlinx.coroutines.CancellationException) {
            // finally below still finishes the active attempt as UNCONFIRMED; cancellation then propagates.
            blockedReason = "cancelled:" + AutoAccessibilityService.stopReason.ifBlank { "lifecycle" }
            throw t
        } catch (t: Exception) {
            blockedReason = "execution_error:" + t.javaClass.simpleName + ":" + t.message
            Logger.e("ADTASK", blockedReason, t)
            runCatching { evidence(runId, "exception", blockedReason) }
            if(only==null)FaultStore.capture(svc,runId,"daily_ads",blockedReason)
        } finally {
            active?.let { a ->
                val note="ad_"+runId+"_exception.txt"
                if(strict==null)OfficialAdStore.finish(svc,date,runId,a.index,AdState.UNCONFIRMED,false,false,
                    "run_interrupted:"+detail+blockedReason,-1,-1,note)
                else strict.finish(a,AdState.UNCONFIRMED,-1,-1,"run_interrupted:"+detail+blockedReason,note)
                ordinaryHalt("interrupted_attempt")
            }
            if(only==null)overlay.hide()
            if (wake.isHeld) wake.release()
        }
        if(!copyVeto.clear()){blockedReason=DailyNativePosition.COPY_HOLD;limit=false}
        if(only!=null){
            val proven=limit&&confirmStandaloneCap(only)
            return standaloneResult(runId,date,if(limit&&!proven)"standalone_full_counter_unverified" else blockedReason,
                proven,if(limit&&!proven)"" else detail,inspectOwned=runStartsForResult>0)
        }
        if (limit) DailyAdStore.setState(svc, AdState.LIMIT_REACHED, date)
        else if (blockedReason.isNotEmpty()) DailyAdStore.setState(svc, AdState.BLOCKED, date)
        val c = DailyAdStore.counters(svc, date)
        val r = DailyAdResult(runId, date, c.started, c.completed, c.rewardConfirmed, c.failed,
            c.unconfirmed, limit, AutoAccessibilityService.stopRequested, blockedReason, detail)
        Evidence.write(svc, "ad_result_" + runId + ".json", r.toJson().toString(2))
        return r
    }
}
