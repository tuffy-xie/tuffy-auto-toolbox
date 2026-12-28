package com.anapocket.auto

import android.content.Context
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/** Official Boost ordinals are receipts for an increased offered challenge reward, not account points. */
object ChallengeSignals {
    fun reviewedAdvance(boost: Int, before: Int, expected: Int, labels: List<String>): Boolean {
        val steps = increments(labels)
        return boost in 0..3 && nextBoost(labels) == boost + 2 && offeredReward(labels) == expected &&
            steps.size == 5 && before + steps[boost] == expected && expected > before
    }
    fun reviewedNoGain(boost: Int, before: Int, expected: Int, labels: List<String>): Boolean {
        val steps = increments(labels)
        return boost in 0..4 && nextBoost(labels) == boost + 1 && offeredReward(labels) == before &&
            steps.size == 5 && before + steps[boost] == expected
    }
    fun nextBoost(labels: List<String>): Int? = Regex("([1-5])回目のブースト")
        .find(labels.joinToString(" "))?.groupValues?.get(1)?.toIntOrNull()
    fun joined(labels: List<String>) = labels.any { it.contains("チャレンジをはじめました") }
    /** R5b: ANA's answer to tomorrow's video reservation; the same official Boost dialog follows. */
    fun reserved(labels: List<String>) = labels.any { it.contains("参加予約ができました") }
    fun dialog(labels: List<String>) = joined(labels) || reserved(labels) || nextBoost(labels) != null
    fun offeredReward(labels: List<String>): Int? = Regex("現在のチャレンジ達成後の報酬[:：]\\s*([\\d,]+)\\s*pt")
        .find(labels.joinToString(" "))?.groupValues?.get(1)?.replace(",", "")?.toIntOrNull()
    fun increments(labels: List<String>): List<Int> = labels.mapNotNull {
        Regex("^\\+(\\d+)(?:pt)?$").matchEntire(it.trim())?.groupValues?.get(1)?.toIntOrNull()
    }.takeIf { it.size == 5 && it.all { x -> x > 0 } } ?: emptyList()
    fun verifiedAdvance(before: Int, after: Int?): Boolean = after == before + 1 && before in 0..5
}

/** Checked, date/task scoped journal. An interrupted dispatched ad is never automatically submitted again. */
object ChallengeStore {
    @Synchronized fun setCoverage(ctx: Context, date: String, cat: Cat, maxKm: Int) {
        check(sp(ctx).edit().putInt("covered_" + date + "_" + cat.name, maxKm).commit()) { "category_progress_write_failed" }
    }
    // Codex review B8 (1): a positive coverage left by a run killed before its commit never counts.
    fun coverage(ctx: Context, date: String, cat: Cat): Int =
        ChallengeScanStore.coveredKm(ctx, date, cat, sp(ctx).getInt("covered_" + date + "_" + cat.name, 0))
    fun pendingRows(ctx:Context,date:String):List<JSONObject> {
        val a=rows(ctx,date)
        return (0 until a.length()).map{a.getJSONObject(it)}.filter{it.optString("state") in setOf("AD_OPENING","UNCONFIRMED","JOINED","PILOT_JOIN_CONFIRMED","AD_BUDGET_REACHED")&&!ReserveDay.handedOver(it)}
    }
    fun unconfirmedAd(row:JSONObject):Boolean {
        val a=row.optJSONArray("ads")?:return false
        // 12/06 user rule: an attempt set aside after the resume tap limit no longer holds the other tasks.
        return (0 until a.length()).any{val x=a.getJSONObject(it);!x.optBoolean("confirmed")&&!x.optBoolean("officialNoGain")&&!InitialRejoinPolicy.resolved(x)&&!x.optBoolean("resumeAbandoned")}
    }
    /**
     * ANA's own joined detail showed "ブースト5回" for this exact task (reconcileJoinedMax). The ad window is gone and the
     * task cannot take another Boost, so its unknown receipt stays recorded but no longer holds the rest of the day.
     */
    fun officialMaxSettled(row:JSONObject):Boolean = OfficialMaxSettlement.settled(row.optString("state"),row.optInt("boost"),
        row.optInt("officialObservedBoost"),row.optLong("officialObservedAt"))
    /** An unknown ad receipt that still owns the screen/navigation. Summaries keep using [unconfirmedAd]. */
    fun navigationBlockingAd(row:JSONObject):Boolean=!ReserveDay.handedOver(row)&&OfficialMaxSettlement.blocksNavigation(unconfirmedAd(row),officialMaxSettled(row))
    fun blocksIndependentNavigation(ctx:Context,date:String):Boolean {
        val a=rows(ctx,date)
        // Codex review A4: a card held aside in this process (its set-aside write failed) holds only itself.
        return (0 until a.length()).any{val r=a.getJSONObject(it);navigationBlockingAd(r)&&!PendingInitialJoinStore.isolated(r,date)&&
            !ResumeSetAsideMemory.has(date,r.optString("key"))}
    }
    fun hasPending(ctx:Context,date:String)=pendingRows(ctx,date).isNotEmpty()
    private fun sp(ctx: Context) = ctx.getSharedPreferences("challenge_boost_v1", Context.MODE_PRIVATE)
    @Synchronized fun rows(ctx:Context,date:String):JSONArray=ReliableLedger.challenges(ctx,date)
    @Synchronized fun save(ctx:Context,date:String,row:JSONObject)=ReliableLedger.saveChallenge(ctx,date,row)
    fun find(ctx:Context,date:String,key:String):JSONObject?=ReliableLedger.challenge(ctx,date,key)
    fun summary(ctx: Context, date: String = TokyoDate.of(), a:JSONArray=rows(ctx,date)): String {
        return "任务日 $date（手机 JST）\n" + if (a.length() == 0) "尚未执行挑战接取" else (0 until a.length()).joinToString("\n") {
            val r = a.getJSONObject(it)
            val observed = ReserveHandoverMax.verified(r, date)
            val state = if (observed != null) "官方详情确认升满（原广告记录保留）" else when (r.optString("state")) {
                "BOOST_MAX_CONFIRMED" -> "已接取并升满"
                "BOOST_MAX_OBSERVED" -> "官方详情确认升满（逐次广告回执不完整）"
                "AD_OPENING" -> if(PendingInitialJoinStore.isolated(r,date))"已隔离，原观看待核对，禁止重播" else "观看广告中"
                "JOINED" -> "已接取，叠加中"
                "UNCONFIRMED" -> "回执未确认"
                "PILOT_JOIN_CONFIRMED" -> "接取已确认，待叠加"
                else -> r.optString("state")
            }
            val reward = observed?.optInt("reward") ?: r.optInt("offeredReward", -1)
            "${r.getString("title")}：$state · Boost ${observed?.optInt("boost") ?: r.optInt("boost")}/5 · 广告 ${r.optJSONArray("ads")?.length() ?: 0}" +
                (if (reward >= 0) " · 达成后奖励 ${reward}pt" else "") +
                (r.optJSONArray("ads")?.let { ads -> (0 until ads.length()).count { ads.getJSONObject(it).optString("state") == AdState.FAILED.name } } ?: 0).let {
                    if (it > 0) " · 失败 $it" else ""
                }
        }
    }
}

/** Head of a step description kept in the log; the evidence file has all of it. */
internal const val LOG_DESCRIPTION_CHARS = 240

/** One short log line for a Boost step: a row's key fields, or the head of any other text. */
object ChallengeLogLine {
    private val fields = listOf("key", "date", "joined", "boost", "state", "error")
    fun of(description: String): String {
        if (!description.startsWith("{")) return description.take(LOG_DESCRIPTION_CHARS)
        val o = runCatching { org.json.JSONObject(description) }.getOrNull() ?: return description.take(LOG_DESCRIPTION_CHARS)
        return fields.filter { o.has(it) }.joinToString(" ") { it + "=" + o.opt(it) } + " ads=" + (o.optJSONArray("ads")?.length() ?: 0)
    }
}

