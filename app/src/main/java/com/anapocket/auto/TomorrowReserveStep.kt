package com.anapocket.auto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone

/** The device side of [TomorrowPort]: AutomationEngine's list, detail and free-join helpers, plus the 23:30 stop. */
class EngineTomorrowPort(private val e: AutomationEngine, private val ctx: AutoAccessibilityService, private val day: String, private val run: String,
                         private val pass: ReserveDay.Pass) : TomorrowPort {
    private val controller = ChallengeTaskController(ctx)
    /** R5b review 3: some navigation step failed with an exception; the pass then never tidies up to 今日 afterwards. */
    @Volatile var failed = false; private set
    /**
     * Also the run identity (review P1-6): a pass that is no longer the service's current run never records or taps.
     * R5b review 3: from 23:23 ([ReserveDay.mayDispatch]) nothing new is started either (no unlock video, no submit).
     */
    override fun stopped() = AutoAccessibilityService.stopRequested || e.limitedAbort || !AutoAccessibilityService.isConnected() ||
        AutoAccessibilityService.currentRunId != run || AccountSafetyStore.pending(ctx) != null ||
        TokyoDate.of() != day || TomorrowClock.nowMinute() >= TomorrowWindowPolicy.STOP_MINUTE || !ReserveDay.mayDispatch(TomorrowClock.nowMinute())
    private suspend fun <T> guarded(tag: String, fallback: T, block: suspend () -> T): T = runCatching { block() }
        .getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; failed = true; lastError = it.message; Logger.w("TOMORROW", "$tag failed: " + it.message); fallback }
    private var lastError: String? = null
    private var gone: Cat? = null
    override fun allReserved(cat: Cat) = gone == cat
    /** Codex B18i-4: the closing screen (Xiaomi's Recents, elsewhere the system app-info page) is in front, read from the live active root. */
    private fun launcherInFront(): Boolean = PhoneSystem.closerInFront(ctx)
    /**
     * 12/17: a 5/5 card whose final dialog is closed but whose journal was cut short is settled. Called only where the list in front
     * proves no final dialog is open.
     */
    private fun settleMaxed() = runCatching { if (!MaxBoostCoordinator.visible(ctx)) TomorrowReserveStep.maxed(ctx, pass.target).forEach { val k = it.getString("key")
        if (MaxBoostCompletionStore.settleReservation(ctx, pass.target, k)) Logger.i("TOMORROW", "run=$run final_dialog_journal_settled key=$k") } }
        .onFailure { Logger.w("TOMORROW", "settle_maxed failed: " + it.message) }
    private var promptRestarts = 0
    private val inspectedResumeWindows = mutableMapOf<Int, Int>()
    private var restartedAfterAd = false
    private val RESUME_MESSAGE = "ブーストが中断されているチャレンジが存在します。ブーストを再開しますか？"
    /**
     * 12/06 22:25 real run: a pass stopped by the user mid-Boost left ANA's own 「2回目のブーストをしますか？」 prompt open, and every
     * page of the next pass failed with startup_popup_blocks_category_navigation. Nothing on that prompt is tapped: once per pass,
     * when ANA's Boost prompt (not the 5/5 final dialog) is the live window twice 0.8 s apart, ANA is closed from Recents (the
     * approved restart) and the page is prepared once more. The card keeps its own state; nothing is replayed or recorded.
     */
    override suspend fun prepare(cat: Cat): Boolean {
        // Codex B18i-2: a blocked page that this restart recovers is not a failure; any earlier failure is kept.
        val failedBefore = failed
        lastError = null; gone = null
        var ok = guarded("prepare $cat", false) { e.prepareTomorrowCategory(cat) }
        if (!ok && MaxBoostDialogPolicy.reservedCategoryGone(true, cat.name, lastError) && TomorrowReserveStep.maxed(ctx, pass.target).any { it.optString("cat") == cat.name }) {
            gone = cat; failed = failedBefore; return false
        }
        if (!ok && !stopped() && guarded("prior reservation ad", false) { recoverPriorReservationAd() }) {
            ok = guarded("prepare $cat after prior ad restart", false) { e.prepareTomorrowCategory(cat) }
            if (ok) failed = failedBefore
        }
        if (!ok && !stopped() && guarded("visible reservation boost", false) { TomorrowReserveStep.resumeVisible(ctx,e,pass) }) {
            ok = guarded("prepare $cat after visible reservation", false) { e.prepareTomorrowCategory(cat) }
            if (ok) failed = failedBefore
        }
        if (ok) { restartedAfterAd = false; settleMaxed() }
        if (ok || stopped()) return ok
        val ui = Ui(ctx)
        // Codex B18i: package, window id, text and the button all come from one and the same active root.
        fun promptWindow(): Int? { val r = ctx.rootInActiveWindow ?: return null
            if (r.packageName?.toString() != StartupPolicy.ANA) return null
            val ns = ArrayList<android.view.accessibility.AccessibilityNodeInfo>(); val q = ArrayDeque(listOf(r))
            while (q.isNotEmpty() && ns.size < 600) { val n = q.removeFirst(); ns += n; for (i in 0 until n.childCount) n.getChild(i)?.let { q.addLast(it) } }
            val vis = ns.filter { it.isVisibleToUser }; val ids = vis.mapNotNull { it.viewIdResourceName }.toSet()
            val l = vis.map { ui.label(it) }.filter { it.isNotBlank() }
            // Codex B18i-4: positively an ordinary Boost prompt in this very frame: ANA's title 「N回目のブーストをしますか？」 with N in
            // 1..4, its own 「ブーストをやめる」 (1st: 「ブーストしない」) button text, the button id, and no 5/5 text; plus the MAX check as before.
            val next = ChallengeSignals.nextBoost(l)
            val title = l.any { Regex("^[1-4]回目のブーストをしますか？?$").matches(it.trim()) }
            val ordinary = next != null && next in 1..4 && title && l.any { it.trim() in setOf("ブーストをやめる", "ブーストしない") } &&
                "${StartupPolicy.ANA}:id/button_no" in ids && "${StartupPolicy.ANA}:id/title_count" in ids && l.none { it.contains("5/5") || it.contains("ブーストMAX") }
            return if (ordinary && !MaxBoostCoordinator.visible(ctx)) r.windowId else null }
        // 12/06 22:40 real run: after ANA was restarted, its own 「ブーストが中断されているチャレンジが存在します。ブーストを再開しますか？」
        // blocked every page. User rule (resume-prompt-relaxed): answer 再開する, never やめる (a reservation not resumed tonight
        // can no longer be boosted tomorrow). Today's official loop does the taps (five at most, ANA restarted between them) and
        // the card is boosted on to 5/5; then the page is prepared once more.
        suspend fun resumed(): Boolean? {
            if (stopped()) return null
            ui.refreshCache()
            val prompt = ui.foregroundNodes().singleOrNull {
                it.isVisibleToUser && it.viewIdResourceName == "android:id/message" && ui.label(it).trim() == RESUME_MESSAGE
            } ?: return null
            val resumeTries = (inspectedResumeWindows[prompt.windowId] ?: 0) + 1
            if (resumeTries > 2) return false
            inspectedResumeWindows[prompt.windowId] = resumeTries
            failed = true
            val justRestarted = restartedAfterAd
            restartedAfterAd = false
            val row = guarded<JSONObject?>("resume_reserved", null) {
                controller.resumeReservedInterrupted(e, "CH" + java.util.UUID.randomUUID(), pass, restartedAfterAd = justRestarted)
            }
            Logger.w("TOMORROW", "run=$run resume_prompt page=$cat n=$resumeTries boost=" + row?.optInt("boost") + " state=" + row?.optString("state"))
            if (row != null && row.optString("date") == pass.target) {
                val phase = MaxBoostCompletionStore.phase(ctx, pass.target, row.getString("key"))
                val outcome = TomorrowReserveOutcomePolicy.of(row, "resumed", phase)
                if (outcome.result == "RESERVED" && outcome.pageTrusted) {
                    val title = Dist.normalize(row.getString("title")).trim()
                    TomorrowReserveStore.of(ctx).card(pass.target, "$title|${pass.target}", run, "RESERVED", "resumed:boost=5")
                }
            }
            if (row == null || stopped()) return false
            kotlinx.coroutines.delay(1500)
            val again = guarded("prepare $cat after_resume", false) { e.prepareTomorrowCategory(cat) }
            if (again) failed = failedBefore
            return again
        }
        resumed()?.let { return it }
        restartedAfterAd = false
        if (promptRestarts >= 1) return false
        val w1 = promptWindow() ?: return false
        kotlinx.coroutines.delay(800)
        if (promptWindow() != w1 || stopped() || !AccountSafety.authorize(ctx, "tomorrow_leftover_prompt_restart")) return false
        promptRestarts++
        // Codex B18i-3: from here a failed recovery always leaves the pass failed.
        failed = true
        // Codex B18i-2/3: the first action is Recents, sent here and only if the system accepts it. Any earlier safe() refusal,
        // a changed prompt, stopped() (includes account safety) or a rejected Recents refuses it and every later action.
        var sent = false; var refused = false
        val out = ManagedAppCleanup.run(ctx, StartupPolicy.ANA, { val ok = !refused && !stopped(); if (!ok) refused = true; ok }, dispatch = { block ->
            if (refused) return@run false
            if (!sent) {
                if (promptWindow() != w1 || stopped() ||
                    !PhoneSystem.beginClose(ctx, block)) { refused = true; return@run false }
                sent = true; return@run true }
            // Codex B18i-4: every later gesture and the Home only over the foreground launcher (Recents).
            if (!launcherInFront()) { refused = true; return@run false }
            block(); true }, foregroundOnly = true)
        // A removal followed by any refusal (or no Home) is not a recovery.
        val removed = sent && !refused && out.optBoolean("recentTaskRemoved") && out.optBoolean("returnedHome")
        Logger.w("TOMORROW", "run=$run leftover_prompt_restart page=$cat removed=$removed refused=$refused close=" + out.optString("closeState"))
        if (!removed || stopped()) return false
        kotlinx.coroutines.delay(1500)
        if (stopped()) return false
        val again = guarded("prepare $cat after_prompt_restart", false) { e.prepareTomorrowCategory(cat) }
        if (again) { failed = failedBefore; return true }
        // Codex B18i-5 (1): the restarted ANA usually asks 再開しますか？ next; that goes through the same resume.
        return resumed() == true
    }
    override suspend fun locked() = guarded("locked", null) { e.tomorrowLocked() }
    override suspend fun lockedAfterScan(cat: Cat) = guarded("locked after scan $cat", null) { e.tomorrowLockedAfterScan(cat) }
    override suspend fun unlock(beforeTap: () -> Boolean) = guarded("unlock", UnlockTap.STUCK) { e.tomorrowUnlock(beforeTap) }
    override suspend fun scan(cat: Cat): List<TomorrowCard>? = guarded<List<TomorrowCard>?>("scan $cat", null) { e.scanTomorrowCards(cat) }
    override suspend fun open(card: TomorrowCard) = guarded("open", false) { e.openTomorrowCard(card) }
    override suspend fun detail() = guarded("detail", TomorrowDetail(null, null, false, null, 0, false, "")) { e.tomorrowDetail() }
    override suspend fun reserveAndBoost(card: TomorrowCard, regular: ChallengeCard): ReserveOutcome {
        if (stopped()) return ReserveOutcome("UNCONFIRMED", "stopped_before_dispatch")
        val child = "CH" + java.util.UUID.randomUUID()
        val (row, why) = try { controller.reserveCard(e, child, pass, regular) to "done" } catch (t: Exception) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Logger.w("TOMORROW", "reserve ${regular.key} stopped: " + t.message)
            ChallengeStore.find(ctx, pass.target, regular.key) to ("error:" + (t.message ?: t.javaClass.simpleName)).take(160)
        }
        return TomorrowReserveOutcomePolicy.of(row, why, row?.let { MaxBoostCompletionStore.fromRow(it, pass.target) }
            ?.let { MaxBoostCompletionStore.read(ctx, it)?.optString("phase") })
    }
    override suspend fun close() = guarded("close", Unit) { e.closeLimitedDetail() }
    override fun log(line: String) = Logger.i("TOMORROW", line)
    private val restartedAttempts = mutableSetOf<String>()
    private fun latestReservationAd(): Pair<JSONObject, JSONObject>? {
        val rows = ReliableLedger.challengesForDisplay(ctx, pass.target)
        return (0 until rows.length()).map { rows.getJSONObject(it) }
            .filter { it.optString("reserveRunDay") == day && it.optString("reserveSource") == ReserveDay.SOURCE }
            .mapNotNull { row -> row.optJSONArray("ads")?.let { it.optJSONObject(it.length() - 1) }?.let { row to it } }
            .maxByOrNull { (_, ad) -> ad.optLong("startedAt") }
    }
    /**
     * A previous pass may have exhausted its restart budget. Reopen only the last reservation's original, stalled scene.
     * A different SDK, a changed screen or a more recent submission leaves it untouched.
     */
    private suspend fun recoverPriorReservationAd(): Boolean {
        if (!AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)) return false
        // 12/19 12:46: an ad was left in front and every category was refused, yet nothing said why this recovery stayed out.
        fun no(why: String): Boolean { Logger.i("TOMORROW", "run=$run prior_reservation_ad_not_recovered why=$why"); return false }
        if (LimitedVideoHold.active(ctx, day)) return no("limited_video_hold")
        val (row, ad) = latestReservationAd() ?: return no("no_reservation_ad_today")
        if (!StalledAdRestart.reservationCanOwnForegroundAd(ctx, day, ad.optLong("startedAt"))) return no("not_owner_of_foreground_ad")
        if (!OfficialChallengeBinding.valid(row, ad)) return no("binding_invalid")
        if (ad.optJSONObject("officialBinding")?.optString("controllerRun") == run) return no("same_run")
        val driver = AdUiClose(ctx)
        fun sameScene() = ReservationStallRecovery.matches(ad, AutoAccessibilityService.foregroundActivity, driver.stallTreeKey())
        if (!sameScene()) return no("scene_changed")
        val removed = recoverReservationAd(row, ad, ::sameScene)
        Logger.i("TOMORROW", "run=$run prior_reservation_stalled_ad key="+row.getString("key")+" removed=$removed")
        return removed
    }

    override suspend fun recoverUntrusted(card: TomorrowCard): Boolean {
        val (row, ad) = latestReservationAd() ?: return false
        if (row.optString("key") != Cards.fromTitle(card.title)?.key) return false
        return recoverReservationAd(row, ad)
    }

    private suspend fun recoverReservationAd(row: JSONObject, ad: JSONObject, sameScene: () -> Boolean = { true }): Boolean = guarded("recover_untrusted", false) {
        // A confirmed new dispatch has its own recovery. The same attempt cannot consume another restart in this pass.
        val attempt = ResumeQuota.attemptOf(ad)
        val bound = OfficialChallengeBinding.valid(row, ad) && ReservationStallRecovery.timedOut(ad)
        if (!bound || attempt in restartedAttempts || LimitedVideoHold.active(ctx, day)) return@guarded false
        // Codex B18h: own liveness (not stopped(): after 23:23 a stuck ad is still cleared before 23:30), an ANA ad window
        // in front right now, unlocked, account safety clear.
        fun live() = !AutoAccessibilityService.stopRequested && AutoAccessibilityService.isConnected() && AutoAccessibilityService.currentRunId == run &&
            TokyoDate.of() == day && TomorrowClock.nowMinute() < TomorrowWindowPolicy.STOP_MINUTE && AccountSafetyStore.pending(ctx) == null &&
            !(ctx.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager).isKeyguardLocked
        // Codex B18h-2/3: the ad evidence is bound to the live active window. The SDK ad class must come from the event of
        // this very window (same package ANA, same window id as rootInActiveWindow), read twice 0.8 s apart, and once more
        // right before Recents is sent; anything else ends the pass the old way.
        fun probe(): Int? { val r = ctx.rootInActiveWindow ?: return null
            return try { val (cls, pkg, wid) = AutoAccessibilityService.foregroundStamp
                if (r.packageName?.toString() == StartupPolicy.ANA && pkg == StartupPolicy.ANA && AdSdkWindows.contains(cls) && wid == r.windowId) r.windowId else null }
            finally { runCatching { @Suppress("DEPRECATION") r.recycle() } } }
        // 12/19 12:40: the ad had moved on to the Xiaomi store's chooser, this probe saw no ANA ad window and the restart was
        // skipped; the next step brought ANA back, the ad was still in it, and every category was refused (the 12:46 retry
        // too, until ANA was closed by hand at 13:05). Look at ANA itself first, then the same two probes decide.
        if (live()) {
            val r = ctx.rootInActiveWindow
            val front = try { r?.packageName?.toString() } finally { runCatching { @Suppress("DEPRECATION") r?.recycle() } }
            if (AdLeftAnaPolicy.lookAtAnaFirst(front, StartupPolicy.ANA, false)) {
                val back = Ui(ctx).launchApp(StartupPolicy.ANA)
                Logger.i("TOMORROW", "untrusted_restart ad_left_ana front=$front ANA brought back=$back")
                if (back) kotlinx.coroutines.delay(1_500L)
            }
        }
        val w1 = probe()
        val adInFront = w1 != null && run { kotlinx.coroutines.delay(800); probe() == w1 }
        if (!live() || !adInFront || !sameScene()) { Logger.i("TOMORROW", "untrusted_restart_skipped live=${live()} adInFront=$adInFront"); return@guarded false }
        if (!AccountSafety.authorize(ctx, "tomorrow_stuck_ad_restart")) return@guarded false
        val evidenceAttempt=row.getString("cat")+"_"+ad.getInt("index")
        val incident=FaultStore.recoveryId(ad.getString("runId"),"challenge",evidenceAttempt)
        FaultStore.beforeRecovery(ctx,run,"challenge",evidenceAttempt,incident,"restart")
        if (!live() || probe() != w1 || !sameScene()) return@guarded false
        if (!restartedAttempts.add(attempt)) return@guarded false
        // The first dispatched action is Recents: the bound ad window is checked once more just before it is sent.
        var recentsSent = false; var refused = false
        val out = ManagedAppCleanup.run(ctx, StartupPolicy.ANA, { val ok = !refused && live(); if (!ok) refused = true; ok }, dispatch = { block ->
            if (refused) return@run false
            if (!recentsSent) {
                if (probe() != w1 || !live() || !sameScene() ||
                    !PhoneSystem.beginClose(ctx, block)) {
                    refused = true; Logger.w("TOMORROW", "untrusted_restart_aborted ad_window_changed_or_recents_rejected"); return@run false }
                recentsSent = true; return@run true }
            if (!launcherInFront()) { refused = true; return@run false }
            block(); true }, foregroundOnly = true)
        if (!recentsSent) {
            FaultStore.recoveryEvent(run,incident,"restart","not_sent")
            Logger.i("TOMORROW", "untrusted_restart_not_sent key="+row.getString("key"))
            return@guarded false
        }
        val removed = recentsSent && !refused && out.optBoolean("recentTaskRemoved") && out.optBoolean("returnedHome")
        FaultStore.recoveryEvent(run,incident,"restart",if(removed)"task_removed" else "recents_sent_removal_unverified")
        if(!removed&&live())Notifier.recoveryNeedsReview(ctx,incident,"TOMORROW")
        Logger.w("TOMORROW", "run=$run untrusted_restart n=${restartedAttempts.size} removed=$removed key="+row.getString("key")+" close=" + out.optString("closeState") + " stage=" + out.optString("removalStage"))
        restartedAfterAd = removed
        if (removed) kotlinx.coroutines.delay(1500)
        removed
    }
}

