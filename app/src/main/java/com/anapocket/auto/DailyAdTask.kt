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
    private suspend fun dismissKnownReceipt(): Boolean {
        val n = ui.foregroundNodes().firstOrNull {
            it.isVisibleToUser && it.isEnabled && ui.label(it).trim() in setOf("OK", "閉じる")
        } ?: return false
        val r = android.graphics.Rect()
        n.getBoundsInScreen(r)
        // This ANA WebView reports ACTION_CLICK success without dismissing its dialog.
        return r.width() > 0 && r.height() > 0 && ui.tap(r.centerX(), r.centerY())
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
    private val quota=DailyQuotaProof()
    private var quotaDay=""
    // Only the official daily counter in the same clean, focused ANA entry can end a quota review.
    private fun fullWindow(expected:Int=DAILY_AD_LIMIT):Int? {
        val t=CheckinRuntime.ownership.owner()?:return null
        if(t.app!="ANA"||t.run!=AutoAccessibilityService.currentRunId||
            !CheckinRuntime.ownership.valid(t,android.os.SystemClock.elapsedRealtime())||
            blocked()||AutoAccessibilityService.stopRequested||TokyoDate.of()!=quotaDay||
            ui.currentPackage()!=pkg||AutoAccessibilityService.foregroundActivity!=MaxBoostDialogPolicy.ACTIVITY||
            closeDriver.isRecoverableSurface()||AccountSafetyStore.pending(svc)!=null)return null
        val id=ui.root()?.windowId?.takeIf{it>=0}?:return null
        val windows=svc.windows
        val own=windows.singleOrNull{it.id==id&&it.isActive&&it.isFocused}?:return null
        val nodes=ui.foregroundNodes().filter{it.isVisibleToUser}
        if(nodes.any{it.windowId!=id||it.packageName?.toString()!=pkg||it.viewIdResourceName?.substringAfterLast('/') in
                setOf("message","button1","title_join","title_count","button_see_ad","design_bottom_sheet","image_close")})return null
        val ls=nodes.map{ui.label(it)}
        if(AdSignals.watched(ls)!=expected||AdSignals.error(ls)||AdSignals.receipt(ls)||ChallengeSignals.dialog(ls))return null
        val counter=nodes.firstOrNull{ui.label(it).contains("今日の視聴済み回数")}?:return null
        val r=android.graphics.Rect().also{counter.getBoundsInScreen(it)}
        return id.takeIf{!r.isEmpty&&windows.none{w->w.id!=id&&(w.isActive||w.isFocused||
            w.layer>=own.layer&&android.graphics.Rect.intersects(r,android.graphics.Rect().also{w.getBoundsInScreen(it)}))}&&
            ui.root()?.windowId==id&&Prefs.loadBlocking(svc).adEnabled}
    }
    internal fun mayLeaveQuota(run:String):Boolean {
        val observation=OfficialAdStore.observation(svc,quotaDay)?:return false
        if(observation.optString("date")!=quotaDay||observation.optString("runId")!=run||
            observation.optInt("watched")!=DAILY_AD_LIMIT||LimitedVideoHold.active(svc,quotaDay))return false
        ui.refreshCache()
        return quota.mayLeave(fullWindow(),run,quotaDay,DailyAdStore.allAttempts(svc,quotaDay),OfficialAdStore.reviewedKeys(svc,quotaDay))
    }
    private suspend fun stableCounter(narrow:DailyAdInlineNativePort?=null,requiredWindow:Int?=null,
        refreshWitness:Cmd028ExactSettlement.RefreshWitness?=null):Int? {
        quota.clear()
        val stable = DailyAdBaseline()
        var nativeWindow:Int?=requiredWindow
        val until = android.os.SystemClock.elapsedRealtime() + 15_000L
        while (android.os.SystemClock.elapsedRealtime() < until) {
            if (blocked() || AutoAccessibilityService.stopRequested) return null
            ui.refreshCache()
            val ls = labels()
            if (AdSignals.error(ls) || AdSignals.receipt(ls)) return null
            val frame=if(narrow==null)null else narrow.read()?:return null
            if(frame!=null){
                if(frame.page!=DailyAdInlineNavigation.Page.ADS||frame.count==null||
                    nativeWindow?.let{ it!=frame.window }==true)return null
                nativeWindow=frame.window
            }
            val n=frame?.count?:AdSignals.watched(ls)
            refreshWitness?.sample(n)
            if(n==DAILY_AD_LIMIT){
                if(!quota.sample(fullWindow()))return null
            }else quota.clear()
            stable.observe(android.os.SystemClock.elapsedRealtime(), n, frame!=null||entry())?.let {
                if(narrow!=null&&narrow.read()!=frame)return null
                quota.settled(it)
                refreshWitness?.settled(it)
                return it
            }
            delay(750L)
        }
        return null
    }
    private suspend fun refreshOfficialEntry(runId:String,witness:Cmd028ExactSettlement.RefreshWitness?=null):Int? {
        val old = AdSignals.watched(labels())
        evidence(runId, "counter_before_refresh", "officialBeforeRefresh=$old")
        // Recreate the ad tab's page, not merely read the retained WebView again.
        ui.refreshCache()
        val other = ui.foregroundNodes().firstOrNull { it.isVisibleToUser && it.isEnabled && ui.label(it) == "歩数" } ?: return null
        if (!ui.click(other)) return null
        var left = false
        repeat(10) { if (!left) { delay(500L); ui.refreshCache(); left = ui.currentPackage() == pkg && !entry() } }
        if (!left || blocked() || AutoAccessibilityService.stopRequested) return null
        val tab = ui.foregroundNodes().firstOrNull { it.isVisibleToUser && it.isEnabled && ui.label(it) == "広告視聴" } ?: return null
        if (!ui.click(tab)) return null
        delay(1500L)
        val current = stableCounter(refreshWitness=witness) ?: return null
        evidence(runId, "counter_after_refresh", "officialBeforeRefresh=$old;officialAfterRefresh=$current;old_records_preserved")
        Logger.i("ADBASELINE", "run=$runId refreshed=$old->$current")
        return current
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
    private fun blockedResult(runId: String, date: String, reason: String): DailyAdResult {
        DailyAdStore.setState(svc, AdState.BLOCKED, date)
        val c = DailyAdStore.counters(svc, date)
        val r = DailyAdResult(runId, date, c.started, c.completed, c.rewardConfirmed, c.failed, c.unconfirmed, false, AutoAccessibilityService.stopRequested, reason, "")
        Evidence.write(svc, "ad_result_" + runId + ".json", r.toJson().toString(2))
        return r
    }
    private fun interactionPort(runId:String,date:String,attempt:AdAttempt):AdInteractionPort {
        val index=attempt.index.toString()
        val incident=FaultStore.recoveryId(attempt.runId,"daily_ads",index)
        var savedCloseScene=false
        return object : AdInteractionPort {
            override fun now() = android.os.SystemClock.elapsedRealtime()
            override fun stopped() = AutoAccessibilityService.stopRequested || !AutoAccessibilityService.isConnected() || TokyoDate.of()!=date
            override fun stopReason() = if (!AutoAccessibilityService.isConnected()) "accessibility_disconnected" else if (TokyoDate.of() != date) "phone_jst_date_changed" else "user_stopped"
            override suspend fun frame(): AdFrame {
                if(!AccountSafety.authorize(svc,"daily_ad"))return AdFrame(ui.currentPackage()==pkg,false,manualRequired=true)
                closeDriver.restoreAdAfterStore()
                ui.refreshCache()
                val ls = labels()
                // Persist a real receipt/counter before any optional visual recognition or diagnostics.
                if(ui.currentPackage()==pkg&&AdSignals.receipt(ls))return AdFrame(true,entry(),AdSignals.watched(ls),receipt=true,blocked=blocked())
                if(ui.currentPackage()==pkg&&entry()&&AdSignals.watched(ls)!=null)return AdFrame(true,true,AdSignals.watched(ls),blocked=blocked())
                observedClose = identifyClose()
                if (observedClose == null && closeDriver.revealIfNeeded()) observedClose = identifyClose()
                return AdFrame(ui.currentPackage() == pkg, entry(), AdSignals.watched(ls),
                    AdSignals.receipt(ls), observedClose != null, AdSignals.limit(ls), AdSignals.error(ls), blocked(),
                    ui.currentPackage() == pkg && (closeDriver.isAdSurface() ||
                        ui.foregroundNodes().any { it.isVisibleToUser && (ui.label(it).contains("Skip Ad") || AdSignals.part(listOf(ui.label(it))) != null) }),
                    part = AdSignals.part(ls), storeOverlay = observedStoreOverlay,
                    nativePangleRender = closeDriver.isNativePangleRender(),
                    unitySkipStoreVideo = ui.currentPackage() == pkg && UnityClosePolicy.skipStoreVideo(AutoAccessibilityService.foregroundActivity, ls),
                    advanceControl=closeDriver.observedAdvanceControl)
            }
            override suspend fun extendedObservationSource(source: String) {
                Logger.i("ADTASK", "run=$runId #" + attempt.index + " extended_observation source=" + source + " cap=300s")
            }
            override suspend fun close(): Boolean {
                val n = observedClose ?: return false
                if (!savedCloseScene && System.currentTimeMillis()-attempt.startedAt>=95_000L) {
                    savedCloseScene=true
                    FaultStore.beforeRecovery(svc,runId,"daily_ads",index,incident,"ad_close")
                    ui.refreshCache()
                    if (stopped()||ui.root()?.windowId!=n.windowId) return false
                }
                if (!n.refresh() || !n.isVisibleToUser || !n.isEnabled || entry() || AdSignals.receipt(labels())) return false
                val r = closeDriver.controlBounds(n) ?: return false
                Logger.i("ADCLOSE", "run=" + runId + " #" + attempt.index + " store=" + observedStoreOverlay + " label=" + ui.label(n) + " bounds=" + r)
                return if (closeDriver.observedTapOnly && r.width() > 0 && r.height() > 0) ui.tap(r.centerX(), r.centerY()) else ui.click(n)
            }
            override suspend fun receiptObserved(frame:AdFrame,before:Int) {
                check(frame.anaForeground&&frame.receipt){"receipt_foreground_missing"}
                OfficialAdStore.recordReceipt(svc,date,attempt,before)
            }
            override suspend fun completionObserved(frame:AdFrame,before:Int,reward:Boolean) {
                if(reward&&frame.anaForeground&&frame.watched==before+1)
                    OfficialAdStore.commitReceipt(svc,date,attempt,before,frame.watched!!)
            }
            override suspend fun dismissReceipt() {
                dismissKnownReceipt()
            }
            override suspend fun diagnostic(reason:String){FaultStore.capture(svc,runId,"daily_ads",reason,attempt.index.toString())}
            override suspend fun progress(part: AdPart) {
                Logger.i("ADPART", "run=" + runId + " #" + attempt.index + " part=" + part.current + "/" + part.total)
                evidence(runId, attempt.index.toString() + "_part_" + part.current, "ad_part=" + part.current + "/" + part.total)
            }
            override suspend fun state(state: AdState) {
                OfficialAdStore.transition(svc, date, attempt.runId, attempt.index, state)
                DailyAdStore.setState(svc, state, date)
                Logger.i("ADTASK", "run=$runId #" + attempt.index + " state=" + state)
                if (state != AdState.AD_CLOSE_AVAILABLE || !closeDriver.recentlyRevealed)
                    evidence(runId, attempt.index.toString() + "_" + state.name, state.name)
            }
        }
    }
    private suspend fun recoverExisting(runId:String,date:String,original:AdAttempt,onFull:()->Unit):String? {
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
        if(!departed){
            // No departure proof can authorize recovery. Only read an already visible official full entry.
            if(AdSignals.watched(labels())==DAILY_AD_LIMIT&&stableCounter()==DAILY_AD_LIMIT){
                OfficialAdStore.observe(svc,date,DAILY_AD_LIMIT,runId,"official_limit_without_departure_no_local_credit")
                onFull();return null
            }
            return fail("original_ad_departure_proof_missing")
        }
        if(ui.currentPackage()!=pkg&&!AdTaskReturn.restoreOrRelaunchIfGone(svc,date,runId))return fail("original_ana_task_unavailable")
        ui.refreshCache();closeDriver.beginFlow()
        if(!closeDriver.isRecoverableSurface()&&!AdSignals.receipt(labels())){
            val token=CheckinRuntime.ownership.owner()
            val mayInspect=BoundAdReviewPolicy.mayInspect(AutoAccessibilityService.isConnected(),TokyoDate.of()==date,
                token?.app=="ANA"&&token.run==AutoAccessibilityService.currentRunId&&CheckinRuntime.ownership.valid(token,android.os.SystemClock.elapsedRealtime()),
                AutoAccessibilityService.stopRequested,ui.currentPackage()==pkg,AutoAccessibilityService.foregroundActivity,labels())
            var fresh:Int?=null
            if(mayInspect&&navigate(runId,reviewOnly=true))fresh=refreshOfficialEntry(runId)
            if(fresh!=null&&(OfficialAdStore.counter(svc,date)?:0)>fresh)return fail("official_counter_regressed")
            if(fresh!=null)OfficialAdStore.observe(svc,date,fresh,runId,"original_sdk_missing_fresh_counter_only_unknown_not_resolved")
            if(fresh==DAILY_AD_LIMIT){onFull();return null}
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
        val fresh=refreshOfficialEntry(runId)?:return false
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
        val fresh=refreshOfficialEntry(runId)?:return false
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
    private suspend fun reviewUncountedReceipt(runId:String,date:String,a:AdAttempt,inlineLive:(()->Boolean)?=null,onQuota:()->Unit):Boolean {
        val inlineReview=inlineLive!=null
        fun live()=(inlineLive?.invoke()!=false)&&TokyoDate.of()==date&&!blocked()&&!AutoAccessibilityService.stopRequested&&AccountSafety.authorize(svc,"daily_uncounted_review")
        if(!OfficialLoadFailurePolicy.mayStartUncounted(OfficialAdStore.attempts(svc,date),date,TokyoDate.of(),OfficialAdStore.hasRecordedReceipt(svc,date,a),
                System.currentTimeMillis()-a.finishedAt,OfficialAdStore.reviewedKeys(svc,date),OfficialAdStore.uncountedReviews(svc,date)))return false
        val controller=AutoAccessibilityService.currentRunId?:return false
        if(!live()||!StalledAdRestart.restartForUncountedDaily(svc,date,controller,a){
                ui.refreshCache()
                (!inlineReview || DailyAdInlineNativePort(svc,date,inlineLive?:return@restartForUncountedDaily false).read()?.count==a.officialBefore) &&
                    ui.currentPackage()==pkg && !closeDriver.isAdSurface() && entry() &&
                    AdSignals.watched(labels())==a.officialBefore
            })return false
        fun gained(fresh:Int):Boolean{
            if(inlineReview&&(DailyAdInlineNativePort(svc,date,inlineLive?:return false).read()?.count!=fresh||!live()))return false
            when(DailyAdReceiptReviewCount.fromStableOfficial(fresh,a.officialBefore)){
                DailyAdReceiptReviewCount.QUOTA_ONLY->{
                    OfficialAdStore.observe(svc,date,fresh,runId,"official_limit_during_uncounted_review_original_unchanged")
                    onQuota()
                    return true
                }
                DailyAdReceiptReviewCount.UNRESOLVED->return false
                DailyAdReceiptReviewCount.EXACT_ONE->if((inlineReview&&!live())||
                        !OfficialAdStore.reconcileRecordedReceipt(svc,date,a,fresh))return false
            }
            OfficialAdStore.observe(svc,date,fresh,runId,"uncounted_receipt_counted_after_ana_restart_no_new_start")
            FaultStore.recoveryEvent(runId,FaultStore.recoveryId(a.runId,"daily_ads",a.index.toString()),"official_counter","watched=$fresh")
            Logger.i("ADUNCOUNTED","run=$runId index="+a.index+" counted_after_restart after="+fresh);return true
        }
        val narrow=inlineLive?.let{DailyAdInlineNativePort(svc,date,it)}
        suspend fun reopenAndRead():Int? {
            if(!live())return null
            if(narrow==null){
                if(!navigate(runId,reviewOnly=true))return null
                return refreshOfficialEntry(runId)
            }
            if(!DailyAdInlineNavigation.open(narrow)||!DailyAdInlineNavigation.refresh(narrow))return null
            return stableCounter(narrow)
        }
        val first=reopenAndRead()?:return false
        if(first!=a.officialBefore)return gained(first)
        val firstWindow=if(narrow!=null)(narrow.read()?.takeIf{it.count==first}?.window?:return false) else null
        repeat(150){if(!live())return false;delay(800L)}   // two minutes between the reads
        val second=reopenAndRead()?:return false
        if(narrow!=null&&narrow.read()?.takeIf{it.count==second}?.window!=firstWindow)return false
        if(second!=a.officialBefore)return gained(second)
        val adClosed=!AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)&&
            (narrow==null||narrow.read()?.count==second)
        if(!live()||!OfficialAdStore.reviewUncountedReceipt(svc,date,runId,a,first,second,adClosed)){
            Logger.w("ADUNCOUNTED","run=$runId review_rejected index="+a.index+" first=$first second=$second");return false}
        OfficialAdStore.observe(svc,date,second,runId,"uncounted_receipt_review_two_fresh_unchanged_counters_original_unconfirmed_kept")
        FaultStore.recoveryEvent(runId,FaultStore.recoveryId(a.runId,"daily_ads",a.index.toString()),"official_counter","unchanged=$second")
        evidence(runId,"uncounted_"+a.index+"_reviewed_not_counted",a.toJson().toString()+";first=$first;second=$second;ana_restarted;original_unconfirmed_preserved")
        Logger.i("ADUNCOUNTED","run=$runId index="+a.index+" not_counted unchanged=$second originalUnconfirmedKept=true")
        return true
    }
    private fun passivePort(date:String)=DailyAdInlineNativePort(svc,date){
        TokyoDate.of()==date&&!blocked()&&!AutoAccessibilityService.stopRequested&&AccountSafetyStore.pending(svc)==null
    }
    private class PassiveRefresh(val port:DailyAdInlineNativePort) {
        val witness=Cmd028ExactSettlement.RefreshWitness(port::read)
        fun anchor()=witness.afterEvidence()?.let{DailyAdInlineReview.Continuation(port,it)}
    }

    /** Budget-free read of a late official settlement; trusts only the original successful refresh surface. */
    private suspend fun passiveExactLate(runId:String,date:String,original:AdAttempt,
        anchor:DailyAdInlineReview.Continuation?,secondRead:Boolean):DailyAdInlineReview.Continuation?{
        if(anchor==null||!OfficialAdStore.hasRecordedReceipt(svc,date,original))return null
        val native=anchor.port
        val first=anchor.frame
        if(anchor.fresh()==null)return null
        var n=stableCounter(native,first.window)?:return null
        if(secondRead&&n==original.officialBefore){
            delay(4_000)
            if(anchor.fresh()==null)return null
            n=stableCounter(native,first.window)?:return null
        }
        val fresh=native.read()?.takeIf{DailyAdInlineReview.sameWindow(first,it)&&it.count==n}?:return null
        if(!native.commitPassive(fresh,runId,original))return null
        return DailyAdInlineReview.Continuation(native,fresh)
    }

    suspend fun run(runId: String, reason: String, maxAttempts: Int = DAILY_AD_LIMIT, manualNew: Boolean = false): DailyAdResult {
        val date = AutoAccessibilityService.activeRoutineDay()?:TokyoDate.of()
        if(TokyoDate.of()!=date)return DailyAdResult(runId,date,0,0,0,0,0,false,false,"date_changed","手机日期已变化")
        // Codex B18b gate (1): every daily-ad entry (routine or manual): a leftover ad window of an unproven limited video
        // join is never taken over as a daily ad.
        if (LimitedVideoHold.active(svc, date) && AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)) {
            Logger.w("ADTASK", "run=$runId limited_video_hold_ad_window_in_front; nothing started")
            return DailyAdResult(runId, date, 0, 0, 0, 0, 0, false, false, "limited_video_ad_window_in_front", "限定任务留下的广告界面仍在前台；未开始每日广告")
        }
        quota.clear();quotaDay=date
        fun capped():DailyAdResult {
            val hold=if(mayLeaveQuota(runId))"" else "official_limit_pending_review"
            DailyAdStore.setState(svc,if(hold.isEmpty())AdState.LIMIT_REACHED else AdState.BLOCKED,date)
            val c=DailyAdStore.counters(svc,date)
            val result=DailyAdResult(runId,date,c.started,c.completed,c.rewardConfirmed,c.failed,c.unconfirmed,
                true,AutoAccessibilityService.stopRequested,hold,"official_limit")
            Evidence.write(svc,"ad_result_"+runId+".json",result.toJson().toString(2))
            return result
        }
        var detail = ""
        var blockedReason = ""
        var limit = false
        var active: AdAttempt? = null
        var activeInlineContinuation=false
        val pm = svc.getSystemService(Context.POWER_SERVICE) as PowerManager
        val wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ana:dailyads")
        try {
            /* No multi-hour wake hold: native readiness and active UI ownership remain bounded. */
            DailyAdStore.reconcileInterrupted(svc, date)
            OfficialAdStore.reconcile(svc,date)
            val old = OfficialAdStore.attempts(svc,date)
            val runLimit = maxAttempts.coerceIn(1, DAILY_AD_LIMIT)
            overlay.show()
            val readiness=DeviceReady.ensure(svc,runId)
            val independentIsolation=if(readiness.ready&&!blocked()&&!AutoAccessibilityService.stopRequested&&
                Prefs.loadBlocking(svc).adEnabled&&AccountSafety.authorize(svc,"daily_ads_isolation")&&ChallengeStore.hasPending(svc,date)){
                PendingInitialJoinStore.onlyIsolatedPending(svc,date)||ChallengeTaskController(svc).isolateForIndependentDaily(runId,date)
            }else false
            if (!readiness.ready) { blockedReason=readiness.reason }
            else if (!AccountSafety.authorize(svc,"daily_ads")){blockedReason="account_safety_human_required"}
            else if (PendingInitialJoinPolicy.blocksDailyNavigation(ChallengeStore.hasPending(svc,date),
                independentIsolation)) { blockedReason = "unfinished_challenge_blocks_daily_navigation" }
            else if (!Prefs.loadBlocking(svc).adEnabled) { detail = "disabled" }
            else if (blocked()) { blockedReason = "accessibility_or_keyguard" }
            else {
                overlay.show()
                reviewBlankStall(runId,date)
                var passiveContinuation:DailyAdInlineReview.Continuation?=null
                if(old.any{!it.completed||!it.rewardConfirmed}){
                    val original=old.lastOrNull()?.takeIf{OfficialLoadFailurePolicy.key(it) !in OfficialAdStore.reviewedKeys(svc,date)}
                    if(original!=null&&OfficialAdStore.hasRecordedReceipt(svc,date,original)){
                        if(!navigate(runId,reviewOnly=true))return blockedResult(runId,date,"recorded_daily_receipt_page_unavailable")
                        val refresh=PassiveRefresh(passivePort(date))
                        val fresh=refreshOfficialEntry(runId,refresh.witness)
                        val anchor=refresh.anchor()
                        if(fresh==null)return blockedResult(runId,date,"recorded_daily_receipt_counter_unconfirmed_no_replay")
                        val savedCounter=OfficialAdStore.counter(svc,date)
                        if(savedCounter!=null&&fresh<savedCounter)return blockedResult(runId,date,"official_counter_regressed")
                        // Quota completion never depends on changing a historical viewing row.
                        if(fresh==DAILY_AD_LIMIT){
                            OfficialAdStore.observe(svc,date,fresh,runId,"official_limit_recorded_receipt_unchanged")
                            return capped()
                        }
                        val reconciled=OfficialAdStore.reconcileRecordedReceipt(svc,date,original,fresh)
                        // 11/25 08:58: the reviewed #8 was counted late together with #9's own receipt (7 -> 9).
                        val late=!reconciled&&OfficialAdStore.reconcileLateCount(svc,date,original,fresh)
                        // An observed counter is not a receipt for this UNKNOWN. Keep both facts separately.
                        OfficialAdStore.observe(svc,date,fresh,runId,if(reconciled)"original_durable_receipt_fresh_exact_counter_no_new_start"
                            else if(late)"own_durable_receipt_fresh_plus_two_prior_reviewed_uncounted_late_count" else "recorded_receipt_review_counter_only_no_reward_inferred")
                        if(late)Logger.i("ADLATECOUNT","run=$runId originalRun="+original.runId+" index="+original.index+" before="+original.officialBefore+" fresh=$fresh prior_uncounted_counted_late no_new_start=true")
                        else if(!reconciled){
                            // 11/25 (user): restart ANA, read twice; still unchanged, it is recorded as not counted and the ads go on.
                            var full=false
                            if(fresh!=original.officialBefore||!reviewUncountedReceipt(runId,date,original){full=true}){
                                if(fresh!=original.officialBefore||
                                    OfficialAdStore.uncountedReviews(svc,date)<OfficialLoadFailurePolicy.MAX_UNCOUNTED)
                                    return blockedResult(runId,date,"recorded_daily_receipt_counter_unconfirmed_no_replay")
                                val read=passiveExactLate(runId,date,original,anchor,secondRead=true)
                                    ?:return blockedResult(runId,date,"recorded_daily_receipt_counter_unconfirmed_no_replay")
                                if(read.frame.count==DAILY_AD_LIMIT)return capped()
                                passiveContinuation=read
                            }
                            if(full)return capped()
                        }else Logger.i("ADRECOVER","run=$runId originalRun="+original.runId+" index="+original.index+" recorded_receipt_committed no_new_start=true")
                    }else if(original!=null&&(OfficialAdRecoveryPolicy.mayBind(old,date,TokyoDate.of(),OfficialAdStore.counter(svc,date),true)||
                        ReviewedAdRecoveryPolicy.mayBind(old,date,TokyoDate.of(),OfficialAdStore.counter(svc,date),true,OfficialAdStore.reviewedKeys(svc,date)))){
                        var full=false
                        val recoveryFailure=recoverExisting(runId,date,original){full=true}
                        if(recoveryFailure!=null)return blockedResult(runId,date,recoveryFailure)
                        if(full)return capped()
                    }
                }
                if(old.lastOrNull()?.state==AdState.FAILED)reviewKnownLoadFailure(runId,date)
                if (passiveContinuation==null&&!navigate(runId)) blockedReason = "ads_page_unreachable"
                else {
                    val initialCounter=if(passiveContinuation==null)refreshOfficialEntry(runId) else {
                        val proof=passiveContinuation
                        when(Cmd028ExactSettlement.handoff(proof.frame,proof.fresh())){
                            Cmd028ExactSettlement.Handoff.CONFIRMED->proof.frame.count
                            Cmd028ExactSettlement.Handoff.CHECK_STABLE_QUOTA->{
                                val more=stableCounter(proof.port,proof.frame.window)
                                if(more==DAILY_AD_LIMIT){
                                    val cap=proof.fresh()
                                    if(cap?.count==DAILY_AD_LIMIT&&proof.port.commitPassive(cap,runId,null))
                                        return capped()
                                }
                                null
                            }
                            Cmd028ExactSettlement.Handoff.HOLD->null
                        }
                    }
                    if (initialCounter == null) return blockedResult(runId, date, "fresh_official_counter_unavailable")
                    val previous=OfficialAdStore.counter(svc,date)
                    if(previous!=null && initialCounter<previous)return blockedResult(runId,date,"official_counter_regressed")
                    if(passiveContinuation==null)OfficialAdStore.observe(svc,date,initialCounter,runId,"fresh_native_reopened_entry_stable_4samples_3seconds")
                    if(initialCounter==DAILY_AD_LIMIT)return capped()
                    if(!OfficialAdStore.allResolved(svc,date))return blockedResult(runId,date,"new_official_attempt_requires_review")
                    var expectedCounter = initialCounter
                    var runStarts = 0
                    var inlineReviewUsed=false
                    var continuation:DailyAdInlineReview.Continuation?=passiveContinuation
                    val reviewsAtStart=OfficialAdStore.reviewedKeys(svc,date).size
                    while (!AutoAccessibilityService.stopRequested) {
                        if (TokyoDate.of() != date) { detail = "jst_date_changed_reschedule_next_run"; break }
                        val proof=continuation
                        if(proof!=null&&proof.fresh()==null){blockedReason="inline_review_continuation_pending";break}
                        fun publishStableQuota():Boolean {
                            if(proof==null){
                                OfficialAdStore.observe(svc,date,DAILY_AD_LIMIT,runId,"stable_official_counter")
                                return true
                            }
                            val cap=Cmd028ExactSettlement.quotaFrame(proof.frame,proof.fresh())?:return false
                            return proof.port.commitPassive(cap,runId,null)
                        }
                        val l = labels()
                        if (AdSignals.limit(l)||expectedCounter==DAILY_AD_LIMIT) {
                            if(stableCounter(proof?.port,proof?.frame?.window)!=DAILY_AD_LIMIT)
                                return blockedResult(runId,date,"official_limit_unconfirmed")
                            if(!publishStableQuota())return blockedResult(runId,date,"official_limit_unconfirmed")
                            return capped()
                        }
                        if (AdSignals.error(l)) { blockedReason = "official_error_dialog"; DailyAdStore.halt(svc, date, blockedReason); break }
                        if (blocked()) { blockedReason = "accessibility_or_keyguard"; break }
                        val rows = OfficialAdStore.attempts(svc, date)
                        if (rows.size >= OfficialAdStore.startCap(svc,date)) { blockedReason="official_attempt_safety_limit"; break }
                        if (runStarts >= OfficialLoadFailurePolicy.runCap(runLimit,reviewsAtStart,OfficialAdStore.reviewedKeys(svc,date).size)) { detail = "controlled_run_finished"; break }
                        val before = stableCounter(proof?.port,proof?.frame?.window)
                        if(proof!=null&&(before==null||proof.fresh()?.count!=before)){blockedReason="inline_review_continuation_pending";break}
                        if(before==DAILY_AD_LIMIT){
                            if(!publishStableQuota())return blockedResult(runId,date,"official_limit_unconfirmed")
                            return capped()
                        }
                        if (before != expectedCounter && OfficialLoadFailurePolicy.lateCountBeforeNext(rows, OfficialAdStore.reviewedKeys(svc, date), expectedCounter, before)) {
                            OfficialAdStore.observe(svc, date, before!!, runId, "reviewed_uncounted_receipt_counted_late_before_next_start")
                            Logger.i("ADLATECOUNT", "run=$runId baseline=$expectedCounter->$before prior uncounted receipt counted late; original unconfirmed kept")
                            expectedCounter = before
                        }
                        if (before != expectedCounter) { blockedReason = "official_baseline_changed_before_start"; break }
                        val watch = if(proof==null)watchNode() else null
                        if (!entry() || before == null || (proof==null&&watch==null) || AdSignals.receipt(l)) {
                            blockedReason = "entry_or_official_counter_unavailable"; break
                        }
                        DailyAdStore.setState(svc, AdState.AD_ENTRY_READY, date)
                        // Official quota was explicitly approved by the user; old unknown rows are never resolved or replayed.
                        val dispatchFrame=proof?.watching(before)
                        if(proof!=null&&dispatchFrame==null){blockedReason="inline_review_continuation_pending";break}
                        val attempt=if(proof!=null&&dispatchFrame!=null)proof.port.reserve(dispatchFrame,runId,before)
                            else OfficialAdStore.reserve(svc,date,runId,before)
                        if(attempt==null){blockedReason="official_reservation_blocked";break}
                        active = attempt
                        activeInlineContinuation=proof!=null
                        RunForegroundService.start(svc,"每日广告 · 正在观看第"+(before+1)+"次")
                        runStarts++
                        closeDriver.beginFlow()
                        evidence(runId, attempt.index.toString() + "_start", "AD_OPENING")
                        if (TokyoDate.of() != date || blocked() || AutoAccessibilityService.stopRequested) {
                            detail = "stopped_before_click"; break
                        }
                        if(proof!=null&&proof.watching(before)!=dispatchFrame){
                            // This new reservation never reached ARMED. Keep the original untouched and allow the
                            // ordinary proven-undispatched recovery for this new row, not replay of the old ad.
                            OfficialAdStore.finishInterruptedContinuation(svc,date,attempt,"inline_continuation_scope_lost")
                            active=null
                            blockedReason="inline_review_continuation_pending";break
                        }
                        val port = interactionPort(runId,date,attempt)
                        DailyAdStore.setState(svc, AdState.AD_OPENING, date)
                        val sent=AdDispatchProtocol.dispatch({phase->OfficialAdStore.fence(svc,date,attempt,phase)},{
                            if(proof!=null)dispatchFrame!=null&&proof.port.send(dispatchFrame,DailyAdInlineNavigation.Control.WATCH)
                            else !blocked()&&!AutoAccessibilityService.stopRequested&&TokyoDate.of()==date&&
                                watch!=null&&ui.click(watch)
                        })
                        if(proof!=null){
                            if(!sent){blockedReason="inline_review_continuation_pending";break}
                            continuation=null
                        }
                        var receipt=try{if(sent)AdInteraction(port).awaitReceipt(before)
                            else AdReceipt(AdState.UNCONFIRMED,reason="watch_dispatch_unconfirmed")}
                        finally{observedClose=null;closeDriver.releaseVisualCache()}
                        var tailAnchor:DailyAdInlineReview.Continuation?=null
                        if(receipt.reward&&!receipt.completed&&receipt.reason=="completion_not_confirmed"&&
                            !blocked()&&!AutoAccessibilityService.stopRequested&&TokyoDate.of()==date&&entry()&&!closeDriver.isRecoverableSurface()){
                            val refresh=PassiveRefresh(passivePort(date))
                            val fresh=refreshOfficialEntry(runId,refresh.witness)
                            tailAnchor=refresh.anchor()
                            if(fresh!=null&&OfficialAdStore.reconcileRecordedReceipt(svc,date,attempt,fresh))
                                receipt=AdReceipt(AdState.REWARD_CONFIRMED,completed=true,reward=true,after=fresh)
                        }
                        // 11/25 08:58: own receipt and the counter +2 right after a reviewed uncounted receipt: its late count.
                        if(receipt.reward&&receipt.reason=="counter_jump_ambiguous"&&receipt.after==before+2&&
                            !blocked()&&!AutoAccessibilityService.stopRequested&&TokyoDate.of()==date&&entry()&&!closeDriver.isRecoverableSurface()){
                            val fresh=refreshOfficialEntry(runId)
                            if(fresh!=null&&OfficialAdStore.reconcileLateCount(svc,date,attempt,fresh)){
                                Logger.i("ADLATECOUNT","run=$runId #"+attempt.index+" before=$before after=$fresh prior_uncounted_counted_late own_receipt_committed")
                                receipt=AdReceipt(AdState.REWARD_CONFIRMED,completed=true,reward=true,after=fresh)
                            }
                        }
                        OfficialAdStore.finish(svc, date, runId, attempt.index, receipt.state,
                            receipt.completed, receipt.reward, receipt.reason, before, receipt.after,
                            "ad_" + runId + "_" + attempt.index + "_result.txt")
                        evidence(runId, attempt.index.toString()+"_result",receipt.toString())
                        active = null
                        DailyAdStore.setState(svc, receipt.state, date)
                        if (receipt.state != AdState.REWARD_CONFIRMED || !receipt.completed) {
                            detail = receipt.reason
                            FaultStore.capture(svc,runId,"daily_ads",receipt.reason,attempt.index.toString())
                            if(receipt.state==AdState.FAILED&&receipt.reason=="official_error_dialog"&&reviewKnownLoadFailure(runId,date)){
                                expectedCounter=OfficialAdStore.counter(svc,date)?:expectedCounter
                                continue
                            }
                            // A first, exact in-round receipt may use the already bounded recovery instead of waiting
                            // for another full routine. Its UNKNOWN remains persisted before any further action.
                            if(maxAttempts==DAILY_AD_LIMIT&&reason in setOf("routine-schedule","routine-manual")&&
                                !inlineReviewUsed&&receipt.state==AdState.UNCONFIRMED&&receipt.reward&&
                                !receipt.completed&&receipt.reason=="completion_not_confirmed"){
                                val original=OfficialAdStore.attempts(svc,date,readOnly=true).lastOrNull()
                                val owner=CheckinRuntime.ownership.owner()
                                fun live()=owner!=null&&owner.run==AutoAccessibilityService.currentRunId&&
                                    owner.app=="ANA"&&CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())&&
                                    TokyoDate.of()==date&&!blocked()&&!AutoAccessibilityService.stopRequested&&
                                    AccountSafetyStore.pending(svc)==null
                                fun eligible():Boolean {
                                    if(original==null||!live()||!OfficialAdStore.hasRecordedReceipt(svc,date,original))return false
                                    val rows=OfficialAdStore.attempts(svc,date,readOnly=true)
                                    return rows.lastOrNull()?.let {OfficialLoadFailurePolicy.key(it)}==OfficialLoadFailurePolicy.key(original)&&
                                        OfficialLoadFailurePolicy.mayStartUncounted(rows,date,TokyoDate.of(),true,
                                            OfficialLoadFailurePolicy.UNCOUNTED_MIN_AGE_MS,OfficialAdStore.reviewedKeys(svc,date),
                                            OfficialAdStore.uncountedReviews(svc,date))
                                }
                                ui.refreshCache()
                                if(original!=null&&original.runId==attempt.runId&&original.index==attempt.index&&
                                    original.startedAt==attempt.startedAt&&!closeDriver.isRecoverableSurface()&&
                                    fullWindow(before)!=null&&eligible()){
                                    inlineReviewUsed=true
                                    var next:DailyAdInlineReview.Continuation?=null
                                    val res=DailyAdInlineReview.run(waitAge=OfficialLoadFailurePolicy.UNCOUNTED_MIN_AGE_MS,
                                        clock=android.os.SystemClock::elapsedRealtime,pause={delay(it)},live=::live,
                                        stillSameAndSafe={
                                            ui.refreshCache()
                                            !closeDriver.isRecoverableSurface()&&fullWindow(before)!=null&&eligible()
                                        },review={
                                            reviewUncountedReceipt(runId,date,original,inlineLive=::live){}
                                        },settled={
                                            val native=DailyAdInlineNativePort(svc,date,::live)
                                            val now=stableCounter(native)
                                            val current=native.read()
                                            if(now==null||!live()||current?.count!=now)null
                                            else {
                                                val saved=OfficialAdStore.counter(svc,date)
                                                if(now==DAILY_AD_LIMIT&&native.read()==current&&live()){
                                                    if(saved!=now)OfficialAdStore.observe(svc,date,now,runId,
                                                        "official_limit_after_inline_review_original_unchanged")
                                                    now
                                                } else if(now==saved)now.takeIf {
                                                    it in 0 until DAILY_AD_LIMIT&&OfficialAdStore.allResolved(svc,date)
                                                }?.also{next=DailyAdInlineReview.Continuation(native,current)} else {
                                                    val rows=OfficialAdStore.attempts(svc,date,readOnly=true)
                                                    if(DailyAdInlineReview.lateBeforeNext(original,rows,
                                                        OfficialAdStore.reviewedKeys(svc,date),saved,now,
                                                        OfficialAdStore.hasRecordedReceipt(svc,date,original))&&
                                                        native.read()==current&&live()){
                                                        OfficialAdStore.observe(svc,date,now,runId,
                                                            "reviewed_uncounted_receipt_counted_late_before_next_start")
                                                        next=DailyAdInlineReview.Continuation(native,current)
                                                        now
                                                    }else null
                                                }
                                            }
                                        })
                                    if(res==DAILY_AD_LIMIT)return capped()
                                    if(res!=null&&next!=null){
                                        continuation=next;expectedCounter=res;detail="";continue
                                    }
                                }
                            }
                            if(receipt.reward&&!receipt.completed&&receipt.reason=="completion_not_confirmed"){
                                val pending=OfficialAdStore.attempts(svc,date,readOnly=true).lastOrNull()
                                if(pending!=null&&OfficialLoadFailurePolicy.key(pending)==OfficialLoadFailurePolicy.key(attempt)){
                                    val read=passiveExactLate(runId,date,pending,tailAnchor,secondRead=false)
                                    if(read?.frame?.count==DAILY_AD_LIMIT)return capped()
                                    if(read?.frame?.count!=null&&OfficialAdStore.allResolved(svc,date)){
                                        continuation=read
                                        expectedCounter=read.frame.count
                                        detail=""
                                        continue
                                    }
                                }
                            }
                            DailyAdStore.halt(svc, date, detail)
                            val afterUnknown=stableCounter()
                            if(afterUnknown!=null){
                                if(afterUnknown<before||afterUnknown<(OfficialAdStore.counter(svc,date)?:0))
                                    return blockedResult(runId,date,"official_counter_regressed")
                                OfficialAdStore.observe(svc,date,afterUnknown,runId,"stable_official_counter_after_unconfirmed_receipt_no_local_credit")
                                if(afterUnknown==DAILY_AD_LIMIT){limit=true;detail="official_limit_with_unconfirmed_attempt"
                                    blockedReason="official_limit_pending_review"}
                            }
                            if(!limit&&receipt.state==AdState.LIMIT_REACHED)blockedReason="official_limit_unconfirmed"
                            break
                        }
                        OfficialAdStore.observe(svc,date,receipt.after,runId,if(receipt.after==before+1)"new_reserved_ad_fresh_receipt_and_exact_plus_one"
                            else "new_reserved_ad_own_receipt_plus_prior_reviewed_late_count")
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
            FaultStore.capture(svc,runId,"daily_ads",blockedReason)
        } finally {
            active?.let { a ->
                val cause="run_interrupted:"+detail+blockedReason
                if(activeInlineContinuation)OfficialAdStore.finishInterruptedContinuation(svc,date,a,cause)
                else OfficialAdStore.finish(svc, date, runId, a.index, AdState.UNCONFIRMED, false, false,
                    cause, -1, -1, "ad_" + runId + "_exception.txt")
                DailyAdStore.halt(svc, date, "interrupted_attempt")
            }
            overlay.hide()
            if (wake.isHeld) wake.release()
        }
        if (blockedReason.isNotEmpty()) DailyAdStore.setState(svc, AdState.BLOCKED, date)
        else if (limit) DailyAdStore.setState(svc, AdState.LIMIT_REACHED, date)
        val c = DailyAdStore.counters(svc, date)
        val r = DailyAdResult(runId, date, c.started, c.completed, c.rewardConfirmed, c.failed,
            c.unconfirmed, limit, AutoAccessibilityService.stopRequested, blockedReason, detail)
        Evidence.write(svc, "ad_result_" + runId + ".json", r.toJson().toString(2))
        return r
    }
}
