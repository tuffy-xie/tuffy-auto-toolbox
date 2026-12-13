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
    fun pendingRows(ctx:Context,date:String,readOnly:Boolean=false):List<JSONObject> {
        val a=if(readOnly)ReliableLedger.challengesForDisplay(ctx,date) else rows(ctx,date)
        return (0 until a.length()).map{a.getJSONObject(it)}.filter{it.optString("state") in setOf("AD_OPENING","UNCONFIRMED","JOINED","PILOT_JOIN_CONFIRMED","AD_BUDGET_REACHED")&&!ReserveDay.handedOver(it)}
    }
    private fun unresolved(x:JSONObject)=!x.optBoolean("confirmed")&&!x.optBoolean("officialNoGain")&&
        !InitialRejoinPolicy.resolved(x)&&!x.optBoolean("resumeAbandoned")
    fun unconfirmedAd(row:JSONObject):Boolean {
        val a=row.optJSONArray("ads")?:return false
        // 12/06 user rule: an attempt set aside after the resume tap limit no longer holds the other tasks.
        return (0 until a.length()).any{unresolved(a.getJSONObject(it))}
    }
    /** Only the present worker's still navigation-blocking effects, after the existing isolation rules. */
    internal fun workerBlocked(blockers:List<JSONObject>,worker:String)=blockers.any{row->
        val ads=row.getJSONArray("ads")
        (0 until ads.length()).any{i->val ad=ads.getJSONObject(i);ad.optString("runId")==worker&&unresolved(ad)}
    }
    /**
     * ANA's own joined detail showed "ブースト5回" for this exact task (reconcileJoinedMax). The ad window is gone and the
     * task cannot take another Boost, so its unknown receipt stays recorded but no longer holds the rest of the day.
     */
    fun officialMaxSettled(row:JSONObject):Boolean = OfficialMaxSettlement.settled(row.optString("state"),row.optInt("boost"),
        row.optInt("officialObservedBoost"),row.optLong("officialObservedAt"))
    /** An unknown ad receipt that still owns the screen/navigation. Summaries keep using [unconfirmedAd]. */
    fun navigationBlockingAd(row:JSONObject):Boolean=!ReserveDay.handedOver(row)&&OfficialMaxSettlement.blocksNavigation(unconfirmedAd(row),officialMaxSettled(row))
    fun blocksIndependentNavigation(ctx:Context,date:String,readOnly:Boolean=false)=
        navigationBlockers(ctx,date,readOnly).isNotEmpty()
    internal fun navigationBlockers(ctx:Context,date:String,readOnly:Boolean=true):List<JSONObject> {
        val a=if(readOnly)ReliableLedger.challengesForDisplay(ctx,date) else rows(ctx,date)
        // Codex review A4: a card held aside in this process (its set-aside write failed) holds only itself.
        return (0 until a.length()).map(a::getJSONObject).filter{r->navigationBlockingAd(r)&&!PendingInitialJoinStore.isolated(r,date)&&
            !ResumeSetAsideMemory.has(date,r.optString("key"))&&!NativeResumeEpisode.historicalTail(ctx,date,r)}
    }
    fun hasPending(ctx:Context,date:String,readOnly:Boolean=false)=pendingRows(ctx,date,readOnly).isNotEmpty()
    private fun sp(ctx: Context) = ctx.getSharedPreferences("challenge_boost_v1", Context.MODE_PRIVATE)
    @Synchronized fun rows(ctx:Context,date:String):JSONArray=ReliableLedger.challenges(ctx,date)
    @Synchronized fun save(ctx:Context,date:String,row:JSONObject)=ReliableLedger.saveChallenge(ctx,date,row)
    /** Match original rows/save (ChallengeStore -> ReliableLedger); keep slow native reads outside all three monitors. */
    internal fun scopedCommit(guard:()->Boolean,write:()->Unit):Boolean=synchronized(this){synchronized(ReliableLedger){synchronized(AccountSafetyStore){
        if(!guard())false else {write();true}
    }}}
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
                } + (if(BoundChallengeDisplayError.pending(r))" · ANA 广告显示失败（原任务待核实）" else "")
        }
    }
}

class ChallengeTaskController(private val svc: AutoAccessibilityService) {
    private var currentRecoveryIncident:TaskRecoveryJournal.Ack?=null
    private var currentTaskOpen:TaskRecoveryJournal.Opening?=null
    private var currentTravelQueue:CurrentTravelQueueProof?=null
    private var activeTravelIngress:Map<Cat,Int>?=null
    /** One locally verified physical removal + ANA relaunch, never a historical receipt or broadly reusable skip. */
    private data class ClosedForHandback(val ack:TaskRecoveryJournal.Ack,val raw:String)
    private var closedForHandback:ClosedForHandback?=null
    private fun startLimit(row: JSONObject): Int {
        val a = row.getJSONArray("ads")
        val verifiedFailures = (0 until a.length()).count { a.getJSONObject(it).optBoolean("officialNoGain") }
        val verifiedLoadFailures=(0 until a.length()).count {
            val ad=a.getJSONObject(it)
            ad.optBoolean("officialNoGain")&&ad.optString("recoveryTrigger")=="official_ad_display_failed_restart_requested"
        }
        return VerifiedLoadFailurePolicy.startLimit(verifiedFailures,verifiedLoadFailures)+InitialRejoinPolicy.extraStarts(row)
    }
    private val ui = Ui(svc).also{driver->driver.existingInputFence={
        !RewardClaimPolicy.nativeRetained(svc,ReserveDay.active?.runDay?:AutoAccessibilityService.activeRoutineDay()?:TokyoDate.of())
    }}
    private val closeDriver = AdUiClose(svc)
    private val pkg = "us.ana_pocket.ANAPocket"
    private var active: JSONObject? = null
    private var activeRow: JSONObject? = null
    private var navigationEpoch = 0
    private var pendingAdapter:NativeResumeHandler.Started?=null
    private var pendingAdapterOwner:NativeResumeEpisode.BoundOwner?=null
    private var pendingAdapterMatch:NativeResumeEpisode.Match?=null
    private fun trackAdapter(started:NativeResumeHandler.Started):NativeResumeHandler.Dispatch {
        if(started.dispatch!=NativeResumeHandler.Dispatch.NOT_SENT){
            pendingAdapter=started
            pendingAdapterOwner=null
            pendingAdapterMatch=null
        }
        if(started.dispatch==NativeResumeHandler.Dispatch.INPUT_UNCERTAIN)throw NativeResumeEpisode.PendingOutcome()
        return started.dispatch
    }
    private fun bindAdapter(row:JSONObject,ad:JSONObject,shown:OfficialChallengeIdentity){
        val started=pendingAdapter?:return
        val ticket=started.ticket?:throw NativeResumeEpisode.PendingOutcome()
        val exact=NativeResumeEpisode.ownerCandidate(row,ad,shown)?:throw NativeResumeEpisode.PendingOutcome()
        if(!NativeResumeEpisode.rememberAdapterOwner(svc,ticket,exact,started.live))
            throw NativeResumeEpisode.PendingOutcome()
        pendingAdapterOwner=exact
    }
    private fun finishAdapter(date:String){
        val started=pendingAdapter?:return
        val owner=pendingAdapterOwner?.takeIf{it.day==date}?:throw NativeResumeEpisode.PendingOutcome()
        if(!NativeResumeHandler.finishExact(svc,started){
            val exact=owner.finalBinding(ChallengeStore.find(svc,date,owner.key))
            exact!=null&&MaxBoostCompletionStore.routedExactly(svc,exact)
        })throw NativeResumeEpisode.PendingOutcome()
        pendingAdapter=null
        pendingAdapterOwner=null
        pendingAdapterMatch=null
    }
    private suspend fun settleAdapterUnapplied(row:JSONObject,ad:JSONObject):Boolean {
        val started=pendingAdapter?:return false
        val ticket=started.ticket?:return false
        val shown=ui.officialChallengeIdentity()?:return false
        if(!started.live())return false
        bindAdapter(row,ad,shown)
        val exact=originalCandidate(ticket,row,shown)?:return false
        if(pendingAdapterMatch==null){
            val frame=matchedFrame(exact,started.live)?:return false
            if(frame.kind!=NativeResumeEpisode.MatchedOutcome.STABLE_OFFER_NO_GAIN||
                !NativeResumeEpisode.rememberMatch(svc,ticket,exact){frameCurrent(frame,started.live)})return false
            pendingAdapterMatch=exact
        }
        return pendingAdapterMatch==exact&&adjudicateExactLiveUnapplied(ticket,exact,row,ad,started.live)!=null
    }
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

