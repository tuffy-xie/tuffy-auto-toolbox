package com.anapocket.auto

enum class ChallengeScanStatus { NOT_SCANNED, SCANNING, SCAN_FAILED, NO_ELIGIBLE_TASK, TASKS_AVAILABLE, PARTIALLY_COMPLETED, COMPLETED, BLOCKED }
object ChallengeScanPolicy {
    /** Evaluated only after the exact official selected list was verified and re-observed at this position. */
    internal fun verifiedCurrentListTop(officialEmpty:Boolean,scrollable:Boolean,forward:Boolean,backward:Boolean)=
        !backward&&(officialEmpty||scrollable&&forward)
    /**
     * 11/29 03:52–06:23: after every MOV_ANY daily had been joined the filtered list held only the weekly
     * 「【毎週月曜日更新】…1週間で500km」 card (not a daily), with no 参加可能なチャレンジはありません; three retries each spent
     * 60 s scrolling it and ended filtered_scan_time_budget_exhausted. Native card titles on a list that has stopped are
     * proof the list was read, even when none of them is a daily.
     */
    fun verifiedJoinableEnd(stable:Int,canForward:Boolean,loading:Boolean,observedTitles:Int,officialEmpty:Boolean,nativeCardsRendered:Boolean=false)=
        stable>=3&&!canForward&&!loading&&(observedTitles>0||officialEmpty||nativeCardsRendered)
    /**
     * Review I3: "cards rendered" only proves an empty daily list when EVERY native title on screen is positively a
     * non-daily (weekly/monthly) challenge. A title the parser could not place (a changed date format, a card outside
     * the read band) keeps the scan open, so a misread list can never be recorded as "nothing to join".
     */
    /**
     * 12/03 00:08: an AppLovin MAX native ad (max_native_ad_view, MBridge video inside) sat at the end of the WALK list.
     * Its video bar mbridge_progress is a ProgressBar, so the list was read as still loading: the list no longer offered
     * scroll-forward and had stopped, yet 14 swipes ran until filtered_scan_time_budget_exhausted and every travel
     * category was skipped. A progress bar inside an ad card, or owned by an ad SDK, is the ad's own playback, not ANA
     * loading the list. Any other spinner still keeps the scan open.
     */
    data class ScanNode(val className:String?,val id:String?,val left:Int,val top:Int,val right:Int,val bottom:Int)
    private fun suffix(id:String?)=id?.substringAfterLast('/').orEmpty()
    private val loadingIds=setOf("loading","progress","progress_bar")
    private val adSdkPrefixes=listOf("mbridge_","applovin_","al_","tt_","pangle_","ia_","fyber_","unity_","gma_","five_","ogury_","vungle_")
    fun adContainer(id:String?)=suffix(id).let{it=="max_native_ad_view"||it.contains("native_ad_view")}
    private fun adSdkNode(id:String?)=suffix(id).let{s->adSdkPrefixes.any{s.startsWith(it)}}
    private fun loadingNode(n:ScanNode)=n.className=="android.widget.ProgressBar"||suffix(n.id) in loadingIds
    private fun inside(o:ScanNode,n:ScanNode)=n.left>=o.left&&n.top>=o.top&&n.right<=o.right&&n.bottom<=o.bottom
    fun listLoading(visible:List<ScanNode>):Boolean {
        val ads=visible.filter{adContainer(it.id)}
        return visible.any{n->loadingNode(n)&&!adSdkNode(n.id)&&ads.none{inside(it,n)}}
    }
    /** Same weekly/monthly markers as the card parser (Codex review 12/06 C). */
    fun onlyKnownNonDaily(nativeTitles:List<String>)=nativeTitles.isNotEmpty()&&nativeTitles.all{Cards.NON_DAILY.containsMatchIn(it)}
    fun reusable(status: ChallengeScanStatus, scannedKm: Int, currentKm: Int, bothLists: Boolean, pending: Boolean): Boolean =
        status in setOf(ChallengeScanStatus.COMPLETED, ChallengeScanStatus.NO_ELIGIBLE_TASK) && bothLists &&
            currentKm > 0 && scannedKm == currentKm && !pending
    fun finish(exhausted: Boolean, participating: Boolean, stopped: Boolean, sameDate: Boolean, eligible: Int, pending: Boolean): ChallengeScanStatus = when {
        stopped || !sameDate || !exhausted || !participating -> ChallengeScanStatus.SCAN_FAILED
        pending -> ChallengeScanStatus.PARTIALLY_COMPLETED
        eligible == 0 -> ChallengeScanStatus.NO_ELIGIBLE_TASK
        else -> ChallengeScanStatus.COMPLETED
    }
    fun mayReset(running: Boolean, unresolved: Boolean, sdk: Boolean) = !running && !unresolved && !sdk
    fun label(status: ChallengeScanStatus) = when(status) {
        ChallengeScanStatus.NOT_SCANNED -> "尚未扫描"
        ChallengeScanStatus.SCANNING -> "正在扫描"
        ChallengeScanStatus.SCAN_FAILED -> "扫描失败，可重试"
        ChallengeScanStatus.NO_ELIGIBLE_TASK -> "当前官方暂无符合所选条件的可接取任务"
        ChallengeScanStatus.TASKS_AVAILABLE -> "存在可接任务"
        ChallengeScanStatus.PARTIALLY_COMPLETED -> "部分完成"
        ChallengeScanStatus.COMPLETED -> "可接取列表扫描完成，Boost另行核对"
        ChallengeScanStatus.BLOCKED -> "扫描受阻，需核对"
    }
}

/**
 * 12/06 user acceptance (栏目复查为准): a column passes only when a complete fresh 参加可能 snapshot, read AFTER processing,
 * holds no eligible card that is still actionable. Business state comes from ANA's own lists, not from local records:
 * a joined card has left the joinable list and is never joined again; a card with no local record is simply processed.
 * A card still joinable after its attempt is either retried once (nothing was dispatched, or the re-join rule allows it)
 * or kept as 待核实 without blocking any other card. Incomplete scans, leftovers and passes without progress never pass.
 */