class ChallengeTaskController(private val svc: AutoAccessibilityService) {
    private fun startLimit(row: JSONObject): Int {
        val a = row.getJSONArray("ads")
        val verifiedFailures = (0 until a.length()).count { a.getJSONObject(it).optBoolean("officialNoGain") }
        val verifiedLoadFailures=(0 until a.length()).count {
            val ad=a.getJSONObject(it)
            ad.optBoolean("officialNoGain")&&ad.optString("recoveryTrigger")=="official_ad_display_failed_restart_requested"
        }
        return VerifiedLoadFailurePolicy.startLimit(verifiedFailures,verifiedLoadFailures)+InitialRejoinPolicy.extraStarts(row)
    }
    private val ui = Ui(svc)
    private val closeDriver = AdUiClose(svc)
    private val pkg = "us.ana_pocket.ANAPocket"
    private var active: JSONObject? = null
    private var activeRow: JSONObject? = null
    private data class ParkedTravel(val rt:String,val day:String,val key:String,val attempt:String,val window:Int)
    private var parkedTravel:ParkedTravel?=null
    internal fun parkedTravelPending()=parkedTravel!=null
    private var navigationEpoch = 0
    private fun nodes() = if (ui.currentPackage() == pkg) ui.foregroundNodes().filter { it.isVisibleToUser } else emptyList()
    private fun labels() = nodes().map { ui.label(it) }.filter { it.isNotBlank() }
    private fun byId(id: String) = nodes().singleOrNull { it.isEnabled && it.viewIdResourceName == "$pkg:id/$id" }
    private fun nativeUnjoined(row:JSONObject):Boolean {
        fun field(id:String)=byId(id)?.let{ui.label(it)}
        val a=PendingInitialJoinStore.binding(row)?:return false
        val ad=row.getJSONArray("ads").getJSONObject(0)
        return !blocked()&&!AutoAccessibilityService.stopRequested&&TokyoDate.of()==row.optString("date")&&
            ui.currentPackage()==pkg&&AutoAccessibilityService.foregroundActivity=="us.ana_pocket.ANAPocket.views.home.HomeActivity"&&
            !closeDriver.isRecoverableSurface()&&!ChallengeSignals.dialog(labels())&&
            field("text_name")?.let{Cards.sameListTitle(it,row.optString("title"))}==true&&AnaCalendarDate.same(field("text_date"),a.date)&&
            byId("text_attended")==null&&byId("button_join")?.isClickable==true&&byId("button_join_boost")?.isClickable==true&&
            field("button_join_boost_point_text")==ad.optInt("expectedJoinReward").toString()+"pt"&&
            ChallengeSignals.increments(labels())==(ad.optJSONArray("initialBoostSteps")?.let{t->(0 until t.length()).map{t.getInt(it)}}?:emptyList<Int>())
    }
    private suspend fun isolateLegacyInitial(runId:String,date:String,row:JSONObject,pendingCount:Int):Boolean {
        val binding=PendingInitialJoinStore.binding(row)?:return false
        if(!PendingInitialJoinPolicy.mayInspect(binding,date,pendingCount,nativeUnjoined(row))||binding.dispatchPhase.isNotBlank())return false
        evidence(runId,"legacy_initial_isolation_before",row.toString())
        val start=android.os.SystemClock.elapsedRealtime()
        while(android.os.SystemClock.elapsedRealtime()-start<15_000){
            delay(500);ui.refreshCache()
            if(!nativeUnjoined(row)||!AccountSafety.authorize(svc,"initial_isolation"))return false
        }
        if(!PendingInitialJoinPolicy.mayIsolate(binding,date,pendingCount,nativeUnjoined(row),android.os.SystemClock.elapsedRealtime()-start))return false
        // Keep the original AD_OPENING attempt, identity, time and unknown receipt untouched.
        row.put("initialJoinIsolation",JSONObject().put("date",date).put("key",binding.key).put("runId",binding.runId)
            .put("startedAt",binding.startedAt).put("index",binding.index).put("observedAt",System.currentTimeMillis())
            .put("kind",PendingInitialJoinPolicy.ISOLATION_KIND).put("reviewRunId",runId).put("receiptState","UNCONFIRMED"))
        ChallengeStore.save(svc,date,row)
        evidence(runId,"legacy_initial_isolated_never_replay",row.toString())
        return true
    }
    private fun cleanIsolationPage():Boolean {
        val observed=nodes();val ids=observed.mapNotNull{it.viewIdResourceName}.toSet()
        return !blocked()&&!AutoAccessibilityService.stopRequested&&SubmittedUnknownIsolationPolicy.cleanNativePage(ui.currentPackage(),AutoAccessibilityService.foregroundActivity,
                ids,observed.map{ui.label(it)},closeDriver.isRecoverableSurface())
    }
    private suspend fun isolateSubmittedUnknowns(engine:AutomationEngine,run:String,date:String,rows:List<JSONObject>) {
        if(rows.isEmpty()||!cleanIsolationPage()||OfficialAdStore.attempts(svc,date).any{!it.terminal})return
        val start=android.os.SystemClock.elapsedRealtime()
        while(android.os.SystemClock.elapsedRealtime()-start<15_000){delay(500);ui.refreshCache();if(!cleanIsolationPage()||TokyoDate.of()!=date)return}
        // Read-only native participating scan, with existing exact today and category filters; never a join/Boost click.
        // The audit leaves ANA on 参加中; the next card must re-select 参加可能 and its category first (review 12/05).
        navigationEpoch++
        // Codex review B5 (5): every row of today's ledger is a required key, so a same-title row outside [rows] makes the
        // node ambiguous instead of being matched to the wrong record.
        val ledger=ChallengeStore.rows(svc,date)
        val required=(0 until ledger.length()).map{ledger.getJSONObject(it).optString("key")}.filter{it.isNotBlank()}.toSet()+rows.map{it.getString("key")}
        val official=engine.auditParticipating(run+"_unknown_read_only",required)
        if(!cleanIsolationPage())return
        // Codex review B5 (5): absence is proved only by a read that reached ANA's own list end with nothing loading.
        val exhausted=engine.participatingExhausted
        for(row in rows){
            val a=SubmittedUnknownIsolation.binding(row)?:continue
            // Codex review B4/B5 (5): a 参加中 node of this title with an unreadable date, or one shared by several required
            // records, proves neither presence nor absence: the row stays UNKNOWN, never replayed. Once its ad has left
            // (the same safety gate as an isolation), it is held aside for the day in this process so that independent
            // cards continue; nothing is written as found or absent.
            if(row.optString("key") in engine.participatingAmbiguous){
                evidence(run,"submitted_unknown_participating_ambiguous",row.toString())
                if(SubmittedUnknownIsolationPolicy.mayIsolate(a,date,true,cleanIsolationPage(),android.os.SystemClock.elapsedRealtime()-start,
                        OfficialAdStore.attempts(svc,date).any{!it.terminal})){
                    // Codex review A5: a stop is a stop, never a set-aside.
                    if(!AutoAccessibilityService.stopRequested)ResumeSetAsideMemory.add(date,row.getString("key"))
                    evidence(run,"submitted_unknown_ambiguous_held_unknown_never_replay",row.toString())
                }
                continue
            }
            val matches=official.count{it.key==row.optString("key")&&it.meters==row.optInt("meters")&&it.title==row.optString("title")}
            val ads=row.getJSONArray("ads");val last=ads.getJSONObject(ads.length()-1)
            // Codex review B3: zero matches prove absence only for a title the 参加中 reading can place; else it stays UNKNOWN.
            val absent=matches==0&&exhausted&&ParticipatingKeyPolicy.mayProveAbsent(row.optString("title"))&&SubmittedUnknownIsolationPolicy.mayIsolateAbsent(a,date,last.optBoolean("initialJoin"),last.optString("reason"),cleanIsolationPage(),
                android.os.SystemClock.elapsedRealtime()-start,OfficialAdStore.attempts(svc,date).any{!it.terminal})
            if(absent||SubmittedUnknownIsolationPolicy.mayIsolate(a,date,matches==1,cleanIsolationPage(),
                android.os.SystemClock.elapsedRealtime()-start,OfficialAdStore.attempts(svc,date).any{!it.terminal})){
                evidence(run,"submitted_unknown_isolation_before",row.toString())
                check(SubmittedUnknownIsolation.save(svc,date,row,if(absent)SubmittedUnknownIsolationPolicy.KIND_ABSENT else SubmittedUnknownIsolationPolicy.KIND){
                    // Codex review B10: this check runs inside the ledger transaction: read the daily journal without the
                    // OfficialAdStore monitor (that store takes its monitor, then the ledger: the reverse order).
                    TokyoDate.of()==date&&cleanIsolationPage()&&AccountSafety.authorize(svc,"submitted_unknown_isolation_commit")&&
                        OfficialAdStore.attemptsInLedger(svc,date).none{!it.terminal}
                }){"isolation_identity_or_page_changed"}
                evidence(run,"submitted_unknown_isolated_never_replay",row.toString())
            }
        }
    }
    /**
     * 11/18 05:59: the timed-out ad was gone but ANA was left on that task's own detail sheet, so the read-only isolation
     * was skipped and every retry stopped with "unconfirmed_challenge_requires_evidence_review" until a person restarted
     * from the launcher at 07:02 — which closed the sheet and isolated the same row. This does exactly that: close ANA's own
     * detail sheet with its × (no ad window, no open daily ad), wait for the clean list page, then the same read-only
     * participation audit and isolation. Nothing is confirmed, credited or replayed.
     */
    private suspend fun setAsideAfterStaleDetail(engine:AutomationEngine,runId:String,date:String,row:JSONObject):Boolean {
        ui.refreshCache()
        if(TokyoDate.of()!=date||blocked()||AutoAccessibilityService.stopRequested||ui.currentPackage()!=pkg||
            AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)||closeDriver.isRecoverableSurface()||
            OfficialAdStore.attempts(svc,date).any{!it.terminal}||SubmittedUnknownIsolation.binding(row)==null||
            !AccountSafety.authorize(svc,"stale_detail_isolation"))return false
        if(!cleanIsolationPage()){
            val ids=nodes().mapNotNull{it.viewIdResourceName?.substringAfterLast('/')}.toSet()
            if(!HomeNavigationPolicy.nativeDetail(ui.currentPackage(),labels(),ids))return false
            val close=byId("close")?:return false
            evidence(runId,"stale_detail_close_before_isolation",row.toString())
            if(!tap(close))return false
            val until=android.os.SystemClock.elapsedRealtime()+8_000
            while(!cleanIsolationPage()&&android.os.SystemClock.elapsedRealtime()<until&&!blocked()&&!AutoAccessibilityService.stopRequested){delay(250);ui.refreshCache()}
            if(!cleanIsolationPage())return false
        }
        isolateSubmittedUnknowns(engine,runId,date,listOf(row))
        val fresh=ChallengeStore.find(svc,date,row.getString("key"))?:return false
        val done=PendingInitialJoinStore.isolated(fresh,date)
        Logger.i("CHBOOST","run=$runId stale_detail_isolation key=${row.optString("key")} isolated=$done")
        return done
    }
    /** Last evening's reservations without a receipt: the same read-only 参加中 audit decides whether ANA has them. */
    suspend fun auditUnconfirmedReservations(run:String,date:String) {
        fun open():List<JSONObject>{val a=ChallengeStore.rows(svc,date);return (0 until a.length()).map{a.getJSONObject(it)}.filter{
            ReserveDay.handedOver(it,date)&&!it.optBoolean("joined")&&ReserveHandoverMax.verified(it,date)==null&&
                !PendingInitialJoinStore.isolated(it,date)&&
                TravelSelection.enabled(svc,Cat.ofName(it.optString("cat"))?:return@filter false)}}
        val rows=open();if(rows.isEmpty())return
        isolateSubmittedUnknowns(AutomationEngine(svc,Prefs.loadBlocking(svc)),run,date,rows)
        Logger.i("RESERVE","run=$run unconfirmed_reservations=${rows.size} still_unknown=${open().size}")
    }
    /** Read-only participation audit + existing metadata isolation; never joins or starts a Boost. */
    suspend fun isolateForIndependentDaily(run:String,date:String):Boolean {
        if(TokyoDate.of()!=date||blocked()||AutoAccessibilityService.stopRequested||
            OfficialAdStore.attempts(svc,date).any{!it.terminal})return false
        if(ui.currentPackage()!=pkg&&!AdTaskReturn.restoreOrRelaunchIfGone(svc,date,run))return false
        val until=android.os.SystemClock.elapsedRealtime()+8_000
        while(!cleanIsolationPage()&&android.os.SystemClock.elapsedRealtime()<until&&
            TokyoDate.of()==date&&!blocked()&&!AutoAccessibilityService.stopRequested){delay(250);ui.refreshCache()}
        ui.refreshCache()
        if(!cleanIsolationPage()||!AccountSafety.authorize(svc,"independent_daily_isolation"))return false
        val pending=ChallengeStore.pendingRows(svc,date).filter{ChallengeStore.navigationBlockingAd(it)&&!PendingInitialJoinStore.isolated(it,date)}
        isolateSubmittedUnknowns(AutomationEngine(svc,Prefs.loadBlocking(svc)),run,date,pending)
        ui.refreshCache()
        return TokyoDate.of()==date&&cleanIsolationPage()&&!ChallengeStore.blocksIndependentNavigation(svc,date)&&
            OfficialAdStore.attempts(svc,date).none{!it.terminal}
    }

    private fun initialBaselineProof(row: JSONObject, ad: JSONObject): Pair<Int, List<Int>>? {
        if (ad.optBoolean("adDepartureObserved") && ad.optInt("expectedJoinReward") > 0 && ad.optJSONArray("initialBoostSteps")?.length() == 5) {
            val steps = ad.getJSONArray("initialBoostSteps")
            return ad.getInt("expectedJoinReward") to (0 until steps.length()).map { steps.getInt(it) }
        }
        val prefix = "challenge_" + ad.getString("runId") + "_" + row.getString("cat") + "_" + ad.getInt("index") + "_"
        val files = EvidenceFiles.withPrefix(svc, prefix) ?: return null
        val started = ad.getLong("startedAt")
        val finished = ad.optLong("finishedAt", Long.MAX_VALUE)
        fun stamp(file: java.io.File) = file.name.substringAfterLast('_').substringBefore('.').toLongOrNull() ?: -1L
        val departed = ad.optBoolean("adDepartureObserved") || files.any {
            it.name.startsWith(prefix + "AD_PLAYING_") && it.extension == "txt" && stamp(it) in started..finished
        }
        if (!departed) return null
        for (file in files.filter { it.name.startsWith(prefix + "start_") && it.extension == "txt" && stamp(it) in started..finished }) {
            val text = file.readText()
            val saved = runCatching { JSONObject(text.lineSequence().first()) }.getOrNull() ?: continue
            if (saved.optString("key") != row.getString("key") || saved.optString("date") != row.getString("date")) continue
            val savedAds = saved.optJSONArray("ads") ?: continue
            if (savedAds.length() != 1 || savedAds.getJSONObject(0).optLong("startedAt") != started) continue
            val lines = text.lineSequence().toList()
            if (lines.none { it.contains("id=" + pkg + ":id/text_name ") && it.endsWith("label=" + row.getString("title")) } ||
                lines.none { it.contains("id=" + pkg + ":id/text_date ") && it.endsWith("label=" + row.getString("date").replace('-', '/')) }) continue
            val pointLine = lines.singleOrNull { it.contains("id=" + pkg + ":id/button_join_boost_point_text ") } ?: continue
            val reward = pointLine.substringAfterLast("label=").removeSuffix("pt").replace(",", "").toIntOrNull() ?: continue
            val steps = lines.filter { it.contains("id=" + pkg + ":id/point ") }.mapNotNull { it.substringAfterLast("label=").takeIf { x -> x.startsWith("+") }?.drop(1)?.toIntOrNull() }
            if (steps.size == 5) return reward to steps
        }
        return null
    }

    /** ANA's own detail of this title and day at 5/5, as window and reward; [attendance] reads the 参加日 line the caller expects. */
    private fun maxDetailFrame(cardTitle: String, date: String, attendance: (String?) -> String?): Pair<Int, Int>? {
        ui.refreshCache()
        val window = svc.rootInActiveWindow?.takeIf { it.packageName?.toString() == pkg }?.windowId ?: return null
        val ns = nodes().filter { it.isVisibleToUser && it.windowId == window }
        fun field(id: String) = ns.singleOrNull { it.viewIdResourceName == "$pkg:id/$id" }?.let { ui.label(it) }
        val title = field("text_name")
        val deadline = field("text_date")
        if (!ReserveHandover.detailOf(ns.mapNotNull { it.viewIdResourceName }.toSet(), ns.map { ui.label(it) },
                title, deadline, cardTitle, date)) return null
        val reward = field("text_point_value")?.replace(",", "")?.toIntOrNull() ?: return null
        return (window to reward).takeIf { ChallengeDetailReceipt.maxMatches(cardTitle,date,title,deadline,
            attendance(field("text_attended")),field("boost_count_text"),reward) }
    }

    /** User 12/24: today's set-aside cards read once from ANA's 参加中 list ([SetAsideReviewPolicy]); starts and resumes nothing. */
    suspend fun reviewSetAside(run: String, date: String) {
        val keys = todayRows(date).filter { SetAsideReviewPolicy.due(it, date) &&
            Cat.ofName(it.optString("cat"))?.let { c -> TravelSelection.enabled(svc, c) } == true }.map { it.getString("key") }.toSet()
        if (keys.isEmpty()) return
        fun live() = !AutoAccessibilityService.stopRequested && !blocked() && TokyoDate.of() == date &&
            AutoAccessibilityService.currentRunId == run && ReserveDay.active == null &&
            AccountSafetyStore.pending(svc) == null && !LimitedVideoHold.active(svc, date)
        val open = when {
            !live() -> "not_live"
            ChallengeStore.blocksIndependentNavigation(svc, date) -> "travel_viewing_open"
            DailyViewingStore.couldBeInFlight(svc, date) || OfficialAdStore.attempts(svc, date).any { !it.terminal } -> "daily_ad_open"
            MaxBoostCoordinator.hasPending(svc, date) || MaxBoostCoordinator.visible(svc) -> "max_dialog_open"
            closeDriver.isRecoverableSurface() || resumeCaptionPresent() -> "ad_or_resume_prompt"
            else -> null
        }
        if (open != null) { Logger.i("ASIDE", "run=$run cards=${keys.size} skipped=$open"); return }
        if (ui.currentPackage() != pkg && !ui.launchApp(pkg)) return
        val until = android.os.SystemClock.elapsedRealtime() + 8_000
        while (live() && !cleanIsolationPage() && android.os.SystemClock.elapsedRealtime() < until) { delay(250); ui.refreshCache() }
        if (!live() || !cleanIsolationPage() || resumeCaptionPresent() || !AccountSafety.authorize(svc, "set_aside_review")) {
            Logger.i("ASIDE", "run=$run cards=${keys.size} skipped=page_not_clean"); return
        }
        suspend fun review(card: ChallengeCard) {
            fun frame() = maxDetailFrame(card.title, date) { it }
            val first = frame() ?: return
            var seen: OfficialChallengeIdentity? = null
            for (attempt in 1..4) {
                delay(if (attempt == 1) 850L else 1250L)
                if (!live() || frame() != first) return
                seen = ui.officialChallengeIdentity()
                if (seen != null) break
            }
            val identity = seen ?: return
            if (frame() != first) return
            // A stop takes the same lock, so it never lands between this check and the write.
            val saved = ReliableLedger.updateChallenge(svc, date, card.key) { row ->
                row.takeIf { live() && SetAsideReviewPolicy.settleMax(it, date, identity, first.second, run, System.currentTimeMillis()) }
            }
            Logger.i("ASIDE", "run=$run official_max settled=${saved != null} key=${card.key} mission=${identity.missionId} reward=${first.second}")
        }
        val counts = mutableMapOf<String, MutableSet<String>>()
        val engine = AutomationEngine(svc, Prefs.loadBlocking(svc))
        engine.auditParticipating(run + "_set_aside", keys, { key, label -> counts.getOrPut(key) { linkedSetOf() }.add(label) }) { review(it) }
        for (key in keys) {
            val row = ChallengeStore.find(svc, date, key) ?: continue
            if (!SetAsideReviewPolicy.due(row, date)) continue
            val count = SetAsideReviewPolicy.soleCount(counts[key]).takeIf { key !in engine.participatingAmbiguous }
            val noted = count != null && ReliableLedger.updateChallenge(svc, date, key) { current ->
                current.takeIf { live() && SetAsideReviewPolicy.note(it, date, count, run, System.currentTimeMillis()) } } != null
            Logger.i("ASIDE", "run=$run official_count key=$key shown=${counts[key].orEmpty()} recorded_boost=${row.optInt("boost")} noted=$noted")
        }
    }

    suspend fun reviewHandoverMax(run: String, date: String, pending: List<JSONObject>) {
        val keys = pending.map { it.getString("key") }.toMutableSet()
        val maxReadThisRun=linkedSetOf<String>()
        fun live() = !AutoAccessibilityService.stopRequested && !blocked() && TokyoDate.of() == date &&
            AutoAccessibilityService.currentRunId == run && ReserveDay.active == null &&
            AccountSafetyStore.pending(svc) == null && !LimitedVideoHold.active(svc, date)
        fun frame(card: ChallengeCard) = maxDetailFrame(card.title, date) { a ->
            a?.takeIf { it.endsWith(ReserveHandoverMax.ATTENDANCE_SUFFIX) }?.removeSuffix(ReserveHandoverMax.ATTENDANCE_SUFFIX) }
        suspend fun review(card: ChallengeCard): Boolean {
            val first = frame(card) ?: return false
            var observed: OfficialChallengeIdentity? = null
            for (attempt in 1..4) {
                delay(if (attempt == 1) 850L else 1250L)
                if (!live() || frame(card) != first) return false
                observed = ui.officialChallengeIdentity()
                Logger.i("RESERVE","run=$run handover_identity_read key=${card.key} attempt=$attempt available=${observed!=null}")
                if (observed != null) break
            }
            val identity = observed ?: return false
            if (!live() || frame(card) != first) return false
            val recorded = synchronized(ReliableLedger) {
                if (!live()) return@synchronized false
                val row = ReliableLedger.challenge(svc, date, card.key) ?: return@synchronized false
                if (HomeStatusPolicy.handoverSettled(row,date)&&
                    !ReserveHandoverMax.needsOwnerRoute(row,date,MaxBoostCompletionStore.phase(svc,date,card.key)))
                    return@synchronized false
                val proof = ReserveHandoverMax.observation(row,date,identity,first.second,System.currentTimeMillis()) ?: return@synchronized false
                ReliableLedger.saveChallenge(svc, date, row.put(ReserveHandoverMax.FIELD, proof.put("runId", run)))
                true
            }
            if (recorded) {
                maxReadThisRun.add(card.key)
                Logger.i("RESERVE","run=$run handover_official_max date=$date key=${card.key} mission=${identity.missionId} reward=${first.second}")
            }
            return recorded
        }
        fun recordOwnerRoute() {
            ui.refreshCache()
            val returned=ui.foregroundNodes().filter{it.isVisibleToUser}
            if(live()&&cleanIsolationPage()&&ReserveHandover.listOrHome(returned.mapNotNull{it.viewIdResourceName}.toSet(),
                    returned.map{ui.label(it)})){
                for(key in maxReadThisRun){
                    ReliableLedger.updateChallenge(svc,date,key){row->
                        row.takeIf{live()&&ReserveHandoverMax.recordReturned(it,date,run,System.currentTimeMillis())}
                    }
                }
            }
        }
        ui.refreshCache()
        if (keys.isEmpty() || !live() || ui.currentPackage() != pkg) return
        val shown = nodes().singleOrNull { it.viewIdResourceName == "$pkg:id/text_name" }?.let { ui.label(it) }
        val opened = pending.singleOrNull { shown != null && Cards.sameListTitle(shown, it.optString("title")) }
            ?.let { row -> Cat.ofName(row.optString("cat"))?.let { cat ->
                ChallengeCard(cat, row.getString("title"), row.getInt("meters"), row.getString("title"))
            } }
        if (opened != null && frame(opened) != null) {
            Logger.i("RESERVE","run=$run handover_detail_already_open key=${opened.key}")
            if (!review(opened)) return
            keys.remove(opened.key)
            if (!live() || !ReserveHandover.leaveReservationDetail(svc, date, null)) return
            recordOwnerRoute()
            if(keys.isEmpty())return
        }
        val visible = nodes().filter { it.isVisibleToUser }
        if (!live() || !cleanIsolationPage() ||
            !ReserveHandover.listOrHome(visible.mapNotNull { it.viewIdResourceName }.toSet(), visible.map { ui.label(it) })) return
        AutomationEngine(svc, Prefs.loadBlocking(svc)).auditParticipating(run + "_handover", keys) { review(it) }
        recordOwnerRoute()
    }

    private fun observedJoinedMax(row: JSONObject): Int? {
        fun field(id: String) = byId(id)?.let { ui.label(it) }
        val reward = field("text_point_value")?.replace(",", "")?.toIntOrNull()
        return reward?.takeIf { ChallengeDetailReceipt.maxMatches(row.getString("title"), row.getString("date"),
            field("text_name"), field("text_date"), field("text_attended"), field("boost_count_text"), it) }
    }
    private suspend fun reconcileJoinedMax(runId: String, date: String, row: JSONObject): Boolean {
        if (AutoAccessibilityService.stopRequested || TokyoDate.of() != date) return false
        val reward = observedJoinedMax(row) ?: return false
        delay(1500); check(observedJoinedMax(row) == reward) { "official_joined_detail_not_stable" }
        evidence(runId, "official_joined_max_before", row.toString())
        row.put("officialObservedBoost", 5).put("officialObservedReward", reward)
            .put("officialObservedAt", System.currentTimeMillis()).put("officialObservationRunId", runId)
            .put("boost", 5).put("offeredReward", reward).put("state", "BOOST_MAX_OBSERVED")
            .put("automationHistoryComplete", false).put("observationSource", "native_joined_detail_exact_title_date_attendance_boost5")
        // Preserve every pending/unknown ad: task state does not identify individual ad receipts.
        row.remove("error")
        ChallengeStore.save(svc, date, row)
        evidence(runId, "official_joined_max_after", row.toString())
        return true
    }
    private fun boundNativeIdentity(row:JSONObject):Boolean {
        ui.refreshCache();val root=svc.rootInActiveWindow?:return false
        if(root.packageName?.toString()!=pkg||AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)||
            svc.windows.none{it.id==root.windowId&&(it.isActive||it.isFocused)})return false
        val observed=nodes().filter{it.windowId==root.windowId}
        fun field(id:String)=observed.filter{it.viewIdResourceName=="$pkg:id/$id"}.singleOrNull()?.let{ui.label(it)}
        return ChallengeDetailReceipt.identityMatches(row.getString("title"),row.getString("date"),
            field("text_name"),field("text_date"),field("text_attended"))
    }
    private fun blocked(): Boolean = !AutoAccessibilityService.isConnected() ||
        (svc.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager).isKeyguardLocked
    private suspend fun tap(n: AccessibilityNodeInfo): Boolean {
        if (!n.refresh() || !n.isVisibleToUser || !n.isEnabled) return false
        val r = Rect(); n.getBoundsInScreen(r)
        return r.width() > 0 && r.height() > 0 && ui.tap(r.centerX(), r.centerY())
    }
    private suspend fun evidence(runId: String, tag: String, description: String = "") {
        val name = "challenge_${runId}_${tag}_${System.currentTimeMillis()}"
        val detail = ui.foregroundNodes().joinToString("\n") {
            val r = Rect(); it.getBoundsInScreen(r)
            "${it.className} id=${it.viewIdResourceName} visible=${it.isVisibleToUser} enabled=${it.isEnabled} clickable=${it.isClickable} bounds=$r label=${ui.label(it).take(500)}"
        }
        Evidence.write(svc, "$name.txt", "$description\nJST=${TokyoDate.time()}\n${ui.dump()}\nNODE_DETAILS\n$detail")
        Evidence.capture(svc,ui,"$name.png")
        // The evidence file keeps the whole row; the log keeps what monitoring reads. The full JSON on every Boost step was
        // 76 of the log's 92 MB (11/01–12/19).
        Logger.i("CHBOOST", "run=$runId $tag ${ChallengeLogLine.of(description)}")
    }

    /** Per-card binding is established before the first ad; anonymous dialogs are never adopted after restart. */
    private suspend fun watch(runId: String, date: String, row: JSONObject, button: AccessibilityNodeInfo?, initial: Boolean,
        recovering: JSONObject? = null, reservedContinuation:Boolean=false): Boolean {
        val ads = row.getJSONArray("ads")
        val previous = if (initial) 0 else row.getInt("boost") + 1
        val rewardBefore = if (initial) null else recovering?.getInt("offeredBefore") ?: ChallengeSignals.offeredReward(labels())
        val steps = if (initial) emptyList() else ChallengeSignals.increments(labels())
        if (!initial) check(rewardBefore != null && (recovering != null || steps.size == 5)) { "official_reward_baseline_missing" }
        val expectedReward = if (initial) null else recovering?.getInt("expectedOfferedAfter") ?: (rewardBefore!! + steps[previous - 1])
        val a = recovering ?: JSONObject().put("runId", runId).put("index", ads.length() + 1).put("initialJoin", initial)
            .put("startedAt", System.currentTimeMillis()).put("state", "AD_OPENING").put("confirmed", false).put("dispatchPhase","RESERVED")
            .put("offeredBefore", rewardBefore ?: JSONObject.NULL).put("expectedOfferedAfter", expectedReward ?: JSONObject.NULL)
        if (!initial && recovering == null) a.put("boostSteps", JSONArray(steps))
        if (initial && recovering == null) {
            val point = byId("button_join_boost_point_text")?.let { ui.label(it).removeSuffix("pt").replace(",", "").toIntOrNull() }
                ?: error("initial_ad_join_reward_baseline_missing")
            val initialSteps = ChallengeSignals.increments(labels())
            check(initialSteps.size == 5) { "initial_boost_table_missing" }
            a.put("expectedJoinReward", point).put("initialBoostSteps", JSONArray(initialSteps))
        }
        if(recovering==null){
            val official=ui.officialChallengeIdentity()?:error("official_challenge_identity_unavailable_before_dispatch")
            val observedAt=System.currentTimeMillis()
            if(initial){
                check(byId("text_name")?.let{Cards.sameListTitle(ui.label(it),row.optString("title"))}==true&&
                    ReserveDay.detailDate(byId("text_date")?.let{ui.label(it)},labels(),date)&&byId("text_attended")==null&&
                    joinKeyMatches(date)){"official_unjoined_detail_identity_changed"}
            }else{
                val prior=ads.optJSONObject(ads.length()-1)
                val receipt=prior?.optJSONObject("officialReceiptIdentity")?:prior?.optJSONObject("officialBinding")?.takeIf{
                    !prior.optBoolean("initialJoin")&&(prior.optBoolean("confirmed")||prior.optBoolean("officialNoGain"))}
                check((receipt!=null&&receipt.optLong("missionId")==official.missionId&&receipt.optLong("participationId")==official.participationId)||
                    (receipt==null&&boundNativeIdentity(row))){"official_boost_participation_not_established"}
            }
            // Capture and durable reservation precede every UI dispatch fence; never backfill an old attempt.
            a.put("startedAt",System.currentTimeMillis()).put("officialBinding",OfficialChallengeBinding.reserve(official,date,row.getString("key"),runId,
                a.getInt("index"),a.getLong("startedAt"),AutoAccessibilityService.currentRunId?:runId,if(initial)0 else previous-1,rewardBefore,initial,observedAt).put("anaVersionCode",svc.packageManager.getPackageInfo(pkg,0).longVersionCode))
        }else if(reservedContinuation){
            val currentOfficial=ui.officialChallengeIdentity()
            check(OfficialChallengeBinding.valid(row,a)&&currentOfficial!=null&&currentOfficial.participationId==null&&
                currentOfficial.missionId==a.getJSONObject("officialBinding").getLong("missionId")){"reserved_initial_official_identity_missing_no_dispatch"}
        }
        closeDriver.beginFlow(recovering?.optBoolean("storeSheetObserved") ?: false)
        // R5b review 4/5: a reservation re-verifies its key completely (23:23, ANA's ids, the page, the one control) BEFORE
        // any attempt is written; when that fails nothing is recorded, so the card stays free for its own day.
        val freshKey=if(recovering==null&&ReserveDay.reserving(date))reserveFreshKey(date,row,a,initial,previous,rewardBefore)?:run{
            Logger.i("CHBOOST","run=$runId reserve_key_not_reverified_nothing_written initial=$initial");return false} else null
        if (recovering == null) {
            val cat=Cat.ofName(row.optString("cat"))?:error("category_missing")
            val accepted=TravelSelection.reserve(svc,cat){check(ads.length()<startLimit(row)){"per_task_ad_limit"};ads.put(a);row.put("state","AD_OPENING");ChallengeStore.save(svc,date,row);true}
            if(accepted!=true){TravelSelection.audit(svc,date,runId,cat);return false}
        }
        else {
            val reserved=reservedContinuation&&PendingInitialJoinStore.binding(row)?.let{
                PendingInitialJoinPolicy.mayDispatchReserved(it,date,nativeUnjoined(row))}==true
            check(!a.getBoolean("confirmed") && a.getInt("index") == ads.length() && (reserved||closeDriver.isRecoverableSurface())) { "existing_ad_not_observed" }
            a.put("previousFailure", a.optString("reason")).put("recoveryRunId", runId).put("resumedAt", System.currentTimeMillis())
            val history = a.optJSONArray("recoveries") ?: JSONArray().also { a.put("recoveries", it) }
            history.put(JSONObject().put("runId", runId).put("resumedAt", System.currentTimeMillis()).put("previousReason", a.optString("reason")))
        }
        active = a; activeRow = row
        row.put("state", "AD_OPENING")
        ChallengeStore.save(svc, date, row) // reservation before dispatch
        RunForegroundService.start(svc,(Cat.ofName(row.optString("cat"))?.title?:"出行任务")+" · "+(if(initial)"观看接取广告" else "Boost第"+previous+"次"))
        evidence(runId, "${row.getString("cat")}_${a.getInt("index")}_${if (recovering == null) "start" else "recover_existing"}", row.toString())
        var closeNode: AccessibilityNodeInfo? = null
        val evidenceAttempt = row.getString("cat")+"_"+a.getInt("index")
        val incident = FaultStore.recoveryId(a.getString("runId"),"challenge",evidenceAttempt)
        var savedCloseScene = false
        val port = object : AdInteractionPort {
            override fun now() = android.os.SystemClock.elapsedRealtime()
            override fun stopped() = AutoAccessibilityService.stopRequested || !ReserveDay.live(date)
            override fun stopReason() = if (!ReserveDay.live(date)) (if(ReserveDay.reserving(date))"tomorrow_reserve_window_closed" else "phone_jst_date_changed") else "user_stopped"
            override suspend fun frame(): AdFrame {
                if(!AccountSafety.authorize(svc,"challenge_ad"))return AdFrame(ui.currentPackage()==pkg,false,manualRequired=true)
                closeDriver.restoreAdAfterStore()
                val ls = labels()
                val next = ChallengeSignals.nextBoost(ls)
                val offered = ChallengeSignals.offeredReward(ls)
                // Initial receipt must explicitly say joined. Boost receipts must advance exactly one ordinal.
                val confirmedSerial = if (initial && InitialJoinReceiptPolicy.matches(a.optInt("expectedJoinReward"),
                    (0 until a.getJSONArray("initialBoostSteps").length()).map{a.getJSONArray("initialBoostSteps").getInt(it)},ls,ReserveDay.reserving(date))) 1
                    else if (!initial && offered == expectedReward &&
                        (next == previous + 1 || previous == 5 && next == null)) previous + 1 else null
                if(confirmedSerial==previous+1)return AdFrame(true,true,confirmedSerial,true)
                closeNode = closeDriver.identifyClose()
                // R5b review: no canvas probe touch during a reservation; an ad that needs it ends UNCONFIRMED (pass stops).
                if (closeNode == null && !ReserveDay.reserving(date) && closeDriver.revealIfNeeded()) closeNode = closeDriver.identifyClose()
                if (closeDriver.observedStoreOverlay && !a.optBoolean("storeSheetObserved")) {
                    a.put("storeSheetObserved", true); ChallengeStore.save(svc, date, row)
                }
                if (closeDriver.returnedViaPangleLauncher && !a.optBoolean("pangleReplayReturnObserved")) {
                    a.put("pangleReplayReturnObserved", true); ChallengeStore.save(svc, date, row)
                }
                val ad = ui.currentPackage() == pkg && (closeDriver.isAdSurface() ||
                    nodes().any { AdSignals.part(listOf(ui.label(it))) != null || ui.label(it).contains("Skip Ad") })
                val returned = ui.currentPackage() == pkg && !ad && (ChallengeSignals.dialog(ls) || confirmedSerial != null)
                return AdFrame(ui.currentPackage() == pkg, returned, confirmedSerial, confirmedSerial == previous + 1,
                    closeNode != null, error = AdSignals.error(ls), blocked = blocked(), adSurface = ad,
                    part = AdSignals.part(ls), storeOverlay = closeDriver.observedStoreOverlay,
                    advanceControl=closeDriver.observedAdvanceControl,cornerAdvance=closeDriver.observedCornerAdvance,
                    animatedPlayable=ad&&closeDriver.isAnimatedVideoPlayable(),
                    closeControl=closeNode?.let{n->Rect().let{r->n.getBoundsInScreen(r);AdCloseControl(n.windowId,r.left,r.top,r.right,r.bottom)}},
                    verifiedFyberCorner=closeDriver.verifiedFyberCorner!=null)
            }
            override suspend fun close(): Boolean {
                val n = closeNode ?: return false
                if (ChallengeSignals.dialog(labels())) return false
                if (!savedCloseScene && System.currentTimeMillis() - a.getLong("startedAt") >= 95_000L) {
                    savedCloseScene = true
                    val window = n.windowId
                    FaultStore.beforeRecovery(svc,runId,"challenge",evidenceAttempt,incident,"ad_close")
                    ui.refreshCache()
                    if (stopped() || ui.root()?.windowId != window || ChallengeSignals.dialog(labels()) || !n.refresh()) return false
                }
                val r = closeDriver.controlBounds(n) ?: return false
                val fyberCorner=closeDriver.verifiedFyberCorner
                if(fyberCorner!=null&&(ui.currentPackage()!=pkg||ui.root()?.windowId!=fyberCorner.window||
                    fyberCorner!=AdCloseControl(n.windowId,r.left,r.top,r.right,r.bottom)))return false
                Logger.i("CHCLOSE", "run=$runId store=${closeDriver.observedStoreOverlay} bounds=$r")
                val sent=if (closeDriver.observedTapOnly) ui.tap(r.centerX(), r.centerY()) else ui.click(n)
                if(fyberCorner!=null)Logger.i("CHCLOSE","run=$runId fyber_corner_gesture_completed=$sent bounds=$r")
                return sent
            }
            override suspend fun receiptObserved(frame:AdFrame,before:Int) {
                check(frame.anaForeground&&frame.receipt&&frame.watched==before+1&&ReserveDay.live(date)){"receipt_identity_not_verified"}
                val current=ChallengeStore.find(svc,date,row.getString("key"))?:error("receipt_identity_missing")
                val persisted=current.getJSONArray("ads").getJSONObject(current.getJSONArray("ads").length()-1)
                check(persisted.getString("runId")==a.getString("runId")&&persisted.getInt("index")==a.getInt("index")&&persisted.getLong("startedAt")==a.getLong("startedAt")){"receipt_attempt_changed"}
                var official=ui.officialChallengeIdentity()
                if(official==null){
                    // SDK exit can replace the native Window while the bounded diagnostic is read.
                    // Retry observation once, never retry dispatch or accept a different positive identity.
                    delay(500);ui.refreshCache()
                    check(closeDriver.isNativeChallengeReceipt()){"native_receipt_disappeared_during_identity_read"}
                    official=ui.officialChallengeIdentity()
                }
                check(OfficialChallengeBinding.matches(row,persisted,official)){"official_receipt_participation_mismatch"}
                fun receiptShown(freshLabels:List<String>)=!closeDriver.isAdSurface()&&(if(initial)InitialJoinReceiptPolicy.matches(a.getInt("expectedJoinReward"),
                    (0 until a.getJSONArray("initialBoostSteps").length()).map{a.getJSONArray("initialBoostSteps").getInt(it)},freshLabels,ReserveDay.reserving(date))
                    else ChallengeSignals.offeredReward(freshLabels)==expectedReward&&
                        (ChallengeSignals.nextBoost(freshLabels)==previous+1||previous==5&&ChallengeSignals.nextBoost(freshLabels)==null&&
                            // R5b review B3: for a reservation the 5th needs ANA's own max copy, not just a missing next ordinal.
                            (!(ReserveDay.reserving(date)||ReserveDay.handedOver(row,date))||MaxBoostDialogPolicy.hasCopy(freshLabels))))
                // 12/26 12:27:39: one read taken while the ad window was still leaving failed here, although ANA's receipt stayed on
                // screen. Observation only, bounded: the same strict check is read again, then the identity once more.
                var reads=1
                while(!receiptShown(labels())){
                    check(reads++<8&&!stopped()){"official_receipt_progress_changed_during_identity_read"}
                    delay(500);ui.refreshCache()
                }
                if(reads>1){
                    official=ui.officialChallengeIdentity()
                    check(OfficialChallengeBinding.matches(row,persisted,official)&&receiptShown(labels())){"official_receipt_participation_mismatch"}
                    Logger.i("CHBOOST","run=$runId receipt_settled reads=$reads")
                }
                // R5b review 3: the identity read may cross 23:30; nothing is written for a reservation outside its window.
                check(ReserveDay.live(date)){"receipt_after_reserve_window"}
                a.put("officialReceiptIdentity",JSONObject().put("missionId",official!!.missionId).put("participationId",official.participationId)
                    .put("observedAt",System.currentTimeMillis()).put("source",OfficialChallengeBinding.SOURCE))
                a.put("previousFailure",a.optString("reason")).put("confirmed",true).put("state",AdState.REWARD_CONFIRMED.name)
                    .put("receiptObservedAt",System.currentTimeMillis()).put("finishedAt",System.currentTimeMillis())
                    .put("afterSerial",before+1).put("offeredAfter",if(initial)a.getInt("expectedJoinReward") else expectedReward).put("reason","")
                row.put("joined",true).put("boost",if(initial)0 else previous).put("state","JOINED")
                    .put("offeredReward",a.getInt("offeredAfter")).put("rewardMeaning","offered_on_real_challenge_completion_not_account_credit")
                row.remove("error")
                ChallengeStore.save(svc,date,row) // Single FULL transaction: task and original ad confirmation commit together.
            }
            override suspend fun dismissReceipt() {} // preserve official Boost panel for the next verified action
            override suspend fun state(state: AdState) {
                if (state == AdState.AD_PLAYING) a.put("adDepartureObserved", true)
                if(!a.optBoolean("confirmed"))a.put("state", state.name)
                ChallengeStore.save(svc, date, row)
                if (state == AdState.AD_CLOSE_AVAILABLE && closeDriver.recentlyRevealed) {
                    Logger.i("CHBOOST", "run=$runId ephemeral_close_available_after_single_tap")
                } else evidence(runId, "${row.getString("cat")}_${a.getInt("index")}_${state.name}")
            }
            override suspend fun progress(part: AdPart) {
                evidence(runId, "${row.getString("cat")}_${a.getInt("index")}_part_${part.current}")
            }
            override suspend fun diagnostic(reason:String){FaultStore.capture(svc,runId,"challenge",reason,row.getString("cat")+"_"+a.getInt("index"))}
            // 11/19 (Gemini review G): the same evidence the outer restart already accepts. Canvas sample when the shape is
            // known, otherwise the node-tree digest, so AppLovin playables get their frozen proof inside this attempt.
            override suspend fun stallProgressKey()=(if(closeDriver.isStallReviewSurface())closeDriver.stallProgressKey() else null)?:closeDriver.stallTreeKey()
            override suspend fun stallBack(animated:Boolean):Boolean {
                // 12/06 (user): the reservation pass uses today's approved single Back too (R5b review 2's refusal removed after
                // a playable stuck the whole evening); every guard below is unchanged and the result is never a receipt.
                ui.refreshCache()
                val window=ui.root()?.windowId ?: return false
                if (!stopped() && ui.currentPackage()==pkg && AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity) && !a.has("stallBackRequestedAt")) {
                    FaultStore.beforeRecovery(svc,runId,"challenge",evidenceAttempt,incident,"single_back")
                    ui.refreshCache()
                    if (ui.root()?.windowId!=window) return false
                }
                // Review H14-N2/I2 + R2: every refusal is named once; the animated shape is read again on this fresh tree and
                // the persisted request is checked before anything is written or sent.
                val refused=OpaqueRecoveryPolicy.stallBackRefusal(stopped(),blocked(),a.optBoolean("confirmed"),ui.currentPackage()==pkg,
                    AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity),a.has("stallBackRequestedAt"),animated,
                    !animated||closeDriver.isAnimatedVideoPlayable()){AccountSafety.authorize(svc,"stall_single_back")}
                if(refused!=null){Logger.i("CHBOOST","stall_back_refused reason=$refused animated=$animated");return false}
                // Persist the one request before the gesture, so a process death can never grant a second Back.
                a.put("stallBackRequestedAt",System.currentTimeMillis()).put("stallBackActivity",AutoAccessibilityService.foregroundActivity.take(120))
                if(animated)a.put("stallBackTrigger","animated_video_playable_65s")
                ChallengeStore.save(svc,date,row)
                evidence(runId,"${row.getString("cat")}_${a.getInt("index")}_stall_single_back",
                    (if(animated)"animated AppLovin playable, 65s played, no ad close/store/receipt in the deciding frame" else "verified no progress 30s")+"; one system Back; returning is never a receipt")
                val sent=ui.back()
                FaultStore.recoveryEvent(runId,incident,"single_back",if(sent)"sent" else "not_sent")
                return sent
            }
            override suspend fun stallReviewed(quietMs:Long,key:String){
                check(!stopped()&&!blocked()&&!a.optBoolean("confirmed")){"stall_review_binding_changed"}
                a.put("stallReview",JSONObject().put("controllerRun",runId).put("quietMs",quietMs)
                    .put("finishedAt",System.currentTimeMillis()).put("frameKey",key.take(512)))
                ChallengeStore.save(svc,date,row)
            }
        }
        val dispatchRequired=recovering==null||reservedContinuation
        val dispatched=if(dispatchRequired&&button!=null&&!blocked()&&!AutoAccessibilityService.stopRequested&&ReserveDay.live(date)){
            // Persist before the gesture: a process death after this fence is never treated as unsubmitted.
            AdDispatchProtocol.dispatch({phase->
                a.put("dispatchPhase",phase).put(if(phase=="ARMED")"dispatchArmedAt" else "dispatchCompletedAt",System.currentTimeMillis())
                ChallengeStore.save(svc,date,row)
            },{!blocked()&&!AutoAccessibilityService.stopRequested&&ReserveDay.live(date)&&
                // R5b review 2/5: a reservation taps the control it re-verified just before writing, after cheap checks only.
                (if(ReserveDay.reserving(date))freshKey?.let{k->reserveTapKey(date,row,initial,previous,rewardBefore,k.windowId)?.let{tap(it)}}==true
                 else tap(button))})
        }else !dispatchRequired
        val result = try{if(!blocked()&&!AutoAccessibilityService.stopRequested&&ReserveDay.live(date)&&dispatched)
            AdInteraction(port).awaitReceipt(previous) else AdReceipt(AdState.UNCONFIRMED,reason="dispatch_interrupted")
        }finally{closeNode=null;closeDriver.releaseVisualCache()}
        // R5b review: a reservation counts only the receipt that passed [receiptObserved] (bound participation + fresh copy).
        val reserving=ReserveDay.reserving(date)
        val verified = a.optBoolean("confirmed") || !reserving && result.completed && result.reward && ChallengeSignals.verifiedAdvance(previous, result.after)
        if(!a.optBoolean("confirmed"))a.put("finishedAt",System.currentTimeMillis()).put("state",result.state.name)
            .put("confirmed",verified).put("reason",result.reason).put("afterSerial",result.after)
            .put("offeredAfter",ChallengeSignals.offeredReward(labels())?:JSONObject.NULL)
        if (verified) {
            row.put("joined", true).put("boost", if (initial) 0 else previous).put("state", "JOINED")
                .put("offeredReward", if(a.optBoolean("confirmed"))a.getInt("offeredAfter") else ChallengeSignals.offeredReward(labels()) ?: JSONObject.NULL)
                .put("rewardMeaning", "offered_on_real_challenge_completion_not_account_credit")
            row.remove("error")
        } else row.put("state", "UNCONFIRMED").put("error", result.reason)
        ChallengeStore.save(svc, date, row)
        active = null;activeRow=null
        if(!verified)FaultStore.capture(svc,runId,"challenge",result.reason,row.getString("cat")+"_"+a.getInt("index"))
        evidence(runId, "${row.getString("cat")}_${a.getInt("index")}_result", row.toString())
        // R5b review: no late-receipt, blank-Google, opaque or 再開する recovery for a reservation; UNKNOWN stays UNKNOWN.
        if(reserving)return verified
        return verified || reconcilePangleLateAdvance(runId, date, row, a) || recoverBlankGoogle(runId,date,row,a) || recoverOpaque(runId, date, row, a)
    }

    /**
     * R5b review: right before a reservation tap, ANA is in front, the pass window is still open, and the key is read again;
     * returns that fresh, single control (the video reserve key, or the one Boost key), else null (nothing is tapped).
     */
    private suspend fun reserveFreshKey(date:String,row:JSONObject,a:JSONObject,initial:Boolean,previous:Int,rewardBefore:Int?):AccessibilityNodeInfo? {
        // 12/18: each refusal names its reason; a bare "not reverified" stopped the 12:00 pass with no clue.
        fun no(reason:String):AccessibilityNodeInfo?{Logger.i("CHBOOST","reserve_key_refused reason=$reason initial=$initial");return null}
        if(!ReserveDay.reserving(date))return no("not_reserving")
        // An ad (300 s observation cap) started now must have its receipt before 23:30, so no dialog outlives the pass.
        if(!ReserveDay.mayDispatch(TomorrowClock.nowMinute()))return no("window_closed")
        // R5b review 3: the same card, read again in the same ANA window: ANA's own ids first (dumpsys), then a fresh tree.
        val bound=a.optJSONObject("officialBinding")?:return no("binding_missing")
        val official=ui.officialChallengeIdentity()?:return no("identity_unavailable")
        if(official.missionId!=bound.optLong("missionId"))return no("mission_changed")
        if(initial){if(official.participationId!=null)return no("already_participating")}
        else if(official.participationId==null||official.participationId!=bound.optLong("participationId",-1L))return no("participation_changed")
        ui.refreshCache()
        // The identity read above already proved ANA's resumed native panel; an ad SDK name left over from the last
        // ad's window events is not a reason to refuse (12/18 12:00: every Boost after an ad was refused this way).
        if(ui.currentPackage()!=pkg)return no("not_ana")
        if(!ReserveDay.live(date))return no("pass_not_live")
        // R5b review 4: the id read above may have crossed 23:23.
        if(!ReserveDay.mayDispatch(TomorrowClock.nowMinute()))return no("window_closed_after_read")
        return if(initial){
            val same=byId("text_name")?.let{ui.label(it)}==row.optString("title")&&
                ReserveDay.detailDate(byId("text_date")?.let{ui.label(it)},labels(),date)&&byId("text_attended")==null&&joinKeyMatches(date)
            if(same)byId("button_join_boost")?.takeIf{it.isEnabled&&it.isClickable}?:no("join_button_missing") else no("detail_changed")
        }else{
            val ls=labels()
            val next=ChallengeSignals.nextBoost(ls);val offered=ChallengeSignals.offeredReward(ls)
            if(next!=previous||offered!=rewardBefore)no("dialog_changed next=$next/$previous offered=$offered/$rewardBefore")
            else nodes().filter{ui.label(it).contains("動画を見て報酬をブースト")}.singleOrNull()?:no("boost_button_not_single")
        }
    }

    /**
     * R5b review 6: at the tap, the key is taken again from the CURRENT active ANA window (same window as the verified one),
     * uniquely, with its meaning re-read from that same tree (no dumpsys here, so it is milliseconds): the node verified
     * before the write is never reused for the gesture.
     */
    private fun reserveTapKey(date:String,row:JSONObject,initial:Boolean,previous:Int,rewardBefore:Int?,windowId:Int):AccessibilityNodeInfo? {
        if(!ReserveDay.reserving(date)||!ReserveDay.live(date)||!ReserveDay.mayTap(TomorrowClock.nowMinute()))return null
        ui.refreshCache()
        val root=svc.rootInActiveWindow?:return null
        // The verified window itself, still active and still carrying the dialog's own labels below, is the proof; a stale
        // ad SDK activity name from the last ad's events is not (12/18 12:00).
        if(root.packageName?.toString()!=pkg||root.windowId!=windowId)return null
        if(svc.windows.none{it.id==windowId&&(it.isActive||it.isFocused)})return null
        val ns=nodes().filter{it.windowId==windowId};val ls=ns.map{ui.label(it)}.filter{it.isNotBlank()}
        fun one(id:String)=ns.singleOrNull{it.isEnabled&&it.viewIdResourceName=="$pkg:id/$id"}
        return if(initial){
            val suffix=one("button_join_boost_suffix_text")?.let{Dist.normalize(ui.label(it)).trim()}
            val key=one("button_join_boost")?.takeIf{it.isClickable&&it.isVisibleToUser}
            val same=one("text_name")?.let{ui.label(it)}==row.optString("title")&&ReserveDay.detailDate(one("text_date")?.let{ui.label(it)},ls,date)&&
                ns.none{it.viewIdResourceName=="$pkg:id/text_attended"}&&suffix!=null&&suffix.endsWith("参加予約")
            key?.takeIf{same}
        }else{
            if(ChallengeSignals.nextBoost(ls)!=previous||ChallengeSignals.offeredReward(ls)!=rewardBefore)null
            else ns.filter{ui.label(it).contains("動画を見て報酬をブースト")}.singleOrNull()?.takeIf{it.isVisibleToUser}
        }
    }

    private suspend fun recoverBlankGoogle(runId:String,date:String,row:JSONObject,ad:JSONObject):Boolean {
        if(ad.optBoolean("confirmed")||ad.optString("reason")!="ad_timeout_95s"||
            ad.getInt("index")!=row.getJSONArray("ads").length()||ad.optBoolean("blankGoogleBackRequested"))return false
        val owner=CheckinRuntime.ownership.owner();val controller=AutoAccessibilityService.currentRunId
        fun safe()=!AutoAccessibilityService.stopRequested&&!blocked()&&ReserveDay.live(date)&&
            owner!=null&&owner.app=="ANA"&&owner.run==controller&&AutoAccessibilityService.currentRunId==controller&&
            CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())&&AccountSafety.authorize(svc,"blank_google_return")
        if(!safe()||ui.currentPackage()!=pkg||AutoAccessibilityService.foregroundActivity!="com.google.android.gms.ads.AdActivity")return false
        ui.refreshCache()
        val visible=nodes()
        val controls=visible.count{n->val b=Rect();n.getBoundsInScreen(b);n.isClickable&&b.width()>16&&b.height()>16}
        val png=ui.captureVisual(includePng=true).png?:return false
        val bmp=android.graphics.BitmapFactory.decodeByteArray(png,0,png.size)?:return false
        val black=try{var dark=0;var pixels=0
            for(y in (bmp.height*.12).toInt() until (bmp.height*.85).toInt() step 12)for(x in (bmp.width*.15).toInt() until (bmp.width*.85).toInt() step 12){
                val c=bmp.getPixel(x,y);if((c shr 16 and 255)<12&&(c shr 8 and 255)<12&&(c and 255)<12)dark++;pixels++
            };pixels>0&&dark.toDouble()/pixels>.99
        }finally{bmp.recycle()}
        if(!BlankGoogleAdPolicy.mayReturn(AutoAccessibilityService.foregroundActivity,true,System.currentTimeMillis()-ad.getLong("startedAt"),false,
            visible.map{ui.label(it)},visible.map{it.className.toString()},controls,black))return false
        val initial=ad.optBoolean("initialJoin")
        val stepsJson=ad.optJSONArray(if(initial)"initialBoostSteps" else "boostSteps")?:return false
        val steps=(0 until stepsJson.length()).map{stepsJson.getInt(it)}
        evidence(runId,"blank_google_before_normal_back",row.toString())
        ad.put("blankGoogleBackRequested",true).put("blankGoogleBackAt",System.currentTimeMillis()).put("blankGoogleBackRunId",runId)
        ChallengeStore.save(svc,date,row)
        check(safe()&&ui.back()){"blank_google_normal_back_failed"}
        // Returning is never completion. Only the same bound official ordinal AND reward can confirm it.
        val until=android.os.SystemClock.elapsedRealtime()+45_000
        while(android.os.SystemClock.elapsedRealtime()<until){
            check(safe()){"blank_google_return_stopped"};delay(700);ui.refreshCache()
            if(initial){
                val rows=ChallengeStore.rows(svc,date)
                val pending=(0 until rows.length()).count{val r=rows.getJSONObject(it)
                    NativeChallengeReceiptPolicy.pendingForReview(r.optString("state"),PendingInitialJoinStore.isolated(r,date))&&!ReserveDay.handedOver(r)}
                if(reconcileRecordedInitialReceipt(runId,date,row,ad,pending,liveBlankReturn=true))return true
                continue // No replacement ad, guessed reward, anonymous resume or ordinary Boost confirmation.
            }
            if(officialResumePrompt()!=null)return resumeOfficialInterruptedBoost(runId,date,row,ad)
            fun advanced()=OpaqueRecoveryPolicy.outcome(row.getInt("boost"),ad.getInt("offeredBefore"),ad.getInt("expectedOfferedAfter"),steps,labels())=="ADVANCED"
            if(!advanced())continue
            delay(1500);ui.refreshCache();if(!safe()||!advanced())continue
            ad.put("previousFailure",ad.optString("reason")).put("state",AdState.REWARD_CONFIRMED.name).put("confirmed",true)
                .put("afterSerial",row.getInt("boost")+2).put("offeredAfter",ad.getInt("expectedOfferedAfter"))
                .put("finishedAt",System.currentTimeMillis()).put("reason","native_boost_advance_after_blank_google_normal_return")
            row.put("boost",row.getInt("boost")+1).put("state","JOINED").put("offeredReward",ad.getInt("expectedOfferedAfter"));row.remove("error")
            ChallengeStore.save(svc,date,row);evidence(runId,"blank_google_reconciled_same_attempt",row.toString());return true
        }
        evidence(runId,"blank_google_return_unconfirmed",row.toString());return false
    }

    private suspend fun reconcilePangleLateAdvance(runId: String, date: String, row: JSONObject, ad: JSONObject): Boolean {
        if (!ad.optBoolean("pangleReplayReturnObserved") || ad.getBoolean("initialJoin")) return false
        val saved = ad.optJSONArray("boostSteps") ?: return false
        val steps = (0 until saved.length()).map { saved.getInt(it) }
        val ads = row.getJSONArray("ads")
        fun valid() = !AutoAccessibilityService.stopRequested && !blocked() && ReserveDay.live(date) &&
            ad.getInt("index") == ads.length() && PangleStoreReplayPolicy.confirmedLateAdvance(
                ad.optBoolean("pangleReplayReturnObserved"), ad.getString("runId") == runId, ad.getBoolean("initialJoin"),
                ad.optBoolean("adDepartureObserved"),
                row.getInt("boost"), ad.getInt("offeredBefore"), ad.getInt("expectedOfferedAfter"), steps, labels())
        evidence(runId, "pangle_return_wait_late_official_receipt", row.toString())
        if (AutoAccessibilityService.stopRequested || blocked() || !ReserveDay.live(date) || !ui.launchApp(pkg)) return false
        ad.put("pangleReceiptRefreshAt", System.currentTimeMillis()); ChallengeStore.save(svc, date, row)
        for (i in 0 until 20) {
            if (AutoAccessibilityService.stopRequested || blocked() || !ReserveDay.live(date)) return false
            ui.refreshCache(); if (valid()) break
            delay(1000)
        }
        if (!valid()) return false
        delay(1500); if (!valid()) return false
        if(ad.has("officialBinding")&&!OfficialChallengeBinding.matches(row,ad,ui.officialChallengeIdentity()))return false
        ad.put("previousFailure", ad.optString("reason")).put("state", AdState.REWARD_CONFIRMED.name).put("confirmed", true)
            .put("offeredAfter", ad.getInt("expectedOfferedAfter")).put("afterSerial", row.getInt("boost") + 2)
            .put("reason", "verified_late_official_boost_after_bound_pangle_store_return")
            .put("firstUnconfirmedAt", ad.optLong("finishedAt")).put("finishedAt", System.currentTimeMillis())
        row.put("state", "JOINED").put("boost", row.getInt("boost") + 1).put("offeredReward", ad.getInt("expectedOfferedAfter")); row.remove("error")
        ChallengeStore.save(svc, date, row); navigationEpoch++
        evidence(runId, "pangle_return_late_receipt_after", row.toString())
        return true
    }


    /** Only this run's sole bound Boost may leave a stuck canvas. No clear-all or arbitrary task removal. */
    private suspend fun recoverOpaque(runId: String, date: String, row: JSONObject, ad: JSONObject,
        observedExistingLoadFailure: Boolean = false): Boolean {
        val ads = row.getJSONArray("ads")
        val stepsJson = ad.optJSONArray("boostSteps") ?: return false
        val steps = (0 until stepsJson.length()).map { stepsJson.getInt(it) }
        val failures = (0 until ads.length()).count { ads.getJSONObject(it).optBoolean("officialNoGain") }
        val used = OpaqueRecoveryPolicy.recoveryAlreadyUsed(ad.optString("nativeRecoveryStage"), ad.optInt("nativeRecoveryAttempts",
            if (ad.has("nativeRecoveryStartedAt")) 1 else 0))
        val verifiedLoadFailures=(0 until ads.length()).count {
            val prior=ads.getJSONObject(it)
            prior.optBoolean("officialNoGain")&&prior.optString("recoveryTrigger")=="official_ad_display_failed_restart_requested"
        }
        val loadFailure = OpaqueRecoveryPolicy.mayRecoverLoadFailure(ad.getBoolean("initialJoin"), AdSignals.loadFailure(labels()),
            ad.getString("runId") == runId || observedExistingLoadFailure, used, failures, row.getInt("boost"), steps)||
            VerifiedLoadFailurePolicy.mayReviewSecond(ad.getBoolean("initialJoin"),AdSignals.loadFailure(labels()),
                ad.getString("runId")==runId||observedExistingLoadFailure,used,failures,verifiedLoadFailures,row.getInt("boost"),steps)
        val reason=ad.optString("reason")
        val review=ad.optJSONObject("stallReview")
        val freshReview=review!=null&&review.optString("controllerRun")==runId&&OpaqueRecoveryPolicy.freshStallReview(
            review.optLong("quietMs"),review.optLong("finishedAt"),System.currentTimeMillis())
        ui.refreshCache()
        val adWindowOpen=ui.currentPackage()==pkg&&AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)
        if (!loadFailure && !OpaqueRecoveryPolicy.mayRecover(ad.getBoolean("initialJoin"), OpaqueRecoveryPolicy.inCardTimeout(reason),
            ad.optBoolean("adDepartureObserved"), ad.getString("runId") == runId,
            OpaqueRecoveryPolicy.stallEvidence(closeDriver.isStallReviewSurface(),freshReview,reason,adWindowOpen),
            used, failures,
            row.getInt("boost"), steps)) return false
        if(!loadFailure&&OpaqueRecoveryPolicy.reviewRequired(reason)&&!freshReview)return false
        check(ad.getInt("index")==ads.length()&&!ad.optBoolean("confirmed")){"native_recovery_attempt_changed"}
        val controller=AutoAccessibilityService.currentRunId;val owner=CheckinRuntime.ownership.owner()
        fun safe() = !AutoAccessibilityService.stopRequested && !blocked() && ReserveDay.live(date)&&
            owner!=null&&owner.app=="ANA"&&owner.run==controller&&AutoAccessibilityService.currentRunId==controller&&
            CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())&&AccountSafety.authorize(svc,"native_recovery")
        check(safe()) { "native_recovery_stopped" }
        val snapshot = ChallengeStore.rows(svc, date)
        check((0 until snapshot.length()).count {
            val pending=snapshot.getJSONObject(it)
            pending.optString("state") in setOf("AD_OPENING", "UNCONFIRMED")&&!PendingInitialJoinStore.isolated(pending,date)&&!ReserveDay.handedOver(pending)
        } == 1) { "ambiguous_recovery_binding" }
        ad.put("nativeRecoveryStartedAt", System.currentTimeMillis()).put("nativeRecoveryRunId", runId)
            .put("nativeRecoveryAttempts", ad.optInt("nativeRecoveryAttempts", if (ad.has("recoveryTrigger")) 1 else 0) + 1)
            .put("recoveryTrigger", if (loadFailure) "official_ad_display_failed_restart_requested" else "opaque_canvas_timeout")
        ChallengeStore.save(svc, date, row)
        evidence(runId, "opaque_recovery_before_recents", row.toString())
        if (!PhoneSystem.miuiRecents(svc)) {
            ad.put("nativeRecoveryStage", "REMOVE_ONLY_OBSERVED_ANA_TASK"); ChallengeStore.save(svc, date, row)
            val closed = ManagedAppCleanup.run(svc, pkg, { safe() }, { block -> owner != null &&
                CheckinRuntime.ownership.action(owner, android.os.SystemClock.elapsedRealtime(), false) { if (safe()) block() } })
            check(closed.optBoolean("recentTaskRemoved")) { "ana_task_removal_not_confirmed" }
        } else {
            check(svc.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS)) { "recents_unavailable" }
            fun recentsFocused(): Boolean = svc.windows.any { w ->
                (w.isActive || w.isFocused) && w.root?.packageName?.toString() == "com.miui.home"
            }
            suspend fun recentsNodes(): List<AccessibilityNodeInfo> {
                repeat(24) {
                    check(safe()) { "native_recovery_stopped" }; ui.refreshCache()
                    if (recentsFocused()) {
                        val observed = ui.activeNodes(pkg = "com.miui.home").filter { it.isVisibleToUser }
                        if (observed.any { n -> n.viewIdResourceName == "com.miui.home:id/recents_view" }) return observed
                    }
                    delay(300)
                }
                error("recents_environment_not_observed_within_budget")
            }
            var card: AccessibilityNodeInfo? = null
            for (attempt in 0..2) {
                val all = recentsNodes()
                val candidates = all.filter { OpaqueRecoveryPolicy.unlockedAnaCard(it.contentDescription?.toString() ?: "") && it.isClickable }
                check(candidates.size == 1) { "ana_task_locked_missing_or_ambiguous" }
                val n = candidates.single(); val b = Rect(); n.getBoundsInScreen(b)
                val width = svc.resources.displayMetrics.widthPixels
                if (b.width() >= width * .45 && b.left > 0 && b.right < width) { card = n; break }
                check(attempt < 2) { "ana_task_not_fully_visible" }
                val direction = if (b.centerX() > width / 2) -1 else 1
                check(ui.swipe(b.centerX().coerceIn(width / 5, width * 4 / 5), b.centerY(),
                    (b.centerX() + direction * width * .52).toInt().coerceIn(width / 8, width * 7 / 8), b.centerY(), 450)) { "recents_scroll_failed" }
                delay(700); ui.refreshCache()
            }
            val target = card ?: error("ana_task_not_found")
            check(safe() && recentsFocused() && target.refresh() && OpaqueRecoveryPolicy.unlockedAnaCard(target.contentDescription?.toString() ?: "")) { "ana_task_changed" }
            val b = Rect(); target.getBoundsInScreen(b)
            evidence(runId, "opaque_recovery_exact_unlocked_ana_card", row.toString())
            ad.put("nativeRecoveryStage", "REMOVE_ONLY_OBSERVED_ANA_TASK"); ChallengeStore.save(svc, date, row)
            check(ui.swipe(b.centerX(), b.centerY(), b.centerX(), (b.top - b.height() / 4).coerceAtLeast(80), 500)) { "ana_task_dismiss_failed" }
            delay(900); ui.refreshCache()
            check(recentsFocused() && ui.activeNodes(pkg = "com.miui.home").none {
                it.isVisibleToUser && OpaqueRecoveryPolicy.unlockedAnaCard(it.contentDescription?.toString() ?: "") }) { "ana_task_removal_not_confirmed" }
        }
        evidence(runId, "opaque_recovery_ana_task_removed")
        // Removal confirmed, before relaunch: only this proves the anonymous prompt follows this attempt's own restart.
        ad.put("nativeRecoveryRemovedAt", System.currentTimeMillis()); ChallengeStore.save(svc, date, row)
        navigationEpoch++ // Cold SDK recovery resets ANA's selected category. Re-select once after this task.
        check(safe() && ui.launchApp(pkg)) { "ana_relaunch_failed" }
        var resume: AccessibilityNodeInfo? = null
        for (i in 0 until 35) {
            check(safe()) { "native_recovery_stopped" }
            ui.refreshCache()
            if (labels().any { it == "ブーストが中断されているチャレンジが存在します。ブーストを再開しますか？" }) {
                resume = nodes().singleOrNull { it.viewIdResourceName == "android:id/button1" && ui.label(it) == "再開する" && it.isEnabled }
                if (resume != null) break
            }
            delay(1000)
        }
        val button = resume ?: error("official_interrupted_boost_prompt_missing")
        evidence(runId, "opaque_recovery_official_resume_prompt", "button=" + (button.viewIdResourceName ?: ""))
        // 12/06 user rule: ANA's own 「再開する」 is tapped for this attempt (this restart is the first), at most 5 times.
        val result=relaxedResume(runId,date,row,ad,steps)
        if(!result)return false
        ad.put("nativeRecoveryFinishedAt",System.currentTimeMillis()).put("nativeRecoveryStage",
            if(ad.optBoolean("confirmed"))"ADVANCED" else if(ad.optBoolean("officialNoGain"))"NO_GAIN" else "OFFICIAL_RESUME_OBSERVED")
        ChallengeStore.save(svc,date,row)
        evidence(runId,"opaque_recovery_official_outcome_after",row.toString())
        return true
    }

    /**
     * 12/06 02:30 user rule (replaces the anonymous-prompt identity gates): when ANA asks
     * 「ブーストが中断されているチャレンジが存在します。ブーストを再開しますか？」, tap 「再開する」 for the interrupted attempt.
     * Up to [ChallengeRecoveryPolicy.RESUME_TAP_LIMIT] taps per attempt, ANA removed from Recents and reopened between taps.
     * After that ANA is reopened once more and the prompt closed, or left alone if no close shows; the card is set aside.
     * Every tap is counted on the latest ledger row before it is sent; outcomes come only from ANA's own panel.
     */
    private fun openResumeRows(day: String): List<JSONObject> {
        val rows = ReliableLedger.challenges(svc, day)
        return (0 until rows.length()).map { rows.getJSONObject(it) }.filter { row ->
            ChallengeRecoveryPolicy.openInterruption(row, day) {
                MaxBoostCompletionStore.phase(svc, day, it.getString("key"))
            }
        }
    }

    /** ANA decides which session to reopen. Only the stable native panel can select the row to continue. */
    private suspend fun openUnassignedResume(
        runId: String, date: String, candidates: List<JSONObject>, restartedAfterAd: Boolean = false,
        parkedOnly:Boolean=false, probeReady:((AccessibilityNodeInfo,Rect)->Boolean)?=null,
        possibleOwners: () -> List<JSONObject>
    ): JSONObject? {
        val day = TokyoDate.of()
        val owner = CheckinRuntime.ownership.owner() ?: return null
        fun safe() = ReserveDay.live(date) && TokyoDate.of() == day && !reserveResumeClosed(date) &&
            !AutoAccessibilityService.stopRequested && !blocked() && AccountSafetyStore.pending(svc) == null &&
            owner.app == "ANA" && owner.run == AutoAccessibilityService.currentRunId &&
            CheckinRuntime.ownership.valid(owner, android.os.SystemClock.elapsedRealtime()) &&
            !LimitedVideoHold.active(svc, day) && (date == day || !LimitedVideoHold.active(svc, date))
        fun last(row: JSONObject): JSONObject? = row.optJSONArray("ads")?.let { it.optJSONObject(it.length() - 1) }
        fun matches(row: JSONObject, shown: OfficialChallengeIdentity): Boolean {
            val ad = last(row) ?: return false
            return OfficialChallengeBinding.participation(row, ad)?.sameParticipation(shown) == true
        }
        fun readRow(shown: OfficialChallengeIdentity): JSONObject? {
            if (shown.boostCount == null || (date != day && todayRows(day).any { matches(it, shown) })) return null
            val row = candidates.singleOrNull { matches(it, shown) } ?: return null
            val current = ChallengeStore.find(svc, date, row.getString("key")) ?: return null
            return current.takeIf { ResumeQuota.attempt(it) == ResumeQuota.attempt(row) && matches(it, shown) }
        }
        if (candidates.isEmpty() || !safe() || !AccountSafety.authorize(svc, "official_boost_resume")) return null
        val before = possibleOwners()
        if(parkedOnly&&before.isEmpty())return null
        if (!parkedOnly && !restartedAfterAd && before.any { ResumeQuota.counted(it) > 0 || UnassignedResumeBudget.used(svc, day, it) > 0 }) {
            if (!restartAnaForResume(runId, date)) return null
        }
        // An ANA window appears before its server-backed resume question, including after a verified Recents restart.
        val button = awaitResumePrompt(15) ?: run {
            Logger.i("CHBOOST", "run=$runId unassigned_resume_prompt_wait_expired")
            return null
        }
        val originalWindow=button.windowId
        val sent = tapSentWithBounds(button) { actualBounds ->
            val sameSurface=if(parkedOnly)probeReady?.invoke(button,actualBounds)==true
                else officialResumePrompt()?.windowId==originalWindow
            safe()&&sameSurface&&UnassignedResumeBudget.charge(svc,day,possibleOwners()){safe()}&&safe()
        }
        if (!sent) return null
        Logger.i("CHBOOST", "run=$runId relaxed_resume_tap unassigned=true")
        repeat(12) {
            delay(600)
            if (!safe()) return null
            val shown = ui.officialChallengeIdentity() ?: return@repeat
            val row = readRow(shown) ?: return@repeat
            val ad = last(row) ?: return null
            if (ResumeQuota.attempt(row) != ResumeQuota.attemptOf(ad)) return null
            val ads = row.getJSONArray("ads")
            val confirmed = JoinedChallengeResumePolicy.confirmedOffer(row, ad)
            val table = ad.optJSONArray("boostSteps") ?: confirmed?.let { ads.optJSONObject(0)?.optJSONArray("initialBoostSteps") }
            if (table == null || table.length() != 5) return null
            val steps = (0 until table.length()).map { table.getInt(it) }
            if (confirmed == null) {
                if (ad.optBoolean("confirmed") || ad.optBoolean("initialJoin") || ad.optBoolean("officialNoGain")) return null
                if(parkedOnly&&ChallengeRecoveryPolicy.deferredPanelOwner(listOf(row),date,shown,afterOfficialResume=true)==null)
                    return null
                val guard:(()->Boolean)?=if(parkedOnly){{safe()&&!resumeCaptionPresent()}}else null
                return row.takeIf { awaitResumedBoost(runId,date,row,ad,steps,readOnly=true,deferredAdvance=guard,
                    afterOfficialResume=parkedOnly) }
            }
            fun stableOffer() = JoinedChallengeResumePolicy.matches(true, ad.getInt("index"), ads.length(),
                row.getInt("boost"), row.getInt("offeredReward"), steps, labels())
            if (shown.boostCount != row.optInt("boost") || !stableOffer()) return@repeat
            delay(1000)
            if (safe() && ui.officialChallengeIdentity() == shown && stableOffer()) return row
        }
        Logger.i("CHBOOST", "run=$runId unassigned_resume_panel_not_proven")
        return null
    }
    /**
     * 12/17: which other cards look unfinished in the ledger no longer stops a 「再開する」: ANA opens the interrupted session itself and
     * its panel (official ids) says whose it is. Left: the five taps of this attempt, and a limited video join still unproven.
     */
    private fun resumeTapRefused(date:String,row:JSONObject)=LimitedVideoHold.active(svc,date)||reserveResumeClosed(date)||
        !ChallengeRecoveryPolicy.mayTapResume(ResumeQuota.counted(row)+UnassignedResumeBudget.used(svc,TokyoDate.of(),row))
    /** Codex B18j (1): from 23:23 a reservation's resume loop sends no new tap (an ad already started may still settle). */
    private fun reserveResumeClosed(date:String)=ReserveDay.reserving(date)&&!ReserveDay.mayDispatch(TomorrowClock.nowMinute())
    private suspend fun relaxedResume(runId:String,date:String,row:JSONObject,ad:JSONObject,steps:List<Int>,confirmedOffer:JSONObject?=null):Boolean {
        fun safe()=!AutoAccessibilityService.stopRequested&&!blocked()&&ReserveDay.live(date)&&!reserveResumeClosed(date)&&AccountSafety.authorize(svc,"official_boost_resume")
        var resolved=false
        fun ledgerRow()=ChallengeStore.find(svc,date,row.getString("key"))?:row
        val port=object:ResumeTapPort{
            // Codex review A5: one account per interruption for every entry (official loop, joined detail, Max final dialog).
            override fun used()=ResumeQuota.counted(ledgerRow())
            // Codex B16 install gate (2): an older attempt of this same card may own the prompt (ownership unclear): set aside
            // before any restart or tap, exactly like another card's open interruption.
            override fun otherOpen()=LimitedVideoHold.active(svc,date)||ResumeQuota.ownershipUnclear(ledgerRow())
            override fun stopped()=AutoAccessibilityService.stopRequested||blocked()||!ReserveDay.live(date)||reserveResumeClosed(date)
            override fun needsRestart()=ResumeQuota.needsRestart(ledgerRow())
            override suspend fun promptShown():Boolean{check(safe()){"official_resume_stopped"};return awaitResumePrompt(15)!=null}
            // Codex review A6 (2): the ordinal this entry counted is the one its tap records (never a later re-read count).
            var ordinal=0
            override fun consume(used:Int):Boolean {
                if(confirmedOffer==null)return consumeResumeRequest(date,row,ad,runId,"OFFICIAL_RESUME_OBSERVED",used).also{if(it)ordinal=used+1}
                return markJoinedResume(date,row,used){cur->
                    val ads=cur.getJSONArray("ads")
                    val last=ads.optJSONObject(ads.length()-1)?:return@markJoinedResume false
                    val receipt=JoinedChallengeResumePolicy.confirmedOffer(cur,last)?:return@markJoinedResume false
                    if(ResumeQuota.attemptOf(last)!=ResumeQuota.attemptOf(ad)||
                        receipt.optLong("missionId")!=confirmedOffer.optLong("missionId")||
                        receipt.optLong("participationId")!=confirmedOffer.optLong("participationId")||
                        resumeTapRefused(date,cur))return@markJoinedResume false
                    ordinal=ResumeQuota.consume(cur,used,AutoAccessibilityService.stopRequested)?:return@markJoinedResume false
                    true
                }
            }
            override suspend fun tapResume():ResumeTapResult{
                ui.refreshCache()
                val counted=ordinal
                val button=officialResumePrompt()?:run{
                    evidence(runId,"relaxed_resume_prompt_changed","used=$counted")
                    return ResumeTapResult.NOT_SENT
                }
                check(safe()){"official_resume_stopped"} // a stop is never a set-aside
                // Codex review A5: the last stop check and the dispatch under one lock; Android accepting the gesture is a
                // sent tap (one ordinal per tap, the close needs five sent); a tap refused because of a stop is a stop.
                val sent=tapSent(button){!reserveResumeClosed(date)}
                if(!sent){
                    check(!AutoAccessibilityService.stopRequested&&!reserveResumeClosed(date)){"official_resume_stopped"}
                    return ResumeTapResult.NOT_SENT
                }
                markResumeTapSent(date,row,ad,counted)
                evidence(runId,"relaxed_resume_tap","try=$counted/"+ChallengeRecoveryPolicy.RESUME_TAP_LIMIT)
                delay(600);ui.refreshCache()
                return ResumeTapResult.SENT
            }
            override suspend fun resolved():Boolean{
                if(confirmedOffer!=null){
                    fun matchesPanel()=JoinedChallengeResumePolicy.matches(true,ad.getInt("index"),row.getJSONArray("ads").length(),
                        row.getInt("boost"),row.getInt("offeredReward"),steps,labels())
                    repeat(12){
                        delay(600);check(safe()){"official_resume_stopped"}
                        ui.refreshCache()
                        if(matchesPanel()){
                            val official=ui.officialChallengeIdentity()
                            if(official==null) return@repeat
                            if(official.missionId!=confirmedOffer.optLong("missionId")||
                                official.participationId!=confirmedOffer.optLong("participationId")||official.boostCount!=row.getInt("boost")){
                                // The anonymous prompt led somewhere else. Leave it intact and do not repeat the tap.
                                return true
                            }
                            delay(1000);check(safe()){"official_resume_stopped"};ui.refreshCache()
                            if(matchesPanel()&&ui.officialChallengeIdentity()==official){
                                resolved=markJoinedResume(date,row,ResumeQuota.counted(ledgerRow())){cur->
                                    if(ResumeQuota.attempt(cur)!=ResumeQuota.attemptOf(ad))return@markJoinedResume false
                                    ResumeQuota.settle(cur);true
                                }
                                return true
                            }
                        }
                        // The offer might be opening an ad or another native page; never claim it as a new watch.
                        if(closeDriver.isRecoverableSurface())return true
                    }
                    return officialResumePrompt()==null
                }
                if(awaitResumedBoost(runId,date,row,ad,steps)){
                    if(ad.optString("recoveryTrigger")=="official_ad_display_failed_restart_requested")loadFailureCooldown(runId)
                    settleResumeQuota(date,row,ad);resolved=true;return true
                }
                // The attempt moved on by itself (a new ad, a receipt or ANA's no-gain): nothing more to tap here.
                return row.getJSONArray("ads").length()!=ad.getInt("index")||ad.optBoolean("confirmed")||ad.optBoolean("officialNoGain")
            }
            override suspend fun restart():Boolean{check(safe()){"official_resume_stopped"}
                val covers=ResumeQuota.counted(ledgerRow())
                return restartAnaForResume(runId,date)&&markResumeRestarted(date,row,covers)}
            // Codex B18j round 2 (2): a reservation at its limit is only set aside; ANA's prompt stays, nothing is closed.
            override suspend fun setAside(restart:Boolean,why:String):Boolean {
                if(confirmedOffer==null)return abandonResume(runId,date,row,ad,restart&&!ReserveDay.reserving(date)&&!ReserveDay.handedOver(row,date),why)
                holdAside(date,row)
                evidence(runId,"joined_offer_set_aside",why)
                return true
            }
            override fun note(tag:String,detail:String){Logger.i("CHBOOST","run=$runId relaxed_resume_$tag $detail")}
        }
        return when(ResumeTapLoop.run(port)){
            ResumeEnd.RESOLVED->resolved
            ResumeEnd.SET_ASIDE->false
            // Codex review rounds 3–5: named, and held at this card only; a stop is never held as a set-aside.
            ResumeEnd.SET_ASIDE_NOT_RECORDED->{holdAside(date,row);evidence(runId,"official_resume_set_aside_not_recorded",row.toString());false}
        }
    }
    /** Codex review A5: an in-process set-aside only when no stop came (a stop is a stop, never a set-aside). */
    private fun holdAside(date:String,row:JSONObject){
        // Codex review A6 (4): the stop check and the in-process set-aside under the lock requestStop takes.
        synchronized(ReliableLedger){
            check(!AutoAccessibilityService.stopRequested){"official_resume_stopped"}
            ResumeSetAsideMemory.add(date,row.getString("key"))
        }
    }
    /**
     * Another card's interruption may own ANA's anonymous prompt (Codex review A5: with today's max journal phases).
     * Codex review A6 (1): read through ReliableLedger only (no ChallengeStore monitor), so it may run inside a ledger
     * transaction without taking the two locks in the opposite order of ChallengeStore.rows.
     */
    private fun resumeOthersOpen(date:String,key:String):Boolean{
        // Codex B18 gate (1): an unproven limited video join of the day may own the anonymous prompt too.
        if(LimitedVideoHold.active(svc,date))return true
        val a=ReliableLedger.challenges(svc,date)
        return ChallengeRecoveryPolicy.otherOpen((0 until a.length()).map{a.getJSONObject(it)},key,date){MaxBoostCompletionStore.phase(svc,date,it.optString("key"))}
    }
    /** Codex review A5: a tap whose last stop check and dispatch share the requestStop lock; true once Android accepted it. */
    private fun tapSent(n:AccessibilityNodeInfo,extra:()->Boolean={true}):Boolean =
        tapSentWithBounds(n){extra()}

    private fun tapSentWithBounds(n:AccessibilityNodeInfo,extra:(Rect)->Boolean):Boolean {
        if(!n.refresh()||!n.isVisibleToUser||!n.isEnabled)return false
        val r=Rect();n.getBoundsInScreen(r)
        return r.width()>0&&r.height()>0&&ui.tapSent(r.centerX(),r.centerY()){!AutoAccessibilityService.stopRequested&&extra(r)}
    }
    /** The account's restart after its last counted tap, written in the ledger transaction (refused after a stop). */
    private fun markResumeRestarted(date:String,row:JSONObject,covers:Int):Boolean=
        ReliableLedger.updateChallenge(svc,date,row.getString("key")){cur->
            if(!ResumeQuota.markRestarted(cur,AutoAccessibilityService.stopRequested,covers))return@updateChallenge null;cur}
            ?.also{row.put(ResumeQuota.FIELD,it.optJSONObject(ResumeQuota.FIELD))}!=null
    /** A resolved resume ends this interruption's account (a later prompt is a new interruption). */
    private fun settleResumeQuota(date:String,row:JSONObject,ad:JSONObject?=null){
        // Codex review B8/A8 (2): with a bound attempt, only that attempt's own account is settled.
        runCatching{ReliableLedger.updateChallenge(svc,date,row.getString("key")){cur->
            if(ad!=null&&ResumeQuota.attempt(cur)!=ResumeQuota.attemptOf(ad))return@updateChallenge null
            ResumeQuota.settle(cur);cur}}.getOrNull()
            ?.let{row.put(ResumeQuota.FIELD,it.optJSONObject(ResumeQuota.FIELD))}
    }
    /** Codex review rounds 4–5: set aside on the ledger, or held in this process because the set-aside write failed. */
    private fun heldAside(row:JSONObject)=resumeAbandoned(row)||ResumeSetAsideMemory.has(row.optString("date"),row.optString("key"))
    /** The latest ledger copy of [ad] (same attempt), or null. */
    private fun ledgerAd(date:String,row:JSONObject,ad:JSONObject):JSONObject?{
        val latest=ChallengeStore.find(svc,date,row.getString("key"))?.optJSONArray("ads")?.optJSONObject(ad.getInt("index")-1)
        return latest?.takeIf{it.optLong("startedAt")==ad.optLong("startedAt")}
    }
    /** Records the ordinal [counted] of one tap that actually went out; a failed write only lowers the sent count (no close). */
    private fun markResumeTapSent(date:String,row:JSONObject,ad:JSONObject,counted:Int){
        runCatching{ReliableLedger.updateChallenge(svc,date,row.getString("key")){current->
            val latest=current.getJSONArray("ads").optJSONObject(ad.getInt("index")-1)?:return@updateChallenge null
            if(latest.optLong("startedAt")!=ad.optLong("startedAt")||counted>ResumeQuota.counted(current))return@updateChallenge null
            // Codex review B8/A8 (2): the sent record goes to the same anchored attempt the count was taken for.
            if(ResumeQuota.attempt(current)!=ResumeQuota.attemptOf(ad))return@updateChallenge null
            // Codex review A5: the account is what every entry reads; the attempt's own ordinals stay as the older record.
            ResumeQuota.markSent(current,counted);ChallengeRecoveryPolicy.addSentOrdinal(latest,counted);current
        }}.getOrNull()?.let{saved->
            row.put(ResumeQuota.FIELD,saved.optJSONObject(ResumeQuota.FIELD))
            saved.getJSONArray("ads").optJSONObject(ad.getInt("index")-1)?.let{l->
                ad.put("officialPromptResumeSentOrdinals",l.optJSONArray("officialPromptResumeSentOrdinals")).put("officialPromptResumeTapsSent",l.optInt("officialPromptResumeTapsSent"))}}
    }
    private fun todayRows(date:String):List<JSONObject>{val rows=ChallengeStore.rows(svc,date);return (0 until rows.length()).map{rows.getJSONObject(it)}}
    private suspend fun awaitResumePrompt(seconds:Int):AccessibilityNodeInfo? {
        repeat(seconds){ui.refreshCache();officialResumePrompt()?.let{return it};delay(1000)}
        ui.refreshCache();return officialResumePrompt()
    }
    /** The same Recents removal and reopen used by the other ANA restarts; nothing is claimed or inferred. */
    private suspend fun restartAnaForResume(runId:String,date:String):Boolean {
        val owner=CheckinRuntime.ownership.owner()
        fun live()=!AutoAccessibilityService.stopRequested&&!blocked()&&ReserveDay.live(date)&&owner!=null&&owner.app=="ANA"&&
            owner.run==AutoAccessibilityService.currentRunId&&CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())&&
            AccountSafety.authorize(svc,"relaxed_resume_restart")
        if(!live())return false
        evidence(runId,"relaxed_resume_restart_before")
        val cleanup=ManagedAppCleanup.run(svc,pkg,{live()},{block->live()&&owner!=null&&
            CheckinRuntime.ownership.action(owner,android.os.SystemClock.elapsedRealtime(),false){if(live())block()}})
        if(!cleanup.optBoolean("recentTaskRemoved")){evidence(runId,"relaxed_resume_restart_removal_not_confirmed");return false}
        navigationEpoch++
        delay(1500)
        if(!live()||!ui.launchApp(pkg))return false
        repeat(50){delay(400);ui.refreshCache();if(ui.currentPackage()==pkg&&!AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))return true}
        evidence(runId,"relaxed_resume_relaunch_not_observed");return false
    }
    /**
     * Sets this card aside for today. At the tap limit ([restart]) ANA is reopened once more and its own close button is
     * tapped, or the prompt is left if no close shows; any other reason taps nothing. Whatever the path, the ledger marks the attempt set aside, so it no
     * longer holds the independent tasks (user rule 12/06 02:30, acceptance 02:58 item 2).
     */
    private suspend fun abandonResume(runId:String,date:String,row:JSONObject,ad:JSONObject,restart:Boolean,why:String):Boolean{
        fun stopped()=AutoAccessibilityService.stopRequested||blocked()||!ReserveDay.live(date)
        // Codex review round 3: a stop is never written as a set-aside, before or after the final restart and close.
        check(!stopped()){"official_resume_stopped"}
        // Only this interruption's own tap limit closes ANA's prompt (02:30 rule), and only when (round 4) its five taps were
        // sent, no other open interruption could own the prompt, and no close was attempted for it before. The intent is
        // written first, so a crash between the close and its record never closes twice.
        val ledgerNow=ChallengeStore.find(svc,date,row.getString("key"))
        // Codex review B9/A9: the close is authorised only by the sent taps of this very attempt (the account's anchor).
        val mayClose=restart&&ledgerNow!=null&&ledgerAd(date,row,ad)!=null&&ResumeQuota.attempt(ledgerNow)==ResumeQuota.attemptOf(ad)&&ChallengeRecoveryPolicy.mayCloseAtLimit(ResumeQuota.sent(ledgerNow),
            resumeOthersOpen(date,row.getString("key")),ResumeQuota.closeIntent(ledgerNow))
        // Codex review A5: after the last restart and the prompt's evidence, the current prompt, the ledger and the unique
        // owner are checked again and the one-time close intent is written in one ledger transaction, right before the close.
        val closed=mayClose&&restartAnaForResume(runId,date)&&closeResumePrompt(runId,date){
            ReliableLedger.updateChallenge(svc,date,row.getString("key")){current->
                val latest=current.getJSONArray("ads").optJSONObject(ad.getInt("index")-1)?:return@updateChallenge null
                if(latest.optLong("startedAt")!=ad.optLong("startedAt")||ResumeQuota.attempt(current)!=ResumeQuota.attemptOf(ad))return@updateChallenge null
                if(!ResumeQuota.markCloseIntent(current,AutoAccessibilityService.stopRequested,resumeOthersOpen(date,row.getString("key"))))return@updateChallenge null
                latest.put("resumeCloseIntent",true).put("resumeCloseIntentAt",System.currentTimeMillis());current
            }!=null
        }
        if(closed)runCatching{ReliableLedger.updateChallenge(svc,date,row.getString("key")){cur->ResumeQuota.markClosed(cur);cur}}
        check(!stopped()){"official_resume_stopped"}
        val saved=ReliableLedger.updateChallenge(svc,date,row.getString("key")){current->
            val latest=current.getJSONArray("ads").optJSONObject(ad.getInt("index")-1)?:return@updateChallenge null
            // Round 4: checked under the ledger lock, which requestStop also takes: a stop and this write never interleave.
            if(AutoAccessibilityService.stopRequested)return@updateChallenge null
            if(latest.optLong("startedAt")!=ad.optLong("startedAt")||latest.optBoolean("confirmed"))return@updateChallenge null
            latest.put("resumeAbandoned",true).put("resumeAbandonedAt",System.currentTimeMillis()).put("resumeAbandonRunId",runId)
                .put("resumeAbandonReason",why).put("resumeCloseTapped",closed).put("previousFailure",latest.optString("reason"))
                .put("reason","official_resume_abandoned_$why")
            current.put("state","AD_BUDGET_REACHED").put("error","official_resume_abandoned_$why");current
        }
        if(saved!=null){saved.keys().forEach{key->row.put(key,saved.get(key))}
            val latest=saved.getJSONArray("ads").getJSONObject(ad.getInt("index")-1);latest.keys().forEach{key->ad.put(key,latest.get(key))}
            row.getJSONArray("ads").put(ad.getInt("index")-1,ad)}
        check(saved!=null||!AutoAccessibilityService.stopRequested){"official_resume_stopped"}
        evidence(runId,"relaxed_resume_abandoned","why=$why mayClose=$mayClose closed=$closed saved="+(saved!=null)+" "+row.toString())
        return saved!=null
    }
    /** Taps ANA's own negative button on the interrupted-Boost prompt; closed only when the prompt's message is gone. */
    private suspend fun closeResumePrompt(runId:String,date:String,authorize:()->Boolean):Boolean {
        fun messageShown()=ui.currentPackage()==pkg&&nodes().any{it.viewIdResourceName=="android:id/message"&&
            ui.label(it)=="ブーストが中断されているチャレンジが存在します。ブーストを再開しますか？"}
        // Codex review A5: the prompt is recognised by its own message, whether or not 「再開する」 is still enabled.
        var shown=false
        repeat(15){if(!shown){ui.refreshCache();shown=messageShown();if(!shown)delay(1000)}}
        if(!shown)return false // nothing of ours to close
        // ANA's own negative button on this prompt (observed 「やめる」); the id alone is not enough (Codex 12/06).
        if(nodes().none{it.viewIdResourceName=="android:id/button2"&&it.isEnabled&&ChallengeRecoveryPolicy.resumeCloseLabel(ui.label(it))})return false
        evidence(runId,"relaxed_resume_close_before")
        // Rounds 4–A5: after the (suspending) evidence: the prompt again, the day, then the ledger re-check and the
        // one-time intent ([authorize]); the last stop check and the close share the requestStop lock.
        ui.refreshCache()
        val close=nodes().singleOrNull{it.viewIdResourceName=="android:id/button2"&&it.isEnabled&&ChallengeRecoveryPolicy.resumeCloseLabel(ui.label(it))}
        if(close==null||!messageShown()||AutoAccessibilityService.stopRequested||blocked()||!ReserveDay.live(date))return false
        if(!authorize())return false
        if(!tapSent(close))return false
        // Codex review A6 (3): closed only on a stable ANA page without the prompt (three reads in a row, ANA in front);
        // one frame without the text, or another app in front, proves nothing.
        var clean=0
        repeat(12){delay(600);ui.refreshCache()
            clean=if(ui.currentPackage()==pkg&&!messageShown()&&!AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))clean+1 else 0
            if(clean>=3)return true}
        return false
    }
    /**
     * A3: one write on the joined row, only while its prompt count is still [used] and it is still JOINED (a compare-and-set,
     * like [consumeResumeRequest]); only its joined* fields are copied back into [row]. False if the row moved.
     */
    private fun markJoinedResume(date:String,row:JSONObject,used:Int,change:(JSONObject)->Boolean):Boolean{
        val saved=ReliableLedger.updateChallenge(svc,date,row.getString("key")){current->
            // Round 5: checked under the ledger lock requestStop takes; the caller turns a stop into a stop, never a set-aside.
            if(AutoAccessibilityService.stopRequested)return@updateChallenge null
            // Codex review A5: the CAS is on the interruption's one account (every entry's taps), not the joined count alone.
            if(current.optString("state")!="JOINED"||ResumeQuota.counted(current)!=used)return@updateChallenge null
            if(!change(current))return@updateChallenge null;current
        }?:return false
        row.put(ResumeQuota.FIELD,saved.optJSONObject(ResumeQuota.FIELD))
        saved.keys().forEach{key->if(key.startsWith("joined"))row.put(key,saved.get(key))}
        return true
    }
    private fun resumeAbandoned(row:JSONObject):Boolean{val a=row.optJSONArray("ads")?:return false
        return a.length()>0&&a.optJSONObject(a.length()-1)?.optBoolean("resumeAbandoned")==true}

    private suspend fun boost(runId: String, date: String, row: JSONObject, adBudget: Int, engine:AutomationEngine, startupHandover:Boolean=false) {
        val selectedCat=Cat.ofName(row.optString("cat"))?:error("category_missing")
        while (row.getInt("boost") < 5 && row.getJSONArray("ads").length() < minOf(adBudget + (startLimit(row)-6).coerceAtLeast(0), startLimit(row))) {
            check(!AutoAccessibilityService.stopRequested && !blocked() && ReserveDay.live(date)) { "stopped_or_date_changed" }
            if(!TravelSelection.enabled(svc,selectedCat)){TravelSelection.audit(svc,date,runId,selectedCat);return}
            // R5b review 3: from 23:23 a reservation starts no Boost; nothing is recorded, and ANA's prompt is left below.
            if(ReserveDay.reserving(date)&&!ReserveDay.mayDispatch(TomorrowClock.nowMinute())){Logger.i("CHBOOST","run=$runId reserve_boost_window_closed boost="+row.getInt("boost"));break}
            // 12/17 12:15: read 0.1 s after a confirmed receipt, the closing ad window still hid the offer; look again for 8 s.
            var next = ChallengeSignals.nextBoost(labels())
            for (i in 1..16) { if (next == row.getInt("boost") + 1) break; delay(500); ui.refreshCache(); next = ChallengeSignals.nextBoost(labels()) }
            check(next == row.getInt("boost") + 1) { "boost_baseline_ordinal_mismatch" }
            val button = nodes().singleOrNull { ui.label(it).contains("動画を見て報酬をブースト") }
                ?: error("observed_boost_button_missing")
            delay(2500) // Let the SDK replenish after the previous verified receipt (12/18: back to 2.5 s after the 12:00 pass stalled).
            if(ReserveDay.reserving(date)&&!ReserveDay.mayDispatch(TomorrowClock.nowMinute())){Logger.i("CHBOOST","run=$runId reserve_boost_window_closed_after_wait boost="+row.getInt("boost"));break}
            val adsBefore=row.getJSONArray("ads").length()
            val watched=watch(runId,date,row,button,false)
            // R5b review 4: watch wrote nothing because 23:23 passed during its id read: same exit as the check above.
            if(!watched&&ReserveDay.reserving(date)&&row.getJSONArray("ads").length()==adsBefore&&!ReserveDay.mayDispatch(TomorrowClock.nowMinute()))break
            if(!watched&&!TravelSelection.enabled(svc,selectedCat)){TravelSelection.audit(svc,date,runId,selectedCat);return}
            // 12/06 user rule: after the resume tap limit the card is set aside and the next task continues.
            if(!watched&&heldAside(row)){
                val surface=if(officialResumePrompt()!=null)"resume_prompt_still_visible" else "not_proven_clean"
                Logger.w("CHBOOST","run=$runId resume_abandoned_card_set_aside surface=$surface key="+row.getString("key"))
                break
            }
            check(watched) { "boost_not_confirmed_${row.getString("cat")}_$next" }
        }
        row.put("state", if (row.getInt("boost") == 5) "BOOST_MAX_CONFIRMED" else "AD_BUDGET_REACHED")
        // Codex review A7 (6): written with the 5/5 state, before the Max journal exists: until that journal routes the final
        // dialog, this card may own ANA's anonymous prompt (a crash in between never leaves it unowned).
        if (row.getInt("boost") == 5) row.put("maxFinalPending", true)
        ChallengeStore.save(svc, date, row)
        evidence(runId, "${row.getString("cat")}_final", row.toString())
        if(!startupHandover&&row.getString("state")=="AD_BUDGET_REACHED")leaveBudgetBoostPrompt(runId,date,row)
        // No navigation is allowed until the bound final dialog is actually gone and category/date verified.
        if(row.getInt("boost")==5){
            if(startupHandover){
                check(ReserveDay.handedOver(row,date)&&ReserveHandover.closeLeftover(svc,runId)==ReserveHandover.Close.CLOSED){
                    "startup_handover_max_close_not_verified"
                }
            }else MaxBoostCoordinator.finish(svc,engine,runId,row)
        }
    }

    /** Budget used: leave ANA's own Boost prompt with its "ブーストをやめる" button, once, only for this exact task. */
    private suspend fun leaveBudgetBoostPrompt(runId:String,date:String,row:JSONObject):Boolean {
        ui.refreshCache()
        val reserving=ReserveDay.reserving(date)&&row.optString("reserveSource")==ReserveDay.SOURCE
        val ns=nodes();val ids=ns.mapNotNull{it.viewIdResourceName}.toSet();val l=labels()
        if(!BudgetBoostPromptPolicy.matches(ids,l,row.optString("state"),row.optInt("boost"),row.optInt("offeredReward",-1),reserveZero=reserving))return false
        // R5b review 4: during a reservation the prompt must be this card's by ANA's own ids (its last confirmed receipt).
        if(reserving){
            val ads=row.getJSONArray("ads");val last=ads.optJSONObject(ads.length()-1)
            val receipt=last?.takeIf{it.optBoolean("confirmed")}?.optJSONObject("officialReceiptIdentity")?:return false
            val official=ui.officialChallengeIdentity()?:return false
            if(official.participationId==null||receipt.optLong("missionId")!=official.missionId||receipt.optLong("participationId",-1L)!=official.participationId)return false
            ui.refreshCache()
            if(!BudgetBoostPromptPolicy.matches(nodes().mapNotNull{it.viewIdResourceName}.toSet(),labels(),row.optString("state"),row.optInt("boost"),
                    row.optInt("offeredReward",-1),reserveZero=true))return false
        }
        val button=nodes().singleOrNull{it.isEnabled&&it.viewIdResourceName==pkg+":id/button_no"}?:return false
        evidence(runId,"budget_reached_leave_official_boost_prompt",row.toString())
        row.put("budgetPromptLeftAt",System.currentTimeMillis());ChallengeStore.save(svc,date,row)
        if(!tap(button))return false
        repeat(12){delay(500);ui.refreshCache();if(ChallengeSignals.nextBoost(labels())==null){
            Logger.i("CHBOOST","run=$runId budget_prompt_left key="+row.optString("key")+" boost="+row.optInt("boost"));return true}}
        Logger.w("CHBOOST","run=$runId budget_prompt_still_visible key="+row.optString("key"))
        return false
    }
    /** A later run that finds a budget-reached task's own Boost prompt still open leaves it before navigating. */
    private suspend fun leaveLeftoverBudgetPrompt(runId:String,date:String){
        val all0=ChallengeStore.rows(svc,date)
        if((0 until all0.length()).none{all0.getJSONObject(it).optString("state")=="AD_BUDGET_REACHED"})return
        // 11/11 01:06: a manual run starts from Tuffy's own screen, so bring ANA (and its open prompt) forward first.
        ui.refreshCache()
        if(ui.currentPackage()!=pkg){if(!ui.launchApp(pkg))return}
        repeat(12){if(ui.currentPackage()==pkg&&ChallengeSignals.nextBoost(labels())!=null)return@repeat;delay(500);ui.refreshCache()}
        if(ui.currentPackage()!=pkg||ChallengeSignals.nextBoost(labels())==null)return
        val ids=nodes().mapNotNull{it.viewIdResourceName}.toSet();val l=labels()
        val rows=ChallengeStore.rows(svc,date);val all=(0 until rows.length()).map{rows.getJSONObject(it)}
        // R5b review 4: last evening's reservations are never chosen or written here; their dialog goes through ReserveHandover.
        val hits=all.filterNot{ReserveDay.handedOver(it,date)}.filter{
            BudgetBoostPromptPolicy.matches(ids,l,it.optString("state"),it.optInt("boost"),it.optInt("offeredReward",-1))}
        if(hits.size!=1)return
        val hit=hits.single()
        if(all.any{ReserveDay.handedOver(it,date)}){
            // A reservation could show the same ordinal and amount: only ANA's own ids may pick today's row then.
            val ads=hit.getJSONArray("ads");val last=ads.optJSONObject(ads.length()-1)
            val bound=last?.optJSONObject("officialReceiptIdentity")?:last?.optJSONObject("officialBinding")?:return
            val official=ui.officialChallengeIdentity()?:return
            if(official.participationId==null||bound.optLong("missionId")!=official.missionId||bound.optLong("participationId",-1L)!=official.participationId)return
        }
        leaveBudgetBoostPrompt(runId,date,hit)
    }

    private val OFFICIAL_INTERRUPTED_BOOST_MESSAGE="\u30d6\u30fc\u30b9\u30c8\u304c\u4e2d\u65ad\u3055\u308c\u3066\u3044\u308b\u30c1\u30e3\u30ec\u30f3\u30b8\u304c\u5b58\u5728\u3057\u307e\u3059\u3002\u30d6\u30fc\u30b9\u30c8\u3092\u518d\u958b\u3057\u307e\u3059\u304b\uff1f"
    private fun resumeMessageWindow():Int? {
        val root=ui.root()?:return null
        if(root.packageName?.toString()!=pkg)return null
        return ui.foregroundNodes().filter{it.isVisibleToUser&&it.windowId==root.windowId&&
            it.viewIdResourceName=="android:id/message"&&ui.label(it)==OFFICIAL_INTERRUPTED_BOOST_MESSAGE}
            .singleOrNull()?.windowId
    }

    /** Detect an ANA caption even if system focus or a duplicate message makes it unsafe to press. */
    private fun resumeCaptionPresent():Boolean {
        val active=ui.root()
        if(active?.packageName?.toString()==pkg&&ui.foregroundNodes().any{
                it.isVisibleToUser&&it.viewIdResourceName=="android:id/message"&&ui.label(it)==OFFICIAL_INTERRUPTED_BOOST_MESSAGE})
            return true
        return svc.windows.any { w->
            val root=w.root?.takeIf{it.packageName?.toString()==pkg}?:return@any false
            val q=ArrayDeque(listOf(root));var n=0
            while(q.isNotEmpty()&&n++<300){
                val node=q.removeFirst()
                if(node.viewIdResourceName=="android:id/message"&&ui.label(node)==OFFICIAL_INTERRUPTED_BOOST_MESSAGE)
                    return@any true
                for(i in 0 until node.childCount)if(q.size<300)node.getChild(i)?.let(q::addLast)
            }
            false
        }
    }

    private fun singleUnobscuredResumeWindow(id:Int,expected:AccessibilityNodeInfo?=null,actual:Rect?=null):Boolean {
        if(ui.root()?.windowId!=id||resumeMessageWindow()!=id||closeDriver.isRecoverableSurface())return false
        val button=officialResumePrompt()?.takeIf{it.windowId==id&&it.isVisibleToUser}?:return false
        val bounds=Rect().also(button::getBoundsInScreen)
        val windows=svc.windows
        val active=windows.singleOrNull{it.id==id&&it.isActive&&it.isFocused}?:return false
        val clear=!bounds.isEmpty&&windows.none{w->w.id!=id&&(w.isActive||w.isFocused||
            w.layer>=active.layer&&Rect.intersects(bounds,Rect().also(w::getBoundsInScreen)))}
        if(expected==null||actual==null)return clear
        fun target(window:Int,r:Rect)=ParkedResumeStartup.Target(window,r.left,r.top,r.right,r.bottom)
        return ParkedResumeStartup.targetStillMatches(target(expected.windowId,actual),target(id,bounds),expected==button,clear)
    }

    private fun officialResumePrompt():AccessibilityNodeInfo? {
        if(ui.currentPackage()!=pkg)return null
        val observed=nodes()
        if(observed.none{it.viewIdResourceName=="android:id/message"&&ui.label(it)=="ブーストが中断されているチャレンジが存在します。ブーストを再開しますか？"})return null
        return observed.singleOrNull{it.viewIdResourceName=="android:id/button1"&&ui.label(it)=="再開する"&&it.isEnabled}
    }
    private fun reviewedInitialIdentity(row:JSONObject):Boolean {
        val a=PendingInitialJoinStore.binding(row)?:return false
        val ad=row.getJSONArray("ads").optJSONObject(0)?:return false
        if(ad.has("nativeRecoveryStartedAt")||ad.optInt("officialPromptResumeRequests")>0)return false
        val p=ad.optJSONObject("initialReceiptReview")?:return false
        if(p.optString("kind")!=NativeChallengeReceiptPolicy.REVIEW_KIND)return false
        val proof=InitialReceiptReview(p.optString("date"),p.optString("key"),p.optString("runId"),p.optLong("startedAt"),
            p.optInt("index"),p.optLong("reviewedAt"),p.optString("evidenceHash"),p.optLong("installedAt"))
        return NativeChallengeReceiptPolicy.reviewedIdentity(a,proof,TokyoDate.of(),System.currentTimeMillis(),
            svc.packageManager.getPackageInfo(svc.packageName,0).lastUpdateTime)
    }
    private suspend fun reconcileRecordedInitialReceipt(runId:String,date:String,row:JSONObject,ad:JSONObject,pendingCount:Int,liveBlankReturn:Boolean=false):Boolean {
        if(ad.optBoolean("initialJoin")&&!ad.optBoolean("confirmed")&&OfficialChallengeBinding.valid(row,ad)){
            val original=PendingInitialJoinStore.binding(row)?:return false
            val table=ad.optJSONArray("initialBoostSteps")?:return false
            val steps=(0 until table.length()).map{table.getInt(it)};val reward=ad.optInt("expectedJoinReward")
            val owner=CheckinRuntime.ownership.owner();val controller=AutoAccessibilityService.currentRunId
            fun safe()=!AutoAccessibilityService.stopRequested&&!blocked()&&ReserveDay.live(date)&&
                owner!=null&&owner.app=="ANA"&&owner.run==controller&&AutoAccessibilityService.currentRunId==controller&&
                CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())&&AccountSafety.authorize(svc,"bound_initial_receipt")
            fun valid(candidate:JSONObject,official:OfficialChallengeIdentity?,pending:Int):Boolean {
                val current=PendingInitialJoinStore.binding(candidate)?:return false
                val attempt=candidate.getJSONArray("ads").getJSONObject(0)
                return safe()&&current==original&&official?.boostCount==0&&
                    NativeChallengeReceiptPolicy.boundOfficialInitial(current,pending,date,
                        OfficialChallengeBinding.matches(candidate,attempt,official),closeDriver.isNativeChallengeReceipt(),reward,steps,labels())
            }
            val first=ui.officialChallengeIdentity();if(!valid(row,first,pendingCount))return false
            delay(1500);ui.refreshCache();val second=ui.officialChallengeIdentity()
            if(first==null||second==null||!first.sameParticipation(second)||!valid(row,second,pendingCount))return false
            val saved=ReliableLedger.updateChallenge(svc,date,row.getString("key")){current->
                val rows=ReliableLedger.challenges(svc,date)
                val pending=(0 until rows.length()).count{val r=rows.getJSONObject(it)
                    NativeChallengeReceiptPolicy.pendingForReview(r.optString("state"),PendingInitialJoinStore.isolated(r,date))&&!ReserveDay.handedOver(r)}
                if(!valid(current,second,pending))return@updateChallenge null
                val originalAd=current.getJSONArray("ads").getJSONObject(0);val now=System.currentTimeMillis()
                originalAd.put("officialReceiptIdentity",JSONObject().put("missionId",second.missionId).put("participationId",second.participationId)
                    .put("source",OfficialChallengeBinding.SOURCE).put("observedAt",now))
                    .put("previousFailure",originalAd.optString("reason")).put("state",AdState.REWARD_CONFIRMED.name).put("confirmed",true)
                    .put("reason","prebound_official_initial_receipt_revalidated").put("receiptObservedAt",now).put("finishedAt",now)
                    .put("afterSerial",1).put("offeredAfter",reward).put("receiptReviewRunId",runId)
                current.put("joined",true).put("boost",0).put("state","JOINED").put("offeredReward",reward)
                    .put("rewardMeaning","offered_on_real_challenge_completion_not_account_credit");current.remove("error");current
            }?:return false
            row.keys().asSequence().toList().forEach{row.remove(it)};saved.keys().forEach{key->row.put(key,saved.get(key))}
            evidence(runId,"bound_initial_receipt_after",row.toString());return true
        }
        if(!ad.optBoolean("initialJoin")||ad.optBoolean("confirmed")||ad.optString("reason")!="ad_timeout_95s")return false
        val prefix="challenge_"+ad.getString("runId")+"_"+row.getString("cat")+"_"+ad.getInt("index")+"_"
        val files=EvidenceFiles.withPrefix(svc,prefix)?:return false
        val started=ad.getLong("startedAt");val finished=ad.optLong("finishedAt")
        fun stamp(f:java.io.File)=f.name.substringAfterLast('_').substringBefore('.').toLongOrNull()?:-1L
        val reward=ad.optInt("expectedJoinReward");val table=ad.optJSONArray("initialBoostSteps")?:return false
        val steps=(0 until table.length()).map{table.getInt(it)}
        val startProof=files.filter{it.name.startsWith(prefix+"start_")&&it.extension=="txt"&&stamp(it) in started..finished}.any{f->
            val text=f.readText();val saved=runCatching{JSONObject(text.lineSequence().first())}.getOrNull()?:return@any false
            val original=saved.optJSONArray("ads")?.takeIf{it.length()==1}?.optJSONObject(0)?:return@any false
            saved.optString("key")==row.getString("key")&&saved.optString("date")==date&&original.optLong("startedAt")==started&&
                original.optString("runId")==ad.getString("runId")&&NativeChallengeReceiptPolicy.originalStartFields(text,row.getString("title"),date,reward)
        }
        val receiptProof=files.filter{it.name.startsWith(prefix+"REWARD_CONFIRMED_")&&it.extension=="txt"&&stamp(it) in started..finished}
            .firstOrNull{NativeChallengeReceiptPolicy.recordedInitialReceipt(it.readText(),reward,steps)}
        val expected=PendingInitialJoinStore.binding(row)?:return false
        val controller=AutoAccessibilityService.currentRunId;val owner=CheckinRuntime.ownership.owner()
        fun safe()=!AutoAccessibilityService.stopRequested&&!blocked()&&ReserveDay.live(date)&&
            owner!=null&&owner.app=="ANA"&&owner.run==controller&&AutoAccessibilityService.currentRunId==controller&&
            CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())&&AccountSafety.authorize(svc,"recorded_initial_receipt")
        fun liveIdentity(candidate:JSONObject):Boolean {
            val binding=PendingInitialJoinStore.binding(candidate)?:return false
            val original=candidate.getJSONArray("ads").getJSONObject(0)
            return liveBlankReturn&&NativeChallengeReceiptPolicy.liveBlankInitial(binding,candidate.optString("runId"),runId,
                original.optString("blankGoogleBackRunId"),date,svc.packageManager.getPackageInfo(svc.packageName,0).lastUpdateTime,
                safe(),original.optBoolean("blankGoogleBackRequested"),original.has("nativeRecoveryStartedAt")||original.optInt("officialPromptResumeRequests")>0)
        }
        fun valid(candidate:JSONObject,pending:Int)=safe()&&NativeChallengeReceiptPolicy.commitInitialOnce(expected,
            PendingInitialJoinStore.binding(candidate),date,pending,startProof,receiptProof!=null,
            receiptProof==null&&boundNativeIdentity(candidate),closeDriver.isNativeChallengeReceipt(),reward,steps,labels(),operatorIdentity=reviewedInitialIdentity(candidate),liveIdentity=liveIdentity(candidate)){}
        ui.refreshCache();if(!valid(row,pendingCount))return false;delay(1500);ui.refreshCache();if(!valid(row,pendingCount))return false
        val official=if(ad.has("officialBinding"))ui.officialChallengeIdentity() else null
        if(ad.has("officialBinding")&&!OfficialChallengeBinding.matches(row,ad,official))return false
        val saved=ReliableLedger.updateChallenge(svc,date,row.getString("key")){current->
            if(!safe())return@updateChallenge null
            val rows=ReliableLedger.challenges(svc,date)
            val pending=(0 until rows.length()).count{val r=rows.getJSONObject(it)
                r.optString("state") in setOf("AD_OPENING","UNCONFIRMED","JOINED")&&!PendingInitialJoinStore.isolated(r,date)&&!ReserveDay.handedOver(r)}
            val ok=NativeChallengeReceiptPolicy.commitInitialOnce(expected,PendingInitialJoinStore.binding(current),date,pending,
                startProof,receiptProof!=null,receiptProof==null&&boundNativeIdentity(current),
                closeDriver.isNativeChallengeReceipt(),reward,steps,labels(),operatorIdentity=reviewedInitialIdentity(current),liveIdentity=liveIdentity(current)){
                val original=current.getJSONArray("ads").getJSONObject(0)
                val manual=reviewedInitialIdentity(current);val direct=liveIdentity(current)
                if(official!=null)original.put("officialReceiptIdentity",JSONObject().put("missionId",official.missionId)
                    .put("participationId",official.participationId).put("source",OfficialChallengeBinding.SOURCE).put("observedAt",System.currentTimeMillis()))
                original.put("previousFailure",original.optString("reason")).put("firstUnconfirmedAt",original.optLong("finishedAt"))
                    .put("state",AdState.REWARD_CONFIRMED.name).put("confirmed",true)
                    .put("reason",if(receiptProof!=null)"original_recorded_native_initial_receipt_revalidated" else if(manual)"operator_verified_late_initial_receipt" else if(direct)"same_live_initial_receipt_after_blank_google_return" else "bound_late_native_initial_receipt_revalidated")
                    .put("afterSerial",1).put("offeredAfter",reward).put("receiptObservedAt",System.currentTimeMillis())
                    .put("receiptEvidence",receiptProof?.name?:if(manual)"operator_evidence:"+original.getJSONObject("initialReceiptReview").getString("evidenceHash") else if(direct)"original_run_direct_empty_sdk_return_and_stable_native_receipt" else "foreground_exact_task_native_initial_receipt")
                    .put("receiptReviewRunId",runId).put("finishedAt",System.currentTimeMillis())
                current.put("joined",true).put("boost",0).put("state","JOINED").put("offeredReward",reward)
                    .put("rewardMeaning","offered_on_real_challenge_completion_not_account_credit");current.remove("error")
            }
            if(ok)current else null
        }?:return false
        row.keys().asSequence().toList().forEach{row.remove(it)}
        saved.keys().forEach{key->row.put(key,saved.get(key))}
        evidence(runId,"recorded_initial_receipt_after",row.toString());return true
    }

    private fun commitReviewedBoost(date:String,row:JSONObject,ad:JSONObject,eligible:(JSONObject)->Boolean={true},change:(JSONObject,JSONObject)->Unit):Boolean {
        val expected=PendingInitialJoinStore.binding(row)?:return false
        if(expected.runId!=ad.optString("runId")||expected.index!=ad.optInt("index")||expected.startedAt!=ad.optLong("startedAt"))return false
        val saved=ReliableLedger.updateChallenge(svc,date,row.getString("key")){current->
            if(!ReserveDay.live(date)||!NativeChallengeReceiptPolicy.samePendingBoost(expected,PendingInitialJoinStore.binding(current),date))return@updateChallenge null
            val latest=current.getJSONArray("ads").getJSONObject(expected.index-1)
            if(current.optInt("offeredReward")!=row.optInt("offeredReward")||latest.optInt("offeredBefore")!=ad.optInt("offeredBefore")||
                latest.optInt("expectedOfferedAfter")!=ad.optInt("expectedOfferedAfter")||latest.optJSONArray("boostSteps")?.toString()!=ad.optJSONArray("boostSteps")?.toString())return@updateChallenge null
            if(!eligible(current))return@updateChallenge null
            change(current,latest)
            // Codex review A7 (P0): a trusted result of this same bound attempt (late receipt, read-only panel) ends its
            // interruption in the same transaction; its resume account is settled with it, never left open.
            if(ResumeQuota.attempt(current)==ResumeQuota.attemptOf(ad))ResumeQuota.settle(current)
            current
        }?:return false
        val committed=saved.getJSONArray("ads").getJSONObject(expected.index-1)
        committed.keys().forEach{key->ad.put(key,committed.get(key))}
        saved.getJSONArray("ads").put(expected.index-1,ad) // Preserve the caller's original attempt reference.
        saved.keys().forEach{key->row.put(key,saved.get(key))}
        if(!saved.has("error"))row.remove("error")
        return true
    }

    private suspend fun reconcileBoundLateAdvance(runId:String,date:String,row:JSONObject,ad:JSONObject,pendingCount:Int):Boolean {
        val saved=ad.optJSONArray("boostSteps")?:return false
        val steps=(0 until saved.length()).map{saved.getInt(it)}
        fun valid():Boolean {
            val observed=nodes()
            val nativePanel=ui.currentPackage()==pkg&&!closeDriver.isAdSurface()&&
                listOf("title_count","current_point","boost_list").all{id->observed.any{it.viewIdResourceName=="$pkg:id/$id"}}
            return !AutoAccessibilityService.stopRequested&&!blocked()&&ReserveDay.live(date)&&
                (!ad.has("nativeRecoveryStartedAt")||ad.has("officialBinding")||boundNativeIdentity(row))&&
                row.getString("date")==date&&row.optInt("offeredReward")==ad.optInt("offeredBefore")&&
                BoundLateBoostReceiptPolicy.matches(row.optString("state"),ad.optString("state"),ad.optString("reason"),
                    ad.optBoolean("confirmed"),ad.optBoolean("initialJoin"),ad.optInt("index"),row.getJSONArray("ads").length(),
                    pendingCount,ReserveDay.live(date),BoundLateBoostReceiptPolicy.departed(ad.optBoolean("adDepartureObserved"),ad.has("officialBinding"),ad.optString("dispatchPhase")),row.getInt("boost"),
                    ad.optInt("offeredBefore"),ad.optInt("expectedOfferedAfter"),steps,nativePanel,labels())
        }
        ui.refreshCache();if(!valid()||!AccountSafety.authorize(svc,"bound_late_boost_receipt"))return false
        delay(1500);ui.refreshCache();if(!valid())return false
        ui.refreshCache();if(!valid())return false
        if(ad.has("officialBinding")&&!OfficialChallengeBinding.matches(row,ad,ui.officialChallengeIdentity()))return false
        if(!commitReviewedBoost(date,row,ad){current,latest->
            latest.put("previousFailure",latest.optString("reason")).put("state",AdState.REWARD_CONFIRMED.name).put("confirmed",true)
            .put("reason","same_bound_attempt_stable_native_ordinal_and_reward_advance")
            .put("afterSerial",current.getInt("boost")+2).put("offeredAfter",latest.getInt("expectedOfferedAfter"))
            .put("receiptReviewRunId",runId).put("finishedAt",System.currentTimeMillis())
            current.put("boost",current.getInt("boost")+1).put("offeredReward",latest.getInt("expectedOfferedAfter")).put("state","JOINED");current.remove("error")
        })return false
        evidence(runId,"bound_late_official_advance_after",row.toString());return true
    }
    /** Reads the outcome through the same identity and stability checks as an official resume; dispatches nothing. */
    private suspend fun settleFromOfficialPanel(runId:String,date:String,row:JSONObject,ad:JSONObject,pendingCount:Int):Boolean {
        val saved=ad.optJSONArray("boostSteps")?:return false
        val steps=(0 until saved.length()).map{saved.getInt(it)}
        val ads=row.getJSONArray("ads")
        ui.refreshCache()
        if(!ChallengeRecoveryPolicy.panelMaySettle(row.optString("state"),ad.optString("state"),ad.optString("reason"),ad.optBoolean("confirmed"),
            ad.optBoolean("initialJoin"),ad.optInt("index"),ads.length(),pendingCount,row.optString("date")==date&&ReserveDay.live(date),
            ad.has("officialBinding"),ad.optString("dispatchPhase"),closeDriver.isRecoverableSurface(),
            (0 until ads.length()).any{ads.getJSONObject(it).optBoolean("officialNoGain")},
            OpaqueRecoveryPolicy.outcome(row.getInt("boost"),ad.optInt("offeredBefore"),ad.optInt("expectedOfferedAfter"),steps,labels()),
            ChallengeRecoveryPolicy.resumedAwaitingPanel(ad.optInt("officialPromptResumeRequests"),ad.optBoolean("resumeAbandoned"))))return false
        evidence(runId,"official_panel_settle_before",row.toString())
        // A used resume tap is settled only by reading ANA's panel (Codex review 12/06 round 2).
        val settled=awaitResumedBoost(runId,date,row,ad,steps,readOnly=ad.optInt("officialPromptResumeRequests")>=1)
        if(settled&&ad.optString("recoveryTrigger")=="official_ad_display_failed_restart_requested")loadFailureCooldown(runId)
        return settled
    }
    private suspend fun resumeOfficialInterruptedBoost(runId:String,date:String,row:JSONObject,ad:JSONObject):Boolean {
        val ads=row.getJSONArray("ads")
        // Codex review B9/A9 (P0-2): the resume is for the attempt the account is anchored on. When the tail is a newer attempt
        // only reserved (never dispatched) the prompt's owner is unclear: no tap, no close; only this card waits, others go on.
        if(ResumeQuota.attempt(row)!=ResumeQuota.attemptOf(ad)){
            evidence(runId,"official_resume_target_not_anchor","anchor="+ResumeQuota.attempt(row)+" target="+ResumeQuota.attemptOf(ad))
            holdAside(date,row);return false
        }
        val confirmedOffer=if(ReserveDay.reserving(date))JoinedChallengeResumePolicy.confirmedOffer(row,ad) else null
        val stepsJson=ad.optJSONArray("boostSteps")?:confirmedOffer?.let{ads.optJSONObject(0)?.optJSONArray("initialBoostSteps")}
        // A2: an attempt whose outcome cannot be read is set aside (only this card), never a stop for the whole run.
        if(stepsJson==null||stepsJson.length()!=5){if(!abandonResume(runId,date,row,ad,false,"steps_missing"))holdAside(date,row);return false}
        val steps=(0 until stepsJson.length()).map{stepsJson.getInt(it)}
        val pending=ChallengeStore.rows(svc,date)
        val count=(0 until pending.length()).count{val r=pending.getJSONObject(it)
            // R5b review 4: handed-over reservations still count here (an anonymous prompt could be theirs).
            if(ReserveDay.handedOver(r,date))ReserveDay.mayOwnAnonymousResume(r,date,MaxBoostCompletionStore.routed(svc,date,r.optString("key")))
            else r.optString("state") in setOf("AD_OPENING","UNCONFIRMED","JOINED")&&!PendingInitialJoinStore.isolated(r,date)}
        fun safe()=!AutoAccessibilityService.stopRequested&&!blocked()&&ReserveDay.live(date)&&AccountSafety.authorize(svc,"official_boost_resume")
        check(safe()&&row.getString("date")==date){"official_resume_binding_changed"}
        if(confirmedOffer==null&&row.optInt("offeredReward")!=ad.optInt("offeredBefore")){if(!abandonResume(runId,date,row,ad,false,"offered_baseline_changed"))holdAside(date,row);return false}
        // 12/06 user rule: the identity gates are dropped; the tap limit remains. Other candidates are logged, not a stop.
        if(count!=1)evidence(runId,"relaxed_resume_candidates","count=$count")
        check((!ad.optBoolean("confirmed")||confirmedOffer!=null)&&ad.getInt("index")==ads.length()){"official_resume_attempt_changed"}
        evidence(runId,"bound_official_resume_before",row.toString())
        return relaxedResume(runId,date,row,ad,steps,confirmedOffer)
    }
    private suspend fun loadFailureCooldown(runId:String){
        evidence(runId, "official_load_failure_cooldown", "30000ms; no ad dispatch during cooldown")
        repeat(30) { check(!AutoAccessibilityService.stopRequested&&!blocked()) { "load_recovery_cooldown_stopped" }; delay(1000) }
    }
    private fun loadFailed(ad:JSONObject)=ChallengeRecoveryPolicy.recordedLoadFailure(ad.optString("state"),ad.optString("reason"),
        ad.optString("recoveryTrigger"),ad.optString("dispatchPhase"),ad.optBoolean("initialJoin"),ad.optBoolean("confirmed"))
    /** The confirmed task removal of this attempt's own recovery: the saved stamp, or (a2ef11e records) its evidence file. */
    private fun removalProved(ad:JSONObject):Boolean {
        val started=ad.optLong("nativeRecoveryStartedAt")
        if(ad.has("nativeRecoveryRemovedAt"))return ChallengeRecoveryPolicy.removalWithin(started,ad.optLong("nativeRecoveryRemovedAt"))
        val run=ad.optString("nativeRecoveryRunId");if(!run.startsWith("CH"))return false
        val prefix="challenge_${run}_opaque_recovery_ana_task_removed_"
        return EvidenceFiles.withPrefix(svc,prefix)?.any{f->
            f.name.removePrefix(prefix).substringBefore('.').toLongOrNull()?.let{ChallengeRecoveryPolicy.removalWithin(started,it)}==true}==true
    }
    private fun loadFailureRestart(ad:JSONObject)=ChallengeRecoveryPolicy.loadFailureRestart(loadFailed(ad),ad.optString("nativeRecoveryStage"),
        ad.optString("nativeRecoveryRunId")==ad.optString("runId"),ad.optInt("officialPromptResumeRequests"),removalProved(ad))
    /** Counts one resume tap on the latest ledger row, atomically, before the click; [used] must still be the stored count. */
    private fun consumeResumeRequest(date:String,row:JSONObject,ad:JSONObject,runId:String,stage:String?,used:Int=0):Boolean {
        if(!ChallengeRecoveryPolicy.mayTapResume(used))return false
        val saved=ReliableLedger.updateChallenge(svc,date,row.getString("key")){current->
            val latest=current.getJSONArray("ads").optJSONObject(ad.getInt("index")-1)?:return@updateChallenge null
            if(current.getJSONArray("ads").length()!=ad.getInt("index")||latest.optLong("startedAt")!=ad.optLong("startedAt")||
                latest.optString("runId")!=ad.optString("runId")||latest.optBoolean("confirmed"))return@updateChallenge null
            // Codex review B8/A8 (2): the account is debited only for the attempt it is anchored on; a target that is not that
            // attempt (ownership unclear) is refused here, so the count, the ad's mirror and the sent record name one ad.
            if(ResumeQuota.attempt(current)!=ResumeQuota.attemptOf(ad))return@updateChallenge null
            // Codex review A5: one account for the interruption (whichever entry counted before), the stop, the restart after
            // the previous tap and ownership all checked inside this transaction (the lock requestStop takes).
            if(resumeTapRefused(date,current))return@updateChallenge null
            val n=ResumeQuota.consume(current,used,AutoAccessibilityService.stopRequested)?:return@updateChallenge null
            if(stage!=null)latest.put("nativeRecoveryStage",stage)
            // The attempt's own count mirrors the account (older readers: panel reads, restart navigation gates).
            latest.put("officialPromptResumeRequests",n).put("officialPromptResumeAt",System.currentTimeMillis()).put("officialPromptResumeRunId",runId)
            current
        }?:return false
        val latest=saved.getJSONArray("ads").getJSONObject(ad.getInt("index")-1)
        latest.keys().forEach{key->ad.put(key,latest.get(key))}
        row.put(ResumeQuota.FIELD,saved.optJSONObject(ResumeQuota.FIELD))
        return true
    }

    /** The existing panel can prove a late advance; an anonymous prompt is never used to do this. */
    private suspend fun reviewDeferredAdvancedPanel(runId:String,date:String):Boolean {
        val owner=CheckinRuntime.ownership.owner()?:return false
        fun sameOwner()=owner.app=="ANA"&&owner.run==AutoAccessibilityService.currentRunId&&
            CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())&&
            TokyoDate.of()==date&&ReserveDay.active==null&&!blocked()&&!AutoAccessibilityService.stopRequested&&
            !LimitedVideoHold.active(svc,date)&&AccountSafetyStore.pending(svc)==null&&
            ui.currentPackage()==pkg&&!closeDriver.isRecoverableSurface()&&officialResumePrompt()==null
        if(!sameOwner())return false
        val rows=todayRows(date)
        if(rows.none{resumeAbandoned(it)})return false
        val shown=ui.officialChallengeIdentity()?:return false
        val row=ChallengeRecoveryPolicy.deferredAdvancedOwner(rows,date,shown)?:return false
        val ad=ResumeQuota.anchor(row)?:return false
        val args=ad.optJSONArray("boostSteps")?.takeIf{it.length()==5}?:return false
        if(UnassignedResumeBudget.used(svc,date,row)>0||!sameOwner())return false
        val stepValues=(0 until args.length()).map{args.getInt(it)}
        if(OpaqueRecoveryPolicy.outcome(row.optInt("boost"),ad.optInt("offeredBefore"),
                ad.optInt("expectedOfferedAfter"),stepValues,labels())!="ADVANCED")return false
        val settled=awaitResumedBoost(runId,date,row,ad,stepValues,readOnly=true,deferredAdvance=::sameOwner)
        if(settled)Logger.i("CHBOOST","run=$runId deferred_resume_reconciled_without_tap")
        return settled
    }

    /** One outcome loop for both cold rebuild and an observed official resume; never dispatches a replacement ad. */
    private suspend fun awaitResumedBoost(runId:String,date:String,row:JSONObject,ad:JSONObject,steps:List<Int>,
        readOnly:Boolean=false,deferredAdvance:(()->Boolean)?=null,afterOfficialResume:Boolean=false):Boolean {
        fun safe()=!AutoAccessibilityService.stopRequested&&!blocked()&&ReserveDay.live(date)&&
            (deferredAdvance?.invoke()?:true)&&AccountSafety.authorize(svc,"official_boost_resume")
        val resumeDispatchedAt=android.os.SystemClock.elapsedRealtime()
        val until=android.os.SystemClock.elapsedRealtime()+45_000
        while(android.os.SystemClock.elapsedRealtime()<until){
            if(deferredAdvance?.invoke()==false)return false;check(safe()){"official_resume_stopped"};delay(600);ui.refreshCache()
            if(readOnly&&closeDriver.isRecoverableSurface()){
                // Codex review 12/06 round 2: a late panel read never closes, backs out of or watches an ad surface.
                evidence(runId,"official_panel_settle_ad_surface_left_untouched",row.toString());return false
            }
            if(closeDriver.isRecoverableSurface()){
                evidence(runId,"bound_official_resume_existing_ad",row.toString())
                return watch(runId,date,row,null,false,ad)
            }
            val proposed=OpaqueRecoveryPolicy.outcome(row.getInt("boost"),ad.getInt("offeredBefore"),ad.getInt("expectedOfferedAfter"),steps,labels())?:continue
            if(proposed=="NO_GAIN"&&android.os.SystemClock.elapsedRealtime()-resumeDispatchedAt<15_000)continue
            val official=if(ad.has("officialBinding"))ui.officialChallengeIdentity() else null
            val identityBound=if(ad.has("officialBinding"))OfficialChallengeBinding.matches(row,ad,official) else boundNativeIdentity(row)
            val outcome=if(identityBound)OpaqueRecoveryPolicy.outcome(row.getInt("boost"),ad.getInt("offeredBefore"),ad.getInt("expectedOfferedAfter"),steps,labels()) else null
            if(outcome==null||deferredAdvance!=null&&outcome!="ADVANCED"&&!afterOfficialResume)continue
            val loading=nodes().any{n->val b=Rect();n.getBoundsInScreen(b);ChallengeRecoveryPolicy.blockingOfficialLoading(n.viewIdResourceName,n.className.toString(),b.contains(svc.resources.displayMetrics.widthPixels/2,svc.resources.displayMetrics.heightPixels/2))}
            if(outcome=="NO_GAIN"&&ad.has("officialBinding")&&official?.boostCount!=ad.getJSONObject("officialBinding").optInt("boostBefore"))continue
            if(outcome=="NO_GAIN"&&!ChallengeRecoveryPolicy.officialNoGainReady(android.os.SystemClock.elapsedRealtime()-resumeDispatchedAt,loading))continue
            delay(1500);if(deferredAdvance?.invoke()==false)return false;check(safe()){"official_resume_stopped"};ui.refreshCache()
            val stableOfficial=if(ad.has("officialBinding"))ui.officialChallengeIdentity() else null
            val stableIdentity=if(ad.has("officialBinding"))OfficialChallengeBinding.matches(row,ad,stableOfficial)&&
                (outcome!="NO_GAIN"||stableOfficial?.boostCount==ad.getJSONObject("officialBinding").optInt("boostBefore")) else boundNativeIdentity(row)
            // Codex review 12/06 C: one node snapshot gives both the final values and the loading-cover state.
            val finalNodes=nodes()
            val finalLabels=finalNodes.map{ui.label(it)}.filter{it.isNotBlank()}
            val finalLoading=finalNodes.any{n->val b=Rect();n.getBoundsInScreen(b);ChallengeRecoveryPolicy.blockingOfficialLoading(n.viewIdResourceName,n.className.toString(),b.contains(svc.resources.displayMetrics.widthPixels/2,svc.resources.displayMetrics.heightPixels/2))}
            if(closeDriver.isRecoverableSurface()||!stableIdentity||finalLoading||
                OpaqueRecoveryPolicy.outcome(row.getInt("boost"),ad.getInt("offeredBefore"),ad.getInt("expectedOfferedAfter"),steps,finalLabels)!=outcome)continue
            // Codex B18j round 2 (3): a reservation's resumed 5th is recorded only on ANA's own max copy in the stable frame,
            // the same evidence the normal reservation receipt needs.
            if(outcome=="ADVANCED"&&(ReserveDay.reserving(date)||ReserveDay.handedOver(row,date)||deferredAdvance!=null)&&
                row.getInt("boost")==4&&!MaxBoostDialogPolicy.hasCopy(finalLabels))continue
            val finalOffered=ChallengeSignals.offeredReward(finalLabels)
            if(deferredAdvance?.invoke()==false)return false
            if(!commitReviewedBoost(date,row,ad,eligible={ current ->
                deferredAdvance==null||(!AutoAccessibilityService.stopRequested&&TokyoDate.of()==date&&
                    ChallengeRecoveryPolicy.deferredPanelOwner(listOf(current),date,stableOfficial,afterOfficialResume)!=null)
            }){current,latest->
                latest.put("previousFailure",latest.optString("reason")).put("finishedAt",System.currentTimeMillis()).put("officialPromptOutcome",outcome)
                .put("offeredAfter",finalOffered)
            if(outcome=="ADVANCED"){
                latest.put("state",AdState.REWARD_CONFIRMED.name).put("confirmed",true).put("afterSerial",current.getInt("boost")+2)
                    .put("reason","bound_official_resume_confirms_boost_advance")
                current.put("boost",current.getInt("boost")+1).put("offeredReward",latest.getInt("expectedOfferedAfter"))
            }else{
                latest.put("state",AdState.FAILED.name).put("confirmed",false).put("officialNoGain",true)
                    .put("reason","official_resumed_session_confirms_boost_not_applied")
            }
            if(latest.has("resumeAbandoned"))latest.put("resumeAbandoned",false)
            if(deferredAdvance!=null)latest.put("resumeDeferredOutcomeObserved",outcome)
            val finalParked=deferredAdvance!=null&&outcome=="ADVANCED"&&current.optInt("boost")==5
            current.put("state",if(finalParked)"BOOST_MAX_CONFIRMED" else "JOINED").remove("error")
            if(finalParked)current.put("maxFinalPending",true)
            })return false
            evidence(runId,"bound_official_resume_outcome_after",row.toString());return true
        }
        evidence(runId,"bound_official_resume_unconfirmed",row.toString());return false
    }

    /** Debug-only continuation of the exact pilot panel reviewed on-device; never adopts arbitrary dialogs in release. */
    suspend fun continuePilot(runId: String, cat: Cat, reviewedNoGain: Boolean = false, reviewedReceipt: Boolean = false, reviewedInitial: Boolean = false, reviewedTitle: String? = null): String {
        val date = TokyoDate.of()
        val a = ChallengeStore.rows(svc, date)
        val row = (0 until a.length()).map { a.getJSONObject(it) }.single {
            it.getString("cat") == cat.name && it.getString("state") in setOf("PILOT_JOIN_CONFIRMED", "UNCONFIRMED")
        }
        try {
            if (row.getString("state") == "UNCONFIRMED") {
                val ads = row.getJSONArray("ads")
                val last = ads.getJSONObject(ads.length() - 1)
                check(ChallengeRecoveryPolicy.reviewableFailure(last.optString("reason"), last.getBoolean("initialJoin")) &&
                    (reviewedInitial == last.getBoolean("initialJoin"))) { "pilot_recovery_not_applicable" }
                if (reviewedInitial) {
                    check(BuildConfig.DEBUG && reviewedTitle == row.getString("title") && ads.length() == 1) { "operator_initial_title_review_required" }
                    val proof = initialBaselineProof(row, last) ?: error("original_initial_start_and_departure_proof_missing")
                    val valid = { InitialJoinReceiptPolicy.matches(proof.first, proof.second, labels()) }
                    check(valid()) { "official_late_initial_receipt_not_verified" }; delay(1500)
                    check(valid()) { "official_late_initial_receipt_not_stable" }
                    last.put("previousFailure", last.optString("reason")).put("state", AdState.REWARD_CONFIRMED.name)
                        .put("confirmed", true).put("reason", "reviewed_late_official_initial_join_receipt")
                        .put("afterSerial", 1).put("offeredAfter", proof.first).put("reviewRunId", runId)
                        .put("reviewedAt", System.currentTimeMillis()).put("expectedJoinReward", proof.first)
                        .put("initialBoostSteps", JSONArray(proof.second)).put("initialProofSource", "original_start_and_playing_evidence_with_operator_exact_title_review")
                    row.put("joined", true).put("boost", 0).put("state", "JOINED").put("offeredReward", proof.first)
                        .put("rewardMeaning", "offered_on_real_challenge_completion_not_account_credit"); row.remove("error")
                    ChallengeStore.save(svc, date, row)
                    evidence(runId, "official_initial_receipt_review_after", row.toString())
                } else if (reviewedReceipt) {
                    check(BuildConfig.DEBUG) { "operator_review_debug_only" }
                    val valid = { ChallengeSignals.reviewedAdvance(row.getInt("boost"), last.getInt("offeredBefore"), last.getInt("expectedOfferedAfter"), labels()) }
                    check(valid()) { "official_late_advance_not_verified" }
                    delay(1500); check(valid()) { "official_late_receipt_not_stable" }
                    last.put("previousFailure", last.optString("reason")).put("state", AdState.REWARD_CONFIRMED.name)
                        .put("reason", "reviewed_late_official_boost_receipt").put("confirmed", true)
                        .put("offeredAfter", last.getInt("expectedOfferedAfter")).put("afterSerial", row.getInt("boost") + 2)
                        .put("reviewRunId", runId).put("reviewedAt", System.currentTimeMillis())
                    row.put("boost", row.getInt("boost") + 1).put("offeredReward", last.getInt("expectedOfferedAfter"))
                        .put("state", "JOINED"); row.remove("error")
                    ChallengeStore.save(svc, date, row)
                    evidence(runId, "official_late_receipt_review_after", row.toString())
                } else if (reviewedNoGain) {
                    check(BuildConfig.DEBUG && (0 until ads.length()).none { ads.getJSONObject(it).optBoolean("officialNoGain") }) { "review_or_compensation_limit" }
                    val valid = { ChallengeSignals.reviewedNoGain(row.getInt("boost"), last.getInt("offeredBefore"), last.getInt("expectedOfferedAfter"), labels()) }
                    check(valid()) { "official_resume_no_gain_not_verified" }
                    delay(1500); check(valid()) { "official_resume_panel_not_stable" }
                    evidence(runId, "official_no_gain_review_before", row.toString())
                    last.put("previousFailure", last.optString("reason")).put("state", AdState.FAILED.name)
                        .put("reason", "official_resumed_session_confirms_boost_not_applied")
                        .put("officialNoGain", true).put("offeredAfter", last.getInt("offeredBefore"))
                        .put("reviewRunId", runId).put("reviewedAt", System.currentTimeMillis())
                    row.put("state", "JOINED"); row.remove("error")
                    ChallengeStore.save(svc, date, row)
                    evidence(runId, "official_no_gain_review_after", row.toString())
                } else check(watch(runId, date, row, null, false, last)) { "existing_ad_receipt_not_confirmed" }
            } else {
                check(ChallengeSignals.joined(labels()) && ChallengeSignals.nextBoost(labels()) == 1) { "pilot_panel_changed" }
                val offered = ChallengeSignals.offeredReward(labels()) ?: error("pilot_reward_missing")
                if (row.has("offeredReward")) check(offered == row.getInt("offeredReward")) { "pilot_reward_changed" }
                else {
                    row.put("offeredReward", offered).put("baselineSource", "reviewed_official_pilot_panel_after_confirmed_join")
                    ChallengeStore.save(svc, date, row)
                    evidence(runId, "pilot_resume_baseline", row.toString())
                }
            }
            boost(runId, date, row, 7,AutomationEngine(svc,Prefs.loadBlocking(svc)))
            return ChallengeStore.summary(svc, date)
        } catch (t: Exception) {
            evidence(runId, "pilot_continue_error", t.toString())
            return "试运行叠加中止：${t.message}\n" + ChallengeStore.summary(svc, date)
        }
    }

    private suspend fun processChallenge(engine: AutomationEngine, runId: String, date: String, card: ChallengeCard,
        adBudget: Int, pilot: Boolean, rejoinRow: JSONObject? = null): Boolean {
        if(!TravelSelection.enabled(svc,card.cat)){TravelSelection.audit(svc,date,runId,card.cat);return false}
        if (rejoinRow==null&&ChallengeStore.find(svc,date,card.key)?.optJSONArray("ads")?.length()?.let{it>0}==true) return false
        check(!AutoAccessibilityService.stopRequested && !blocked() && ReserveDay.live(date)) { "stopped_or_date_changed" }
        check(withTimeoutOrNull(20_000L){engine.openChallenge(card)}==true) { "target_detail_unreachable_" + card.cat }
        // 12/06 Codex review C: the detail title's distance is read like the scan read it (a tag's own number is not it).
        // Codex review B3: the node's text is compared as the full normalized title (a tagged or full-width title included).
        check(nodes().any { Cards.sameListTitle(ui.label(it),card.title) && Cards.fromTodayTitle(ui.label(it))?.meters==card.meters }) { "detail_identity_mismatch" }
        check(labels().any { AnaCalendarDate.same(it, date) }) { "detail_date_mismatch" }
        val join = byId("button_join_boost") ?: error("observed_video_join_button_missing")
        val row = rejoinRow ?: JSONObject().put("key", card.key).put("date", date).put("cat", card.cat.name).put("title", card.title)
            .put("meters", card.meters).put("runId", runId).put("joined", false).put("boost", 0).put("state", "READY").put("ads", JSONArray())
        val joined=watch(runId,date,row,join,true)
        if(!joined&&!TravelSelection.enabled(svc,card.cat)){TravelSelection.audit(svc,date,runId,card.cat);return false}
        check(joined) { "join_not_confirmed_" + card.cat }
        if (pilot) { row.put("state", "PILOT_JOIN_CONFIRMED"); ChallengeStore.save(svc, date, row); return true }
        boost(runId, date, row, adBudget,engine)
        return false
    }

    /**
     * The video join key itself (R5b): 「動画を見てNpt〜に参加予約」 during a reservation pass, never that on a today card.
     * A today detail without the suffix node keeps its old behaviour; a reservation requires it.
     */
    private fun joinKeyMatches(date:String):Boolean {
        val suffix=byId("button_join_boost_suffix_text")?.let{Dist.normalize(ui.label(it)).trim()}
        return if(ReserveDay.reserving(date))suffix!=null&&suffix.endsWith("参加予約")&&byId("button_join_boost")?.isClickable==true
            else suffix==null||!suffix.contains("予約")
    }

    /**
     * R5b: reserve ONE tomorrow card with the video key and Boost it to 5/5 on the spot, from its detail already opened on
     * the 明日 page. The same [watch] / [boost] / max-dialog code as a today card; the row lives under the target day and is
     * written before the first dispatch. Never the free 「Nptに参加予約」 (5 pt, no Boost). Returns the saved row.
     */
    suspend fun reserveCard(engine:AutomationEngine,runId:String,pass:ReserveDay.Pass,card:ChallengeCard,adBudget:Int=6):JSONObject {
        val date=pass.target
        check(ReserveDay.active==pass&&ReserveDay.live(date)&&!AutoAccessibilityService.stopRequested&&!blocked()){"tomorrow_reserve_stopped"}
        // R5b review 3: the 23:23 stop comes before any row or ad is written, so a card it stops keeps its next-day join.
        check(ReserveDay.mayDispatch(TomorrowClock.nowMinute())){"tomorrow_reserve_dispatch_window_closed"}
        check(runId.startsWith("CH")){"reserve_child_run_id_invalid"}
        check(TravelSelection.enabled(svc,card.cat)){"category_off"}
        // One attempt per card and target day, whatever happened to it: never a second reservation video.
        check(ChallengeStore.find(svc,date,card.key)==null){"tomorrow_card_already_recorded"}
        ui.refreshCache()
        check(card.meters!=null&&card.meters>0&&byId("text_name")?.let{ui.label(it)}==card.title&&Dist.parse(card.title)?.meters==card.meters){"detail_identity_mismatch"}
        check(ReserveDay.detailDate(byId("text_date")?.let{ui.label(it)},labels(),date)){"detail_date_mismatch"}
        check(byId("text_attended")==null){"detail_already_joined_or_reserved"}
        check(joinKeyMatches(date)){"video_reserve_key_not_verified"}
        val join=byId("button_join_boost")?:error("observed_video_reserve_button_missing")
        val row=JSONObject().put("key",card.key).put("date",date).put("cat",card.cat.name).put("title",card.title)
            .put("meters",card.meters).put("runId",runId).put("joined",false).put("boost",0).put("state","READY").put("ads",JSONArray())
            .put("reserveSource",ReserveDay.SOURCE).put("reserveRunDay",pass.runDay).put("reserveRun",pass.run)
        try {
            val joined=watch(runId,date,row,join,true)
            if(joined)boost(runId,date,row,adBudget,engine)
        } finally {
            active=null;activeRow=null
        }
        return ChallengeStore.find(svc,date,card.key)?:row
    }

    /** Only the already parked old attempt gets this one controlled startup opportunity. */
    internal suspend fun recoverParkedAtStartup(runId:String,date:String):ParkedResumeStartup.Outcome {
        val owners=openResumeRows(date)
        val parkedRows=owners.filter{ChallengeRecoveryPolicy.untappedParked(it,date)}
        if(parkedRows.isEmpty())return ParkedResumeStartup.Outcome.UNCHANGED
        val parked=parkedRows.singleOrNull()?:run {
            ui.refreshCache()
            return if(resumeCaptionPresent())ParkedResumeStartup.Outcome.SHARED_WAIT else ParkedResumeStartup.Outcome.UNCHANGED
        }
        val owner=CheckinRuntime.ownership.owner()
        fun liveOwner()=ReserveDay.active==null&&AutoAccessibilityService.activeRoutineDay()==date&&TokyoDate.of()==date&&
            !blocked()&&!AutoAccessibilityService.stopRequested&&owner!=null&&owner.app=="ANA"&&
            owner.run==runId&&AutoAccessibilityService.currentRunId==runId&&
            CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())&&
            !LimitedVideoHold.active(svc,date)&&AccountSafetyStore.pending(svc)==null
        fun live()=liveOwner()&&!MaxBoostCoordinator.visible(svc)&&!MaxBoostCoordinator.hasPending(svc,date)
        if(live()&&ui.currentPackage()!=pkg)
            StartupFlow(svc).prepare(runId,launch=true,allowLoginSubmission=false,recordLogin=false)
        fun keys(rows:List<JSONObject>)=rows.map{it.optString("key")+"|"+ResumeQuota.attempt(it)}.sorted()
        fun plan(rows:List<JSONObject>):Boolean = live()&&keys(rows)==keys(owners)&&
            ChallengeRecoveryPolicy.parkedOwnersAllowProbe(rows,parked,date){UnassignedResumeBudget.used(svc,date,it)}
        fun clean():Boolean {
            ui.refreshCache()
            if(!liveOwner()||!cleanIsolationPage()||ui.currentPackage()!=pkg)return false
            val nodes=ui.foregroundNodes().filter{it.isVisibleToUser}
            return !resumeCaptionPresent()&&ReserveHandover.listOrHome(
                nodes.mapNotNull{it.viewIdResourceName}.toSet(),nodes.map{ui.label(it)})
        }
        return ParkedResumeStartup.run(object:ParkedResumeStartup.Port {
            override fun surface():ParkedResumeStartup.Surface {
                ui.refreshCache()
                val id=resumeMessageWindow()
                return ParkedResumeStartup.nativeSurface(id!=null||resumeCaptionPresent(),
                    id!=null&&live()&&singleUnobscuredResumeWindow(id))
            }
            override suspend fun readExistingPanel():Boolean = live()&&reviewDeferredAdvancedPanel(runId,date)
            override fun canUseOriginalQuota()=plan(openResumeRows(date))
            override suspend fun requestOneExistingResume():Boolean {
                val exact=ChallengeStore.find(svc,date,parked.optString("key"))?:return false
                if(ResumeQuota.attempt(exact)!=ResumeQuota.attempt(parked)||!plan(openResumeRows(date)))return false
                val row=openUnassignedResume(runId,date,listOf(exact),parkedOnly=true,
                    probeReady={node,r->live()&&singleUnobscuredResumeWindow(node.windowId,node,r)}) {
                    openResumeRows(date).takeIf(::plan).orEmpty()
                }?:return false
                Logger.i("CHBOOST","run=$runId parked_resume_native_result_verified key="+row.optString("key"))
                return true
            }
            override suspend fun leaveVerifiedDetail():Boolean {
                ui.refreshCache()
                if(clean())return true
                if(!liveOwner()||resumeCaptionPresent()||closeDriver.isRecoverableSurface())return false
                val target=ResumeQuota.anchor(parked)?.let{OfficialChallengeBinding.participation(parked,it)}?:return false
                val shown=ui.officialChallengeIdentity()?.takeIf{target.sameParticipation(it)}?:return false
                val id=ui.root()?.windowId?:return false
                val nodes=ui.foregroundNodes().filter{it.isVisibleToUser&&it.windowId==id&&it.packageName?.toString()==pkg}
                val current=ChallengeStore.find(svc,date,parked.optString("key"))?:return false
                if(ChallengeRecoveryPolicy.parkedTravelRoute(current,date,shown,nodes.map(ui::label))!=null){
                    if(!liveOwner()||ui.officialChallengeIdentity()!=shown||ui.root()?.windowId!=id||resumeCaptionPresent())return false
                    parkedTravel=ParkedTravel(runId,date,current.getString("key"),ResumeQuota.attempt(current),id)
                    return true // The ordinary travel controller owns the next action and MAX/cross-category route.
                }
                if(!HomeNavigationPolicy.nativeDetail(ui.currentPackage(),nodes.map{ui.label(it)},
                        nodes.mapNotNull{it.viewIdResourceName?.substringAfterLast('/')}.toSet()))return false
                val close=nodes.singleOrNull{it.isEnabled&&it.viewIdResourceName==(pkg+":id/close")}?:return false
                if(!live()||ui.officialChallengeIdentity()!=shown)return false
                if(!tapSent(close){live()&&ui.root()?.windowId==id&&resumeMessageWindow()==null})return false
                delay(900)
                return clean()
            }
            override fun navigable()=clean()
        })
    }

    // 12/29 user「看视频并加满」: the limited cards' Boost ([LimitedBooster]) uses this controller's restart, prompt and clean-page checks.
    /** ANA shows an unfinished Boost (dialog or 「再開する」) that no travel card or reservation of the ledger can own, or [marked] ours. */
    internal fun limitedBoostLeft(date:String,marked:Boolean):Boolean {
        if(ReserveDay.active!=null||TokyoDate.of()!=date||blocked()||AutoAccessibilityService.stopRequested)return false
        ui.refreshCache()
        if(officialResumePrompt()==null&&ChallengeSignals.nextBoost(labels())==null&&!MaxBoostDialogPolicy.hasCopy(labels()))return false
        return limitedDays(date).all{day->openResumeRows(day).isEmpty()&&(marked||
            LimitedBoostPolicy.noLedgerOwner(todayRows(day),day){MaxBoostCompletionStore.routed(svc,day,it.optString("key"))})}
    }
    /** This evening's reservations are in tomorrow's rows. */
    private fun limitedDays(date:String)=listOf(date,java.time.LocalDate.parse(date).plusDays(1).toString())
    internal fun ledgerOwns(date:String,shown:LimitedBoostView)=limitedDays(date).any{LimitedBoostPolicy.ledgerOwns(todayRows(it),shown)}
    internal fun limitedCleanPage():Boolean{ui.refreshCache();return officialResumePrompt()==null&&cleanIsolationPage()}
    /** [mission]: the card this step joined; a dialog of any other card, or of one in the ledger, is not taken. */
    internal suspend fun resumeLimitedBoost(runId:String,date:String,restart:Boolean,mission:Long?):LimitedResume {
        if(restart&&!restartAnaForResume(runId,date))return LimitedResume.FAILED
        val button=awaitResumePrompt(15)?:return if(cleanIsolationPage())LimitedResume.NO_PROMPT else LimitedResume.FAILED
        val window=button.windowId
        val sent=tapSent(button){!blocked()&&TokyoDate.of()==date&&officialResumePrompt()?.windowId==window}
        Logger.i("LIMITED","run=$runId limited_boost_resume_tap sent=$sent restart=$restart")
        if(sent)repeat(12){delay(600);ui.refreshCache();val shown=ui.officialChallengeIdentity();val count=shown?.boostCount;val part=shown?.participationId
            if(shown!=null&&count!=null&&part!=null)return if((mission==null||mission==shown.missionId)&&!ledgerOwns(date,LimitedBoostView(shown.missionId,part,count,false)))LimitedResume.PANEL else LimitedResume.FAILED}
        return LimitedResume.FAILED
    }
    /** 12/06 user rule: only after the five resume attempts, and never while a travel card or reservation could own the prompt. */
    internal suspend fun declineLimitedResume(date:String):Boolean {
        ui.refreshCache()
        val window=officialResumePrompt()?.windowId?:return limitedAdGone()
        if(limitedDays(date).any{openResumeRows(it).isNotEmpty()})return false
        val no=nodes().singleOrNull{it.windowId==window&&it.viewIdResourceName=="android:id/button2"&&it.isEnabled&&ui.label(it)=="やめる"}?:return false
        if(!tapSent(no){!blocked()&&TokyoDate.of()==date&&officialResumePrompt()?.windowId==window})return false
        repeat(12){delay(500);ui.refreshCache();if(officialResumePrompt()==null&&limitedAdGone())return true}
        return false
    }
    /**
     * User 12/29: a limited card never holds up the other tasks. ANA's own screen with no ad, no prompt and no Boost dialog is enough
     * to go on; a sign-in offer or notice on it is the startup check's, which runs before the daily ads anyway.
     */
    private fun limitedAdGone():Boolean {
        val shown=labels()
        return !blocked()&&!AutoAccessibilityService.stopRequested&&ui.currentPackage()==pkg&&shown.isNotEmpty()&&officialResumePrompt()==null&&
            !AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)&&!closeDriver.isRecoverableSurface()&&
            !ChallengeSignals.dialog(shown)&&!MaxBoostDialogPolicy.hasCopy(shown)
    }
    internal suspend fun restartLimited(runId:String,date:String)=restartAnaForResume(runId,date)&&run{delay(3000);declineLimitedResume(date)}

    /** Routes a captured native interrupted-Boost prompt before the main routine can advance past STARTUP. */
    suspend fun resumeAtRoutineStartup(runId:String,date:String):Boolean {
        if(ReserveDay.active!=null || AutoAccessibilityService.activeRoutineDay()!=date ||
            TokyoDate.of()!=date || blocked() || LimitedVideoHold.active(svc,date))return false
        ui.refreshCache()
        if(officialResumePrompt()==null)return false
        val owners=openResumeRows(date)
        if(owners.any { !ChallengeRecoveryPolicy.mayTapResume(ResumeQuota.counted(it)+UnassignedResumeBudget.used(svc,date,it)) })
            return false
        val candidates=owners.filter { row ->
            val cat=Cat.ofName(row.optString("cat"))
            val ads=row.optJSONArray("ads")
            val ad=ads?.optJSONObject(ads.length()-1)
            cat!=null&&TravelSelection.enabled(svc,cat)&&row.optString("date")==date&&
                row.optBoolean("joined")&&!heldAside(row)&&row.optInt("boost",-1) in 0..4&&ad!=null&&
                OfficialChallengeBinding.participation(row,ad)!=null
        }
        // Even a single candidate is not proof: ask ANA to reopen its own session, then match the stable official IDs.
        // All possible owners participate in the existing durable five-tap account; never replay a login ad here.
        val row=openUnassignedResume(runId,date,candidates) { openResumeRows(date)+candidates } ?: return false
        if(ReserveDay.active!=null || AutoAccessibilityService.activeRoutineDay()!=date ||
            TokyoDate.of()!=date || blocked() || LimitedVideoHold.active(svc,date))return false
        val official=ui.officialChallengeIdentity() ?: return false
        val ads=row.optJSONArray("ads") ?: return false
        val ad=ads.optJSONObject(ads.length()-1) ?: return false
        if(OfficialChallengeBinding.participation(row,ad)?.sameParticipation(official)!=true ||
            official.boostCount!=row.optInt("boost"))return false
        Logger.i("CHBOOST","run=$runId startup_resume_identity_verified")
        try {
            boost(runId,date,row,6,AutomationEngine(svc,Prefs.loadBlocking(svc)),startupHandover=ReserveDay.handedOver(row,date))
        } finally { active=null;activeRow=null }
        val current=ChallengeStore.find(svc,date,row.getString("key")) ?: return false
        if(current.optInt("boost")!=5)return false
        Logger.i("CHBOOST","run=$runId startup_resume_boost_max_confirmed")
        return true
    }

    /**
     * 12/06 22:44 (user rule, resume-prompt-relaxed): in the evening pass ANA's 「ブーストを再開しますか？」 for this pass's own
     * interrupted reservation is answered 「再開する」 through today's official loop (at most five taps, ANA restarted between
     * them, set aside after five), and the card is then boosted on to 5/5 in the same pass. Never やめる: a reservation not
     * resumed tonight counts as joined tomorrow and can no longer be boosted. Null: nothing of this pass to resume.
     */
    suspend fun resumeReservedInterrupted(engine:AutomationEngine,runId:String,pass:ReserveDay.Pass,adBudget:Int=6,
        restartedAfterAd:Boolean=false):JSONObject? {
        val date=pass.target
        check(ReserveDay.active==pass&&ReserveDay.live(date)&&!AutoAccessibilityService.stopRequested&&!blocked()){"tomorrow_reserve_stopped"}
        check(ReserveDay.mayDispatch(TomorrowClock.nowMinute())){"tomorrow_reserve_dispatch_window_closed"}
        ui.refreshCache()
        if(officialResumePrompt()==null)return null
        val rows=ChallengeStore.rows(svc,date)
        // Only this pass's own joined reservation. A unique candidate can have an outstanding ad or a confirmed prior receipt.
        val open=(0 until rows.length()).map{rows.getJSONObject(it)}.filter{r->
            r.optString("reserveSource")==ReserveDay.SOURCE&&r.optString("reserveRunDay")==pass.runDay&&r.optBoolean("joined")&&
                r.optInt("boost") in 0..4&&r.optJSONArray("ads")?.let{a->
                    val last=a.optJSONObject(a.length()-1)?:return@let false
                    !last.optBoolean("confirmed")||JoinedChallengeResumePolicy.confirmedOffer(r,last)!=null
                }==true}
        if(open.isEmpty())return null
        // 12/17 13:52: with one open reservation the ledger was asked whose prompt it is, and two finished cards kept 「再開する」 from
        // ever being tapped. ANA is asked instead, the way that worked on 12/07, 12/08, 12/15 and 12/16: tap, then read its panel.
        val row = openUnassignedResume(runId, date, open, restartedAfterAd) { open } ?: return null
        Logger.i("TOMORROW", "run=$runId resume_reserved key="+row.getString("key")+" resumed=true")
        try { boost(runId,date,row,adBudget,engine) }
        finally { active=null;activeRow=null }
        return ChallengeStore.find(svc,date,row.getString("key"))?:row
    }

    /**
     * 12/26 12:27: the video reservation's own receipt was on screen but had not been recorded, so no joined row owned it and
     * every category stayed blocked. The receipt is recorded now, by the same rules as on time ([ReservedReceiptPolicy]).
     */
    private suspend fun adoptVisibleReserveReceipt(runId:String,pass:ReserveDay.Pass,shown:OfficialChallengeIdentity,live:()->Boolean) {
        fun owner():JSONObject? {
            val a=ReliableLedger.challengesForDisplay(svc,pass.target);val t=ReliableLedger.challengesForDisplay(svc,pass.runDay)
            return ReservedReceiptPolicy.owner((0 until a.length()).map{a.getJSONObject(it)},(0 until t.length()).map{t.getJSONObject(it)},
                pass.runDay,shown,labels())
        }
        val key=owner()?.optString("key")?:return
        delay(1000);ui.refreshCache()
        if(!live()||closeDriver.isAdSurface()||ui.officialChallengeIdentity()!=shown||owner()?.optString("key")!=key)return
        val saved=ReliableLedger.updateChallenge(svc,pass.target,key){row->
            row.takeIf{live()&&ReservedReceiptPolicy.confirm(it,shown,System.currentTimeMillis())}
        }
        saved?.let{evidence(runId,"visible_reserve_receipt_recorded",it.toString())}
        Logger.i("TOMORROW","run=$runId visible_reserve_receipt_recorded="+(saved!=null)+" key=$key")
    }

    /** ANA may return the bound Boost offer directly after closing its SDK window, without an anonymous prompt. */
    suspend fun resumeVisibleReservation(engine:AutomationEngine,runId:String,pass:ReserveDay.Pass):JSONObject? {
        val date=pass.target
        fun live()=ReserveDay.active==pass&&ReserveDay.live(date)&&!reserveResumeClosed(date)&&
            !LimitedVideoHold.active(svc,pass.runDay)&&!AutoAccessibilityService.stopRequested&&!blocked()&&
            AccountSafety.authorize(svc,"visible_reservation_boost")
        ui.refreshCache()
        val next=ChallengeSignals.nextBoost(labels())
        // 12/17 14:57: the fifth ad closed after its 95 s were up, so ANA's 5/5 panel is open while the ledger still says 4.
        val maxed=next==null&&MaxBoostCoordinator.visible(svc)
        if(!live()||ui.currentPackage()!=pkg||closeDriver.isAdSurface()||officialResumePrompt()!=null||
            !maxed&&(next==null||next !in 1..5||nodes().none{ui.label(it).contains("動画を見て報酬をブースト")}))return null
        val shown=ui.officialChallengeIdentity() ?: run {
            Logger.i("TOMORROW","run=$runId visible_reservation_official_identity_unavailable")
            return null
        }
        val boostCount=shown.boostCount?.takeIf{it in 0..(if(maxed)5 else 4)} ?: return null
        if(!maxed&&boostCount==0)adoptVisibleReserveReceipt(runId,pass,shown,::live)
        val tomorrow=ReliableLedger.challengesForDisplay(svc,date)
        val row=(0 until tomorrow.length()).map{tomorrow.getJSONObject(it)}.singleOrNull{r->
            val ads=r.optJSONArray("ads")
            val last=ads?.optJSONObject(ads.length()-1)
            r.optString("reserveSource")==ReserveDay.SOURCE&&r.optString("reserveRunDay")==pass.runDay&&
                r.optBoolean("joined")&&!heldAside(r)&&Cat.ofName(r.optString("cat"))?.let{TravelSelection.enabled(svc,it)}==true&&
                last!=null&&OfficialChallengeBinding.participation(r,last)?.sameParticipation(shown)==true
        } ?: run {
            Logger.i("TOMORROW","run=$runId visible_reservation_matching_row_unavailable")
            return null
        }
        val today=ReliableLedger.challengesForDisplay(svc,pass.runDay)
        if((0 until today.length()).any{i->val r=today.getJSONObject(i);val ads=r.optJSONArray("ads");val last=ads?.optJSONObject(ads.length()-1)
                last!=null&&OfficialChallengeBinding.participation(r,last)?.sameParticipation(shown)==true})return null
        // 12/18 13:42: all five Boosts were in the ledger but closing the 5/5 panel had failed; only close that panel.
        if(maxed&&boostCount==5&&row.optInt("boost")==5){
            Logger.i("TOMORROW","run=$runId resume_visible_max_close key="+row.getString("key"))
            MaxBoostCoordinator.finish(svc,engine,runId,row)
            return ChallengeStore.find(svc,date,row.getString("key"))
        }
        val ads=row.getJSONArray("ads")
        val ad=ads.getJSONObject(ads.length()-1)
        val confirmed=JoinedChallengeResumePolicy.confirmedOffer(row,ad)
        val table=ad.optJSONArray("boostSteps")?:confirmed?.let{ads.optJSONObject(0)?.optJSONArray("initialBoostSteps")}
        if(table==null||table.length()!=5||row.optInt("boost") !in 0..4)return null
        val steps=(0 until table.length()).map{table.getInt(it)}
        val settled=if(confirmed!=null){
            if(maxed)return null
            fun offer()=JoinedChallengeResumePolicy.matches(true,ad.getInt("index"),ads.length(),
                row.getInt("boost"),row.getInt("offeredReward"),steps,labels())
            if(boostCount!=row.getInt("boost")||!offer())return null
            delay(1000)
            live()&&ui.officialChallengeIdentity()==shown&&offer()
        }else{
            if(ad.optBoolean("confirmed")||ad.optBoolean("officialNoGain")||ad.optBoolean("initialJoin")||!OfficialChallengeBinding.valid(row,ad))return null
            awaitResumedBoost(runId,date,row,ad,steps,readOnly=true)
        }
        if(!settled||!live())return null
        Logger.i("TOMORROW","run=$runId resume_visible_reservation key="+row.getString("key")+" boost="+row.optInt("boost"))
        try { boost(runId,date,row,6,engine) }
        finally { active=null;activeRow=null }
        return ChallengeStore.find(svc,date,row.getString("key"))
    }

    suspend fun run(runId: String, categories: List<Cat>, allCards: Boolean = false, adBudget: Int = 6, pilot: Boolean = false, settingsOverride:AppSettings?=null, reuseCompleted:Boolean=false,
            /** R5b review 9: only the full daily routine may submit a check-in found in front of a pending max journal. */
            allowLogin:Boolean=false,ordinaryDaily:Boolean=false): RoutineStepResult {
        val date = AutoAccessibilityService.activeRoutineDay()?:TokyoDate.of()
        if(TokyoDate.of()!=date)return RoutineStepResult("BLOCKED","手机日期已变化",false)
        val settings = settingsOverride ?: Prefs.loadBlocking(svc)
        // Nothing is opened without the permissions every ad join needs. Work already recorded is still recovered below.
        val denied=CardIdentityAccess.missing(svc)
        val noNewCards=denied.isNotEmpty()&&categories.any{TravelSelection.enabled(svc,it)}
        if(noNewCards&&!parkedTravelPending()&&
            !ChallengeStore.blocksIndependentNavigation(svc,date)&&!MaxBoostCoordinator.hasPending(svc,date)&&!MaxBoostCoordinator.visible(svc)){
            Logger.w("CHBOOST","run=$runId not_started "+CardIdentityAccess.TAG+"="+CardIdentityAccess.names(denied))
            return RoutineStepResult("BLOCKED",CardIdentityAccess.message(denied))
        }
        val engine = AutomationEngine(svc, settings)
        val deferredColumns=mutableSetOf<Cat>()
        if(ordinaryDaily&&allCards&&!pilot&&settingsOverride==null&&ReserveDay.active==null)engine.holdUnverifiedColumn=hold@{cat->
            if(cat !in categories||!TravelSelection.enabled(svc,cat))return@hold false
            ChallengeScanStore.record(svc,date,cat,settings.kmOf(cat),runId,ChallengeScanStatus.SCAN_FAILED,
                reason="closed_category_unverified")
            ChallengeStore.setCoverage(svc,date,cat,0)
            deferredColumns.add(cat)
        }
        if(engine.holdUnverifiedColumn!=null)engine.deferredAfterResume={it in deferredColumns}
        if(engine.holdUnverifiedColumn!=null&&denied.isEmpty())engine.reviewLegacyOwnerAfterClosedMax=review@{closed->
            if(OfficialAdStore.attemptsInLedger(svc,date).any{!it.terminal}||LimitedVideoHold.active(svc,date))return@review false
            val candidates=ChallengeRecoveryPolicy.legacyOwnerReviewAfterClosedMax(todayRows(date),closed,date){
                MaxBoostCompletionStore.phase(svc,date,it.getString("key"))
            }
            if(candidates.isEmpty())return@review false
            val rt=AutoAccessibilityService.currentRunId?:return@review false
            reviewHandoverMax(rt,date,candidates)
            engine.returnFromLegacyOwnerAudit() // MAX still reproves the final page and repeats the locked guard.
        }
        val overlay = OverlayKeeper(svc)
        val attemptedKeys=mutableSetOf<String>()
        val previousJournal=ReliableLedger.read(svc,"acquisition",date,"last_run"){null}?.let{JSONObject(it)}
        val outcomes=JSONArray().also{o->PreviousPendingPolicy.open(previousJournal?.optJSONArray("outcomes")).forEachIndexed{i,r->
            val previousRun=previousJournal?.optString("runId").orEmpty()
            val copy=JSONObject(r.toString()).put("carriedFromRun",previousRun)
            if(PreviousPendingPolicy.requiresInstance(copy)&&!PreviousPendingPolicy.hasOfficialIdentity(copy)&&!copy.has(PreviousPendingPolicy.OBSERVATION_ID))
                copy.put(PreviousPendingPolicy.OBSERVATION_ID,previousRun+":"+i)
            o.put(copy)
        }}
        fun record(card:ChallengeCard,outcome:String,reason:String="",instanceUnbound:Boolean=false,observedRow:JSONObject?=null){
            val entry=JSONObject().put("key",card.key).put("cat",card.cat.name).put("meters",card.meters)
                .put("outcome",outcome).put("reason",reason.take(300)).put("at",System.currentTimeMillis()).put("date",date)
            if(observedRow!=null&&observedRow.optString("date")==date&&!ReserveDay.handedOver(observedRow,date)){
                val ads=observedRow.optJSONArray("ads")
                val ad=ads?.optJSONObject(ads.length()-1)?.takeIf{it.optString("runId")==runId}
                ad?.let{OfficialChallengeBinding.participation(observedRow,it)}?.let{identity->
                    entry.put("missionId",identity.missionId).put("participationId",identity.participationId)
                }
            }
            if(instanceUnbound)entry.put(PreviousPendingPolicy.INSTANCE_UNBOUND,true)
            if(PreviousPendingPolicy.requiresInstance(entry)&&!PreviousPendingPolicy.hasOfficialIdentity(entry))
                entry.put(PreviousPendingPolicy.OBSERVATION_ID,runId+":"+outcomes.length())
            outcomes.put(entry)
            // Short existing FULL transaction; no UI action runs inside it, no advertisement row is written.
            ReliableLedger.put(svc,"acquisition",date,"last_run",JSONObject().put("date",date).put("runId",runId).put("outcomes",outcomes).toString())
            Logger.i("ACQUIRE","run=$runId key=${card.key} result=$outcome reason=${reason.take(160)}")
        }
        fun live()=!AutoAccessibilityService.stopRequested&&!blocked()&&TokyoDate.of()==date
        suspend fun independentPage():Boolean {
            ui.refreshCache()
            if(!live()||!cleanIsolationPage()||MaxBoostCoordinator.hasPending(svc,date)||MaxBoostCoordinator.visible(svc)||
                !AccountSafety.authorize(svc,"acquisition_continue"))return false
            val ids=nodes().mapNotNull{it.viewIdResourceName?.substringAfterLast('/')}.toSet()
            if(HomeNavigationPolicy.nativeDetail(ui.currentPackage(),labels(),ids)){
                val close=byId("close")?:return false
                if(!tap(close))return false
                delay(900);ui.refreshCache()
            }
            return live()&&cleanIsolationPage()&&!ChallengeStore.blocksIndependentNavigation(svc,date)
        }
        try {
            check(ReserveDay.active==null){"tomorrow_reserve_pass_active"}
            /* No multi-hour wake hold: native readiness and active UI ownership remain bounded. */
            overlay.show()
            val readiness=DeviceReady.ensure(svc,runId)
            check(readiness.ready){readiness.reason}
            check(AccountSafety.authorize(svc,"challenge_start")){"account_safety_human_required"}
            check(!blocked()) { "accessibility_or_keyguard" }
            suspend fun consumeVerifiedTravel(){
            val recovered=parkedTravel
            parkedTravel=null
            if(recovered!=null){
                ui.refreshCache()
                val row=ChallengeStore.find(svc,date,recovered.key)
                if(row!=null&&recovered.day==date&&recovered.rt==AutoAccessibilityService.currentRunId&&
                    live()&&!resumeCaptionPresent()&&!closeDriver.isRecoverableSurface()&&
                    !LimitedVideoHold.active(svc,date)&&AccountSafetyStore.pending(svc)==null&&ui.root()?.windowId==recovered.window&&
                    ResumeQuota.attempt(row)==recovered.attempt){
                    val shown=ui.officialChallengeIdentity()
                    val route=ChallengeRecoveryPolicy.parkedTravelRoute(row,date,shown,labels())
                    if(route!=null&&live()&&ui.root()?.windowId==recovered.window&&!resumeCaptionPresent()){
                        when(route){
                            ChallengeRecoveryPolicy.ParkedTravelRoute.NEXT_BOOST->{
                                val category=Cat.ofName(row.optString("cat"))
                                if(category!=null&&category in categories&&TravelSelection.enabled(svc,category))
                                    boost(runId,date,row,adBudget,engine)
                            }
                            ChallengeRecoveryPolicy.ParkedTravelRoute.FINAL_MAX->MaxBoostCoordinator.finish(svc,engine,runId,row)
                        }
                    }
                }
            }
            }
            consumeVerifiedTravel()
            var checkedLatePrompt=false
            if(ordinaryDaily&&allCards&&!pilot&&settingsOverride==null)engine.resumeOnCategoryPopup=late@{
                if(checkedLatePrompt)error(ParkedResumeStartup.WAIT_REASON)
                checkedLatePrompt=true
                val rt=AutoAccessibilityService.currentRunId?:return@late false
                val result=recoverParkedAtStartup(rt,date)
                if(result!=ParkedResumeStartup.Outcome.PAGE_READY)error(ParkedResumeStartup.WAIT_REASON)
                consumeVerifiedTravel()
                true
            }

            if(deferredColumns.isEmpty())try{MaxBoostCoordinator.recover(svc,engine,runId,date,allowLogin)}catch(t:MaxBoostCompletionFailure){
                // Codex review A5: Max refused the final 「再開する」 by quota or ownership (never a sixth tap, never another
                // card's prompt). The official recovery below, which restarts between taps and closes at the limit, takes
                // the prompt only when it is in front and exactly one open interruption owns it; anything else stays a halt.
                ui.refreshCache()
                val rowsNow=todayRows(date)
                val owner=if(LimitedVideoHold.active(svc,date))null else ChallengeRecoveryPolicy.soleOpenOwner(rowsNow,date){MaxBoostCompletionStore.phase(svc,date,it.optString("key"))}
                // Only a card the official recovery itself resumes (not a 5/5 or a handed-over reservation, whose prompt is Max's).
                val ownerRow=rowsNow.firstOrNull{it.optString("key")==owner}
                val officialOwns=ownerRow!=null&&ownerRow.optString("state") in setOf("AD_OPENING","UNCONFIRMED","JOINED")&&
                    !ReserveDay.handedOver(ownerRow)&&!PendingInitialJoinStore.isolated(ownerRow,date)
                if(!t.message.orEmpty().contains("final_resume_held_by_tap_quota")||!officialOwns||officialResumePrompt()==null||
                    AutoAccessibilityService.stopRequested)throw t
                evidence(runId,"max_final_resume_held_handed_to_official_recovery","owner=$owner")
            }
            reviewDeferredAdvancedPanel(runId,date)
            // A pending ad from a killed process cannot be repeated or inferred successful.
            var prior = ChallengeStore.rows(svc, date)
            val unresolved=(0 until prior.length()).map{prior.getJSONObject(it)}.filter{
                (it.optString("state") in setOf("AD_OPENING","UNCONFIRMED","JOINED")||ChallengeStore.navigationBlockingAd(it))&&!PendingInitialJoinStore.isolated(it,date)&&!ReserveDay.handedOver(it)}
            if(unresolved.isNotEmpty()){
                check(ui.currentPackage()==pkg||AdTaskReturn.restoreOrRelaunchIfGone(svc,date,runId)){"original_ana_task_unavailable"}
                val pageUntil=android.os.SystemClock.elapsedRealtime()+8_000
                while(!cleanIsolationPage()&&live()&&android.os.SystemClock.elapsedRealtime()<pageUntil){delay(250);ui.refreshCache()}
                isolateSubmittedUnknowns(engine,runId,date,unresolved.filter{ChallengeStore.navigationBlockingAd(it)})
            }
            val (rowsAtDecision,openToday)=ParkedResumeStartup.inventoryForArbitration({
                ui.refreshCache()
                val caption=resumeCaptionPresent()
                val rows=ChallengeStore.rows(svc,date)
                val managed=caption&&engine.resumeOnCategoryPopup!=null&&!MaxBoostCoordinator.hasPending(svc,date)&&
                    (0 until rows.length()).any{ChallengeRecoveryPolicy.untappedParked(rows.getJSONObject(it),date)}
                val owners=if(caption&&!managed&&officialResumePrompt()!=null)openResumeRows(date) else emptyList()
                ParkedResumeStartup.Inventory(rows to owners,caption,managed)
            },engine.resumeOnCategoryPopup)
            prior=rowsAtDecision
            val pending = (0 until prior.length()).map { prior.getJSONObject(it) }
                .filter { it.optString("state") in setOf("AD_OPENING", "UNCONFIRMED", "JOINED")||ChallengeStore.navigationBlockingAd(it) }
                .filterNot{PendingInitialJoinStore.isolated(it,date)||ReserveDay.handedOver(it)}.filter { row->TravelSelection.enabled(svc,Cat.ofName(row.optString("cat"))!!) || row.optString("state") in setOf("AD_OPENING","UNCONFIRMED") }
            // Codex review A5: a card held aside in this process holds only itself; it is never re-entered here today.
            val recoverablePending=pending.filter{ChallengeStore.navigationBlockingAd(it)||!cleanIsolationPage()}
                .filterNot{ResumeSetAsideMemory.has(date,it.optString("key"))}
            val shouldResolveOwner = openToday.size > 1 ||
                (openToday.size == 1 && UnassignedResumeBudget.used(svc,date,openToday.single()) > 0)
            if (shouldResolveOwner) {
                val candidates = recoverablePending.filter { it.optBoolean("joined") && it.optInt("boost") in 0..4 }
                val row = openUnassignedResume(runId,date,candidates) { openResumeRows(date) + candidates }
                    ?: error("shared_resume_prompt_owner_unproven")
                boost(runId,date,row,adBudget,engine)
            } else if (recoverablePending.isNotEmpty()) {
                // Codex review A6: several recoverable rows under ANA's anonymous prompt: the prompt's sole open owner (if
                // exactly one interruption may own it) is recovered first; otherwise the shared modal is reported by name.
                val row = recoverablePending.singleOrNull() ?: run{
                    ui.refreshCache()
                    val owner=if(officialResumePrompt()!=null&&!LimitedVideoHold.active(svc,date))ChallengeRecoveryPolicy.soleOpenOwner(todayRows(date),date){MaxBoostCompletionStore.phase(svc,date,it.optString("key"))} else null
                    recoverablePending.firstOrNull{it.optString("key")==owner}
                        ?:error(if(officialResumePrompt()!=null)"shared_resume_prompt_owner_ambiguous" else "multiple_unconfirmed_challenges_require_review")
                }
                // Existing submitted ads may finish even after their category is disabled. No new Boost is allowed.
                if(ui.currentPackage()!=pkg)ui.launchApp(pkg)
                repeat(15) { ui.refreshCache();if (!closeDriver.isRecoverableSurface() && observedJoinedMax(row) == null && !AdSignals.loadFailure(labels()) &&
                    !ChallengeSignals.dialog(labels()) && labels().none { it == "ブーストが中断されているチャレンジが存在します。ブーストを再開しますか？" }) delay(1000) }
                evidence(runId, "manual_resume_observed_window", row.toString())
                val ads = row.getJSONArray("ads")
                val last = ads.getJSONObject(ads.length() - 1)
                val reserved=PendingInitialJoinStore.binding(row)?.let{PendingInitialJoinPolicy.mayDispatchReserved(it,date,nativeUnjoined(row))}==true
                val isolated=isolateLegacyInitial(runId,date,row,pending.size)
                var setAside=false;var joinedTapped=false
                if(reserved){
                    check(watch(runId,date,row,byId("button_join_boost"),true,last,reservedContinuation=true)){"reserved_initial_receipt_not_confirmed"}
                    boost(runId,date,row,adBudget,engine)
                } else if (!isolated&&!reconcileJoinedMax(runId, date, row)) {
                    if (row.optString("state") == "JOINED") {
                        if (labels().any { it == "ブーストが中断されているチャレンジが存在します。ブーストを再開しますか？" }) {
                            evidence(runId, "known_joined_official_resume_prompt", row.toString())
                            // A3/A4 (Codex review rounds 3–4): this 「再開する」 is counted on the row and held to the same five;
                            // a prompt another card's open interruption may own, an unbound one, or five already spent: only this
                            // card is set aside, nothing tapped or closed (the row count never proves which interruption it is).
                            // Codex review A5: the interruption's one account (official loop, Max final dialog and this entry).
                            val ledgerRow=ChallengeStore.find(svc,date,row.getString("key"))?:row
                            val used=ResumeQuota.counted(ledgerRow)
                            // Codex B16 install gate (2): whose prompt this is cannot be told (an older attempt of this card used
                            // taps, the newest one's ad never seen): no restart, no tap; this card is held aside in this process
                            // (the same memory the official loop uses), so no later pass restarts ANA for it again.
                            if(ResumeQuota.ownershipUnclear(ledgerRow)){
                                evidence(runId,"known_joined_prompt_ownership_unclear_set_aside",row.toString())
                                holdAside(date,row);setAside=true
                            } else when(ChallengeRecoveryPolicy.joinedPromptAction(LimitedVideoHold.active(svc,date),boundNativeIdentity(row),used)){
                                JoinedPromptAction.SET_ASIDE->{evidence(runId,"known_joined_prompt_set_aside_no_tap",row.toString());setAside=true}
                                JoinedPromptAction.RESUME_BOUND->if(ResumeQuota.needsRestart(ledgerRow)){
                                    // 02:30 rule: ANA is restarted between two taps, proved on the account across entries and
                                    // runs; this run restarts and only waits, a later entry over this card's own detail may tap.
                                    check(!AutoAccessibilityService.stopRequested&&!blocked()&&ReserveDay.live(date)){"official_resume_stopped"}
                                    val restarted=restartAnaForResume(runId,date)&&markResumeRestarted(date,row,used)
                                    evidence(runId,"known_joined_resume_restart_between_taps","restarted=$restarted "+row.toString());setAside=true
                                }else{
                                    // Counted before the tap (ownership, limit, restart and stop inside the transaction): a kill
                                    // between the two only uses the count.
                                    var ordinal=0
                                    if(!markJoinedResume(date,row,used){cur->
                                            if(resumeTapRefused(date,cur))return@markJoinedResume false
                                            ordinal=ResumeQuota.consume(cur,used,AutoAccessibilityService.stopRequested)?:return@markJoinedResume false
                                            cur.put("joinedPromptResumeRequests",cur.optInt("joinedPromptResumeRequests")+1)
                                                .put("joinedPromptResumeAt",System.currentTimeMillis()).put("joinedPromptResumeRunId",runId);true}){
                                        evidence(runId,"known_joined_resume_count_not_recorded",row.toString());setAside=true
                                    }else{
                                        val resume = nodes().singleOrNull { it.viewIdResourceName == "android:id/button1" && ui.label(it) == "再開する" }
                                        // Round 4–A5: a counted tap whose button is gone, or that did not go out, holds only this card;
                                        // a sent tap is recorded by its ordinal on the account.
                                        val sent=resume!=null&&tapSent(resume)
                                        if(!sent){evidence(runId,"known_joined_resume_not_sent_set_aside",row.toString());setAside=true}
                                        else{
                                            // Codex review A6 (2): a sent tap is a fact: recorded on this attempt's account even if a
                                            // stop came after the dispatch (no stop or state gate on this record).
                                            val attempt=ResumeQuota.attempt(ChallengeStore.find(svc,date,row.getString("key"))?:row)
                                            runCatching{ReliableLedger.updateChallenge(svc,date,row.getString("key")){cur->
                                                if(ResumeQuota.attempt(cur)!=attempt)return@updateChallenge null
                                                ResumeQuota.markSent(cur,ordinal);cur}}.getOrNull()?.let{row.put(ResumeQuota.FIELD,it.optJSONObject(ResumeQuota.FIELD))}
                                            joinedTapped=true;delay(1800)}
                                    }
                                }
                            }
                        }
                        // Codex review A5: whatever happened while this card waited, a stop is a stop, never its set-aside.
                        if(setAside)check(!AutoAccessibilityService.stopRequested){"official_resume_stopped"}
                        if(!setAside){
                        val savedSteps = last.optJSONArray("boostSteps") ?: ads.getJSONObject(0).optJSONArray("initialBoostSteps")
                            ?: error("known_joined_increment_baseline_missing")
                        val steps = (0 until savedSteps.length()).map { savedSteps.getInt(it) }
                        fun valid() = JoinedChallengeResumePolicy.matches(JoinedChallengeResumePolicy.resolved(last.optBoolean("confirmed"),
                            last.optBoolean("officialNoGain"), last.optString("state")), last.getInt("index"), ads.length(),
                            row.getInt("boost"), row.getInt("offeredReward"), steps, labels())
                        // Codex review A5: an open interruption of this card (this run's tap, or an earlier entry's) is settled
                        // only by its own bound panel; without that identity no next Boost is started over it (a new attempt
                        // would open a fresh account while ANA may still hold the old interruption): only this card waits.
                        val openHere=ResumeQuota.counted(ChallengeStore.find(svc,date,row.getString("key"))?:row)>0
                        if(joinedTapped&&!(valid()&&run{delay(1500);valid()})||openHere&&!boundNativeIdentity(row)){
                            evidence(runId,"known_joined_resume_not_settled_set_aside","tapped=$joinedTapped "+row.toString())
                            check(!AutoAccessibilityService.stopRequested){"official_resume_stopped"};setAside=true
                        }else{
                        // Round 5: after this run's tap the panel was already checked twice above; no second, throwing check.
                        if(!joinedTapped){check(valid()) { "known_joined_baseline_changed" }; delay(1500); check(valid()) { "known_joined_baseline_unstable" }}
                        // Rounds 4–A5: a joined card whose own bound panel settled after its taps owns no anonymous prompt any
                        // more: its account is settled (a later prompt is a new interruption) together with the older mark.
                        if(openHere&&!markJoinedResume(date,row,ResumeQuota.counted(ChallengeStore.find(svc,date,row.getString("key"))?:row)){cur->
                                cur.put("joinedPromptResumeSettled",cur.optInt("joinedPromptResumeRequests"));ResumeQuota.settle(cur);true}){
                            // Not recorded: the interruption stays open on the ledger, so no next Boost starts over it.
                            evidence(runId,"known_joined_resume_settled_not_recorded",row.toString())
                            check(!AutoAccessibilityService.stopRequested){"official_resume_stopped"};setAside=true
                        }
                        if(!setAside)evidence(runId, "known_joined_resume_next_unstarted_boost", row.toString())
                        }
                        }
                    } else if(reconcileRecordedInitialReceipt(runId,date,row,last,pending.size)){
                        // Revalidate only the native receipt recorded during this exact initial watching.
                    } else if(reconcileBoundLateAdvance(runId,date,row,last,pending.size)){
                        // Only this saved attempt was reconciled; continue at the next unstarted Boost below.
                    } else if(settleFromOfficialPanel(runId,date,row,last,pending.size)){
                        // The ad is gone and ANA's own Boost panel gave this attempt's outcome.
                    } else if(officialResumePrompt()!=null){
                        check(!last.optBoolean("initialJoin")){"初次接取回执待核对；已识别官方再开提示，尚未点击或新开广告"}
                        val resumed=resumeOfficialInterruptedBoost(runId,date,row,last)
                        if(!resumed&&heldAside(row))setAside=true // 12/06 user rule: set aside, other tasks continue.
                        else check(resumed){"official_resume_outcome_not_confirmed"}
                    } else if (AdSignals.loadFailure(labels()) && !last.getBoolean("initialJoin") && !last.optBoolean("confirmed") && last.getInt("index") == ads.length()) {
                        evidence(runId, "pending_official_load_failure_observed", row.toString())
                        // A2: a load-failed attempt set aside at its resume limit holds only this card.
                        if(!recoverOpaque(runId, date, row, last, observedExistingLoadFailure = true)){
                            if(heldAside(row))setAside=true else error("official_load_failure_recovery_not_verified")}
                    } else if(!ChallengeRecoveryPolicy.canResume(row.getString("state"), last.getString("state"),
                        last.optString("reason"), last.optBoolean("confirmed"), last.getInt("index"), ads.length(),
                        closeDriver.isRecoverableSurface())&&setAsideAfterStaleDetail(engine,runId,date,row)){
                        setAside=true // Read-only isolation of the same unknown; never replayed, the other tasks continue.
                    } else {
                    check(ChallengeRecoveryPolicy.canResume(row.getString("state"), last.getString("state"),
                        last.optString("reason"), last.optBoolean("confirmed"), last.getInt("index"), ads.length(),
                        closeDriver.isRecoverableSurface())) { "unconfirmed_challenge_requires_evidence_review" }
                    evidence(runId, "manual_resume_existing_ad", row.toString())
                    // Codex review A5: a receipt watch that ended in this card's set-aside holds only this card.
                    if(!watch(runId, date, row, null, last.getBoolean("initialJoin"), last)){
                        if(heldAside(row)){check(!AutoAccessibilityService.stopRequested){"official_resume_stopped"};setAside=true}
                        else error("existing_ad_receipt_not_confirmed")}
                    }
                    if(!setAside)boost(runId, date, row, adBudget,engine)
                }
                prior = ChallengeStore.rows(svc, date)
            }
            if(pending.isEmpty()&&(0 until prior.length()).any{PendingInitialJoinStore.isolated(prior.getJSONObject(it),date)}){
                // A retry can start from the launcher or another app, e.g. right after a check-in.
                if(ui.currentPackage()!=pkg)ui.launchApp(pkg)
                val pageUntil=android.os.SystemClock.elapsedRealtime()+8_000
                while(!cleanIsolationPage()&&live()&&android.os.SystemClock.elapsedRealtime()<pageUntil){delay(250);ui.refreshCache()}
                check(cleanIsolationPage()&&AccountSafety.authorize(svc,"isolated_initial_navigation")){
                    "isolated_initial_requires_clean_native_window"}
            }
            check(!ChallengeStore.blocksIndependentNavigation(svc,date)){"unconfirmed_challenge_requires_evidence_review"}
            leaveLeftoverBudgetPrompt(runId,date)
            // The recorded work above was recovered; from here on only new cards would be opened.
            if(noNewCards)return RoutineStepResult("BLOCKED",CardIdentityAccess.message(denied),independentPage())
            Evidence.write(svc,"challenge_"+runId+"_settings.json",settings.toJson())
            var partial=pending.isNotEmpty()
            val seenInPlans=mutableSetOf<String>()
            /** Per card/column: what this run leaves unfinished or 待核实 (12/06 acceptance ③), shown in the summary. */
            val pendingLines=mutableListOf<String>()
            /** Keys already listed as 待核实 by this run's column re-checks (never listed twice). */
            val listedPending=mutableSetOf<String>()
            for(cat in categories){
                if(!TravelSelection.enabled(svc,cat)){TravelSelection.audit(svc,date,runId,cat);continue}
                if(!live())break
                if(cat in deferredColumns){
                    check(independentPage()){"challenge_exit_not_safe"}
                    continue
                }
                // Re-evaluate after existing pending recovery; no fresh-list claim for a reused scope.
                val reusedState=if(reuseCompleted)ChallengeScanStore.resumeState(svc,date,cat,settings.kmOf(cat)) else null
                if(reuseCompleted&&RoutinePolicy.reuseChallenges(TokyoDate.of()==date,settings.dayToday&&!settings.dayTomorrow,reusedState!=null,
                    ChallengeStore.blocksIndependentNavigation(svc,date)||MaxBoostCoordinator.hasPending(svc,date)||MaxBoostCoordinator.visible(svc))){
                    partial=partial||reusedState=="PARTIALLY_COMPLETED"
                    Logger.i("ROUTINERESUME","run=$runId category=$cat skip_reused_category_ui=true after_pending_review=true state=$reusedState")
                    continue
                }
                var eligible=0;var categoryIssues=0;var scanned=false
                var sweep:ColumnSweepResult?=null
                var pilotResult:RoutineStepResult?=null
                try{
                    ChallengeScanStore.record(svc,date,cat,settings.kmOf(cat),runId,ChallengeScanStatus.SCANNING)
                    ChallengeStore.setCoverage(svc,date,cat,0)
                    val prepared=engine.prepareFilteredCategory(cat,allowLoginSubmission=false)
                    if(cat in deferredColumns)continue // Late official resume can finish MAX inside prepare.
                    check(prepared){"category_filter_unreachable_"+cat}
                    var categoryEpoch=navigationEpoch
                    // 12/06 user acceptance + Codex review D: the shared ColumnSweepRunner (the acceptance tests run the same one):
                    // complete joinable snapshot → process → complete re-scan until nothing actionable remains. Local records
                    // never gate the column; ANA's joinable list does. Pilot (!allCards) keeps one card of one snapshot.
                    var lastPlan=emptyList<ChallengeCard>()
                    val provisional=mutableListOf<ChallengeCard>()
                    fun provisionalUnplaced(t:String){
                        val card=ChallengeCard(cat,t,Dist.parse(t)?.meters,t)
                        if(provisional.none{it.key==card.key})provisional.add(card)
                        // Codex review B5 (3): never written over a business-open row (it keeps its reason; CLEARED cannot close it).
                        val last=PreviousPendingPolicy.last(outcomes,card.key)
                        if(PreviousPendingPolicy.mayWriteStructural(last)&&!PreviousPendingPolicy.structural(last))
                            record(card,"UNCERTAIN",PreviousPendingPolicy.PROVISIONAL)
                    }
                    // Codex review B5 (1): an unplaced title is written the moment the read finds it (single-card path included),
                    // before the scan returns, so a stop or an error later in the read never loses it.
                    engine.onUnplaced={t->provisionalUnplaced(t)}
                    sweep=ColumnSweepRunner<ChallengeCard>{it.key}.run(allCards,attemptedKeys,
                        scan={engine.scanFilteredColumn(cat,settings.kmOf(cat)*1000).also{s->scanned=true;lastPlan=s.cards;seenInPlans.addAll(s.cards.map{it.key})}},
                        mayRetry={c->ChallengeStore.find(svc,date,c.key).let{r->r==null||(r.optJSONArray("ads")?.length()?:0)==0||InitialRejoinPolicy.mayRejoin(r,date,true)}},
                        exempt={c->ChallengeStore.find(svc,date,c.key)?.let{InitialRejoinPolicy.heldReservation(it,date)}==true},
                        live={live()},
                        process=process@{card->
                            if(!TravelSelection.enabled(svc,cat))return@process CardStep.STOP_COLUMN
                            val existing=ChallengeStore.find(svc,date,card.key)
                            var rejoinRow:JSONObject?=null
                            // R5b review 2: last evening's reservation of this same card is history, unless ANA proved it was never made.
                            if(existing!=null&&InitialRejoinPolicy.heldReservation(existing,date)){record(card,"SKIPPED","reserved_last_evening_no_dispatch");return@process CardStep.NEXT}
                            if(existing?.optJSONArray("ads")?.length()?.let{it>0}==true){
                                // The card is in this fresh 参加可能 list; the user allows one re-join when 参加中 also proved it absent.
                                if(InitialRejoinPolicy.mayRejoin(existing,date,true)){
                                    rejoinRow=InitialRejoinPolicy.prepare(existing,runId,System.currentTimeMillis())
                                    ChallengeStore.save(svc,date,rejoinRow)
                                    evidence(runId,"initial_rejoin_official_absent_and_joinable",rejoinRow.toString())
                                    Logger.i("ACQUIRE","run=$runId key=${card.key} rejoin_once=true reason=official_not_joined")
                                }else{
                                    // A joinable-list inconsistency never grants permission to overwrite/replay an ad.
                                    // allCards: the final re-scan keeps it 待核实; it does not mark the whole run by itself.
                                    categoryIssues++;if(!allCards)partial=true;record(card,"UNCERTAIN","recorded_attempt_kept_no_rejoin");return@process CardStep.NEXT
                                }
                            }
                            record(card,"INSPECTING")
                            try{
                                if(categoryEpoch!=navigationEpoch){
                                    check(engine.prepareFilteredCategory(cat,allowLoginSubmission=false)){"category_filter_after_sdk_recovery_unreachable_"+cat}
                                    categoryEpoch=navigationEpoch
                                }
                                if(processChallenge(engine,runId,date,card,adBudget,pilot,rejoinRow)){
                                    record(card,"JOINED",observedRow=ChallengeStore.find(svc,date,card.key))
                                    pilotResult=RoutineStepResult("PARTIALLY_COMPLETED","试运行："+card.title+" 接取确认，Boost待验证")
                                    return@process CardStep.STOP_COLUMN
                                }
                                val saved=ChallengeStore.find(svc,date,card.key)
                                record(card,if(saved?.optBoolean("joined")==true)"JOINED" else "SKIPPED",
                                    if(saved==null)"selection_changed_no_dispatch" else "",observedRow=saved)
                                if(cat in deferredColumns)return@process CardStep.STOP_COLUMN
                            }catch(t:Exception){
                                if(t is kotlinx.coroutines.CancellationException)throw t
                                val row=ChallengeStore.find(svc,date,card.key)
                                val submitted= row?.let{ChallengeStore.unconfirmedAd(it)}==true
                                if(submitted&&cleanIsolationPage())isolateSubmittedUnknowns(engine,runId,date,listOf(row!!))
                                // Durable/identity errors, a live SDK, Boost modal or unisolated ad remain global.
                                val reason=t.message.orEmpty()
                                if(t is MaxBoostCompletionFailure||reason.contains("durable_ledger")||reason.contains("identity")||
                                    !independentPage())throw t
                                categoryIssues++;if(!allCards)partial=true
                                // Codex B15 install gate (2): a failure with nothing submitted never reached this card's own detail
                                // proof, so a later same-title card's JOINED cannot be shown to be this instance.
                                record(card,if(submitted||reason.contains("unreachable"))"UNCERTAIN" else "LOCAL_FAILURE",reason,instanceUnbound=!submitted,observedRow=row)
                            }
                            CardStep.NEXT
                        },
                        recheck={
                            check(independentPage()){"acquisition_navigation_not_safe"}
                            check(engine.prepareFilteredCategory(cat,allowLoginSubmission=false,recordLogin=false)){"category_recheck_unreachable_"+cat}
                            categoryEpoch=navigationEpoch
                        },
                        onStep={pass,step->
                            // Codex review B4: a scan step, not the column's result (published after carried cards below).
                            Logger.i("CHSWEEP","run=$runId category=$cat pass=$pass scan_step=${step.verdict} process=${step.process.size} pending_review=${step.pendingReview.size}")
                            if(step.verdict==ColumnSweepPolicy.Verdict.PROCESS){
                                // Codex review B4: an unplaced title is written the moment a scan finds it, so a stop or an error
                                // while other cards are processed never loses it; a later placement closes it (CLEARED below).
                                for(k in step.pendingReview.filter{it.startsWith(ColumnSweepPolicy.UNCLEAR_PREFIX)})
                                    provisionalUnplaced(k.removePrefix(ColumnSweepPolicy.UNCLEAR_PREFIX))
                                // Codex review B6 (1): every card this step will process is written down one by one before the
                                // first is opened, so a stop or abort before its turn leaves it listed as unfinished.
                                for(k in step.process)lastPlan.firstOrNull{it.key==k}?.let{record(it,PreviousPendingPolicy.PLANNED)}
                            }else{
                                // Still joinable after its attempt(s), or a same-day card that could not be placed: listed one by
                                // one as unfinished in the journal and the summary, never dropped or invented.
                                for(k in step.pendingReview){
                                    val card=lastPlan.firstOrNull{it.key==k}?:k.removePrefix(ColumnSweepPolicy.UNCLEAR_PREFIX).let{t->ChallengeCard(cat,t,Dist.parse(t)?.meters,t)}
                                    val unplaced=k.startsWith(ColumnSweepPolicy.UNCLEAR_PREFIX)
                                    // H14 cross-day (user 12/06): last evening's reservation of this key, still joinable today (never joined here).
                                    val heldReservation=!unplaced&&ChallengeStore.find(svc,date,card.key)?.let{ReserveDay.handedOver(it,date)}==true
                                    // Codex review B5 (3): a final not_placed never overwrites a business-open row; still listed below.
                                    val last=PreviousPendingPolicy.last(outcomes,card.key)
                                    if((!unplaced&&last?.let{PreviousPendingPolicy.requiresInstance(it)}!=true)||
                                        (unplaced&&PreviousPendingPolicy.mayWriteStructural(last)))
                                        record(card,"UNCERTAIN","column_recheck_"+(if(unplaced)"not_placed_" else if(heldReservation)"reserved_last_evening_still_joinable_" else "still_joinable_")+step.verdict.name)
                                    listedPending.add(card.key)
                                    pendingLines.add(cat.name+" · "+card.title+(if(unplaced)"（未能识别，待核实）" else if(heldReservation)"（昨晚预约过，今日仍可接取，未再接，待核实）" else "（仍可接取，待核实）"))
                                }
                            }
                        })
                    // Codex review B6 (1): the pilot's early return still lists every open card of today's journal.
                    pilotResult?.let{p->val open=runCatching{ChallengeScanStore.journalOpenTitles(svc,date)}.getOrElse{listOf("接取记录无法读取，状态待核实")}
                        return RoutineStepResult(p.state,p.detail+(if(open.isEmpty())"" else "\n未完成/待核实：\n"+open.distinct().joinToString("\n")),p.continueRun)}
                    if(cat in deferredColumns){
                        check(independentPage()){"challenge_exit_not_safe"}
                        continue
                    }
                    val result=sweep!!
                    eligible=result.firstAttempts
                    val known=ChallengeStore.rows(svc,date)
                    val boostPending=(0 until known.length()).any{val r=known.getJSONObject(it);r.optString("cat")==cat.name&&!ReserveDay.handedOver(r)&&r.optString("state") !in setOf("BOOST_MAX_CONFIRMED","BOOST_MAX_OBSERVED")}
                    // Codex review B3 (B-B): before this column's verdict, status and coverage are written, every open card of
                    // this column (an earlier run's, or one that failed in this run) that the complete final re-scan no longer
                    // shows and the ledger does not prove joined is listed 未完成/待核実; leaving the list is not a result.
                    // Codex review B4: an unplaced title this sweep wrote down and later placed or settled (not in the final
                    // 待核実 list) is closed by name; only a finished complete sweep closes it, a stopped one keeps it open.
                    if(allCards&&result.verdict!=null)for(card in provisional){
                        // Codex review B5 (3): only a structural row (never a business-open one) is closed by a later placement.
                        if(card.key !in listedPending&&PreviousPendingPolicy.mayClear(PreviousPendingPolicy.last(outcomes,card.key)))
                            record(card,PreviousPendingPolicy.CLEARED,"placed_or_settled_by_later_scan")
                    }
                    val scopeMeters=settings.kmOf(cat)*1000
                    val exclude=lastPlan.map{it.key}.toSet()+listedPending
                    val carriedHere=if(allCards&&result.verdict!=null)PreviousPendingPolicy.carried(outcomes,exclude){c->
                        // Codex review B4: out-of-scope history stays in the journal without holding the column.
                        c.cat==cat&&(c.meters==null||c.meters<=scopeMeters)} else emptyList()
                    for(card in carriedHere){
                        listedPending.add(card.key)
                        pendingLines.add(cat.name+" · "+card.title+"（未完成，复查列表已不见，待核实）")
                    }
                    // allCards: the final complete re-scan decides; a card still joinable, an unclear one, or an open one
                    // that left the list unverified keeps the column open. Codex review B4: a single-card scan never
                    // completes a column (it does not read unclear cards); its status stays partial and is never reused.
                    // Codex review B6 (3): whatever is still open in this column's scope after every write above (a plan card
                    // exempted as last evening's reservation, an INSPECTING left by an error, anything not listed yet) holds
                    // the column: listed one by one, never a PASS or a coverage.
                    val openFinal=PreviousPendingPolicy.openInScope(outcomes,listOf(Triple(cat,true,scopeMeters)))
                    for(r in openFinal){val c=PreviousPendingPolicy.card(r)?:continue
                        if(listedPending.add(c.key))pendingLines.add(cat.name+" · "+c.title+"（"+r.optString("outcome")+"，待核实）")}
                    val joinIssues=(if(allCards)ColumnSweepPolicy.pending(result.verdict) else true)||carriedHere.isNotEmpty()||openFinal.isNotEmpty()
                    // Codex review B5 (4): one stop/date snapshot decides the result line, the status and the coverage together.
                    val snap=ColumnFinishSnapshot.take(AutoAccessibilityService.stopRequested,TokyoDate.of()==date,blocked())
                    val complete=scanned&&snap.live&&(!allCards||result.verdict!=null)
                    val status=ChallengeScanPolicy.finish(complete,true,snap.stopped,snap.sameDay,eligible,joinIssues||boostPending)
                    val columnPass=ColumnFinishSnapshot.pass(complete,allCards,result.verdict,carriedHere.size+openFinal.size)
                    // Codex review B6 (4): the status (with this run's id) and the coverage are committed first (a failed write
                    // throws into the column's failure path, which zeroes the coverage); the PASS line is logged only after.
                    ChallengeScanStore.record(svc,date,cat,settings.kmOf(cat),runId,status,eligible=eligible,basis="JOINABLE",
                        reason=when{!allCards->"single_card_scan_not_column_complete"
                            allCards&&result.verdict!=ColumnSweepPolicy.Verdict.PASS->"column_recheck_"+(result.verdict?.name?:"NOT_FINISHED")
                            carriedHere.isNotEmpty()->"open_cards_absent_unverified";openFinal.isNotEmpty()->"journal_open_in_scope"
                            categoryIssues>0->"local_acquisition_issues_kept_in_journal";else->""},
                        sweep=if(complete&&allCards)"FULL" else "")
                    // Codex review 12/06 B / B3: the column's km coverage (read by TaskExit) is written only for a verified
                    // complete column (never by the single-card pilot, which does not read unclear cards).
                    // Codex review B7 (4): a column that does not pass never keeps an earlier run's coverage; the completion is
                    // committed last, with the stop and the date checked once more, and only a committed PASS is logged as PASS.
                    ChallengeStore.setCoverage(svc,date,cat,if(columnPass)settings.kmOf(cat) else 0)
                    val committed=ChallengeScanStore.commit(svc,date,cat,runId){!AutoAccessibilityService.stopRequested&&TokyoDate.of()==date}
                    // Codex review B8 (1): cleared only while the column's scan row is still this run's (never a later run's).
                    if(columnPass&&!committed){if(ChallengeScanStore.owns(svc,date,cat,runId))ChallengeStore.setCoverage(svc,date,cat,0);pendingLines.add(cat.name+" · 栏目完成未能落定（停止或跨日），待核实")}
                    val columnPassed=columnPass&&committed
                    Logger.i("CHSWEEP","run=$runId category=$cat column_result=${if(columnPassed)"PASS" else "NOT_PASS("+(result.verdict?.name?:"NOT_FINISHED")+(if(carriedHere.isEmpty())"" else "+CARRIED_PENDING")+(if(openFinal.isEmpty())"" else "+JOURNAL_OPEN")+(if(snap.live)"" else "+STOPPED")+(if(!committed)"+UNCOMMITTED" else "")+")"} carried=${carriedHere.size} open=${openFinal.size}")
                    if(allCards&&result.verdict==null)pendingLines.add(cat.name+" · 栏目复查未完成（中途停止）")
                    partial=partial||joinIssues||boostPending||!committed
                }catch(t:Exception){
                    if(t is kotlinx.coroutines.CancellationException)throw t
                    if(t is MaxBoostCompletionFailure||t.message==ParkedResumeStartup.WAIT_REASON||t.message.orEmpty().contains("durable_ledger")||t.message.orEmpty().contains("identity")||!independentPage())throw t
                    partial=true
                    // Codex review B5 (4): a failed column never keeps a coverage written before the failure.
                    ChallengeStore.setCoverage(svc,date,cat,0)
                    ChallengeScanStore.record(svc,date,cat,settings.kmOf(cat),runId,ChallengeScanStatus.SCAN_FAILED,reason=t.message.orEmpty())
                    pendingLines.add(cat.name+" · 栏目扫描失败："+t.message.orEmpty().take(80))
                    Logger.w("ACQUIRE","run=$runId category=$cat local_scan_failure_continue=true reason=${t.message}")
                }finally{engine.onUnplaced=null}
            }
            check(live()){"stopped_or_date_changed"}
            check(independentPage()){"challenge_exit_not_safe"}
            if(deferredColumns.isNotEmpty()){
                partial=true
                deferredColumns.forEach{pendingLines.add(it.name+"：满档弹窗已关闭，原栏待复核")}
            }
            val scopeComplete=categories.filter{TravelSelection.enabled(svc,it)}.all{ChallengeScanStore.sourceComplete(ChallengeScanStore.read(svc,date,it))}
            val summary=(if(scopeComplete)"可接取列表扫描结束；接取回执与Boost分别保存\n" else "部分接取扫描未完成，保留局部结果\n")+
                (if(pendingLines.isEmpty())"" else "未完成/待核实：\n"+pendingLines.distinct().joinToString("\n")+"\n")+ChallengeStore.summary(svc,date)
            // Codex review B5: DONE never while today's journal still holds an open card of an enabled column in scope.
            val journalOpen=ChallengeScanStore.journalOpen(svc,date,categories.filter{TravelSelection.enabled(svc,it)}.map{Triple(it,true,settings.kmOf(it)*1000)})
            return RoutineStepResult(if(partial||!scopeComplete||journalOpen||TravelSelection.hasUnresolvedAd(svc,date))"PARTIALLY_COMPLETED" else "DONE",summary)
        } catch (t: Exception) {
            if(t.message!=ParkedResumeStartup.WAIT_REASON)for(cat in TravelSelectionPolicy.queue(categories,Prefs.loadBlocking(svc))){
                if(!ChallengeScanStore.complete(svc,date,cat,settings.kmOf(cat))){
                    ChallengeStore.setCoverage(svc,date,cat,0)
                    ChallengeScanStore.record(svc,date,cat,settings.kmOf(cat),runId,if(TravelSelection.hasUnresolvedAd(svc,date))ChallengeScanStatus.BLOCKED else ChallengeScanStatus.SCAN_FAILED,reason=t.message.orEmpty())
                }
            }
            // Codex review B5 (1): an aborted run still lists every open 未完成/待核実 card one by one.
            val openLines=runCatching{ChallengeScanStore.journalOpenTitles(svc,date)}.getOrElse{listOf("接取记录无法读取，状态待核实")}
            // Scan state is recorded and finally keeps the active attempt UNCONFIRMED; a cancellation then propagates.
            if(t is kotlinx.coroutines.CancellationException)throw t
            if(t is MaxBoostCompletionFailure)Logger.e("MAXBOOST","completion halted without Back/relaunch or ad replay",t)
            else {evidence(runId,"error",t.toString());FaultStore.capture(svc,runId,"challenge_navigation",t.message.orEmpty())}
            return RoutineStepResult("BLOCKED","挑战执行中止：${t.message}\n"+(if(openLines.isEmpty())"" else "未完成/待核实：\n"+openLines.distinct().joinToString("\n")+"\n")+ChallengeStore.summary(svc,date),false)
        } finally {
            active?.takeUnless{it.optBoolean("confirmed")}?.let { a ->
                a.put("state", "UNCONFIRMED").put("reason", "process_or_run_interrupted")
                activeRow?.let { row -> row.put("state", "UNCONFIRMED"); ChallengeStore.save(svc, date, row) }
            }
            overlay.hide()
        }
    }
}
