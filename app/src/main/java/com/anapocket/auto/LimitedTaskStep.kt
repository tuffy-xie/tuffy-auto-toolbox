package com.anapocket.auto

import org.json.JSONArray
import org.json.JSONObject

/** The device side of [LimitedPort]: AutomationEngine's own list, detail and plain-join helpers. */
class EngineLimitedPort(private val e: AutomationEngine, private val ctx: android.content.Context? = null, private val date: String = "", private val run: String = "") : LimitedPort {
    override fun armVideoHold(id: String) = ctx != null && date.isNotEmpty() && LimitedVideoHold.arm(ctx, date, id, run)
    override fun clearVideoHold(id: String) { if (ctx != null) LimitedVideoHold.clear(ctx, date, run, id) }
    override fun stopped() = AutoAccessibilityService.stopRequested || e.limitedAbort || !AutoAccessibilityService.isConnected()
    override suspend fun prepare(cat: Cat) = runCatching { e.prepareFilteredCategory(cat, allowLoginSubmission = false) }
        .getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; Logger.w("LIMITED", "prepare $cat failed: " + it.message); false }
    override suspend fun scan(cat: Cat): LimitedPageScan = try {
        e.scanLimitedCardsForCoverage(cat)
    } catch (it: kotlinx.coroutines.CancellationException) {
        throw it
    } catch (it: Exception) {
        // The collector preserves any prior cards itself. This fallback is for failures before capture.
        Logger.w("LIMITED", "scan $cat failed: " + it.javaClass.simpleName)
        LimitedPageScan.incomplete("scan_exception_before_capture")
    }
    override suspend fun open(card: LimitedListCard):Boolean = try {
        e.openLimitedCard(card)
    } catch(e:kotlinx.coroutines.CancellationException){
        throw e
    } catch(e:Exception){
        Logger.w("LIMITED","card reopen failed: "+e.javaClass.simpleName)
        false
    }
    override fun canStillJoin(card:LimitedListCard,today:String):Boolean {
        if(stopped()||date!=today||TokyoDate.of()!=today)return false
        val context=ctx?:return false
        val current=Prefs.loadBlocking(context)
        return current.limitedEnabled&&current.catOn(card.page)&&
            LimitedTaskPolicy.list(card,today){current.kmOf(it)}.kind==LimitedKind.CANDIDATE
    }
    override fun liveLimitKm(cat:Cat):Int?=ctx?.let { Prefs.loadBlocking(it).kmOf(cat) }
    override suspend fun detail() = e.limitedDetail()
    override suspend fun tapPlainJoin() = e.tapLimitedPlainJoin()
    override suspend fun tapVideoJoin() = runCatching { e.tapLimitedVideoJoin() }
        .getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; Logger.w("LIMITED", "video join failed: " + it.message); VideoJoinTap.STUCK }
    override suspend fun joinedObserved(card: LimitedListCard) = e.limitedJoinObserved(card)
    override suspend fun closeConfirmedVideoBoostOffer() = e.closeLimitedVideoBoostOffer()
    override suspend fun close() = e.closeLimitedDetail()
    override fun log(line: String) = Logger.i("LIMITED", line)
}

object LimitedTaskStep {
    /** After the regular day only; never changes the day's state. The summary is written to evidence and the log. */
    suspend fun run(svc: AutoAccessibilityService, run: String, date: String): LimitedSummary {
        val settings = Prefs.loadBlocking(svc)
        val summary = LimitedTaskRunner(EngineLimitedPort(AutomationEngine(svc, settings), svc, date, run),LimitedTaskStore.of(svc), settings, date, run).run()
        val rows = JSONArray()
        summary.outcomes.forEach { o ->
            rows.put(JSONObject().put("result", o.result).put("reason", o.reason).put("page", o.card.page.name)
                .put("modes", JSONArray(o.modes.map { it.name })).put("deadline", o.card.deadline.orEmpty()).put("title", o.card.title))
        }
        Evidence.write(svc, "limited_${run}_${System.currentTimeMillis()}.json", JSONObject().put("date", date).put("run", run)
            .put("ran", summary.ran).put("joined", summary.joined).put("outcomes", rows)
            .put("pagesTried", summary.pagesTried).put("pagesPrepared", summary.pagesPrepared)
            .put("pagesScanned", summary.pagesScanned).put("pagesExpected", summary.pagesExpected)
            .put("coverage", summary.coverage.name)
            .put("pageHolds", JSONObject(summary.pageHolds.mapKeys { it.key.name })).toString(2))
        Logger.i("LIMITED", "run=$run ran=${summary.ran} joined=${summary.joined} listed=${summary.manual.size} total=${summary.outcomes.size} coverage=${summary.coverage} scanned=${summary.pagesScanned}/${summary.pagesExpected}")
        return summary
    }
}