object ColumnSweepPolicy {
    const val MAX_PASSES=4
    enum class Verdict { PROCESS, PASS, PENDING_REVIEW, NO_PROGRESS }
    data class Step(val verdict:Verdict,val process:List<String>,val pendingReview:List<String>)
    /**
     * [planKeys] eligible keys (distance only) of a complete fresh joinable snapshot; [attempted] keys already processed
     * this run; [retryable] attempted keys that may be tried once more; [exempt] keys deliberately never joined here
     * (last evening's reservation hand-over): neither processed nor counted against the column.
     */
    /** [unclear] same-day candidates of the snapshot that could not be placed (Codex review 12/06 A): never a PASS. */
    fun decide(pass:Int,planKeys:List<String>,attempted:Set<String>,retryable:Set<String>,exempt:Set<String>,
        unclear:List<String> = emptyList(),deferred:Set<String> = emptySet()):Step {
        val open=planKeys.distinct().filter{it !in exempt}
        // H14 cross-day (user 12/06 「待核实的不能隐去」): last evening's reservation is still never joined here, but a card of its
        // key that ANA lists as joinable TODAY shows that reservation is not today's confirmed card (attribution / identity
        // unproven, or a second instance): 待核実, listed, never a PASS.
        val held=planKeys.distinct().filter{it in exempt}
        val process=open.filter{it !in deferred&&(it !in attempted||it in retryable)}
        val review=open.filter{it in deferred||it in attempted&&it !in retryable}+held+unclear.distinct().map{UNCLEAR_PREFIX+it}
        return when {
            process.isEmpty()&&review.isEmpty()->Step(Verdict.PASS,emptyList(),emptyList())
            process.isEmpty()->Step(Verdict.PENDING_REVIEW,emptyList(),review)
            pass>=MAX_PASSES->Step(Verdict.NO_PROGRESS,emptyList(),open+held+unclear.distinct().map{UNCLEAR_PREFIX+it})
            else->Step(Verdict.PROCESS,process,review)
        }
    }
    const val UNCLEAR_PREFIX="UNCLEAR|"
    /** The column's status input: anything but a verified PASS keeps it partial. */
    fun pending(verdict:Verdict?)=verdict!=Verdict.PASS
}

/** A complete snapshot of one column: the eligible cards (distance only) and the same-day candidates it could not place. */
data class ColumnScan<C>(val cards:List<C>,val unclear:List<String> = emptyList())

/** Aggregate observation for one exact TODAY menu scope. Never a per-card receipt or a dispatch permission. */
internal object TodayMenuProof {
    enum class State { EMPTY, REMAINING, UNKNOWN }
    data class Scope(val day:String,val category:Cat,val cap:Int)
    fun inEffectiveRange(cap:Int?,settingsCap:Int?,meters:Int?):Boolean =
        meters!=null&&meters>0&&cap!=null&&settingsCap!=null&&meters<=minOf(cap,settingsCap)
    data class Result(val scope:Scope,val state:State,val fingerprint:String?=null) {
        val proven get()=state!=State.UNKNOWN&&fingerprint!=null
    }
    fun decide(scope:Scope,scan:ColumnScan<ChallengeCard>,full:Boolean,freshDay:Boolean,
        live:Boolean,emptyTail:Boolean):Result {
        if(!live||scope.cap<=0||!full||!freshDay||scan.unclear.isNotEmpty()||
            scan.cards.any{it.cat!=scope.category||it.meters?.let{m->m>0&&m<=scope.cap}!=true})return Result(scope,State.UNKNOWN)
        if(scan.cards.isEmpty())return if(emptyTail)Result(scope,State.EMPTY,"empty") else Result(scope,State.UNKNOWN)
        // Opaque menu labels for exact coverage and counting only, not stable cross-scan business identifiers.
        val hashes=scan.cards.map{card->
            java.security.MessageDigest.getInstance("SHA-256").digest(card.key.toByteArray(Charsets.UTF_8))
                .joinToString(""){"%02x".format(it.toInt() and 255)}
        }.distinct().sorted()
        if(hashes.size!=scan.cards.size)return Result(scope,State.UNKNOWN)
        return Result(scope,State.REMAINING,hashes.joinToString("+"))
    }
    /** The official menu fact survives inability to navigate further; it grants no UI action by itself. */
    suspend fun finishVerifiedEmpty(day:String,caps:Map<Cat,Int>,witness:(Cat)->Result?,
        mayNavigate:suspend()->Boolean):RoutineStepResult? {
        if(caps.isEmpty()||!caps.all{(cat,cap)->witness(cat)?.let{
            it.scope==Scope(day,cat,cap)&&it.proven&&it.state==State.EMPTY
        }==true})return null
        val summary=caps.entries.joinToString("; "){(cat,cap)->cat.name+" "+cap+"m EMPTY"}
        return guardVerifiedEmptyExit(RoutineStepResult("DONE","Today joinable menu: "+summary),mayNavigate)
    }

    suspend fun guardVerifiedEmptyExit(result:RoutineStepResult,mayNavigate:suspend()->Boolean):RoutineStepResult {
        val safe=try{mayNavigate()}catch(e:kotlinx.coroutines.CancellationException){throw e}
                 catch(_:RuntimeException){false}
        return if(safe)result else NativeResumeEpisode.hold().copy(detail=result.detail+"; safe continuation not verified")
    }

