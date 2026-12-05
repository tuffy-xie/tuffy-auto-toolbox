package com.anapocket.auto

enum class ChallengeScanStatus { NOT_SCANNED, SCANNING, SCAN_FAILED, NO_ELIGIBLE_TASK, TASKS_AVAILABLE, PARTIALLY_COMPLETED, COMPLETED, BLOCKED }
object ChallengeScanPolicy {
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
    fun decide(pass:Int,planKeys:List<String>,attempted:Set<String>,retryable:Set<String>,exempt:Set<String>,unclear:List<String> = emptyList()):Step {
        val open=planKeys.distinct().filter{it !in exempt}
        val process=open.filter{it !in attempted||it in retryable}
        val review=open.filter{it in attempted&&it !in retryable}+unclear.distinct().map{UNCLEAR_PREFIX+it}
        return when {
            process.isEmpty()&&review.isEmpty()->Step(Verdict.PASS,emptyList(),emptyList())
            process.isEmpty()->Step(Verdict.PENDING_REVIEW,emptyList(),review)
            pass>=MAX_PASSES->Step(Verdict.NO_PROGRESS,emptyList(),open+unclear.distinct().map{UNCLEAR_PREFIX+it})
            else->Step(Verdict.PROCESS,process,review)
        }
    }
    const val UNCLEAR_PREFIX="UNCLEAR|"
    /** The column's status input: anything but a verified PASS keeps it partial. */
    fun pending(verdict:Verdict?)=verdict!=Verdict.PASS
}

/** A complete snapshot of one column: the eligible cards (distance only) and the same-day candidates it could not place. */
data class ColumnScan<C>(val cards:List<C>,val unclear:List<String> = emptyList())
/** [verdict] null = no final complete re-scan (stopped, column left early): never a PASS. */
data class ColumnSweepResult(val verdict:ColumnSweepPolicy.Verdict?,val pendingReview:List<String>,val passes:Int,val firstAttempts:Int)
enum class CardStep { NEXT, STOP_COLUMN }

/**
 * The production column loop (ChallengeBoost.run) and the acceptance tests share this runner (Codex review 12/06 D):
 * scan → process → re-scan until [ColumnSweepPolicy] stops it. [allCards]=false keeps the pilot path: the first fresh
 * card of one snapshot, no verdict, no ledger lookups. [scan] throws on an incomplete list.
 */
class ColumnSweepRunner<C>(private val key:(C)->String) {
    suspend fun run(allCards:Boolean,attempted:MutableSet<String>,scan:suspend()->ColumnScan<C>,
        mayRetry:(C)->Boolean,exempt:(C)->Boolean,live:()->Boolean,process:suspend(C)->CardStep,recheck:suspend()->Unit,
        onStep:(Int,ColumnSweepPolicy.Step)->Unit={_,_->}):ColumnSweepResult {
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
            unclearSeen.addAll(s.unclear)
            // Codex review B4–B5: cleared only by a later read that placed the title as today's card.
            unclearSeen.removeAll(s.cards.map{key(it).substringAfter('|')}.toSet()-s.unclear.toSet())
            val exemptKeys=s.cards.filter(exempt).map(key).toSet()
            val retry=s.cards.filter{key(it) in attempted&&key(it) !in retried&&key(it) !in exemptKeys&&mayRetry(it)}.map(key).toSet()
            val step=ColumnSweepPolicy.decide(pass,s.cards.map(key),attempted,retry,exemptKeys,unclearSeen.toList())
            onStep(pass,step)
            if(step.verdict!=ColumnSweepPolicy.Verdict.PROCESS)return ColumnSweepResult(step.verdict,step.pendingReview,pass,first)
            for(card in s.cards.filter{key(it) in step.process}){
                if(!live())return ColumnSweepResult(null,step.pendingReview,pass,first)
                if(key(card) in attempted)retried.add(key(card)) else {attempted.add(key(card));first++}
                if(process(card)==CardStep.STOP_COLUMN)return ColumnSweepResult(null,step.pendingReview,pass,first)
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
    fun read(entries:List<NativeCardText>,date:String,selected:Cat?,maxMeters:Int?):TodayColumnRead {
        val cards=ArrayList<ChallengeCard>();val unclear=ArrayList<String>();val fixed=ArrayList<String>()
        for(e in entries){
            val title=Dist.normalize(e.title).trim()
            val card=Cards.fromTodayTitle(e.title)
            val readable=DailyCardDeadline.readable(e.deadline)
            val today=readable&&DailyCardDeadline.matches(e.deadline,date)
            if(today&&card!=null){cards.add(if(selected==null)card else card.copy(cat=selected));continue}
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
     * Over a whole scan: a title whose deadline was absent is cleared only by placing today's card of that title (a card
     * cut at the screen edge is read later); a fixed one is never cleared; another day's same title clears nothing.
     */
    fun stillUnclear(unclearSeen:Collection<String>,fixedSeen:Collection<String>,placedTitles:Collection<String>)=
        (fixedSeen+unclearSeen.filter{it !in placedTitles}).distinct()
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
    private val OPEN=setOf("LOCAL_FAILURE","UNCERTAIN")
    /** A provisional 待核実 written when a scan first finds an unplaced title; [CLEARED] closes it after a later placement. */
    const val PROVISIONAL="column_scan_not_placed_provisional"
    const val CLEARED="CLEARED"
    /**
     * Each key's last outcome. INSPECTING is only a step; SKIPPED dispatched nothing (Codex review B4), so it never closes an
     * earlier open outcome of that key. A failure JOINED on its retry is not open.
     */
    private fun lastByKey(journal:org.json.JSONArray?):Collection<org.json.JSONObject>{
        val last=LinkedHashMap<String,org.json.JSONObject>()
        for(i in 0 until (journal?.length()?:0)){
            val r=journal!!.optJSONObject(i)?:continue
            val o=r.optString("outcome")
            if(o=="INSPECTING")continue
            if(o=="SKIPPED"&&last[r.optString("key")]?.optString("outcome") in OPEN)continue
            last[r.optString("key")]=r
        }
        return last.values
    }
    /** The open rows of an earlier journal, copied into a new run's journal so a stopped or partial run never drops them. */
    fun open(journal:org.json.JSONArray?):List<org.json.JSONObject> = lastByKey(journal).filter{it.optString("outcome") in OPEN}
    /** The key's last outcome row (same reading as [open]), or null. */
    fun last(journal:org.json.JSONArray?,key:String):org.json.JSONObject? = lastByKey(journal).firstOrNull{it.optString("key")==key}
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
        openInScope(journal,scope).map{r->(card(r)?.let{it.cat.name+" · "+it.title}?:r.optString("key"))+"（"+r.optString("outcome")+"，待核实）"}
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

/** Preserving reconciliation is distinct from resetting a disposable scan projection. */
object ChallengeScanEntryPolicy {
    fun preservingReview(challengePending:Boolean,running:Boolean,dailyPending:Boolean,sdk:Boolean,risk:Boolean)=
        challengePending&&!running&&!dailyPending&&!sdk&&!risk
}
