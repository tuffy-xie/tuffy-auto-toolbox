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
class DailyAdTaskController(private val svc: AutoAccessibilityService) {
    private val ui = Ui(svc)
    private val pkg = "us.ana_pocket.ANAPocket"
    private val overlay = OverlayKeeper(svc)
    private fun labels() = if (ui.currentPackage() == pkg) ui.foregroundNodes().filter { it.isVisibleToUser }.map { ui.label(it) }.filter { it.isNotBlank() } else emptyList()
    private fun entry(): Boolean {
        val l = labels()
        return l.any { it.contains("今日の視聴済み回数") } && !AdSignals.receipt(l)
    }
    private val closeDriver = AdUiClose(svc)
    private val observedStoreOverlay get() = closeDriver.observedStoreOverlay
    private var observedClose: android.view.accessibility.AccessibilityNodeInfo? = null
    private suspend fun identifyClose() = closeDriver.identifyClose()
    private fun watchNode() = ui.foregroundNodes().firstOrNull {
        it.isVisibleToUser && it.isEnabled && ui.label(it).trim() in Sel.WATCH_AD
    }
    private fun blocked(): Boolean {
        val km = svc.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager
        return !AutoAccessibilityService.isConnected() || km.isKeyguardLocked
    }
    private suspend fun evidence(runId: String, suffix: String, state: String) {
        val name = "ad_" + runId + "_" + suffix
        Evidence.write(svc, name + ".txt", "state=" + state + "\ndateJst=" + TokyoDate.of() + "\n" + ui.dump())
        Evidence.capture(svc,ui,name+".png")
    }
    private suspend fun dismissKnownReceipt(beforeTap:((Int,String)->Unit)?=null): Boolean {
        val n = ui.foregroundNodes().firstOrNull {
            it.isVisibleToUser && it.isEnabled && ui.label(it).trim() in setOf("OK", "閉じる")
        } ?: return false
        val r = android.graphics.Rect()
        n.getBoundsInScreen(r)
        // This ANA WebView reports ACTION_CLICK success without dismissing its dialog.
        if(r.width()<=0||r.height()<=0)return false
        beforeTap?.invoke(n.windowId,ui.label(n).trim())
        return ui.tap(r.centerX(),r.centerY())
    }
    private suspend fun navigate(runId: String, reviewOnly:Boolean=false): Boolean {
        if (blocked() || AutoAccessibilityService.stopRequested) return false
        if (ui.currentPackage() != pkg) { ui.launchApp(pkg); delay(2500L) }
        var staleDismissals = 0
        var checkedReservation = false
        repeat(16) {
            if (blocked() || AutoAccessibilityService.stopRequested) return false
            val gate = StartupFlow(svc).prepare(runId + "_navigation", launch=false,allowLoginSubmission=!reviewOnly)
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
            if (AdSignals.receipt(l)) {
                if (staleDismissals >= 2) return false
                evidence(runId, "stale_receipt_" + staleDismissals, "preexisting_receipt_not_attributed")
                staleDismissals++
                if (!dismissKnownReceipt()) return false
                delay(1000L)
                return@repeat
            }
            if (entry() || AdSignals.limit(l) || AdSignals.error(l)) return true
            val nodes = if (ui.currentPackage() == pkg) ui.foregroundNodes() else emptyList()
            // Use the existing earn navigation, with foreground nodes and bounded waits.
            val tab = nodes.firstOrNull { it.isVisibleToUser && it.isEnabled && ui.label(it) == "広告視聴" }
            val earn = nodes.firstOrNull { it.isVisibleToUser && it.isEnabled && ui.label(it) == "ためる" }
            if (tab != null) ui.click(tab) else if (earn != null) ui.click(earn)
            delay(800L)
        }
        return false
    }
    /** Debug harness calls this only when no task is running; never reserves or changes a viewing record. */
    suspend fun closeObservedOnly(runId: String): Boolean {
        if (AutoAccessibilityService.isRunning || blocked()) return false
        val n = identifyClose() ?: return false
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
    private var completedViewing:ViewingPort?=null
    internal fun mayLeaveQuota(run:String):Boolean=completedViewing?.let{it.runId==run&&it.safeExit()}==true
    internal fun viewingLimitStillVisible():Boolean=completedViewing?.limitVisible()==true

    private inner class ViewingPort(val runId:String,private val day:String):DailyViewing.Port {
        private val currentOwner=CheckinRuntime.ownership.owner()
        private var pageOwned=false
        private var returning=false
        private val continuity=svc.dailyViewingContinuity
        private var pageProof:DailyViewingContinuity.Witness?=null
        private var issued:DailyViewingContinuity.Witness?=null
        private var issuedBoundary:Long?=null
        private var returned:DailyViewingContinuity.Returned?=null
        private val now get()=android.os.SystemClock.elapsedRealtime()
        private fun ownsDay()=currentOwner?.let{it.app=="ANA"&&it.run==AutoAccessibilityService.currentRunId&&
            CheckinRuntime.ownership.valid(it,now)}==true&&TokyoDate.of()==day&&ReserveDay.active==null
        private fun scope()=ownsDay()&&!blocked()&&!AutoAccessibilityService.stopRequested&&
            AccountSafetyStore.pending(svc)==null
        override fun live()=scope()&&Prefs.loadBlocking(svc).adEnabled&&!LimitedVideoHold.active(svc,day)
        override fun state()=DailyViewingStore.read(svc,day)
        override fun save(old:DailyViewing.Day,next:DailyViewing.Day)=persist(old,next,::scope)
        override fun retireDispatch(armed:DailyViewing.Day)=persist(armed,armed.copy(inFlight=false,dispatchAt=0),::ownsDay)
        override fun releaseUnissuedReopen(claimed:DailyViewing.Day,prior:DailyViewing.Day)=persist(claimed,prior,::ownsDay)
        private fun persist(old:DailyViewing.Day,next:DailyViewing.Day,valid:()->Boolean):Boolean{
            val held=currentOwner?:return false
            var done=false
            CheckinRuntime.ownership.action(held,now,false){done=DailyViewingStore.save(svc,day,old,next,valid)}
            return done
        }
        private fun window():Int?{
            if(!scope()||ui.currentPackage()!=pkg||AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))return null
            val id=ui.root()?.windowId?.takeIf{it>=0}?:return null
            val windows=svc.windows
            return id.takeIf{windows.singleOrNull{w->w.id==id&&w.isActive&&w.isFocused}!=null&&
                windows.none{w->w.id!=id&&(w.isActive||w.isFocused)}}
        }
        private fun clean(n:android.view.accessibility.AccessibilityNodeInfo,id:Int):Boolean{
            val rect=android.graphics.Rect().also(n::getBoundsInScreen)
            val windows=svc.windows
            val own=windows.singleOrNull{it.id==id&&it.isActive&&it.isFocused}?:return false
            return n.windowId==id&&n.packageName?.toString()==pkg&&n.isVisibleToUser&&!rect.isEmpty&&
                windows.none{it.id!=id&&it.layer>=own.layer&&android.graphics.Rect.intersects(rect,
                    android.graphics.Rect().also(it::getBoundsInScreen))}
        }
        private val counterTitle="\u4eca\u65e5\u306e\u8996\u8074\u6e08\u307f\u56de\u6570"
        private val adTab="\u5e83\u544a\u8996\u8074"
        private fun selectedAds()=ui.foregroundNodes().filter{it.isVisibleToUser&&ui.label(it).trim()==adTab}
            .any{node->node.isSelected||node.parent?.isSelected==true}
        private fun cleanDaily(id:Int,inlineLimit:android.view.accessibility.AccessibilityNodeInfo?=null):Boolean {
            val activity=AutoAccessibilityService.foregroundActivity
            if(AdSdkWindows.contains(activity)||!entry()&&!selectedAds())return false
            return ui.root()?.windowId==id&&!closeDriver.isRecoverableSurface()&&
                !AdSignals.error(labels())&&!ChallengeSignals.dialog(labels())&&
                !MaxBoostCoordinator.visible(svc)&&
                ui.foregroundNodes().none{it.isVisibleToUser&&!(it==inlineLimit&&it.viewIdResourceName?.substringAfterLast('/')=="message")&&it.viewIdResourceName?.substringAfterLast('/') in
                    setOf("message","button1","title_join","title_count","button_see_ad","design_bottom_sheet")}
        }
        private fun capNode():android.view.accessibility.AccessibilityNodeInfo?{
            ui.refreshCache()
            val id=window()?:return null
            val nodes=ui.foregroundNodes().filter{clean(it,id)}
            val exact=nodes.singleOrNull{DailyViewing.limit(listOf(ui.label(it)))}?:return null
            val activity=AutoAccessibilityService.foregroundActivity
            return exact.takeIf{
                activity==MaxBoostDialogPolicy.ACTIVITY&&selectedAds()||
                    returning&&continuity.sameHardStamp(issuedBoundary)&&(activity.endsWith("AlertDialog")||activity==MaxBoostDialogPolicy.ACTIVITY)&&
                    it.viewIdResourceName in setOf("android:id/message",pkg+":id/alertTitle")
            }
        }
        override fun limitVisible()=capNode()!=null
        fun safeExit():Boolean{
            ui.refreshCache()
            val id=window()?:return false
            val saved=state()
            if(!saved.done||saved.inFlight)return false
            val exact=capNode()
            if(exact==null)return cleanDaily(id)
            val inline=exact.windowId==id&&AutoAccessibilityService.foregroundActivity==MaxBoostDialogPolicy.ACTIVITY&&
                selectedAds()&&ui.foregroundNodes().none{it.isVisibleToUser&&
                    (it.viewIdResourceName=="android:id/button1"||ui.label(it).trim()=="OK")}
            return inline&&cleanDaily(id,exact)
        }
        private fun rejectedAnchors():List<android.view.accessibility.AccessibilityNodeInfo> {
            if(!returning||!continuity.sameHardStamp(issuedBoundary))return emptyList()
            val id=window()?:return emptyList()
            val pair=ui.foregroundNodes().filter{clean(it,id)&&it.className?.toString()=="android.widget.TextView"&&
                it.viewIdResourceName in setOf(pkg+":id/alertTitle","android:id/message")}
            return pair.takeIf{it.size==2&&OfficialLoadFailurePolicy.nativeAlert(
                AutoAccessibilityService.foregroundActivity,it.map{node->
                    "android.widget.TextView id="+node.viewIdResourceName+" enabled="+node.isEnabled+" label="+ui.label(node).trim()
                })}.orEmpty()
        }
        fun dismissNativeNotice(rejected:Boolean){
            val held=currentOwner?:return
            fun targets()=if(rejected)rejectedAnchors() else listOfNotNull(capNode())
            if(!AutoAccessibilityService.foregroundActivity.endsWith("AlertDialog"))return
            ui.refreshCache()
            fun panel(n:android.view.accessibility.AccessibilityNodeInfo)=generateSequence(n){it.parent}.take(8)
                .firstOrNull{it.viewIdResourceName?.substringAfterLast('/') in setOf("parentPanel","alertDialog")}
            val first=targets()
            val anchor=first.firstOrNull()?:return
            val dialog=panel(anchor)?:return
            if(first.any{panel(it)!=dialog})return
            CheckinRuntime.ownership.action(held,now,false){
                ui.clickSemanticSent {
                    if(!scope()||!AutoAccessibilityService.foregroundActivity.endsWith("AlertDialog"))return@clickSemanticSent null
                    ui.refreshCache()
                    val current=targets()
                    if(current.size!=first.size||current.any{it.windowId!=anchor.windowId||panel(it)!=dialog})return@clickSemanticSent null
                    ui.foregroundNodes().singleOrNull{it.viewIdResourceName=="android:id/button1"&&
                        ui.label(it).trim()=="OK"&&it.isEnabled&&it.isClickable&&clean(it,anchor.windowId)&&panel(it)==dialog}
                }
            }
        }
        private fun count(id:Int):Int?{
            if(!cleanDaily(id))return null
            return AdSignals.watched(labels())
        }
        private fun watch(id:Int):android.view.accessibility.AccessibilityNodeInfo?{
            if(!cleanDaily(id))return null
            return ui.foregroundNodes().asSequence().filter{it.isEnabled&&ui.label(it).trim() in Sel.WATCH_AD&&clean(it,id)}
                .mapNotNull{n->generateSequence(n){it.parent}.take(4).firstOrNull{it.isEnabled&&it.isClickable&&clean(it,id)}}
                .distinct().singleOrNull()
        }
        override suspend fun page():DailyViewing.Page?{
            if(!live())return null
            if(limitVisible())return DailyViewing.Page(-1,null,limit=true)
            if(!pageOwned){
                // Keep 274's proven StartupFlow and official navigation unchanged.
                val visible=window()?.takeIf(::cleanDaily)
                if(visible==null&&!navigate(runId))return null
                pageOwned=true
            }
            ui.refreshCache()
            if(limitVisible())return DailyViewing.Page(-1,null,limit=true)
            val id=window()?.takeIf(::cleanDaily)?:return null
            var parser=DailyAdBaseline()
            var witnessStamp=continuity.stamp()
            val until=now+15_000L
            while(live()&&now<until){
                if(limitVisible())return DailyViewing.Page(-1,null,limit=true)
                if(window()!=id)return null
                val stamp=continuity.stamp()
                if(stamp!=witnessStamp){parser=DailyAdBaseline();witnessStamp=stamp}
                val sample=count(id)
                if(sample==null){
                    // Use the already bounded read window while the official controls are loading.
                    // A fresh visible watch control is independent evidence, not a counter sample.
                    parser=DailyAdBaseline()
                    if(watch(id)!=null){
                        val proof=continuity.prove(day,id,stamp,returned)
                        if(proof!=null){
                            pageProof=proof
                            val from=continuity.returnedFrom(day,id,stamp,returned)
                            returned=null
                            return DailyViewing.Page(id,null,watchAvailable=true,source=proof.id,returnedFrom=from)
                        }
                    }
                }else parser.observe(now,sample,true)?.let{
                    val proof=continuity.prove(day,id,stamp,returned)
                    if(proof!=null){
                        pageProof=proof
                        val from=continuity.returnedFrom(day,id,stamp,returned)
                        returned=null
                        return DailyViewing.Page(id,it,watchAvailable=watch(id)!=null,source=proof.id,returnedFrom=from)
                    }
                }
                delay(750)
            }
            return null
        }
        override fun send(expected:DailyViewing.Page):DailyViewing.Send{
            val held=currentOwner?:return DailyViewing.Send.NOT_SENT
            val proof=pageProof?.takeIf{it.id==expected.source}?:return DailyViewing.Send.NOT_SENT
            var entered=false
            var sent=false
            CheckinRuntime.ownership.action(held,now,false){
                sent=ui.clickSemanticSent {
                    ui.refreshCache()
                    val id=window()?.takeIf{it==expected.window}?:return@clickSemanticSent null
                    if(!scope()||!continuity.current(proof)||expected.count?.let{count(id)!=it}==true||limitVisible())return@clickSemanticSent null
                    val target=watch(id)?:return@clickSemanticSent null
                    if(!continuity.prepare(proof)||!continuity.current(proof))return@clickSemanticSent null
                    issuedBoundary=continuity.hardStamp();entered=true;target
                }
            }
            continuity.acknowledge(proof,sent)
            if(sent)issued=proof
            returning=entered
            return if(sent)DailyViewing.Send.SENT else if(entered)DailyViewing.Send.UNKNOWN else DailyViewing.Send.NOT_SENT
        }
        override suspend fun await(before:DailyViewing.Page):DailyViewing.Playback{
            closeDriver.beginFlow()
            var nativeDestination:Int?=null
            val port=object:AdInteractionPort{
                override fun now()=this@ViewingPort.now
                override fun stopped()=!live()
                override suspend fun frame():AdFrame{
                    if(!AccountSafety.authorize(svc,"daily_ad"))return AdFrame(false,false,manualRequired=true)
                    try{closeDriver.restoreAdAfterStore()}catch(_:java.io.IOException){Logger.w("ADTASK","optional_ad_return_evidence_unavailable")}
                    ui.refreshCache()
                    if(limitVisible())return AdFrame(true,false,limit=true)
                    val ls=labels()
                    val ours=ui.currentPackage()==pkg
                    if(ours&&AdSignals.receipt(ls))return AdFrame(true,false,receipt=true,blocked=blocked())
                    val id=window()
                    if(id!=null&&cleanDaily(id)){
                        nativeDestination=id
                        return AdFrame(true,true,count(id),blocked=blocked())
                    }
                    if(ours&&AdSignals.error(ls))return AdFrame(true,false,error=true,dailyLoadRejected=rejectedAnchors().isNotEmpty())
                    observedClose=identifyClose()
                    if(observedClose==null&&closeDriver.revealIfNeeded())observedClose=identifyClose()
                    return AdFrame(ours,false,closeAvailable=observedClose!=null,blocked=blocked(),
                        adSurface=ours&&(closeDriver.isAdSurface()||AdSignals.part(ls)!=null||ls.any{it.contains("Skip Ad")}),
                        part=AdSignals.part(ls),storeOverlay=observedStoreOverlay,nativePangleRender=closeDriver.isNativePangleRender(),
                        unitySkipStoreVideo=ours&&UnityClosePolicy.skipStoreVideo(AutoAccessibilityService.foregroundActivity,ls),
                        advanceControl=closeDriver.observedAdvanceControl)
                }
                override suspend fun close():Boolean{
                    val n=observedClose?:return false
                    if(stopped()||!n.refresh()||!n.isVisibleToUser||!n.isEnabled||entry()||AdSignals.receipt(labels())||limitVisible())return false
                    val r=closeDriver.controlBounds(n)?:return false
                    return if(closeDriver.observedTapOnly&&!r.isEmpty)ui.tap(r.centerX(),r.centerY()) else ui.click(n)
                }
                override suspend fun dismissReceipt(){if(!stopped())dismissKnownReceipt(continuity::expectReceipt)}
                override suspend fun state(state:AdState){}
            }
            var outcome=DailyViewing.Playback.UNPROVEN
            try {
                val receipt=AdInteraction(port).awaitReceipt(before.count?:-1,normalReturnOnly=true)
                outcome=when {
                    receipt.state==AdState.LIMIT_REACHED->DailyViewing.Playback.OFFICIAL_LIMIT
                    receipt.completed&&receipt.reason=="native_normal_return"->DailyViewing.Playback.NORMAL_RETURN
                    receipt.reason=="native_daily_load_rejected"->DailyViewing.Playback.LOAD_REJECTED
                    else->DailyViewing.Playback.UNPROVEN
                }
                return outcome
            }finally{
                returned=continuity.finish(issued,outcome==DailyViewing.Playback.NORMAL_RETURN,nativeDestination)
                if(outcome==DailyViewing.Playback.NORMAL_RETURN){returning=false;issuedBoundary=null}
                issued=null;observedClose=null;closeDriver.releaseVisualCache()
            }
        }
        override suspend fun reopen(expected:DailyViewing.Page):DailyViewing.Reopen{
            val held=currentOwner?:return DailyViewing.Reopen.NOT_SENT
            val proof=pageProof?.takeIf{it.id==expected.source}?:return DailyViewing.Reopen.NOT_SENT
            if(!live()||returning||window()!=expected.window||!continuity.current(proof)||limitVisible())
                return DailyViewing.Reopen.NOT_SENT
            var first=true
            val removed=ManagedAppCleanup.run(svc,pkg,::live,{block->
                var accepted=false
                CheckinRuntime.ownership.action(held,now,false){
                    synchronized(ReliableLedger){
                        if(scope()&&(!first||window()==expected.window&&count(expected.window)==expected.count&&!limitVisible())){
                            if(!first){block();accepted=true} else accepted=continuity.withCurrent(proof){first=false;block()}
                        }
                    }
                }
                accepted
            },foregroundOnly=true).optBoolean("recentTaskRemoved")
            if(first)return DailyViewing.Reopen.NOT_SENT
            if(!removed||!live())return DailyViewing.Reopen.UNKNOWN
            // 274's existing navigator owns the next (single) launch.
            pageOwned=false
            returned=null;pageProof=null;continuity.observeChange()
            return DailyViewing.Reopen.REOPENED
        }
    }