    /** The next native page must start with the same ordered suffix, once on both pages. */
    fun overlaps(before:List<String>,after:List<String>):Boolean =
        before.isNotEmpty()&&after.isNotEmpty()&&before.all{it.isNotBlank()}&&after.all{it.isNotBlank()}&&
            before.size==before.distinct().size&&after.size==after.distinct().size&&
            (1..minOf(before.size,after.size)).any{n->before.takeLast(n)==after.take(n)}
    class NativeCoverage {
        private var expectedCount:Int?=null
        private val rows=linkedMapOf<Int,String>()
        private var invalid=false
        fun page(count:Int?,marks:List<String>){
            if(count==null||count !in 1..256||expectedCount?.let{it!=count}==true||marks.isEmpty()){
                invalid=true;return
            }
            expectedCount=count
            val ordered=marks.mapNotNull{m->m.substringBefore('|').toIntOrNull()?.let{it to m}}
            if(ordered.size!=marks.size||ordered.any{it.first !in 0 until count}||
                ordered.zipWithNext().any{(a,b)->b.first!=a.first+1}){invalid=true;return}
            for((i,m) in ordered)if(rows.putIfAbsent(i,m)?.let{it!=m}==true)invalid=true
        }
        fun whole()=!invalid&&expectedCount?.let{rows.keys==(0 until it).toSet()}==true
    }
    fun disappeared(before:String?,after:String?):Boolean {
        if(before==null||after==null||before=="empty")return false
        fun ids(s:String)=s.split("+").filter{it.length==64&&it.all{c->c in "0123456789abcdef"}}.toSet()
        val old=ids(before)
        val next=ids(after)
        return old.isNotEmpty()&&(after=="empty"||next.isNotEmpty()&&next.size<old.size)
    }
}

/** Native semantic identity for empty-only evidence; a visible unlabeled or ambiguous selection is not identity. */
internal object NativeColumnCategory {
    data class Role(val enabled:Boolean,val text:String?,val description:String?)
    fun selected(roles:List<Role>):Cat? {
        val role=roles.singleOrNull()?.takeIf{it.enabled}?:return null
        val label=listOfNotNull(role.text,role.description).map{it.trim()}.filter{it.isNotBlank()}.distinct().singleOrNull()
        return Cat.ofJp(label)
    }
}
/** Last measured frame that actually belonged to the complete scan, not a later same-category list guess. */
internal data class NativeColumnTail(val stamp:SharedChallengeContinuation.ListStamp,val generation:Long,val revision:Long,
    val nativeFields:String,val nativeSelection:Cat?=null) {
    fun matches(current:SharedChallengeContinuation.ListStamp?,currentGeneration:Long,currentRevision:Long,
        fields:String?)=current==stamp&&generation==currentGeneration&&revision==currentRevision&&
            nativeFields.isNotBlank()&&nativeFields==fields
}
/** [verdict] null = no final complete re-scan (stopped, column left early): never a PASS. */
data class ColumnSweepResult(val verdict:ColumnSweepPolicy.Verdict?,val pendingReview:List<String>,val passes:Int,val firstAttempts:Int)
enum class CardStep { NEXT, STOP_COLUMN, NO_CARD_INPUT, NO_CARD_INPUT_STOP, CARD_INPUT_UNCERTAIN, CARD_INPUT_UNCERTAIN_STOP }

internal fun cardScopeStopped(proofDriven:Boolean)=if(proofDriven)CardStep.NO_CARD_INPUT_STOP else CardStep.STOP_COLUMN

internal fun todayCardOpenStep(result:OrdinaryCardOpen.Result,verifiedList:Boolean)=when{
    result.provesNoCardInput()->if(verifiedList)CardStep.NO_CARD_INPUT else CardStep.NO_CARD_INPUT_STOP
    else->if(verifiedList)CardStep.CARD_INPUT_UNCERTAIN else CardStep.CARD_INPUT_UNCERTAIN_STOP
}

/** Category/read failures below this boundary precede any physical card action. */
internal suspend fun todayPreCardFailure(enteredCardPath:Boolean,hardHold:Boolean,
    verifyCurrentList:suspend()->Boolean):CardStep? {
    if(enteredCardPath)return null
    return todayCardOpenStep(OrdinaryCardOpen.Result.REFUSED_BEFORE_INPUT,!hardHold&&verifyCurrentList())
}

/** Run-local only: an issued or uncertain card action cannot be reissued in this live sweep. */
class TodayCardInputs {
    private val uncertain=mutableSetOf<String>()
    fun hold(key:String){uncertain.add(key)}
    fun deferred(key:String)=key in uncertain
}

/** An actual exceptional UI handback discards the previous runner, not merely its next index. */
internal object RebasedColumnSweep {
    /** One final precommit opportunity. Nothing here grants permission to open an unproved view. */
    class LateReturn<T> {
        private var used=false
        suspend fun take(live:()->Boolean,read:suspend ()->T?):T? {
            if(used||!live())return null
            val candidate=read()?:return null
            if(!live())return null
            used=true
            return candidate
        }
    }
    fun frozenScopeValid(admittedRevision:Long,currentRevision:Long,liveSettingsMatch:Boolean)=
        liveSettingsMatch&&admittedRevision==currentRevision
    data class Route<T>(val token:String,val list:T)
    /** Find the current foreground, not whichever category most recently yielded an empty observation. */
    suspend fun lateRoute(token:String,day:String,allowed:Set<Cat>,live:()->Boolean,
        measure:suspend (Set<Cat>)->CurrentOfficialResume.ListReturn?,
        hasCandidate:suspend (CurrentOfficialResume.ListReturn)->Boolean):Route<CurrentOfficialResume.ListReturn>? {
        if(token.isBlank()||allowed.isEmpty()||!live())return null
        val current=measure(allowed)?.takeIf{it.id>=0&&it.day==day&&it.cat in allowed&&it.position.isNotBlank()}
            ?:return null
        if(!live()||!hasCandidate(current)||!live()||measure(setOf(current.cat))!=current||!live())return null
        return Route(token,current)
    }
    /** A locally pinned viewport can only refine the queue that actually observed it. */
    fun <T> routeFor(token:String?,late:Route<T>?,returned:T?,applies:(T)->Boolean):Route<T>? {
        if(token.isNullOrBlank())return null
        return late?.takeIf{it.token==token&&applies(it.list)}
            ?:returned?.takeIf(applies)?.let{Route(token,it)}
    }
    suspend fun <T,R> run(allCards:Boolean,initial:Route<T>?,fresh:suspend ()->Route<T>?,
        runPlan:suspend (Route<T>?)->R):R {
        var current=initial
        val used=mutableSetOf<String>()
        initial?.let{used.add(it.token)}
        while(true){
            try{return runPlan(current)}
            catch(_:CurrentOfficialResume.RoutedCurrentWork){
                // A pilot already consumed its one eligible submission opportunity.
                if(!allCards)throw NativeResumeEpisode.PendingOutcome()
                val next=fresh()?:throw NativeResumeEpisode.PendingOutcome()
                if(next.token.isBlank()||!used.add(next.token))throw NativeResumeEpisode.PendingOutcome()
                current=next
            }
        }
    }
}

