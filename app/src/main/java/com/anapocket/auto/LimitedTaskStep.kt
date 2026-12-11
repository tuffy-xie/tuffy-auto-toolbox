package com.anapocket.auto

import org.json.JSONArray
import org.json.JSONObject

/** The device side of [LimitedPort]: AutomationEngine's own list, detail and plain-join helpers. */
class EngineLimitedPort(private val e: AutomationEngine, private val ctx: android.content.Context? = null, private val date: String = "", private val run: String = "",private val allowed:()->Boolean={true}) : LimitedPort {
    override fun armVideoHold(id: String) = ctx != null && date.isNotEmpty() && LimitedVideoHold.arm(ctx, date, id, run)
    override fun clearVideoHold(id: String) { if (ctx != null) LimitedVideoHold.clear(ctx, date, run, id) }
    override fun stopped() = !allowed() || AutoAccessibilityService.stopRequested || e.limitedAbort || !AutoAccessibilityService.isConnected()
    override suspend fun prepare(cat: Cat) = runCatching { e.prepareFilteredCategory(cat, allowLoginSubmission = false) }
        .getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; Logger.w("LIMITED", "prepare $cat failed: " + it.message); false }
    override suspend fun scan(cat: Cat) = runCatching { e.scanLimitedCards(cat) }
        .getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; Logger.w("LIMITED", "scan $cat failed: " + it.message); emptyList() }
    override suspend fun open(card: LimitedListCard) = e.openLimitedCard(card)
    override suspend fun detail() = e.limitedDetail()
    override suspend fun tapPlainJoin() = false
    override suspend fun tapPlainJoin(card:LimitedListCard) = e.tapLimitedPlainJoin(card)
    override suspend fun tapVideoJoin(card:LimitedListCard) = runCatching { e.tapLimitedVideoJoin(card) }
        .getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; Logger.w("LIMITED", "video join failed: " + it.message); VideoJoinTap.STUCK }
    override suspend fun joinedObserved(card: LimitedListCard) = e.limitedJoinObserved(card)
    override suspend fun routeConfirmedVideoJoin(card:LimitedListCard) = e.routeLimitedVideoJoin(card)
    override suspend fun close() = e.closeLimitedDetail()
    override fun log(line: String) = Logger.i("LIMITED", line)
}

object LimitedTaskStep {
    /** After the regular day only; never changes the day's state. The summary is written to evidence and the log. */
    suspend fun run(svc: AutoAccessibilityService, run: String, date: String,allowed:()->Boolean={true}): LimitedSummary {
        val settings = Prefs.loadBlocking(svc)
        val engine=AutomationEngine(svc,settings).also{it.useExistingInputFence(allowed)}
        val summary = LimitedTaskRunner(EngineLimitedPort(engine,svc,date,run,allowed),LimitedTaskStore.of(svc),settings,date,run).run()
        val rows = JSONArray()
        summary.outcomes.forEach { o ->
            rows.put(JSONObject().put("result", o.result).put("reason", o.reason).put("page", o.card.page.name)
                .put("modes", JSONArray(o.modes.map { it.name })).put("deadline", o.card.deadline.orEmpty()).put("title", o.card.title))
        }
        Evidence.write(svc, "limited_${run}_${System.currentTimeMillis()}.json", JSONObject().put("date", date).put("run", run)
            .put("ran", summary.ran).put("joined", summary.joined).put("outcomes", rows).toString(2))
        Logger.i("LIMITED", "run=$run ran=${summary.ran} joined=${summary.joined} listed=${summary.manual.size} total=${summary.outcomes.size}")
        return summary
    }
}
