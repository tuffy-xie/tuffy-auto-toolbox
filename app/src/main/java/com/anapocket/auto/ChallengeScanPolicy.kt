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
    private val knownNonDaily=Regex("1週間|毎週|1[ヶか]月|毎月")
    fun onlyKnownNonDaily(nativeTitles:List<String>)=nativeTitles.isNotEmpty()&&nativeTitles.all{knownNonDaily.containsMatchIn(it)}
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
    fun decide(pass:Int,planKeys:List<String>,attempted:Set<String>,retryable:Set<String>,exempt:Set<String>):Step {
        val open=planKeys.distinct().filter{it !in exempt}
        val process=open.filter{it !in attempted||it in retryable}
        val review=open.filter{it in attempted&&it !in retryable}
        return when {
            process.isEmpty()&&review.isEmpty()->Step(Verdict.PASS,emptyList(),emptyList())
            process.isEmpty()->Step(Verdict.PENDING_REVIEW,emptyList(),review)
            pass>=MAX_PASSES->Step(Verdict.NO_PROGRESS,emptyList(),open)
            else->Step(Verdict.PROCESS,process,review)
        }
    }
    /** The column's status input: anything but a verified PASS keeps it partial. */
    fun pending(verdict:Verdict?)=verdict!=Verdict.PASS
}

/** Equality to today's native task date, never <= today or the in-progress total. */
object ParticipatingDayPolicy {
    fun current(nativeTaskDate:String?,date:String)=DailyCardDeadline.matches(nativeTaskDate,date)
    /** Required keys expand read-only recovery inspection, never the user's acquisition selection. */
    fun inspect(nativeTaskDate:String?,date:String,key:String,selected:Boolean,meters:Int?,maxMeters:Int,requiredKeys:Set<String>) =
        current(nativeTaskDate,date)&&meters!=null&&(key in requiredKeys||selected&&meters<=maxMeters)
}

/** Preserving reconciliation is distinct from resetting a disposable scan projection. */
object ChallengeScanEntryPolicy {
    fun preservingReview(challengePending:Boolean,running:Boolean,dailyPending:Boolean,sdk:Boolean,risk:Boolean)=
        challengePending&&!running&&!dailyPending&&!sdk&&!risk
}