/**
 * The production column loop (ChallengeBoost.run) and the acceptance tests share this runner (Codex review 12/06 D):
 * scan → process → re-scan until [ColumnSweepPolicy] stops it. [allCards]=false keeps the pilot path: the first fresh
 * card of one snapshot, no verdict, no ledger lookups. [scan] throws on an incomplete list.
 */
class ColumnSweepRunner<C>(private val key:(C)->String) {
    suspend fun run(allCards:Boolean,attempted:MutableSet<String>,scan:suspend()->ColumnScan<C>,
        mayRetry:(C)->Boolean,exempt:(C)->Boolean,live:()->Boolean,process:suspend(C)->CardStep,recheck:suspend()->Unit,
        todayCardInputs:TodayCardInputs?=null,onStep:(Int,ColumnSweepPolicy.Step)->Unit={_,_->}):ColumnSweepResult {
        val retried=mutableSetOf<String>();var pass=0;var first=0
        // Codex review B3: a title found unclear by any scan of this sweep stays 待核实 until a later scan places it as
        // today's card; a re-scan that simply no longer shows it proves nothing.
        val unclearSeen=linkedSetOf<String>()
        while(true){
            val s=scan()
            if(!allCards){
                val card=s.cards.firstOrNull{key(it) !in attempted}
                if(card!=null&&live()){attempted.add(key(card));first++;process(card)}
                return ColumnSweepResult(null,emptyList(),pass,first)
            }
            // Codex review B6 (2): a title one scan of the sweep left unclear stays 待核実 for the whole sweep; a later scan
            // placing a card of the same title may be another instance, so it clears nothing (only the scan itself can, per
            // instance, see [ScanInstanceTrace]).
            unclearSeen.addAll(s.unclear)
            val exemptKeys=s.cards.filter(exempt).map(key).toSet()
            val deferred=s.cards.map(key).filter{todayCardInputs?.deferred(it)==true}.toSet()
            val retry=s.cards.filter{key(it) in attempted&&key(it) !in retried&&key(it) !in exemptKeys&&
                key(it) !in deferred&&mayRetry(it)}.map(key).toSet()
            val step=ColumnSweepPolicy.decide(pass,s.cards.map(key),attempted,retry,exemptKeys,unclearSeen.toList(),deferred)
            onStep(pass,step)
            if(step.verdict!=ColumnSweepPolicy.Verdict.PROCESS)return ColumnSweepResult(step.verdict,step.pendingReview,pass,first)
            val seenInPass=if(todayCardInputs==null)null else mutableSetOf<String>()
            for(card in s.cards.filter{key(it) in step.process}){
                if(!live())return ColumnSweepResult(null,step.pendingReview,pass,first)
                val k=key(card)
                fun debit(){if(k in attempted)retried.add(k) else {attempted.add(k);first++}}
                val budget=todayCardInputs
                if(budget==null){
                    debit()
                    if(process(card)==CardStep.STOP_COLUMN)return ColumnSweepResult(null,step.pendingReview,pass,first)
                }else{
                    if(budget.deferred(k)||seenInPass?.add(k)!=true)continue
                    val outcome=try{process(card)}catch(t:Exception){debit();throw t}
                    when(outcome){
                        CardStep.NO_CARD_INPUT,CardStep.NO_CARD_INPUT_STOP->Unit
                        CardStep.CARD_INPUT_UNCERTAIN,CardStep.CARD_INPUT_UNCERTAIN_STOP->{debit();budget.hold(k)}
                        CardStep.NEXT,CardStep.STOP_COLUMN->debit()
                    }
                    if(outcome==CardStep.STOP_COLUMN||outcome==CardStep.NO_CARD_INPUT_STOP||outcome==CardStep.CARD_INPUT_UNCERTAIN_STOP)
                        return ColumnSweepResult(null,step.pendingReview,pass,first)
                }
            }
            if(!live())return ColumnSweepResult(null,step.pendingReview,pass,first)
            // Always re-read the whole column after processing; a clean pass is never assumed complete.
            recheck();pass++
        }
    }
}

/**
 * One native card of the list as read: its title, its own deadline text, a native km/m unit, its mode icon count.
 * [structureVerified]: unit and icons were read inside a container holding exactly this title and one deadline node;
 * otherwise (Codex review B4) they may belong to a neighbour and are not used to drop a candidate.
 */
data class NativeCardText(val title:String,val deadline:String?,val distanceUnit:Boolean=true,val modeIcons:Int=1,val structureVerified:Boolean=true)
/**
 * Today's cards of one read, and the in-range same-day-looking titles it could not place: [unclear] had no deadline node
 * at all (a later read of the same card may place it), [fixed] showed a deadline text that does not parse, a title that
 * cannot be placed, or no verified own structure (Codex review B5: no later read of a same title clears it).
 */