object ReservationStallRecovery {
    fun timedOut(ad: JSONObject): Boolean =
        ad.optString("state") == "UNCONFIRMED" && ad.optString("reason") in setOf("ad_timeout_95s", "ad_timeout_300s") &&
            ad.optString("dispatchPhase") == "DISPATCHED" && ad.optBoolean("adDepartureObserved") &&
            !ad.optBoolean("confirmed") && !ad.optBoolean("officialNoGain")

    fun matches(ad: JSONObject, activity: String, currentTree: String?): Boolean {
        val review = ad.optJSONObject("stallReview") ?: return false
        val tree = review.optString("frameKey")
        val finished = ad.optLong("finishedAt")
        val started = ad.optLong("startedAt")
        return timedOut(ad) &&
            ad.optString("stallBackActivity") == activity && AdSdkWindows.contains(activity) &&
            started > 0L && ad.optLong("stallBackRequestedAt") > started && review.optLong("quietMs") >= 30_000L &&
            review.optLong("finishedAt") in ad.optLong("stallBackRequestedAt")..finished &&
            tree.startsWith("tree:") && tree == currentTree
    }
}

/** How a reserveCard row reads back (pure, tested). */
object TomorrowReserveOutcomePolicy {
    fun of(row: JSONObject?, why: String, maxPhase: String?): ReserveOutcome {
        if (row == null || row.optString("reserveSource") != ReserveDay.SOURCE) return ReserveOutcome("UNCONFIRMED", why + ":no_reserve_row")
        val boost = row.optInt("boost"); val joined = row.optBoolean("joined")
        val max = joined && boost == 5 && row.optString("state") == "BOOST_MAX_CONFIRMED"
        return when {
            max -> ReserveOutcome("RESERVED", why, 5, maxPhase == "ROUTED")
            joined -> ReserveOutcome("PARTIAL", why + ":state=" + row.optString("state"), boost)
            else -> ReserveOutcome("UNCONFIRMED", why + ":state=" + row.optString("state"), 0)
        }
    }
}