    suspend fun reviewHandoverMax(run: String, date: String, pending: List<JSONObject>) {
        val keys = pending.map { it.getString("key") }.toMutableSet()
        fun live() = !AutoAccessibilityService.stopRequested && !blocked() && TokyoDate.of() == date &&
            AutoAccessibilityService.currentRunId == run && ReserveDay.active == null &&
            AccountSafetyStore.pending(svc) == null && !LimitedVideoHold.active(svc, date)
        fun frame(card: ChallengeCard): Pair<Int, Int>? {
            ui.refreshCache()
            val window = svc.rootInActiveWindow?.takeIf { it.packageName?.toString() == pkg }?.windowId ?: return null
            val ns = nodes().filter { it.isVisibleToUser && it.windowId == window }
            fun field(id: String) = ns.singleOrNull { it.viewIdResourceName == "$pkg:id/$id" }?.let { ui.label(it) }
            val title = field("text_name")
            val deadline = field("text_date")
            if (!ReserveHandover.detailOf(ns.mapNotNull { it.viewIdResourceName }.toSet(), ns.map { ui.label(it) },
                    title, deadline, card.title, date)) return null
            val attendance = field("text_attended")?.takeIf { it.endsWith(ReserveHandoverMax.ATTENDANCE_SUFFIX) }
                ?.removeSuffix(ReserveHandoverMax.ATTENDANCE_SUFFIX)
            val reward = field("text_point_value")?.replace(",", "")?.toIntOrNull() ?: return null
            return (window to reward).takeIf { ChallengeDetailReceipt.maxMatches(card.title,date,title,deadline,
                attendance,field("boost_count_text"),reward) }
        }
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
                if (HomeStatusPolicy.handoverSettled(row, date)) return@synchronized false
                val proof = ReserveHandoverMax.observation(row,date,identity,first.second,System.currentTimeMillis()) ?: return@synchronized false
                ReliableLedger.saveChallenge(svc, date, row.put(ReserveHandoverMax.FIELD, proof.put("runId", run)))
                true
            }
            if (recorded) Logger.i("RESERVE","run=$run handover_official_max date=$date key=${card.key} mission=${identity.missionId} reward=${first.second}")
            return recorded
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
            if (keys.isEmpty() || !live() || !ReserveHandover.leaveReservationDetail(svc, date, null)) return
        }
        val visible = nodes().filter { it.isVisibleToUser }
        if (!live() || !cleanIsolationPage() ||
            !ReserveHandover.listOrHome(visible.mapNotNull { it.viewIdResourceName }.toSet(), visible.map { ui.label(it) })) return
        AutomationEngine(svc, Prefs.loadBlocking(svc)).auditParticipating(run + "_handover", keys) { review(it) }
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
        Logger.i("CHBOOST", "run=$runId $tag $description")
    }

    /** Per-card binding is established before the first ad; anonymous dialogs are never adopted after restart. */
    private suspend fun watch(runId: String, date: String, row: JSONObject, button: AccessibilityNodeInfo?, initial: Boolean,
        recovering: JSONObject? = null, reservedContinuation:Boolean=false,
        shared:SharedChallengeContinuation.Original?=null, sharedLive:(()->Boolean)?=null,
        ordinaryPanel:TaskRecoveryJournal.OrdinaryOpenPanel?=null,rejoin:OrdinaryCardOpen.Rejoin?=null,
        expectedJoinMission:Long?=null,ordinaryMenu:Boolean=false): Boolean {
        fun rejectedBeforeJoin(reason:OrdinaryCardOpen.PanelBlock=OrdinaryCardOpen.PanelBlock.JOIN_GUARD):Boolean {
            if(ordinaryMenu&&ordinaryPanel!=null)throw TodayCardOpenDeferred(OrdinaryCardOpen.Result.BOUND,block=reason)
            return false
        }
        val ordinaryBasis=ordinaryPanel?.let{TaskRecoveryJournal.readJoinBasis(svc,it)}
        val basisGate=ordinaryBasis?.let{basis->OrdinaryCardOpen.JoinBasisGate(basis){
            ordinaryPanel?.let{TaskRecoveryJournal.readJoinBasis(svc,it)}
        }}
        fun ordinaryBound():Boolean {
            if(ordinaryPanel==null)return true
            val cat=ordinaryPanel.card.cat
            val latest=Prefs.loadBlocking(svc)
            return basisGate?.matches()==true&&joinKeyMatches(date)&&latest.catOn(cat)&&TodayMenuProof.inEffectiveRange(
                activeTravelIngress?.get(cat),latest.kmOf(cat)*1000,ordinaryPanel.card.meters)
        }
        if(!ordinaryBound()||ordinaryBasis?.node?.let{it!=button}==true)return rejectedBeforeJoin()
        val deferRejoin=ordinaryPanel!=null&&rejoin!=null
        var rejoinEntered=false
        var ordinaryEntered=false
        var rejoinPublished=false
        if(ReserveDay.active?.manualUnit!=null&&(recovering!=null||!ReserveDay.beforeNewUnit(date)))return false
        val measuredQueue=currentTravelQueue
        if(measuredQueue!=null&&!measuredQueue.live(svc))return rejectedBeforeJoin()
        var measuredInput:CurrentOfficialResume.WatchEdge?=null
        var measuredDeparture:ForegroundActivityEvent?=null
        var measuredCloseEntered=false
        val strictWatch=shared!=null||measuredQueue!=null
        val ads = row.getJSONArray("ads")
        val previous = if (initial) 0 else row.getInt("boost") + 1
        val rewardBefore = if (initial) null else recovering?.getInt("offeredBefore") ?: ChallengeSignals.offeredReward(labels())
        val steps = if (initial) emptyList() else ChallengeSignals.increments(labels())
        if (!initial) check(rewardBefore != null && (recovering != null || steps.size == 5)) { "official_reward_baseline_missing" }
        val expectedReward = if (initial) null else recovering?.getInt("expectedOfferedAfter") ?: (rewardBefore!! + steps[previous - 1])
        val a = recovering ?: JSONObject().put("runId", runId).put("index", ads.length() + 1).put("initialJoin", initial)
            .put("startedAt", System.currentTimeMillis()).put("state", "AD_OPENING").put("confirmed", false).put("dispatchPhase","RESERVED")
            .put("offeredBefore", rewardBefore ?: JSONObject.NULL).put("expectedOfferedAfter", expectedReward ?: JSONObject.NULL)
        if(measuredQueue!=null&&recovering==null)a.put("measuredQueueWatch",true)
        suspend fun watchNote(stage:String,detail:String=""){
            if(measuredQueue==null)evidence(runId,stage,detail)
            else Logger.i("CHBOOST","run=$runId stage=$stage ordinal=${a.optInt("index")} currentQueue=true")
        }
        if (!initial && recovering == null) a.put("boostSteps", JSONArray(steps))
        if (initial && recovering == null) {
            val point = byId("button_join_boost_point_text")?.let { ui.label(it).removeSuffix("pt").replace(",", "").toIntOrNull() }
                ?: if(ordinaryMenu&&ordinaryPanel!=null)return rejectedBeforeJoin(OrdinaryCardOpen.PanelBlock.REWARD_MISSING)
                   else error("initial_ad_join_reward_baseline_missing")
            val initialSteps = ChallengeSignals.increments(labels())
            if(initialSteps.size!=5&&ordinaryMenu&&ordinaryPanel!=null)
                return rejectedBeforeJoin(OrdinaryCardOpen.PanelBlock.BOOST_TABLE_MISSING)
            check(initialSteps.size == 5) { "initial_boost_table_missing" }
            a.put("expectedJoinReward", point).put("initialBoostSteps", JSONArray(initialSteps))
        }
        fun sharedFront()=shared==null||sharedLive?.invoke()==true&&button!=null&&
            GridOriginalFront.clear(svc,button.windowId)&&MaxBoostDialogPolicy.nativeHost(AutoAccessibilityService.foregroundActivity)
        suspend fun sharedTap():Boolean {
            val original=shared?:return false
            val priorButton=button?:return false
            val generation=DetailEvents.generation()
            if(!sharedFront())return false
            val official=ui.officialChallengeIdentity()?:return false
            if(!original.acceptsDispatch(row,a,official)||DetailEvents.generation()!=generation||!sharedFront())return false
            if(original.requiresNativeOfferControl(a.getInt("index"))){
                if(!AccountSafety.authorize(svc,"challenge_ad"))return false
                val safety=AccountSafetyStore.changeSerial
                val activity=AutoAccessibilityService.foregroundActivity
                val nativeTerms=exactNativeOffer(a,previous,rewardBefore,steps)?:return false
                val fresh=availableNativeBoost(priorButton.windowId,nativeTerms)?:return false
                return ui.clickExactSemanticSent(fresh){
                    DetailEvents.generation()==generation&&AccountSafetyStore.changeSerial==safety&&
                        AutoAccessibilityService.foregroundActivity==activity&&sharedFront()&&
                        availableNativeBoost(priorButton.windowId,nativeTerms)==fresh&&DetailEvents.generation()==generation
                }
            }
            val fresh=nodes().singleOrNull{n->n.windowId==priorButton.windowId&&n.isEnabled&&
                n.viewIdResourceName==priorButton.viewIdResourceName&&ui.label(n).contains("動画を見て報酬をブースト")}?:return false
            val r=Rect();fresh.getBoundsInScreen(r)
            if(r.isEmpty||!fresh.refresh()||!fresh.isVisibleToUser||!fresh.isEnabled)return false
            val rechecked=Rect();fresh.getBoundsInScreen(rechecked)
            if(r!=rechecked||!ui.label(fresh).contains("動画を見て報酬をブースト"))return false
            // This is the same already-authorized Boost ordinal's original tap, not a resume or a replacement.
            return ui.tapObserved(r.centerX(),r.centerY()){
                DetailEvents.generation()==generation&&!AutoAccessibilityService.stopRequested&&sharedFront()
            }.completed==true
        }
        fun ordinaryAtActualInput(allowed:()->Boolean,emit:()->Boolean):Boolean {
            val nonce=ordinaryPanel?.open?.ordinaryNonce?:return emit()
            val mission=a.optJSONObject("officialBinding")?.optLong("missionId")?:0L
            if(!allowed()||!ordinaryBound()||OrdinaryCardOpen.currentJoinEdges.seen(svc.resumeObservationSession,date,mission))return false
            if(!OrdinaryCardOpen.armJoinEffect(svc,date,mission,nonce){allowed()&&ordinaryBound()})return false
            if(!allowed()||!ordinaryBound()||!OrdinaryCardOpen.currentJoinEdges.enter(svc.resumeObservationSession,date,mission)){
                OrdinaryCardOpen.finishJoinEffect(svc,date,mission,nonce,confirmed=false)
                return false
            }
            ordinaryEntered=true
            a.put("ordinaryPhysicalJoinEdge",nonce)
            return emit()
        }
        suspend fun measuredQueueWatch(button:AccessibilityNodeInfo,queue:CurrentTravelQueueProof):Boolean {
            if(!queue.live(svc))return false
            val meters=row.optInt("meters")
            val cat=Cat.ofName(row.optString("cat"))?:return false
            val spec=CurrentOfficialResume.Card(date,cat,row.optString("title"),meters)
            val configRevision=Prefs.fixedRevision.get()
            if(!queue.scope.allowsCurrentCard(spec,Prefs.loadBlocking(svc))||!Prefs.fixedLive(configRevision))return false
            val generation=DetailEvents.generation()
            val safety=AccountSafetyStore.changeSerial
            val activity=AutoAccessibilityService.foregroundActivity
            val w=button.windowId
            fun allowed()=queue.live(svc)&&Prefs.fixedLive(configRevision)&&!blocked()&&
                AccountSafetyStore.changeSerial==safety&&DetailEvents.generation()==generation&&
                AutoAccessibilityService.foregroundActivity==activity&&MaxBoostDialogPolicy.nativeHost(activity)&&
                FocusedOwnedWindow.window(svc,pkg)==w
            if(!allowed())return false
            val fixed=a.optJSONObject("officialBinding")?:return false
            val official=ui.officialChallengeIdentity()?:return false
            if(official.missionId!=fixed.optLong("missionId")||!allowed()||
                (if(initial)official.participationId!=null else official.participationId!=fixed.optLong("participationId")))return false
            val expected=if(initial)null else exactNativeOffer(a,previous,rewardBefore,steps)?:return false
            fun selectable():AccessibilityNodeInfo? {
                if(!allowed())return null
                if(expected!=null)return availableNativeBoost(w,expected)
                if(byId("text_name")?.let{it.windowId==w&&Cards.sameListTitle(ui.label(it),row.optString("title"))}!=true||
                    !ReserveDay.detailDate(byId("text_date")?.let{ui.label(it)},labels(),date)||byId("text_attended")!=null||
                    !joinKeyMatches(date))return null
                return nodes().singleOrNull{n->n.windowId==w&&n.isVisibleToUser&&n.isEnabled&&n.isClickable&&
                    n.viewIdResourceName=="$pkg:id/button_join_boost"&&n.actionList.any{it.id==AccessibilityNodeInfo.ACTION_CLICK}}
            }
            val target=selectable()?:return false
            fun exact()=allowed()&&selectable()==target&&measuredInput==null&&ordinaryBound()
            return ui.clickExactSemanticOwnedAtBoundary(target,queue.owner,::exact){liveEdge,emit->
                if(!liveEdge())false else ordinaryAtActualInput(liveEdge){
                    val last=svc.activityEvent
                    measuredInput=CurrentOfficialResume.WatchEdge(w,last?.sequence?:0L,android.os.SystemClock.uptimeMillis())
                    emit()
                }
            }
        }
        fun causalSdk(ownerStillLive:Boolean):StalledAdRestart.WatchSdk? {
            if(!ownerStillLive||a.optString("dispatchPhase")!="DISPATCHED")return null
            val sdk=StalledAdRestart.watchSdk(svc)?:return null
            val event=svc.activityEvent?:return null
            if(measuredInput?.ownsProvider(event,sdk)!=true||!sdk.current(svc))return null
            val before=measuredDeparture
            if(before!=null&&before!=event)return null
            if(before==null)measuredDeparture=event
            return sdk
        }
        fun measuredSdk()=causalSdk(measuredQueue?.live(svc)==true)
        if(recovering==null){
            if(!sharedFront())return false
            val reread=ui.officialChallengeIdentity()
            if(ordinaryPanel!=null&&!OrdinaryCardOpen.sameJoinOffer(expectedJoinMission,reread))
                return rejectedBeforeJoin(if(reread==null)OrdinaryCardOpen.PanelBlock.IDENTITY_MISSING
                    else OrdinaryCardOpen.PanelBlock.MISSION_CHANGED)
            val official=reread?:error("official_challenge_identity_unavailable_before_dispatch")
            if(!ordinaryBound()||ordinaryPanel?.card?.mission?.let{it!=official.missionId}==true||
                rejoin?.let{!it.current(official)}==true)return rejectedBeforeJoin()
            if(shared!=null&&(!sharedFront()||!shared.acceptsOffer(row,official)))return false
            val observedAt=System.currentTimeMillis()
            if(initial){
                check(!row.has("independentOfficialAliasMission")||row.optLong("independentOfficialAliasMission")==official.missionId){
                    "independent_official_alias_identity_changed_before_dispatch"}
                val unjoined=byId("text_name")?.let{Cards.sameListTitle(ui.label(it),row.optString("title"))}==true&&
                    ReserveDay.detailDate(byId("text_date")?.let{ui.label(it)},labels(),date)&&byId("text_attended")==null&&
                    joinKeyMatches(date)
                if(!unjoined&&ordinaryMenu&&ordinaryPanel!=null)return rejectedBeforeJoin(OrdinaryCardOpen.PanelBlock.PANEL_CHANGED)
                check(unjoined){"official_unjoined_detail_identity_changed"}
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
        // Capture before slow identity confirmation and BOTH durable action-fence writes. Do not reset on a repaint.
        val gridBeforeWrite=if(ReserveDay.active?.gridQuick!=null)svc.fixedEventSeq.get() else null
        val freshKey=if(recovering==null&&ReserveDay.reserving(date))reserveFreshKey(runId,date,row,a,initial,previous,rewardBefore)?:run{
            Logger.i("CHBOOST","run=$runId reserve_key_not_reverified_nothing_written initial=$initial");return false} else null
        if (recovering == null) {
            val cat=Cat.ofName(row.optString("cat"))?:error("category_missing")
            val accepted=TravelSelection.reserve(svc,cat){if(!ordinaryBound()||ReserveDay.active?.gridQuick?.invoke()==false||
                rejoin?.let{!it.matchesSaved(ReliableLedger.existingDayReviewRow(svc,date,it.key))}==true)return@reserve false
                check(ads.length()<startLimit(row)){"per_task_ad_limit"};ads.put(a);row.put("state","AD_OPENING")
                if(deferRejoin)true
                else if(ordinaryPanel!=null&&initial&&rejoin==null)
                    ReliableLedger.saveNewChallengeSlot(svc,date,row,::ordinaryBound)
                else if(rejoin==null){ChallengeStore.save(svc,date,row);true}
                else ReliableLedger.updateChallenge(svc,date,rejoin.key){prior->row.takeIf{rejoin.matchesSaved(prior)}}!=null
            }
            if(accepted!=true){TravelSelection.audit(svc,date,runId,cat);return rejectedBeforeJoin()}
        }
        else {
            val reserved=reservedContinuation&&PendingInitialJoinStore.binding(row)?.let{
                PendingInitialJoinPolicy.mayDispatchReserved(it,date,nativeUnjoined(row))}==true
            check(!a.getBoolean("confirmed") && a.getInt("index") == ads.length() && (reserved||closeDriver.isRecoverableSurface())) { "existing_ad_not_observed" }
            a.put("previousFailure", a.optString("reason")).put("recoveryRunId", runId).put("resumedAt", System.currentTimeMillis())
            val history = a.optJSONArray("recoveries") ?: JSONArray().also { a.put("recoveries", it) }
            history.put(JSONObject().put("runId", runId).put("resumedAt", System.currentTimeMillis()).put("previousReason", a.optString("reason")))
        }
        if(!deferRejoin){active=a;activeRow=row}
        row.put("state", "AD_OPENING")
        if(!deferRejoin)ChallengeStore.save(svc,date,row) // reservation before dispatch
        RunForegroundService.start(svc,(Cat.ofName(row.optString("cat"))?.title?:"出行任务")+" · "+(if(initial)"观看接取广告" else "Boost第"+previous+"次"))
        watchNote( "${row.getString("cat")}_${a.getInt("index")}_${if (recovering == null) "start" else "recover_existing"}", row.toString())
        var closeNode: AccessibilityNodeInfo? = null
        var protectedCloseGeneration=-1L
        var protectedCloseActivity=""
        val evidenceAttempt = row.getString("cat")+"_"+a.getInt("index")
        val incident = FaultStore.recoveryId(a.getString("runId"),"challenge",evidenceAttempt)
        var savedCloseScene = false
        val ownedGrid=ReserveDay.active?.takeIf{it.gridContinue!=null}
        fun stillOriginal()=ownedGrid==null||ReserveDay.active===ownedGrid&&ownedGrid.gridContinue?.invoke()==true&&
            svc.rootInActiveWindow?.let{it.packageName?.toString()==pkg&&GridOriginalFront.clear(svc,it.windowId)}==true
        val freshOriginalError=recovering==null&&!reservedContinuation
        fun liveError()=!AutoAccessibilityService.stopRequested&&!blocked()&&ReserveDay.live(date)&&stillOriginal()&&
            ui.currentPackage()==pkg&&MaxBoostDialogPolicy.nativeHost(AutoAccessibilityService.foregroundActivity)
        val watchController=AutoAccessibilityService.currentRunId
        val watchOwner=CheckinRuntime.ownership.owner()
        val watchReserve=ReserveDay.active
        fun primaryWatch(pass:ReserveDay.Pass)=ReserveDay.active===pass&&
            StalledAdRestartPolicy.primaryReservationWatch(pass,date,TokyoDate.of(),TomorrowClock.nowMinute(),watchController)
        val primaryCausal=watchReserve?.takeIf{recovering==null&&shared==null&&primaryWatch(it)}
        fun primaryCausalLive()=primaryCausal?.let{pass->
            primaryWatch(pass)&&watchOwner!=null&&watchOwner.run==pass.run&&watchOwner.app=="ANA"&&
                CheckinRuntime.ownership.valid(watchOwner,android.os.SystemClock.elapsedRealtime())&&
                !AutoAccessibilityService.stopRequested&&!blocked()
        }==true
        fun ownsStallLane()=ownedGrid==null&&freshOriginalError&&!initial&&
            (if(watchReserve==null)ReserveDay.active==null else primaryWatch(watchReserve))&&
            (strictWatch||closeDriver.sharedEndCardOwnsWatch())
        val stallCloseProbe=AdUiClose(svc) // observation-only, no action authority or prior one-shot suppression
        data class EnteredClose(val scene:StalledAdRestart.WatchEvidence,val node:AccessibilityNodeInfo,val at:Long)
        var lastCloseEntered:EnteredClose?=null
        var observedSdkFrame:Pair<AdFrame,StalledAdRestart.WatchSdk>?=null
        var terminalSdk:StalledAdRestart.WatchEvidence?=null
        var sampledSdk:StalledAdRestart.WatchEvidence?=null
        var quietSdk:StalledAdRestart.WatchEvidence?=null
        var quietDigest:String?=null
        var quietAt=0L
        var postRestartReceiptFence:(()->Boolean)?=null
        var postRestartReceiptBinding:((JSONObject,JSONObject)->Boolean)?=null
        fun stallScene():StalledAdRestart.WatchEvidence? {
            val scene=(if(measuredQueue==null)StalledAdRestart.watchSdk(svc) else measuredSdk())?:return null
            val tree=closeDriver.stallTreeKey()?:return null
            return StalledAdRestart.WatchEvidence(scene,tree).takeIf{scene.current(svc)}
        }
        fun mayRemoveScene(scene:StalledAdRestart.WatchEvidence):Boolean {
            if(stallScene()!=scene)return false
            val fresh=stallCloseProbe.observeProtectedClose(allowMBridgeWebEndCard=true)
            val entered=lastCloseEntered
            // Null is unknown, not an affirmative 'no close'. Never dispose a malformed/ambiguous/early template.
            return StalledAdRestartPolicy.mayRemoveAfterClose(fresh!=null,entered?.node==fresh,
                entered?.scene==scene&&stallScene()==scene,entered!=null&&
                    android.os.SystemClock.elapsedRealtime()-entered.at>=OpaqueRecoveryPolicy.STALL_QUIET_MS)
        }
        suspend fun measureStallScene(scene:StalledAdRestart.WatchEvidence,force:Boolean):String? {
            if(stallScene()!=scene)return null
            // Namespaced close authority does not by itself certify a time-stalled visual end card.
            if(closeDriver.nativeCertifiedSubtypeVisible())return null
            // A certified canvas needs fresh pixel evidence. It must not silently fall back to an unchanged tree.
            val progress=when(closeDriver.stalledMBridgeSurface()){
                MBridgePlaybackPolicy.StallSurface.VERIFIED_WEB_END_CARD->closeDriver.stallProgressKey(forceFresh=force,exactMBridgeEndCard=true)
                MBridgePlaybackPolicy.StallSurface.UNVERIFIED->null
                MBridgePlaybackPolicy.StallSurface.DIFFERENT->if(closeDriver.isStallReviewSurface())
                    closeDriver.stallProgressKey(forceFresh=force) else closeDriver.stallTreeKey()
            }
            return progress?.takeIf{stallScene()==scene}?.let(scene::digest)
        }
        val port = object : AdInteractionPort {
            override fun now() = android.os.SystemClock.elapsedRealtime()
            override fun stopped() = AutoAccessibilityService.stopRequested || !ReserveDay.live(date)||!stillOriginal()||
                (measuredQueue!=null&&!measuredQueue.live(svc))||shared!=null&&sharedLive?.invoke()!=true
            override fun stopReason() = if (!ReserveDay.live(date)) (if(ReserveDay.reserving(date))"tomorrow_reserve_window_closed" else "phone_jst_date_changed") else "user_stopped"
            override suspend fun frame(): AdFrame {
                if(!AccountSafety.authorize(svc,"challenge_ad"))return AdFrame(ui.currentPackage()==pkg,false,manualRequired=true)
                if(!stillOriginal()||measuredQueue?.live(svc)==false)return AdFrame(false,false,blocked=true)
                val causalSdk=if(measuredQueue!=null)measuredSdk() else null
                if(primaryCausal!=null)causalSdk(primaryCausalLive()) // Only for linked next evidence, not TM watch permissions.
                if(ownedGrid==null&&!strictWatch)closeDriver.restoreAdAfterStore()
                val ls = labels()
                val next = ChallengeSignals.nextBoost(ls)
                val offered = ChallengeSignals.offeredReward(ls)
                // Initial receipt must explicitly say joined. Boost receipts must advance exactly one ordinal.
                val confirmedSerial = if (initial && InitialJoinReceiptPolicy.matches(a.optInt("expectedJoinReward"),
                    (0 until a.getJSONArray("initialBoostSteps").length()).map{a.getJSONArray("initialBoostSteps").getInt(it)},ls,ReserveDay.reserving(date))) 1
                    else if (!initial && offered == expectedReward &&
                        (next == previous + 1 || previous == 5 && next == null)) previous + 1 else null
                val nativeReturn=measuredQueue==null||(causalSdk==null&&FocusedOwnedWindow.window(svc,pkg)?.let{w->
                    measuredInput?.ownsNativeReturn(svc.activityEvent,measuredDeparture,w)
                }==true)
                if(confirmedSerial==previous+1&&nativeReturn)return AdFrame(true,true,confirmedSerial,true)
                val candidateGeneration=DetailEvents.generation()
                val candidateActivity=AutoAccessibilityService.foregroundActivity
                closeNode = if(!strictWatch)closeDriver.identifyClose(allowUnityRightPlayableAdvance=true,allowOwnedWarningPlayback={ownedGrid==null&&!stopped()&&!blocked()&&stillOriginal()})
                    else if(measuredQueue!=null&&causalSdk==null)null
                    else closeDriver.observeProtectedClose(allowMBridgeWebEndCard=ownedGrid==null).takeIf{
                        DetailEvents.generation()==candidateGeneration&&AutoAccessibilityService.foregroundActivity==candidateActivity
                    }
                if(strictWatch&&closeNode!=null){
                    protectedCloseGeneration=candidateGeneration;protectedCloseActivity=candidateActivity
                }
                // R5b review: no canvas probe touch during a reservation; an ad that needs it ends UNCONFIRMED (pass stops).
                if (closeNode == null && !strictWatch && !ReserveDay.reserving(date) && closeDriver.revealIfNeeded())
                    closeNode = closeDriver.identifyClose(allowUnityRightPlayableAdvance=true,allowOwnedWarningPlayback={ownedGrid==null&&!stopped()&&!blocked()&&stillOriginal()})
                if (closeDriver.observedStoreOverlay && !a.optBoolean("storeSheetObserved")) {
                    a.put("storeSheetObserved", true); ChallengeStore.save(svc, date, row)
                }
                if (closeDriver.returnedViaPangleLauncher && !a.optBoolean("pangleReplayReturnObserved")) {
                    a.put("pangleReplayReturnObserved", true); ChallengeStore.save(svc, date, row)
                }
                val ad = if(measuredQueue!=null)causalSdk!=null else ui.currentPackage() == pkg && (closeDriver.isAdSurface() ||
                    nodes().any { AdSignals.part(listOf(ui.label(it))) != null || ui.label(it).contains("Skip Ad") })
                val returned = ui.currentPackage() == pkg && !ad && nativeReturn && (ChallengeSignals.dialog(ls) || confirmedSerial != null)
                val provedSerial=confirmedSerial.takeIf{nativeReturn}
                return AdFrame(ui.currentPackage() == pkg, returned, provedSerial, provedSerial == previous + 1,
                    closeNode != null, error = AdSignals.error(ls), blocked = blocked(), adSurface = ad,
                    part = AdSignals.part(ls), storeOverlay = closeDriver.observedStoreOverlay,
                    nativePangleRender = closeDriver.isNativePangleRender(),
                    unitySkipStoreVideo = measuredQueue==null&&ui.currentPackage() == pkg &&
                        UnityClosePolicy.skipStoreVideo(AutoAccessibilityService.foregroundActivity, ls),
                    unityRightPlayable=closeDriver.observedUnityRightPlayable,
                    advanceControl=closeDriver.observedAdvanceControl,
                    animatedPlayable=ad&&closeDriver.isAnimatedVideoPlayable(),
                    closeControl=closeNode?.let{n->Rect().let{r->n.getBoundsInScreen(r);AdCloseControl(n.windowId,r.left,r.top,r.right,r.bottom)}},
                    verifiedFyberCorner=closeDriver.verifiedFyberCorner!=null,
                    nativeChallengeDisplayError=if(measuredQueue==null&&!ad&&AdSignals.loadFailure(ls)&&
                        BoundChallengeDisplayError.currentOrigin(freshOriginalError,liveError())){
                        val controller=AutoAccessibilityService.currentRunId
                        val window=ui.root()?.windowId
                        if(window==null||!MaxBoostDialogPolicy.nativeHost(AutoAccessibilityService.foregroundActivity)||
                            !GridOriginalFront.clear(svc,window))null else {
                            val messages=nodes().filter{it.windowId==window&&it.viewIdResourceName=="android:id/message"}.map{ui.label(it)}
                            if(!liveError()||!GridOriginalFront.clear(svc,window)||AutoAccessibilityService.currentRunId!=controller)null
                            else BoundChallengeDisplayError.observe(window,controller,System.currentTimeMillis(),messages)
                        }
                    }else null).also{frame->
                        observedSdkFrame=if(ownsStallLane()&&frame.adSurface&&!frame.error&&!frame.blocked&&!frame.receipt)
                            StalledAdRestart.watchSdk(svc)?.let{frame to it} else null
                    }
            }
            override fun timeoutFrame(last:AdFrame,frameAt:Long){
                val observed=observedSdkFrame?:return
                terminalSdk=if(observed.first===last&&last.anaForeground&&last.adSurface&&!last.entry&&!last.limit&&
                    !last.storeOverlay&&!last.error&&!last.blocked&&!last.receipt&&now()-frameAt in 0..4000L)
                    stallScene()?.takeIf{it.sdk==observed.second} else null
            }
            override fun preferFirstCertifiedCloseAtTimeout()=ownsStallLane()&&closeNode!=null

            override suspend fun close(): Boolean {
                val n = closeNode ?: return false
                val scene=if(ownsStallLane())stallScene() else null
                if (ChallengeSignals.dialog(labels())||!stillOriginal()||shared!=null&&sharedLive?.invoke()!=true) return false
                if(measuredQueue!=null){
                    val sdk=measuredSdk()?:return false
                    fun exact()=!measuredCloseEntered&&!stopped()&&!blocked()&&stillOriginal()&&measuredSdk()==sdk&&
                        n.windowId==sdk.window&&protectedCloseActivity==sdk.activity&&DetailEvents.generation()==protectedCloseGeneration
                    return closeDriver.sendProtectedAdAction(n,ui,measuredQueue.owner,::exact){
                        measuredCloseEntered=true // true or physically entered/uncertain, never send the same live watch twice.
                        if(scene?.sdk==sdk)lastCloseEntered=EnteredClose(scene,n,android.os.SystemClock.elapsedRealtime())
                    }
                }
                when(val common=closeDriver.dispatchCommonMBridgeClose(n){
                    !stopped()&&!blocked()&&stillOriginal()&&ownedGrid==null&&
                        (shared==null||sharedLive?.invoke()==true)&&!ChallengeSignals.dialog(labels())
                }){
                    MBridgePlaybackPolicy.CommonClose.NOT_THIS_TYPE->Unit
                    else->{
                        if(scene!=null&&common in setOf(MBridgePlaybackPolicy.CommonClose.SENT,MBridgePlaybackPolicy.CommonClose.UNCERTAIN))
                            lastCloseEntered=EnteredClose(scene,n,android.os.SystemClock.elapsedRealtime())
                        return common==MBridgePlaybackPolicy.CommonClose.SENT
                    }
                }
                if(ownedGrid!=null){
                    // A secondary slot never enters a store, taps canvas/coordinates, sends Back, or restores an app.
                    val seq=svc.fixedEventSeq.get();val at=android.os.SystemClock.elapsedRealtime()
                    val name=ui.label(n).trim()
                    if(name !in setOf("閉じる","広告を閉じる","Close ad","Close")||!n.refresh()||!n.isClickable||
                        !n.isVisibleToUser||!n.isEnabled||ui.label(n).trim()!=name||!stillOriginal())return false
                    return synchronized(ReliableLedger){synchronized(AccountSafetyStore){
                        ReserveDay.active===ownedGrid&&ownedGrid.gridContinue?.invoke()==true&&svc.fixedEventSeq.get()==seq&&
                            android.os.SystemClock.elapsedRealtime()-at in 0..500L&&ExistingUiInput.send({
                                !RewardClaimPolicy.nativeRetained(svc,ownedGrid.runDay)&&svc.fixedEventSeq.get()==seq&&
                                    ReserveDay.active===ownedGrid&&ownedGrid.gridContinue?.invoke()==true&&
                                    android.os.SystemClock.elapsedRealtime()-at in 0..500L
                            }){n.performAction(AccessibilityNodeInfo.ACTION_CLICK)}
                    }}
                }
                val rightAdvance=closeDriver.observedUnityRightStoreAdvance
                val rightEnd=closeDriver.observedUnityRightEndCross
                if (rightAdvance || rightEnd || !savedCloseScene && System.currentTimeMillis() - a.getLong("startedAt") >= 95_000L) {
                    if(!rightAdvance)savedCloseScene=true
                    val window = n.windowId
                    FaultStore.beforeRecovery(svc,runId,"challenge",evidenceAttempt,incident,
                        if(rightAdvance)"unity_store_advance" else if(rightEnd)"unity_post_store_close" else "ad_close")
                    ui.refreshCache()
                    if (stopped() || ui.root()?.windowId != window || ChallengeSignals.dialog(labels()) || !n.refresh()) return false
                }
                val r = closeDriver.controlBounds(n) ?: return false
                val fyberCorner=closeDriver.verifiedFyberCorner
                if(fyberCorner!=null&&(ui.currentPackage()!=pkg||ui.root()?.windowId!=fyberCorner.window||
                    fyberCorner!=AdCloseControl(n.windowId,r.left,r.top,r.right,r.bottom)))return false
                Logger.i("CHCLOSE", "run=$runId store=${closeDriver.observedStoreOverlay} bounds=$r")
                val sent=if(shared==null){
                    closeDriver.dispatchUnityRightStoreAction(n)?:
                        if(closeDriver.observedTapOnly)ui.tap(r.centerX(),r.centerY()) else ui.click(n)
                }else{
                    fun stillNative()=sharedLive?.invoke()==true&&DetailEvents.generation()==protectedCloseGeneration&&
                        AutoAccessibilityService.foregroundActivity==protectedCloseActivity&&GridOriginalFront.clear(svc,n.windowId)
                    if(!stillNative()||!n.refresh()||!n.isVisibleToUser||!n.isEnabled||!n.isClickable||
                        closeDriver.controlBounds(n)!=r)return false
                    val exactOwner=watchOwner?:return false
                    closeDriver.sendProtectedAdAction(n,ui,exactOwner,::stillNative){
                        if(scene?.sdk?.current(svc)==true)lastCloseEntered=EnteredClose(scene,n,android.os.SystemClock.elapsedRealtime())
                    }
                }
                if(fyberCorner!=null)Logger.i("CHCLOSE","run=$runId fyber_corner_gesture_completed=$sent bounds=$r")
                return sent
            }
            override suspend fun receiptObserved(frame:AdFrame,before:Int) {
                check(stillOriginal()&&frame.anaForeground&&frame.receipt&&frame.watched==before+1&&ReserveDay.live(date)){"receipt_identity_not_verified"}
                val gen=DetailEvents.generation()
                val receiptWindow=if(shared==null&&measuredQueue==null)null else ui.root()?.windowId
                fun liveReceipt()=(shared==null||sharedLive?.invoke()==true&&receiptWindow!=null&&
                    GridOriginalFront.clear(svc,receiptWindow)&&DetailEvents.generation()==gen)&&
                    (measuredQueue==null||measuredQueue.live(svc)&&receiptWindow!=null&&
                        GridOriginalFront.clear(svc,receiptWindow)&&DetailEvents.generation()==gen)&&
                    postRestartReceiptFence?.invoke()!=false
                check(liveReceipt()){"shared_original_receipt_window_unverified"}
                val current=ChallengeStore.find(svc,date,row.getString("key"))?:error("receipt_identity_missing")
                val persisted=current.getJSONArray("ads").getJSONObject(current.getJSONArray("ads").length()-1)
                check(persisted.getString("runId")==a.getString("runId")&&persisted.getInt("index")==a.getInt("index")&&persisted.getLong("startedAt")==a.getLong("startedAt")){"receipt_attempt_changed"}
                val gridReceiptSeq=svc.fixedEventSeq.get()
                var official=ui.officialChallengeIdentity()
                if(official==null){
                    // SDK exit can replace the native Window while the bounded diagnostic is read.
                    // Retry observation once, never retry dispatch or accept a different positive identity.
                    delay(500);ui.refreshCache()
                    check(closeDriver.isNativeChallengeReceipt()){"native_receipt_disappeared_during_identity_read"}
                    official=ui.officialChallengeIdentity()
                }
                check(OfficialChallengeBinding.matches(row,persisted,official)){"official_receipt_participation_mismatch"}
                val recognized=checkNotNull(official)
                check(measuredQueue==null||liveReceipt()&&receiptWindow!=null&&
                    (postRestartReceiptFence?.invoke()==true||
                        measuredInput?.ownsNativeReturn(svc.activityEvent,measuredDeparture,receiptWindow)==true)&&
                    a.optBoolean("adDepartureObserved")&&a.optString("dispatchPhase")=="DISPATCHED"&&
                    (initial||recognized.boostCount==previous)){
                    "measured_queue_receipt_not_bound_to_current_dispatched_work"}
                check(shared==null||shared.acceptsReceipt(current,persisted,recognized,before)&&liveReceipt()){
                    "shared_original_receipt_ordinal_or_identity_unverified"
                }
                val freshLabels=labels()
                check(!closeDriver.isAdSurface()&&(if(initial)InitialJoinReceiptPolicy.matches(a.getInt("expectedJoinReward"),
                    (0 until a.getJSONArray("initialBoostSteps").length()).map{a.getJSONArray("initialBoostSteps").getInt(it)},freshLabels,ReserveDay.reserving(date))
                    else ChallengeSignals.offeredReward(freshLabels)==expectedReward&&
                        (ChallengeSignals.nextBoost(freshLabels)==previous+1||previous==5&&ChallengeSignals.nextBoost(freshLabels)==null&&
                            // R5b review B3: for a reservation the 5th needs ANA's own max copy, not just a missing next ordinal.
                            (!(measuredQueue!=null||ReserveDay.reserving(date)||ReserveDay.handedOver(row,date))||
                                MaxBoostDialogPolicy.hasCopy(freshLabels))))){"official_receipt_progress_changed_during_identity_read"}
                // R5b review 3: the identity read may cross 23:30; nothing is written for a reservation outside its window.
                check(ReserveDay.live(date)&&stillOriginal()){"receipt_after_reserve_window"}
                val stamp=System.currentTimeMillis()
                fun mark(dst:JSONObject,act:JSONObject){
                    act.put("officialReceiptIdentity",JSONObject().put("missionId",recognized.missionId).put("participationId",recognized.participationId)
                        .put("observedAt",stamp).put("source",OfficialChallengeBinding.SOURCE))
                    act.put("previousFailure",act.optString("reason")).put("confirmed",true).put("state",AdState.REWARD_CONFIRMED.name)
                        .put("receiptObservedAt",stamp).put("finishedAt",stamp).put("afterSerial",before+1)
                        .put("offeredAfter",if(initial)act.getInt("expectedJoinReward") else expectedReward).put("reason","")
                    dst.put("joined",true).put("boost",if(initial)0 else previous).put("state","JOINED")
                        .put("offeredReward",act.getInt("offeredAfter")).put("rewardMeaning","offered_on_real_challenge_completion_not_account_credit")
                    dst.remove("error")
                }
                if(ownedGrid==null&&shared==null&&postRestartReceiptFence==null&&measuredQueue==null){
                    mark(row,a);ChallengeStore.save(svc,date,row)
                }
                else{
                    var toSave:JSONObject?=null
                    check(ChallengeStore.scopedCommit({
                        if(shared==null&&postRestartReceiptFence==null&&measuredQueue==null)
                            ReserveDay.active===ownedGrid&&ownedGrid?.gridContinue?.invoke()==true&&svc.fixedEventSeq.get()==gridReceiptSeq
                        else liveReceipt()&&ChallengeStore.find(svc,date,row.getString("key"))?.let{latestRow->
                            val latest=lastMatchedAd(latestRow)?:return@let false
                            val bound=if(postRestartReceiptFence!=null)postRestartReceiptBinding?.invoke(latestRow,latest)==true
                                else if(measuredQueue!=null)liveReceipt()&&stillOriginal()&&
                                    latest.optString("dispatchPhase")=="DISPATCHED"&&latest.optBoolean("adDepartureObserved")&&
                                    latest.optJSONObject("officialBinding")?.toString()==persisted.optJSONObject("officialBinding")?.toString()&&
                                    OfficialChallengeBinding.matches(latestRow,latest,recognized)
                                else shared?.acceptsReceipt(latestRow,persisted,recognized,before)==true
                            if(bound&&liveReceipt()){toSave=latestRow;true}else false
                        }==true&&liveReceipt()
                    },{
                        val copy=toSave?:JSONObject(row.toString())
                        val copyAd=copy.getJSONArray("ads").getJSONObject(a.getInt("index")-1)
                        mark(copy,copyAd)
                        ChallengeStore.save(svc,date,copy)
                        if(toSave!=null){copy.keys().forEach{key->row.put(key,copy.get(key))}
                            copyAd.keys().forEach{key->a.put(key,copyAd.get(key))};row.getJSONArray("ads").put(a.getInt("index")-1,a)
                            row.remove("error")
                        }else mark(row,a)
                    })){"original_scoped_receipt_changed"}
                }
                if(initial&&recovering==null&&ownedGrid==null&&shared==null)
                    TaskRecoveryJournal.confirmedCurrentJoin(svc,currentTaskOpen,row,a,recognized,
                        ChallengeSignals.nextBoost(freshLabels)?.minus(1)){liveReceipt()&&stillOriginal()&&ReserveDay.live(date)}
            }
            override suspend fun dismissReceipt() {} // preserve official Boost panel for the next verified action
            override suspend fun state(state: AdState) {
                if (state == AdState.AD_PLAYING&&(measuredQueue==null||measuredSdk()!=null)) a.put("adDepartureObserved", true)
                if(!a.optBoolean("confirmed"))a.put("state", state.name)
                ChallengeStore.save(svc, date, row)
                if(state==AdState.AD_PLAYING&&recovering==null)
                    TaskRecoveryJournal.nextAccepted(svc,row,a,measuredInput,measuredDeparture)
                if (state == AdState.AD_CLOSE_AVAILABLE && closeDriver.recentlyRevealed) {
                    Logger.i("CHBOOST", "run=$runId ephemeral_close_available_after_single_tap")
                } else watchNote( "${row.getString("cat")}_${a.getInt("index")}_${state.name}")
            }
            override suspend fun progress(part: AdPart) {
                watchNote( "${row.getString("cat")}_${a.getInt("index")}_part_${part.current}")
            }
            override suspend fun diagnostic(reason:String){
                if(measuredQueue==null)FaultStore.capture(svc,runId,"challenge",reason,row.getString("cat")+"_"+a.getInt("index"))
                else Logger.i("CHBOOST","run=$runId ordinal=${a.optInt("index")} currentQueue=true observation="+reason.take(120))
            }
            // 11/19 (Gemini review G): the same evidence the outer restart already accepts. Canvas sample when the shape is
            // known, otherwise the node-tree digest, so AppLovin playables get their frozen proof inside this attempt.
            override suspend fun stallProgressKey():String? {
                val scoped=ownsStallLane()
                val scene=if(scoped)stallScene()?:return null else null
                if(scene==null)return (if(closeDriver.isStallReviewSurface())closeDriver.stallProgressKey() else null)?:closeDriver.stallTreeKey()
                val progress=measureStallScene(scene,false)
                sampledSdk=scene.takeIf{progress!=null}
                return progress
            }
            override suspend fun stallBack(animated:Boolean):Boolean {
                if(ownedGrid!=null||strictWatch||closeDriver.commonMBridgeOwnsWatch())return false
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
                watchNote("${row.getString("cat")}_${a.getInt("index")}_stall_single_back",
                    (if(animated)"animated AppLovin playable, 65s played, no ad close/store/receipt in the deciding frame" else "verified no progress 30s")+"; one system Back; returning is never a receipt")
                val sent=TaskRecoveryJournal.back(svc,ui,TaskRecoveryJournal.Reason.STALLED_WATCH_BACK,
                    TaskRecoveryJournal.challengeTask(row,a,currentTaskOpen)){!stopped()&&!blocked()&&stillOriginal()}
                FaultStore.recoveryEvent(runId,incident,"single_back",if(sent)"sent" else "not_sent")
                return sent
            }
            override suspend fun stallReviewed(quietMs:Long,key:String){
                check(!stopped()&&!blocked()&&!a.optBoolean("confirmed")){"stall_review_binding_changed"}
                if(ownsStallLane()&&quietMs>=OpaqueRecoveryPolicy.STALL_QUIET_MS){
                    quietSdk=sampledSdk?.takeIf{it.ownsDigest(key)&&stallScene()==it}
                    quietDigest=key.takeIf{quietSdk!=null}
                    quietAt=System.currentTimeMillis()
                }
                a.put("stallReview",JSONObject().put("controllerRun",runId).put("quietMs",quietMs)
                    .put("finishedAt",System.currentTimeMillis()).put("frameKey",key.take(512)))
                ChallengeStore.save(svc,date,row)
            }
            var extendedSource = "native_pangle"
            override suspend fun extendedObservationSource(source: String) { extendedSource = source }
            override suspend fun observationBudgetChanged(ms: Long) {
                if (extendedSource == "native_pangle") {
                    a.put("nativePangleObservationBudgetMs", ms); ChallengeStore.save(svc, date, row)
                    watchNote( "${row.getString("cat")}_${a.getInt("index")}_nativePangle_wait", "same attempt; native SDK close only; absolute300s observation cap")
                } else {
                    a.put("extendedObservationBudgetMs", ms).put("extendedObservationSource", extendedSource); ChallengeStore.save(svc, date, row)
                    watchNote( "${row.getString("cat")}_${a.getInt("index")}_${extendedSource}_wait", "same attempt; Skip never tapped; absolute300s observation cap")
                }
            }
        }
        val dispatchRequired=recovering==null||reservedContinuation
        val dispatched=if(dispatchRequired&&button!=null&&!blocked()&&!AutoAccessibilityService.stopRequested&&ReserveDay.live(date)){
            // Persist before the gesture: a process death after this fence is never treated as unsubmitted.
            AdDispatchProtocol.dispatch({phase->
                a.put("dispatchPhase",phase).put(if(phase=="ARMED")"dispatchArmedAt" else "dispatchCompletedAt",System.currentTimeMillis())
                if(primaryCausal!=null)a.put("tmCausalWatch",true)
                if(!deferRejoin||rejoinPublished)ChallengeStore.save(svc,date,row)
            },{!blocked()&&!AutoAccessibilityService.stopRequested&&ReserveDay.live(date)&&sharedFront()&&
                // R5b review 2/5: a reservation taps the control it re-verified just before writing, after cheap checks only.
                (if(ReserveDay.reserving(date))freshKey?.let{k->
                    if(shared!=null)return@let ReserveDay.active?.gridQuick?.invoke()!=false&&
                        reserveTapKey(date,row,initial,previous,rewardBefore,k.windowId)!=null&&sharedTap()
                    val fast=ReserveDay.active?.gridQuick
                    if(fast==null)reserveTapKey(date,row,initial,previous,rewardBefore,k.windowId)?.let reservationInput@{target->
                        if(primaryCausal==null)tap(target) else {
                            val owner=watchOwner?:return@reservationInput false
                            val rect=Rect().also(target::getBoundsInScreen)
                            val beforeGeneration=DetailEvents.generation()
                            val beforeActivity=AutoAccessibilityService.foregroundActivity
                            val beforeEvent=svc.activityEvent
                            if(rect.isEmpty)return@reservationInput false
                            ui.tapObservedOwned(rect.centerX(),rect.centerY(),owner){
                                val fresh=reserveTapKey(date,row,initial,previous,rewardBefore,k.windowId)
                                if(!primaryCausalLive()||measuredInput!=null||fresh!=target||!target.refresh()||
                                    !target.isVisibleToUser||!target.isEnabled||Rect().also(target::getBoundsInScreen)!=rect)false
                                else {
                                    val focus=FocusedOwnedWindow.window(svc,pkg)
                                    measuredInput=CurrentOfficialResume.WatchEdge.fromFocusedNative(k.windowId,focus,beforeActivity,
                                        beforeEvent,DetailEvents.generation()==beforeGeneration&&svc.activityEvent==beforeEvent&&
                                            AutoAccessibilityService.foregroundActivity==beforeActivity&&
                                            Rect().also(target::getBoundsInScreen)==rect,
                                        android.os.SystemClock.uptimeMillis())
                                    true // Existing primary business input; missing witness only prevents incident closure.
                                }
                            }.completed==true
                        }
                    }
                    else {
                        val seq=svc.fixedEventSeq.get()
                        val currentIdentity=ui.officialChallengeIdentity()
                        val expected=a.optJSONObject("officialBinding")
                        val idOk=currentIdentity!=null&&expected!=null&&currentIdentity.missionId==expected.optLong("missionId")&&
                            (if(initial)currentIdentity.participationId==null else (currentIdentity.participationId?:0L)>0L&&currentIdentity.participationId==expected.optLong("participationId"))
                        val clock=android.os.SystemClock.elapsedRealtime()
                        val exact=if(idOk&&seq==gridBeforeWrite&&seq==svc.fixedEventSeq.get()&&fast()&&GridOriginalFront.clear(svc,k.windowId))reserveTapKey(date,row,initial,previous,rewardBefore,k.windowId) else null
                        if(exact==null||!exact.refresh()||!exact.isClickable||!exact.isVisibleToUser||!exact.isEnabled||
                            svc.fixedEventSeq.get()!=seq||android.os.SystemClock.elapsedRealtime()-clock !in 0..500L){
                            a.put("dispatchPhase","NOT_DISPATCHED").put("gridNoInputProof",FixedOriginalRecheck.ZERO);ChallengeStore.save(svc,date,row);false
                        }else{
                            var entered=false
                            val sent=synchronized(ReliableLedger){synchronized(AccountSafetyStore){
                                if(!fast()||svc.fixedEventSeq.get()!=seq||android.os.SystemClock.elapsedRealtime()-clock !in 0..500L)false
                                else{entered=true;exact.performAction(AccessibilityNodeInfo.ACTION_CLICK)}
                            }}
                            if(!entered){a.put("dispatchPhase","NOT_DISPATCHED").put("gridNoInputProof",FixedOriginalRecheck.ZERO);ChallengeStore.save(svc,date,row)}
                            sent
                        }
                    }
                }==true
                 else if(shared!=null)sharedTap()
                  else if(measuredQueue!=null)measuredQueueWatch(button,measuredQueue)


                  else if(ordinaryPanel!=null&&ordinaryBasis!=null&&basisGate!=null){
                    fun live():Boolean {
                        val category=Cat.ofName(row.optString("cat"))?:return false
                        val latest=Prefs.loadBlocking(svc)
                        return ordinaryBound()&&button==ordinaryBasis.node&&latest.catOn(category)&&TodayMenuProof.inEffectiveRange(
                            activeTravelIngress?.get(category),latest.kmOf(category)*1000,row.optInt("meters"))
                    }
                    val r=ordinaryBasis.bounds
                    val proof=rejoin
                    val call=if(!deferRejoin)null else TaskRecoveryJournal.reserveOrdinaryRejoin(svc,ordinaryPanel,
                        checkNotNull(proof),row,::live)
                    if(deferRejoin&&call==null)false else {
                        val result=ui.tapObservedOwnedAtBoundary(r.centerX(),r.centerY(),ordinaryPanel.open.scope.token,::live){allowed,emit->
                            basisGate.atEdge(allowed,{
                                call==null||TaskRecoveryJournal.armOrdinaryRejoin(svc,call,allowed)
                            },{
                                if(call!=null)TaskRecoveryJournal.zeroOrdinaryRejoin(svc,call)
                            },{
                                if(call==null)ordinaryAtActualInput(allowed,emit) else {
                                    val exactProof=checkNotNull(proof)
                                    rejoinEntered=true // next synchronous call is the original Android dispatchGesture
                                    OrdinaryCardOpen.emitThenPublish(emit){
                                        val published=ReliableLedger.updateChallenge(svc,date,exactProof.key){prior->
                                            if(exactProof.matchesSaved(prior)&&TaskRecoveryJournal.armedOrdinaryRejoin(svc,call,row))
                                                JSONObject(row.toString()) else null
                                        }
                                        if(published!=null){rejoinPublished=true;active=a;activeRow=row}
                                    }
                                }
                            })
                        }
                        if(call!=null&&!rejoinEntered)TaskRecoveryJournal.zeroOrdinaryRejoin(svc,call)
                        result.completed==true&&(!deferRejoin||rejoinPublished)
                    }
                  }else tap(button))})
        }else !dispatchRequired
        if(deferRejoin&&!rejoinPublished)return false // zero/unknown publication never settles an existing receipt
        if(ordinaryPanel!=null&&initial&&!ordinaryEntered&&!deferRejoin){
            ordinaryPanel.open.ordinaryNonce?.let{ReliableLedger.discardOrdinaryZeroInput(svc,date,row,it)}
            active=null;activeRow=null
            return rejectedBeforeJoin()
        }
        val result = try{if(!blocked()&&!AutoAccessibilityService.stopRequested&&ReserveDay.live(date)&&dispatched)
            AdInteraction(port).awaitReceipt(previous) else AdReceipt(AdState.UNCONFIRMED,reason="dispatch_interrupted")
        }catch(t:Throwable){closeDriver.releaseVisualCache();throw t}finally{closeNode=null}
        // R5b review: a reservation counts only the receipt that passed [receiptObserved] (bound participation + fresh copy).
        val ownedStall=ownsStallLane()&&!result.reward&&StalledAdRestartPolicy.ownedWatchTimeout(result.reason,
            active===a&&activeRow===row&&(if(watchReserve==null)watchController.startsWith("RT") else primaryWatch(watchReserve)),
            dispatched&&a.optString("dispatchPhase")=="DISPATCHED",
            a.optBoolean("adDepartureObserved"),result.state==AdState.UNCONFIRMED&&!a.optBoolean("confirmed"),false)
        val restartSdk=if(ownedStall)terminalSdk?.takeIf{stallScene()==it} else null
        if(ownedStall)a.put(StalledAdRestartPolicy.OWNED_WATCH_REVIEW,true)
        val reserving=ReserveDay.reserving(date)
        val verified = a.optBoolean("confirmed") ||
            shared==null&&measuredQueue==null&&!reserving&&result.completed&&result.reward&&ChallengeSignals.verifiedAdvance(previous,result.after)
        if(!a.optBoolean("confirmed"))a.put("finishedAt",System.currentTimeMillis()).put("state",result.state.name)
            .put("confirmed",verified).put("reason",result.reason).put("afterSerial",result.after)
            .put("offeredAfter",ChallengeSignals.offeredReward(labels())?:JSONObject.NULL)
        if (verified) {
            row.put("joined", true).put("boost", if (initial) 0 else previous).put("state", "JOINED")
                .put("offeredReward", if(a.optBoolean("confirmed"))a.getInt("offeredAfter") else ChallengeSignals.offeredReward(labels()) ?: JSONObject.NULL)
                .put("rewardMeaning", "offered_on_real_challenge_completion_not_account_credit")
            row.remove("error")
        } else row.put("state", "UNCONFIRMED").put("error", result.reason)
        if(!verified)result.nativeChallengeDisplayError?.let{seen->
            BoundChallengeDisplayError.record(row,a,seen,freshOriginalError,
                liveError()&&AutoAccessibilityService.currentRunId==seen.controller&&GridOriginalFront.clear(svc,seen.window))
        }
        ChallengeStore.save(svc, date, row)
        try{
            if(!verified&&measuredQueue==null)FaultStore.capture(svc,runId,"challenge",result.reason,row.getString("cat")+"_"+a.getInt("index"))
            watchNote( "${row.getString("cat")}_${a.getInt("index")}_result", row.toString())
            if(!verified&&restartSdk!=null&&watchOwner!=null){
                val panel=OfficialChallengeBinding.participation(row,a)?.let{id->
                    NativeResumeEpisode.Match(row.getString("key"),runId,a.getInt("index"),a.getLong("startedAt"),
                        id.missionId,checkNotNull(id.participationId),previous-1,checkNotNull(rewardBefore),checkNotNull(expectedReward),steps)
                }
                fun expectedDay()=if(watchReserve==null)ReserveDay.active==null&&AutoAccessibilityService.activeRoutineDay()==date&&TokyoDate.of()==date
                    else primaryWatch(watchReserve)
                fun live()=active===a&&activeRow===row&&expectedDay()&&
                    AutoAccessibilityService.currentRunId==watchController&&watchOwner.run==watchController&&
                    CheckinRuntime.ownership.valid(watchOwner,android.os.SystemClock.elapsedRealtime())&&
                    (shared==null||sharedLive?.invoke()==true)&&!blocked()&&!AutoAccessibilityService.stopRequested&&
                    AccountSafetyStore.pending(svc)==null&&AccountSafetyStore.changeSerial==restartSdk.sdk.safety
                fun currentExact(current:JSONObject,latest:JSONObject):Boolean {
                    val fixed=a.optJSONObject("officialBinding")?:return false
                    return panel!=null&&matchedCurrent(current,panel,date)===latest&&
                        current.optString("state")=="UNCONFIRMED"&&latest.optString("state")=="UNCONFIRMED"&&
                        (watchReserve==null||current.optString("reserveSource")==ReserveDay.SOURCE&&
                            current.optString("reserveRunDay")==watchReserve.runDay&&
                            row.optString("reserveRun").isNotBlank()&&current.optString("reserveRun")==row.optString("reserveRun"))&&
                        latest.optJSONObject("officialBinding")?.toString()==fixed.toString()&&fixed.optString("controllerRun")==watchController&&
                        latest.optString("reason")==result.reason&&latest.optBoolean("adDepartureObserved")&&
                        latest.optLong("finishedAt")==a.optLong("finishedAt")&&latest.optLong("dispatchCompletedAt")==a.optLong("dispatchCompletedAt")&&
                        !latest.has("officialReceiptIdentity")&&!latest.has("nativeRecoveryStartedAt")&&!latest.has("nativeRecoveryStage")&&
                        (shared==null||shared.acceptsReceipt(current,latest,panel.identity.copy(boostCount=previous),previous))&&live()
                }
                val recoveryTask=TaskRecoveryJournal.challengeTask(row,a,currentTaskOpen)
                val recoveryEdge=Cat.ofName(row.optString("cat"))?.let{cat->
                    TaskRecoveryJournal.ChallengeEdge(cat,row.optString("key"),a.optString("runId"),a.optInt("index"),a.optLong("startedAt"))
                }
                val recoveryOwner=TaskRecoveryJournal.Owner(watchOwner,watchReserve?.runDay?:date,date,watchReserve)
                var priorWatchFrontier:CurrentOfficialResume.OwnedWatchFrontier?=null
                fun stillUnknown():Boolean {
                    // This is also the final ChallengeStore -> ReliableLedger -> account lock's predicate.
                    // Read the official-ad journal under that monitor without taking OfficialAdStore's inverse lock.
                    val inLedger=Thread.holdsLock(ReliableLedger)
                    if(watchReserve!=null&&!StalledAdRestart.reservationCanOwnForegroundAd(svc,watchReserve.runDay,a.optLong("startedAt"),inLedger=inLedger))return false
                    val daily=if(inLedger)OfficialAdStore.attemptsInLedger(svc,date,readOnly=true) else OfficialAdStore.attempts(svc,date,readOnly=true)
                    val queue=measuredQueue?.takeIf{it.live(svc)}
                    val max=MaxBoostCompletionStore.pending(svc,date,readOnly=true)
                    val differentActiveMax=max!=null&&max.let{current->
                        queue?.retiredMax?.let{it.binding==current&&MaxBoostCompletionStore.retiredWitness(svc,current)==it}!=true
                    }
                    if(panel==null||!live()||LimitedVideoHold.active(svc,date)||differentActiveMax||daily.any{!it.terminal}||
                        LoginBonusStore.readForDisplay(svc,date)?.optString("state") in setOf("AD_OPENING","AD_PLAYING","AD_CLOSE_AVAILABLE"))return false
                    val all=ReliableLedger.challengesForDisplay(svc,date)
                    if((0 until all.length()).any{i->all.getJSONObject(i).let{it.optString("key")!=panel.key&&
                            queue?.retireUnchanged(it)!=true&&!NativeResumeEpisode.noInputInFlight(it,watchController)}})return false
                    val current=ChallengeStore.find(svc,date,panel.key)?:return false
                    val latest=lastMatchedAd(current)?:return false
                    if(!currentExact(current,latest))return false
                    if(!initial){
                        val proven=recoveryEdge?.let{TaskRecoveryJournal.physicalWatchFrontier(recoveryOwner,it,current,previous)}
                            ?:return false
                        if(priorWatchFrontier?.let{it!=proven}==true)return false
                        // Keep the immutable already-dispatched ordinal before the physical removal.
                        // Its no-repeat value must not expire if the later diagnostic linkage expires.
                        priorWatchFrontier=proven
                    }
                    return true
                }
                val sameQuiet=quietDigest?.takeIf{quietSdk==restartSdk&&
                    OpaqueRecoveryPolicy.freshStallReview(OpaqueRecoveryPolicy.STALL_QUIET_MS,quietAt,System.currentTimeMillis())}
                var ownRecovery:TaskRecoveryJournal.Ack?=null
                if(panel!=null&&StalledAdRestart.recoverOwnedChallengeWatch(svc,date,watchController,panel.key,a,watchOwner,restartSdk,
                        sameQuiet,::live,::stillUnknown,{mayRemoveScene(restartSdk)},{force->measureStallScene(restartSdk,force)},watchReserve,
                        recoveryTask){
                            ownRecovery=it
                            currentRecoveryIncident=it
                        }){
                    navigationEpoch++
                    // Prefer the exact original receipt. If ANA instead reopened straight onto its rightful list,
                    // carry only this same own physical recovery; never credit or replay the original viewing.
                    repeat(8){
                        if(!live())throw StalledAdRestartPolicy.OwnedWatchUnverified()
                        ui.refreshCache()
                        val first=matchedFrame(panel,::live)
                        if(first?.kind==NativeResumeEpisode.MatchedOutcome.OFFICIAL_ADVANCED){
                            delay(1500)
                            if(matchedFrame(panel,::live)!=first||!frameCurrent(first,::live)||!stillUnknown())
                                throw StalledAdRestartPolicy.OwnedWatchUnverified()
                            postRestartReceiptFence={frameCurrent(first,::live)}
                            postRestartReceiptBinding=::currentExact
                            port.receiptObserved(AdFrame(true,true,previous+1,true),previous)
                            Logger.i("CHBOOST","run=$runId same_watch_stall_relaunch_official_advance index="+a.optInt("index"))
                            if(!a.optBoolean("confirmed"))throw StalledAdRestartPolicy.OwnedWatchUnverified()
                            return true
                        }
                        val ingress=activeTravelIngress
                        val ack=ownRecovery
                        val exact=ack?.challenge
                        if(officialResumePrompt()!=null){
                            // Bind the old immutable physical input while its own fresh launcher ACK still lives.
                            // The native task can legitimately take much longer to reach verified MAX/list.
                            val original=if(ack!=null&&exact!=null&&exact.matches(row,a)&&TaskRecoveryJournal.hasLiveNormalReopen(svc,ack))
                                ReliableLedger.existingDayReviewRow(svc,date,exact.key)?.takeIf(exact::matchesTerminal)
                            else null
                            val physical=if(watchReserve==null&&ingress!=null&&ack!=null&&exact!=null&&exact.category in ingress&&original!=null)
                                ClosedForHandback(ack,original.toString()) else null
                            active=null;activeRow=null
                            val refreshedEngine=AutomationEngine(svc,Prefs.loadBlocking(svc))
                            resumeFromKnownError(date,row,a,refreshedEngine,priorWatchFrontier){
                                if(physical!=null)closedForHandback=physical
                            }
                        }
                        if(watchReserve==null&&ingress!=null&&ack!=null&&exact!=null&&exact.category in ingress&&
                            exact.matches(row,a)&&TaskRecoveryJournal.hasLiveNormalReopen(svc,ack)){
                            val original=ReliableLedger.existingDayReviewRow(svc,date,exact.key)
                            val snapshot=original?.takeIf(exact::matchesTerminal)?.toString()
                            if(snapshot!=null){
                                fun sameOwnedClose()=live()&&TaskRecoveryJournal.hasLiveNormalReopen(svc,ack)&&
                                    ReliableLedger.existingDayReviewRow(svc,date,exact.key)?.toString()==snapshot
                                val list=TaskRecoveryJournal.navigationOnlyReturn(svc,AutomationEngine(svc,Prefs.loadBlocking(svc)),ingress,
                                    expected=exact.category,onlyRecovery=true,callerRecovery=ack,live=::sameOwnedClose)
                                if(list!=null){
                                    closedForHandback=ClosedForHandback(ack,snapshot)
                                    throw CurrentOfficialResume.RoutedCurrentWork()
                                }
                            }
                        }
                        delay(600)
                    }
                }
            }
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:CurrentOfficialResume.RoutedCurrentWork){throw e}
        catch(e:Exception){StalledAdRestartPolicy.keepOwnedHold(ownedStall);throw e}
        finally{active=null;activeRow=null;closeDriver.releaseVisualCache()}
        // This verified watcher has sole recovery authority; a failed edge must never leak to outer/generic restart.
        StalledAdRestartPolicy.keepOwnedHold(ownedStall)
        // R5b review: no late-receipt, blank-Google, opaque or 再開する recovery for a reservation; UNKNOWN stays UNKNOWN.
        if(reserving||shared!=null||measuredQueue!=null||closeDriver.sharedEndCardOwnsWatch())return verified
        // A handed-back watch must not reinterpret an unknown original using the weaker ordinary legacy fallback.
        if(pendingAdapter!=null)return verified
        return verified || reconcilePangleLateAdvance(runId, date, row, a) || recoverBlankGoogle(runId,date,row,a) || recoverOpaque(runId, date, row, a)
    }

    /**
     * R5b review: right before a reservation tap, ANA is in front, the pass window is still open, and the key is read again;
     * returns that fresh, single control (the video reserve key, or the one Boost key), else null (nothing is tapped).
     */
    private suspend fun reserveFreshKey(runId:String,date:String,row:JSONObject,a:JSONObject,initial:Boolean,previous:Int,rewardBefore:Int?):AccessibilityNodeInfo? {
        fun reject(reason:String):AccessibilityNodeInfo? {
            Logger.i("RESERVEGUARD","run=$runId taskDate=$date stage="+(if(initial)"join" else "boost")+
                " ordinal=$previous outcome=not_dispatched reason=$reason")
            return null
        }
        if(!ReserveDay.reserving(date))return reject("not_reservation_day")
        // An ad (300 s observation cap) started now must have its receipt before 23:30, so no dialog outlives the pass.
        if(!ReserveDay.mayDispatch(TomorrowClock.nowMinute()))return reject("dispatch_window_closed")
        // R5b review 3: the same card, read again in the same ANA window: ANA's own ids first (dumpsys), then a fresh tree.
        val bound=a.optJSONObject("officialBinding")?:return reject("official_binding_missing")
        val official=ui.officialChallengeIdentity()?:return reject("official_identity_unreadable")
        if(official.missionId!=bound.optLong("missionId"))return reject("mission_mismatch")
        if(initial){if(official.participationId!=null)return reject("already_participating")}
        else if(official.participationId==null||official.participationId!=bound.optLong("participationId",-1L))return reject("participation_unverified")
        ui.refreshCache()
        if(ui.currentPackage()!=pkg||AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)||!ReserveDay.live(date))return reject("surface_or_date_changed")
        // R5b review 4: the id read above may have crossed 23:23.
        if(!ReserveDay.mayDispatch(TomorrowClock.nowMinute()))return reject("dispatch_window_closed_after_read")
        if(initial){
            val same=byId("text_name")?.let{ui.label(it)}==row.optString("title")&&
                ReserveDay.detailDate(byId("text_date")?.let{ui.label(it)},labels(),date)&&byId("text_attended")==null&&joinKeyMatches(date)
            if(!same)return reject("join_detail_unverified")
            return byId("button_join_boost")?.takeIf{it.isEnabled&&it.isClickable} ?: reject("join_key_unavailable")
        }
        val ls=labels()
        if(ChallengeSignals.nextBoost(ls)!=previous)return reject("boost_ordinal_changed")
        if(ChallengeSignals.offeredReward(ls)!=rewardBefore)return reject("boost_reward_changed")
        return nodes().filter{ui.label(it).contains("動画を見て報酬をブースト")}.singleOrNull()
            ?: reject("boost_key_not_unique")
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
        if(root.packageName?.toString()!=pkg||root.windowId!=windowId||AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))return null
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
        check(TaskRecoveryJournal.back(svc,ui,TaskRecoveryJournal.Reason.ERROR_BACK,
            TaskRecoveryJournal.challengeTask(row,ad,currentTaskOpen),::safe)){"blank_google_recovery_snapshot_or_back_not_verified"}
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
            if(officialResumePrompt()!=null)resumeFromKnownError(date,row,ad,AutomationEngine(svc,Prefs.loadBlocking(svc)))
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
        val originalWindow=ui.root()?.windowId?:return false
        fun exactOriginal()=safe()&&GridOriginalFront.clear(svc,originalWindow)&&ui.currentPackage()==pkg&&
            (if(loadFailure)AdSignals.loadFailure(labels()) else AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))
        if(!exactOriginal())return false
        var stillRemoved:(()->Boolean)?=null
        var incident:TaskRecoveryJournal.Ack?=null
        val cleanup=ManagedAppCleanup.run(svc,pkg,::safe,{block->
            safe()&&owner!=null&&CheckinRuntime.ownership.action(owner,android.os.SystemClock.elapsedRealtime(),false){
                if(safe())block()
            }
        },foregroundOnly=true,originalBeforeRecents=::exactOriginal,strictAdRecovery=true,
            rememberRemoval={stillRemoved=it},recoveryReason=TaskRecoveryJournal.Reason.OPAQUE_REOPEN,
            recoveryTask=TaskRecoveryJournal.challengeTask(row,ad,currentTaskOpen),rememberIncident={incident=it})
        if(!cleanup.optBoolean("recentTaskRemoved")||stillRemoved?.invoke()!=true||incident==null)return false
        currentRecoveryIncident=incident
        evidence(runId,"opaque_recovery_ana_task_removed")
        // Only positive removal can witness the later genuine official prompt; an old unknown viewing remains unknown.
        ad.put("nativeRecoveryRemovedAt", System.currentTimeMillis()); ChallengeStore.save(svc, date, row)
        navigationEpoch++
        if(!TaskRecoveryJournal.launchAfterVerifiedRemoval(svc,ui,incident,stillRemoved,::safe))return false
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
        resumeFromKnownError(date,row,ad,AutomationEngine(svc,Prefs.loadBlocking(svc)))
    }

    private suspend fun resumeFromKnownError(date:String,old:JSONObject,ad:JSONObject,engine:AutomationEngine,
        frontier:CurrentOfficialResume.OwnedWatchFrontier?=null,onRouted:()->Unit={}):Nothing{
        val pass=ReserveDay.active?.takeIf{it.target==date}
        val oldId=OfficialChallengeBinding.participation(old,ad)
        val audit=CurrentOfficialResume.Audit(date,old.optString("title"),old.optInt("meters").takeIf{it>0},
            oldId?.missionId,oldId?.participationId,ResumeQuota.attemptOf(ad),ad.optString("reason"))
        val current=resumeCurrentOfficial(pass?.runDay?:date,engine,NativeResumeHandler.Entry.KNOWN_CHALLENGE,
            pass,listOf(audit),ingressCaps=if(pass==null)activeTravelIngress else null,frontier=frontier)
        if(current==CurrentOfficialResume.Outcome.ROUTED){
            onRouted()
            throw CurrentOfficialResume.RoutedCurrentWork()
        }
        throw NativeResumeEpisode.PendingOutcome()
    }

    /**
     * 12/06 02:30 user rule (replaces the anonymous-prompt identity gates): when ANA asks
     * 「ブーストが中断されているチャレンジが存在します。ブーストを再開しますか？」, tap 「再開する」 for the interrupted attempt.
     * Up to [ChallengeRecoveryPolicy.RESUME_TAP_LIMIT] taps per attempt, ANA removed from Recents and reopened between taps.
     * After that ANA is reopened once more and the prompt closed, or left alone if no close shows; the card is set aside.
     * Every tap is counted on the latest ledger row before it is sent; outcomes come only from ANA's own panel.
     */
    /**
     * Codex B18j round 2 (1): today's (JST) ledger may own ANA's anonymous resume prompt: the same ownership rule today's
     * own recovery uses ([ChallengeRecoveryPolicy.openInterruption] with today's max journal phases: counted taps, a possibly
     * dispatched attempt, a handed-over reservation, a 5/5 not ROUTED), or today's unproven limited video join.
     * Reads the hold from preferences and the challenge and MAX state through ReliableLedger.
     */
    private fun todayMayOwnResumePrompt():Boolean {
        val today=TokyoDate.of()
        return LimitedVideoHold.active(svc,today)||openResumeRows(today).isNotEmpty()
    }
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
        diagnostic: ResumeGuardEvidence.Route? = null,
        alreadySent: Boolean = false,
        observeEpisode: (suspend () -> Unit)? = null,
        onEpisodeMatched: (suspend (JSONObject,OfficialChallengeIdentity) -> Unit)? = null,
        settleExactUnapplied: (suspend (JSONObject,JSONObject)->Boolean)? = null,
        possibleOwners: () -> List<JSONObject>
    ): JSONObject? {
        fun report(e:ResumeGuardEvidence) {
            if(diagnostic!=null)Logger.i("CHBOOST","run=$runId "+e.log(diagnostic))
        }
        fun stopped(reason:ResumeGuardEvidence.Reason):JSONObject? {
            report(ResumeGuardEvidence(reason))
            if(!alreadySent&&pendingAdapter!=null)throw NativeResumeEpisode.PendingOutcome()
            return null
        }
        val day = TokyoDate.of()
        val owner = CheckinRuntime.ownership.owner() ?: return stopped(ResumeGuardEvidence.Reason.NO_LEASE)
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
        if(candidates.isEmpty()&&!alreadySent)return stopped(ResumeGuardEvidence.Reason.NO_ELIGIBLE_CANDIDATE)
        if(!safe())return stopped(ResumeGuardEvidence.Reason.SAFETY_OR_SCOPE)
        if(!AccountSafety.authorize(svc, "official_boost_resume"))return stopped(ResumeGuardEvidence.Reason.ACCOUNT_SAFETY)
        if(!alreadySent){
        if(NativeResumeEpisode.hasPending(svc))throw NativeResumeEpisode.PendingOutcome()
        val before = possibleOwners()
        if (!restartedAfterAd && before.any { ResumeQuota.counted(it) > 0 || UnassignedResumeBudget.used(svc, day, it) > 0 }) {
            // Do not restart for an already-ineligible owner. Final atomic charge still rechecks all owners.
            val refused=ResumeGuardEvidence.beforeExistingRestart(diagnostic,
                {UnassignedResumeBudget.existingOwnerRefusal(svc,day,before)},
                {restartAnaForResume(runId,date,diagnostic,before.singleOrNull()?.let{own->
                    last(own)?.let{TaskRecoveryJournal.challengeTask(own,it)}
                })})
            if(refused!=null){
                if(refused.reason!=ResumeGuardEvidence.Reason.EXISTING_RESTART_UNVERIFIED)report(refused.copy(beforeRestart=true))
                return null
            }
        }
        // An ANA window appears before its server-backed resume question, including after a verified Recents restart.
        val button = awaitResumePrompt(15) ?: run {
            Logger.i("CHBOOST", "run=$runId unassigned_resume_prompt_wait_expired")
            return stopped(ResumeGuardEvidence.Reason.NATIVE_BUTTON_UNVERIFIED)
        }
        var refused=ResumeGuardEvidence(ResumeGuardEvidence.Reason.DISPATCH_GATE_NOT_REACHED)
        val observeCharge:((ResumeGuardEvidence)->Unit)?=if(diagnostic==null)null else { e->refused=e }
        val entry=if(ReserveDay.reserving(date))NativeResumeHandler.Entry.TOMORROW else NativeResumeHandler.Entry.UNASSIGNED_CHALLENGE
        val scope=NativeResumeHandler.Scope(entry){safe()&&NativeDailyLaunchRecovery.awakeUnlocked(svc)}
        val scene=NativeResumeHandler.prepare(svc,ui,scope,button.windowId)
            ?:return stopped(ResumeGuardEvidence.Reason.NATIVE_BUTTON_CHANGED)
        val started=NativeResumeHandler.startAdapter(svc,ui,scope,scene,date) {
            when {
                !safe()->{refused=ResumeGuardEvidence(ResumeGuardEvidence.Reason.SAFETY_OR_SCOPE);false}
                !UnassignedResumeBudget.charge(svc,day,possibleOwners(),observeCharge){safe()}->false
                !safe()->{refused=ResumeGuardEvidence(ResumeGuardEvidence.Reason.SAFETY_OR_SCOPE);false}
                else->{refused=ResumeGuardEvidence(ResumeGuardEvidence.Reason.DISPATCH_NOT_CONFIRMED);true}
            }
        }
        if(trackAdapter(started)!=NativeResumeHandler.Dispatch.SENT){report(refused);return null}
        Logger.i("CHBOOST", "run=$runId relaxed_resume_tap unassigned=true")
        }
        val observeUntil=android.os.SystemClock.elapsedRealtime()+55_000L
        repeat(if(alreadySent) 90 else 12) {
            delay(600)
            if (!safe()) return stopped(ResumeGuardEvidence.Reason.SAFETY_OR_SCOPE)
            if(alreadySent&&android.os.SystemClock.elapsedRealtime()>=observeUntil)return null
            observeEpisode?.invoke()
            if(alreadySent&&ui.currentPackage()!=pkg)return stopped(ResumeGuardEvidence.Reason.SAFETY_OR_SCOPE)
            val shown = ui.officialChallengeIdentity() ?: return@repeat
            val row = readRow(shown) ?: return@repeat
            onEpisodeMatched?.invoke(row,shown)
            val ad = last(row) ?: return stopped(ResumeGuardEvidence.Reason.BINDING_MISSING)
            if(!alreadySent)bindAdapter(row,ad,shown)
            if (ResumeQuota.attempt(row) != ResumeQuota.attemptOf(ad)) return stopped(ResumeGuardEvidence.Reason.IDENTITY_OR_PROGRESS_MISMATCH)
            val ads = row.getJSONArray("ads")
            val confirmed = JoinedChallengeResumePolicy.confirmedOffer(row, ad)
            val table = ad.optJSONArray("boostSteps") ?: confirmed?.let { ads.optJSONObject(0)?.optJSONArray("initialBoostSteps") }
            if (table == null || table.length() != 5) return stopped(ResumeGuardEvidence.Reason.BINDING_MISSING)
            val steps = (0 until table.length()).map { table.getInt(it) }
            if (confirmed == null) {
                if (ad.optBoolean("confirmed") || ad.optBoolean("initialJoin") || ad.optBoolean("officialNoGain"))
                    return stopped(ResumeGuardEvidence.Reason.IDENTITY_OR_PROGRESS_MISMATCH)
                return row.takeIf { awaitResumedBoost(runId, date, row, ad, steps, readOnly=true,positiveOnly=alreadySent||pendingAdapter!=null,
                    settleExactUnapplied=if(alreadySent)settleExactUnapplied else ::settleAdapterUnapplied) }
                    ?: stopped(ResumeGuardEvidence.Reason.OFFICIAL_PANEL_UNPROVEN)
            }
            fun stableOffer() = JoinedChallengeResumePolicy.matches(true, ad.getInt("index"), ads.length(),
                row.getInt("boost"), row.getInt("offeredReward"), steps, labels())
            if (shown.boostCount != row.optInt("boost") || !stableOffer()) return@repeat
            delay(1000)
            if (safe() && ui.officialChallengeIdentity() == shown && stableOffer()) return row
        }
        Logger.i("CHBOOST", "run=$runId unassigned_resume_panel_not_proven")
        if(!alreadySent&&pendingAdapter!=null)throw NativeResumeEpisode.PendingOutcome()
        return stopped(ResumeGuardEvidence.Reason.OFFICIAL_PANEL_UNPROVEN)
    }
    /** Codex B18j round 2 (1)+(2): a reservation's tap is refused when today may own the prompt or the 23:23 cutoff passed. */
    // Codex B18k (P1-1): ownership first, the clock last, right before the count / the gesture.
    private fun reserveTapRefused(date:String)=ReserveDay.reserving(date)&&(todayMayOwnResumePrompt()||reserveResumeClosed(date))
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
            override fun otherOpen()=resumeOthersOpen(date,row.getString("key"))||ResumeQuota.ownershipUnclear(ledgerRow())||
                (ReserveDay.reserving(date)&&todayMayOwnResumePrompt())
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
                        resumeOthersOpen(date,row.getString("key"))||UnassignedResumeBudget.used(svc,TokyoDate.of(),cur)>0||
                        reserveTapRefused(date))return@markJoinedResume false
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
                var todayMayOwn=false
                val kind=if(ReserveDay.reserving(date))NativeResumeHandler.Entry.TOMORROW else NativeResumeHandler.Entry.KNOWN_CHALLENGE
                val scope=NativeResumeHandler.Scope(kind){safe()&&NativeDailyLaunchRecovery.awakeUnlocked(svc)}
                val scene=NativeResumeHandler.prepare(svc,ui,scope,button.windowId)?:return ResumeTapResult.NOT_SENT
                val started=NativeResumeHandler.startAdapter(svc,ui,scope,scene,date){
                    todayMayOwn=ReserveDay.reserving(date)&&todayMayOwnResumePrompt()
                    !todayMayOwn&&!reserveResumeClosed(date)
                }
                if(trackAdapter(started)!=NativeResumeHandler.Dispatch.SENT){
                    check(!AutoAccessibilityService.stopRequested&&!reserveResumeClosed(date)){"official_resume_stopped"}
                    return if(todayMayOwn)ResumeTapResult.REFUSED_FOR_TODAY else ResumeTapResult.NOT_SENT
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
                                bindAdapter(row,ad,official)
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
                if(awaitResumedBoost(runId,date,row,ad,steps,readOnly=pendingAdapter!=null,
                    positiveOnly=pendingAdapter!=null,settleExactUnapplied=::settleAdapterUnapplied)){
                    if(ad.optString("recoveryTrigger")=="official_ad_display_failed_restart_requested")loadFailureCooldown(runId)
                    val official=ui.officialChallengeIdentity()?:throw NativeResumeEpisode.PendingOutcome()
                    bindAdapter(row,ad,official)
                    settleResumeQuota(date,row,ad);resolved=true;return true
                }
                // The attempt moved on by itself (a new ad, a receipt or ANA's no-gain): nothing more to tap here.
                return row.getJSONArray("ads").length()!=ad.getInt("index")||ad.optBoolean("confirmed")||ad.optBoolean("officialNoGain")
            }
            override suspend fun restart():Boolean{check(safe()){"official_resume_stopped"}
                val covers=ResumeQuota.counted(ledgerRow())
                return restartAnaForResume(runId,date,task=TaskRecoveryJournal.challengeTask(row,ad,currentTaskOpen))&&
                    markResumeRestarted(date,row,covers)}
            // Codex B18j round 2 (2): a reservation at its limit is only set aside; ANA's prompt stays, nothing is closed.
            override suspend fun setAside(restart:Boolean,why:String):Boolean {
                if(confirmedOffer==null)return abandonResume(runId,date,row,ad,restart&&!ReserveDay.reserving(date)&&!ReserveDay.handedOver(row,date),why)
                holdAside(date,row)
                evidence(runId,"joined_offer_set_aside",why)
                return true
            }
            override fun note(tag:String,detail:String){Logger.i("CHBOOST","run=$runId relaxed_resume_$tag $detail")}
        }
        if(NativeResumeEpisode.hasPending(svc))throw NativeResumeEpisode.PendingOutcome()
        return when(ResumeTapLoop.run(port,oneVerifiedEpisode=true)){
            ResumeEnd.RESOLVED->if(resolved)true else throw NativeResumeEpisode.PendingOutcome()
            ResumeEnd.SENT_UNVERIFIED->throw NativeResumeEpisode.PendingOutcome()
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
    private fun tapSent(n:AccessibilityNodeInfo,extra:()->Boolean={true}):Boolean {
        if(!n.refresh()||!n.isVisibleToUser||!n.isEnabled)return false
        val r=Rect();n.getBoundsInScreen(r)
        return r.width()>0&&r.height()>0&&ui.tapSent(r.centerX(),r.centerY()){!AutoAccessibilityService.stopRequested&&extra()}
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

    private fun eligibleForSharedResume(row:JSONObject) =
        !heldAside(row) || ChallengeRecoveryPolicy.setAsideForSharedPrompt(row)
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
    private suspend fun restartAnaForResume(runId:String,date:String,diagnostic:ResumeGuardEvidence.Route?=null,
        task:TaskRecoveryJournal.ClosingTask?=null):Boolean {
        fun fail(reason:ResumeGuardEvidence.Reason):Boolean {
            if(diagnostic!=null)Logger.i("CHBOOST","run=$runId "+ResumeGuardEvidence(reason).log(diagnostic))
            return false
        }
        val owner=CheckinRuntime.ownership.owner()
        fun live()=!AutoAccessibilityService.stopRequested&&!blocked()&&ReserveDay.live(date)&&owner!=null&&owner.app=="ANA"&&
            owner.run==AutoAccessibilityService.currentRunId&&CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())&&
            AccountSafety.authorize(svc,"relaxed_resume_restart")
        if(!live())return fail(ResumeGuardEvidence.Reason.RESTART_NOT_LIVE_BEFORE_CLEANUP)
        evidence(runId,"relaxed_resume_restart_before")
        var stillRemoved:(()->Boolean)?=null
        var saved:TaskRecoveryJournal.Ack?=null
        val cleanup=ManagedAppCleanup.run(svc,pkg,{live()},{block->live()&&owner!=null&&
            CheckinRuntime.ownership.action(owner,android.os.SystemClock.elapsedRealtime(),false){if(live())block()}},
            foregroundOnly=true,rememberRemoval={stillRemoved=it},rememberIncident={saved=it},
            recoveryReason=TaskRecoveryJournal.Reason.OPAQUE_REOPEN,recoveryTask=task)
        if(!cleanup.optBoolean("recentTaskRemoved")){
            evidence(runId,"relaxed_resume_restart_removal_not_confirmed")
            return fail(ResumeGuardEvidence.Reason.RESTART_REMOVAL_UNPROVEN)
        }
        navigationEpoch++
        delay(1500)
        if(!live())return fail(ResumeGuardEvidence.Reason.RESTART_NOT_LIVE_AFTER_REMOVAL)
        val ack=saved
        if(ack==null||stillRemoved?.invoke()!=true)return fail(ResumeGuardEvidence.Reason.RESTART_RELAUNCH_REFUSED_AFTER_REMOVAL)
        if(TaskRecoveryJournal.launchAfterVerifiedRemoval(svc,ui,ack,stillRemoved,::live)){
            currentRecoveryIncident=ack
            return true
        }
        evidence(runId,"relaxed_resume_relaunch_not_observed")
        return fail(ResumeGuardEvidence.Reason.RESTART_RELAUNCH_UNPROVEN_AFTER_REMOVAL)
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
        val closed=mayClose&&restartAnaForResume(runId,date,task=TaskRecoveryJournal.challengeTask(row,ad,currentTaskOpen))&&closeResumePrompt(runId,date){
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

    private suspend fun boost(runId: String, date: String, row: JSONObject, adBudget: Int, engine:AutomationEngine,
        startupHandover:Boolean=false,manualPass:ReserveDay.Pass?=null,
        shared:SharedChallengeContinuation.Original?=null,sharedLive:(()->Boolean)?=null) {
        val selectedCat=Cat.ofName(row.optString("cat"))?:error("category_missing")
        val adapter=pendingAdapter
        val reserve=ReserveDay.active?.takeIf{it.target==date}
        val adapterOriginal=if(adapter==null)null else {
            val bound=pendingAdapterOwner?.takeIf{it.keepsOriginal(row)}?:throw NativeResumeEpisode.PendingOutcome()
            val originalAd=row.optJSONArray("ads")?.optJSONObject(bound.index-1)?:throw NativeResumeEpisode.PendingOutcome()
            val noGain=adapter.ticket?.token?.takeIf{originalAd.optString("nativeResumeNoGainEpisode")==it}
            bound.scoped(reserve,noGain).takeIf{it.canStart(row)}?:throw NativeResumeEpisode.PendingOutcome()
        }
        val original=shared?:adapterOriginal
        val adapterLive:()->Boolean={adapter?.live?.invoke()==true&&sharedLive?.invoke()!=false&&
            (if(reserve==null)ReserveDay.active==null else ReserveDay.active===reserve&&ReserveDay.live(date))}
        val originalLive=if(shared!=null)sharedLive else adapterLive.takeIf{adapter!=null}
        while (row.getInt("boost") < 5 && row.getJSONArray("ads").length() < minOf(adBudget + (startLimit(row)-6).coerceAtLeast(0), startLimit(row))) {
            check(!AutoAccessibilityService.stopRequested && !blocked() && ReserveDay.live(date)) { "stopped_or_date_changed" }
            if(!TravelSelection.enabled(svc,selectedCat)){TravelSelection.audit(svc,date,runId,selectedCat);return}
            // R5b review 3: from 23:23 a reservation starts no Boost; nothing is recorded, and ANA's prompt is left below.
            if(ReserveDay.reserving(date)&&!ReserveDay.mayDispatch(TomorrowClock.nowMinute())){Logger.i("CHBOOST","run=$runId reserve_boost_window_closed boost="+row.getInt("boost"));break}
            val next = ChallengeSignals.nextBoost(labels())
            check(next == row.getInt("boost") + 1) { "boost_baseline_ordinal_mismatch" }
            val button = nodes().singleOrNull { ui.label(it).contains("動画を見て報酬をブースト") }
                ?: error("observed_boost_button_missing")
            delay(2500) // Let the SDK replenish after the previous verified receipt, without refreshing the page.
            if(ReserveDay.reserving(date)&&!ReserveDay.mayDispatch(TomorrowClock.nowMinute())){Logger.i("CHBOOST","run=$runId reserve_boost_window_closed_after_wait boost="+row.getInt("boost"));break}
            val adsBefore=row.getJSONArray("ads").length()
            val before=row.getInt("boost")
            if(pendingAdapter?.live?.invoke()==false)throw NativeResumeEpisode.PendingOutcome()
            val watched=watch(runId,date,row,button,false,shared=original,sharedLive=originalLive)
            if(pendingAdapter!=null&&(!watched||pendingAdapterOwner?.acceptsAdvance(row,before+1)!=true))throw NativeResumeEpisode.PendingOutcome()
            if(original!=null&&(!watched||!original.madeProgress(before,row)))return
            // R5b review 4: watch wrote nothing because 23:23 passed during its id read: same exit as the check above.
            if(!watched&&ReserveDay.reserving(date)&&row.getJSONArray("ads").length()==adsBefore&&!ReserveDay.mayDispatch(TomorrowClock.nowMinute()))break
            if(!watched&&!TravelSelection.enabled(svc,selectedCat)){TravelSelection.audit(svc,date,runId,selectedCat);return}
            // 12/06 user rule: after the resume tap limit the card is set aside and the next task continues.
            if(!watched&&heldAside(row)){Logger.w("CHBOOST","run=$runId resume_abandoned_card_set_aside key="+row.getString("key"));break}
            check(watched) { "boost_not_confirmed_${row.getString("cat")}_$next" }
        }
        // Neither a journaled native continuation nor the protected ordinary path may move away on a partial offer.
        if(pendingAdapter!=null&&row.getInt("boost")!=5)throw NativeResumeEpisode.PendingOutcome()
        if(original!=null&&(originalLive?.invoke()!=true||row.getInt("boost")!=5||!original.canStart(row))){
            if(pendingAdapter!=null)throw NativeResumeEpisode.PendingOutcome()
            return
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
            }else MaxBoostCoordinator.finish(svc,engine,runId,row,manualPass,original,originalLive,currentTravelQueue)
            finishAdapter(date)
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

    private fun commitReviewedBoost(date:String,row:JSONObject,ad:JSONObject,observationGuard:()->Boolean={true},
        change:(JSONObject,JSONObject)->Unit):Boolean {
        val expected=PendingInitialJoinStore.binding(row)?:return false
        if(expected.runId!=ad.optString("runId")||expected.index!=ad.optInt("index")||expected.startedAt!=ad.optLong("startedAt"))return false
        val saved=ReliableLedger.updateChallenge(svc,date,row.getString("key")){current->
            if(!ReserveDay.live(date)||!observationGuard()||!NativeChallengeReceiptPolicy.samePendingBoost(expected,PendingInitialJoinStore.binding(current),date))return@updateChallenge null
            val latest=current.getJSONArray("ads").getJSONObject(expected.index-1)
            if(current.optInt("offeredReward")!=row.optInt("offeredReward")||latest.optInt("offeredBefore")!=ad.optInt("offeredBefore")||
                latest.optInt("expectedOfferedAfter")!=ad.optInt("expectedOfferedAfter")||latest.optJSONArray("boostSteps")?.toString()!=ad.optJSONArray("boostSteps")?.toString())return@updateChallenge null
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
    private fun recordedOfficialRestart(row:JSONObject,ad:JSONObject,pending:Int):Boolean {
        val owner=CheckinRuntime.ownership.owner()?:return false
        if(owner.app!="ANA"||owner.run!=AutoAccessibilityService.currentRunId||
            !CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime()))return false
        val version=ad.optJSONObject("officialBinding")?.optLong("anaVersionCode")?:return false
        if(version<=0||version!=svc.packageManager.getPackageInfo(pkg,0).longVersionCode)return false
        return ChallengeRecoveryPolicy.recordedRestartNavigation(OfficialChallengeBinding.valid(row,ad),row.optString("date")==TokyoDate.of(),
            pending,ad.optString("nativeRecoveryStage"),ad.optString("nativeRecoveryRunId")==ad.optString("runId"),
            ad.optInt("officialPromptResumeRequests"),ad.optString("dispatchPhase")=="DISPATCHED"&&
                (ad.optBoolean("adDepartureObserved")||loadFailed(ad)&&removalProved(ad)))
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
            if(resumeOthersOpen(date,row.getString("key"))||UnassignedResumeBudget.used(svc,TokyoDate.of(),current)>0)return@updateChallenge null
            // Codex B18j round 2 (1)(2): a reservation's count also checks today's ownership and the 23:23 cutoff in here.
            if(reserveTapRefused(date))return@updateChallenge null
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

    private data class MatchedNativeFrame(val window:Int,val generation:Long,val activity:String,val safety:Long,
        val kind:NativeResumeEpisode.MatchedOutcome)

    private fun officialLoading(visible:List<AccessibilityNodeInfo>)=visible.any{n->
        val b=Rect();n.getBoundsInScreen(b)
        ChallengeRecoveryPolicy.blockingOfficialLoading(n.viewIdResourceName,n.className.toString(),
            b.contains(svc.resources.displayMetrics.widthPixels/2,svc.resources.displayMetrics.heightPixels/2))
    }
    private data class NativeOfferTerms(val ordinal:Int,val offered:Int,val steps:List<Int>)
    private fun exactNativeOffer(ad:JSONObject,ordinal:Int,before:Int?,steps:List<Int>):NativeOfferTerms? {
        val value=before?:return null
        val capture=ad.optJSONArray("boostSteps")?:return null
        return if(ordinal in 1..5&&steps.size==5&&ad.optInt("offeredBefore",-1)==value&&
            (0 until capture.length()).map{capture.optInt(it)}==steps)
            NativeOfferTerms(ordinal,value,steps) else null
    }
    private fun availableNativeBoost(window:Int,expected:NativeOfferTerms?=null):AccessibilityNodeInfo? {
        if(!GridOriginalFront.clear(svc,window)||closeDriver.isRecoverableSurface()||
            !MaxBoostDialogPolicy.nativeHost(AutoAccessibilityService.foregroundActivity))return null
        val visible=nodes().filter{it.windowId==window&&it.packageName?.toString()==pkg}
        val labels=visible.map{ui.label(it)}
        if(AdSignals.error(labels)||AdSignals.limit(labels)||officialLoading(visible)||officialResumePrompt()!=null)return null
        if(expected!=null) {
            fun read(id:String)=visible.singleOrNull{it.viewIdResourceName=="$pkg:id/$id"}?.let{ui.label(it)}
            val points=visible.filter{it.viewIdResourceName=="$pkg:id/point"}.map{ui.label(it)}
            if(read("title_count")?.let{ChallengeSignals.nextBoost(listOf(it))}!=expected.ordinal||
                read("current_point")?.trim()?.replace(",","")?.removeSuffix("pt")?.toIntOrNull()!=expected.offered||
                ChallengeSignals.increments(points)!=expected.steps)return null
        }
        return LiveCurrentBoostOffer.nativeControl(visible,ui)
    }

    /** Only the active native Boost surface. No launch, Close, Back, or separate ad request. */
    private suspend fun matchedFrame(m:NativeResumeEpisode.Match,live:()->Boolean):MatchedNativeFrame? {
        if(!live())return null
        val window=ui.root()?.windowId?:return null
        val generation=DetailEvents.generation()
        val activity=AutoAccessibilityService.foregroundActivity
        val safety=AccountSafetyStore.changeSerial
        fun current()=live()&&generation==DetailEvents.generation()&&safety==AccountSafetyStore.changeSerial&&
            activity==AutoAccessibilityService.foregroundActivity&&GridOriginalFront.clear(svc,window)
        if(!current()||!MaxBoostDialogPolicy.nativeHost(activity)||closeDriver.isRecoverableSurface()||officialResumePrompt()!=null)return null
        val shown=ui.officialChallengeIdentity()?:return null
        if(!current())return null
        val visible=nodes().filter{it.windowId==window&&it.isVisibleToUser&&it.packageName?.toString()==pkg}
        val labels=visible.map{ui.label(it)}.filter{it.isNotBlank()}
        val loading=officialLoading(visible)
        val kind=m.classify(shown,labels)?:return null
        fun field(id:String)=visible.singleOrNull{it.viewIdResourceName=="$pkg:id/$id"}
        val ids=visible.mapNotNull{it.viewIdResourceName}.toSet()
        val max=kind==NativeResumeEpisode.MatchedOutcome.OFFICIAL_ADVANCED&&m.beforeBoost==4
        if(loading||AdSignals.error(labels)||AdSignals.limit(labels)||
            (if(max) !MaxBoostCoordinator.visible(svc)||!MaxBoostDialogPolicy.hasCopy(labels)
             else !NativeChallengeReceiptPolicy.panel(pkg,ids,labels)||field("boost_list")==null||
                 field("current_bonus_label")?.let{ui.label(it).trim()} !in setOf("現在のチャレンジ達成後の報酬：","現在のチャレンジ達成後の報酬:")||
                 field("title_count")?.let{ChallengeSignals.nextBoost(listOf(ui.label(it)))}!=shown.boostCount?.plus(1)||
                 field("current_point")?.let{ui.label(it).trim().replace(",","").removeSuffix("pt").toIntOrNull()}!=
                    (if(kind==NativeResumeEpisode.MatchedOutcome.STABLE_OFFER_NO_GAIN)m.before else m.expected)||
                 ChallengeSignals.increments(visible.filter{it.viewIdResourceName=="$pkg:id/point"}.map{ui.label(it)})!=m.steps)||
            (kind==NativeResumeEpisode.MatchedOutcome.STABLE_OFFER_NO_GAIN&&availableNativeBoost(window)==null)||
            !current()||closeDriver.isRecoverableSurface())return null
        return MatchedNativeFrame(window,generation,activity,safety,kind)
    }

    private fun lastMatchedAd(row:JSONObject)=row.optJSONArray("ads")?.let{it.optJSONObject(it.length()-1)}

    private fun matchedCurrent(row:JSONObject,m:NativeResumeEpisode.Match,date:String):JSONObject? {
        val reserve=ReserveDay.active?.takeIf{it.target==date&&ReserveDay.live(date)}
        if(row.optString("date")!=date||row.optString("key")!=m.key||!row.optBoolean("joined")||
            ReserveDay.handedOver(row,date)&&(reserve==null||row.optString("reserveRunDay")!=reserve.runDay)||
            row.optInt("boost",-1)!=m.beforeBoost||
            row.optInt("offeredReward",-1)!=m.before||row.optJSONArray("ads")?.length()!=m.index)return null
        val ad=lastMatchedAd(row)?:return null
        val steps=ad.optJSONArray("boostSteps")?:return null
        return ad.takeIf{ad.optString("runId")==m.run&&ad.optInt("index")==m.index&&ad.optLong("startedAt")==m.started&&
            ad.optString("dispatchPhase")=="DISPATCHED"&&!ad.optBoolean("initialJoin")&&!ad.optBoolean("confirmed")&&
            !ad.optBoolean("officialNoGain")&&ad.optInt("offeredBefore",-1)==m.before&&ad.optInt("expectedOfferedAfter",-1)==m.expected&&
            (0 until steps.length()).map{steps.optInt(it)}==m.steps&&OfficialChallengeBinding.matches(row,ad,m.identity)}
    }

    private fun originalCandidate(t:NativeResumeEpisode.Ticket,row:JSONObject,shown:OfficialChallengeIdentity):NativeResumeEpisode.Match? {
        val ad=lastMatchedAd(row)?:return null
        val n=NativeResumeEpisode.Match(row.optString("key"),ad.optString("runId"),ad.optInt("index"),ad.optLong("startedAt"),
            shown.missionId,shown.participationId?:return null,row.optInt("boost",-1),ad.optInt("offeredBefore",-1),
            ad.optInt("expectedOfferedAfter",-1),ad.optJSONArray("boostSteps")?.let{a->(0 until a.length()).map{a.optInt(it)}}?:return null)
        return n.takeIf{it.valid(t)&&matchedCurrent(row,it,t.day)!=null}
    }

    private suspend fun rememberMatchedOffer(t:NativeResumeEpisode.Ticket,n:NativeResumeEpisode.Match,
        promptWindow:Int,promptGeneration:Long,live:()->Boolean):NativeResumeEpisode.Match? {
        val measured=matchedFrame(n,live)?:return null
        if(measured.window==promptWindow||measured.generation<=promptGeneration)return null
        return n.takeIf{NativeResumeEpisode.rememberMatch(svc,t,n){
            live()&&measured.generation==DetailEvents.generation()&&measured.activity==AutoAccessibilityService.foregroundActivity&&
                measured.safety==AccountSafetyStore.changeSerial&&GridOriginalFront.clear(svc,measured.window)
        }}
    }

    /** A delayed positive may be credited to the saved original only; unchanged is an observation, not action authority. */
    internal suspend fun observeMatchedEpisode(runId:String,t:NativeResumeEpisode.Ticket,m:NativeResumeEpisode.Match,live:()->Boolean){
        fun current()=live()&&ReserveDay.live(t.day)
        if(!current())return
        val row=ChallengeStore.find(svc,t.day,m.key)?:return
        val ad=matchedCurrent(row,m,t.day)?:return
        val first=matchedFrame(m,::current)?:return
        if(first.kind==NativeResumeEpisode.MatchedOutcome.STABLE_OFFER_NO_GAIN&&System.currentTimeMillis()-t.started<15_000)return
        delay(1500)
        if(matchedFrame(m,::current)!=first)return
        fun still()=current()&&first.generation==DetailEvents.generation()&&first.activity==AutoAccessibilityService.foregroundActivity&&
            first.safety==AccountSafetyStore.changeSerial&&GridOriginalFront.clear(svc,first.window)
        if(!still())return
        if(first.kind==NativeResumeEpisode.MatchedOutcome.OFFICIAL_ADVANCED){
            if(!commitOfficialBoostOutcome(t.day,row,ad,"ADVANCED",m.expected,::still))return
        }
        if(NativeResumeEpisode.rememberOutcome(svc,t,m,first.kind,::still))
            Logger.i("CHBOOST","run=$runId native_resume_matched_outcome "+first.kind.name)
    }

    private data class ObservedLateProtectedTail(val tail:NativeResumeEpisode.ProtectedLateTail,
        val frame:MatchedNativeFrame,val row:JSONObject)
    /** Read the one already-sent attempt. This observer never moves the scene or starts viewing. */
    private suspend fun observeLateProtectedTail(run:String,t:NativeResumeEpisode.Ticket,m:NativeResumeEpisode.Match,
        live:()->Boolean):ObservedLateProtectedTail? {
        fun current()=live()&&ReserveDay.active==null&&TokyoDate.of()==t.day&&!blocked()
        if(!current()||!NativeResumeEpisode.canReconcileProtectedTail(svc,t,m))return null
        val row=ChallengeStore.find(svc,t.day,m.key)?:return null
        val tail=NativeResumeEpisode.protectedLateTail(t,m,row)?:return null
        if(svc.packageManager.getPackageInfo(pkg,0).longVersionCode!=tail.version||
            !NativeResumeEpisode.protectedTailControllerFinished(RoutineStore.history(svc),t,tail))return null
        val first=matchedFrame(tail.panel,::current)?:return null
        if(first.kind!=NativeResumeEpisode.MatchedOutcome.OFFICIAL_ADVANCED)return null
        delay(1500)
        if(matchedFrame(tail.panel,::current)!=first)return null
        fun stable()=frameCurrent(first,::current)
        if(!stable())return null
        val settled=if(tail.proved)row else synchronized(ReliableLedger){
            // Read the sent episode before updateChallenge's writer, never from inside a separate writer transaction.
            if(!stable()||!NativeResumeEpisode.canReconcileProtectedTail(svc,t,m))null
            else ReliableLedger.updateChallenge(svc,t.day,m.key){latest->
                if(!stable())null else NativeResumeEpisode.lateReceiptState(t,m,tail,latest,first.kind,System.currentTimeMillis())
            }
        }?:return null
        if(!tail.proved)Logger.i("CHBOOST","run=$run protected_late_ordinal_verified index="+tail.panel.index+
            " boost="+(tail.panel.beforeBoost+1)+" no_replay")
        return ObservedLateProtectedTail(tail,first,settled)
    }

    /** A fresh official next offer, not the stored receipt/token, may enter the existing protected runner. */
    internal suspend fun reconcileProtectedLateTail(run:String,t:NativeResumeEpisode.Ticket,m:NativeResumeEpisode.Match,
        live:()->Boolean,onProgress:(NativeResumeEpisode.LateProgress)->Unit):Boolean {
        fun current()=live()&&ReserveDay.active==null&&TokyoDate.of()==t.day&&!blocked()
        val observed=observeLateProtectedTail(run,t,m,::current)?:return false
        val (tail,first,settled)=observed
        onProgress(NativeResumeEpisode.LateProgress.OFFICIAL_RECEIPT)
        val category=Cat.ofName(settled.optString("cat"))?:return false
        fun continueLive()=current()&&TravelSelection.enabled(svc,category)&&!LimitedVideoHold.active(svc,t.day)&&
            AccountSafetyStore.pending(svc)==null
        if(!continueLive()||!NativeResumeEpisode.canReconcileProtectedTail(svc,t,m)||
            !OfficialAdStore.allResolved(svc,t.day,readOnly=true)||MaxBoostCoordinator.hasPending(svc,t.day,readOnly=true))return false
        val candidates=ReliableLedger.challengesForDisplay(svc,t.day)
        if((0 until candidates.length()).any{!NativeResumeEpisode.noInputInFlight(candidates.getJSONObject(it),run)})return false
        val latest=ChallengeStore.find(svc,t.day,m.key)?:return false
        val proof=NativeResumeEpisode.protectedLateTail(t,m,latest)?:return false
        if(!proof.proved||proof.panel!=tail.panel||matchedFrame(tail.panel,::continueLive)!=first)return false
        val next=NativeOfferTerms(tail.panel.beforeBoost+2,tail.panel.expected,tail.panel.steps)
        if(!frameCurrent(first,::continueLive)||availableNativeBoost(first.window,next)==null||
            !frameCurrent(first,::continueLive)||!AccountSafety.authorize(svc,"verified_next_protected_ordinal"))return false
        val original=SharedChallengeContinuation.Original(t.day,m.key,m.index,"${m.run}|${m.index}|${m.started}",m.identity,t.token)
        if(!original.canStart(latest)||!NativeResumeEpisode.canReconcileProtectedTail(svc,t,m)||!frameCurrent(first,::continueLive))return false
        val engine=AutomationEngine(svc,Prefs.loadBlocking(svc))
        // Only a fresh, enabled official next offer reaches the existing protected runner; the old request is never repeated.
        onProgress(NativeResumeEpisode.LateProgress.OWNED_NEXT_CHECK)
        boost("CH"+java.util.UUID.randomUUID(),t.day,latest,6,engine,shared=original,sharedLive=::continueLive)
        return continueLive()&&original.reachedEnd(ChallengeStore.find(svc,t.day,m.key)){
            MaxBoostCompletionStore.routedExactly(svc,it)
        }
    }

    /** All admitted resumed Boost observations use the same original receipt writer. */
    private fun commitOfficialBoostOutcome(date:String,row:JSONObject,ad:JSONObject,outcome:String,offered:Int?,
        guard:()->Boolean={true},liveUnappliedEpisode:String?=null)=
        commitReviewedBoost(date,row,ad,observationGuard=guard){current,latest->
            latest.put("previousFailure",latest.optString("reason")).put("finishedAt",System.currentTimeMillis())
                .put("officialPromptOutcome",outcome).put("offeredAfter",offered)
            if(outcome=="ADVANCED"){
                latest.put("state",AdState.REWARD_CONFIRMED.name).put("confirmed",true).put("afterSerial",current.getInt("boost")+2)
                    .put("reason","bound_official_resume_confirms_boost_advance")
                current.put("boost",current.getInt("boost")+1).put("offeredReward",latest.getInt("expectedOfferedAfter"))
            }else{
                latest.put("state",AdState.FAILED.name).put("confirmed",false).put("officialNoGain",true)
                    .put("reason","official_resumed_session_confirms_boost_not_applied")
                if(liveUnappliedEpisode!=null)latest.put("nativeResumeNoGainEpisode",liveUnappliedEpisode)
            }
            current.put("state","JOINED").remove("error")
        }

    /** Adjudicate a proved old attempt, never replay it; only the same live caller can admit normal continuation. */
    private suspend fun adjudicateExactLiveUnapplied(t:NativeResumeEpisode.Ticket,m:NativeResumeEpisode.Match,row:JSONObject,
        ad:JSONObject,live:()->Boolean):MatchedNativeFrame? {
        val expected=matchedCurrent(row,m,t.day)?:return null
        if(ResumeQuota.attemptOf(expected)!=ResumeQuota.attemptOf(ad)||System.currentTimeMillis()-t.started<15_000)return null
        val first=matchedFrame(m,live)?:return null
        if(first.kind!=NativeResumeEpisode.MatchedOutcome.STABLE_OFFER_NO_GAIN)return null
        delay(1500)
        if(matchedFrame(m,live)!=first)return null
        fun still()=frameCurrent(first,live)
        if(!still()||!NativeResumeEpisode.rememberOutcome(svc,t,m,first.kind,::still)||!still())return null
        if(!commitOfficialBoostOutcome(t.day,row,ad,"NO_GAIN",m.before,::still,t.token))return null
        return first.takeIf{still()}
    }

    private fun frameCurrent(frame:MatchedNativeFrame,live:()->Boolean)=live()&&
        frame.generation==DetailEvents.generation()&&frame.activity==AutoAccessibilityService.foregroundActivity&&
        frame.safety==AccountSafetyStore.changeSerial&&GridOriginalFront.clear(svc,frame.window)

    /** One outcome loop for both cold rebuild and an observed official resume; never dispatches a replacement ad. */
    private suspend fun awaitResumedBoost(runId:String,date:String,row:JSONObject,ad:JSONObject,steps:List<Int>,readOnly:Boolean=false,
        positiveOnly:Boolean=false,settleExactUnapplied:(suspend (JSONObject,JSONObject)->Boolean)?=null):Boolean {
        fun safe()=!AutoAccessibilityService.stopRequested&&!blocked()&&ReserveDay.live(date)&&AccountSafety.authorize(svc,"official_boost_resume")
        val resumeDispatchedAt=android.os.SystemClock.elapsedRealtime()
        val until=android.os.SystemClock.elapsedRealtime()+45_000
        while(android.os.SystemClock.elapsedRealtime()<until){
            check(safe()){"official_resume_stopped"};delay(600);ui.refreshCache()
            if(readOnly&&closeDriver.isRecoverableSurface()){
                // Codex review 12/06 round 2: a late panel read never closes, backs out of or watches an ad surface.
                evidence(runId,"official_panel_settle_ad_surface_left_untouched",row.toString());return false
            }
            if(closeDriver.isRecoverableSurface()){
                evidence(runId,"bound_official_resume_existing_ad",row.toString())
                return watch(runId,date,row,null,false,ad)
            }
            val proposed=OpaqueRecoveryPolicy.outcome(row.getInt("boost"),ad.getInt("offeredBefore"),ad.getInt("expectedOfferedAfter"),steps,labels())?:continue
            if(proposed=="NO_GAIN"){
                if(android.os.SystemClock.elapsedRealtime()-resumeDispatchedAt<15_000)continue
                if(positiveOnly){
                    if(settleExactUnapplied?.invoke(row,ad)==true)return true
                    continue
                }
            }
            val official=if(ad.has("officialBinding"))ui.officialChallengeIdentity() else null
            val identityBound=if(ad.has("officialBinding"))OfficialChallengeBinding.matches(row,ad,official) else boundNativeIdentity(row)
            val outcome=if(identityBound)OpaqueRecoveryPolicy.outcome(row.getInt("boost"),ad.getInt("offeredBefore"),ad.getInt("expectedOfferedAfter"),steps,labels()) else null
            if(outcome==null||positiveOnly&&outcome!="ADVANCED")continue
            val loading=nodes().any{n->val b=Rect();n.getBoundsInScreen(b);ChallengeRecoveryPolicy.blockingOfficialLoading(n.viewIdResourceName,n.className.toString(),b.contains(svc.resources.displayMetrics.widthPixels/2,svc.resources.displayMetrics.heightPixels/2))}
            if(outcome=="NO_GAIN"&&ad.has("officialBinding")&&official?.boostCount!=ad.getJSONObject("officialBinding").optInt("boostBefore"))continue
            if(outcome=="NO_GAIN"&&!ChallengeRecoveryPolicy.officialNoGainReady(android.os.SystemClock.elapsedRealtime()-resumeDispatchedAt,loading))continue
            delay(1500);check(safe()){"official_resume_stopped"};ui.refreshCache()
            val stableOfficial=if(ad.has("officialBinding"))ui.officialChallengeIdentity() else null
            val stableIdentity=if(ad.has("officialBinding"))OfficialChallengeBinding.matches(row,ad,stableOfficial)&&
                (outcome!="NO_GAIN"||stableOfficial?.boostCount==ad.getJSONObject("officialBinding").optInt("boostBefore")) else boundNativeIdentity(row)
            // Codex review 12/06 C: one node snapshot gives both the final values and the loading-cover state.
            val finalNodes=nodes()
            val finalLabels=finalNodes.map{ui.label(it)}.filter{it.isNotBlank()}
            val finalLoading=finalNodes.any{n->val b=Rect();n.getBoundsInScreen(b);ChallengeRecoveryPolicy.blockingOfficialLoading(n.viewIdResourceName,n.className.toString(),b.contains(svc.resources.displayMetrics.widthPixels/2,svc.resources.displayMetrics.heightPixels/2))}
            if(positiveOnly&&(official?.boostCount!=row.optInt("boost")+1||stableOfficial!=official))continue
            if(closeDriver.isRecoverableSurface()||!stableIdentity||finalLoading||
                OpaqueRecoveryPolicy.outcome(row.getInt("boost"),ad.getInt("offeredBefore"),ad.getInt("expectedOfferedAfter"),steps,finalLabels)!=outcome)continue
            // Codex B18j round 2 (3): a reservation's resumed 5th is recorded only on ANA's own max copy in the stable frame,
            // the same evidence the normal reservation receipt needs.
            if(outcome=="ADVANCED"&&(ReserveDay.reserving(date)||ReserveDay.handedOver(row,date))&&row.getInt("boost")==4&&!MaxBoostDialogPolicy.hasCopy(finalLabels))continue
            val finalOffered=ChallengeSignals.offeredReward(finalLabels)
            if(!commitOfficialBoostOutcome(date,row,ad,outcome,finalOffered))return false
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

    private fun canonicalViewChanged(probe:Boolean,row:JSONObject?,old:String?)=
        probe&&(row==null||old==null||row.toString()!=old)

    private class TodayCardOpenDeferred(val result:OrdinaryCardOpen.Result,val scopeStopped:Boolean=false,
        val focus:OrdinaryCardOpen.InitialFocus?=null,val block:OrdinaryCardOpen.PanelBlock?=null,
        val closeState:String="not_requested"):IllegalStateException()

    private suspend fun processChallenge(engine: AutomationEngine, runId: String, date: String, card: ChallengeCard,
        adBudget: Int,pilot:Boolean,queuedRejoin:OrdinaryCardOpen.Rejoin?=null,oldTitleAlias:JSONObject?=null,
        proofDrivenOpen:Boolean=false,beforeCardPath:(()->Unit)?=null,actualRowKey:((String)->Unit)?=null):Boolean {
        if(!TravelSelection.enabled(svc,card.cat)){
            TravelSelection.audit(svc,date,runId,card.cat)
            if(proofDrivenOpen)throw TodayCardOpenDeferred(OrdinaryCardOpen.Result.REFUSED_BEFORE_INPUT,scopeStopped=true)
            return false
        }

        val queue=currentTravelQueue
        val todayCommon=queue==null||AutoAccessibilityService.nativeTodayScopeDay()==date&&queue.live(svc)
        if(proofDrivenOpen&&!todayCommon)
            throw TodayCardOpenDeferred(OrdinaryCardOpen.Result.REFUSED_BEFORE_INPUT,scopeStopped=true)
        val rejoin=queuedRejoin
        // Queue/legacy business admission stays as before in this stage. The ordinary native detail is a read-only observation.
        if(queue!=null&&!todayCommon){
            if(FixedPlainJoin.held(svc,date,card))return false
            if(rejoin==null&&oldTitleAlias==null&&ChallengeStore.find(svc,date,card.key)?.optJSONArray("ads")?.length()?.let{it>0}==true)return false
            check(TaskRecoveryJournal.mayOpenNewCard(svc,date,card,ordinary=false,rejoin=rejoin)){"owned_queue_open_unavailable_"+card.cat}
        }
        val openingAllowed=!AutoAccessibilityService.stopRequested&&!blocked()&&ReserveDay.live(date)
        if(proofDrivenOpen&&!openingAllowed)
            throw TodayCardOpenDeferred(OrdinaryCardOpen.Result.REFUSED_BEFORE_INPUT,scopeStopped=true)
        check(openingAllowed){"stopped_or_date_changed"}
        fun currentOpen():Boolean {
            val latest=Prefs.loadBlocking(svc)
            return !AutoAccessibilityService.stopRequested&&!blocked()&&ReserveDay.live(date)&&
                latest.catOn(card.cat)&&TodayMenuProof.inEffectiveRange(activeTravelIngress?.get(card.cat),latest.kmOf(card.cat)*1000,card.meters)
        }
        val purpose=TaskRecoveryJournal.OpenPurpose(runId,TaskRecoveryJournal.Subject(card.title,card.meters,category=card.cat,mission=rejoin?.mission),::currentOpen)
        currentTaskOpen=null
        beforeCardPath?.invoke()
        val focus=OrdinaryCardOpen.InitialFocus()
        val open=try{
            if(queue==null)focus.open{engine.openOrdinaryChallenge(card,purpose,it)}
            else if(todayCommon)withTimeoutOrNull(45_000L){
                var observed=OrdinaryCardOpen.Outcome<TaskRecoveryJournal.OrdinaryOpenPanel>(OrdinaryCardOpen.Result.REFUSED_BEFORE_INPUT)
                engine.openCurrentQueueCard(card,purpose,queue,observedToday={},todayOpenOutcome={observed=it})
                observed
            }else null
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
         catch(e:RuntimeException){
             if(!proofDrivenOpen||!todayCommon)throw e
             // An exception may occur after entering Android (including the post-open read).
             throw TodayCardOpenDeferred(OrdinaryCardOpen.Result.DISPATCH_RESULT_UNKNOWN)
         }
        val ordinaryPanel=open?.binding
        val ready=if(todayCommon)ordinaryPanel!=null&&TaskRecoveryJournal.sameOrdinaryPanel(svc,ordinaryPanel)
            else queue!=null&&withTimeoutOrNull(45_000L){engine.openCurrentQueueCard(card,purpose,queue)}==true
        if(!ready&&proofDrivenOpen&&todayCommon)throw TodayCardOpenDeferred(
            open?.result?:OrdinaryCardOpen.Result.DISPATCH_RESULT_UNKNOWN,focus=focus.takeIf{queue==null})
        check(ready){"target_detail_unverified_"+card.cat}
        var identityKey=card.key
        var distinctMission:Long?=null
        var joinMission:Long?=null
        fun noJoin(reason:OrdinaryCardOpen.PanelBlock,closeState:String="not_requested"):Boolean {
            if(proofDrivenOpen)throw TodayCardOpenDeferred(OrdinaryCardOpen.Result.BOUND,block=reason,closeState=closeState)
            return false
        }
        // Read the full normalized title and its own distance again before the official identity read.
        val sameTitle=nodes().any { Cards.sameListTitle(ui.label(it),card.title) && Cards.fromTodayTitle(ui.label(it))?.meters==card.meters }
        if(!sameTitle&&proofDrivenOpen)return noJoin(OrdinaryCardOpen.PanelBlock.PANEL_CHANGED)
        check(sameTitle) { "detail_identity_mismatch" }
        val sameDay=labels().any { AnaCalendarDate.same(it,date) }
        if(!sameDay&&proofDrivenOpen)return noJoin(OrdinaryCardOpen.PanelBlock.PANEL_CHANGED)
        check(sameDay) { "detail_date_mismatch" }
        if(ordinaryPanel!=null){
            // Actual Join, not opening the detail, needs current official identity. No lookup of an old title row.
            val observed=ui.officialChallengeIdentity()
            if(!currentOpen()||!TaskRecoveryJournal.sameOrdinaryPanel(svc,ordinaryPanel))
                return noJoin(OrdinaryCardOpen.PanelBlock.PANEL_CHANGED)
            val mission=observed?.missionId
            val canonical=card.key
            val alias=mission?.let{canonical+"|CURRENT_OFFICIAL_MISSION:"+it}
            val slots=if(alias==null||mission==null)emptyMap() else linkedMapOf(
                canonical to ReliableLedger.challengeSlotForDisplay(svc,date,canonical),
                alias to ReliableLedger.challengeSlotForDisplay(svc,date,alias),
                OrdinaryCardOpen.activeMissionSlot(mission) to
                    ReliableLedger.challengeSlotForDisplay(svc,date,OrdinaryCardOpen.activeMissionSlot(mission)))
            var slot=mission?.let{m->OrdinaryCardOpen.initialJoinSlot(canonical,m){slots[it]!=null}}
            val currentPending=mission!=null&&(OrdinaryCardOpen.durableJoinPending(svc,date,mission)||
                slots.values.any{OrdinaryCardOpen.unresolvedPhysicalJoin(it,date,mission)})
            if(slot==null&&mission!=null&&observed?.participationId==null&&!currentPending&&
                !OrdinaryCardOpen.currentJoinEdges.seen(svc.resumeObservationSession,date,mission)){
                val activeKey=OrdinaryCardOpen.activeMissionSlot(mission)
                val active=slots[activeKey]
                val currentNode=TaskRecoveryJournal.readJoinBasis(svc,ordinaryPanel)?.node
                fun exactNew()=currentNode!=null&&currentOpen()&&
                    TaskRecoveryJournal.readJoinBasis(svc,ordinaryPanel)?.node==currentNode&&
                    !OrdinaryCardOpen.durableJoinPending(svc,date,mission)
                if(active!=null&&exactNew()&&MaxBoostCompletionStore.archiveRoutedLiveMission(svc,active,::exactNew))slot=activeKey
            }
            val seen=mission!=null&&OrdinaryCardOpen.currentJoinEdges.seen(svc.resumeObservationSession,date,mission)
            if(observed==null||observed.participationId!=null||slot==null||currentPending||seen){
                val why=when{
                    observed==null->OrdinaryCardOpen.PanelBlock.IDENTITY_MISSING
                    currentPending||seen->OrdinaryCardOpen.PanelBlock.JOIN_PENDING
                    observed.participationId!=null->OrdinaryCardOpen.PanelBlock.ALREADY_JOINED
                    else->OrdinaryCardOpen.PanelBlock.SLOT_UNAVAILABLE
                }
                val close=TaskRecoveryJournal.ordinaryClose(svc,ordinaryPanel)?:return noJoin(why,"missing")
                if(!ui.clickExactSemanticOwned(close,ordinaryPanel.open.scope.token){
                        currentOpen()&&TaskRecoveryJournal.ordinaryClose(svc,ordinaryPanel)==close
                    })return noJoin(why,"unverified")
                delay(650);ui.refreshCache()
                return noJoin(why,"accepted")
            }
            // Preserve any occupied business slot; use the existing typed alias understood by native MAX.
            identityKey=slot
            joinMission=observed.missionId
            distinctMission=observed.missionId.takeIf{slot!=canonical}
        }
        if(oldTitleAlias!=null){
            val generation=DetailEvents.generation()
            val activity=AutoAccessibilityService.foregroundActivity
            val w=FocusedOwnedWindow.window(svc,pkg)?:throw NativeResumeEpisode.PendingOutcome()
            val own=CheckinRuntime.ownership.owner()?.takeIf{it.app=="ANA"&&it.run==AutoAccessibilityService.currentRunId}
                ?:throw NativeResumeEpisode.PendingOutcome()
            fun sameDetail()=currentOpen()&&currentTravelQueue?.live(svc)==true&&FocusedOwnedWindow.window(svc,pkg)==w&&
                ReliableLedger.existingDayReviewRow(svc,date,card.key)?.toString()==oldTitleAlias.toString()&&
                DetailEvents.generation()==generation&&AutoAccessibilityService.foregroundActivity==activity&&
                byId("text_name")?.let{it.windowId==w&&Cards.sameListTitle(ui.label(it),card.title)}==true&&
                ReserveDay.detailDate(byId("text_date")?.let{ui.label(it)},labels(),date)
            val oldTail=lastMatchedAd(oldTitleAlias)
            val oldMission=oldTail?.takeIf{OfficialChallengeBinding.valid(oldTitleAlias,it)}
                ?.optJSONObject("officialBinding")?.optLong("missionId")
            val unknown=ui.officialChallengeIdentity()
            val alternative=CurrentOfficialResume.officialAliasKey(card.key,oldMission,unknown)
            if(!sameDetail())throw NativeResumeEpisode.PendingOutcome()
            if(alternative==null||ChallengeStore.find(svc,date,alternative)!=null){
                // Read-only header verification did not give authorization to open an ad on this particular card.
                // An independently usable later card may proceed only after this actual detail is safely returned.
                val close=nodes().singleOrNull{it.windowId==w&&it.isVisibleToUser&&it.isEnabled&&it.isClickable&&
                    it.viewIdResourceName=="$pkg:id/close"&&it.actionList.any{a->a.id==AccessibilityNodeInfo.ACTION_CLICK}}
                    ?:throw NativeResumeEpisode.PendingOutcome()
                if(!ui.clickExactSemanticOwned(close,own,::sameDetail))throw NativeResumeEpisode.PendingOutcome()
                val list=engine.measureCurrentOfficialList(setOf(card.cat),date,live=::currentOpen)
                    ?:throw NativeResumeEpisode.PendingOutcome()
                if(!engine.acceptCurrentOfficialList(list,live=::currentOpen))throw NativeResumeEpisode.PendingOutcome()
                Logger.i("ACQUIRE","run=$runId current_same_title_card_unverified; no_input=business; old_receipt_unchanged=true")
                return false
            }
            identityKey=alternative
            distinctMission=unknown?.missionId
            Logger.i("ACQUIRE","run=$runId independently_verified_same_title_new_official_mission; old_receipt_unchanged=true")
        }
        val join=(if(todayCommon)ordinaryPanel?.let{TaskRecoveryJournal.readJoinBasis(svc,it)?.node} else
            byId("button_join_boost")?.takeIf{it.isVisibleToUser&&it.isEnabled})
            ?:if(proofDrivenOpen&&ordinaryPanel!=null)return noJoin(OrdinaryCardOpen.PanelBlock.CONTROL_MISSING)
              else error("observed_video_join_button_missing")
        currentTaskOpen=if(todayCommon)ordinaryPanel?.open else card.meters?.let{
            TaskRecoveryJournal.exactOpening(svc,date,card.cat,card.title,it)}
        // No durable one-shot rejoin marker is consumed on an opener failure. Save the copy with its new reserved Join only.
        val rejoinRow=rejoin?.prepareForJoin(runId,System.currentTimeMillis(),
            ReliableLedger.existingDayReviewRow(svc,date,card.key),currentOpen())
        if(rejoin!=null&&rejoinRow==null)return noJoin(OrdinaryCardOpen.PanelBlock.REJOIN_CHANGED)
        val row=rejoinRow?:JSONObject().put("key",identityKey).put("date",date).put("cat",card.cat.name).put("title",card.title)
            .put("meters",card.meters).put("runId",runId).put("joined",false).put("boost",0).put("state","READY").put("ads",JSONArray())
        if(distinctMission!=null){
            row.put("independentOfficialAliasMission",distinctMission)
            if(identityKey==OrdinaryCardOpen.activeMissionSlot(distinctMission))row.put("todayActiveMissionSlot",true)
        }
        if(ordinaryPanel!=null)row.put("ordinaryLiveJoinNonce",ordinaryPanel.open.ordinaryNonce)
        actualRowKey?.invoke(identityKey)
        val joined=if(!todayCommon)watch(runId,date,row,join,true,rejoin=rejoin) else OrdinaryCardOpen.join(ordinaryPanel,{panel->
            if(currentOpen()&&(queue==null||currentTravelQueue===queue&&queue.live(svc))&&
                TaskRecoveryJournal.sameOrdinaryPanel(svc,panel))true else noJoin(OrdinaryCardOpen.PanelBlock.PANEL_CHANGED)
        }){
            watch(runId,date,row,join,true,ordinaryPanel=it,rejoin=rejoin,expectedJoinMission=joinMission,ordinaryMenu=proofDrivenOpen)
        }
        if(!joined&&!TravelSelection.enabled(svc,card.cat)){TravelSelection.audit(svc,date,runId,card.cat);return false}
        check(joined) { "join_not_confirmed_" + card.cat }
        if(ordinaryPanel!=null){
            val first=row.optJSONArray("ads")?.optJSONObject(0)
            if(first?.optBoolean("confirmed")==true&&first.optJSONObject("officialReceiptIdentity")!=null)
                first.optJSONObject("officialBinding")?.optLong("missionId")?.let{
                    ordinaryPanel.open.ordinaryNonce?.let{nonce->OrdinaryCardOpen.finishJoinEffect(svc,date,it,nonce,confirmed=true)}
                    OrdinaryCardOpen.currentJoinEdges.settle(svc.resumeObservationSession,date,it)
                }
        }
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
    suspend fun reserveCard(engine:AutomationEngine,runId:String,pass:ReserveDay.Pass,card:ChallengeCard,adBudget:Int=6,openedListCard:TomorrowCard?=null):JSONObject {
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
        val join=byId("button_join_boost")?.takeIf{it.isVisibleToUser&&it.isEnabled}?:error("observed_video_reserve_button_missing")
        currentTaskOpen=card.meters?.let{TaskRecoveryJournal.exactOpening(svc,date,card.cat,card.title,it)}
        val row=JSONObject().put("key",card.key).put("date",date).put("cat",card.cat.name).put("title",card.title)
            .put("meters",card.meters).put("runId",runId).put("joined",false).put("boost",0).put("state","READY").put("ads",JSONArray())
            .put("reserveSource",ReserveDay.SOURCE).put("reserveRunDay",pass.runDay).put("reserveRun",pass.run)
        // Additional diagnostics must not strand the original SUBMITTED transaction before its real watch.
        val fixedKeys=FixedCardCoverage.optional{
            val fixedDate=byId("text_date")?.let{ui.label(it)}
            val fixedLabels=labels()
            val detailed=FixedCardCoverage.key(date,card.cat,card,fixedDate)
            val listKey=FixedCardCoverage.linkedListKey(pass,card,openedListCard,fixedDate,fixedLabels)
            Triple(detailed,listKey,listKey?.let{FixedCardCoverage.nativeSheetKey(pass,card,fixedDate,fixedLabels)})
        }
        fixedKeys?.let{(detail,listKey,sheet)->
            detail?.let{row.put("fixedCardPeriodKey",it)}
            listKey?.let{row.put("fixedListPeriodKey",it)}
            sheet?.let{row.put("fixedSheetDateKey",it)}
        }
        try {
            val joined=watch(runId,date,row,join,true)
            if(joined)boost(runId,date,row,adBudget,engine,manualPass=pass.takeIf{it.manualUnit!=null})
        } finally {
            active=null;activeRow=null
        }
        return ChallengeStore.find(svc,date,card.key)?:row
    }

    private suspend fun ordinaryNativeEpisode(runId:String,date:String,engine:AutomationEngine,adBudget:Int,
        legacyApproval:NativeResumeEpisode.Ticket?=null):Boolean =
        try{ordinaryNativeEpisodeOwned(runId,date,engine,adBudget,legacyApproval)}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){
            Logger.w("CHBOOST","run=$runId native_resume_episode_stopped "+e.javaClass.simpleName)
            false
        }

    private suspend fun ordinaryNativeEpisodeOwned(runId:String,date:String,engine:AutomationEngine,adBudget:Int,
        legacyApproval:NativeResumeEpisode.Ticket?):Boolean {
        val controller=AutoAccessibilityService.currentRunId
        val owner=CheckinRuntime.ownership.owner()?:return false
        fun live()=ReserveDay.active==null&&AutoAccessibilityService.activeRoutineDay()==date&&
            TokyoDate.of()==date&&AutoAccessibilityService.currentRunId==controller&&
            owner.app=="ANA"&&owner.run==controller&&CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())&&
            !blocked()&&!AutoAccessibilityService.stopRequested&&!LimitedVideoHold.active(svc,date)&&
            AccountSafetyStore.pending(svc)==null&&Cat.values().any{TravelSelection.enabled(svc,it)}
        fun challengeFlight()=MaxBoostCoordinator.hasPending(svc,date,readOnly=true)||
            ReliableLedger.challengesForDisplay(svc,date).let{all->(0 until all.length()).any{
                !NativeResumeEpisode.noInputInFlight(all.getJSONObject(it),controller)
            }}
        fun inFlight()=!OfficialAdStore.allResolved(svc,date,readOnly=true)||challengeFlight()
        val scope=NativeResumeHandler.Scope(NativeResumeHandler.Entry.ORDINARY_ROUTINE){
            live()&&NativeDailyLaunchRecovery.awakeUnlocked(svc)
        }
        if(!scope.live()||inFlight()||(if(legacyApproval==null)NativeResumeEpisode.hasPending(svc)
            else NativeResumeEpisode.offeredLegacyHandoff(svc,date)!=legacyApproval))return false
        val first=NativeResumeHandler.prepare(svc,ui,scope)?:return false
        if(!scope.live()||inFlight()||!AccountSafety.authorize(svc,"official_boost_resume"))return false
        val generation=first.generation
        val riskSerial=AccountSafetyStore.changeSerial
        val owners=openResumeRows(date)
        // One independently fresh fault in this still-owned controller can be the episode trigger even when
        // old possible owners remain. It is not the attribution of the anonymous official control.
        val fresh=if(legacyApproval==null)NativeResumeEpisode.freshTrigger(owners,date,controller,System.currentTimeMillis()) else null
        val ticket=if(legacyApproval!=null)NativeResumeEpisode.legacyHandoffTicket(legacyApproval,System.currentTimeMillis()) else{
            val origin=if(NativeResumeEpisode.useMigration(svc))null else fresh?.first?:return false
            NativeResumeEpisode.Ticket(java.util.UUID.randomUUID().toString(),date,System.currentTimeMillis(),origin)
        }
        fun maySend()=scope.live()&&AccountSafetyStore.changeSerial==riskSerial&&
            DetailEvents.generation()==generation&&NativeResumeHandler.control(svc,ui,scope,first)!=null
        var prepared=false
        var entered=false
        val dispatched=NativeResumeHandler.dispatch(svc,ui,scope,first){
            if(!maySend()||challengeFlight())return@dispatch false
            prepared=if(legacyApproval==null)NativeResumeEpisode.claim(svc,ticket,fresh?.second,::maySend) else
                NativeResumeEpisode.claimLegacyHandoff(svc,legacyApproval,ticket,::maySend)
            if(!prepared||!maySend())return@dispatch false
            entered=NativeResumeEpisode.enterEdge(svc,ticket,::maySend)
            entered&&maySend()
        }
        if(dispatched!=NativeResumeHandler.Dispatch.SENT){
            if(prepared&&dispatched==NativeResumeHandler.Dispatch.NOT_SENT)
                NativeResumeEpisode.notSent(svc,ticket,localCallbackRefused=entered)
            return false
        }
        if(!NativeResumeEpisode.sent(svc,ticket))return false
        Logger.i("CHBOOST","run=$runId native_resume_sent; attribution=pending")
        val eligible=owners.filter{r->
            val cat=Cat.ofName(r.optString("cat"));val tail=ResumeQuota.anchor(r)
            cat!=null&&TravelSelection.enabled(svc,cat)&&r.optString("date")==date&&r.optBoolean("joined")&&
                r.optInt("boost",-1) in 0..4&&tail!=null&&OfficialChallengeBinding.participation(r,tail)!=null
        }
        var terminal:NativeResumeEpisode.Witness?=null
        var previous:NativeResumeEpisode.TerminalFrame?=null
        var matchedSeen=false
        var firstOriginalCandidate:NativeResumeEpisode.Match?=null
        var matchedOriginal:NativeResumeEpisode.Match?=null
        var adjudicatedUnapplied:MatchedNativeFrame?=null
        var observationLost=false
        suspend fun terminalRead(){
            if(!live()||ui.currentPackage()!=pkg){observationLost=true;terminal=null;previous=null;return}
            if(observationLost)return
            if(officialResumePrompt()!=null||AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)){
                terminal=null;previous=null;return // no provider input without an independently verified terminal affordance
            }
            val root=ui.root()?:return
            val epoch=DetailEvents.generation()
            val activity=AutoAccessibilityService.foregroundActivity
            if(root.windowId==first.window||epoch<=generation||!GridOriginalFront.clear(svc,root.windowId)||
                !MaxBoostDialogPolicy.nativeHost(activity))return
            val frame=nodes().filter{it.windowId==root.windowId}
            val text=frame.filter{it.viewIdResourceName=="android:id/message"&&NativeDailyRewardHandoff.nativeViewClass(it.className)}.map{ui.label(it)}
            val error=BoundChallengeDisplayError.observe(root.windowId,controller,System.currentTimeMillis(),text)!=null
            var signature=""
            val kind=when{
                error->{signature="official_native_display_failure";"NATIVE_DISPLAY_ERROR"}
                MaxBoostCoordinator.visible(svc)&&MaxBoostDialogPolicy.hasCopy(frame.map{ui.label(it)})->{
                    val official=ui.officialChallengeIdentity()
                    if(official?.boostCount!=5||official.participationId==null){previous=null;return}
                    signature=OpaqueRecoveryPolicy.treeDigest(official.missionId.toString()+"|"+official.participationId)
                    "NATIVE_MAX"
                }
                else->{previous=null;return}
            }
            if(!live()||DetailEvents.generation()!=epoch||AutoAccessibilityService.foregroundActivity!=activity||
                !GridOriginalFront.clear(svc,root.windowId)){previous=null;return}
            val observed=NativeResumeEpisode.TerminalFrame(root.windowId,epoch,kind,signature)
            terminal=NativeResumeEpisode.confirmedTerminal(first.window,generation,previous,observed,System.currentTimeMillis(),ticket)?:terminal
            previous=observed
        }
        val row=kotlinx.coroutines.withTimeoutOrNull(60_000L){
            openUnassignedResume(runId,date,eligible,alreadySent=true,observeEpisode=::terminalRead,
                onEpisodeMatched={candidate,shown->
                    matchedSeen=true
                    if(!observationLost){
                        firstOriginalCandidate=originalCandidate(ticket,candidate,shown)
                        matchedOriginal=firstOriginalCandidate?.let{rememberMatchedOffer(ticket,it,first.window,generation,::live)}
                    }
                },settleExactUnapplied={candidate,ad->
                    if(matchedOriginal==null&&!observationLost)matchedOriginal=firstOriginalCandidate?.let{
                        rememberMatchedOffer(ticket,it,first.window,generation,::live)
                    }
                    val exact=matchedOriginal
                    if(exact==null||observationLost||inFlight())false else{
                        adjudicatedUnapplied=adjudicateExactLiveUnapplied(ticket,exact,candidate,ad,::live)
                        adjudicatedUnapplied!=null
                    }
                }){emptyList()}
        }
        if(row!=null&&!ReserveDay.handedOver(row,date)){
            val adjudicated=adjudicatedUnapplied
            if(adjudicated!=null&&(inFlight()||!frameCurrent(adjudicated,::live)))return false
            val done=SharedChallengeContinuation.finishOriginal(date,row,::live,
                advance={boost(runId,date,row,adBudget,engine,shared=it,sharedLive=::live)},
                read={ChallengeStore.find(svc,date,it)},routed={MaxBoostCompletionStore.routedExactly(svc,it)},
                liveUnappliedEpisode=ticket.token.takeIf{adjudicated!=null})
            return done&&NativeResumeHandler.finishExact(svc,
                NativeResumeHandler.Started(NativeResumeHandler.Dispatch.SENT,ticket,::live),::live)
        }
        if(matchedSeen||row!=null){
            if(!observationLost)matchedOriginal?.let{observeMatchedEpisode(runId,ticket,it,::live)}
            return false // never fall through to NO_CREDIT for a known task
        }
        fun neutral():Int? {
            if(!live()||observationLost||MaxBoostCoordinator.hasPending(svc,date,readOnly=true)||MaxBoostCoordinator.visible(svc)||
                ReserveHandover.dialogVisible(svc)||officialResumePrompt()!=null)return null
            return ManualTomorrow.nativeShape(svc,false,list=true)?:ManualTomorrow.nativeShape(svc,false)
        }
        // Unmatched results never credit a card or enable a replacement ad. Only positively observed native terminal plus
        // two same-window neutral observations can return to original independent classifiers.
        repeat(6){
            terminalRead()
            if(!live())return false
            val proof=terminal
            if(proof!=null){
                val stableGeneration=DetailEvents.generation()
                val stableActivity=AutoAccessibilityService.foregroundActivity
                fun stable()=live()&&DetailEvents.generation()==stableGeneration&&AutoAccessibilityService.foregroundActivity==stableActivity
                val firstNeutral=neutral()
                if(firstNeutral!=null&&stable()){
                    delay(350)
                    if(stable()&&neutral()==firstNeutral&&stable()&&NativeResumeEpisode.witnessedUnmatchedTerminal(svc,ticket,proof)){
                        return NativeResumeHandler.finishAnonymous(svc,ticket){
                            stable()&&GridOriginalFront.clear(svc,firstNeutral)
                        }
                    }
                }
            }
            delay(500)
        }
        if(live()&&!observationLost&&!matchedSeen)terminal?.let{NativeResumeEpisode.witnessedUnmatchedTerminal(svc,ticket,it)}
        return false
    }

    /** One explicit request to use the currently offered action; never opens, wakes or dismisses ANA. */
    internal suspend fun resumeHistoricalNative(date:String,approved:NativeResumeEpisode.Ticket):NativeResumeEpisode.LegacyHandoff {
        val controller=AutoAccessibilityService.currentRunId
        val token=CheckinRuntime.ownership.owner()?:return NativeResumeEpisode.LegacyHandoff.NOT_SENT
        fun live()=ReserveDay.active==null&&AutoAccessibilityService.activeRoutineDay()==date&&TokyoDate.of()==date&&
            AutoAccessibilityService.currentRunId==controller&&token.app=="ANA"&&token.run==controller&&
            CheckinRuntime.ownership.valid(token,android.os.SystemClock.elapsedRealtime())&&
            !AutoAccessibilityService.stopRequested&&NativeDailyLaunchRecovery.awakeUnlocked(svc)&&
            AccountSafetyStore.pending(svc)==null&&NativeResumeEpisode.offeredLegacyHandoff(svc,date)==approved
        val observed=kotlinx.coroutines.withTimeoutOrNull(22_000L){
            val scope=NativeResumeHandler.Scope(NativeResumeHandler.Entry.OBSERVE_ONLY,::live)
            while(live()){
                if(NativeResumeHandler.read(svc,scope)!=null)return@withTimeoutOrNull true
                delay(350L)
            }
            false
        }
        if(observed!=true||!live())return NativeResumeEpisode.LegacyHandoff.NOT_SENT
        return when(resumeCurrentOfficial(date,AutomationEngine(svc,Prefs.loadBlocking(svc)),
            NativeResumeHandler.Entry.ORDINARY_ROUTINE,mayProceed=::live)){
            CurrentOfficialResume.Outcome.ROUTED->NativeResumeEpisode.LegacyHandoff.RESOLVED
            CurrentOfficialResume.Outcome.NOT_SENT->NativeResumeEpisode.LegacyHandoff.NOT_SENT
            CurrentOfficialResume.Outcome.HELD->NativeResumeEpisode.LegacyHandoff.PENDING
        }
    }

    /** Real current authorization. No durable old UID, possible-owner count or prior MAX chooses this input.
     * Only an undisposed input edge or a genuinely live ad/watch is a conflicting operation. */
    internal suspend fun resumeCurrentOfficial(date:String,engine:AutomationEngine,entry:NativeResumeHandler.Entry,
        pass:ReserveDay.Pass?=null,alsoAudit:List<CurrentOfficialResume.Audit> = emptyList(),
        ingressCaps:Map<Cat,Int>?=null,frontier:CurrentOfficialResume.OwnedWatchFrontier?=null,
        mayProceed:()->Boolean={true}):CurrentOfficialResume.Outcome {
        val owner=CheckinRuntime.ownership.owner()?:return CurrentOfficialResume.Outcome.NOT_SENT
        val controller=AutoAccessibilityService.currentRunId
        val target=pass?.target?:date
        val reserve=pass!=null
        if(entry==NativeResumeHandler.Entry.OBSERVE_ONLY||reserve&&
            (pass?.manualUnit!=null||pass?.gridContinue!=null||pass?.run!=controller))return CurrentOfficialResume.Outcome.NOT_SENT
        val admissionRevision=Prefs.fixedRevision.get()
        val chosen=Prefs.loadBlocking(svc)
        val limits=if(!reserve)AutoAccessibilityService.nativeDirectLimits() else null
        val allowed=TravelSelectionPolicy.queue(TravelSelectionPolicy.categoryOrder,chosen)
            .filter{(!reserve||!it.longDistance)&&(limits==null||it in limits)&&(ingressCaps==null||it in ingressCaps)}
            .associateWith{c->minOf(chosen.kmOf(c)*1000,limits?.get(c)?:Int.MAX_VALUE,ingressCaps?.get(c)?:Int.MAX_VALUE)}
        if(allowed.isEmpty()||!Prefs.fixedLive(admissionRevision))return CurrentOfficialResume.Outcome.NOT_SENT
        val scope=CurrentOfficialResume.Scope(date,target,owner.run,
            if(reserve)CurrentOfficialResume.Rail.TOMORROW else CurrentOfficialResume.Rail.TODAY,true,allowed)
        val legacyActive=if(reserve)NativeResumeEpisode.activeLegacyInput(svc) else false
        val legacyFingerprint=runCatching{NativeResumeEpisode.pendingEdgeFingerprint(svc)}.getOrNull()
        val configured=TravelSelectionPolicy.queue(TravelSelectionPolicy.categoryOrder,chosen).associateWith{chosen.kmOf(it)*1000}
        val broad=(!reserve&&limits==null&&(ingressCaps==null||allowed==configured)&&
            AutoAccessibilityService.admitsGeneralNativeResume(date))
        fun nativePermission():Boolean {
            if(!Prefs.fixedLive(admissionRevision))return false
            val checked=TaskRecoveryJournal.nativeScopeBeforeResume(svc,scope)?.takeIf{scope.allowsCurrentCard(it,chosen)}
            return scope.permitsInitialNative(broad,checked)
        }
        fun canWatch()=mayProceed()&&!blocked()&&!AutoAccessibilityService.stopRequested&&
            (if(reserve)ReserveDay.active===pass&&ReserveDay.mayTap(TomorrowClock.nowMinute()) else
                ReserveDay.active==null&&AutoAccessibilityService.nativeTodayScopeDay()==date)&&
            allowed.isNotEmpty()
        fun live()=mayProceed()&&!blocked()&&!AutoAccessibilityService.stopRequested&&owner.run==controller&&
            TokyoDate.of()==date&&AutoAccessibilityService.currentRunId==controller&&active==null&&activeRow==null&&
            !LimitedVideoHold.active(svc,date)&&!RewardClaimPolicy.nativeRetained(svc,date)&&
            (if(reserve)ReserveDay.active===pass&&ReserveDay.live(target) else
                ReserveDay.active==null&&AutoAccessibilityService.nativeTodayScopeDay()==date)
        val native=NativeResumeHandler.Scope(entry,::live)
        fun originalLegacyClearedCurrentInput():Boolean {
            if(reserve&&!legacyActive&&!NativeResumeEpisode.activeLegacyInput(svc))return true
            if(!reserve){
                if(!NativeResumeEpisode.mayStillOwnVisiblePrompt(svc,date))return true
                val checked=TaskRecoveryJournal.nativeScopeBeforeResume(svc,scope)
                if(checked!=null&&NativeResumeEpisode.disjointKnownLegacyInput(svc,checked))return true
            }
            if(legacyFingerprint==null||runCatching{NativeResumeEpisode.pendingEdgeFingerprint(svc)}.getOrNull()!=legacyFingerprint)
                return false
            val scene=NativeResumeHandler.read(svc,native)?:return false
            return CurrentOfficialResume.legacyRenewed(CurrentOfficialResumeStore.read(svc),legacyFingerprint,date,
                CurrentResumeUiConflict.qualifiedNewPrompt(svc,scene))
        }
        fun nativeDailyConflict()=AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)||
            NativeDailySurface.unverifiedReceiptCopy(svc,ui)
        fun validInput()=live()&&canWatch()&&nativePermission()&&originalLegacyClearedCurrentInput()&&!nativeDailyConflict()
        fun inLedgerEdge()=nativePermission()&&originalLegacyClearedCurrentInput()&&!nativeDailyConflict()
        if(!validInput())return CurrentOfficialResume.Outcome.NOT_SENT
        val worker=CurrentNativeBoostWork(svc,ui,engine,::canWatch)
        val audit=NativeResumeEpisode.historicalAudit(svc)+alsoAudit
        val first=NativeResumeHandler.resumeCurrent(svc,ui,native,scope,worker,audit,beforeInput=::validInput,
            edgeProof=::inLedgerEdge,frontier=frontier)
        if(first!=CurrentOfficialResume.Outcome.HELD||!validInput())return first
        val immediate=NativeResumeHandler.read(svc,native)
        val late=if(immediate==null&&!reserve)worker.latePrompt(native,::validInput) else null
        val rebound=immediate?:late?.scene?:return first
        val reissue=worker.provenReissue(rebound)?:return first
        // One bounded, positively witnessed physical recovery. The new session still checks no-replay ordinal
        // proof and can perform no further recovery dispatch if the evidence did not materialize.
        val next=NativeResumeHandler.resumeCurrent(svc,ui,native,scope,
            CurrentNativeBoostWork(svc,ui,engine,::canWatch),audit,reissue,
            {validInput()&&(late==null||late.current())},
            {inLedgerEdge()&&(late==null||late.current())},frontier)
        return if(next==CurrentOfficialResume.Outcome.NOT_SENT)first else next
    }

    /** Routes a captured native interrupted-Boost prompt before the main routine can advance past STARTUP. */
    suspend fun resumeAtRoutineStartup(runId:String,date:String):Boolean {
        fun stop(e:ResumeGuardEvidence):Boolean {Logger.i("CHBOOST","run=$runId "+e.log(ResumeGuardEvidence.Route.STARTUP));return false}
        fun stop(reason:ResumeGuardEvidence.Reason)=stop(ResumeGuardEvidence(reason))
        if(ReserveDay.active!=null || AutoAccessibilityService.activeRoutineDay()!=date ||
            TokyoDate.of()!=date || blocked() || LimitedVideoHold.active(svc,date))return stop(ResumeGuardEvidence.Reason.SAFETY_OR_SCOPE)
        ui.refreshCache()
        if(officialResumePrompt()==null)return stop(ResumeGuardEvidence.Reason.NATIVE_BUTTON_UNVERIFIED)
        return resumeCurrentOfficial(date,AutomationEngine(svc,Prefs.loadBlocking(svc)),
            NativeResumeHandler.Entry.ORDINARY_ROUTINE)==CurrentOfficialResume.Outcome.ROUTED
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
        if(NativeResumeEpisode.hasPending(svc))return null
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
        val only = open.singleOrNull()
        // Today's ownership still blocks any reservation-bound tap. An unassigned tap only asks ANA to show its own panel.
        if (only == null || todayMayOwnResumePrompt() || UnassignedResumeBudget.used(svc,pass.runDay,only)>0) {
            Logger.i("CHBOOST", "run=$runId tomorrow_resume_resolving_anonymous candidates="+open.size)
            val row = openUnassignedResume(runId, date, open, restartedAfterAd) {
                openResumeRows(pass.runDay) + openResumeRows(date) + open
            } ?: if(pendingAdapter!=null)throw NativeResumeEpisode.PendingOutcome() else return null
            Logger.i("TOMORROW", "run=$runId resume_reserved key="+row.getString("key")+" resumed=true")
            try { boost(runId,date,row,adBudget,engine) }
            finally { active=null;activeRow=null }
            return ChallengeStore.find(svc,date,row.getString("key"))?:row
        }
        val row=only
        val ads=row.getJSONArray("ads");val last=ads.getJSONObject(ads.length()-1)
        evidence(runId,"tomorrow_resume_reserved_before",row.toString())
        try {
            val resumed=resumeOfficialInterruptedBoost(runId,date,row,last)
            Logger.i("TOMORROW","run=$runId resume_reserved key="+row.optString("key")+" resumed=$resumed")
            if(resumed){
                // Codex B18j (3): always through boost(): at 5/5 it skips the loop and writes BOOST_MAX_CONFIRMED + the Max finish;
                // below 5 it boosts on (and stops by itself at 23:23 like every reservation).
                val now=ChallengeStore.find(svc,date,row.getString("key"))?:row
                boost(runId,date,now,adBudget,engine)
            }
        } finally {
            active=null;activeRow=null
        }
        return ChallengeStore.find(svc,date,row.getString("key"))?:row
    }

    /** ANA may return the bound Boost offer directly after closing its SDK window, without an anonymous prompt. */
    suspend fun resumeVisibleReservation(engine:AutomationEngine,runId:String,pass:ReserveDay.Pass):JSONObject? {
        val date=pass.target
        fun live()=ReserveDay.active==pass&&ReserveDay.live(date)&&!reserveResumeClosed(date)&&
            !LimitedVideoHold.active(svc,pass.runDay)&&!AutoAccessibilityService.stopRequested&&!blocked()&&
            AccountSafety.authorize(svc,"visible_reservation_boost")
        ui.refreshCache()
        val next=ChallengeSignals.nextBoost(labels()) ?: return null
        if(!live()||ui.currentPackage()!=pkg||closeDriver.isAdSurface()||officialResumePrompt()!=null||
            next !in 1..5||nodes().none{ui.label(it).contains("動画を見て報酬をブースト")})return null
        val shown=ui.officialChallengeIdentity() ?: run {
            Logger.i("TOMORROW","run=$runId visible_reservation_official_identity_unavailable")
            return null
        }
        val boostCount=shown.boostCount?.takeIf{it in 0..4} ?: return null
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
        val ads=row.getJSONArray("ads")
        val ad=ads.getJSONObject(ads.length()-1)
        val confirmed=JoinedChallengeResumePolicy.confirmedOffer(row,ad)
        val table=ad.optJSONArray("boostSteps")?:confirmed?.let{ads.optJSONObject(0)?.optJSONArray("initialBoostSteps")}
        if(table==null||table.length()!=5||row.optInt("boost") !in 0..4)return null
        val steps=(0 until table.length()).map{table.getInt(it)}
        val settled=if(confirmed!=null){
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

    internal suspend fun run(runId: String, categories: List<Cat>, allCards: Boolean = false, adBudget: Int = 6, pilot: Boolean = false, settingsOverride:AppSettings?=null, reuseCompleted:Boolean=false,
            /** R5b review 9: only the full daily routine may submit a check-in found in front of a pending max journal. */
            allowLogin:Boolean=false,currentHandoff:CurrentOfficialResume.ListReturn?=null,verifiedAdsHandback:(()->Boolean)?=null,
        witnessedMenuEmpty:(()->Unit)?=null): RoutineStepResult {
        val date = AutoAccessibilityService.nativeTodayScopeDay()?:TokyoDate.of()
        val menuMode=allCards&&AutoAccessibilityService.nativeTodayScopeDay()==date
        if(TokyoDate.of()!=date)return RoutineStepResult("BLOCKED","手机日期已变化",false)
        val admissionRevision=Prefs.fixedRevision.get()
        val admittedPrefs=Prefs.loadBlocking(svc)
        val settings = settingsOverride ?: admittedPrefs
        val engine = AutomationEngine(svc, settings,verifiedAdsHandback)
        val overlay = OverlayKeeper(svc)
        val attemptedKeys=mutableSetOf<String>()
        val todayCardInputs=if(menuMode)TodayCardInputs() else null
        val independentlyEmpty=mutableMapOf<Cat,TaskRecoveryJournal.EmptyColumn>()
        val menuRead=mutableMapOf<Cat,TodayMenuProof.Result>()
        val menuObservationSession=svc.resumeObservationSession
        val direct=AutoAccessibilityService.nativeDirectLimits()
        val actualIngress=TravelSelectionPolicy.queue(categories,settings).filter{direct==null||it in direct}
            .associateWith{minOf(settings.kmOf(it)*1000,direct?.get(it)?:Int.MAX_VALUE)}
        val admissionFits=actualIngress.all{(cat,cap)->admittedPrefs.catOn(cat)&&cap in 1..(admittedPrefs.kmOf(cat)*1000)}
        if(menuMode&&admissionFits&&Prefs.fixedLive(admissionRevision))actualIngress.forEach{(cat,cap)->
            ChallengeScanStore.rememberTodayMenu(TodayMenuProof.Result(TodayMenuProof.Scope(date,cat,cap),
                TodayMenuProof.State.UNKNOWN),admissionRevision,svc,menuObservationSession)
        }
        suspend fun currentMenuAnchor()=menuMode&&CurrentResumeUiConflict.stableTodayTravelAnchor(svc,date,verifiedAdsHandback)
        val actualClear=currentMenuAnchor()
        if(!actualClear&&officialResumePrompt()==null&&!CurrentResumeUiConflict.possibleIndependent(svc,date))
            return NativeResumeEpisode.hold()
        fun sameHandbackAdmission()=RebasedColumnSweep.frozenScopeValid(admissionRevision,Prefs.fixedRevision.get(),admissionFits)&&
            Prefs.fixedLive(admissionRevision)
        activeTravelIngress=actualIngress
        var queueHandoff=currentHandoff
        var auditBlockers:Map<String,String>?=null
        var auditMax:RetiredMaxWitness?=null
        var measuredQueueStoreToken:String?=null
        fun canUseAuditFence():Boolean {
            if(queueHandoff==null||measuredQueueStoreToken==null)return false
            val scope=CurrentOfficialResume.Scope(date,date,AutoAccessibilityService.currentRunId,
                CurrentOfficialResume.Rail.TODAY,true,actualIngress)
            return CurrentOfficialResumeStore.measuredQueueToken(svc,scope)==measuredQueueStoreToken
        }
        fun realCurrentMenu():Boolean {
            if(!menuMode||!sameHandbackAdmission()||active!=null||activeRow!=null)return false
            val w=FocusedOwnedWindow.window(svc,pkg)?:return false
            return CurrentResumeUiConflict.unobstructedList(svc,date,w)
        }
        fun challengeBlocks():Boolean {
            if(realCurrentMenu())return false
            if(!canUseAuditFence())return ChallengeStore.blocksIndependentNavigation(svc,date)
            val audited=auditBlockers?:return true
            return !CurrentOfficialResume.unchangedAudit(ChallengeStore.navigationBlockers(svc,date),audited)
        }
        fun maxBlocks():Boolean {
            if(realCurrentMenu())return false
            val current=MaxBoostCompletionStore.pending(svc,date,readOnly=true)?:return false
            if(!canUseAuditFence())return true
            return auditMax?.let{it.binding==current&&MaxBoostCompletionStore.retiredWitness(svc,current)==it}!=true
        }
        suspend fun receiveCurrentList():Boolean {
            val controller=AutoAccessibilityService.currentRunId
            val own=CurrentOfficialResume.Scope(date,date,controller,CurrentOfficialResume.Rail.TODAY,true,actualIngress)
            if(!sameHandbackAdmission())return false
            val owner=CheckinRuntime.ownership.owner()?.takeIf{it.app=="ANA"&&it.run==controller}?:return false
            val token=CurrentOfficialResumeStore.measuredQueueToken(svc,own)?:return false
            val returned=CurrentOfficialResumeStore.lastMeasuredList(svc,controller,date,date)?:return false
            val after=System.currentTimeMillis()
            val legacy=if(menuMode)null else NativeResumeEpisode.pendingEdgeFingerprint(svc)
            if(returned.cat !in categories||!engine.acceptCurrentOfficialList(returned){
                    !AutoAccessibilityService.stopRequested&&!blocked()&&TokyoDate.of()==date&&sameHandbackAdmission()&&
                        CheckinRuntime.ownership.owner()==owner
                })return false
            if(CurrentOfficialResumeStore.measuredQueueToken(svc,own)!=token||
                CurrentOfficialResumeStore.lastMeasuredList(svc,controller,date,date)!=returned||
                !menuMode&&NativeResumeEpisode.pendingEdgeFingerprint(svc)!=legacy)return false
            if(measuredQueueStoreToken!=token){
                val closed=closedForHandback
                val state=CurrentOfficialResumeStore.read(svc)?:return false
                val active=state.optJSONObject("active")?.takeIf{it.optString("token")==token}?:return false
                val previous=currentTravelQueue?.takeIf{it.scope==own&&it.owner==owner&&it.oldResumeEdge==legacy&&
                    it.session==measuredQueueStoreToken}
                val seed=closed?.let{r->
                    val ack=r.ack
                    val edge=ack.challenge
                    if(edge!=null&&CurrentOfficialResume.realIncidentId(active)==ack.key&&
                        ack.scope.token==owner&&ack.scope.day==date&&ack.scope.target==date&&edge.category==returned.cat&&
                        (if(active.optBoolean("navigationOnly"))TaskRecoveryJournal.hasLiveNormalReopen(svc,ack)
                            else TaskRecoveryJournal.hasLiveMeasuredReturn(svc,ack,token)))
                        TaskRecoveryJournal.RecoveredWatch(token,ack.key,edge,r.raw)
                    else null
                }
                val recovered=TaskRecoveryJournal.rebaseRecoveredWatches(own,state,token,previous?.session,
                    previous?.recoveredWatches.orEmpty(),seed,
                    row={key->ReliableLedger.existingDayReviewRow(svc,date,key)},
                    fault={key->ReliableLedger.readForDisplay(svc,TaskRecoveryJournal.AREA,date,key)?.let(::JSONObject)})
                // An earlier runtime-certified row whose bytes change must not inherit a generic historical exemption.
                fun retired(row:JSONObject):Boolean {
                    val key=row.optString("key")
                    if(key in previous?.recoveredWatches.orEmpty()||key==closed?.ack?.challenge?.key)
                        return recovered[key]?.raw==row.toString()
                    return CurrentOfficialResume.retiredOnMeasuredList(row,controller,runId,after)
                }
                val saved=if(menuMode&&realCurrentMenu())
                    runCatching{ReliableLedger.challengesForDisplay(svc,date)}.getOrElse{JSONArray()}
                else ReliableLedger.challengesForDisplay(svc,date)
                val newAudit=(0 until saved.length()).map(saved::getJSONObject).filter(::retired)
                    .associate{it.optString("key") to it.toString()}
                val newAuditMax=if(menuMode)null else MaxBoostCompletionStore.pending(svc,date,readOnly=true)?.let{v->
                    ChallengeStore.find(svc,date,v.key)?.takeIf(::retired)?.let{
                        MaxBoostCompletionStore.retiredWitness(svc,v)
                    }
                }
                val candidate=CurrentTravelQueueProof(own,token,owner,newAudit,newAuditMax,legacy,recovered,verifiedToday=menuMode)
                if(!candidate.live(svc))return false
                auditBlockers=newAudit
                auditMax=newAuditMax
                currentTravelQueue=candidate
                measuredQueueStoreToken=token
            }
            queueHandoff=returned
            return currentTravelQueue?.live(svc)==true&&!challengeBlocks()&&!maxBlocks()
        }
        val previousJournal=if(menuMode)null else ReliableLedger.read(svc,"acquisition",date,"last_run"){null}?.let{JSONObject(it)}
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
            if(!menuMode)ReliableLedger.put(svc,"acquisition",date,"last_run",JSONObject().put("date",date).put("runId",runId).put("outcomes",outcomes).toString())
            Logger.i("ACQUIRE","run=$runId key=${card.key} result=$outcome reason=${reason.take(160)}")
        }
        fun live()=!AutoAccessibilityService.stopRequested&&!blocked()&&TokyoDate.of()==date&&
            (!menuMode||AutoAccessibilityService.instance===svc&&svc.resumeObservationSession==menuObservationSession)
        suspend fun independentPage():Boolean {
            ui.refreshCache()
            if(!live())return false
            if(menuMode&&active==null&&activeRow==null&&currentMenuAnchor())
                return live()&&AccountSafety.authorize(svc,"acquisition_continue")
            if(!cleanIsolationPage()||MaxBoostCoordinator.visible(svc)||
                !AccountSafety.authorize(svc,"acquisition_continue"))return false
            if(menuMode&&active==null&&activeRow==null){
                val window=FocusedOwnedWindow.window(svc,pkg)
                if(window!=null&&CurrentResumeUiConflict.unobstructedList(svc,date,window))return true
            }
            if(maxBlocks())return false
            if(queueHandoff!=null){
                val window=FocusedOwnedWindow.window(svc,pkg)?:return false
                return !challengeBlocks()&&CurrentResumeUiConflict.unobstructedList(svc,date,window)
            }
            val ids=nodes().mapNotNull{it.viewIdResourceName?.substringAfterLast('/')}.toSet()
            if(HomeNavigationPolicy.nativeDetail(ui.currentPackage(),labels(),ids)){
                val close=byId("close")?:return false
                if(!tap(close))return false
                delay(900);ui.refreshCache()
            }
            return live()&&cleanIsolationPage()&&
                (currentMenuAnchor()||!challengeBlocks())
        }
        try {
            check(ReserveDay.active==null){"tomorrow_reserve_pass_active"}
            /* No multi-hour wake hold: native readiness and active UI ownership remain bounded. */
            overlay.show()
            if(queueHandoff==null){
                val readiness=DeviceReady.ensure(svc,runId)
                check(readiness.ready){readiness.reason}
            }else if(!receiveCurrentList())return NativeResumeEpisode.hold()
            check(AccountSafety.authorize(svc,"challenge_start")){"account_safety_human_required"}
            check(!blocked()) { "accessibility_or_keyguard" }
            if(AutoAccessibilityService.nativeTodayScopeDay()==date&&officialResumePrompt()!=null){
                if(resumeCurrentOfficial(date,engine,NativeResumeHandler.Entry.ORDINARY_ROUTINE,ingressCaps=actualIngress)!=CurrentOfficialResume.Outcome.ROUTED||
                    !receiveCurrentList())return NativeResumeEpisode.hold()
            }
            var pending=emptyList<JSONObject>()
            val nativeClear=currentMenuAnchor()
            try {
            if(!nativeClear&&queueHandoff==null&&TaskRecoveryJournal.adoptAfterMeasuredReturn(svc,engine,actualIngress,::live)&&!receiveCurrentList())return NativeResumeEpisode.hold()
            if(!nativeClear&&queueHandoff==null)try{MaxBoostCoordinator.recover(svc,engine,runId,date,allowLogin)}catch(t:MaxBoostCompletionFailure){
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
            // A pending ad from a killed process cannot be repeated or inferred successful.
            var prior = if(nativeClear)JSONArray() else ChallengeStore.rows(svc, date)
            val unresolved=(0 until prior.length()).map{prior.getJSONObject(it)}.filter{
                (it.optString("state") in setOf("AD_OPENING","UNCONFIRMED","JOINED")||ChallengeStore.navigationBlockingAd(it))&&!PendingInitialJoinStore.isolated(it,date)&&!ReserveDay.handedOver(it)}
            if(queueHandoff==null&&unresolved.isNotEmpty()){
                check(ui.currentPackage()==pkg||AdTaskReturn.restoreOrRelaunchIfGone(svc,date,runId)){"original_ana_task_unavailable"}
                val pageUntil=android.os.SystemClock.elapsedRealtime()+8_000
                while(!cleanIsolationPage()&&live()&&android.os.SystemClock.elapsedRealtime()<pageUntil){delay(250);ui.refreshCache()}
                isolateSubmittedUnknowns(engine,runId,date,unresolved.filter{
                    ChallengeStore.navigationBlockingAd(it)&&!NativeResumeEpisode.historicalTail(svc,date,it)
                })
                prior=ChallengeStore.rows(svc,date)
            }
            pending = (0 until prior.length()).map { prior.getJSONObject(it) }
                .filter { it.optString("state") in setOf("AD_OPENING", "UNCONFIRMED", "JOINED")||ChallengeStore.navigationBlockingAd(it) }
                .filterNot{PendingInitialJoinStore.isolated(it,date)||ReserveDay.handedOver(it)}.filter { row->TravelSelection.enabled(svc,Cat.ofName(row.optString("cat"))!!) || row.optString("state") in setOf("AD_OPENING","UNCONFIRMED") }
            // Codex review A5: a card held aside in this process holds only itself; it is never re-entered here today.
            val recoverablePending=pending.filter{queueHandoff==null&&(ChallengeStore.navigationBlockingAd(it)||!cleanIsolationPage())}
                .filterNot{ResumeSetAsideMemory.has(date,it.optString("key"))||NativeResumeEpisode.historicalTail(svc,date,it)}
            ui.refreshCache()
            val openToday = if (officialResumePrompt() == null) emptyList() else openResumeRows(date)
            val shouldResolveOwner = openToday.size > 1 || openToday.singleOrNull()?.let {
                UnassignedResumeBudget.used(svc,date,it) > 0 || ChallengeRecoveryPolicy.setAsideForSharedPrompt(it)
            } == true
            if (shouldResolveOwner) {
                val deferred = openToday.filter(ChallengeRecoveryPolicy::setAsideForSharedPrompt)
                val candidates = (recoverablePending + deferred).distinctBy { it.getString("key") }.filter {
                    eligibleForSharedResume(it) && it.optBoolean("joined") && it.optInt("boost") in 0..4
                }
                val owner=CheckinRuntime.ownership.owner()
                val controller=AutoAccessibilityService.currentRunId
                fun originalLive()=owner!=null&&owner.app=="ANA"&&owner.run==controller&&
                    controller==AutoAccessibilityService.currentRunId&&CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())&&
                    live()&&ReserveDay.active==null&&AccountSafetyStore.pending(svc)==null&&!LimitedVideoHold.active(svc,date)
                if(AutoAccessibilityService.nativeTodayScopeDay()==date){
                    if(resumeCurrentOfficial(date,engine,NativeResumeHandler.Entry.ORDINARY_ROUTINE,ingressCaps=actualIngress)!=CurrentOfficialResume.Outcome.ROUTED||
                    !receiveCurrentList())return NativeResumeEpisode.hold()
                }else{
                val row = openUnassignedResume(runId,date,candidates,diagnostic=ResumeGuardEvidence.Route.SHARED_CHALLENGES) { openResumeRows(date) + candidates }
                    ?: if(pendingAdapter!=null)throw NativeResumeEpisode.PendingOutcome() else error("shared_resume_prompt_owner_unproven")
                // This branch is scoped only after the existing resolver returns a positively bound native panel.
                val completed=try{
                    if(!originalLive()||pendingAdapter==null)return NativeResumeEpisode.hold()
                    // boost pins the exact live adapter token, not an old persisted NO_GAIN history entry.
                    boost(runId,date,row,adBudget,engine,sharedLive=::originalLive)
                    pendingAdapter==null
                }catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(e:Exception){
                    Logger.w("CHBOOST","run=$runId shared_original_completion_unverified "+e.javaClass.simpleName)
                    false
                }
                if(!completed)return SharedChallengeContinuation.hold()
                Logger.i("CHBOOST","run=$runId shared_original_max_routed=true")
                }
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
                val currentVisible=officialResumePrompt()!=null
                if(currentVisible&&AutoAccessibilityService.nativeTodayScopeDay()==date){
                    if(resumeCurrentOfficial(date,engine,NativeResumeHandler.Entry.KNOWN_CHALLENGE,ingressCaps=actualIngress)!=CurrentOfficialResume.Outcome.ROUTED||
                        !receiveCurrentList())return NativeResumeEpisode.hold()
                    // The newly routed current native card isn't settlement of the original retained row.
                    // Continue into scanning; never drive its old watch immediately below.
                }else{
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
                            } else when(ChallengeRecoveryPolicy.joinedPromptAction(resumeOthersOpen(date,row.getString("key")),boundNativeIdentity(row),used)){
                                JoinedPromptAction.SET_ASIDE->{evidence(runId,"known_joined_prompt_set_aside_no_tap",row.toString());setAside=true}
                                JoinedPromptAction.RESUME_BOUND->if(ResumeQuota.needsRestart(ledgerRow)){
                                    // 02:30 rule: ANA is restarted between two taps, proved on the account across entries and
                                    // runs; this run restarts and only waits, a later entry over this card's own detail may tap.
                                    check(!AutoAccessibilityService.stopRequested&&!blocked()&&ReserveDay.live(date)){"official_resume_stopped"}
                                    val restarted=restartAnaForResume(runId,date,task=TaskRecoveryJournal.challengeTask(row,last,currentTaskOpen))&&
                                        markResumeRestarted(date,row,used)
                                    evidence(runId,"known_joined_resume_restart_between_taps","restarted=$restarted "+row.toString());setAside=true
                                }else{
                                    // Counted before the tap (ownership, limit, restart and stop inside the transaction): a kill
                                    // between the two only uses the count.
                                    var ordinal=0
                                    if(!markJoinedResume(date,row,used){cur->
                                            if(resumeOthersOpen(date,row.getString("key"))||UnassignedResumeBudget.used(svc,TokyoDate.of(),cur)>0)return@markJoinedResume false
                                            ordinal=ResumeQuota.consume(cur,used,AutoAccessibilityService.stopRequested)?:return@markJoinedResume false
                                            cur.put("joinedPromptResumeRequests",cur.optInt("joinedPromptResumeRequests")+1)
                                                .put("joinedPromptResumeAt",System.currentTimeMillis()).put("joinedPromptResumeRunId",runId);true}){
                                        evidence(runId,"known_joined_resume_count_not_recorded",row.toString());setAside=true
                                    }else{
                                        val resume = nodes().singleOrNull { it.viewIdResourceName == "android:id/button1" && ui.label(it) == "再開する" }
                                        // Round 4–A5: a counted tap whose button is gone, or that did not go out, holds only this card;
                                        // a sent tap is recorded by its ordinal on the account.
                                        val scope=NativeResumeHandler.Scope(NativeResumeHandler.Entry.KNOWN_CHALLENGE){
                                            live()&&NativeDailyLaunchRecovery.awakeUnlocked(svc)&&
                                                AccountSafetyStore.pending(svc)==null
                                        }
                                        val scene=resume?.let{NativeResumeHandler.prepare(svc,ui,scope,it.windowId)}
                                        val dispatched=scene?.let{p->NativeResumeHandler.startAdapter(svc,ui,scope,p,date){scope.live()}}
                                        val sent=dispatched?.let(::trackAdapter)==NativeResumeHandler.Dispatch.SENT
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
                        if(joinedTapped){
                            val one=ui.officialChallengeIdentity()?:throw NativeResumeEpisode.PendingOutcome()
                            if(one.boostCount!=row.optInt("boost")||!valid())throw NativeResumeEpisode.PendingOutcome()
                            delay(1500)
                            if(!live()||!valid()||ui.officialChallengeIdentity()!=one)throw NativeResumeEpisode.PendingOutcome()
                            bindAdapter(row,last,one)
                        }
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
                        try{resumeFromKnownError(date,row,last,engine)}
                        catch(_:CurrentOfficialResume.RoutedCurrentWork){setAside=true}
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
                    if(setAside&&pendingAdapter!=null)throw NativeResumeEpisode.PendingOutcome()
                    if(!setAside)boost(runId, date, row, adBudget,engine)
                }
                }
                prior = ChallengeStore.rows(svc, date)
            }
            if(queueHandoff==null&&pending.isEmpty()&&(0 until prior.length()).any{PendingInitialJoinStore.isolated(prior.getJSONObject(it),date)}){
                // A retry can start from the launcher or another app, e.g. right after a check-in.
                if(ui.currentPackage()!=pkg)ui.launchApp(pkg)
                val pageUntil=android.os.SystemClock.elapsedRealtime()+8_000
                while(!cleanIsolationPage()&&live()&&android.os.SystemClock.elapsedRealtime()<pageUntil){delay(250);ui.refreshCache()}
                check(cleanIsolationPage()&&AccountSafety.authorize(svc,"isolated_initial_navigation")){
                    "isolated_initial_requires_clean_native_window"}
            }
            if(queueHandoff==null&&!nativeClear){
                check(!ChallengeStore.blocksIndependentNavigation(svc,date)){"unconfirmed_challenge_requires_evidence_review"}
                leaveLeftoverBudgetPrompt(runId,date)
            }else if(queueHandoff!=null&&!receiveCurrentList())return NativeResumeEpisode.hold()
            }catch(_:CurrentOfficialResume.RoutedCurrentWork){
                // A watch in the pending-onramp can physically return to the verified list too.
                // Discard the rest of the old pending/recovery loop; do not run another earlier UI action.
                if(!allCards||!receiveCurrentList())return NativeResumeEpisode.hold()
            }
            Evidence.write(svc,"challenge_"+runId+"_settings.json",settings.toJson())
            var partial=pending.isNotEmpty()||closedForHandback!=null
            val seenInPlans=mutableSetOf<String>()
            /** Per card/column: what this run leaves unfinished or 待核实 (12/06 acceptance ③), shown in the summary. */
            val pendingLines=mutableListOf<String>()
            /** Keys already listed as 待核实 by this run's column re-checks (never listed twice). */
            val listedPending=mutableSetOf<String>()
            val admittedOrder=queueHandoff?.let{listOf(it.cat)+categories.filter{cat->cat!=it.cat}}?:categories
            val late=RebasedColumnSweep.LateReturn<RebasedColumnSweep.Route<CurrentOfficialResume.ListReturn>>()
            var isolatedColumn=false
            fun clearWorker()=try{
                !ChallengeStore.workerBlocked(ChallengeStore.navigationBlockers(svc,date,readOnly=true),runId)
            }catch(e:kotlinx.coroutines.CancellationException){throw e}
             catch(_:RuntimeException){false}
            var nextColumns=admittedOrder
            var latePinned:RebasedColumnSweep.Route<CurrentOfficialResume.ListReturn>?=null
            while(true){
            for(cat in nextColumns){
                if(!TravelSelection.enabled(svc,cat)){TravelSelection.audit(svc,date,runId,cat);continue}
                if(!live())break
                // Re-evaluate after existing pending recovery; no fresh-list claim for a reused scope.
                val reusedState=if(!menuMode&&reuseCompleted&&queueHandoff==null)ChallengeScanStore.resumeState(svc,date,cat,settings.kmOf(cat)) else null
                if(!menuMode&&reuseCompleted&&RoutinePolicy.reuseChallenges(TokyoDate.of()==date,settings.dayToday&&!settings.dayTomorrow,reusedState!=null,
                    ChallengeStore.blocksIndependentNavigation(svc,date)||MaxBoostCoordinator.hasPending(svc,date)||MaxBoostCoordinator.visible(svc))){
                    partial=partial||reusedState=="PARTIALLY_COMPLETED"
                    Logger.i("ROUTINERESUME","run=$runId category=$cat skip_reused_category_ui=true after_pending_review=true state=$reusedState")
                    continue
                }
                var eligible=0;var categoryIssues=0;var scanned=false
                var sweep:ColumnSweepResult?=null
                var pilotResult:RoutineStepResult?=null
                try{
                    val menuScope=TodayMenuProof.Scope(date,cat,actualIngress[cat]?:0)
                    if(menuMode){
                        val start=TodayMenuProof.Result(menuScope,TodayMenuProof.State.UNKNOWN)
                        menuRead[cat]=start
                        ChallengeScanStore.rememberTodayMenu(start,admissionRevision,svc,menuObservationSession)
                    }
                    else {
                        ChallengeScanStore.record(svc,date,cat,settings.kmOf(cat),runId,ChallengeScanStatus.SCANNING)
                        ChallengeStore.setCoverage(svc,date,cat,0)
                    }
                    fun thisRoute():RebasedColumnSweep.Route<CurrentOfficialResume.ListReturn>? =
                        RebasedColumnSweep.routeFor(measuredQueueStoreToken,latePinned,queueHandoff){it.cat==cat}
                    val initialRoute=thisRoute()
                    if((latePinned?.takeIf{it.token==measuredQueueStoreToken}?.list?.cat==cat||queueHandoff?.cat==cat)&&
                        initialRoute==null)return NativeResumeEpisode.hold()
                    var categoryEpoch=navigationEpoch
                    // 12/06 user acceptance + Codex review D: the shared ColumnSweepRunner (the acceptance tests run the same one):
                    // complete joinable snapshot → process → complete re-scan until nothing actionable remains. Local records
                    // never gate the column; ANA's joinable list does. Pilot (!allCards) keeps one card of one snapshot.
                    var lastPlan=emptyList<ChallengeCard>()
                    var todayOpenStop:RoutineStepResult?=null
                    var completeCurrentQueueScan=false
                    var scopedEmpty:TaskRecoveryJournal.EmptyColumn?=null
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
                    engine.onUnplaced=if(menuMode)null else {t->provisionalUnplaced(t)}
                    sweep=RebasedColumnSweep.run(allCards,initialRoute,fresh={
                        if(!receiveCurrentList())null else {
                            if(latePinned?.token!=measuredQueueStoreToken)latePinned=null
                            thisRoute()
                        }
                    }){route->
                    val returning=route?.list
                    val viewKeys=mutableMapOf<String,String>()
                    fun planKey(card:ChallengeCard)=viewKeys[card.key]?:card.key
                    if(route!=null){
                        if(!engine.acceptCurrentOfficialList(route.list){live()&&sameHandbackAdmission()&&
                                currentTravelQueue?.let{it.session==route.token&&it.live(svc)}==true})
                            throw NativeResumeEpisode.PendingOutcome()
                    }else check(engine.prepareFilteredCategory(cat,allowLoginSubmission=false)){"category_filter_unreachable_"+cat}
                    // Only the current plan/position may certify coverage. Keep real attempts/ledger, never reuse its old candidates.
                    scanned=false
                    lastPlan=emptyList()
                    provisional.clear()
                    completeCurrentQueueScan=returning==null
                    scopedEmpty=null
                    categoryEpoch=navigationEpoch
                    ColumnSweepRunner<ChallengeCard>(::planKey).run(allCards,attemptedKeys,
                        scan={
                            val cap=actualIngress[cat]?:0
                            // After the read-only detail returns, a compact list can contain a newly visible
                            // eligible item; do not require a whole top scan before that genuine positive.
                            val viewportSession=route?.token?:measuredQueueStoreToken?.takeIf{currentTravelQueue?.live(svc)==true}
                            fun scopedLive()=live()&&(viewportSession==null||sameHandbackAdmission()&&
                                currentTravelQueue?.let{it.session==viewportSession&&it.live(svc)}==true)
                            suspend fun currentViewport()=if(viewportSession!=null){
                                engine.visibleHandedBackCards(cat,cap,::scopedLive,menu=menuMode).filter{c->
                                    if(menuMode)return@filter c.key !in attemptedKeys
                                    val existing=ReliableLedger.existingDayReviewRow(svc,date,c.key)?.toString()
                                    val probe="CURRENT_NATIVE_INSPECT:"+viewportSession+":"+c.key
                                    when(CurrentOfficialResume.visibleNext(c.key in attemptedKeys,existing,
                                        auditBlockers?.get(c.key),probe in attemptedKeys)){
                                        CurrentOfficialResume.VisibleNext.UNTOUCHED->true
                                        CurrentOfficialResume.VisibleNext.INSPECT_ONLY->{viewKeys[c.key]=probe;true}
                                        null->false
                                    }
                                }
                            }else emptyList()
                            val visible=currentViewport()
                            if(menuMode)menuRead[cat]=TodayMenuProof.Result(menuScope,TodayMenuProof.State.UNKNOWN)
                            val s=if(visible.isNotEmpty()){
                                completeCurrentQueueScan=false
                                scopedEmpty=null
                                ColumnScan(visible)
                            }else{
                                val epoch=TaskRecoveryJournal.queueEpoch(svc)
                                val started=System.currentTimeMillis()
                                val scannedScope=if(menuMode&&returning==null&&epoch==null)
                                    try{engine.scanHandedBackColumn(cat,cap,::scopedLive,menu=true)}
                                    catch(e:kotlinx.coroutines.CancellationException){throw e}
                                    catch(_:IllegalStateException){null}
                                else if(returning!=null||epoch!=null)engine.scanHandedBackColumn(cat,cap,::scopedLive,menu=menuMode)
                                else null
                                val whole=scannedScope?.result?:engine.scanFilteredColumn(cat,cap)
                                if(menuMode){
                                    val end=scannedScope?.terminal
                                    val empty=end!=null&&whole.cards.isEmpty()&&scopedLive()&&
                                        engine.confirmScannedEmpty(end,cat,cap,::scopedLive,menu=true)
                                    menuRead[cat]=TodayMenuProof.decide(menuScope,whole,
                                        end!=null&&scannedScope?.continuous==true,scannedScope?.freshBusinessDay==true,
                                        scopedLive()&&sameHandbackAdmission(),empty)
                                }
                                completeCurrentQueueScan=true
                                scopedEmpty=null
                                if(!menuMode&&epoch!=null&&scannedScope!=null&&whole.cards.isEmpty()&&whole.unclear.isEmpty()){
                                    val terminal=scannedScope.terminal
                                    if(terminal!=null&&terminal.revision==admissionRevision&&
                                        engine.confirmScannedEmpty(terminal,cat,cap,::scopedLive)&&TaskRecoveryJournal.queueEpoch(svc)==epoch){
                                        // A real native selection must name every column used to conclude no-next.
                                        // If its accessibility role is opaque, leave absence unverified but do not
                                        // block a later separately verified, currently visible next task.
                                        engine.certifyEmptyTailSelector(terminal,live=::scopedLive)?.let{actual->
                                            scopedEmpty=TaskRecoveryJournal.EmptyColumn(epoch,cat,cap,started,System.currentTimeMillis(),actual)
                                        }
                                        whole
                                    }else{
                                        completeCurrentQueueScan=false
                                        val fresh=currentViewport()
                                        if(fresh.isEmpty())throw NativeResumeEpisode.PendingOutcome()
                                        ColumnScan(fresh)
                                    }
                                }else whole
                            }
                            scanned=true;lastPlan=s.cards;seenInPlans.addAll(s.cards.map{it.key})
                            s
                        },
                        mayRetry={c->c.key !in viewKeys&&(menuMode||currentTravelQueue==null||ChallengeStore.find(svc,date,c.key).let{r->
                            val proof=r?.let{OrdinaryCardOpen.verifiedRejoin(it,date,c)}
                            (r==null||(r.optJSONArray("ads")?.length()?:0)==0||proof!=null)&&
                                TaskRecoveryJournal.mayOpenNewCard(svc,date,c,ordinary=false,rejoin=proof)
                        })},
                        exempt={c->!menuMode&&currentTravelQueue!=null&&ChallengeStore.find(svc,date,c.key)?.let{ReserveDay.handedOver(it)}==true},
                        live={live()},
                        todayCardInputs=todayCardInputs,
                        process=process@{card->
                            var actualKey:String?=null
                            var rejoin:OrdinaryCardOpen.Rejoin?=null
                            var examineSameTitle:JSONObject?=null
                            var enteredCardPath=false
                            var enteredLegacyTry=false
                            val inputOwner=CheckinRuntime.ownership.owner()
                            val foreign=svc.anaForeignWindowSequence.get()
                            val risk=AccountSafetyStore.changeSerial
                            fun observedRow(key:String):JSONObject?=if(menuMode){
                                runCatching{ReliableLedger.existingDayReviewRow(svc,date,key)}.getOrNull()
                            } else ChallengeStore.find(svc,date,key)
                            fun ordinaryList()=queueHandoff==null&&currentTravelQueue==null&&
                                pendingAdapter==null&&active==null&&activeRow==null
                            fun liveList()=live()&&sameHandbackAdmission()&&
                                (queueHandoff==null||currentTravelQueue?.live(svc)==true)
                            suspend fun reopenSafeList():Boolean {
                                return try{liveList()&&engine.observeSharedCategoryStamp(cat,date,::liveList,menu=true)!=null}
                                catch(e:kotlinx.coroutines.CancellationException){throw e}
                                catch(_:RuntimeException){false}
                            }
                            try{
                                val latestScope=Prefs.loadBlocking(svc)
                                if(!latestScope.catOn(cat)||!TodayMenuProof.inEffectiveRange(actualIngress[cat],
                                        latestScope.kmOf(cat)*1000,card.meters))return@process cardScopeStopped(todayCardInputs!=null)
                                if(queueHandoff!=null){
                                    if(!sameHandbackAdmission()||challengeBlocks()||maxBlocks()||!cleanIsolationPage())
                                        throw NativeResumeEpisode.PendingOutcome()
                                    val current=Prefs.loadBlocking(svc)
                                    val exact=card.meters?.let{m->m>0&&m<=(actualIngress[cat]?:0)&&m<=current.kmOf(cat)*1000}==true
                                    if(!current.catOn(cat)||!exact)return@process cardScopeStopped(todayCardInputs!=null)
                                }
                                val existing=if(!menuMode&&currentTravelQueue!=null)ChallengeStore.find(svc,date,card.key) else null
                                // R5b review 2: last evening's reservation of this same card is history: never re-joined, never a category issue.
                                if(existing!=null&&ReserveDay.handedOver(existing)){record(card,"SKIPPED","reserved_last_evening_no_dispatch");return@process CardStep.NEXT}
                                if(canonicalViewChanged(card.key in viewKeys,existing,auditBlockers?.get(card.key))){
                                    // The pending read-only candidate is no longer the unchanged archived proof.
                                    throw NativeResumeEpisode.PendingOutcome()
                                }
                                if(existing?.optJSONArray("ads")?.length()?.let{it>0}==true){
                                    // The card is in this fresh 参加可能 list; the user allows one re-join when 参加中 also proved it absent.
                                    if(currentTravelQueue?.live(svc)==true&&auditBlockers?.get(card.key)==existing.toString()){
                                        examineSameTitle=existing
                                    }else if(card.key !in viewKeys&&OrdinaryCardOpen.verifiedRejoin(existing,date,card).also{rejoin=it}!=null){
                                        Logger.i("ACQUIRE","run=$runId key=${card.key} rejoin_evidence_ready_not_consumed")
                                    }else{
                                        // A joinable-list inconsistency never grants permission to overwrite/replay an ad.
                                        // allCards: the final re-scan keeps it 待核实; it does not mark the whole run by itself.
                                        categoryIssues++;if(!allCards)partial=true;record(card,"UNCERTAIN","recorded_attempt_kept_no_rejoin");return@process CardStep.NEXT
                                    }
                                }
                                if(currentTravelQueue!=null)record(card,"INSPECTING") else runCatching{record(card,"INSPECTING")}
                                actualKey=if(!menuMode&&examineSameTitle==null)card.key else null
                                enteredLegacyTry=true
                                if(categoryEpoch!=navigationEpoch){
                                    if(returning!=null){
                                        val latestList=engine.measureCurrentOfficialList(setOf(cat),date,live=::live)
                                            ?:throw NativeResumeEpisode.PendingOutcome()
                                        if(!engine.acceptCurrentOfficialList(latestList,live=::live))throw NativeResumeEpisode.PendingOutcome()
                                    }else check(engine.prepareFilteredCategory(cat,allowLoginSubmission=false)){
                                        "category_filter_after_sdk_recovery_unreachable_"+cat}
                                    categoryEpoch=navigationEpoch
                                }
                                if(processChallenge(engine,runId,date,card,adBudget,pilot,rejoin,examineSameTitle,
                                        proofDrivenOpen=todayCardInputs!=null,beforeCardPath={enteredCardPath=true}){actualKey=it}){
                                    record(card,"JOINED",observedRow=actualKey?.let(::observedRow))
                                    pilotResult=RoutineStepResult("PARTIALLY_COMPLETED","试运行："+card.title+" 接取确认，Boost待验证")
                                    return@process CardStep.STOP_COLUMN
                                }
                                val saved=actualKey?.let(::observedRow)
                                if(examineSameTitle!=null&&actualKey==null)
                                    record(card,"UNCERTAIN","current_same_title_identity_unverified_no_dispatch",instanceUnbound=true)
                                else record(card,if(saved?.optBoolean("joined")==true)"JOINED" else "SKIPPED",
                                    if(saved==null)"selection_changed_no_dispatch" else "",observedRow=saved)
                            }catch(t:Exception){
                                if(t is kotlinx.coroutines.CancellationException)throw t
                                if(t is TodayCardOpenDeferred){
                                    if(t.scopeStopped)return@process cardScopeStopped(true)
                                    // Do not navigate out of an unverified detail: only a fresh exact official list may carry on.
                                    val local=ordinaryList()
                                    val pinned=local&&t.result.provesNoCardInput()&&t.focus?.awaitingList()==true
                                    var list=if(pinned)try{
                                        checkNotNull(t.focus).verifyList(t.result,{liveList()&&ordinaryList()},
                                            {FocusedOwnedWindow.window(svc,StartupPolicy.ANA)}){owner->
                                            engine.observeSharedCategoryStamp(cat,date,owner,menu=true)?.window
                                        }
                                    }catch(e:kotlinx.coroutines.CancellationException){throw e}
                                    catch(_:RuntimeException){false}
                                    else reopenSafeList()
                                    if(!list&&local&&menuMode){
                                        fun current()=ordinaryList()&&liveList()&&ReserveDay.active==null&&
                                            AutoAccessibilityService.nativeTodayScopeDay()==date&&
                                            inputOwner!=null&&inputOwner.app=="ANA"&&inputOwner.run==AutoAccessibilityService.currentRunId&&
                                            CheckinRuntime.ownership.valid(inputOwner,android.os.SystemClock.elapsedRealtime())&&
                                            svc.anaForeignWindowSequence.get()==foreign&&AccountSafetyStore.changeSerial==risk&&
                                            AccountSafetyStore.pending(svc)==null&&DailyAggregatePass.pending(svc,date)==null&&
                                            CurrentOfficialResumeStore.pending(svc)?.optString("owner")!=inputOwner.run
                                        // A spent initial-focus pin cannot be replaced by a different list window.
                                        val route=OrdinaryCardOpen.recoverLocal(t.result,t.block,t.closeState=="accepted",
                                            ::current,{!pinned&&reopenSafeList()},
                                            {clearWorker()&&CurrentResumeUiConflict.stableTodayTravelAnchor(svc,date)})
                                        if(route==OrdinaryCardOpen.Return.INDEPENDENT){
                                            isolatedColumn=true
                                            record(card,"UNCERTAIN","column_isolated_no_join ${t.block?:t.result}",instanceUnbound=true)
                                            // Discard this plan. The null verdict below records UNKNOWN for the
                                            // column. Another category must go through its own normal preparation.
                                            return@process todayCardOpenStep(t.result,false)
                                        }
                                        list=route==OrdinaryCardOpen.Return.SAME_LIST
                                    }
                                    if(t.block!=null)record(card,"UNCERTAIN",
                                        "join_not_sent_${t.block} close=${t.closeState} verified_list=$list",instanceUnbound=true)
                                    return@process OrdinaryCardOpen.afterDeferred(t.result,list,local){todayOpenStop=it}
                                }
                                if(todayCardInputs!=null){
                                    val hard=t is NativeResumeEpisode.PendingOutcome||
                                        t is StalledAdRestartPolicy.OwnedWatchUnverified||pendingAdapter!=null
                                    val prep=todayPreCardFailure(enteredCardPath,hard,::reopenSafeList)
                                    if(prep!=null){
                                        if(prep==CardStep.NO_CARD_INPUT_STOP)todayOpenStop=
                                            if(!hard&&ordinaryList())OrdinaryCardOpen.listStop() else NativeResumeEpisode.hold()
                                        return@process prep
                                    }
                                }
                                if(!enteredLegacyTry)throw t
                                if(t is CurrentOfficialResume.RoutedCurrentWork){
                                    val kept=actualKey?.let(::observedRow)
                                    record(card,"UNCERTAIN","legacy_receipt_unverified_current_native_returned",observedRow=kept)
                                    // Escape the captured candidate list completely. There is no next card in this discarded plan.
                                    throw t
                                }
                                if(t is StalledAdRestartPolicy.OwnedWatchUnverified)throw t
                                if(t is NativeResumeEpisode.PendingOutcome||pendingAdapter!=null)throw NativeResumeEpisode.PendingOutcome()
                                val row=actualKey?.let(::observedRow)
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
                            if(returning!=null){
                                val again=engine.measureCurrentOfficialList(setOf(cat),date,live=::live)
                                    ?:throw NativeResumeEpisode.PendingOutcome()
                                if(!engine.acceptCurrentOfficialList(again,live=::live))throw NativeResumeEpisode.PendingOutcome()
                            }else check(engine.prepareFilteredCategory(cat,allowLoginSubmission=false,recordLogin=false)){"category_recheck_unreachable_"+cat}
                            categoryEpoch=navigationEpoch
                        },
                        onStep=stepObserver@{pass,step->
                            // Codex review B4: a scan step, not the column's result (published after carried cards below).
                            Logger.i("CHSWEEP","run=$runId category=$cat pass=$pass scan_step=${step.verdict} process=${step.process.size} pending_review=${step.pendingReview.size}")
                            if(menuMode)return@stepObserver
                            if(step.verdict==ColumnSweepPolicy.Verdict.PROCESS){
                                // Codex review B4: an unplaced title is written the moment a scan finds it, so a stop or an error
                                // while other cards are processed never loses it; a later placement closes it (CLEARED below).
                                for(k in step.pendingReview.filter{it.startsWith(ColumnSweepPolicy.UNCLEAR_PREFIX)})
                                    provisionalUnplaced(k.removePrefix(ColumnSweepPolicy.UNCLEAR_PREFIX))
                                // Codex review B6 (1): every card this step will process is written down one by one before the
                                // first is opened, so a stop or abort before its turn leaves it listed as unfinished.
                                for(k in step.process)lastPlan.firstOrNull{planKey(it)==k}?.let{record(it,PreviousPendingPolicy.PLANNED)}
                            }else{
                                // Still joinable after its attempt(s), or a same-day card that could not be placed: listed one by
                                // one as unfinished in the journal and the summary, never dropped or invented.
                                for(k in step.pendingReview){
                                    val card=lastPlan.firstOrNull{planKey(it)==k}?:k.removePrefix(ColumnSweepPolicy.UNCLEAR_PREFIX).let{t->ChallengeCard(cat,t,Dist.parse(t)?.meters,t)}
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
                    }
                    // Codex review B6 (1): the pilot's early return still lists every open card of today's journal.
                    pilotResult?.let{p->val open=runCatching{ChallengeScanStore.journalOpenTitles(svc,date)}.getOrElse{listOf("接取记录无法读取，状态待核实")}
                        return RoutineStepResult(p.state,p.detail+(if(open.isEmpty())"" else "\n未完成/待核实：\n"+open.distinct().joinToString("\n")),p.continueRun)}
                    val result=sweep!!
                    todayOpenStop?.let{return it}
                    if(menuMode){
                        val witness=menuRead[cat]?.takeIf{live()&&sameHandbackAdmission()&&result.verdict!=null}
                            ?:TodayMenuProof.Result(menuScope,TodayMenuProof.State.UNKNOWN)
                        menuRead[cat]=witness
                        ChallengeScanStore.rememberTodayMenu(witness,admissionRevision,svc,menuObservationSession)
                        if(witness.state==TodayMenuProof.State.EMPTY)scopedEmpty?.let{independentlyEmpty[cat]=it}
                        Logger.i("CHSWEEP","run=${runId} category=${cat} native_today=${witness.state} cap=${menuScope.cap}")
                        continue
                    }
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
                    val complete=scanned&&completeCurrentQueueScan&&snap.live&&(!allCards||result.verdict!=null)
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
                    if(complete&&committed&&allCards&&eligible==0&&result.verdict==ColumnSweepPolicy.Verdict.PASS)
                        scopedEmpty?.let{independentlyEmpty[cat]=it}
                    Logger.i("CHSWEEP","run=$runId category=$cat column_result=${if(columnPassed)"PASS" else "NOT_PASS("+(result.verdict?.name?:"NOT_FINISHED")+(if(carriedHere.isEmpty())"" else "+CARRIED_PENDING")+(if(openFinal.isEmpty())"" else "+JOURNAL_OPEN")+(if(snap.live)"" else "+STOPPED")+(if(!committed)"+UNCOMMITTED" else "")+")"} carried=${carriedHere.size} open=${openFinal.size}")
                    if(allCards&&result.verdict==null)pendingLines.add(cat.name+" · 栏目复查未完成（中途停止）")
                    partial=partial||joinIssues||boostPending||!committed
                }catch(t:Exception){
                    if(t is kotlinx.coroutines.CancellationException)throw t
                    if(t is StalledAdRestartPolicy.OwnedWatchUnverified)throw t
                    if(t is NativeResumeEpisode.PendingOutcome||pendingAdapter!=null)throw NativeResumeEpisode.PendingOutcome()
                    if(t is MaxBoostCompletionFailure||t.message.orEmpty().contains("durable_ledger")||t.message.orEmpty().contains("identity")||!independentPage())throw t
                    partial=true
                    // Codex review B5 (4): a failed column never keeps a coverage written before the failure.
                    if(menuMode){
                        val failed=TodayMenuProof.Result(TodayMenuProof.Scope(date,cat,actualIngress[cat]?:0),TodayMenuProof.State.UNKNOWN)
                        menuRead[cat]=failed;ChallengeScanStore.rememberTodayMenu(failed,admissionRevision,svc,menuObservationSession)
                    }else{
                        ChallengeStore.setCoverage(svc,date,cat,0)
                        ChallengeScanStore.record(svc,date,cat,settings.kmOf(cat),runId,ChallengeScanStatus.SCAN_FAILED,reason=t.message.orEmpty())
                    }
                    pendingLines.add(cat.name+" · 栏目扫描失败："+t.message.orEmpty().take(80))
                    Logger.w("ACQUIRE","run=$runId category=$cat local_scan_failure_continue=true reason=${t.message}")
                }finally{engine.onUnplaced=null}
            }
            if(menuMode){
                val exitOwner=CheckinRuntime.ownership.owner()
                fun mayExit()=exitOwner!=null&&exitOwner.run==AutoAccessibilityService.currentRunId&&exitOwner.app=="ANA"&&
                    CheckinRuntime.ownership.valid(exitOwner,android.os.SystemClock.elapsedRealtime())&&live()&&
                    sameHandbackAdmission()&&active==null&&activeRow==null&&pendingAdapter==null&&
                    (queueHandoff==null||currentTravelQueue?.live(svc)==true)&&DailyAggregatePass.pending(svc,date)==null
                TodayMenuProof.finishVerifiedEmpty(date,actualIngress,menuRead::get){
                    mayExit()&&currentMenuAnchor()&&AccountSafety.authorize(svc,"acquisition_continue")&&mayExit()
                }?.let{witnessedMenuEmpty?.invoke();return it}
            }
            check(live()){"stopped_or_date_changed"}
            if(queueHandoff!=null&&!cleanIsolationPage())return NativeResumeEpisode.hold()
            check(independentPage()){"challenge_exit_not_safe"}
            if(queueHandoff!=null&&!CurrentOfficialResumeStore.queueDone(svc,AutoAccessibilityService.currentRunId,date,date)){
                fun precommitLive()=live()&&sameHandbackAdmission()&&currentTravelQueue?.live(svc)==true
                val precommitEpoch=TaskRecoveryJournal.queueEpoch(svc)
                val newest=independentlyEmpty.values.filter{it.epoch==precommitEpoch}.maxByOrNull{it.observed}
                var resolved=false
                if(newest!=null&&actualIngress.isNotEmpty()&&independentlyEmpty.keys.containsAll(actualIngress.keys)&&
                    newest.terminal.revision==admissionRevision&&
                    engine.confirmScannedEmpty(newest.terminal,newest.category,newest.cap,::precommitLive)){
                    val actual=newest.terminal
                    resolved=TaskRecoveryJournal.verifiedEmpty(svc,AutoAccessibilityService.currentRunId,actualIngress,independentlyEmpty.values){
                        precommitLive()&&engine.emptyTailStillCurrent(actual)
                    }
                }
                if(!resolved){
                    // A genuine next item may appear after the complete column was committed, but before closure.
                    // Only this same current native list can re-enter the existing scoped column runner, once.
                    if(!allCards)return NativeResumeEpisode.hold()
                    val revived=late.take(::precommitLive){
                        val proof=currentTravelQueue?:return@take null
                        val token=proof.session
                        fun sameLateQueue()=live()&&sameHandbackAdmission()&&
                            proof===currentTravelQueue&&measuredQueueStoreToken==token&&proof.live(svc)
                        // Read, never select, whatever category is actually displayed within this existing queue.
                        RebasedColumnSweep.lateRoute(token,date,actualIngress.keys,::sameLateQueue,
                            measure={cats->engine.measureCurrentOfficialList(cats,date,live=::sameLateQueue)},
                            hasCandidate={now->
                                val cap=actualIngress[now.cat]
                                cap!=null&&engine.acceptCurrentOfficialList(now,live=::sameLateQueue)&&
                                    engine.visibleHandedBackCards(now.cat,cap,::sameLateQueue,menu=menuMode).any{card->
                                        if(menuMode)return@any card.key !in attemptedKeys
                                        val row=ReliableLedger.existingDayReviewRow(svc,date,card.key)?.toString()
                                        CurrentOfficialResume.visibleNext(card.key in attemptedKeys,row,auditBlockers?.get(card.key),
                                            ("CURRENT_NATIVE_INSPECT:"+token+":"+card.key) in attemptedKeys)!=null
                                    }
                            })
                    }
                    if(revived==null)
                        return NativeResumeEpisode.hold().copy(detail="Current selected list verified; next authorized work not yet verified")
                    independentlyEmpty.remove(revived.list.cat)
                    nextColumns=listOf(revived.list.cat)
                    latePinned=revived
                    continue
                }
            }
            break
            }
            if(menuMode){
                val effective=actualIngress.map{(cat,cap)->menuRead[cat]?:TodayMenuProof.Result(
                    TodayMenuProof.Scope(date,cat,cap),TodayMenuProof.State.UNKNOWN)}
                val summary=effective.joinToString("; "){it.scope.category.name+" "+it.scope.cap+"m "+it.state.name}
                val complete=sameHandbackAdmission()&&(categories.isEmpty()||effective.isNotEmpty())&&effective.all{it.proven&&it.state==TodayMenuProof.State.EMPTY}
                if(isolatedColumn&&!complete&&queueHandoff==null&&currentTravelQueue==null){
                    if(!live()||!sameHandbackAdmission()||active!=null||activeRow!=null||pendingAdapter!=null||
                        DailyAggregatePass.pending(svc,date)!=null||!clearWorker())return OrdinaryCardOpen.detailStop()
                    return OrdinaryCardOpen.isolatedMenu("Today joinable menu: "+summary)
                }
                return RoutineStepResult(if(complete)"DONE" else "BLOCKED","Today joinable menu: "+summary,continueRun=true)
            }
            val scopeComplete=categories.filter{TravelSelection.enabled(svc,it)}.all{ChallengeScanStore.sourceComplete(ChallengeScanStore.read(svc,date,it))}
            val summary=(if(scopeComplete)"可接取列表扫描结束；接取回执与Boost分别保存\n" else "部分接取扫描未完成，保留局部结果\n")+
                (if(pendingLines.isEmpty())"" else "未完成/待核实：\n"+pendingLines.distinct().joinToString("\n")+"\n")+ChallengeStore.summary(svc,date)
            // Codex review B5: DONE never while today's journal still holds an open card of an enabled column in scope.
            val journalOpen=ChallengeScanStore.journalOpen(svc,date,categories.filter{TravelSelection.enabled(svc,it)}.map{Triple(it,true,settings.kmOf(it)*1000)})
            return RoutineStepResult(if(partial||!scopeComplete||journalOpen||TravelSelection.hasUnresolvedAd(svc,date))"PARTIALLY_COMPLETED" else "DONE",summary)
        } catch (t: Exception) {
            if(t is kotlinx.coroutines.CancellationException)throw t
            if(t is StalledAdRestartPolicy.OwnedWatchUnverified)return RoutineStepResult("BLOCKED",
                StalledAdRestartPolicy.OWNED_WATCH_HOLD,false,StalledAdRestartPolicy.OWNED_WATCH_HOLD)
            if(t is NativeResumeEpisode.PendingOutcome||pendingAdapter!=null)return NativeResumeEpisode.hold()
            for(cat in TravelSelectionPolicy.queue(categories,Prefs.loadBlocking(svc))){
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
            currentTravelQueue=null
            closedForHandback=null
            activeTravelIngress=null
            overlay.hide()
        }
    }
}
