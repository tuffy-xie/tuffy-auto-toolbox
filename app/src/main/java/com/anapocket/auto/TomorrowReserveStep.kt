package com.anapocket.auto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone

/** The device side of [TomorrowPort]: AutomationEngine's list, detail and free-join helpers, plus the 23:30 stop. */
class EngineTomorrowPort(private val e: AutomationEngine, private val ctx: AutoAccessibilityService, private val day: String, private val run: String,
                         private val pass: ReserveDay.Pass,private val manualLive:(()->Boolean)?=null,private val grid:Boolean=false) : TomorrowPort {
    private val controller = ChallengeTaskController(ctx)
    private var ownOpened:TomorrowCard?=null
    private var manualCategory:Cat?=null
    private var manualUnsafe=false
    private val narrow=manualLive!=null||grid
    private val manualFault=if(!narrow)null else ManualTomorrowFaultFence()
    private fun neutral()=if(grid)GridOriginalFront.shape(ctx)!=null else ManualTomorrow.navigationFrame(ctx)!=null
    private suspend fun <T> nav(block:suspend ()->T):T=if(!narrow)block() else
        e.manualNative({!stopped()&&neutral()},block)
    /** R5b review 3: some navigation step failed with an exception; the pass then never tidies up to 今日 afterwards. */
    @Volatile var failed = false; private set
    /**
     * Also the run identity (review P1-6): a pass that is no longer the service's current run never records or taps.
     * R5b review 3: from 23:23 ([ReserveDay.mayDispatch]) nothing new is started either (no unlock video, no submit).
     */
    override fun stopped() = grid&&(ctx.gridExternalLoss==run||pass.gridQuick?.invoke()!=true)||manualFault?.stopped==true || manualUnsafe || manualLive?.invoke()==false || AutoAccessibilityService.stopRequested || e.limitedAbort || !AutoAccessibilityService.isConnected() ||
        AutoAccessibilityService.currentRunId != run || AccountSafetyStore.pending(ctx) != null ||
        RewardClaimPolicy.nativeRetained(ctx,day)||TokyoDate.of() != day || TomorrowClock.nowMinute() >= TomorrowWindowPolicy.STOP_MINUTE || !ReserveDay.mayDispatch(TomorrowClock.nowMinute())
    private suspend fun <T> guarded(tag: String, fallback: T, block: suspend () -> T): T {
        val m=manualFault
        if(m!=null){
            val v=m.step(fallback,{failed=true;Logger.w("TM_MANUAL","step=$tag safely_stopped type="+it.javaClass.simpleName)},block)
            if(!CurrentResumeUiConflict.possibleIndependent(ctx,day)){failed=true;throw NativeResumeEpisode.PendingOutcome()}
            return v
        }
        val v=runCatching { block() }.getOrElse {
            if(it is kotlinx.coroutines.CancellationException)throw it
            failed=true
            if(it is StalledAdRestartPolicy.OwnedWatchUnverified)throw it
            if(it is NativeResumeEpisode.PendingOutcome||!CurrentResumeUiConflict.possibleIndependent(ctx,day))throw NativeResumeEpisode.PendingOutcome()
            Logger.w("TOMORROW","$tag failed: "+it.message);fallback
        }
        if(!CurrentResumeUiConflict.possibleIndependent(ctx,day)){failed=true;throw NativeResumeEpisode.PendingOutcome()}
        return v
    }
    private var promptRestarts = 0
    private val inspectedResumeWindows = mutableMapOf<Int, Int>()
    private var restartedAfterAd = false
    private var recoveredForThisList:Pair<Cat,TaskRecoveryJournal.Ack>?=null
    private val RESUME_MESSAGE = "ブーストが中断されているチャレンジが存在します。ブーストを再開しますか？"
    /**
     * 12/06 22:25 real run: a pass stopped by the user mid-Boost left ANA's own 「2回目のブーストをしますか？」 prompt open, and every
     * page of the next pass failed with startup_popup_blocks_category_navigation. Nothing on that prompt is tapped: once per pass,
     * when ANA's Boost prompt (not the 5/5 final dialog) is the live window twice 0.8 s apart, ANA is closed from Recents (the
     * approved restart) and the page is prepared once more. The card keeps its own state; nothing is replayed or recorded.
     */
    override suspend fun prepare(cat: Cat): Boolean {
        // Codex B18i-2: a blocked page that this restart recovers is not a failure; any earlier failure is kept.
        if(narrow){
            if(stopped()||!neutral())return false
            return guarded("scoped native prepare",false){nav{e.prepareTomorrowCategory(cat){
                !stopped()&&neutral()}}}.also{if(it)manualCategory=cat else manualUnsafe=true}
        }
        val failedBefore = failed
        val ui=Ui(ctx)
        suspend fun resumed(): Boolean? {
            if (stopped()) return null
            ui.refreshCache()
            val prompt = ui.foregroundNodes().singleOrNull {
                it.isVisibleToUser && it.viewIdResourceName == "android:id/message" && ui.label(it).trim() == RESUME_MESSAGE
            } ?: return null
            val resumeTries=(inspectedResumeWindows[prompt.windowId]?:0)+1
            // Window IDs can survive unrelated events. This is telemetry, not the once-only action fence.
            inspectedResumeWindows[prompt.windowId]=resumeTries
            failed = true
            if(narrow)return false // not ordinary input authority even if the exact same native dialog is visible
            restartedAfterAd = false
            val outcome=controller.resumeCurrentOfficial(day,e,NativeResumeHandler.Entry.TOMORROW,pass){!stopped()}
            Logger.i("TOMORROW","run=$run current_native_resume outcome="+outcome.name+" old_ledger_unchanged=true")
            if(outcome==CurrentOfficialResume.Outcome.HELD)throw NativeResumeEpisode.PendingOutcome()
            if(outcome!=CurrentOfficialResume.Outcome.ROUTED||stopped())return false
            val returned=CurrentOfficialResumeStore.lastMeasuredList(ctx,run,day,pass.target)
                ?:throw NativeResumeEpisode.PendingOutcome()
            if(returned.cat!=cat||!e.acceptCurrentOfficialList(returned,pass){!stopped()})
                throw NativeResumeEpisode.PendingOutcome()
            failed=failedBefore
            return true
        }
        // A real current modal needs its own scoped authority before any generic category navigation.
        suspend fun retainedRealList():Boolean {
            if(stopped())return false
            val settings=Prefs.loadBlocking(ctx)
            val allowed=TravelSelectionPolicy.queue(TravelSelectionPolicy.categoryOrder,settings).filterNot{it.longDistance}
                .associateWith{settings.kmOf(it)*1000}
            val linked=recoveredForThisList?.takeIf{it.first==cat}?.second
            val list=TaskRecoveryJournal.navigationOnlyReturn(ctx,e,allowed,expected=cat,onlyRecovery=true,
                callerRecovery=linked){!stopped()}
                ?:return false
            return e.acceptCurrentOfficialList(list,pass){!stopped()}.also{if(it&&linked!=null)recoveredForThisList=null}
        }
        resumed()?.let{return it}
        if(retainedRealList()){failed=failedBefore;return true}
        var ok = guarded("prepare $cat", false) { e.prepareTomorrowCategory(cat) }
        if (!ok && !stopped() && guarded("prior reservation ad", false) { recoverPriorReservationAd() }) {
            ok=resumed()?:if(retainedRealList())true else guarded("prepare $cat after prior ad restart",false){e.prepareTomorrowCategory(cat)}
            if (ok) failed = failedBefore
        }
        if (!ok && !stopped() && guarded("visible reservation boost", false) { TomorrowReserveStep.resumeVisible(ctx,e,pass) }) {
            ok = guarded("prepare $cat after visible reservation", false) { e.prepareTomorrowCategory(cat) }
            if (ok) failed = failedBefore
        }
        if (ok) {
            restartedAfterAd=false
            val selected=Prefs.loadBlocking(ctx)
            val limits=TravelSelectionPolicy.queue(TravelSelectionPolicy.categoryOrder,selected).filterNot{it.longDistance}
                .associateWith{selected.kmOf(it)*1000}
            TaskRecoveryJournal.adoptAfterMeasuredReturn(ctx,e,limits){!stopped()}
        }
        if(ok||stopped())return ok
        // Codex B18i: package, window id, text and the button all come from one and the same active root.
        fun promptWindow(): Int? { val r = ctx.rootInActiveWindow ?: return null
            if (r.packageName?.toString() != StartupPolicy.ANA) return null
            val ns = ArrayList<android.view.accessibility.AccessibilityNodeInfo>(); val q = ArrayDeque(listOf(r))
            while (q.isNotEmpty() && ns.size < 600) { val n = q.removeFirst(); ns += n; for (i in 0 until n.childCount) n.getChild(i)?.let { q.addLast(it) } }
            val vis = ns.filter { it.isVisibleToUser }; val ids = vis.mapNotNull { it.viewIdResourceName }.toSet()
            val l = vis.map { ui.label(it) }.filter { it.isNotBlank() }
            // Codex B18i-4: positively an ordinary Boost prompt in this very frame: ANA's title 「N回目のブーストをしますか？」 with N in
            // 1..4, its own 「ブーストをやめる」 button text, the button id, and no 5/5 text; plus the MAX check as before.
            val next = ChallengeSignals.nextBoost(l)
            val title = l.any { Regex("^[1-4]回目のブーストをしますか？?$").matches(it.trim()) }
            val ordinary = next != null && next in 1..4 && title && l.any { it.trim() == "ブーストをやめる" } &&
                "${StartupPolicy.ANA}:id/button_no" in ids && "${StartupPolicy.ANA}:id/title_count" in ids && l.none { it.contains("5/5") || it.contains("ブーストMAX") }
            return if (ordinary && !MaxBoostCoordinator.visible(ctx)) r.windowId else null }
        // 12/06 22:40 real run: after ANA was restarted, its own 「ブーストが中断されているチャレンジが存在します。ブーストを再開しますか？」
        // blocked every page. User rule (resume-prompt-relaxed): answer 再開する, never やめる (a reservation not resumed tonight
        // can no longer be boosted tomorrow). Today's official loop does the taps (five at most, ANA restarted between them) and
        // the card is boosted on to 5/5; then the page is prepared once more.
        resumed()?.let { return it }
        if (promptRestarts >= 1) return false
        val w1 = promptWindow() ?: return false
        val panel=TaskRecoveryJournal.exactOpenOnCurrentPanel(ctx,pass,cat)?:return false
        val owner=CheckinRuntime.ownership.owner()?.takeIf{it==panel.open.scope.token}?:return false
        fun original()=promptWindow()==w1&&TaskRecoveryJournal.sameOpenPanel(ctx,panel)&&!stopped()
        kotlinx.coroutines.delay(800)
        if(!original()||!AccountSafety.authorize(ctx,"tomorrow_leftover_prompt_restart"))return false
        promptRestarts++
        failed=true
        var saved:TaskRecoveryJournal.Ack?=null
        var stillRemoved:(()->Boolean)?=null
        val out=ManagedAppCleanup.run(ctx,StartupPolicy.ANA,{!stopped()},{block->
            CheckinRuntime.ownership.action(owner,android.os.SystemClock.elapsedRealtime(),false){if(!stopped())block()}
        },foregroundOnly=true,originalBeforeRecents=::original,strictAdRecovery=true,rememberRemoval={stillRemoved=it},
            recoveryReason=TaskRecoveryJournal.Reason.RESERVATION_RECOVERY,recoveryTask=TaskRecoveryJournal.openingTask(panel.open),
            rememberIncident={saved=it})
        if(!out.optBoolean("recentTaskRemoved")||stopped())return false
        kotlinx.coroutines.delay(1500)
        if(!TaskRecoveryJournal.launchAfterVerifiedRemoval(ctx,ui,saved,stillRemoved){!stopped()})return false
        saved?.let{recoveredForThisList=cat to it}
        resumed()?.let{return it}
        if(retainedRealList()){failed=failedBefore;return true}
        val again = guarded("prepare $cat after_prompt_restart", false) { e.prepareTomorrowCategory(cat) }
        if (again) { failed = failedBefore; return true }
        // The restarted ANA can present the same genuine official prompt during navigation; don't take generic action on it.
        // Codex B18i-5 (1): the restarted ANA usually asks 再開しますか？ next; that goes through the same resume.
        return resumed() == true
    }
    override suspend fun locked() = guarded("locked", null) { e.tomorrowLocked() }
    override suspend fun lockedAfterScan(cat: Cat) = guarded("locked after scan $cat", null) { nav{e.tomorrowLockedAfterScan(cat)} }
    override suspend fun unlock(beforeTap: () -> Boolean) = if(narrow)UnlockTap.REFUSED_BEFORE_TAP else guarded("unlock", UnlockTap.STUCK) { e.tomorrowUnlock(beforeTap) }
    private val incidentAdmissionRevision=Prefs.fixedRevision.get()
    private val scannedForIncident=mutableMapOf<Cat,Pair<TaskRecoveryJournal.QueueEpoch,Long>>()
    private val emptyForIncident=mutableMapOf<Cat,TaskRecoveryJournal.EmptyColumn>()
    override suspend fun scan(cat: Cat): List<TomorrowCard>? = guarded<List<TomorrowCard>?>("scan $cat", null) {
        val epoch=if(narrow||!Prefs.fixedLive(incidentAdmissionRevision))null else TaskRecoveryJournal.queueEpoch(ctx)
        val started=System.currentTimeMillis()
        scannedForIncident.remove(cat)
        emptyForIncident.remove(cat)
        val result=nav{e.scanTomorrowCards(cat)}
        if(result!=null&&epoch!=null&&TaskRecoveryJournal.queueEpoch(ctx)==epoch)scannedForIncident[cat]=epoch to started
        result
    }
    override suspend fun verifiesEmptyForIncident(cat:Cat):Boolean {
        val (epoch,started)=scannedForIncident[cat]?:return false
        if(narrow||stopped()||TaskRecoveryJournal.queueEpoch(ctx)!=epoch||e.tomorrowLockedAfterScan(cat)!=false)return false
        // Until the same complete native nonempty sequence is positively witnessed, only the official literal empty
        // template supports an incident-empty observation. It does not turn a normal reservation result into completion.
        val generation=DetailEvents.generation()
        val revision=Prefs.fixedRevision.get()
        val native=e.observeSharedCategoryStamp(cat,pass.target,{!stopped()},pass)
            ?.takeIf{it.position.startsWith("VERIFIED_NATIVE_EMPTY:")}?:return false
        if(stopped()||TaskRecoveryJournal.queueEpoch(ctx)!=epoch||DetailEvents.generation()!=generation||!Prefs.fixedLive(revision))return false
        val active=CurrentOfficialResumeStore.read(ctx)?.optJSONObject("active")?:return false
        val cap=active.optJSONObject("limits")?.optInt(cat.name)?.takeIf{it>0}?:return false
        val currentPrefs=Prefs.loadBlocking(ctx)
        if(revision!=incidentAdmissionRevision||!Prefs.fixedLive(incidentAdmissionRevision)||
            !currentPrefs.catOn(cat)||currentPrefs.kmOf(cat)*1000!=cap)return false
        val actual=e.certifyEmptyTailSelector(NativeColumnTail(native,generation,revision,native.position),pass){
            !stopped()&&Prefs.fixedLive(incidentAdmissionRevision)&&TaskRecoveryJournal.queueEpoch(ctx)==epoch
        }?:return false
        emptyForIncident[cat]=TaskRecoveryJournal.EmptyColumn(epoch,cat,cap,started,System.currentTimeMillis(),actual)
        return true
    }
    override fun verifiedWholeEmptyForIncident(scanned:Map<Cat,Int>){
        val latest=emptyForIncident.values.maxByOrNull{it.observed}?.terminal?:return
        if(!narrow&&!stopped())TaskRecoveryJournal.verifiedEmpty(ctx,run,scanned,emptyForIncident.values){
            !stopped()&&Prefs.fixedLive(incidentAdmissionRevision)&&e.emptyTailStillCurrent(latest,pass)
        }
    }
    override suspend fun open(card: TomorrowCard) = guarded("open", false) {
        ownOpened=null
        val purpose=TaskRecoveryJournal.OpenPurpose(run,TaskRecoveryJournal.Subject(card.title,
            Dist.parse(card.title)?.meters,category=card.page)){!stopped()&&ReserveDay.active===pass}
        nav{e.openTomorrowCard(card,purpose)}.also{if(it)ownOpened=card}
    }
    override suspend fun detail() = guarded("detail", TomorrowDetail(null, null, false, null, 0, false, "")) { e.tomorrowDetail() }
    override suspend fun manualUnitEligible()=narrow&&!stopped()&&ReserveDay.beforeNewUnit(pass.target)&&!stopped()&&(!grid||GridOriginalFront.page(ctx))
    override suspend fun gridInitialAvailable(c:TomorrowCard,card:ChallengeCard):Boolean {
        if(!grid||!manualUnitEligible()||c!=ownOpened||c.page!=manualCategory)return false
        val prior=FixedSweepEvidence.travelRow(ctx,pass.target,card.key)
        if(prior!=null){
            val mission=FixedOriginalRecheck.prior(prior,pass,card,c)?:return false
            val w=ManualTomorrow.nativeShape(ctx,true)?:return false;val seq=ctx.fixedEventSeq.get();val probe=Ui(ctx)
            val a=probe.officialChallengeIdentity();kotlinx.coroutines.delay(250);val b=probe.officialChallengeIdentity()
            val same=manualUnitEligible()&&ctx.fixedEventSeq.get()==seq&&ManualTomorrow.nativeShape(ctx,true)==w&&
                GridOriginalFront.clear(ctx,w)&&e.tomorrowDetail().let{d->d.title?.trim()==c.title.trim()&&TomorrowReservePolicy.day(d.period)==pass.target}
            Logger.i("TOMORROW","grid_original_read_only "+FixedOriginalRecheck.classify(mission,a,b,same))
            return false // no new ad or local credit, no mutation/erasure of the old original
        }
        val ui=Ui(ctx)
        val frame=ManualTomorrow.nativeShape(ctx,true)?:return false
        val d=e.tomorrowDetail()
        return !FixedTomorrowAudit.unreadableReservation(ui.foregroundNodes().filter{it.windowId==frame&&it.isVisibleToUser}.map{ui.label(it)},d.reservedDay)&&
            TomorrowReservePolicy.detail(c,d,pass.target).kind==TomorrowKind.RESERVE&&
            GridOriginalFront.clear(ctx,frame)&&manualUnitEligible()
    }
    override suspend fun reserveAndBoost(card: TomorrowCard, regular: ChallengeCard): ReserveOutcome {
        if (stopped()||grid&&!gridInitialAvailable(card,regular)) return ReserveOutcome(if(grid)"GRID_NO_SUBMIT" else "UNCONFIRMED", "stopped_before_dispatch")
        val child = "CH" + java.util.UUID.randomUUID()
        val (row, why) = try { controller.reserveCard(e, child, pass, regular, openedListCard=ownOpened?.takeIf{it==card}) to "done" } catch (t: Exception) {
            if(t is CurrentOfficialResume.RoutedCurrentWork){
                // Correct day/category is already witnessed for the current session, but the originally
                // submitted reservation remains distinct and cannot be reported complete or retried.
                val routed=CurrentOfficialResumeStore.lastMeasuredList(ctx,run,day,pass.target)
                val trusted=routed!=null&&!narrow&&!stopped()&&
                    e.observeSharedCategoryStamp(routed.cat,pass.target,{!stopped()},pass)?.let{
                        it.window==routed.id&&it.position==routed.position
                    }==true
                val sameList=trusted&&(routed?.cat==regular.cat||!stopped()&&e.prepareTomorrowCategory(regular.cat)&&
                    e.observeSharedCategoryStamp(regular.cat,pass.target,{!stopped()},pass)!=null)
                ownOpened=null
                return ReserveOutcome("UNCONFIRMED","current_native_returned_original_reservation_unverified",pageTrusted=sameList)
            }
            if(t is kotlinx.coroutines.CancellationException||t is NativeResumeEpisode.PendingOutcome||
                t is StalledAdRestartPolicy.OwnedWatchUnverified)throw t
            Logger.w("TOMORROW", "reserve ${regular.key} stopped: " + t.message)
            ChallengeStore.find(ctx, pass.target, regular.key) to ("error:" + (t.message ?: t.javaClass.simpleName)).take(160)
        }
        if(grid){
            val initial=row?.takeIf{it.optString("reserveRun")==run&&it.optString("runId")==child}?.optJSONArray("ads")?.let{a->
                (0 until a.length()).mapNotNull{a.optJSONObject(it)}.filter{it.opt("initialJoin")==true}.singleOrNull()}
            if(initial==null||initial.optString("dispatchPhase") in setOf("RESERVED","NOT_DISPATCHED"))
                return ReserveOutcome("GRID_NO_SUBMIT","no_dispatched_initial_from_this_run")
            // ARMED and no positive post-action evidence remains unknown. Its original durable row forbids another tap.
            if(initial.optString("dispatchPhase")!="DISPATCHED")return ReserveOutcome("UNCONFIRMED","original_dispatch_outcome_unknown")
        }
        return TomorrowReserveOutcomePolicy.of(row, why, row?.let { MaxBoostCompletionStore.fromRow(it, pass.target) }
            ?.let { MaxBoostCompletionStore.read(ctx, it)?.optString("phase") })
    }
    override suspend fun close() = guarded("close", Unit) {
        if(!narrow){
            if(ownOpened!=null&&ManualTomorrow.nativeShape(ctx,false,list=true)==null)e.closeLimitedDetail()
            ownOpened=null
        }else{
            if(stopped()||grid&&!GridOriginalFront.page(ctx)||!e.manualCloseExpected(ownOpened,manualCategory){!stopped()&&(!grid||GridOriginalFront.page(ctx))})manualUnsafe=true
            ownOpened=null
        }
    }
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
        if (!AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity) || LimitedVideoHold.active(ctx, day)) return false
        val (row, ad) = latestReservationAd() ?: return false
        if (!StalledAdRestart.reservationCanOwnForegroundAd(ctx, day, ad.optLong("startedAt")) ||
            !OfficialChallengeBinding.valid(row, ad) || ad.optJSONObject("officialBinding")?.optString("controllerRun") == run) return false
        val driver = AdUiClose(ctx)
        fun sameScene() = ReservationStallRecovery.matches(ad, AutoAccessibilityService.foregroundActivity, driver.stallTreeKey())
        if (!sameScene()) return false
        val removed = recoverReservationAd(row, ad, ::sameScene)
        Logger.i("TOMORROW", "run=$run prior_reservation_stalled_ad key="+row.getString("key")+" removed=$removed")
        return removed
    }

    override suspend fun recoverUntrusted(card: TomorrowCard): Boolean {
        if(narrow)return false // no restart or replay from a fixed or manual extra slot
        val (row, ad) = latestReservationAd() ?: return false
        if (row.optString("key") != Cards.fromTitle(card.title)?.key) return false
        return recoverReservationAd(row, ad)
    }

    private suspend fun recoverReservationAd(row: JSONObject, ad: JSONObject, sameScene: () -> Boolean = { true }): Boolean = guarded("recover_untrusted", false) {
        // A confirmed new dispatch has its own recovery. The same attempt cannot consume another restart in this pass.
        val attempt = ResumeQuota.attemptOf(ad)
        val bound = StalledAdRestartPolicy.genericMayUse(ad.optBoolean(StalledAdRestartPolicy.OWNED_WATCH_REVIEW))&&
            OfficialChallengeBinding.valid(row, ad) && ReservationStallRecovery.timedOut(ad)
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
        val w1 = probe()
        val adInFront = w1 != null && run { kotlinx.coroutines.delay(800); probe() == w1 }
        if (!live() || !adInFront || !sameScene()) { Logger.i("TOMORROW", "untrusted_restart_skipped live=${live()} adInFront=$adInFront"); return@guarded false }
        if (!AccountSafety.authorize(ctx, "tomorrow_stuck_ad_restart")) return@guarded false
        val evidenceAttempt=row.getString("cat")+"_"+ad.getInt("index")
        val incident=FaultStore.recoveryId(ad.getString("runId"),"challenge",evidenceAttempt)
        FaultStore.beforeRecovery(ctx,run,"challenge",evidenceAttempt,incident,"restart")
        if (!live() || probe() != w1 || !sameScene()) return@guarded false
        if (!restartedAttempts.add(attempt)) return@guarded false
        // An older SDK can only be removed through its existing exact witnessed scene. A same-process
        // OPEN is carried only when tied to this precise admitted current same-owner attempt.
        val owner=CheckinRuntime.ownership.owner()?.takeIf{it.run==run&&it.app=="ANA"}?:return@guarded false
        val category=Cat.ofName(row.optString("cat"))?:return@guarded false
        val open=if(ad.optJSONObject("officialBinding")?.optString("controllerRun")==run)
            TaskRecoveryJournal.exactOpening(ctx,pass.target,category,row.optString("title"),row.optInt("meters")) else null
        var recentsSent=false
        var saved:TaskRecoveryJournal.Ack?=null
        var stillRemoved:(()->Boolean)?=null
        val out=ManagedAppCleanup.run(ctx,StartupPolicy.ANA,::live,{block->
            CheckinRuntime.ownership.action(owner,android.os.SystemClock.elapsedRealtime(),false){if(live())block()}
        },foregroundOnly=true,originalBeforeRecents={probe()==w1&&live()&&sameScene()},strictAdRecovery=true,
            rememberRemoval={stillRemoved=it},recoveryReason=TaskRecoveryJournal.Reason.RESERVATION_RECOVERY,
            recoveryTask=TaskRecoveryJournal.challengeTask(row,ad,open),rememberIncident={saved=it},
            onRecentsAccepted={recentsSent=true})
        if (!recentsSent) {
            FaultStore.recoveryEvent(run,incident,"restart","not_sent")
            Logger.i("TOMORROW", "untrusted_restart_not_sent key="+row.getString("key"))
            return@guarded false
        }
        val removed=out.optBoolean("recentTaskRemoved")
        FaultStore.recoveryEvent(run,incident,"restart",if(removed)"task_removed" else "recents_sent_removal_unverified")
        if(removed)kotlinx.coroutines.delay(1500)
        val reopened=removed&&TaskRecoveryJournal.launchAfterVerifiedRemoval(ctx,Ui(ctx),saved,stillRemoved,::live)
        if(!reopened&&live())Notifier.recoveryNeedsReview(ctx,incident,"TOMORROW")
        Logger.w("TOMORROW","run=$run untrusted_restart n=${restartedAttempts.size} removed=$removed verified_reopen=$reopened key="+row.getString("key"))
        restartedAfterAd=reopened
        if(reopened)saved?.let{recoveredForThisList=category to it}
        reopened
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
            .put("complete", false).put("at", System.currentTimeMillis()).toString()).commit()
    /** Codex review B10: the disk result is returned (a failed commit is never taken as saved). B12: only the day's latest run writes. */
    @Synchronized fun write(c: Context, day: String, s: TomorrowSummary, run: String): Boolean {
        val owner = runOf(c, day)
        if (!TomorrowLogPolicy.mayWrite(owner, run)) { Logger.w("TOMORROW", "run=$run log_write_refused owner=$owner"); return false }
        return sp(c).edit().putString(day, JSONObject().put("run", run).put("target", s.target).put("line", s.line()).put("complete", s.complete)
            .put("reserved", s.reserved).put("videos", s.videos).put("at", System.currentTimeMillis()).toString()).commit()
    }
    internal fun dayReviewSnapshot(c:Context,e:DayReviewFacts.End):String?{
        val raw=sp(c).getString(e.day,null)?:return null
        val j=JSONObject(raw)
        return DayReviewFacts.sha(raw).takeIf{j.optString("run")==e.run&&j.optString("target")==e.target&&
            j.has("reserved")&&j.optInt("reserved")==e.reserveCount&&j.has("videos")&&!j.optBoolean("complete",true)&&
            j.optLong("at") in 1L..e.at}
    }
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
    fun complete(c: Context, day: String = TokyoDate.of()) = TomorrowLogPolicy.completeOnDisk(displaySnapshot(c), day)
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
    fun completeOnDisk(snapshot: Map<String, String?>?, day: String): Boolean =
        snapshot?.get(day)?.let { runCatching { JSONObject(it).optBoolean("complete") }.getOrNull() } == true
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
    /** Clear the exact outstanding reservation panel before it blocks all of today's stages. */
    /** The daily RT/AD owner must never turn into tomorrow's business. Do not launch, dismiss, resume or record a card. */
    suspend fun resumeBeforeDaily(svc:AutoAccessibilityService,settings:AppSettings,day:String,run:String):Boolean {
        if(settings.mode.tomorrow&&TokyoDate.of()==day&&AutoAccessibilityService.currentRunId==run&&hasInterruptedReservation(svc,day))
            Logger.i("TOMORROW","daily_lease_preserved previous_reservation_not_resumed no_navigation")
        return false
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
    suspend fun run(svc: AutoAccessibilityService, run: String): TomorrowSummary=run(svc,run,null)
    internal suspend fun run(svc: AutoAccessibilityService, run: String,onPartial:((DayReviewFacts.End)->Unit)?): TomorrowSummary =
        execute(svc,run,onPartial,null,null)
    internal suspend fun runManual(svc:AutoAccessibilityService,run:String,source:ManualTomorrowPolicy.Snapshot,live:()->Boolean):TomorrowSummary=
        execute(svc,run,null,source,live)
    internal suspend fun runGrid(svc:AutoAccessibilityService,run:String,scene:GridOriginalFront.Scene,owner:()->Boolean,ongoing:()->Boolean,onBegin:()->Unit):TomorrowSummary=
        execute(svc,run,null,null,null,GridOriginalFront.Ticket(scene,owner,ongoing,onBegin))
    private suspend fun execute(svc: AutoAccessibilityService, run: String,onPartial:((DayReviewFacts.End)->Unit)?,manual:ManualTomorrowPolicy.Snapshot?,manualLive:(()->Boolean)?,grid:GridOriginalFront.Ticket?=null): TomorrowSummary {
        val settings = Prefs.loadBlocking(svc); val day = TokyoDate.of()
        // A caller cannot bypass admission by jumping straight into the original controller.
        if(!CurrentResumeUiConflict.permitIndependent(svc,day)&&
            (manual!=null||grid!=null||!CurrentResumeUiConflict.possibleCurrentAfterNeutral(svc,day)))throw NativeResumeEpisode.PendingOutcome()
        val dayProof=checkNotNull(DayFirstReservation.read(svc,day).ticket){"today_unconfirmed_or_outside_window"}
        check(!RewardClaimPolicy.nativeRetained(svc,day)){RewardClaimPolicy.RETAINED_NATIVE}
        val engine = AutomationEngine(svc, settings)
        // R5b: [ReserveDay] lets the challenge flow record under the target day while every action is gated by today and 23:30.
        if(manual!=null)check(manualLive?.invoke()==true&&day==manual.src.day&&TomorrowReservePolicy.target(day)==manual.src.target&&
            DayReviewFacts.sha(DayReviewFacts.scope(settings))==manual.scope){"manual_source_or_settings_changed"}
        if(grid!=null)check(GridOriginalFront.enter(svc,grid.scene,grid.entry)){"grid_source_changed_before_native_entry"}
        val gridContinue:(()->Boolean)?=if(grid==null)null else ({
            svc.observedGridRun==run&&svc.gridExternalLoss!=run&&AutoAccessibilityService.currentRunId==run&&!AutoAccessibilityService.stopRequested&&
                CheckinRuntime.activeApp==null&&CheckinRuntime.ownership.owner()?.run==run&&DayFirstReservation.current(dayProof,entry=false)&&
                AccountSafetyStore.changeSerial==grid.scene.safety&&grid.ongoing()})
        val gridQuick:(()->Boolean)?=gridContinue?.let{alive->{alive()&&DayFirstGrid.newUnitRoom(TomorrowClock.nowMinute())}}
        val perUnit:(suspend ()->Boolean)?=if(grid!=null)suspend{
            AutoAccessibilityService.currentRunId==run&&!AutoAccessibilityService.stopRequested&&CheckinRuntime.activeApp==null&&
                CheckinRuntime.ownership.owner()?.run==run&&TokyoDate.of()==day&&TomorrowClock.nowMinute()<FixedSweepPlan.TM_CUTOFF&&
                DayFirstReservation.again(svc,dayProof)&&gridQuick?.invoke()==true
        }else if(manual==null)null else suspend{
            manualLive?.invoke()==true&&kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){
                ManualTomorrow.read(svc,svc,run,afterClaim=true).context==manual
            }&&manualLive?.invoke()==true
        }
        val pass = ReserveDay.begin(day, run,perUnit,gridQuick,gridContinue)
        val port = EngineTomorrowPort(engine, svc, day, run, pass,manualLive,grid!=null)
        var begun = false
        val ranSummary = try {
            // Codex review B12: the day is marked as this run's (not complete) before any work; a pass that could not mark it
            // never ends as complete. B13: inside the try, so a throw still releases ReserveDay (finally).
            // B13: an older coroutine that reaches this after a reconnect (a newer run current) never marks the day.
            check(AutoAccessibilityService.currentRunId == run) { "tomorrow_run_not_current" }
            begun = if(manual==null)TomorrowReserveLog.begin(svc, day, pass.target, run) else manualLive?.invoke()==true
            check(begun) { "tomorrow_log_begin_failed" }
            grid?.onBegin?.invoke()
            check(!MaxBoostCoordinator.visible(svc)) { "max_boost_dialog_open_before_tomorrow_pass" }
            TomorrowReserveRunner(port, TomorrowReserveStore.of(svc), settings, day, run,onlyOpenCategories=manual!=null||grid!=null,grid=grid!=null).run()
        } finally {
            ReserveDay.end(pass)
        }
        // Codex review B9: a stop, a date change or a swallowed navigation failure after the last page (detail close, the
        // way back) never leaves the pass saved as complete.
        // Codex review B11: also a newer run, a safety hold or an abort (each of them skips the way back to 「今日」 below).
        fun final(s: TomorrowSummary) = if (TomorrowLogPolicy.stopped(AutoAccessibilityService.stopRequested, TokyoDate.of() == day, port.failed,
                AutoAccessibilityService.currentRunId == run, AccountSafetyStore.pending(svc) != null, engine.limitedAbort) || !begun) s.copy(stoppedEarly = true) else s
        var summary = final(ranSummary)
        var resetFailed=false
        // Review P1-6 + R5b review 2/3: only a pass that ended normally (no early stop, no exception, no swallowed navigation
        // failure), is still the current run, on ANA's own page and with no safety hold, tidies up; an unfinished pass keeps
        // its scene for the lock-only exit.
        if (manual==null && grid==null && summary.ran && !summary.stoppedEarly && !port.failed && AutoAccessibilityService.currentRunId == run &&
            AccountSafetyStore.pending(svc) == null && !RewardClaimPolicy.nativeRetained(svc,day)&&!engine.limitedAbort) {
            // Codex review B10: a way back to 「今日」 that failed, threw or timed out is reported (never swallowed as done).
            val back = runCatching { kotlinx.coroutines.withTimeoutOrNull(30_000L) { engine.tomorrowResetToToday() } }
                .getOrElse { if (it is kotlinx.coroutines.CancellationException) throw it; false } == true
            if (!back) { resetFailed=true;Logger.w("TOMORROW", "run=$run back_to_today_not_verified"); summary = summary.copy(stoppedEarly = true) }
        }
        summary = final(summary) // the way back to 「今日」 may itself be stopped
        // Codex review B10: the last check and the save under the lock requestStop takes; a save that did not reach the disk is
        // put back as not complete. The evidence file is written after it, from the very same summary.
        // Codex review B11: one commit under the lock; the rewrite as not complete (the safe direction) runs after it, so a stop
        // waits for at most one small write. A rewrite that also fails is logged and put in the evidence as not saved.
        // A voluntary extra pass never replaces the source daily/evening summary, modifies its 1007, or signs another ticket.
        // Card/category work was recorded by the original target-day stores. Keep this pass's own separate terminal evidence.
        if(manual!=null){
            summary=ManualTomorrowPolicy.terminal(final(summary)){
                !port.stopped()&&perUnit?.invoke()==true&&ManualTomorrow.navigationFrame(svc)!=null&&!port.stopped()
            }
            val at=System.currentTimeMillis();val cats=JSONArray();val rows=JSONArray()
            summary.pages.forEach{cats.put(JSONObject().put("cat",it.cat.name).put("result",it.result).put("videos",it.videos))}
            summary.outcomes.forEach{rows.put(JSONObject().put("cat",it.card.page.name).put("keyHash",DayReviewFacts.sha(it.id)).put("result",it.result))}
            val evidence=JSONObject().put("day",day).put("target",pass.target).put("run",run).put("sourceDigest",manual.src.digest)
                .put("at",at).put("complete",summary.complete).put("held",summary.held).put("pages",cats).put("outcomes",rows)
            Evidence.write(svc,"manual_tomorrow_"+run+"_"+at+".json",evidence.toString(2))
            Logger.i("TOMORROW","END run=$run source=manual target="+summary.target+" reportedComplete="+summary.complete)
            return summary
        }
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
            .put("period", o.card.period.orEmpty()).put("title", o.card.title)
            .put("fixedCardPeriodKey",Cards.fromTitle(o.card.title)?.let{FixedCardCoverage.key(summary.target,o.card.page,it,o.card.period)})) }
        val pages = JSONArray(); summary.pages.forEach { pages.put(JSONObject().put("cat", it.cat.name).put("result", it.result).put("videos", it.videos)) }
        val terminalAt=System.currentTimeMillis()
        val terminalName="tomorrow_${run}_${terminalAt}.json"
        val terminalText=JSONObject().put("day", day).put("target", summary.target).put("run", run)
            .put("ran", summary.ran).put("complete", summary.complete).put("logSaved", saved).put("logFirstCommit", firstSaved).put("pages", pages).put("outcomes", rows)
            .put("fixedSweepScope",DayReviewFacts.sha(DayReviewFacts.scope(settings))).toString(2)
        Evidence.write(svc,terminalName,terminalText)
        // This is a committed business terminal, NOT proof the outer controller has already released its lease/locked.
        if(firstSaved&&saved&&summary.ran)UnifiedSweepJournal.tomorrow(svc,day,summary.target,run,terminalAt,terminalName,terminalText)
        if(onPartial!=null&&firstSaved&&saved&&summary.ran&&!summary.complete&&summary.supportsExistingLocalReview&&
            !resetFailed&&!port.failed&&!port.stopped()&&!engine.limitedAbort&&summary.pages.none{it.result in setOf("STOPPED","SCAN_FAILED","PREPARE_FAILED","UNREADABLE","LOCKED_EMPTY","EMPTY_UNCONFIRMED","UNLOCK_NOT_STARTED")}){
            val unresolved=summary.outcomes.filter{it.result in setOf("JOIN_UNCLEAR","UNCONFIRMED","PARTIAL")}
            val blockedCategories=summary.pages.count{it.result in setOf("UNLOCK_UNCONFIRMED","UNLOCK_STUCK","LOCKED_VIDEO_USED")}
            if(unresolved.isNotEmpty()||blockedCategories>0){
                val keys=unresolved.filter{it.result!="JOIN_UNCLEAR"}.mapNotNull{TomorrowReservePolicy.list(it.card,summary.target,settings).card?.key}.distinct().take(16)
                onPartial(DayReviewFacts.End(run,day,summary.target,terminalAt,terminalName,DayReviewFacts.sha(terminalText),summary.reserved,unresolved.size,keys,blockedCategories))
            }
        }
        Logger.i("TOMORROW", "END run=$run target=${summary.target} " + summary.line())
        return summary
    }
}