object TomorrowClock {
    fun nowMinute(nowMs: Long = System.currentTimeMillis()) =
        Calendar.getInstance(TimeZone.getTimeZone("Asia/Tokyo")).apply { timeInMillis = nowMs }.let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
}

/** Epoch of the next evening slot after [nowMs]: today's next slot, else tomorrow's first (the start). Pure, JST. */
object TomorrowAlarm {
    fun nextAt(nowMs: Long, start: Int): Long {
        val c = Calendar.getInstance(TimeZone.getTimeZone("Asia/Tokyo")).apply { timeInMillis = nowMs }
        val now = c.get(Calendar.HOUR_OF_DAY) * 60 + c.get(Calendar.MINUTE)
        val slot = TomorrowWindowPolicy.nextSlot(now, start)
        if (slot == null) c.add(Calendar.DAY_OF_YEAR, 1)
        val m = slot ?: start
        c.set(Calendar.HOUR_OF_DAY, m / 60); c.set(Calendar.MINUTE, m % 60); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }
    /** Waits after the 1st, 2nd and 3rd pass in a row that changed nothing; then only the day's own slots remain. */
    val BLOCKED_RETRY_MINUTES = listOf(10, 30, 60)
    /** Navigation or reading failed; a page read to its end whose cards are only unconfirmed is not helped by another pass. */
    private fun blockedPages(pages: JSONObject?) = pages != null &&
        pages.keys().asSequence().any { pages.optString(it) in setOf("PREPARE_FAILED", "SCAN_FAILED", "UNREADABLE") }
    /** 12/17: a pass that reserved or unlocked something (each at most once a day) but was cut short goes on 5 minutes after it ended, not only at 22:30. */
    fun againAt(nowMs: Long, start: Int, log: JSONObject?, recheck: Long = 0L): Long {
        val again = if (log == null || log.optBoolean("complete") || log.optBoolean("stopped") || log.optInt("reserved") + log.optInt("videos") == 0) 0L
            else log.optLong("at") + 5 * 60_000L
        // 12/26 (user): a pass that could not even open its pages (nothing reserved, nothing unlocked) waited from 12:34 to 22:30.
        val blocked = if (log == null || log.optBoolean("complete") || log.optBoolean("stopped") || !blockedPages(log.optJSONObject("pages"))) 0L
            else BLOCKED_RETRY_MINUTES.getOrNull(log.optInt("stalls") - 1)?.let { log.optLong("at") + it * 60_000L } ?: 0L
        // [recheck]: a deferred pass's own time; a reconnect or reboot in between must not move it to the next slot.
        return listOf(again, blocked, recheck).filter { TokyoDate.of(it) == TokyoDate.of(nowMs) }.map { maxOf(it, nowMs + 60_000L) }
            .filter { TomorrowWindowPolicy.hasRoom(TomorrowClock.nowMinute(it)) && TokyoDate.of(it) == TokyoDate.of(nowMs) }
            .plus(nextAt(nowMs, start)).min()
    }
}