data class TodayColumnRead(val cards:List<ChallengeCard>,val unclear:List<String>,val fixed:List<String> = emptyList())
/**
 * 12/06 user acceptance + Codex review A: today's cards of the selected column on the selected date only. A card whose
 * deadline is another day (tomorrow's same title included) is not today's; a same-day-looking card that cannot be
 * placed (deadline unreadable or unparsable, title not parsable) is kept as 待核实 and never silently dropped.
 * Codex review round 3 (B-A): another day's card never settles a title; only placing today's card of it does.
 */
object TodayColumnFilter {
    internal fun knownOutsideCategory(title:String,selected:Cat)=
        ChallengeScanPolicy.onlyKnownNonDaily(listOf(title))||Cards.fromTodayTitle(title)?.let{it.cat!=selected}==true
    fun read(entries:List<NativeCardText>,date:String,selected:Cat?,maxMeters:Int?,verifiedCategory:Boolean=false):TodayColumnRead {
        val cards=ArrayList<ChallengeCard>();val unclear=ArrayList<String>();val fixed=ArrayList<String>()
        for(e in entries){
            val title=Dist.normalize(e.title).trim()
            val card=Cards.fromTodayTitle(e.title)
            val readable=DailyCardDeadline.readable(e.deadline)
            val today=readable&&DailyCardDeadline.matches(e.deadline,date)
            if(verifiedCategory&&selected!=null){
                if(e.structureVerified&&(knownOutsideCategory(e.title,selected)||readable&&!today))continue
                if(!e.structureVerified||card==null){fixed.add(title);continue}
                if(today&&card.cat==selected){cards.add(card);continue}
            }else if(today&&card!=null){cards.add(if(selected==null)card else card.copy(cat=selected));continue}
            if(readable&&!today)continue // another day: not this column's card, and not a proof about any other card
            val meters=card?.meters?:Dist.parse(e.title)?.meters
            if(maxMeters!=null&&meters!=null&&meters>maxMeters)continue
            val absent=e.deadline.isNullOrBlank()
            when{
                card!=null&&absent->unclear.add(title)
                card!=null->fixed.add(title) // a deadline text that is not a day
                // Codex review B4: without a verified own container the unit/icons are not this card's: judged by title only,
                // and kept clearable (a later verified read of today's card settles it).
                // Codex review B5: never cleared by another read of the same title (another instance may be the one read).
                !e.structureVerified->if(UnknownDailyCardPolicy.mustReview(e.title,true,1))fixed.add(title)
                UnknownDailyCardPolicy.mustReview(e.title,e.distanceUnit,e.modeIcons)->fixed.add(title)
            }
        }
        return TodayColumnRead(Cards.dedupe(cards),unclear.distinct(),fixed.distinct())
    }
    /**
     * One read (one frame): a title placed and a title unclear in the same frame are two nodes, so two instances; the placed
     * one never clears the unclear one (Codex review B6 (2)). Across the frames of one scan, use [ScanInstanceTrace].
     */
    @Suppress("UNUSED_PARAMETER")
    fun stillUnclear(unclearSeen:Collection<String>,fixedSeen:Collection<String>,placedTitles:Collection<String>)=
        (fixedSeen+unclearSeen).distinct()
}

/**
 * Codex review B6 (2): 待核実 is cleared per instance, never per title. Within one scan (frames in scroll order) a card cut
 * at the bottom edge (deadline unread) is the same instance as a later read of that title only when:
 * - the title is placed as today's card in a later frame, and first placed after it was first unclear (a card already
 *   placed above it is another instance), and last placed after it was last unclear;
 * - no frame of the scan ever showed two nodes of that title at once (two instances on screen: none is proved).
 * A fixed title (unparsable deadline, no verified own structure) is never cleared. Titles seen on screen inside the list
 * but never read in the reading band (a scroll that jumped past them) are kept 待核実 as well. Nothing carries over to
 * another scan: a re-scan never clears what an earlier scan of the sweep left unclear.
 */
class ScanInstanceTrace {
    private val unclearFrames=LinkedHashMap<String,MutableList<Int>>()
    private val placedFrames=HashMap<String,MutableList<Int>>()
    private val multi=HashSet<String>()
    private val fixed=linkedSetOf<String>()
    private val read=HashSet<String>()
    private val seen=linkedSetOf<String>()
    /**
     * Frame [no] (increasing): its filtered [r], the normalized titles of every card node read in the band ([bandTitles],
     * other days' included) and of every title node visible inside the list ([listTitles]).
     */
    /** Codex review B7 (2): per title, frames where one node was in the band and another of it outside at once (count needed). */
    private val splitOpen=HashMap<String,Int>()
    fun frame(no:Int,r:TodayColumnRead,bandTitles:List<String>,listTitles:List<String> = bandTitles){
        for(t in r.unclear)unclearFrames.getOrPut(t){ArrayList()}.add(no)
        for(c in r.cards)placedFrames.getOrPut(c.title){ArrayList()}.add(no)
        fixed.addAll(r.fixed)
        val band=bandTitles.groupingBy{it}.eachCount();val list=listTitles.groupingBy{it}.eachCount()
        band.filter{it.value>1}.keys.let{multi.addAll(it)}
        list.filter{it.value>1}.keys.let{multi.addAll(it)}
        // Codex review B7 (2): the band reading one node of a title never accounts for another node of the same title outside
        // the band in that frame (a tomorrow twin read, today's card below the band). That frame opens a need: a later frame
        // must read as many nodes of the title in the band at once, or the title stays 待核実.
        for((t,n) in list){val b=band[t]?:0
            if(b>=1&&n>b)splitOpen[t]=maxOf(splitOpen[t]?:0,n) else if(splitOpen[t]?.let{b>=it}==true)splitOpen.remove(t)}
        for((t,b) in band)if(splitOpen[t]?.let{b>=it}==true&&(list[t]?:0)<=b)splitOpen.remove(t)
        read.addAll(bandTitles);seen.addAll(listTitles)
    }
    private fun cleared(t:String):Boolean {
        if(t in multi)return false
        val u=unclearFrames[t]?:return true
        val p=placedFrames[t]?:return false
        // Codex review B7 (2): the placement must come in the frame right after its last unclear frame (scroll steps overlap,
        // so the same card cut at the edge is read again there); a placement several frames later may be another card.
        return p.minOrNull()!!>u.minOrNull()!!&&p.maxOrNull()!!>u.maxOrNull()!!&&(u.maxOrNull()!!+1) in p
    }
    /**
     * Seen inside the list, never read in the band, or (Codex review B7 (2)) seen outside the band beside a band read of the
     * same title and never read again with all its nodes in the band; [relevant] keeps titles that could be this column's card.
     */
    fun neverRead(relevant:(String)->Boolean)=(seen.filter{it !in read}+splitOpen.keys).distinct().filter(relevant)
    fun stillUnclear(relevant:(String)->Boolean={true}):List<String> =
        (fixed+unclearFrames.keys.filter{!cleared(it)}+neverRead(relevant)).distinct()
}