    @Suppress("UNUSED_PARAMETER")
    suspend fun run(runId:String,reason:String,maxAttempts:Int=DAILY_AD_LIMIT,manualNew:Boolean=false):DailyAdResult{
        val date=AutoAccessibilityService.activeRoutineDay()?:TokyoDate.of()
        fun failed(why:String)=DailyViewing.Result(false,why)
        var result=failed("daily_unavailable")
        try {
            overlay.show()
            val saved=DailyViewingStore.read(svc,date)
            if(TokyoDate.of()!=date||AutoAccessibilityService.stopRequested)result=failed("daily_stopped")
            else if(saved.done)result=DailyViewing.Result(true)
            else{
                val readiness=DeviceReady.ensure(svc,runId)
                val isolated=if(readiness.ready&&!blocked()&&!AutoAccessibilityService.stopRequested&&
                    Prefs.loadBlocking(svc).adEnabled&&AccountSafety.authorize(svc,"daily_ads_isolation")&&ChallengeStore.hasPending(svc,date))
                    PendingInitialJoinStore.onlyIsolatedPending(svc,date)||ChallengeTaskController(svc).isolateForIndependentDaily(runId,date)
                else false
                result=when{
                    !readiness.ready->failed(readiness.reason)
                    !AccountSafety.authorize(svc,"daily_ads")->failed("account_safety_human_required")
                    PendingInitialJoinPolicy.blocksDailyNavigation(ChallengeStore.hasPending(svc,date),isolated)->failed("unfinished_challenge_blocks_daily_navigation")
                    !Prefs.loadBlocking(svc).adEnabled->failed("disabled")
                    blocked()->failed("accessibility_or_keyguard")
                    else->{
                        val p=ViewingPort(runId,date)
                        completedViewing=p
                        if(saved==DailyViewing.Day()&&!p.limitVisible()&&DailyViewingStore.couldBeInFlight(svc,date))
                            failed("daily_legacy_dispatch_outcome_unknown")
                        else DailyViewing.run(p,if(maxAttempts==DAILY_AD_LIMIT)null else maxAttempts.coerceIn(0,DAILY_AD_LIMIT))
                    }
                }
            }
            if(result.completed||result.why=="daily_official_load_rejected")try{completedViewing?.dismissNativeNotice(!result.completed)}
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:Exception){Logger.w("ADTASK","daily_official_notice_left_in_place")}
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){
            Logger.w("ADTASK","run=$runId daily_execution_failed "+e.javaClass.simpleName)
            result=failed("daily_execution_failed")
        }finally{overlay.hide()}
        return DailyAdResult(runId,date,result.started,result.returned,0,0,0,result.completed,
            AutoAccessibilityService.stopRequested,result.why,if(result.completed)"official_limit" else result.why)
    }
}