/** Last pass per JST day, for the home page and the records page. Today's routine rows are never written here. */
object TomorrowReserveLog {
    private const val NAME = "tomorrow_reserve_runs_v1"
    private fun sp(c: Context) = c.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    private fun runOf(c: Context, day: String) = sp(c).getString(day, null)?.let { runCatching { JSONObject(it).optString("run") }.getOrNull() }
    /**
     * Codex review B12: a pass first marks the day as its own, not complete, so an older same-day result (complete or not) is
     * replaced on disk before any work, and an older run that wakes up later can no longer write over it ([write]).
     */
    @Synchronized fun begin(c: Context, day: String, target: String, run: String): Boolean =
        sp(c).edit().putString(day, JSONObject().put("run", run).put("target", target).put("line", TomorrowLogPolicy.beginLine(line(c, day)))
            .put("complete", false).put("stalls", last(c, day)?.optInt("stalls") ?: 0).put("at", System.currentTimeMillis()).toString()).commit()
    /** Codex review B10: the disk result is returned (a failed commit is never taken as saved). B12: only the day's latest run writes. */
    @Synchronized fun write(c: Context, day: String, s: TomorrowSummary, run: String): Boolean {
        val owner = runOf(c, day)
        if (!TomorrowLogPolicy.mayWrite(owner, run)) { Logger.w("TOMORROW", "run=$run log_write_refused owner=$owner"); return false }
        return sp(c).edit().putString(day, JSONObject().put("run", run).put("target", s.target).put("line", s.line()).put("complete", s.complete)
            .put("stopped", AutoAccessibilityService.stopRequested).put("scope", s.scope)
            .put("stalls", if (s.reserved + s.videos > 0) 0 else (last(c, day)?.optInt("stalls") ?: 0) + 1)
            .put("reserved", s.reserved).put("videos", s.videos).put("pages", JSONObject().also { o -> s.pages.forEach { o.put(it.cat.name, it.result) } }).put("at", System.currentTimeMillis()).toString()).commit()
    }
    fun last(c: Context, day: String = TokyoDate.of()): JSONObject? = runCatching { sp(c).getString(day, null)?.let { JSONObject(it) } }.getOrNull()
    fun line(c: Context, day: String = TokyoDate.of()): String? = sp(c).getString(day, null)?.let { runCatching { JSONObject(it).optString("line") }.getOrNull() }
    /**
     * Display only (H14 R5b UI, Codex UI review 3): the preferences file parsed as it is on disk, without loading it through
     * SharedPreferences (so no backup recovery or any other file change). Null = cannot be read reliably: a backup file is
     * present (a write in progress or an interrupted one), or the file cannot be read or parsed. Writes ([commit]) and the
     * scheduler keep using [sp]. See [TomorrowHome.passOf].
     */
    fun displaySnapshot(c: Context): Map<String, String?>? = runCatching {
        val dir = java.io.File(c.applicationInfo.dataDir, "shared_prefs")
        val file = java.io.File(dir, "$NAME.xml"); val bak = java.io.File(dir, "$NAME.xml.bak")
        // The backup is checked before and after the read, so a commit in progress reads as a failure, never as 「none」.
        if (bak.exists()) null else {
            val text = if (file.exists()) file.readText(Charsets.UTF_8) else null
            if (bak.exists()) null else if (text == null) emptyMap() else TomorrowHome.parsePrefsXml(text)
        }
    }.getOrNull()
    /**
     * Codex review B11: the scheduler only takes a pass as complete once it is on disk. SharedPreferences shows a write in memory
     * before its commit returns (and keeps it when the commit fails), so the file is read, as for the home page; a write in
     * progress or an unreadable file reads as not complete (one more recheck, never a skipped one).
     */
    fun complete(c: Context, day: String = TokyoDate.of(), scope: String? = null) = TomorrowLogPolicy.completeOnDisk(displaySnapshot(c), day, scope)
}