/**
 * Codex review B5 (4): one reading of stop/date/blocked for a column's end, so its `column_result`, its scan status and
 * its km coverage never disagree (a stop between two separate readings could log PASS yet write a stopped status).
 */
data class ColumnFinishSnapshot(val stopped:Boolean,val sameDay:Boolean,val blocked:Boolean){
    val live get()=!stopped&&sameDay&&!blocked
    companion object {
        fun take(stopped:Boolean,sameDay:Boolean,blocked:Boolean)=ColumnFinishSnapshot(stopped,sameDay,blocked)
        /** PASS only for a complete all-cards sweep whose final re-scan passed with nothing carried. */
        fun pass(complete:Boolean,allCards:Boolean,verdict:ColumnSweepPolicy.Verdict?,carried:Int)=
            complete&&allCards&&verdict==ColumnSweepPolicy.Verdict.PASS&&carried==0
    }
}

/**
 * Codex review rounds 3–4 (B-B): an unfinished/待核実 card (LOCAL_FAILURE or UNCERTAIN as its last outcome, from an
 * earlier run of today or from this one) that a column's complete final re-scan no longer shows is not inferred as
 * joined: it is carried as 未完成/待核実 before the column's verdict, status and coverage are written. A row whose title
 * cannot be placed (a 未能识别 card) keeps its recorded column, never dropped.
 */
