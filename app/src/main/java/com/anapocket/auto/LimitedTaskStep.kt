package com.anapocket.auto

import org.json.JSONArray
import org.json.JSONObject

/** The device side of [LimitedPort]: AutomationEngine's own list, detail and plain-join helpers. */
class EngineLimitedPort(private val e: AutomationEngine, private val ctx: android.content.Context? = null, private val date: String = "", private val run: String = "") : LimitedPort {
    override fun armVideoHold(id: String) = ctx != null && date.isNotEmpty() && LimitedVideoHold.arm(ctx, date, id, run)
    override fun clearVideoHold(id: String) { if (ctx != null) LimitedVideoHold.clear(ctx, date, run, id) }
    private val began = android.os.SystemClock.elapsedRealtime()
    private var boosted = 0L
    /** 8 minutes without the Boost videos, 25 with them: the last card still finishes inside the step's own 45. */
    override fun expired(): Boolean { val t = android.os.SystemClock.elapsedRealtime() - began; return t > 25 * 60_000L || t - boosted > 8 * 60_000L }
    private val svc = ctx as? AutoAccessibilityService
    override suspend fun recoverVideo(): LimitedResume {
        if (svc == null || date.isEmpty()) return LimitedResume.FAILED
        val controller = ChallengeTaskController(svc)
        fun live() = !AutoAccessibilityService.stopRequested && AutoAccessibilityService.isConnected() && TokyoDate.of() == date
        var back = LimitedResume.FAILED; var n = 0
        while (back == LimitedResume.FAILED && n++ < LimitedBooster.MAX_RESUMES && live()) back = controller.resumeLimitedBoost(run, date, true, e.limitedJoinMission)
        // The prompt put down after the last try: the card itself is read next, joined or not.
        if (back == LimitedResume.FAILED && live() && controller.declineLimitedResume(date)) back = LimitedResume.NO_PROMPT
        if (back != LimitedResume.FAILED) e.limitedVideoRecovered()
        return back
    }
    override suspend fun boost(): LimitedBoostResult? {
        if (svc == null || date.isEmpty()) return null
        val from = android.os.SystemClock.elapsedRealtime()
        return LimitedBooster(EngineLimitedBoostPort(svc, e, ChallengeTaskController(svc), date, run, e.limitedJoinMission)).run()
            .also { boosted += android.os.SystemClock.elapsedRealtime() - from }
    }
    override fun stopped() = AutoAccessibilityService.stopRequested || e.limitedAbort || !AutoAccessibilityService.isConnected()
    override suspend fun prepare(cat: Cat) = runCatching { e.prepareFilteredCategory(cat, allowLoginSubmission = false) }
        .getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; Logger.w("LIMITED", "prepare $cat failed: " + it.message); false }
    override suspend fun scan(cat: Cat) = runCatching { e.scanLimitedCards(cat) }
        .getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; Logger.w("LIMITED", "scan $cat failed: " + it.message); emptyList() }
    override fun scanComplete() = e.limitedScanComplete
    override suspend fun open(card: LimitedListCard) = e.openLimitedCard(card)
    override suspend fun detail() = e.limitedDetail()
    override suspend fun tapPlainJoin() = e.tapLimitedPlainJoin()
    override suspend fun tapVideoJoin() = runCatching { e.tapLimitedVideoJoin() }
        .getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; Logger.w("LIMITED", "video join failed: " + it.message); VideoJoinTap.STUCK }
    override suspend fun joinedObserved(card: LimitedListCard) = e.limitedJoinObserved(card)
    override suspend fun close() = e.closeLimitedDetail()
    override fun log(line: String) = Logger.i("LIMITED", line)
}

object LimitedTaskStep {
    /** After the regular day only; never changes the day's state. The summary is written to evidence and the log. */
    suspend fun run(svc: AutoAccessibilityService, run: String, date: String): LimitedSummary {
        val settings = Prefs.loadBlocking(svc)
        val summary = LimitedTaskRunner(EngineLimitedPort(AutomationEngine(svc, settings), svc, date, run),LimitedTaskStore.of(svc), settings, date, run,
            // Without the identity the Boost panel a video join leaves open could not be closed: those cards wait for the permissions.
            maxVideoJoins = if (CardIdentityAccess.missing(svc).isEmpty()) LimitedTaskRunner.MAX_VIDEO_JOINS else 0).run()
        val rows = JSONArray()
        summary.outcomes.forEach { o ->
            rows.put(JSONObject().put("result", o.result).put("reason", o.reason).put("page", o.card.page.name)
                .put("modes", JSONArray(o.modes.map { it.name })).put("deadline", o.card.deadline.orEmpty()).put("title", o.card.title)
                .put("boost", o.boost?.count).put("boostEnd", o.boost?.end?.name))
        }
        Evidence.write(svc, "limited_${run}_${System.currentTimeMillis()}.json", JSONObject().put("date", date).put("run", run)
            .put("ran", summary.ran).put("joined", summary.joined).put("outcomes", rows).toString(2))
        Logger.i("LIMITED", "run=$run ran=${summary.ran} joined=${summary.joined} listed=${summary.manual.size} total=${summary.outcomes.size}")
        return summary
    }
}