/**
 * Way back to 「今日」 after the pass (pure, tested). Codex review B12: from the labels of every visible 「今日/明日」 node in
 * the date control band; only exactly one is the control (none or several = unread, nothing tapped).
 */
object TomorrowBackPolicy {
    const val DONE = "DONE"; const val SWITCH = "SWITCH"; const val UNREAD = "UNREAD"
    fun of(controls: List<String>) = when (controls.singleOrNull()) { "今日" -> DONE; "明日" -> SWITCH; else -> UNREAD }
}

/** Pure, tested. */
object TomorrowLogPolicy {
    /** Codex review B12: the day's record belongs to the run that marked it last ([TomorrowReserveLog.begin]). */
    fun mayWrite(owner: String?, run: String) = owner == run
    /** Codex review B13: the placeholder keeps the earlier pass's text for the home/records page (never its completion). */
    fun beginLine(previous: String?): String {
        // A placeholder left by an interrupted pass passes on only the result it carried.
        val prev = previous?.let { if (it.startsWith(BEGIN)) it.substringAfter("；上一轮：", "") else it }?.ifBlank { null }
        return if (prev == null) BEGIN else "$BEGIN；上一轮：$prev"
    }
    const val BEGIN = "未收尾（本轮已开始，尚无结果）"
    /**
     * 12/19: the travel range a pass covered (each regular category and its km limit, 0 = off). A complete pass counts as
     * complete only for the same range: a category turned on or a limit raised after it reopens the day for the 22:30 slot.
     */
    fun scope(s: AppSettings) = Cat.values().filter { !it.longDistance }.joinToString(",") { it.name + ":" + (if (s.catOn(it)) s.kmOf(it) else 0) }
    /** [scope] null: completion alone (display). Given: the saved pass must also have covered exactly that range. */
    fun completeOnDisk(snapshot: Map<String, String?>?, day: String, scope: String? = null): Boolean =
        snapshot?.get(day)?.let { runCatching { JSONObject(it).let { o -> o.optBoolean("complete") && (scope == null || o.optString("scope") == scope) } }.getOrNull() } == true
    /** Every reason a finished-looking pass is not complete: stop, date change, swallowed failure, a newer run, a safety hold, an abort. */
    fun stopped(stopRequested: Boolean, sameDay: Boolean, portFailed: Boolean, stillCurrentRun: Boolean, safetyHold: Boolean, aborted: Boolean) =
        stopRequested || !sameDay || portFailed || !stillCurrentRun || safetyHold || aborted
}