object PreviousPendingPolicy {
    /** Business-open outcomes: an attempt failed or its state is unverified. */
    private val BUSINESS=setOf("LOCAL_FAILURE","UNCERTAIN")
    /**
     * Codex review B6 (1): a card read into a column's plan (PLANNED) or whose processing started (INSPECTING) and that has
     * no later outcome is unfinished too: a stop or an abort between the read and the result never drops it.
     */
    const val PLANNED="PLANNED"
    private val STEP=setOf(PLANNED,"INSPECTING")
    private val OPEN=BUSINESS+STEP
    /** A provisional 待核実 written when a scan first finds an unplaced title; [CLEARED] closes it after a later placement. */
    const val PROVISIONAL="column_scan_not_placed_provisional"
    const val INSTANCE_UNBOUND="instanceUnbound"
    const val OBSERVATION_ID="observationId"
    const val CLEARED="CLEARED"
    fun hasOfficialIdentity(row:org.json.JSONObject)=
        row.optString("date").isNotBlank()&&row.optLong("missionId")>0&&row.optLong("participationId")>0
    fun requiresInstance(row:org.json.JSONObject):Boolean =
        row.optString("outcome") in BUSINESS&&!structural(row)
    /**
     * Each key's last outcome. A plan or processing step (PLANNED / INSPECTING) never supersedes an earlier business-open
     * outcome (the failure keeps its reason), but stays open itself until a result follows (Codex review B6 (1)). SKIPPED
     * dispatched nothing (Codex review B4), so it never closes an earlier business-open outcome; after a plain step it is the
     * card's result. A failure JOINED on its retry is not open.
     */
    private fun lastByKey(journal:org.json.JSONArray?):Collection<org.json.JSONObject>{
        val last=LinkedHashMap<String,org.json.JSONObject>()
        val observations=LinkedHashMap<String,org.json.JSONObject>()
        for(i in 0 until (journal?.length()?:0)){
            val r=journal!!.optJSONObject(i)?:continue
            val o=r.optString("outcome")
            val titleKey=r.optString("key")
            val observationKey=when{
                hasOfficialIdentity(r)->"official:"+r.optString("date")+":"+r.optLong("missionId")+":"+r.optLong("participationId")
                requiresInstance(r)&&r.optString(OBSERVATION_ID).isNotBlank()->"observation:"+r.optString(OBSERVATION_ID)
                requiresInstance(r)&&r.optLong("at")>0->"legacy:"+i
                else->null
            }
            if(observationKey!=null){
                observations[observationKey]=r
                if(last[titleKey]?.optString("outcome") in STEP)last.remove(titleKey)
                continue
            }
            val prev=last[r.optString("key")]?.optString("outcome")
            if(o in STEP&&prev in BUSINESS)continue
            if(o=="SKIPPED"&&prev in BUSINESS)continue
            // Codex B15 install gate (2): a business-open failure that never bound its card instance (nothing submitted) is
            // not closed by a later JOINED of the same key: only same title and date, so it stays 待核実 and holds the column.
            val prevUnbound=prev in BUSINESS&&last[r.optString("key")]?.optBoolean(INSTANCE_UNBOUND)==true
            if(o=="JOINED"&&prevUnbound)continue
            // Codex B16 install gate (1): a later open re-record of the same key (the final column recheck's still_joinable,
            // a cross-run carried row) keeps the unbound mark, so a JOINED after it still cannot close the failure.
            last[r.optString("key")]=if(o in BUSINESS&&prevUnbound&&!r.optBoolean(INSTANCE_UNBOUND))
                org.json.JSONObject(r.toString()).put(INSTANCE_UNBOUND,true) else r
        }
        return observations.values+last.values
    }
    /** The open rows of an earlier journal, copied into a new run's journal so a stopped or partial run never drops them. */
    fun open(journal:org.json.JSONArray?):List<org.json.JSONObject> = lastByKey(journal).filter{it.optString("outcome") in OPEN}
    /** The key's last outcome row (same reading as [open]), or null. */
    fun last(journal:org.json.JSONArray?,key:String):org.json.JSONObject? =
        lastByKey(journal).filter{it.optString("key")==key}.let{rows->
            rows.firstOrNull{requiresInstance(it)}?:rows.lastOrNull()
        }
    /** Codex review B5 (3): an open row written only because a scan could not place the title (no dispatch behind it). */
    fun structural(r:org.json.JSONObject?):Boolean = r!=null&&r.optString("outcome")=="UNCERTAIN"&&
        r.optString("reason").let{it==PROVISIONAL||it.startsWith("column_recheck_not_placed_")}
    /**
     * Codex review B5 (3): a structural 待核実 may be written over nothing or over another structural row, never over a
     * business-open one (a LOCAL_FAILURE, a kept attempt): that one keeps its own reason, so [CLEARED] can never close it.
     */
    fun mayWriteStructural(last:org.json.JSONObject?):Boolean = last==null||last.optString("outcome") !in OPEN||structural(last)
    /** [CLEARED] closes only a structural row (an unplaced title later placed), never a business-open one. */
    fun mayClear(last:org.json.JSONObject?):Boolean = structural(last)
    /** Open rows of one column that carry no dispatch-free reason: kept for the summary, one by one. */
    fun openTitles(journal:org.json.JSONArray?,scope:List<Triple<Cat,Boolean,Int>>):List<String> =
        openInScope(journal,scope).map{r->(card(r)?.let{it.cat.name+" · "+it.title}?:r.optString("key"))+"（"+
            when(r.optString("outcome")){PLANNED->"已识别未处理";"INSPECTING"->"处理中断";else->r.optString("outcome")}+"，待核实）"}
            .groupingBy{it}.eachCount().map{(label,count)->if(count==1)label else "$label · ${count}条"}
    /**
     * Codex review B4: an open row counts for a column only while it is in the user's current scope (the column on, its
     * distance within the current limit, or unknown). Out-of-scope history stays in the journal but holds nothing.
     */
    fun inScope(r:org.json.JSONObject,cat:Cat,on:Boolean,maxMeters:Int):Boolean {
        val rc=card(r)?.cat?:Cat.ofName(r.optString("cat"))
        if(rc!=cat||!on)return false
        val m=if(r.has("meters"))r.optInt("meters",-1) else card(r)?.meters?:-1
        return m<=0||m<=maxMeters
    }
    /** Any open row of [journal] in scope for one of [scope]'s (column, on, maxMeters). */
    fun openInScope(journal:org.json.JSONArray?,scope:List<Triple<Cat,Boolean,Int>>)=
        open(journal).filter{r->scope.any{(c,on,m)->inScope(r,c,on,m)}}
    fun card(r:org.json.JSONObject):ChallengeCard?{
        val t=r.optString("key").substringAfter('|').trim().takeIf{it.isNotEmpty()}?:return null
        val cat=Cat.ofName(r.optString("cat"))?:Cards.fromTodayTitle(t)?.cat?:return null
        return Cards.fromTodayTitle(t)?.copy(cat=cat)?:ChallengeCard(cat,Dist.normalize(t).trim(),Dist.parse(t)?.meters,t)
    }
    /**
     * Open cards of [journal] not in [exclude] (still in the final list, or already listed by this run) for which
     * [unverified] holds (this column, and no verifiable join on the ledger).
     */
    fun carried(journal:org.json.JSONArray?,exclude:Set<String>,unverified:(ChallengeCard)->Boolean):List<ChallengeCard> {
        val out=LinkedHashMap<String,ChallengeCard>()
        for(r in open(journal)){
            val card=card(r)?:continue
            if(card.key in exclude||card.key in out||!unverified(card))continue
            out[card.key]=card
        }
        return out.values.toList()
    }
}

/**
 * Codex review round 3 (1B): the production opener takes a list node only when it is the target card: same full title
 * and distance (and column when filtering), and on the today path its own deadline must be the scan day, so tomorrow's
 * twin above today's card is passed over instead of ending the open.
 */
object ListCardMatch {
    fun opens(label:String,title:String,meters:Int,cat:Cat,applyFilter:Boolean,date:String,deadline:()->String?):Boolean {
        val c=Cards.fromTodayTitle(label)?:return false
        if((applyFilter&&c.cat!=cat)||c.meters!=meters||!Cards.sameListTitle(label,title))return false
        return applyFilter||DailyCardDeadline.matches(deadline(),date)
    }
}

/** Equality to today's native task date, never <= today or the in-progress total. */
object ParticipatingDayPolicy {
    fun current(nativeTaskDate:String?,date:String)=DailyCardDeadline.matches(nativeTaskDate,date)
    /** Required keys expand read-only recovery inspection, never the user's acquisition selection. */
    fun inspect(nativeTaskDate:String?,date:String,key:String,selected:Boolean,meters:Int?,maxMeters:Int,requiredKeys:Set<String>) =
        current(nativeTaskDate,date)&&meters!=null&&(key in requiredKeys||selected&&meters<=maxMeters)
}

/**
 * Codex review B3: a 参加中 card is keyed like the record it is checked against. When exactly one required key carries
 * this same title under another column, that column is used; otherwise the title's own column.
 */
object ParticipatingKeyPolicy {
    fun recorded(card:ChallengeCard,requiredKeys:Set<String>):ChallengeCard{
        if(card.key in requiredKeys)return card
        val cats=requiredKeys.filter{it.substringAfter('|').trim()==card.title.trim()}.mapNotNull{Cat.ofName(it.substringBefore('|'))}.distinct()
        return cats.singleOrNull()?.let{card.copy(cat=it)}?:card
    }
    /** No 参加中 match proves absence only for a title this reading can place; anything else stays UNKNOWN. */
    fun mayProveAbsent(recordedTitle:String)=Cards.fromTodayTitle(recordedTitle)!=null
    /**
     * Codex review B4: the required keys a 参加中 node of this title may be. Its own date unreadable, or one title shared by
     * several required columns, leaves every one of them ambiguous: neither found nor proven absent (kept UNKNOWN).
     */
    fun ambiguous(label:String,deadline:String?,date:String,requiredKeys:Set<String>):Set<String>{
        val c=requiredKeys.filter{Cards.sameListTitle(it.substringAfter('|'),label)}.toSet()
        if(c.isEmpty())return emptySet()
        if(!DailyCardDeadline.readable(deadline))return c
        if(!DailyCardDeadline.matches(deadline,date))return emptySet()
        return if(c.size>1)c else emptySet()
    }
}

/**
 * Codex review B6 (a): which ancestor of a card title owns its fields, from ANA's own semantics and without assuming a
 * fixed depth. Walking up from the title:
 * - the native list itself, or a node containing it, owns nothing (a common ancestor of several cards): NONE;
 * - more than one title below the node: NONE (two cards);
 * - a node ANA marks as a list item, or one holding exactly one deadline: CARD (its fields are this card's; an item with no
 *   deadline is a card cut at the edge, its deadline absent);
 * - more than one deadline: NONE; otherwise UP (keep walking).
 */
object CardOwnershipPolicy {
    enum class Owner { CARD, NONE, UP }

    /** A native click can belong to the title or its proved item, never the list or another ancestor. */
    fun <T> exactAction(title:T,item:T,clickable:(T)->Boolean):T? =
        listOf(title,item).distinct().singleOrNull(clickable)

    /** These fallback probes only read Android nodes; a vanished node cannot be a dispatched card action. */
    internal inline fun <T:Any> readWrappedTodayAction(read:()->T?):T?=try {read()}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:RuntimeException){null}

    /** Check only reciprocal direct membership; other list rows need not expose their contents. */
    internal fun <T:Any> uniquelyMounted(row:T,childCount:Int,directChildAt:(Int)->T?):Boolean {
        // Same supported frame ceiling as Ui.foregroundNodes; independent of the single-card subtree budget.
        if(childCount !in 1..2000)return false
        var found=false
        for(i in 0 until childCount)if(directChildAt(i)==row){
            if(found)return false
            found=true
        }
        return found
    }

    /** A directly owned outer row, not the list and not any arbitrary ancestor of a title. */
    internal fun <T:Any> singleWrappedTodayAction(title:T,period:T,item:T,list:T,
        parent:(T)->T?,isMounted:(T,T)->Boolean,children:(T)->List<T>?,isOwnedNative:(T)->Boolean,
        isTitle:(T)->Boolean,isPeriod:(T)->Boolean,hasPossibleClick:(T)->Boolean,exactRowClick:(T)->Boolean):T? {
        val row=parent(item)?.takeIf{it!=list&&parent(it)==list&&isMounted(list,it)&&exactRowClick(it)}?:return null
        val seen=mutableSetOf<T>()
        var knownTitle:T?=null
        var knownPeriod:T?=null
        fun inspect(n:T,depth:Int,underBody:Boolean):Boolean {
            if(depth>8||seen.size>=96||!seen.add(n)||n==list||!isOwnedNative(n)||n!=row&&hasPossibleClick(n))return false
            val inBody=underBody||n==item
            if(isTitle(n)){if(!inBody||knownTitle!=null)return false;knownTitle=n}
            if(isPeriod(n)){if(!inBody||knownPeriod!=null)return false;knownPeriod=n}
            val parts=children(n)?:return false
            return parts.all{parent(it)==n&&inspect(it,depth+1,inBody)}
        }
        return row.takeIf{inspect(it,0,false)&&item in seen&&knownTitle==title&&knownPeriod==period}
    }

    /** A real list wrapper may be in the native parent chain, but it is never itself a click candidate. */
    fun <T:Any> belongsTo(item:T,list:T,parent:(T)->T?,valid:(T)->Boolean):Boolean {
        var cursor=parent(item)
        repeat(12){
            val n=cursor?:return false
            if(!valid(n))return false
            if(n==list)return true
            cursor=parent(n)
        }
        return false
    }

    /** Repeated observations of one node do not make two cards; genuinely different matches are unsafe. */
    fun <T:Any> unique(candidates:List<T>):T?=candidates.distinct().singleOrNull()

    fun owner(nodeId:String?,collectionItem:Boolean,subtreeIds:List<String?>,pkg:String):Owner {
        val list="$pkg:id/list"
        if(nodeId==list||subtreeIds.any{it==list})return Owner.NONE
        if(subtreeIds.count{it=="$pkg:id/text_name"}!=1)return Owner.NONE
        val periods=subtreeIds.count{it=="$pkg:id/text_period"}
        if(periods>1)return Owner.NONE
        return if(collectionItem||periods==1)Owner.CARD else Owner.UP
    }
}

/**
 * Codex review B6 (5): a 参加中 read proves an absence only when the list was loaded (card nodes rendered), its top was
 * proved by ANA's own list (no backward scroll) and its end too (stable, nothing loading, no forward scroll).
 */
object ParticipatingReadPolicy {
    fun exhausted(topVerified:Boolean,anyCard:Boolean,stable:Int,loading:Boolean,canForward:Boolean)=
        topVerified&&anyCard&&stable>=3&&!loading&&!canForward
}

/** Preserving reconciliation is distinct from resetting a disposable scan projection. */
object ChallengeScanEntryPolicy {
    fun preservingReview(challengePending:Boolean,running:Boolean,dailyPending:Boolean,sdk:Boolean,risk:Boolean)=
        challengePending&&!running&&!dailyPending&&!sdk&&!risk
}