object TomorrowReserveStep {
    private fun hasInterruptedReservation(svc:AutoAccessibilityService,day:String):Boolean {
        val rows=ReliableLedger.challengesForDisplay(svc,TomorrowReservePolicy.target(day))
        return (0 until rows.length()).any { i ->
            val row=rows.getJSONObject(i)
            row.optString("reserveSource")==ReserveDay.SOURCE&&row.optString("reserveRunDay")==day&&
                row.optBoolean("joined")&&row.optInt("boost") in 0..4&&
                row.optJSONArray("ads")?.let{it.optJSONObject(it.length()-1)}?.let{ReservationStallRecovery.timedOut(it)}==true
        }
    }
    /** Reservations for [target] with a confirmed 5/5. */
    fun maxed(svc:AutoAccessibilityService,target:String):List<JSONObject> {
        val rows=ReliableLedger.challengesForDisplay(svc,target)
        return (0 until rows.length()).map{rows.getJSONObject(it)}.filter{TomorrowReserveOutcomePolicy.of(it,"",null).result=="RESERVED"}
    }
    /** Clear the exact outstanding reservation panel before it blocks all of today's stages. */
    suspend fun resumeBeforeDaily(svc:AutoAccessibilityService,settings:AppSettings,day:String,run:String):Boolean {
        val minute=TomorrowClock.nowMinute()
        val owner=CheckinRuntime.ownership.owner() ?: return false
        if(!settings.mode.tomorrow||!settings.enabled||minute<TomorrowWindowPolicy.start(settings.tomorrowHour,settings.tomorrowMinute)||
            !ReserveDay.mayDispatch(minute)||ReserveDay.active!=null||TokyoDate.of()!=day||AutoAccessibilityService.currentRunId!=run||
            AutoAccessibilityService.stopRequested||owner.app!="ANA"||owner.run!=run||
            !CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())||
            !AccountSafety.authorize(svc,"visible_reservation_preflight")||!hasInterruptedReservation(svc,day))return false
        val ui=Ui(svc)
        if(ui.currentPackage()!=StartupPolicy.ANA){
            if(!ui.launchApp(StartupPolicy.ANA))return false
        }
        // The activity can resume before its original dialog is published to accessibility.
        val visible=kotlinx.coroutines.withTimeoutOrNull(10_000L) {
            while(!AutoAccessibilityService.stopRequested&&TokyoDate.of()==day&&AutoAccessibilityService.currentRunId==run&&
                ReserveDay.mayDispatch(TomorrowClock.nowMinute())){
                ui.refreshCache()
                if(ui.currentPackage()==StartupPolicy.ANA&&ui.foregroundNodes().any{
                        it.isVisibleToUser&&it.isEnabled&&it.viewIdResourceName=="${StartupPolicy.ANA}:id/button_see_ad"
                    })return@withTimeoutOrNull true
                kotlinx.coroutines.delay(400)
            }
            false
        }==true
        if(!visible)return false
        val pass=ReserveDay.begin(day,run)
        return try { resumeVisible(svc,AutomationEngine(svc,settings),pass) }
        finally { ReserveDay.end(pass) }
    }
    suspend fun resumeVisible(svc:AutoAccessibilityService,engine:AutomationEngine,pass:ReserveDay.Pass):Boolean {
        val runId="CH"+java.util.UUID.randomUUID()
        val row=ChallengeTaskController(svc).resumeVisibleReservation(engine,runId,pass) ?: return false
        val phase=MaxBoostCompletionStore.phase(svc,pass.target,row.getString("key"))
        if(row.optInt("boost")!=5||phase!="ROUTED")return false
        val title=Dist.normalize(row.getString("title")).trim()
        TomorrowReserveStore.of(svc).card(pass.target,"$title|${pass.target}",pass.run,"RESERVED","resumed_visible:boost=5")
        Logger.i("TOMORROW","run=${pass.run} resume_visible_reserved_max key="+row.getString("key"))
        return true
    }
    /** One evening pass. Never changes today's routine rows, ledgers or the daily report's state. */
    suspend fun run(svc: AutoAccessibilityService, run: String, manual: Boolean = false): TomorrowSummary {
        // The home button runs tomorrow's reservations whatever the scheduled range is; the saved setting is not changed.
        val settings = Prefs.loadBlocking(svc).let { if (manual) it.copy(anaMode = AnaMode.BOTH.name) else it }; val day = TokyoDate.of()
        val engine = AutomationEngine(svc, settings)
        // R5b: [ReserveDay] lets the challenge flow record under the target day while every action is gated by today and 23:30.
        val pass = ReserveDay.begin(day, run)
        val port = EngineTomorrowPort(engine, svc, day, run, pass)
        var begun = false
        val ranSummary = try {
            // Codex review B12: the day is marked as this run's (not complete) before any work; a pass that could not mark it
            // never ends as complete. B13: inside the try, so a throw still releases ReserveDay (finally).
            // B13: an older coroutine that reaches this after a reconnect (a newer run current) never marks the day.
            check(AutoAccessibilityService.currentRunId == run) { "tomorrow_run_not_current" }
            begun = TomorrowReserveLog.begin(svc, day, pass.target, run)
            check(begun) { "tomorrow_log_begin_failed" }
            val denied = CardIdentityAccess.missing(svc)
            if (denied.isNotEmpty()) TomorrowSummary(false, pass.target, emptyList(), emptyList(), stoppedEarly = true, note = CardIdentityAccess.reason(denied)) else {
            // 12/18: started from our own home button, ANA (with a 5/5 panel left by the last pass) is still behind us, so
            // the panel was only seen later, by navigation, which refused. Bring ANA's task up first and give it 4 s.
            val ui = Ui(svc)
            if (ui.currentPackage() != StartupPolicy.ANA && ui.launchApp(StartupPolicy.ANA))
                kotlinx.coroutines.withTimeoutOrNull(4_000L) { while (!MaxBoostCoordinator.visible(svc)) { kotlinx.coroutines.delay(400); ui.refreshCache() } }
            if (MaxBoostCoordinator.visible(svc)) resumeVisible(svc, engine, pass)
            check(!MaxBoostCoordinator.visible(svc)) { "max_boost_dialog_open_before_tomorrow_pass" }
            // No final dialog is open: a card whose 5/5 is in the ledger is settled, whatever an interrupted pass noted for it.
            val store = TomorrowReserveStore.of(svc)
            maxed(svc, pass.target).map { TomorrowReservePolicy.ledgerIdentity(it, pass.target) }.filter { store.cardState(pass.target, it) in TomorrowReserveStore.CARD_OPEN }
                .forEach { store.card(pass.target, it, run, "RESERVED", "ledger:boost=5") }
            TomorrowReserveRunner(port, store, settings, day, run).run().copy(scope = TomorrowLogPolicy.scope(settings)) }
        } finally {
            ReserveDay.end(pass)
        }
        // Codex review B9: a stop, a date change or a swallowed navigation failure after the last page (detail close, the
        // way back) never leaves the pass saved as complete.
        // Codex review B11: also a newer run, a safety hold or an abort (each of them skips the way back to 「今日」 below).
        fun final(s: TomorrowSummary) = if (TomorrowLogPolicy.stopped(AutoAccessibilityService.stopRequested, TokyoDate.of() == day, port.failed,
                AutoAccessibilityService.currentRunId == run, AccountSafetyStore.pending(svc) != null, engine.limitedAbort) || !begun) s.copy(stoppedEarly = true) else s
        var summary = final(ranSummary)
        // Review P1-6 + R5b review 2/3: only a pass that ended normally (no early stop, no exception, no swallowed navigation
        // failure), is still the current run, on ANA's own page and with no safety hold, tidies up; an unfinished pass keeps
        // its scene for the lock-only exit.
        if (summary.ran && !summary.stoppedEarly && !port.failed && AutoAccessibilityService.currentRunId == run && AccountSafetyStore.pending(svc) == null && !engine.limitedAbort) {
            // A failed way back is only logged (12/17 22:32: every card was reserved): each run picks its own day tab.
            val back = runCatching { kotlinx.coroutines.withTimeoutOrNull(30_000L) { engine.tomorrowResetToToday() } }
                .getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; false } == true
            if (!back) { Logger.w("TOMORROW", "run=$run back_to_today_not_verified") }
        }
        summary = final(summary) // the way back to 「今日」 may itself be stopped
        // Codex review B10: the last check and the save under the lock requestStop takes; a save that did not reach the disk is
        // put back as not complete. The evidence file is written after it, from the very same summary.
        // Codex review B11: one commit under the lock; the rewrite as not complete (the safe direction) runs after it, so a stop
        // waits for at most one small write. A rewrite that also fails is logged and put in the evidence as not saved.
        val firstSaved = synchronized(ReliableLedger) {
            summary = final(summary)
            TomorrowReserveLog.write(svc, day, summary, run)
        }
        var saved = firstSaved
        if (!firstSaved) {
            summary = summary.copy(stoppedEarly = true)
            saved = TomorrowReserveLog.write(svc, day, summary, run)
            Logger.e("TOMORROW", "run=$run log_commit_failed rewrite_incomplete_saved=$saved")
        } else if (summary.complete && final(summary).stoppedEarly) {
            // Codex review B12: a safety hold latches before its stop request (outside this lock): looked at once more after the
            // commit, and a complete pass is rewritten as not complete.
            summary = summary.copy(stoppedEarly = true)
            saved = TomorrowReserveLog.write(svc, day, summary, run)
            Logger.w("TOMORROW", "run=$run stopped_after_commit rewrite_incomplete_saved=$saved")
        }
        val rows = JSONArray()
        summary.outcomes.forEach { o -> rows.put(JSONObject().put("result", o.result).put("reason", o.reason).put("page", o.card.page.name)
            .put("period", o.card.period.orEmpty()).put("title", o.card.title)) }
        val pages = JSONArray(); summary.pages.forEach { pages.put(JSONObject().put("cat", it.cat.name).put("result", it.result).put("videos", it.videos)) }
        Evidence.write(svc, "tomorrow_${run}_${System.currentTimeMillis()}.json", JSONObject().put("day", day).put("target", summary.target).put("run", run)
            .put("ran", summary.ran).put("complete", summary.complete).put("logSaved", saved).put("logFirstCommit", firstSaved).put("pages", pages).put("outcomes", rows).toString(2))
        Logger.i("TOMORROW", "END run=$run target=${summary.target} " + summary.line())
        return summary
    }
}
