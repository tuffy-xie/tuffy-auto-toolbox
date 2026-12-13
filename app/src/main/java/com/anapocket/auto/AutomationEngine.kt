package com.anapocket.auto

import com.anapocket.auto.OrdinaryOpenRejectionDiagnostics.Gate as OpenGate

import android.content.Context
import android.graphics.Rect
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay

/** 广告单次观看的结果。严格区分，避免把「页面返回」当成「奖励到账」。 */
enum class AdOutcome {
    REWARD_CONFIRMED, // 积分/计数增长，奖励已独立确认
    WATCH_COMPLETED,  // 观察到结束卡或播放超过阈值，界面已返回
    PAGE_RETURNED,    // 仅界面返回，未观察到完整播放
    TIMEOUT,          // 超时逃生
    NOT_STARTED       // 广告未启动（无库存/已达上限）
}

private enum class ClaimResult { SUCCESS, ALREADY, UNCONFIRMED, FAIL }

private data class CardHit(val cat: Cat, val km: Int, val node: AccessibilityNodeInfo)

/**
 * v9 自动化引擎：消费任务队列，逐条更新状态。
 *
 * 设计原则（针对 v8 验收意见）：
 *  1. 挑战卡片必须先读到文本，或（可选的）位置猜测后在详情页强校验类别+公里数，才允许点击领取；
 *  2. 只有出现「参加予約ができました」等确认文案才记为 SUCCESS；
 *  3. 广告只有积分/计数增长才记为 REWARD_CONFIRMED，否则是 UNCONFIRMED；
 *  4. 任何一步失败都写入 task.error，不用「整体 OK」掩盖。
 */
class AutomationEngine(
    private val svc: AutoAccessibilityService,
    private val st: AppSettings,
    private val verifiedAdsHandback:(()->Boolean)?=null
) {
    companion object {
        /** Generic list navigation found a Boost prompt; it stops instead of declining the Boost. */
        const val BOOST_DIALOG_REFUSED = "boost_dialog_requires_challenge_owner_no_skip"
    }
    private var existingInputFence:(()->Boolean)?=null
    private fun canUseExistingInput()=existingInputFence?.invoke()!=false&&
        !RewardClaimPolicy.nativeRetained(svc,ReserveDay.active?.runDay?:AutoAccessibilityService.activeRoutineDay()?:TokyoDate.of())
    private val ui = Ui(svc).also{it.existingInputFence=::canUseExistingInput}
    internal fun useExistingInputFence(clear:()->Boolean){existingInputFence=clear}
    internal suspend fun <T> manualNative(check:()->Boolean,block:suspend ()->T):T{
        check(ui.manualNativeInput==null){"nested_manual_navigation"}
        ui.manualNativeInput=check
        try{check(check()){"manual_native_absent"};return block()}finally{ui.manualNativeInput=null}
    }
    /** A matching max receipt does not authorize navigation to the target list: observe it only. */
    internal suspend fun manualReturnedCategory(cat:Cat?):Boolean {
        if(cat==null||activeFilteredCategory!=cat||tomorrowPage!=cat||!listShown()||dateControls().singleOrNull()?.let{ui.label(it)}!="明日")return false
        val window=ManualTomorrow.nativeShape(svc,false,true)?:return false
        val selected=tomorrowTiles().second.filter{it.kind==TomorrowCategoryStart.Kind.SELECTED}.singleOrNull()?.cat
        return ManualTomorrowPolicy.returnedList(cat,tomorrowPage,selected,dateControls().singleOrNull()?.let{ui.label(it)},ManualTomorrow.quickWindow(svc,window))
    }
    /** Never Back or press a generic close. A prior open refusal proves no particular sheet belongs to us. */
    internal suspend fun manualCloseExpected(card:TomorrowCard?,cat:Cat?,extra:()->Boolean={true}):Boolean{
        if(!extra())return false
        val nodes=limitedSheetNodes()
        if(nodes.isEmpty())return manualReturnedCategory(cat)
        val expected=card?:return false
        val expectedWindow=ManualTomorrow.nativeShape(svc,true)?:return false
        fun sheet()=extra()&&ManualTomorrow.nativeShape(svc,true)==expectedWindow&&tomorrowDetail().let{it.title?.trim()==expected.title.trim()&&
            TomorrowReservePolicy.day(it.period)==TomorrowReservePolicy.day(expected.period)}
        if(!sheet())return false
        val close=nodes.singleOrNull{it.isVisibleToUser&&it.isEnabled&&it.isClickable&&it.viewIdResourceName=="$pkg:id/close"}?:return false
        return manualNative(::sheet){close.refresh()&&sheet()&&ui.clickSemantic(close)}
    }
    private val pkg = "us.ana_pocket.ANAPocket"
    private val overlay = OverlayKeeper(svc)
    private val detailEvaluator = DetailStateEvaluator(pkg)
    private var lastOpenError = "card_open_failed"
    private var lastDetailObservation: DetailObservation? = null

    private val cardRe = Regex("(移動手段問わず|自転車|徒歩|車)\\s*で?\\s*(\\d+)\\s*km")
    private val detailRe = Regex("(移動手段問わず|自転車|徒歩|車)\\s*で?\\s*(\\d+)\\s*km")

    private val stop: Boolean get() = AutoAccessibilityService.stopRequested

    suspend fun execute(runId: String, queue: MutableList<AutoTask>): RunOutcome {
        Logger.i("ENGINE", "run=$runId tasks=${queue.size} adTarget=${st.adTarget} today=${st.dayToday} tomorrow=${st.dayTomorrow}")
        overlay.show()
        try {
            wakeScreen()
            ensureForeground()
            recoverToEarnTab()

            val adTasks = queue.filter { it.kind == TaskKind.AD }
            if (adTasks.isEmpty()) {
                Logger.i("ENGINE", "ad section skipped (not selected or target reached at build time)")
            } else {
                runAds(adTasks)
            }

            for (off in listOf(0, 1)) {
                if (stop) break
                val group = queue.filter { it.kind == TaskKind.CHALLENGE && it.dayOffset == off }.toMutableList()
                if (group.isEmpty()) continue
                val produced = ArrayList<AutoTask>()
                runChallengeDayV10(off, group, produced)
                // 队列粒度：用「日期 × 分类 × 实际卡片」替换 scope 占位项
                queue.removeAll(group)
                queue.addAll(produced)
            }
        } catch (t: Throwable) {
            Logger.e("ENGINE", "execute crashed: ${t.message}", t)
        } finally {
            overlay.hide()
        }

        val success = queue.count { it.state == TaskState.SUCCESS }
        val failed = queue.count { it.state == TaskState.FAILED }
        val unconfirmed = queue.count { it.state == TaskState.UNCONFIRMED }
        val already = queue.count { it.state == TaskState.ALREADY_DONE }
        val skipped = queue.count { it.state == TaskState.SKIPPED || it.state == TaskState.PENDING }

        val detail = queue.joinToString("; ") { t ->
            "${t.id}=${t.state}" + (if (t.error.isNotEmpty()) "(${t.error})" else "")
        }
        Logger.i("ENGINE", "queue result: $detail")
        return RunOutcome(runId, success, failed, unconfirmed, already, skipped, stop, detail)
    }


    /** R39 reuses only R30/R32 discovery and target-validated opening; legacy ad/claim code is not called. */
    suspend fun challengeCandidates(cat: Cat): List<ChallengeCard> {
        wakeScreen()
        ensureForeground()
        if (!ensureListPage() || !ensureChallengeTab() || !ensureJoinableTab() || !selectDate(0)) return emptyList()
        check(scrollToTop()) { "challenge_list_top_unavailable" }
        val todayNode = ui.activeNodes(pkg = pkg).firstOrNull { ui.label(it) == "今日" } ?: return emptyList()
        val dateBounds = Rect(); todayNode.getBoundsInScreen(dateBounds)
        val (width, _) = screen()
        repeat(4) { ui.swipe((width * .35).toInt(), dateBounds.centerY(), (width * .92).toInt(), dateBounds.centerY(), 450); delay(400) }
        val all = ui.activeNodes(pkg = pkg).firstOrNull { ui.label(it) == "すべて" } ?: error("all_category_chip_not_observed")
        val allBounds = Rect(); all.getBoundsInScreen(allBounds)
        ui.tap(allBounds.centerX(), allBounds.centerY()); delay(1300)
        return discoverAllCards().map { it.card }.filter { it.cat == cat }.distinctBy { it.key }
    }
    suspend fun openChallenge(card: ChallengeCard): Boolean = seekChallenge(card)

    private suspend fun seekChallenge(card:ChallengeCard,openNative:(suspend (AccessibilityNodeInfo)->Boolean)?=null):Boolean {
        val m = card.meters ?: return false
        val fromCurrentScreen=continueInCategory==card.cat&&todayList(card.cat)!=null
        continueInCategory=null
        return openCardFromTop(card.cat,m,card.title,applyFilter=false,resetToTop=!fromCurrentScreen,openNative=openNative)
    }

    /** This is the ordinary Today intake only, not the current-resume queue or Tomorrow. */
    internal suspend fun openOrdinaryChallenge(card:ChallengeCard,purpose:TaskRecoveryJournal.OpenPurpose,
        focus:OrdinaryCardOpen.InitialFocus):
        OrdinaryCardOpen.Outcome<TaskRecoveryJournal.OrdinaryOpenPanel> {
        var outcome=OrdinaryCardOpen.Outcome<TaskRecoveryJournal.OrdinaryOpenPanel>(OrdinaryCardOpen.Result.REFUSED_BEFORE_INPUT)
        val meters=card.meters?:return outcome
        seekChallenge(card){fresh->
            val window=fresh.windowId
            val gen=DetailEvents.generation()
            val meterExpected=OrdinaryCardOpen.Card(scanDate,card.cat,card.title,meters)
            val controller=AutoAccessibilityService.currentRunId
            fun describe(stage:OrdinaryOpenRejectionDiagnostics.Stage,sample:OrdinaryOpenRejectionDiagnostics.Sample?):String =
                if(sample!=null&&OrdinaryOpenRejectionDiagnostics.messages.allow(controller,stage,card.cat,sample.gate))
                    sample.fields(stage,card.cat) else ""
            fun control(record:(OrdinaryOpenRejectionDiagnostics.Sample)->Unit,
                firstFocus:(FocusedOwnedWindow.Failure?)->Unit={}):MeasuredOpenControl? {
                var lists=-1
                var titles=-1
                var matching=-1
                var roleClicks=-1
                var allClicks=-1
                var focusFailure:FocusedOwnedWindow.Failure?=null
                var barBlock:NativeSystemBars.Block?=null
                fun reject(gate:OpenGate):MeasuredOpenControl? {
                    record(OrdinaryOpenRejectionDiagnostics.Sample(gate,lists,titles,matching,roleClicks,allClicks,focusFailure,barBlock))
                    return null
                }
                fun ownsExpectedWindow(target:Rect?=null):Boolean {
                    val actual=FocusedOwnedWindow.cardWindow(svc,pkg,target,{barBlock=it}){focusFailure=it}
                    if(actual==window)return true
                    if(actual!=null)focusFailure=FocusedOwnedWindow.Failure.OWNED_DIFFERENT_WINDOW
                    return false
                }
                if(!purpose.live())return reject(OpenGate.SCOPE_NOT_LIVE)
                if(DetailEvents.generation()!=gen)return reject(OpenGate.GENERATION_CHANGED)
                if(ReserveDay.active!=null)return reject(OpenGate.RESERVATION_ACTIVE)
                if(AutoAccessibilityService.foregroundActivity!=MaxBoostDialogPolicy.ACTIVITY)return reject(OpenGate.WRONG_NATIVE_ACTIVITY)
                if(!ownsExpectedWindow()){
                    firstFocus(focusFailure)
                    return reject(OpenGate.FOCUSED_WINDOW_NOT_OWNED)
                }
                if(todayList(card.cat)==null)return reject(OpenGate.TODAY_LIST_UNPROVEN)
                val visible=ui.foregroundNodes().filter{it.windowId==window&&it.isVisibleToUser&&
                    it.packageName?.toString()==pkg}
                val listNodes=visible.filter{it.isEnabled&&it.viewIdResourceName=="$pkg:id/list"}
                lists=listNodes.size
                val list=CardOwnershipPolicy.unique(listNodes)?:return reject(OpenGate.LIST_NOT_UNIQUE)
                if(visible.any{it.viewIdResourceName=="android:id/message"||it.viewIdResourceName=="$pkg:id/design_bottom_sheet"}||
                    ChallengeSignals.dialog(visible.map(ui::label)))return reject(OpenGate.VISIBLE_MODAL)
                val labels=visible.filter{it.isEnabled&&it.viewIdResourceName=="$pkg:id/text_name"}
                titles=labels.size
                matching=0
                val label=OrdinaryCardOpen.uniqueTodayTarget(meterExpected,labels,ui::label){node->
                    matching++
                    nativeCardFields(node).singleOrNull{it.viewIdResourceName=="$pkg:id/text_period"&&
                        it.isVisibleToUser&&it.windowId==window}?.let(ui::label)
                }?:return reject(OpenGate.TITLE_OR_DAY_NOT_UNIQUE)
                val fields=nativeCardFields(label)
                val item=fields.firstOrNull()?:return reject(OpenGate.CARD_ITEM_UNPROVEN)
                fun inScope(n:AccessibilityNodeInfo)=n.windowId==window&&n.isVisibleToUser&&
                    n.packageName?.toString()==pkg&&NativeDailyRewardHandoff.nativeViewClass(n.className)&&
                    !ChallengeScanPolicy.adContainer(n.viewIdResourceName)
                val period=CardOwnershipPolicy.unique(fields.filter{it.viewIdResourceName=="$pkg:id/text_period"&&inScope(it)})
                    ?:return reject(OpenGate.CARD_PERIOD_NOT_UNIQUE)
                if(fields.any{it.isVisibleToUser&&!inScope(it)})return reject(OpenGate.CONFLICTING_CARD_FIELD)
                if(!inScope(item))return reject(OpenGate.CARD_ITEM_OUT_OF_SCOPE)
                if(!DailyCardDeadline.matches(ui.label(period),scanDate))return reject(OpenGate.CARD_DAY_MISMATCH)
                if(!CardOwnershipPolicy.belongsTo(item,list,{it.parent},::inScope))return reject(OpenGate.CARD_NOT_OWNED_BY_LIST)
                fun canClick(n:AccessibilityNodeInfo)=inScope(n)&&n.isEnabled&&n.isClickable&&
                    n.actionList.any{it.id==AccessibilityNodeInfo.ACTION_CLICK}
                roleClicks=0
                val direct=CardOwnershipPolicy.exactAction(label,item){n->canClick(n).also{if(it)roleClicks++}}
                val outerRow=if(direct==null&&roleClicks==0)wrappedTodayCardAction(label,period,item,list,window) else null
                val action=direct?:outerRow
                    ?:return reject(if(roleClicks>1)OpenGate.MULTIPLE_NATIVE_ACTIONS else OpenGate.NO_EXACT_NATIVE_ACTION)
                val tagFields=fields.filter(::canClick).distinct()
                allClicks=tagFields.size
                if(tagFields.any{it!=action})return reject(OpenGate.DIFFERENT_CLICKABLE_FIELD)
                val titleBounds=Rect().also(label::getBoundsInScreen)
                val itemBounds=Rect().also(item::getBoundsInScreen)
                val actionBounds=Rect().also(action::getBoundsInScreen)
                val listBounds=Rect().also(list::getBoundsInScreen)
                if(titleBounds.isEmpty||itemBounds.isEmpty||actionBounds.isEmpty)return reject(OpenGate.EMPTY_BOUNDS)
                if(!actionBounds.contains(titleBounds))return reject(OpenGate.ACTION_DOES_NOT_CONTAIN_TITLE)
                if(outerRow==null&&!itemBounds.contains(actionBounds)||outerRow!=null&&!actionBounds.contains(itemBounds))
                    return reject(OpenGate.ITEM_DOES_NOT_CONTAIN_ACTION)
                if(!listBounds.contains(actionBounds)||!listBounds.contains(titleBounds))return reject(OpenGate.OUTSIDE_LIST_BOUNDS)
                if(DetailEvents.generation()!=gen)return reject(OpenGate.GENERATION_CHANGED)
                if(!ownsExpectedWindow(actionBounds))return reject(OpenGate.FOCUSED_WINDOW_NOT_OWNED)
                return MeasuredOpenControl(label,action,titleBounds,actionBounds)
            }
            var initial:OrdinaryOpenRejectionDiagnostics.Sample?=null
            val exact=focus.initial(stillCurrent={
                purpose.live()&&controller==AutoAccessibilityService.currentRunId&&
                    DetailEvents.generation()==gen&&scanDate==meterExpected.day
            },refresh=ui::refreshCache,window=window){firstFocus->
                control({initial=it},firstFocus)
            }
            if(exact==null){
                Logger.w("CARDOPEN","run=${purpose.worker} phase=exact_list_control_unavailable"+
                    describe(OrdinaryOpenRejectionDiagnostics.Stage.INITIAL,initial))
                return@seekChallenge false
            }
            var final:OrdinaryOpenRejectionDiagnostics.Sample?=null
            fun remember(s:OrdinaryOpenRejectionDiagnostics.Sample){if(final==null)final=s}
            fun stillExact():Boolean {
                val current=control(::remember)
                if(current==exact)return true
                if(current!=null)remember(OrdinaryOpenRejectionDiagnostics.Sample(OpenGate.EXACT_PROOF_CHANGED))
                return false
            }
            val result=OrdinaryCardOpen.observe(
                owner={TaskRecoveryJournal.beginOrdinaryObservation(svc,purpose,scanDate)},
                ownsExactUi={stillExact()},
                beforeEmit={TaskRecoveryJournal.ordinaryEdge(svc,it,window,gen,::stillExact)},
                send={ticket,atBoundary->
                    ui.clickExactSemanticOwnedAtBoundary(exact.parent,ticket.scope.token,::stillExact){allowed,emit->
                        atBoundary(allowed){focus.emit(emit)}
                    }
                },
                observeAndBind=bind@{ticket,accepted->
                    var previous:TaskRecoveryJournal.OrdinaryDetail?=null
                    repeat(24){
                        if(!TaskRecoveryJournal.ordinaryContinuity(svc,ticket,accepted.edge,purpose.live))return@bind null
                        val seen=TaskRecoveryJournal.ordinaryDetail(svc,ticket,accepted.edge,purpose.live)
                        if(seen!=null&&seen==previous)return@bind TaskRecoveryJournal.observeOrdinaryOpened(svc,ticket,accepted,seen,purpose.live)
                        previous=seen
                        delay(300)
                    }
                    null
                },audit={Logger.i("CARDOPEN","run=${purpose.worker} observational_open=$it")})
            if(OrdinaryOpenRejectionDiagnostics.isPreInputRefusal(result.result)){
                val reason=describe(OrdinaryOpenRejectionDiagnostics.Stage.FINAL_RECHECK,final)
                if(reason.isNotEmpty())runCatching{
                    Logger.w("CARDOPEN","run=${purpose.worker} phase=exact_list_control_recheck_unavailable"+reason)
                }
            }
            outcome=result
            result.binding!=null
        }
        return outcome
    }

    private data class MeasuredOpenControl(val title:AccessibilityNodeInfo,val parent:AccessibilityNodeInfo,
        val titleBounds:Rect,val parentBounds:Rect)
    /** Once-only native card open on an already admitted measured original queue. No generic return,
     * emergency launch, Back, fallback gesture or seeking on a different claimed day/category. */
    internal suspend fun openCurrentQueueCard(card:ChallengeCard,purpose:TaskRecoveryJournal.OpenPurpose,
        queue:CurrentTravelQueueProof,observedToday:((TaskRecoveryJournal.OrdinaryOpenPanel)->Unit)?=null,
        todayOpenOutcome:((OrdinaryCardOpen.Outcome<TaskRecoveryJournal.OrdinaryOpenPanel>)->Unit)?=null):Boolean {
        val meters=card.meters?:return false
        val settingsRevision=Prefs.fixedRevision.get()
        if(!queue.scope.allowsCurrentCard(CurrentOfficialResume.Card(scanDate,card.cat,card.title,meters),
                Prefs.loadBlocking(svc)))return false
        fun live()=purpose.live()&&queue.live(svc)&&Prefs.fixedLive(settingsRevision)&&activeFilteredCategory==card.cat
        if(!live())return false
        val original=observeSharedCategoryStamp(card.cat,scanDate,::live,menu=observedToday!=null)?:return false
        val w=original.window
        fun stable()=physicalCurrentQueue(w,card.cat,::live,menu=observedToday!=null)
        fun listNode()=ui.foregroundNodes().singleOrNull{it.windowId==w&&it.isVisibleToUser&&it.isEnabled&&
            it.viewIdResourceName=="$pkg:id/list"}
        fun control():MeasuredOpenControl? {
            val list=listNode()?:return null
            val outer=Rect().also(list::getBoundsInScreen)
            if(outer.isEmpty)return null
            val title=ui.foregroundNodes().filter{it.windowId==w&&it.isVisibleToUser&&it.isEnabled&&
                it.viewIdResourceName=="$pkg:id/text_name"&&(observedToday==null||Cards.fromTodayTitle(ui.label(it))?.cat==card.cat)&&
                 sameCardTitle(it,ui.label(it),card.title,meters,card.cat,false)}
                .singleOrNull()?:return null
            val fields=nativeCardFields(title)
            if(fields.isEmpty()||fields.count{it.viewIdResourceName=="$pkg:id/text_name"}!=1)return null
            val period=fields.singleOrNull{it.viewIdResourceName=="$pkg:id/text_period"}
                ?.takeIf{it.windowId==w&&it.isVisibleToUser}?:return null
            if(!DailyCardDeadline.matches(ui.label(period),scanDate))return null
            val own=fields.first()
            var ancestor=own.parent
            var belongs=false
            repeat(12){
                if(ancestor==list)belongs=true
                ancestor=ancestor?.parent
            }
            if(!belongs)return null
            // The same exact card only; the transparent-body compatibility is Today-only.
            fun canClick(n:AccessibilityNodeInfo)=n.windowId==w&&n.isVisibleToUser&&n.isEnabled&&n.isClickable&&
                n.packageName?.toString()==pkg&&n.actionList.any{a->a.id==AccessibilityNodeInfo.ACTION_CLICK}
            val direct=CardOwnershipPolicy.exactAction(title,own,::canClick)
            val outerRow=if(direct==null&&observedToday!=null&&listOf(title,own).none(::canClick))
                wrappedTodayCardAction(title,period,own,list,w) else null
            val action=direct?:outerRow?:return null
            val titleBounds=Rect().also(title::getBoundsInScreen)
            val actionBounds=Rect().also(action::getBoundsInScreen)
            if(titleBounds.isEmpty||actionBounds.isEmpty||!outer.contains(titleBounds)||!outer.contains(actionBounds))
                return null
            return MeasuredOpenControl(title,action,titleBounds,actionBounds)
        }
        var backwards=true
        repeat(24){
            val gen=DetailEvents.generation()
            val actual=observeSharedCategoryStamp(card.cat,scanDate,::stable,menu=observedToday!=null)?.takeIf{it.window==w&&
                DetailEvents.generation()==gen}?:return false
            val key=control()
            if(key!=null){
                if(observedToday!=null){
                    fun exact()=DetailEvents.generation()==gen&&stable()&&control()==key
                    val controlled=OrdinaryCardOpen.observe(
                        owner={TaskRecoveryJournal.beginOrdinaryObservation(svc,purpose,scanDate)?.takeIf{it.scope.token==queue.owner}},
                        ownsExactUi={exact()},
                        beforeEmit={TaskRecoveryJournal.ordinaryEdge(svc,it,w,gen,::exact)},
                        send={_,boundary->ui.clickExactSemanticOwnedAtBoundary(key.parent,queue.owner,::exact,boundary)},
                        observeAndBind=bind@{ticket,accepted->
                            var previous:TaskRecoveryJournal.OrdinaryDetail?=null
                            repeat(14){
                                if(!TaskRecoveryJournal.ordinaryContinuity(svc,ticket,accepted.edge,::live))return@bind null
                                val detail=TaskRecoveryJournal.ordinaryDetail(svc,ticket,accepted.edge,::live)
                                if(detail!=null&&detail==previous)
                                    return@bind TaskRecoveryJournal.observeOrdinaryOpened(svc,ticket,accepted,detail,::live)
                                previous=detail;delay(300L)
                            }
                            null
                        },audit={Logger.i("CARDBROWSE","today_handback="+it.name)})
                    todayOpenOutcome?.invoke(controlled)
                    val pin=controlled.binding?:return false
                    observedToday(pin)
                    return true
                }
                val begun=CardOpenObserver.intend(svc,purpose)?:return false
                if(begun.scope.token!=queue.owner)return false
                if(!CurrentOfficialResume.dispatchMeasuredOpen(
                        {DetailEvents.generation()==gen&&stable()&&control()==key},
                        {guard->ui.clickExactSemanticOwned(key.parent,queue.owner,guard)}))return false
                // Unlike the ordinary diagnostic path, never inspect other app windows or capture a screenshot here.
                var previous:Triple<Int,String,String>?=null
                repeat(14){
                    if(!live())return false
                    val current=FocusedOwnedWindow.window(svc,pkg)?:return false
                    val activity=AutoAccessibilityService.foregroundActivity
                    if(!MaxBoostDialogPolicy.nativeHost(activity)||AdSdkWindows.contains(activity))return false
                    ui.refreshCache()
                    val visible=ui.foregroundNodes().filter{it.isVisibleToUser&&it.windowId==current}
                    fun field(id:String)=visible.singleOrNull{it.viewIdResourceName=="$pkg:id/$id"}?.let(ui::label)
                    val title=field("text_name")
                    val dayLabel=field("text_date")
                    val labels=visible.map(ui::label)
                    val ids=visible.mapNotNull{it.viewIdResourceName?.substringAfterLast('/')}.toSet()
                    val seen=if(title!=null&&dayLabel!=null&&Cards.sameListTitle(title,card.title)&&
                        Cards.fromTodayTitle(title)?.meters==meters&&ReserveDay.detailDate(dayLabel,labels,scanDate)&&
                        HomeNavigationPolicy.nativeDetail(pkg,labels,ids)&&!ChallengeSignals.dialog(labels)&&
                        NativeResumeHandler.read(svc,NativeResumeHandler.Scope(NativeResumeHandler.Entry.OBSERVE_ONLY,::live))==null&&
                        live()&&FocusedOwnedWindow.window(svc,pkg)==current)Triple(current,title,dayLabel) else null
                    if(seen!=null&&seen==previous)return CardOpenObserver.observed(svc,purpose,begun)
                    previous=seen
                    delay(300)
                }
                return false
            }
            val list=listNode()?:return false
            val acts=list.actionList.map{it.id}.toSet()
            val up=AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
            val generic=AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            val forward=AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            if(up !in acts&&generic !in acts)backwards=false
            val action=if(backwards){if(up in acts)up else generic} else forward
            if(action !in acts||!ui.ownedNativeListScroll(list,queue.owner,action){
                    DetailEvents.generation()==gen&&stable()&&listNode()==list
                })return false
            delay(650);ui.refreshCache()
            if(!stable()||dailyPositionSignature()==actual.position)return false
        }
        return false
    }

    private var activeFilteredCategory: Cat? = null
    private var continueInCategory:Cat?=null
    private data class PreparedTop(val category:Cat,val window:Int,val position:String)
    private var preparedTomorrowTop:PreparedTop?=null
    private val skippedLogged = mutableSetOf<String>()
    private fun categoryRow(): AccessibilityNodeInfo? {
        ui.refreshCache()
        return ui.activeNodes(pkg = pkg,foregroundOnly=true).firstOrNull { it.isVisibleToUser && it.viewIdResourceName == "$pkg:id/category_filter_compose_view" }
    }
    /** Today-only fallback for a transparent card body inside its own directly clickable native row. */
    private fun wrappedTodayCardAction(title:AccessibilityNodeInfo,period:AccessibilityNodeInfo,
        item:AccessibilityNodeInfo,list:AccessibilityNodeInfo,window:Int):AccessibilityNodeInfo? =
        CardOwnershipPolicy.readWrappedTodayAction read@{
            fun native(n:AccessibilityNodeInfo)=n.windowId==window&&n.packageName?.toString()==pkg&&
                NativeDailyRewardHandoff.nativeViewClass(n.className)&&!n.isScrollable&&
                n.viewIdResourceName!="$pkg:id/list"&&!ChallengeScanPolicy.adContainer(n.viewIdResourceName)
            fun nativeClick(n:AccessibilityNodeInfo)=n.actionList.any{it.id==AccessibilityNodeInfo.ACTION_CLICK}
            fun children(n:AccessibilityNodeInfo):List<AccessibilityNodeInfo>? {
                val count=n.childCount
                if(count>96)return null
                val result=ArrayList<AccessibilityNodeInfo>(count)
                for(i in 0 until count)result.add(n.getChild(i)?:return null)
                return result
            }
            fun mounted(container:AccessibilityNodeInfo,row:AccessibilityNodeInfo):Boolean =
                container.refresh()&&CardOwnershipPolicy.uniquelyMounted(row,container.childCount,container::getChild)
            val row=CardOwnershipPolicy.singleWrappedTodayAction(title,period,item,list,{it.parent},::mounted,::children,::native,
                {it.viewIdResourceName=="$pkg:id/text_name"},{it.viewIdResourceName=="$pkg:id/text_period"},
                {it.isEnabled&&(it.isClickable||nativeClick(it))},
                {native(it)&&it.isVisibleToUser&&it.isEnabled&&it.isClickable&&nativeClick(it)&&
                    it.className?.toString()=="android.view.ViewGroup"})?:return@read null
            val rowBox=Rect().also(row::getBoundsInScreen)
            val bodyBox=Rect().also(item::getBoundsInScreen)
            val titleBox=Rect().also(title::getBoundsInScreen)
            val listBox=Rect().also(list::getBoundsInScreen)
            row.takeIf{!rowBox.isEmpty&&!bodyBox.isEmpty&&!titleBox.isEmpty&&rowBox.contains(bodyBox)&&
                rowBox.contains(titleBox)&&listBox.contains(rowBox)}
        }

    private fun nativeCardFields(title: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        var parent = title.parent
        repeat(3) {
            val p = parent ?: return emptyList()
            val fields = ArrayList<AccessibilityNodeInfo>()
            fun visit(n: AccessibilityNodeInfo, depth: Int) {
                if (depth > 8) return
                fields.add(n)
                for (i in 0 until n.childCount) n.getChild(i)?.let { visit(it, depth + 1) }
            }
            visit(p, 0)
            // Codex review B6 (a): the owner is one list item, never the list or anything above it (the common ancestor of
            // two cut cards may hold exactly one title and one deadline, each of another card). A node ANA marks as a list
            // item (collection item) is the card's own root: its fields are this card's, with or without a deadline.
            val owner=CardOwnershipPolicy.owner(p.viewIdResourceName,p.collectionItemInfo!=null,fields.map{it.viewIdResourceName},pkg)
            if(owner==CardOwnershipPolicy.Owner.NONE)return emptyList()
            if(owner==CardOwnershipPolicy.Owner.CARD)return fields
            parent = p.parent
        }
        return emptyList()
    }
    /** [tail]: the verified end of a column: cards below the usual reading band (the list cannot bring them up) are read too. */
    private fun visibleDailyCards(selectedCategory:Cat?=null,tail:Boolean=false,menu:Boolean=false): List<ChallengeCard> {
        ui.refreshCache()
        val (_, h) = screen()
        val visible = ui.activeNodes(pkg = pkg,foregroundOnly=true).filter { it.isVisibleToUser && topOf(it) in 400..(if(tail) h else (h * .86).toInt()) &&
            it.viewIdResourceName == "$pkg:id/text_name" }.map { it to nativeCardFields(it) }
        // H14 R4d: every distance-like card that is not taken is written down once per run, with its reason.
        for ((title, fields) in visible) {
            val text = ui.label(title)
            val deadline = fields.singleOrNull { it.viewIdResourceName == "$pkg:id/text_period" }?.let { ui.label(it) }
            SkippedCardPolicy.reason(text, deadline, TokyoDate.of())?.let { r ->
                if (skippedLogged.add(text + "|" + r)) Logger.i("CHPLAN", "skipped_distance_card reason=$r page=${selectedCategory?.name} deadline=${deadline.orEmpty()} title=$text")
            }
        }
        // 12/06 acceptance: one pure read (TodayColumnFilter) of the selected date and column; tomorrow's same title is not today's.
        // Codex review B4: unit and mode icons count only when read inside the card's own verified container (exactly this
        // title and one deadline node); otherwise the candidate is judged by its title alone and kept clearable 待核实.
        val entries = visible.map { (title, fields) ->
            NativeCardText(ui.label(title),
            fields.singleOrNull { it.viewIdResourceName == "$pkg:id/text_period" }?.let { ui.label(it) },
            fields.any { it.viewIdResourceName == "$pkg:id/unit" && ui.label(it) in setOf("km", "m") },
            fields.count { it.viewIdResourceName == "$pkg:id/icon" }, structureVerified = fields.isNotEmpty()) }
        val read = TodayColumnFilter.read(entries, TokyoDate.of(), selectedCategory, columnMaxMeters,verifiedCategory=menu)
        // 11/12: a campaign card (【LIVE配信前に1km🚶で最大400pt】＋アンケート回答で3,000pt🎁) stopped the whole WALK category.
        // An unknown card is never joined; it stays 待核实 for the column (never a PASS) while the known daily cards still run.
        if(read.unclear.isNotEmpty()||read.fixed.isNotEmpty())Logger.w("CHPLAN","same_day_card_not_placed_pending_review:"+(read.fixed+read.unclear).joinToString())
        // Codex review B6 (2): this frame of the column scan, in scroll order, for per-instance clearing; titles visible
        // inside the list but outside the band are recorded too (a scroll that jumps past a card never loses it).
        if(columnMaxMeters!=null){
            val listNode=ui.activeNodes(pkg=pkg,foregroundOnly=true).firstOrNull{it.isVisibleToUser&&it.viewIdResourceName=="$pkg:id/list"}
            val lb=Rect().also{r->listNode?.getBoundsInScreen(r)}
            val inList=ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{it.isVisibleToUser&&it.viewIdResourceName=="$pkg:id/text_name"&&
                listNode!=null&&Rect().also{r->it.getBoundsInScreen(r)}.let{r->r.top>=lb.top&&r.bottom<=lb.bottom}}
            columnTrace.frame(columnFrame++,read,visible.map{Dist.normalize(ui.label(it.first)).trim()},inList.map{Dist.normalize(ui.label(it)).trim()})
        }
        // Codex review B5: during a column scan every unplaced title is handed out the moment it is read, before the scan
        // can still fail, time out or stop (the caller writes it down as 待核実; a later instance-proven read closes it).
        if(columnMaxMeters!=null)(read.fixed+read.unclear).distinct().forEach{t->onUnplaced?.invoke(t)}
        return read.cards
    }
    /** Filled only by [scanFilteredColumn]; other readers ignore them. */
    private var columnMaxMeters:Int?=null
    private var columnTrace=ScanInstanceTrace()
    private var columnFrame=0
    /** Set by the column sweep: called with each unplaced title as soon as a column read finds it. */
    var onUnplaced:((String)->Unit)?=null
    private fun dailyPositionSignature(): String {
        ui.refreshCache()
        return ui.activeNodes(pkg = pkg,foregroundOnly=true).filter { it.isVisibleToUser }
            .filter { it.viewIdResourceName == "$pkg:id/text_name" }
            .joinToString("|") { ui.label(it) + "@" + topOf(it) }
    }
    private suspend fun <T> inspectCategory(inspect:(android.graphics.Bitmap)->T):T? {
        repeat(3){
            val value=ui.inspectBitmap(inspect=inspect)
            if(value!=null)return value
            delay(350)
        }
        return null
    }
    private fun tilePixels(bitmap: android.graphics.Bitmap, b: Rect): IntArray? {
        if (b.width() <= 0 || b.height() <= 0 || b.left < 0 || b.top < 0 || b.right > bitmap.width || b.bottom > bitmap.height) return null
        return IntArray(b.width() * b.height()).also { bitmap.getPixels(it, 0, b.width(), b.left, b.top, b.width(), b.height()) }
    }
    private fun categoryStripSignature():String {
        val strip=Rect();(categoryRow()?:return "missing").getBoundsInScreen(strip)
        return ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{val b=Rect();it.getBoundsInScreen(b);it.isVisibleToUser&&strip.contains(b)&&it.isClickable}.joinToString("|"){val b=Rect();it.getBoundsInScreen(b);ui.label(it)+"@"+b}
    }
    private fun cornerCloseNode(nodes:List<AccessibilityNodeInfo>):AccessibilityNodeInfo? {
        val m=svc.resources.displayMetrics
        return nodes.firstOrNull{n->
            val b=Rect();n.getBoundsInScreen(b);val parent=n.parent
            n.viewIdResourceName==null&&n.isEnabled&&n.isClickable&&n.className?.toString()=="android.widget.ImageView"&&parent!=null&&run{
                val p=Rect();parent.getBoundsInScreen(p)
                CategoryOverlayPolicy.cornerClose(b.width()/m.density,b.height()/m.density,parent.isClickable,p.width().toFloat()/m.widthPixels,p.height().toFloat()/m.heightPixels,parent.childCount)&&
                    nodes.any{c->val r=Rect();c.getBoundsInScreen(r);c.className?.toString()=="android.widget.Button"&&ui.label(c).isNotBlank()&&r.top>=b.bottom&&p.contains(r)}
            }
        }
    }
    /** Observed tutorial OK, promo X and completed-sheet X only. Never a CTA such as 挑戦する or 報酬を受け取る. */
    private suspend fun dismissCategoryOverlay():Boolean {
        ui.refreshCache()
        if(AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))return false
        val fg=ui.currentPackage();val nodes=ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{it.isVisibleToUser}
        val labels=nodes.map{ui.label(it)}
        val ids=nodes.mapNotNull{it.viewIdResourceName?.takeIf{v->v.startsWith("$pkg:id/")}?.substringAfterLast('/')}.toSet()
        fun byId(id:String)=nodes.firstOrNull{it.isEnabled&&it.viewIdResourceName=="$pkg:id/$id"}
        val promo=StartupPolicy.nativePopup(fg,ids,StartupPolicy.loginContext(fg,labels),StartupPolicy.rewardReceipt(fg,labels,ids,false),false)
        // A promo card can sit on top of a waiting tutorial, so the card closes first.
        val kind:String;val target:AccessibilityNodeInfo
        val corner=cornerCloseNode(nodes)
        when{
            corner!=null->{kind="promo_corner";target=corner}
            promo&&byId("image_close")!=null->{kind="promo_image_close";target=byId("image_close")!!}
            CategoryOverlayPolicy.tutorial(ids)&&byId("ok_button")!=null->{kind="tutorial_ok";target=byId("ok_button")!!}
            CategoryOverlayPolicy.completedSheet(ids)&&byId("close")!=null->{kind="completed_sheet_close";target=byId("close")!!}
            else->return false
        }
        val b=Rect();target.getBoundsInScreen(b);if(b.width()<=0||b.height()<=0)return false
        Logger.i("CHSTRIP","category_overlay_dismiss kind="+kind+" bounds="+b)
        val ok=ui.tap(b.centerX(),b.centerY());delay(1200);return ok
    }
    private suspend fun clearCategoryOverlays(){repeat(CategoryOverlayPolicy.MAX_DISMISSALS){if(!dismissCategoryOverlay())return}}
    private suspend fun awaitClearCategoryFrame() {
        val until=SystemClock.elapsedRealtime()+90_000L
        val date=TokyoDate.of();var captured=false;var dismissed=0
        while(SystemClock.elapsedRealtime()<until){
            check(!stop&&TokyoDate.of()==date){"category_visibility_stopped_or_date_changed"}
            ui.refreshCache()
            val row=categoryRow();val strip=Rect();row?.getBoundsInScreen(strip)
            val ready=inspectCategory{bitmap->row!=null&&ui.activeNodes(pkg=pkg,foregroundOnly=true).any{n->
                val b=Rect();n.getBoundsInScreen(b)
                n.isVisibleToUser&&n.isClickable&&n.childCount==0&&ui.label(n).isBlank()&&strip.contains(b)&&
                    b.width()>0&&b.height()>=strip.height()*.6&&b.width().toDouble()/b.height() in .8..1.3&&
                    tilePixels(bitmap,b)?.let{CategoryChipVision.unobscured(it)}==true
            }}?:error("category_icon_screenshot_unavailable")
            if(ready)return
            if(!captured){captured=true;Logger.w("CHSTRIP","category_visual_obscured no_navigation_gestures=true");FaultStore.capture(svc,AutoAccessibilityService.currentRunId,"category_visibility","native_category_frame_obscured_no_tap")}
            if(dismissed<CategoryOverlayPolicy.MAX_DISMISSALS&&dismissCategoryOverlay()){dismissed++;continue}
            delay(1000)
        }
        error("category_visual_obscured_timeout")
    }
    /** Scroll the observed Compose strip itself; never accept a parent-pager gesture as progress. */
    private suspend fun scrollCategoryStrip(forward:Boolean):Boolean {
        awaitClearCategoryFrame()
        val strip=Rect();(categoryRow()?:return false).getBoundsInScreen(strip)
        val before=categoryStripSignature()
        val direct=if(forward)AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id else AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id
        val generic=if(forward)AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val nodes=ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{n->val b=Rect();n.getBoundsInScreen(b);n.isVisibleToUser&&strip.contains(b)&&b.width()>=strip.width()/2&&(n.isScrollable||n.actionList.any{it.id==direct||it.id==generic})}
        Evidence.write(svc,"category_strip_actions_"+System.currentTimeMillis()+".txt",nodes.joinToString("\n"){n->val b=Rect();n.getBoundsInScreen(b);n.className.toString()+" bounds="+b+" scrollable="+n.isScrollable+" actions="+n.actionList.map{it.id}})
        for(n in nodes){
            val action=if(n.actionList.any{it.id==direct})direct else generic
            if(ui.nativeInputOk()&&ui.scopedScroll(n,action,false)){delay(700);ui.refreshCache();if(categoryStripSignature()!=before&&categoryStripSignature()!="missing"){Logger.i("CHSTRIP","native action moved forward="+forward);return true}}
        }
        val plan=CategoryDragPlan.points(strip.left,strip.right,forward)?:return false
        ui.swipeSlow(plan.first,strip.centerY(),plan.second,strip.centerY(),1400);delay(650);ui.refreshCache()
        val after=categoryStripSignature();val moved=after!="missing"&&after!=before
        Logger.i("CHSTRIP","slow drag forward="+forward+" moved="+moved)
        return moved
    }
    /** H14 R5c: action ids of the scrollable nodes filling the observed strip (read only, no gesture). */
    private fun categoryStripActions():List<List<Int>> {
        val strip=Rect();(categoryRow()?:return emptyList()).getBoundsInScreen(strip)
        return ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{n->val b=Rect();n.getBoundsInScreen(b)
            n.isVisibleToUser&&n.isScrollable&&strip.contains(b)&&b.width()>=strip.width()/2}.map{n->n.actionList.map{it.id}}
    }
    /** H14 R5c: every square blank leaf tile of the observed strip (clickable or not), left to right, with its strict class. */
    private suspend fun tomorrowTiles():Pair<List<AccessibilityNodeInfo>,List<TomorrowCategoryStart.Tile>> {
        val strip=Rect();(categoryRow()?:error("category_strip_missing")).getBoundsInScreen(strip)
        val nodes=ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{n->val b=Rect();n.getBoundsInScreen(b)
            n.isVisibleToUser&&n.childCount==0&&ui.label(n).isBlank()&&strip.contains(b)&&b.width()>0&&
                b.height()>=strip.height()*.6&&b.width().toDouble()/b.height() in .8..1.3}.sortedBy{n->Rect().also{n.getBoundsInScreen(it)}.left}
            .let{all->TomorrowCategoryStart.fullTiles(all.map{n->Rect().also{n.getBoundsInScreen(it)}.width()}).map{all[it]}}
        val tiles=inspectCategory{bitmap->nodes.map{n->val b=Rect();n.getBoundsInScreen(b)
            tilePixels(bitmap,b)?.let{TomorrowCategoryStart.tile(b.width(),b.height(),it)}?:TomorrowCategoryStart.UNCLEAR}}?:error("category_icon_screenshot_unavailable")
        return nodes to tiles
    }
    /** H14 R5c: the 明日 page is trusted only on 明日, at the top, with a card list that does not belong to another category. */
    private suspend fun finishTomorrowCategory(cat:Cat,how:String):Boolean {
        check(scrollToTop()){"filtered_list_top_not_verified_"+cat}
        delay(700)
        check(dateLabel()=="明日"){"tomorrow_date_lost_after_category"}
        ui.refreshCache();val(_,h)=screen()
        val parsed=ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{it.isVisibleToUser&&it.viewIdResourceName=="$pkg:id/text_name"&&topOf(it) in 400..(h*.86).toInt()}
            .mapNotNull{Cards.fromTitle(ui.label(it))?.cat}
        check(TomorrowCategoryStart.listAgrees(cat,parsed)){"tomorrow_category_list_mismatch_"+cat+"_"+parsed}
        seenDailyTitles.clear(); observedDailyTitles=0
        activeFilteredCategory=cat
        preparedTomorrowTop=tomorrowTop(cat)
        dumpUi("category_"+cat.name+"_verified")
        Logger.i("CHQUEUE","category="+cat+" iconSelected=true tomorrow="+how+" listCats="+parsed)
        return true
    }
    private fun tomorrowTop(cat:Cat):PreparedTop? {
        val window=ui.root()?.takeIf{it.packageName?.toString()==pkg}?.windowId?:return null
        if(dateControls().singleOrNull()?.let{ui.label(it)}!="明日"||nativeListAtTop()!=true||categoryRow()==null)return null
        val position=dailyPositionSignature().takeIf{it.isNotEmpty()}?:return null
        return PreparedTop(cat,window,position)
    }

    internal fun fixedReturnedToday(cat:Cat)=todayList(cat)!=null
    private fun todayList(cat:Cat):String?{
        if(stop||TokyoDate.of()!=scanDate||activeFilteredCategory!=cat||ui.currentPackage()!=pkg||
            dateControls().singleOrNull()?.let{ui.label(it)}!="今日"||!listShown()||categoryRow()==null)return null
        if(MaxBoostCoordinator.visible(svc)||ui.activeNodes(pkg=pkg,foregroundOnly=true).any{
            it.isVisibleToUser&&it.viewIdResourceName=="$pkg:id/design_bottom_sheet"})return null
        return dailyPositionSignature().takeIf{it.isNotEmpty()}
    }

    /** Observation only; a fresh engine has no selected-category cache and may not navigate to establish it. */
    internal suspend fun observeSharedCategory(cat:Cat,day:String,owner:()->Boolean,pass:ReserveDay.Pass?=null):Boolean =
        observeSharedCategoryStamp(cat,day,owner,pass)!=null

    internal suspend fun observeSharedCategoryStamp(cat:Cat,day:String,owner:()->Boolean,pass:ReserveDay.Pass?=null,menu:Boolean=false):SharedChallengeContinuation.ListStamp? {
        val deadline=android.os.SystemClock.elapsedRealtime()+6500L
        val expectedClock=pass?.runDay?:day
        val expectedPage=if(pass==null)"今日" else "明日"
        fun live()=owner()&&!stop&&scanDate==expectedClock&&TokyoDate.of()==expectedClock&&
            (if(pass==null)ReserveDay.active==null else ReserveDay.active===pass&&pass.target==day)&&
            android.os.SystemClock.elapsedRealtime()<=deadline
        fun stamp():SharedChallengeContinuation.ListStamp? {
            if(!live())return null
            val window=ManualTomorrow.nativeShape(svc,pass!=null,list=true)?:return null
            val ns=ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{it.windowId==window&&it.isVisibleToUser}
            val list=ns.singleOrNull{it.viewIdResourceName=="$pkg:id/list"}?:return null
            if(ns.count{it.viewIdResourceName=="$pkg:id/category_filter_compose_view"}!=1)return null
            val ctl=dateControls().singleOrNull()?:return null
            if(ctl.windowId!=window||ui.label(ctl)!=expectedPage)return null
            val cards=ns.filter{it.viewIdResourceName=="$pkg:id/text_name"}
            fun belongs(n:AccessibilityNodeInfo):Boolean {
                var parent=n.parent
                repeat(12){
                    val p=parent?:return false
                    if(p.windowId!=window)return false
                    if(p==list)return true
                    parent=p.parent
                }
                return false
            }
            val empty=ns.singleOrNull{n->ui.label(n)=="参加可能なチャレンジはありません"&&belongs(n)}
            if(cards.isEmpty()&&empty==null||cards.isNotEmpty()&&empty!=null||
                cards.any{!belongs(it)||!menu&&Cards.fromTodayTitle(ui.label(it))?.cat!=cat})return null
            val host=svc.windows.singleOrNull{it.id==window}?:return null
            if(android.os.Build.VERSION.SDK_INT<30||host.displayId!=android.view.Display.DEFAULT_DISPLAY)return null
            val regions=(cards+listOfNotNull(empty)+ctl+ns.single{it.viewIdResourceName=="$pkg:id/category_filter_compose_view"}).map{
                Rect().also(it::getBoundsInScreen)
            }
            if(regions.any{it.isEmpty}||svc.windows.any{other->other.id!=window&&other.layer>=host.layer&&
                    Rect().let{r->other.getBoundsInScreen(r);regions.any{Rect.intersects(it,r)}}})return null
            val signature=if(empty!=null)"VERIFIED_NATIVE_EMPTY:"+cat.name+":"+expectedPage
                else dailyPositionSignature().takeIf{it.isNotBlank()}?:return null
            return if(live())SharedChallengeContinuation.ListStamp(window,day,cat,signature) else null
        }
        suspend fun sample():SharedChallengeContinuation.ListStamp? {
            val epoch=DetailEvents.generation()
            val before=stamp()?:return null
            val named=if(menu)nativeTailSelection(before.window) else null
            val decision=try{if(named!=null){
                    if(named==cat)TomorrowCategoryStart.Action.ACCEPT else TomorrowCategoryStart.Action.REFUSE
                }else TomorrowCategoryStart.decide(cat,tomorrowTiles().second).action}
                catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(_:Exception){return null}
            return before.takeIf{decision==TomorrowCategoryStart.Action.ACCEPT&&stamp()==before&&DetailEvents.generation()==epoch&&
                (!menu||nativeTailSelection(before.window)?.let{it==cat}!=false)}
        }
        var measured:SharedChallengeContinuation.ListStamp?=null
        val verified=kotlinx.coroutines.withTimeoutOrNull(6500L){
            SharedChallengeContinuation.stableList(day,cat,::live,{sample().also{measured=it}}){delay(it)}
        }==true
        return measured?.takeIf{verified&&live()}
    }

    /** Read the one actually selected native category first, then use the same two-frame list proof as MAX. */
    internal suspend fun measureCurrentOfficialList(allowed:Set<Cat>,target:String,pass:ReserveDay.Pass?=null,
        live:()->Boolean):CurrentOfficialResume.ListReturn? {
        if(allowed.isEmpty()||!live()||ReserveDay.active!==pass)return null
        val window=ManualTomorrow.nativeShape(svc,pass!=null,list=true)?:return null
        val epoch=DetailEvents.generation()
        val named=if(pass==null)nativeTailSelection(window) else null
        val picked=if(named!=null)named.takeIf{it in allowed}?:return null else {
            val tiles=try{tomorrowTiles().second}catch(e:kotlinx.coroutines.CancellationException){throw e}
                catch(_:RuntimeException){return null}
            val selected=tiles.singleOrNull{it.kind==TomorrowCategoryStart.Kind.SELECTED}?.cat?.takeIf{it in allowed}?:return null
            if(TomorrowCategoryStart.decide(selected,tiles).action!=TomorrowCategoryStart.Action.ACCEPT)return null
            selected
        }
        if(DetailEvents.generation()!=epoch||ManualTomorrow.nativeShape(svc,pass!=null,list=true)!=window)return null
        val measured=observeSharedCategoryStamp(picked,target,live,pass,menu=pass==null)?:return null
        return CurrentOfficialResume.ListReturn(measured.window,measured.day,measured.category,measured.position)
            .takeIf{live()&&measured.window==window&&DetailEvents.generation()==epoch}
    }

    /** Admit only the exact round-tripped current list into the normal column scanner; performs no input. */
    internal suspend fun acceptCurrentOfficialList(returned:CurrentOfficialResume.ListReturn,pass:ReserveDay.Pass?=null,
        live:()->Boolean):Boolean {
        if(returned.day!=(pass?.target?:scanDate)||ReserveDay.active!==pass||!live())return false
        val same=observeSharedCategoryStamp(returned.cat,returned.day,live,pass,menu=pass==null)?:return false
        if(same.window!=returned.id||same.position!=returned.position||!live())return false
        activeFilteredCategory=returned.cat
        if(pass==null)continueInCategory=returned.cat
        return true
    }
    /** Keep a proven native joinable list in place after closing the task's final Boost dialog. */
    suspend fun keepTodayCategory(cat:Cat):Boolean {
        val position=todayList(cat)?:return false
        val selected=try{tomorrowTiles().second.filter{it.kind==TomorrowCategoryStart.Kind.SELECTED}}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){return false}
        if(selected.singleOrNull()?.cat!=cat||todayList(cat)!=position)return false
        continueInCategory=cat
        Logger.i("CHQUEUE","category=$cat reused_after_max=true")
        return true
    }
    /** R40: actual icon selection inside the native strip; never fall back to all-category scanning. */
    suspend fun prepareFilteredCategory(cat: Cat, allowLoginSubmission:Boolean=true, dayOffset:Int=0,
        /** 12/06 Codex review C: the column re-check only navigates; it never writes the login record. */
        recordLogin:Boolean=dayOffset==0,manualNative:(()->Boolean)?=null): Boolean {
        check(dayOffset==0||dayOffset==1){"bad_day_offset"}
        continueInCategory=null
        preparedTomorrowTop=null
        // H14 R5: the evening pass (dayOffset 1) only navigates; it never writes today's login record.
        if(manualNative!=null){
            // Foreground-only navigation. No wake, launch, Back, Recents, coordinate fallback or popup recovery on this path.
            if(!manualNative())return false
            for(label in listOf("\u305f\u3081\u308b","\u30c1\u30e3\u30ec\u30f3\u30b8")){
                if(hasJoinableTab())break
                if(!manualNative())return false
                val n=ui.activeNodes(pkg=pkg,foregroundOnly=true).singleOrNull{it.isVisibleToUser&&it.isEnabled&&ui.label(it)==label}?:return false
                if(!n.refresh()||!manualNative()||!ui.clickSemantic(n))return false
                delay(800)
            }
            if(!manualNative()||!hasJoinableTab())return false
        }else{
        if(!canUseExistingInput())return false
        wakeScreen(); ensureForeground()
        if(MaxBoostCoordinator.visible(svc))MaxBoostCoordinator.refuseGenericNavigation(svc)
        val clearToday=dayOffset==0&&CurrentResumeUiConflict.stableTodayTravelAnchor(svc,scanDate,verifiedAdsHandback)
        check(StartupFlow(svc,existingInputFence).prepare("NAV"+System.currentTimeMillis(),launch=false,allowLoginSubmission=allowLoginSubmission,recordLogin=recordLogin,checkLegacyHandover=!clearToday).ok) { "startup_popup_blocks_category_navigation" }
        clearCategoryOverlays()
        check(ensureListPage() && ensureChallengeTab()) { "filtered_list_unreachable" }
        clearCategoryOverlays()
        val currentToday=dayOffset==0&&CurrentResumeUiConflict.stableTodayTravelAnchor(svc,scanDate,verifiedAdsHandback)
        check(StartupFlow(svc,existingInputFence).prepare("CATNAV"+System.currentTimeMillis(),launch=false,allowLoginSubmission=allowLoginSubmission,recordLogin=recordLogin,checkLegacyHandover=!currentToday).ok){"category_popup_blocks_navigation"}
        }
        // A selected joinable tab does not expand its collapsed header when tapped again.
        check(scrollToTop()) { "filtered_navigation_top_not_verified" }
        if(categoryRow()==null){
            check(selectNativeChallengeTab("参加可能"){categoryRow()!=null&&ui.activeLabels(pkg=pkg).any{it=="今日"||it=="明日"}}){"native_joinable_tab_not_verified"}
        }
        repeat(12) { if (categoryRow() == null) delay(400) }
        check(categoryRow() != null && ensureJoinableTab() && selectDate(dayOffset)) { "native_category_strip_not_observed" }
        if(manualNative==null)awaitClearCategoryFrame() else check(manualNative()){"manual_native_frame_unverified"}
        for(reset in 0 until 4){
            val r=Rect();(categoryRow()?:error("category_strip_disappeared")).getBoundsInScreen(r)
            val allVisible=ui.activeNodes(pkg=pkg,foregroundOnly=true).any{n->val b=Rect();n.getBoundsInScreen(b);n.isVisibleToUser&&ui.label(n)=="すべて"&&r.contains(b)&&b.width()>0}
            if(allVisible)break
            if(!scrollCategoryStrip(false))break
        }
        ui.refreshCache()
        val all = ui.activeNodes(pkg = pkg,foregroundOnly=true).firstOrNull { it.isVisibleToUser && ui.label(it) == "すべて" }
        // H14 R5c: the 明日 strip has no 「すべて」; accepted only for dayOffset 1 with the strip proven at its start.
        val noAllChip=all==null
        if(all==null){
            val actions=categoryStripActions()
            val backward=setOf(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id,AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            val forward=setOf(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id,AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            check(TomorrowCategoryStart.withoutAllChip(dayOffset,false,actions,backward,forward)){"category_all_reset_not_observed"}
            Logger.i("CHSTRIP","no_all_chip dayOffset="+dayOffset+" stripAtStart=true actions="+actions)
        } else {
            val allBounds = Rect(); all.getBoundsInScreen(allBounds)
            check(ui.clickSemantic(all)){"category_all_semantic_dispatch_failed"}; delay(800)
        }
        var overlapTried=false
        var lateOverlayDismissed=false
        repeat(8) { scan ->
            check(!stop&&manualNative?.invoke()!=false) { "user_stopped" }
            if(manualNative==null)awaitClearCategoryFrame() else check(manualNative()){"manual_native_frame_unverified"}
            val strip = Rect(); (categoryRow() ?: error("category_strip_missing")).getBoundsInScreen(strip)
            val candidates = ui.activeNodes(pkg = pkg,foregroundOnly=true).filter { n ->
                val b = Rect(); n.getBoundsInScreen(b)
                n.isVisibleToUser && n.isEnabled && n.isClickable && n.childCount == 0 && ui.label(n).isBlank() &&
                    strip.contains(b) && b.width() > 0 && b.height() >= strip.height() * .6 && b.width().toDouble() / b.height() in .8..1.3
            }
            if(noAllChip){
                // Without a 「すべて」 reset one category is already selected: strict tile classes, no tap on anything unclear.
                val (nodes,tiles)=tomorrowTiles()
                val d=TomorrowCategoryStart.decide(cat,tiles)
                Logger.i("CHSTRIP","tomorrow_tiles cat="+cat+" scan="+scan+" tiles="+tiles.map{it.kind.name+":"+it.cat}+" decision="+d)
                when(d.action){
                    TomorrowCategoryStart.Action.REFUSE->error("tomorrow_category_"+d.reason)
                    TomorrowCategoryStart.Action.ACCEPT->return finishTomorrowCategory(cat,"alreadySelected")
                    TomorrowCategoryStart.Action.TAP->{
                        val target=nodes[d.index];val tapped=Rect();target.getBoundsInScreen(tapped)
                        check(target.isEnabled&&target.isClickable){"tomorrow_category_target_not_clickable"}
                        check(dateLabel()=="明日"){"tomorrow_date_lost_before_tap"}
                        dumpUi("category_"+cat.name+"_observed_before")
                        Logger.i("CHQUEUE","category="+cat+" tomorrowTap bounds="+tapped+" scan="+scan)
                        check(ui.clickSemantic(target)){"category_icon_semantic_dispatch_failed"}; delay(900)
                        repeat(10){
                            val (after,afterTiles)=tomorrowTiles()
                            val at=after.indexOfFirst{n->Rect().also{n.getBoundsInScreen(it)}==tapped}
                            if(at>=0&&TomorrowCategoryStart.tappedSelected(cat,afterTiles,at))return finishTomorrowCategory(cat,"tapped")
                            // 12/06 19:53: ANA scrolls the strip after BIKE/CAR is selected; the selected tile moved, not the selection.
                            if(TomorrowCategoryStart.selectedAfterStripMoved(cat,afterTiles))return finishTomorrowCategory(cat,"tapped_strip_moved")
                            delay(400)
                        }
                        error("category_selection_not_verified_"+cat)
                    }
                    TomorrowCategoryStart.Action.SCAN_ON->{}
                }
            }
            val matches = if(noAllChip) emptyList<AccessibilityNodeInfo>() else inspectCategory { bitmap -> candidates.filter { n ->
                val b = Rect(); n.getBoundsInScreen(b)
                tilePixels(bitmap, b)?.let { CategoryChipVision.matches(cat, b.width(), b.height(), it) } == true
            } }?:error("category_icon_screenshot_unavailable")
            check(matches.size <= 1) { "category_icon_ambiguous_" + cat }
            if (matches.size == 1) {
                val b = Rect(); matches.single().getBoundsInScreen(b)
                dumpUi("category_" + cat.name + "_observed_before")
                Logger.i("CHQUEUE", "category=" + cat + " actualIconBounds=" + b + " strip=" + strip + " scan=" + scan)
                val reloadOwner=CheckinRuntime.ownership.owner()
                val reloadWindow=FocusedOwnedWindow.window(svc,pkg)
                val reloadBefore=DetailEvents.generation()
                val reloadForeign=svc.anaForeignWindowSequence.get()
                fun reloadLive():Boolean=dayOffset==0&&reloadOwner!=null&&reloadOwner.app=="ANA"&&reloadOwner.run==AutoAccessibilityService.currentRunId&&
                    CheckinRuntime.ownership.valid(reloadOwner,SystemClock.elapsedRealtime())&&
                    svc.anaForeignWindowSequence.get()==reloadForeign&&TokyoDate.of()==scanDate&&
                    reloadWindow!=null&&FocusedOwnedWindow.window(svc,pkg)==reloadWindow&&!stop
                check(ui.clickSemantic(matches.single())){"category_icon_semantic_dispatch_failed"}
                var actualLoad=false
                repeat(6){
                    delay(150)
                    if(reloadLive()&&DetailEvents.generation()>reloadBefore&&dateControls().singleOrNull()?.let{ui.label(it)}=="\u4eca\u65e5"){
                        ui.refreshCache()
                        val ns=ui.foregroundNodes().filter{it.windowId==reloadWindow&&it.isVisibleToUser&&it.packageName?.toString()==pkg}
                        val targetList=ns.singleOrNull{it.viewIdResourceName=="$pkg:id/list"}
                        val selected=reloadWindow?.let(::nativeTailSelection)
                        val intended=if(selected!=null)selected==cat else try{
                            TomorrowCategoryStart.decide(cat,tomorrowTiles().second).action==TomorrowCategoryStart.Action.ACCEPT
                        }catch(e:kotlinx.coroutines.CancellationException){throw e}catch(_:RuntimeException){false}
                        val exactChildren=if(targetList!=null&&intended&&reloadLive())
                            ns.filter{CardOwnershipPolicy.belongsTo(it,targetList,{n->n.parent}){n->
                                n.windowId==reloadWindow&&n.packageName?.toString()==pkg
                            }} else emptyList()
                        actualLoad=actualLoad||ChallengeScanPolicy.listLoading(exactChildren.map{n->
                            val r=Rect().also(n::getBoundsInScreen)
                            ChallengeScanPolicy.ScanNode(n.className?.toString(),n.viewIdResourceName,r.left,r.top,r.right,r.bottom)
                        })
                    }
                }
                repeat(10) {
                    val freshStrip = Rect(); (categoryRow() ?: error("category_strip_missing_after_selection")).getBoundsInScreen(freshStrip)
                    val isSelected = inspectCategory { selected -> ui.activeNodes(pkg = pkg,foregroundOnly=true).any { n ->
                        val currentBounds = Rect(); n.getBoundsInScreen(currentBounds)
                        n.isVisibleToUser && n.isClickable && n.childCount == 0 && ui.label(n).isBlank() &&
                            freshStrip.contains(currentBounds) && tilePixels(selected, currentBounds)?.let {
                                CategoryChipVision.selectedBackground(cat, it)
                            } == true
                    } }?:error("category_selected_screenshot_unavailable")
                    val cards = visibleDailyCards(cat)
                    if (isSelected) {
                        check(scrollToTop()) { "filtered_list_top_not_verified_"+cat }
                        delay(700)
                        seenDailyTitles.clear(); observedDailyTitles=0
                        activeFilteredCategory = cat
                        if(actualLoad&&reloadLive()&&reloadWindow!=null)
                            todayDatePins[cat]=TodayDatePin(svc.resumeObservationSession,reloadForeign,reloadWindow,scanDate,cat)
                        dumpUi("category_" + cat.name + "_verified")
                        Logger.i("CHQUEUE", "category=" + cat + " iconSelected=true visibleDaily=" + cards.map { it.title })
                        return true
                    }
                    delay(400)
                }
                error("category_selection_not_verified_" + cat)
            }
            if(!scrollCategoryStrip(true)){
                // A promo can cover the target and leave other chips visible. Re-read after a verified close.
                if(manualNative==null&&scan<7&&!lateOverlayDismissed&&!stop&&TokyoDate.of()==scanDate&&dismissCategoryOverlay()){
                    lateOverlayDismissed=true
                    Logger.i("CHSTRIP","category=$cat retry_after_late_overlay=true")
                    return@repeat
                }
                check(!overlapTried){"category_strip_no_movement_"+cat};overlapTried=true
                val r=Rect();(categoryRow()?:error("category_strip_missing")).getBoundsInScreen(r)
                val before=categoryStripSignature();val plan=CategoryDragPlan.points(r.left,r.right,false)?:error("category_overlap_bounds")
                ui.swipeSlow(plan.first,r.centerY(),plan.second,r.centerY(),1400);delay(750);ui.refreshCache()
                check(categoryStripSignature()!=before){"category_overlap_did_not_move_"+cat}
                Logger.i("CHSTRIP","category="+cat+" bounded_overlap_scan=true;full_icon_required")
            }
        }
        error("category_icon_not_found_" + cat)
    }

    /** Native semantic actions for these observed tabs, with fresh post-transition verification. */
    private suspend fun selectNativeChallengeTab(label:String,verified:()->Boolean):Boolean {
        repeat(2){attempt->
            check(!stop&&AutoAccessibilityService.isConnected()&&TokyoDate.of()==scanDate){"challenge_tab_cancelled_or_disconnected"}
            ui.refreshCache()
            val tab=ui.activeNodes(pkg=pkg,foregroundOnly=true).singleOrNull{it.isVisibleToUser&&it.isEnabled&&ui.label(it)==label}
                ?:return false
            // 11/27 00:36 and 00:42: after an ANA restart the semantic click on 参加中 reported ok twice and the
            // tab never moved; a plain tap on the same tab switched it at once. The second attempt taps it.
            val r=android.graphics.Rect().also{tab.getBoundsInScreen(it)}
            // Review S5: the coordinate tap is sent only when a fresh tree still shows exactly one tab with this label at the
            // same bounds; anything else sends nothing this attempt.
            val sameTab=attempt>0&&r.width()>0&&r.height()>0&&run{ui.refreshCache()
                ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{it.isVisibleToUser&&it.isEnabled&&ui.label(it)==label}
                    .singleOrNull()?.let{n->android.graphics.Rect().also{n.getBoundsInScreen(it)}==r}==true}
            if(attempt>0&&!sameTab)Logger.i("CHTAB","label="+label+" tap_refused target_moved_or_ambiguous")
            val dispatched=if(attempt>0)(sameTab&&ui.tap(r.centerX(),r.centerY())) else ui.clickSemantic(tab)
            Logger.i("CHTAB","label="+label+" nativeDispatched="+dispatched+" attempt="+attempt+if(attempt>0)" tap="+r.centerX()+","+r.centerY() else "")
            if(dispatched){
                delay(1200)
                repeat(12){ui.refreshCache();if(verified())return true;check(!stop&&AutoAccessibilityService.isConnected()){"challenge_tab_disconnected"};delay(400)}
            }
        }
        return false
    }
    /** Only 参加中 → 進行中 and this exact business day; yesterday's PROCESSING is excluded. */
    suspend fun auditParticipating(run:String, requiredKeys:Set<String> = emptySet(),
        maxDetail: (suspend (ChallengeCard) -> Unit)? = null):List<ChallengeCard>{
        FixedPlainAuditIsolation.optional({FixedPlainGuard.reconcileAtOrdinaryAudit(svc,this,scanDate)},
            {!stop&&ManualTomorrow.navigationFrame(svc)!=null},{Logger.i("FIXED_COMPAT",it)})
        return auditBoundParticipating(run,requiredKeys,false,maxDetail)
    }
    internal suspend fun auditBoundParticipating(run:String,requiredKeys:Set<String>,plain:Boolean,
        maxDetail: (suspend (ChallengeCard) -> Unit)?):List<ChallengeCard> {
        check(ensureListPage() && ensureChallengeTab()) { "participating_list_unreachable" }
        val filters={ui.activeLabels(pkg=pkg).contains("進行中")}
        // 11/27 00:36–01:18: a second audit in the same run found 参加中 already selected but scrolled down by the
        // first audit, so its すべて/進行中 filter row was off screen and re-selecting the tab does not scroll back.
        check(selectNativeChallengeTab("参加中",filters)||(scrollToTop().also{ui.refreshCache()}&&filters())){"participating_tab_not_verified"}
        val subTab = if (maxDetail == null) "進行中" else "すべて"
        check(selectNativeChallengeTab(subTab){ui.activeNodes(pkg=pkg,foregroundOnly=true).any{it.isVisibleToUser&&it.viewIdResourceName=="$pkg:id/list"}}){"participating_filter_not_verified"}
        check(scrollToTop()){"participating_top_not_verified"}
        // Codex review B6 (5): the top is proved by ANA's own list (it offers no backward scroll), not by a still signature.
        ui.refreshCache()
        val topVerified=ui.activeNodes(pkg=pkg,foregroundOnly=true).firstOrNull{it.isVisibleToUser&&it.viewIdResourceName=="$pkg:id/list"}
            ?.actionList?.none{it.id==AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD}==true
        var anyCard=false
        val found=linkedMapOf<String,ChallengeCard>();var previous="";var stable=0
        participatingAmbiguous.clear();participatingExhausted=false
        val reviewed = mutableSetOf<String>()
        repeat(40){page->
            check(!stop&&AutoAccessibilityService.isConnected()&&TokyoDate.of()==scanDate){"participating_scan_cancelled"}
            ui.refreshCache()
            val ns=ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{it.isVisibleToUser}
            val list=ns.firstOrNull{it.viewIdResourceName=="$pkg:id/list"}?:error("participating_native_list_missing")
            if(ns.any{it.viewIdResourceName=="$pkg:id/text_name"})anyCard=true
            var detailCandidate: Pair<ChallengeCard, AccessibilityNodeInfo>? = null
            for(n in ns.filter{it.viewIdResourceName=="$pkg:id/text_name"}){
                val fields=nativeCardFields(n)
                val deadline=fields.singleOrNull{it.viewIdResourceName=="$pkg:id/text_period"}?.let{ui.label(it)}
                // Codex review B4: a node that may be a required card but whose date is unreadable, or whose title several
                // required columns share, leaves those keys ambiguous (neither found nor proven absent).
                participatingAmbiguous.addAll(ParticipatingKeyPolicy.ambiguous(ui.label(n),deadline,scanDate,requiredKeys))
                // Codex review round 3 (B-C): a tagged card joined from today's list is found by the same reading, under the
                // column its record was made in (the scan keys a card by the selected column, not by its title's word).
                val card=Cards.fromTodayTitle(ui.label(n))?.let{c->ParticipatingKeyPolicy.recorded(c,requiredKeys)}
                if(card!=null&&ParticipatingDayPolicy.inspect(deadline,scanDate,card.key,st.catOn(card.cat),card.meters,st.kmOf(card.cat)*1000,requiredKeys)){
                    found[card.key]=card
                    if(maxDetail!=null&&detailCandidate==null&&card.key in requiredKeys&&card.key !in reviewed&&
                        (plain||fields.singleOrNull{it.viewIdResourceName=="$pkg:id/boost_count_text"}?.let{ui.label(it)}=="5"))
                        detailCandidate=card to n
                }
            }
            if(maxDetail!=null&&detailCandidate!=null){
                val (card, title) = detailCandidate
                reviewed.add(card.key)
                reviewParticipatingMax(card, title, maxDetail,plain)
                if(reviewed.containsAll(requiredKeys))return found.values.toList()
                return@repeat
            }
            dumpUi("participating_in_progress_"+run+"_"+page)
            val signature=dailyPositionSignature()
            stable=if(signature==previous)stable+1 else 0;previous=signature
            // Codex review B5: only an end ANA itself shows (no forward scroll, nothing loading) proves the list was read whole;
            // a stalled signature still returns what was found, but nothing missing from it proves an absence.
            val loading=ChallengeScanPolicy.listLoading(ns.map{n->val r=Rect();n.getBoundsInScreen(r)
                ChallengeScanPolicy.ScanNode(n.className?.toString(),n.viewIdResourceName,r.left,r.top,r.right,r.bottom)})
            if(stable>=3&&!loading&&!list.actionList.any{it.id==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD}){
                // Codex review B6 (5): an absence needs a loaded list (cards rendered on the verified 進行中 sub-page), its top
                // proved by ANA, and its end; an empty shell or an unproved top returns what was found and proves nothing.
                participatingExhausted=ParticipatingReadPolicy.exhausted(topVerified,anyCard,stable,loading,false)
                Logger.i("CHPART","run=$run end top=$topVerified cards=$anyCard exhausted=$participatingExhausted")
                return found.values.toList()}
            val moved=ui.scopedScroll(list,AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);delay(500)
            if(!moved||dailyPositionSignature()==signature){val(w,h)=screen();swipeListWithFallback(w,h,false)}
            if(stable>=5&&dailyPositionSignature()==signature)return found.values.toList()
        }
        error("participating_in_progress_scan_budget_exhausted")
    }
    private suspend fun reviewParticipatingMax(card: ChallengeCard, title: AccessibilityNodeInfo,
        read: suspend (ChallengeCard) -> Unit,semanticOnly:Boolean=false) {
        fun live() = !stop && AutoAccessibilityService.isConnected() && TokyoDate.of() == scanDate
        fun foreground() = ui.activeNodes(pkg=pkg,foregroundOnly=true).filter { it.isVisibleToUser }
        fun sameList(ns: List<AccessibilityNodeInfo>): Boolean =
            ns.any { it.viewIdResourceName == "$pkg:id/list" } &&
                ReserveHandover.listOrHome(ns.mapNotNull { it.viewIdResourceName }.toSet(), ns.map { ui.label(it) })
        fun exactTitle(n: AccessibilityNodeInfo): Boolean =
            n.isVisibleToUser && n.viewIdResourceName == "$pkg:id/text_name" && Cards.sameListTitle(ui.label(n), card.title) &&
                nativeCardFields(n).singleOrNull { it.viewIdResourceName == "$pkg:id/text_period" }
                    ?.let { DailyCardDeadline.matches(ui.label(it), scanDate) } == true
        fun exactDetailClose(): AccessibilityNodeInfo? {
            ui.refreshCache()
            val ns = foreground()
            val name = ns.singleOrNull { it.viewIdResourceName == "$pkg:id/text_name" }?.let { ui.label(it) }
            val date = ns.singleOrNull { it.viewIdResourceName == "$pkg:id/text_date" }?.let { ui.label(it) }
            if (!ReserveHandover.detailOf(ns.mapNotNull { it.viewIdResourceName }.toSet(), ns.map { ui.label(it) },
                    name, date, card.title, scanDate)) return null
            return ns.singleOrNull { it.viewIdResourceName == "$pkg:id/close" && it.isEnabled && it.isClickable }
        }
        suspend fun awaitList(): Boolean {
            var stable = 0
            repeat(14) {
                if (!live()) return false
                ui.refreshCache()
                stable = if (sameList(foreground())) stable + 1 else 0
                if (stable >= 3) return true
                delay(450)
            }
            return false
        }

        repeat(2) { attempt ->
            if (!live() || !AccountSafety.authorize(svc, "handover_max_review")) return
            ui.refreshCache()
            val visible = foreground()
            if (!sameList(visible)) return
            val n = visible.singleOrNull(::exactTitle) ?: return@repeat
            if (attempt == 0 && n.windowId != title.windowId) return
            val bounds = android.graphics.Rect().also { n.getBoundsInScreen(it) }
            if (bounds.isEmpty) return@repeat
            val item = nativeCardFields(n).firstOrNull()?.takeIf { it.isClickable && it.isEnabled && it.isVisibleToUser }
            fun mayOpen() = live() && svc.rootInActiveWindow?.windowId == n.windowId &&
                n.refresh() && exactTitle(n) && android.graphics.Rect().also { n.getBoundsInScreen(it) } == bounds
            dumpUi("handover_detail_before_"+card.cat.name+"_"+attempt)
            val sent = if(semanticOnly){
                if(attempt!=0||item==null||!item.refresh()||!mayOpen()||!ui.nativeInputOk())return
                ui.clickSemanticSent(item){ui.nativeInputOk()&&mayOpen()&&item.windowId==n.windowId&&item.refresh()&&item.isVisibleToUser&&item.isEnabled&&item.isClickable}
            }else if (attempt == 0 && item != null) ui.clickSemanticSent(item, ::mayOpen)
                else ui.tapSent(bounds.centerX(), bounds.centerY(), ::mayOpen)
            Logger.i("RESERVE","handover_detail_open key=${card.key} sent=$sent attempt=$attempt semantic=${attempt==0&&item!=null}")
            if (!sent) return@repeat
            repeat(16) {
                if (!live()) return
                if (exactDetailClose() != null) {
                    read(card)
                    if (!live()) return
                    val close = exactDetailClose() ?: error("handover_detail_changed")
                    check(ui.clickSemanticSent(close) { live() && close.refresh() && close.isVisibleToUser }) {
                        "handover_detail_close_unverified"
                    }
                    check(awaitList()) { "handover_list_return_unverified" }
                    return
                }
                delay(450)
            }
            if (!awaitList()) {
                FaultStore.capture(svc, AutoAccessibilityService.currentRunId, "challenge", "handover_detail_unverified", card.cat.name)
                error("handover_detail_unverified")
            }
        }
        FaultStore.capture(svc, AutoAccessibilityService.currentRunId, "challenge", "handover_detail_not_opened", card.cat.name)
    }

    private val scanDate=TokyoDate.of()
    /** Filled by [auditParticipating]: required keys it could neither find nor rule out. */
    val participatingAmbiguous=linkedSetOf<String>()
    /** Set by [auditParticipating] only when ANA's own list end was reached with nothing loading (Codex review B5). */
    var participatingExhausted=false;private set
    var observedDailyTitles=0;private set
    private val seenDailyTitles=mutableSetOf<String>()

    /** Complete native joinable discovery before any acquisition. No participating-list scan. */
    suspend fun scanFilteredChallenges(cat:Cat,maxMeters:Int):List<ChallengeCard> = scanFilteredColumn(cat,maxMeters).cards
    /** The complete joinable read of one column: eligible cards plus same-day candidates it could not place (待核实). */
    suspend fun scanFilteredColumn(cat:Cat,maxMeters:Int):ColumnScan<ChallengeCard> =
        scanFilteredColumn(cat,maxMeters,scope=null)
    private suspend fun scanFilteredColumn(cat:Cat,maxMeters:Int,scope:MeasuredColumn?):ColumnScan<ChallengeCard> {
        columnMaxMeters=maxMeters;columnTrace=ScanInstanceTrace();columnFrame=0
        try{
            val cards=scanFilteredCards(cat,maxMeters,scope)
            // Codex review B6 (2): per instance within this scan only; a title seen in the list but never read is kept too.
            val unclear=columnTrace.stillUnclear{t->Cards.fromTodayTitle(t)?.let{c->c.meters==null||c.meters<=maxMeters}?:
                UnknownDailyCardPolicy.mustReview(t,true,1)}
            unclear.forEach{t->onUnplaced?.invoke(t)}
            return ColumnScan(cards,unclear)
        }finally{columnMaxMeters=null}
    }
    private class MeasuredColumn(val owner:UiOwnership.Token,val window:Int,val current:()->Boolean,
        val observe:suspend ()->SharedChallengeContinuation.ListStamp?,val revision:Long,
        var terminal:NativeColumnTail?=null,val menu:Boolean=false,
        var freshBusinessDay:Boolean=false,var continuous:Boolean=true,
        val coverage:TodayMenuProof.NativeCoverage=TodayMenuProof.NativeCoverage(),var explicitEmpty:Boolean=false)
    internal data class HandedBackScan(val result:ColumnScan<ChallengeCard>,val terminal:NativeColumnTail?,
        val freshBusinessDay:Boolean=false,val continuous:Boolean=false)
    private data class TodayDatePin(val session:String,val foreign:Long,val window:Int,val day:String,val cat:Cat)
    private val todayDatePins=mutableMapOf<Cat,TodayDatePin>()

    private fun aggregatePageDate(window:Int):Boolean {
        val ns=ui.foregroundNodes().filter{it.windowId==window&&it.isVisibleToUser&&it.packageName?.toString()==pkg}
        val list=ns.singleOrNull{it.viewIdResourceName=="$pkg:id/list"}?:return false
        val dates=ns.filter{it.viewIdResourceName=="$pkg:id/text_name"&&
            CardOwnershipPolicy.belongsTo(it,list,{n->n.parent},{n->n.windowId==window&&n.packageName?.toString()==pkg})}
        return dates.any{title->nativeCardFields(title).singleOrNull{n->
            n.isVisibleToUser&&n.viewIdResourceName=="$pkg:id/text_period"&&n.windowId==window
        }?.let{DailyCardDeadline.matches(ui.label(it),scanDate)}==true}
    }

    private fun aggregatePageMarks(window:Int):List<String> {
        val ns=ui.foregroundNodes().filter{it.windowId==window&&it.isVisibleToUser&&it.packageName?.toString()==pkg}
        val list=ns.singleOrNull{it.viewIdResourceName=="$pkg:id/list"}?:return emptyList()
        return ns.filter{it.viewIdResourceName=="$pkg:id/text_name"&&
            CardOwnershipPolicy.belongsTo(it,list,{n->n.parent},{n->n.windowId==window&&n.packageName?.toString()==pkg})}
            .mapNotNull{title->
                val period=nativeCardFields(title).singleOrNull{n->n.isVisibleToUser&&n.windowId==window&&
                    n.viewIdResourceName=="$pkg:id/text_period"}?:return@mapNotNull null
                val date=ui.label(period)
                val ordinal=nativeCardFields(title).firstOrNull()?.collectionItemInfo?.rowIndex?.takeIf{it>=0}
                if(DailyCardDeadline.readable(date)&&ordinal!=null) ordinal.toString()+"|"+Dist.normalize(ui.label(title)).trim()+"|"+date else null
            }
    }
    private fun physicalCurrentQueue(window:Int,category:Cat,live:()->Boolean,menu:Boolean=false):Boolean {
        if(!live()||ReserveDay.active!=null||TokyoDate.of()!=scanDate||FocusedOwnedWindow.window(svc,pkg)!=window||
            !CurrentResumeUiConflict.unobstructedList(svc,scanDate,window)||dateControls().singleOrNull()?.let{
                it.windowId==window&&ui.label(it)=="今日"
            }!=true)return false
        val nodes=ui.foregroundNodes().filter{it.isVisibleToUser&&it.windowId==window}
        val list=nodes.singleOrNull{it.viewIdResourceName=="$pkg:id/list"}?:return false
        if(nodes.count{it.viewIdResourceName=="$pkg:id/category_filter_compose_view"}!=1)return false
        fun inList(node:AccessibilityNodeInfo):Boolean {
            var parent=node.parent
            repeat(12){
                val item=parent?:return false
                if(item.windowId!=window)return false
                if(item==list)return true
                parent=item.parent
            }
            return false
        }
        val titles=nodes.filter{it.viewIdResourceName=="$pkg:id/text_name"}
        val empty=nodes.singleOrNull{ui.label(it)=="参加可能なチャレンジはありません"&&inList(it)}
        return live()&&(if(titles.isEmpty())empty!=null else empty==null&&titles.all{
            inList(it)&&(menu||Cards.fromTodayTitle(ui.label(it))?.cat==category)
        })
    }
    internal suspend fun visibleHandedBackCards(cat:Cat,maxMeters:Int,live:()->Boolean,menu:Boolean=false):List<ChallengeCard> {
        if(activeFilteredCategory!=cat||!live()||ReserveDay.active!=null)return emptyList()
        val proof=observeSharedCategoryStamp(cat,scanDate,live,menu=menu)?:return emptyList()
        if(!CurrentResumeUiConflict.unobstructedList(svc,scanDate,proof.window))return emptyList()
        val generation=DetailEvents.generation()
        val cards=CategoryRunSelection.plan(visibleDailyCards(cat,tail=true,menu=menu),maxMeters)
        return cards.takeIf{live()&&CurrentResumeUiConflict.unobstructedList(svc,scanDate,proof.window)&&
            DetailEvents.generation()==generation}.orEmpty()
    }
    internal suspend fun scanHandedBackColumn(cat:Cat,maxMeters:Int,live:()->Boolean,menu:Boolean=false):HandedBackScan {
        val revision=Prefs.fixedRevision.get()
        check(activeFilteredCategory==cat&&live()&&ReserveDay.active==null&&Prefs.fixedLive(revision)){"current_queue_scope_lost"}
        val owner=CheckinRuntime.ownership.owner()?.takeIf{it.app=="ANA"&&it.run==AutoAccessibilityService.currentRunId}
            ?:error("current_queue_lease_lost")
        val initial=observeSharedCategoryStamp(cat,scanDate,live,menu=menu)?:error("current_queue_native_list_unverified")
        val openingDay=TodayDatePin(svc.resumeObservationSession,svc.anaForeignWindowSequence.get(),initial.window,scanDate,cat)
        fun sameEpoch()=svc.resumeObservationSession==openingDay.session&&svc.anaForeignWindowSequence.get()==openingDay.foreign
        fun current()=activeFilteredCategory==cat&&Prefs.fixedLive(revision)&&
            (!menu||sameEpoch())&&CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())&&physicalCurrentQueue(initial.window,cat,live,menu)
        suspend fun observed()=observeSharedCategoryStamp(cat,scanDate,::current,menu=menu)?.takeIf{it.window==initial.window}
        var completeTop=false
        repeat(25){
            if(completeTop)return@repeat
            val measuredEpoch=DetailEvents.generation()
            val measured=observed()?:error("current_queue_native_list_category_or_day_changed")
            check(current()&&DetailEvents.generation()==measuredEpoch){"current_queue_native_list_changed"}
            val nodes=ui.foregroundNodes().filter{it.isVisibleToUser&&it.windowId==initial.window}
            val list=nodes.singleOrNull{it.viewIdResourceName=="$pkg:id/list"}?:error("current_queue_list_unreadable")
            fun completeCompact(n:AccessibilityNodeInfo):Boolean {
                if(!menu||n.isScrollable)return false
                val rowCount=n.collectionInfo?.rowCount?.takeIf{it in 1..64}?:return false
                val expected=(0 until rowCount).toSet()
                val actual=ui.foregroundNodes().filter{it.isVisibleToUser&&it.windowId==initial.window&&
                    it.viewIdResourceName=="$pkg:id/text_name"}.mapNotNull{title->
                    nativeCardFields(title).firstOrNull()?.takeIf{item->CardOwnershipPolicy.belongsTo(item,n,{it.parent}){
                        it.windowId==initial.window&&it.packageName?.toString()==pkg
                    }}?.collectionItemInfo?.rowIndex
                }
                return actual.size==rowCount&&actual.toSet()==expected
            }
            val action=list.actionList.map{it.id}.toSet()
            val back=when{
                AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id in action->
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id
                AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD in action->AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                else->null
            }
            val sig=dailyPositionSignature()
            if(back!=null){
                val generation=measuredEpoch
                check(ui.ownedNativeListScroll(list,owner,back){current()&&DetailEvents.generation()==generation}){
                    "current_queue_native_previous_page_not_dispatched"}
                delay(650);ui.refreshCache()
                check(current()&&dailyPositionSignature()!=sig){"current_queue_native_previous_page_unverified"}
            }else{
                val hasForward=AccessibilityNodeInfo.ACTION_SCROLL_FORWARD in action
                val trulyEmpty=measured.position.startsWith("VERIFIED_NATIVE_EMPTY:")
                check(ChallengeScanPolicy.verifiedCurrentListTop(trulyEmpty,list.isScrollable,hasForward,false)||(!hasForward&&completeCompact(list))){
                    "current_queue_top_not_proven"}
                val generation=DetailEvents.generation()
                delay(350);ui.refreshCache()
                val checked=ui.foregroundNodes().singleOrNull{it.isVisibleToUser&&it.windowId==initial.window&&
                    it.viewIdResourceName=="$pkg:id/list"}
                check(current()&&checked==list&&DetailEvents.generation()==generation&&dailyPositionSignature()==sig&&
                    (trulyEmpty||checked?.let{it.isScrollable&&it.actionList.any{a->a.id==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD}||completeCompact(it)}==true)&&
                    checked?.actionList.orEmpty().none{it.id==AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD||
                        it.id==AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id}){"current_queue_top_unstable"}
                check(observed()?.position==measured.position){"current_queue_day_category_or_top_changed"}
                completeTop=true
            }
        }
        check(completeTop){"current_queue_top_budget_or_proof_missing"}
        val scope=MeasuredColumn(owner,initial.window,::current,::observed,revision,menu=menu)
        val result=scanFilteredColumn(cat,maxMeters,scope)
        if(menu&&current()&&scope.freshBusinessDay)todayDatePins[cat]=openingDay
        return HandedBackScan(result,scope.terminal,menu&&current()&&todayDatePins[cat]==openingDay,
            menu&&scope.continuous&&(scope.explicitEmpty||scope.coverage.whole()))
    }
    /** Synchronous just-sampled Today list witness for an exact routing CAS, never new input permission. */
    internal fun pinTodaySharedList(stamp:SharedChallengeContinuation.ListStamp,live:()->Boolean):(() -> Boolean)? {
        val epoch=DetailEvents.generation();val session=svc.resumeObservationSession
        val foreign=svc.anaForeignWindowSequence.get();val revision=Prefs.fixedRevision.get()
        val event=svc.activityEvent;val owner=CheckinRuntime.ownership.owner()?:return null
        fun owned()=live()&&AutoAccessibilityService.instance===svc&&CheckinRuntime.ownership.owner()==owner&&
            CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())&&
            svc.resumeObservationSession==session&&svc.anaForeignWindowSequence.get()==foreign&&
            DetailEvents.generation()==epoch&&Prefs.fixedLive(revision)&&svc.activityEvent==event&&stamp.day==scanDate
        fun dom():String? {
            ui.refreshCache()
            if(!owned()||!physicalCurrentQueue(stamp.window,stamp.category,::owned,menu=true)||
                nativeTailSelection(stamp.window)?.let{it!=stamp.category}==true)return null
            if(!SharedChallengeContinuation.sameNativePosition(stamp,{scanTailFields(stamp)},::dailyPositionSignature))return null
            val nodes=ui.foregroundNodes().filter{it.isVisibleToUser&&it.windowId==stamp.window&&it.packageName?.toString()==pkg}
            if(nodes.isEmpty())return null
            return nodes.joinToString("\u0001"){n->listOf(n.viewIdResourceName,n.className,n.text,n.contentDescription,
                n.isSelected,n.isEnabled,Rect().also(n::getBoundsInScreen).toShortString()).joinToString("\u0000")}.takeIf{owned()}
        }
        val snapshot=dom()?:return null
        return {dom()==snapshot&&owned()}
    }

    private fun scanTailFields(stamp:SharedChallengeContinuation.ListStamp):String? {
        if(FocusedOwnedWindow.window(svc,pkg)!=stamp.window)return null
        val nodes=ui.foregroundNodes().filter{it.isVisibleToUser&&it.windowId==stamp.window}
        val titles=nodes.filter{it.viewIdResourceName=="$pkg:id/text_name"}
        if(stamp.position.startsWith("VERIFIED_NATIVE_EMPTY:")){
            if(titles.isNotEmpty())return null
            val list=nodes.singleOrNull{it.viewIdResourceName=="$pkg:id/list"}?:return null
            val empty=nodes.singleOrNull{ui.label(it)=="\u53c2\u52a0\u53ef\u80fd\u306a\u30c1\u30e3\u30ec\u30f3\u30b8\u306f\u3042\u308a\u307e\u305b\u3093"}?:return null
            var parent=empty.parent
            repeat(12){
                val current=parent?:return null
                if(current.windowId!=stamp.window)return null
                if(current==list)return stamp.position
                parent=current.parent
            }
            return null
        }
        if(titles.isEmpty())return null
        val raw=titles.map{title->
            val day=nativeCardFields(title).singleOrNull{it.viewIdResourceName=="$pkg:id/text_period"&&it.isVisibleToUser}
                ?:return null
            val label=ui.label(day).takeIf{it.isNotBlank()}?:return null
            listOf(ui.label(title),label,Rect().also(title::getBoundsInScreen).toShortString(),
                Rect().also(day::getBoundsInScreen).toShortString()).joinToString("\u0000")
        }.joinToString("\u0001")
        return java.security.MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            .joinToString(""){"%02x".format(it.toInt()and 255)}
    }
    /** Read identity from the selected ANA role itself. A horizontally reused slot proves nothing. */
    private fun nativeTailSelection(window:Int):Cat? {
        if(FocusedOwnedWindow.window(svc,pkg)!=window)return null
        val nodes=ui.foregroundNodes().filter{it.windowId==window&&it.isVisibleToUser}
        val strip=nodes.singleOrNull{it.viewIdResourceName=="$pkg:id/category_filter_compose_view"}?:return null
        val outer=Rect().also(strip::getBoundsInScreen)
        fun inside(node:AccessibilityNodeInfo):Boolean{
            var parent=node.parent
            repeat(12){
                val p=parent?:return false
                if(p.windowId!=window)return false
                if(p==strip)return true
                parent=p.parent
            }
            return false
        }
        val selected=nodes.filter{n->
            n.isSelected&&n.packageName?.toString()==pkg&&inside(n)&&Rect().also(n::getBoundsInScreen).let{
                !it.isEmpty&&outer.contains(it)&&it.width()<outer.width()
            }
        }
        return NativeColumnCategory.selected(selected.map{n->
            NativeColumnCategory.Role(n.isEnabled,n.text?.toString(),n.contentDescription?.toString())
        })
    }

    private fun freshTailDay(tail:NativeColumnTail,pass:ReserveDay.Pass?):Boolean{
        val expected=if(pass==null)"\u4eca\u65e5" else "\u660e\u65e5"
        if(ReserveDay.active!==pass||TokyoDate.of()!=(pass?.runDay?:scanDate)||
            tail.stamp.day!=(pass?.target?:scanDate))return false
        return ManualTomorrow.nativeShape(svc,pass!=null,list=true)==tail.stamp.window&&
            dateControls().singleOrNull()?.let{it.windowId==tail.stamp.window&&ui.label(it)==expected}==true
    }

    internal fun certifyEmptyTailSelector(tail:NativeColumnTail,pass:ReserveDay.Pass?=null,
        live:()->Boolean):NativeColumnTail? {
        if(!live())return null
        ui.refreshCache()
        if(!freshTailDay(tail,pass)||DetailEvents.generation()!=tail.generation||!Prefs.fixedLive(tail.revision))return null
        val actual=nativeTailSelection(tail.stamp.window)?.takeIf{it==tail.stamp.category}?:return null
        return tail.copy(nativeSelection=actual).takeIf{live()&&emptyTailStillCurrent(it,pass)&&live()}
    }

    internal fun emptyTailStillCurrent(tail:NativeColumnTail,pass:ReserveDay.Pass?=null):Boolean {
        val expectedSelection=tail.nativeSelection?.takeIf{it==tail.stamp.category}?:return false
        ui.refreshCache()
        if(!freshTailDay(tail,pass)||!Prefs.fixedLive(tail.revision)||DetailEvents.generation()!=tail.generation)return false
        val category=nativeTailSelection(tail.stamp.window)?.takeIf{it==expectedSelection}?:return false
        val fields=scanTailFields(tail.stamp)?:return false
        val position=if(tail.stamp.position.startsWith("VERIFIED_NATIVE_EMPTY:")){
            // scanTailFields just identified the actual native empty copy inside this current list.
            "VERIFIED_NATIVE_EMPTY:"+category.name+":"+(if(pass==null)"\u4eca\u65e5" else "\u660e\u65e5")
        }else dailyPositionSignature()
        val actual=SharedChallengeContinuation.ListStamp(tail.stamp.window,pass?.target?:scanDate,category,position)
        return tail.matches(actual,DetailEvents.generation(),Prefs.fixedRevision.get(),fields)&&
            freshTailDay(tail,pass)&&nativeTailSelection(tail.stamp.window)==category&&
            DetailEvents.generation()==tail.generation&&Prefs.fixedLive(tail.revision)
    }

    internal suspend fun confirmScannedEmpty(tail:NativeColumnTail,cat:Cat,maxMeters:Int,live:()->Boolean,menu:Boolean=false):Boolean {
        if(!live()||tail.stamp.category!=cat||tail.stamp.day!=scanDate||
            !tail.matches(tail.stamp,DetailEvents.generation(),Prefs.fixedRevision.get(),scanTailFields(tail.stamp)))return false
        val current=observeSharedCategoryStamp(cat,scanDate,live,menu=menu)?:return false
        if(!tail.matches(current,DetailEvents.generation(),Prefs.fixedRevision.get(),scanTailFields(current))||
            !CurrentResumeUiConflict.unobstructedList(svc,scanDate,current.window))return false
        val visible=CategoryRunSelection.plan(visibleDailyCards(cat,tail=true,menu=menu),maxMeters)
        return visible.isEmpty()&&live()&&(!menu||nativeTailSelection(current.window)?.let{it==cat}!=false)&&
            tail.matches(current,DetailEvents.generation(),Prefs.fixedRevision.get(),scanTailFields(current))&&
            CurrentResumeUiConflict.unobstructedList(svc,scanDate,current.window)
    }
    private suspend fun scanFilteredCards(cat:Cat,maxMeters:Int,scope:MeasuredColumn?):List<ChallengeCard> {
        check(activeFilteredCategory==cat&&(scope?.current?.invoke()?:ensureListPage())) { "filtered_category_context_lost" }
        val found=linkedMapOf<String,ChallengeCard>();val observedInScan=mutableSetOf<String>();var stable=0;var previous=""
        var emptyEndRefusedLogged=false;var loadingWaitLogged=false
        var previousEdge:Pair<String,List<String>>?=null
        val until=SystemClock.elapsedRealtime()+60_000L
        repeat(60){page->
            check(!stop&&AutoAccessibilityService.isConnected()&&TokyoDate.of()==scanDate){"filtered_scan_cancelled_or_date_changed"}
            check(SystemClock.elapsedRealtime()<until){"filtered_scan_time_budget_exhausted_"+cat}
            val generationAtPage=DetailEvents.generation()
            val verified=scope?.let{it.observe()?:error("current_queue_measured_page_scope_changed")}
            check(scope==null||(scope.current()&&DetailEvents.generation()==generationAtPage)){"current_queue_native_list_changed"}
            val cards=visibleDailyCards(cat,menu=scope?.menu==true)
            seenDailyTitles.addAll(cards.map{it.key});observedDailyTitles=seenDailyTitles.size;observedInScan.addAll(cards.map{it.key})
            CategoryRunSelection.plan(cards,maxMeters).forEach{found[it.key]=it}
            check(found.size<=256){"joinable_plan_capacity_exceeded"}
            val list=ui.activeNodes(pkg=pkg,foregroundOnly=true).firstOrNull{it.isVisibleToUser&&it.viewIdResourceName=="$pkg:id/list"}
                ?:error("filtered_native_list_unreadable")
            val signature=dailyPositionSignature()
            if(scope?.menu==true){
                val onPage=aggregatePageMarks(scope.window)
                if(verified?.position?.startsWith("VERIFIED_NATIVE_EMPTY:")==true)scope.explicitEmpty=true
                else scope.coverage.page(list.collectionInfo?.rowCount,onPage)
                if(aggregatePageDate(scope.window))scope.freshBusinessDay=true
                previousEdge?.let{(oldSignature,oldMarks)->
                    if(signature==oldSignature||!TodayMenuProof.overlaps(oldMarks,aggregatePageMarks(scope.window)))scope.continuous=false
                    previousEdge=null
                }
            }
            stable=if(signature==previous)stable+1 else 0;previous=signature
            val canForward=list.actionList.any{it.id==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD}
            val officialEmpty=ui.activeLabels(pkg=pkg).any{it=="参加可能なチャレンジはありません"}
            val loading=ChallengeScanPolicy.listLoading(ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{it.isVisibleToUser}.map{n->
                val r=Rect();n.getBoundsInScreen(r);ChallengeScanPolicy.ScanNode(n.className?.toString(),n.viewIdResourceName,r.left,r.top,r.right,r.bottom)})
            if(loading&&stable>=3&&!canForward&&!loadingWaitLogged){loadingWaitLogged=true;Logger.i("CHPLAN","category=$cat end_waits_on_list_loading")}
            // Codex review B6 (2): once the list has stopped (stable, nothing to scroll, nothing loading) the cards below the
            // usual band are read before the end is judged, so a column whose only card sits low on the screen still ends.
            if(stable>=3&&!canForward&&!loading){
                val tailCards=visibleDailyCards(cat,tail=true,menu=scope?.menu==true)
                seenDailyTitles.addAll(tailCards.map{it.key});observedDailyTitles=seenDailyTitles.size;observedInScan.addAll(tailCards.map{it.key})
                CategoryRunSelection.plan(tailCards,maxMeters).forEach{found[it.key]=it}
            }
            val nativeTitles=ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{it.isVisibleToUser&&it.viewIdResourceName=="$pkg:id/text_name"}.map{ui.label(it)}
            val onlyNonDaily=observedInScan.isEmpty()&&if(scope?.menu==true){
                nativeTitles.isNotEmpty()&&nativeTitles.all{TodayColumnFilter.knownOutsideCategory(it,cat)}
            }else ChallengeScanPolicy.onlyKnownNonDaily(nativeTitles)
            if(observedInScan.isEmpty()&&!officialEmpty&&nativeTitles.isNotEmpty()&&!onlyNonDaily&&!emptyEndRefusedLogged&&stable>=3){
                // Review G1: why an apparently finished list was not accepted as empty (count only, no titles).
                emptyEndRefusedLogged=true;Logger.i("CHPLAN","category=$cat empty_end_refused unplaced_titles=${nativeTitles.size}")
            }
            val end=ChallengeScanPolicy.verifiedJoinableEnd(stable,canForward,loading,observedInScan.size,officialEmpty,onlyNonDaily)
            if(end){
                // Codex review B5–B6: the tail below the band was read above, before the end was judged.
                check(observedInScan.isNotEmpty()||officialEmpty||onlyNonDaily){"empty_scan_without_native_official_proof"}
                Logger.i("CHPLAN","category=$cat pages=${page+1} complete=true eligible=${found.size} source=JOINABLE")
                if(scope!=null){
                    val atEnd=verified?:error("current_queue_native_terminal_frame_missing")
                    val fields=scanTailFields(atEnd)
                    val checked=scope.observe()
                    check(scope.current()&&checked==atEnd&&DetailEvents.generation()==generationAtPage){
                        "current_queue_native_day_category_changed_at_end"
                    }
                    // A missing exact native tail can never prove NO NEXT; already discovered positive items remain eligible.
                    scope.terminal=fields?.let{NativeColumnTail(atEnd,generationAtPage,scope.revision,it)}
                        ?.takeIf{it.matches(checked,DetailEvents.generation(),Prefs.fixedRevision.get(),checked?.let(::scanTailFields))}
                }
                return found.values.toList()
            }
            if(scope!=null){
                if(canForward){
                    if(scope.menu)previousEdge=signature to aggregatePageMarks(scope.window)
                    check(list.windowId==scope.window&&ui.ownedNativeListScroll(list,scope.owner,AccessibilityNodeInfo.ACTION_SCROLL_FORWARD){
                        scope.current()&&DetailEvents.generation()==generationAtPage
                    }){"current_queue_native_forward_not_dispatched"}
                }
                delay(650)
            }else{
                val moved=ui.scopedScroll(list,AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);delay(650)
                if(!moved||dailyPositionSignature()==signature){val(w,h)=screen();swipeListWithFallback(w,h,false)}
            }
        }
        error("filtered_scan_budget_exhausted_"+cat)
    }
    /** Compatibility for the existing debug category probe; shares the complete discovery implementation. */
    suspend fun nextFilteredChallenge(cat:Cat,maxMeters:Int,processed:Set<String>):ChallengeCard? =
        scanFilteredChallenges(cat,maxMeters).firstOrNull{it.key !in processed}

    // ------------------------------------------------------------ H14 R4e 接限定任务 (only when the user ticked it)

    /** Set when anything but ANA's own page shows up around a limited join; the limited step then stops. */
    @Volatile var limitedAbort=false;private set
    private fun cardPeriod(title:AccessibilityNodeInfo)=nativeCardFields(title).singleOrNull{it.viewIdResourceName=="$pkg:id/text_period"}?.let{ui.label(it)}
    /** Every card on the prepared category page with its own native period text. Read-only. */
    suspend fun scanLimitedCards(cat:Cat,strict:Boolean=false):List<LimitedListCard> {
        // Codex review B8 (4): [strict] (tomorrow's reservation) never returns a partial read as the page's list: a lost list
        // node, a stuck position that could still scroll, or the screen budget used up is a failed scan, not "these cards".
        fun partial(why:String):List<LimitedListCard> {check(!strict){"tomorrow_list_scan_incomplete_"+why};return emptyList()}
        check(activeFilteredCategory==cat&&ensureListPage()){"limited_category_context_lost"}
        val prepared=preparedTomorrowTop
        preparedTomorrowTop=null
        if(strict&&prepared!=null&&prepared==tomorrowTop(cat))Logger.i("TOPSHADOW","category=$cat reused_prepared_top=true")
        else check(scrollToTop()){"limited_top_not_verified"}
        val found=linkedMapOf<String,LimitedListCard>();var previous="";var stable=0
        repeat(40){
            check(!stop&&AutoAccessibilityService.isConnected()&&TokyoDate.of()==scanDate){"limited_scan_cancelled"}
            ui.refreshCache();val(_,h)=screen()
            for(n in ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{it.isVisibleToUser&&it.viewIdResourceName=="$pkg:id/text_name"&&topOf(it) in 400..(h*.86).toInt()}){
                val title=ui.label(n).trim();if(title.isNotEmpty()){val p=cardPeriod(n);found.putIfAbsent(title+"|"+p,LimitedListCard(cat,title,p))}
            }
            val list=ui.activeNodes(pkg=pkg,foregroundOnly=true).firstOrNull{it.isVisibleToUser&&it.viewIdResourceName=="$pkg:id/list"}
                ?:return partial("list_lost").ifEmpty{found.values.toList()}
            val signature=dailyPositionSignature();stable=if(signature==previous)stable+1 else 0;previous=signature
            val canForward=list.actionList.any{it.id==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD}
            if(stable>=3&&!canForward)return found.values.toList()
            if(stable>=5)return partial("stuck_with_scroll_left").ifEmpty{found.values.toList()}
            if(strict&&!canForward&&found.isNotEmpty()&&signature.isNotEmpty()&&
                ui.activeNodes(pkg=pkg,foregroundOnly=true).none{it.isVisibleToUser&&it.className?.toString()=="android.widget.ProgressBar"}){
                delay(650)
                return@repeat
            }
            if(!ui.nativeInputOk())return partial("native_changed")
            val moved=ui.scopedScroll(list,AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);delay(650)
            if(!moved||dailyPositionSignature()==signature){val(w,hh)=screen();swipeListWithFallback(w,hh,false)}
        }
        return partial("screen_budget").ifEmpty{found.values.toList()}
    }
    private fun limitedSheetNodes():List<AccessibilityNodeInfo> {
        ui.refreshCache()
        val ns=ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{it.isVisibleToUser}
        val sheet=ns.singleOrNull{it.viewIdResourceName=="$pkg:id/design_bottom_sheet"}?:return emptyList()
        val sr=Rect();sheet.getBoundsInScreen(sr)
        return ns.filter{n->val r=Rect();n.getBoundsInScreen(r);sr.contains(r)}
    }
    /** Opens exactly the card with this title AND this period; two identical cards open nothing. */
    suspend fun openLimitedCard(card:LimitedListCard):Boolean = openLimitedCard(card,null)
    private suspend fun openLimitedCard(card:LimitedListCard,purpose:TaskRecoveryJournal.OpenPurpose?):Boolean {
        if(activeFilteredCategory!=card.page||!ensureListPage()||!scrollToTop())return false
        delay(1200);val(w,h)=screen()
        repeat(40){
            if(stop||limitedAbort)return false
            ui.refreshCache()
            val hits=ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{it.isVisibleToUser&&it.isEnabled&&it.viewIdResourceName=="$pkg:id/text_name"&&
                ui.label(it).trim()==card.title.trim()&&cardPeriod(it)==card.deadline}
            if(hits.size>1){Logger.w("LIMITED","open_refused identical_cards=${hits.size}");return false}
            val n=hits.singleOrNull()
            if(n!=null){
                val r=Rect();n.getBoundsInScreen(r)
                if(r.width()>0&&r.centerY() in 300..(h*0.74).toInt()){
                    val token=purpose?.let{CardOpenObserver.intend(svc,it)?:return false}
                    fun unchanged():Boolean{
                        if(purpose==null)return true
                        if(!purpose.live()||FocusedOwnedWindow.window(svc,pkg)!=n.windowId||!n.refresh()||!n.isVisibleToUser||!n.isEnabled)return false
                        val new=Rect().also(n::getBoundsInScreen)
                        return new==r&&ui.label(n).trim()==card.title.trim()&&cardPeriod(n)==card.deadline
                    }
                    if(!unchanged()||!(if(purpose==null)ui.tap(r.centerX(),r.centerY()) else
                        token?.let{ui.tapObservedOwned(r.centerX(),r.centerY(),it.scope.token,::unchanged).dispatched}==true))return false
                    repeat(20){
                        delay(400)
                        val d=limitedSheetNodes()
                        val correct=d.singleOrNull{it.viewIdResourceName=="$pkg:id/text_name"}?.let{ui.label(it).trim()==card.title.trim()}==true
                        if(correct)return if(token==null||purpose==null)true else CardOpenObserver.observed(svc,purpose,token)
                    }
                    return false
                }
                ui.swipe((w*0.97).toInt(),(h*0.70).toInt(),(w*0.97).toInt(),(h*0.52).toInt(),400);delay(900);return@repeat
            }
            val list=ui.activeNodes(pkg=pkg,foregroundOnly=true).firstOrNull{it.isVisibleToUser&&it.viewIdResourceName=="$pkg:id/list"}?:return false
            val signature=dailyPositionSignature()
            if(!ui.nativeInputOk())return false
            if(!ui.scopedScroll(list,AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)){val(ww,hh)=screen();swipeListWithFallback(ww,hh,false)}
            delay(650);if(dailyPositionSignature()==signature)return false
        }
        return false
    }
    /** What the open detail sheet itself shows; the two join controls' own texts are kept out of the condition text. */
    fun limitedDetail():LimitedDetail {
        val sheet=limitedSheetNodes()
        fun ids(id:String)=sheet.filter{it.viewIdResourceName=="$pkg:id/$id"}
        val joins=ids("button_join");val boosts=ids("button_join_boost")
        val controls=(joins+boosts).map{n->Rect().also{n.getBoundsInScreen(it)}}
        val title=ids("text_name").singleOrNull()?.let{ui.label(it)}
        val period=(ids("text_period")+ids("text_date")).firstOrNull()?.let{ui.label(it)}
        val condition=sheet.filter{n->val r=Rect();n.getBoundsInScreen(r);controls.none{it.contains(r)}}.map{ui.label(it).trim()}.filter{it.isNotEmpty()&&it!=title}.distinct()
        return LimitedDetail(title,period,ids("text_attended").isNotEmpty(),joins.size,joins.singleOrNull()?.isClickable==true,
            joins.singleOrNull()?.let{ui.label(it)}.orEmpty(),boosts.isNotEmpty(),condition,limitedVideoJoinKey(sheet)!=null)
    }
    /** 12/06 user: no plain join, exactly one visible, enabled, clickable video join key, and no 「予約」 suffix (never a reserve). */
    private fun limitedVideoJoinKey(sheet:List<AccessibilityNodeInfo>):AccessibilityNodeInfo? {
        if(sheet.any{it.viewIdResourceName=="$pkg:id/button_join"})return null
        val key=sheet.filter{it.viewIdResourceName=="$pkg:id/button_join_boost"}.singleOrNull()?.takeIf{it.isVisibleToUser&&it.isEnabled&&it.isClickable}?:return null
        val suffix=sheet.filter{it.viewIdResourceName=="$pkg:id/button_join_boost_suffix_text"}.map{Dist.normalize(ui.label(it)).trim()}
        if(suffix.any{it.contains("予約")}||Dist.normalize(ui.label(key)).contains("予約"))return null
        return key
    }
    /**
     * 12/06 user: taps the sheet's video join key once and watches the video until ANA is back in front (same close handling as
     * the tomorrow unlock video). Nothing is retried and nothing is replayed.
     */
    private var limitedVideoMission:Long?=null
    private var limitedVideoParticipation:Long?=null
    private var limitedVideoReceiptPending=false
    private var limitedReceiptOwner:UiOwnership.Token?=null
    private fun limitedJoinOwned(owner:UiOwnership.Token)=AutoAccessibilityService.instance===svc&&
        owner.app=="ANA"&&owner.run==AutoAccessibilityService.currentRunId&&TokyoDate.of()==scanDate&&
        CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())&&!stop&&!limitedAbort&&AccountSafetyStore.pending(svc)==null&&
            existingInputFence?.invoke()!=false
    private data class LimitedJoinFrame(val node:AccessibilityNodeInfo,val sheet:AccessibilityNodeInfo,val window:Int,val generation:Long,
        val activity:String,val risk:Long,val bounds:Rect)
    private fun limitedJoinFrame(card:LimitedListCard,kind:LimitedKind,owner:UiOwnership.Token):LimitedJoinFrame? {
        if(!limitedJoinOwned(owner)||activeFilteredCategory!=card.page)return null
        val activity=AutoAccessibilityService.foregroundActivity
        val generation=DetailEvents.generation();val risk=AccountSafetyStore.changeSerial
        val window=FocusedOwnedWindow.window(svc,pkg)?:return null
        if(!MaxBoostDialogPolicy.nativeHost(activity)||AdSdkWindows.contains(activity))return null
        val all=limitedSheetNodes().filter{it.windowId==window&&it.packageName?.toString()==pkg}
        val sheet=all.singleOrNull{it.viewIdResourceName=="$pkg:id/design_bottom_sheet"}?:return null
        fun underSheet(n:AccessibilityNodeInfo):Boolean {
            var p=n.parent
            repeat(16) {
                val a=p?:return false
                if(a.windowId!=window||a.packageName?.toString()!=pkg||a.className?.toString()?.contains("WebView")==true)return false
                if(a==sheet)return true
                p=a.parent
            }
            return false
        }
        val children=all.filter(::underSheet)
        val title=children.singleOrNull{it.viewIdResourceName=="$pkg:id/text_name"}?.let{ui.label(it)}?:return null
        val day=children.filter{it.viewIdResourceName in setOf("$pkg:id/text_date","$pkg:id/text_period")}
            .map{LimitedTaskPolicy.nativeDay(ui.label(it))?:return null}.distinct().singleOrNull()?:return null
        val detail=limitedDetail()
        if(!LimitedTaskPolicy.sameNativeCard(card,title,day.replace('-','/'))||
            LimitedTaskPolicy.detail(card,detail,{st.kmOf(it)}).kind!=kind)return null
        val key=when(kind){
            LimitedKind.JOIN_VIDEO->limitedVideoJoinKey(children)
            LimitedKind.JOIN->children.singleOrNull{it.viewIdResourceName=="$pkg:id/button_join"}
            else->null
        }?.takeIf{it.refresh()&&it.isVisibleToUser&&it.isEnabled&&it.isClickable&&
            it.actionList.any{a->a.id==AccessibilityNodeInfo.ACTION_CLICK}}?:return null
        val r=Rect().also{key.getBoundsInScreen(it)}
        val (width,height)=ui.screenSize()
        if(!RewardClaimPolicy.onScreen(r.left,r.top,r.right,r.bottom,width,height))return null
        return LimitedJoinFrame(key,sheet,window,generation,activity,risk,r).takeIf{
            limitedJoinOwned(owner)&&FocusedOwnedWindow.window(svc,pkg)==window&&DetailEvents.generation()==generation&&
                AutoAccessibilityService.foregroundActivity==activity&&AccountSafetyStore.changeSerial==risk
        }
    }
    suspend fun tapLimitedVideoJoin(card:LimitedListCard):VideoJoinTap {
        val owner=CheckinRuntime.ownership.owner()?:return VideoJoinTap.NOT_SENT
        limitedReceiptOwner=owner
        limitedVideoMission=null;limitedVideoParticipation=null
        limitedVideoReceiptPending=true
        val before=limitedJoinFrame(card,LimitedKind.JOIN_VIDEO,owner)?:return VideoJoinTap.NOT_SENT
        val identity=ui.officialChallengeIdentity()?.takeIf{it.participationId==null&&it.boostCount==null&&it.missionId>0}
            ?:return VideoJoinTap.NOT_SENT
        limitedVideoMission=identity.missionId
        dumpUi("limited_video_join_before")
        val edge=AdDispatchProtocol.SemanticEdge()
        val sent=ui.clickExactSemanticOwned(before.node,owner){
            edge.enter(limitedJoinFrame(card,LimitedKind.JOIN_VIDEO,owner)==before)
        }
        if(!edge.entered)return VideoJoinTap.NOT_SENT
        if(!sent){limitedAbort=true;return VideoJoinTap.STUCK}
        Logger.i("LIMITED","video_join_action_sent native=true")
        delay(3000)
        val close=AdUiClose(svc);close.existingInputFence{limitedJoinOwned(owner)};close.beginFlow()
        val until=SystemClock.elapsedRealtime()+180_000L;var left=false
        while(SystemClock.elapsedRealtime()<until){
            // Codex B18 gate (2): once the tap went out, nothing here is "not sent" any more (never replayed).
            if(!limitedJoinOwned(owner)||!AutoAccessibilityService.isConnected()){limitedAbort=true;return VideoJoinTap.STUCK}
            if(left)close.restoreAdAfterStore()
            ui.refreshCache()
            val ad=StalledAdRestart.watchSdk(svc)
            if(ad!=null)left=true
            if(ad==null){
                if(ui.currentPackage()!=pkg||AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)){
                    delay(1000);continue
                }
                if(left){delay(1500);dumpUi("limited_video_join_after");Logger.i("LIMITED","video_join_returned");return VideoJoinTap.RETURNED}
                // ANA still in front 60 s after the tap and no video seen: the join check decides (an unproven join is never replayed).
                if(SystemClock.elapsedRealtime()>until-120_000L){Logger.w("LIMITED","video_join_never_started");dumpUi("limited_video_join_never_started");return VideoJoinTap.RETURNED}
                delay(1000);continue
            }
            val all=ui.foregroundNodes().filter{it.isVisibleToUser}.map{ui.label(it)}
            if(MedalVideoPolicy.rewardPending(all)){delay(1500);continue}
            val x=close.identifyClose(allowOwnedWarningPlayback={left&&limitedJoinOwned(owner)&&ad.current(svc)})
            if(x!=null){
                if(!limitedJoinOwned(owner)||!ad.current(svc))return VideoJoinTap.STUCK
                if(close.dispatchCommonMBridgeClose(x){limitedJoinOwned(owner)&&left&&ad.current(svc)}!=MBridgePlaybackPolicy.CommonClose.NOT_THIS_TYPE){
                    delay(2000);continue
                }
                val cr=close.controlBounds(x)
                if(close.observedTapOnly&&cr!=null&&cr.width()>0&&cr.height()>0)ui.tap(cr.centerX(),cr.centerY()) else ui.click(x)
                delay(2000)
            }else delay(1500)
        }
        Logger.w("LIMITED","video_join_not_closed_in_180s")
        limitedAbort=true
        return VideoJoinTap.STUCK
    }
    /** ANA's ordinary join only; the video-boost join is never touched here. */
    suspend fun tapLimitedPlainJoin(card:LimitedListCard):Boolean {
        val owner=CheckinRuntime.ownership.owner()?:return false
        limitedReceiptOwner=owner
        limitedVideoReceiptPending=false
        limitedVideoMission=null;limitedVideoParticipation=null
        val before=limitedJoinFrame(card,LimitedKind.JOIN,owner)?:return false
        val edge=AdDispatchProtocol.SemanticEdge()
        val sent=ui.clickExactSemanticOwned(before.node,owner){
            edge.enter(limitedJoinFrame(card,LimitedKind.JOIN,owner)==before)
        }
        if(edge.entered&&!sent)limitedAbort=true
        Logger.i("LIMITED","plain_join_action entered=${edge.entered} sent=$sent");return sent
    }
    suspend fun limitedJoinObserved(card:LimitedListCard):Boolean {
        val owner=limitedReceiptOwner?:return false
        fun owned()=limitedReceiptOwner==owner&&limitedJoinOwned(owner)
        repeat(20){
            delay(500)
            if(!owned())return false
            ui.refreshCache()
            if(ui.currentPackage()!=pkg||AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)){
                limitedAbort=true;Logger.w("LIMITED","unexpected_surface_after_plain_join activity=${AutoAccessibilityService.foregroundActivity.take(80)} stop_limited_step");return false}
            val window=FocusedOwnedWindow.window(svc,pkg)?:return@repeat
            val gen=DetailEvents.generation()
            val risk=AccountSafetyStore.changeSerial
            fun current()=owned()&&!stop&&!limitedAbort&&TokyoDate.of()==scanDate&&AccountSafetyStore.pending(svc)==null&&
                AccountSafetyStore.changeSerial==risk&&DetailEvents.generation()==gen&&
                FocusedOwnedWindow.window(svc,pkg)==window&&MaxBoostDialogPolicy.nativeHost(AutoAccessibilityService.foregroundActivity)
            fun onExactSheet():Boolean {
                val s=limitedSheetNodes().filter{it.windowId==window&&it.isVisibleToUser}
                val title=s.singleOrNull{it.viewIdResourceName=="$pkg:id/text_name"}?.let{ui.label(it)}?:return false
                val period=s.filter{it.viewIdResourceName in setOf("$pkg:id/text_date","$pkg:id/text_period")}
                    .map{LimitedTaskPolicy.nativeDay(ui.label(it))?:return false}.distinct().singleOrNull()?:return false
                return s.count{it.viewIdResourceName=="$pkg:id/text_attended"}==1&&
                    LimitedTaskPolicy.receiptMatches(card,limitedDetail().copy(title=title,period=period.replace('-','/'),attended=true))
            }
            if(!current()||!onExactSheet())return@repeat
            if(limitedVideoReceiptPending){
                val original=limitedVideoMission?:return false
                val shown=ui.officialChallengeIdentity()
                if(shown?.missionId!=original||shown.participationId==null||!current()||!onExactSheet()||!current())return@repeat
                limitedVideoParticipation=shown.participationId
                return true
            }
            if(current()&&onExactSheet()&&current())return true
        }
        return false
    }
    /** No generic close or Back. A saved participation and a routed view are different facts. */
    suspend fun routeLimitedVideoJoin(card:LimitedListCard):Boolean {
        val owner=limitedReceiptOwner?:return false
        val mission=limitedVideoMission?:return false
        val participation=limitedVideoParticipation?:return false
        fun live()=limitedJoinOwned(owner)&&limitedReceiptOwner==owner&&limitedVideoMission==mission&&
            limitedVideoParticipation==participation&&limitedVideoReceiptPending&&activeFilteredCategory==card.page
        data class Returned(val window:Int,val epoch:Long,val day:String,val cat:Cat,val position:String)
        suspend fun returned():Returned? {
            ui.refreshCache()
            val w=FocusedOwnedWindow.window(svc,pkg)?:return null
            val epoch=DetailEvents.generation()
            val position=todayList(card.page)?:return null
            val day=scanDate
            fun native()=live()&&FocusedOwnedWindow.window(svc,pkg)==w&&DetailEvents.generation()==epoch&&
                ManualTomorrow.nativeShape(svc,true,list=true)==w&&todayList(card.page)==position
            if(!native()||tomorrowTiles().second.singleOrNull{it.kind==TomorrowCategoryStart.Kind.SELECTED}?.cat!=card.page||!native())return null
            return Returned(w,epoch,day,card.page,position)
        }
        fun complete():Boolean {
            if(!live())return false
            limitedVideoMission=null;limitedVideoParticipation=null;limitedVideoReceiptPending=false
            return true
        }
        val seen=HashSet<String>()
        for(i in 0 until 3){
            if(!live())return false
            ui.refreshCache()
            val first=returned()
            if(first!=null)return NativeOverlayTransition.sameReturn(first,::live,::returned,{delay(350)},::complete)
            val w=FocusedOwnedWindow.window(svc,pkg)?:return false
            val gen=DetailEvents.generation();val risk=AccountSafetyStore.changeSerial
            val activity=AutoAccessibilityService.foregroundActivity
            if(!MaxBoostDialogPolicy.nativeHost(activity)||AdSdkWindows.contains(activity))return false
            fun still()=live()&&DetailEvents.generation()==gen&&AccountSafetyStore.changeSerial==risk&&
                AutoAccessibilityService.foregroundActivity==activity&&FocusedOwnedWindow.window(svc,pkg)==w
            fun target(boost:Boolean):AccessibilityNodeInfo? {
                if(!still())return null
                ui.refreshCache()
                val ns=ui.foregroundNodes().filter{it.windowId==w&&it.packageName?.toString()==pkg&&it.isVisibleToUser}
                if(ns.any{it.viewIdResourceName?.startsWith("android:id/button")==true})return null
                fun ids(role:String)=ns.filter{it.viewIdResourceName=="$pkg:id/$role"}
                val n=if(boost){
                    if(ids("title_count").singleOrNull()?.let{ui.label(it)}!="1回目のブーストをしますか？")return null
                    val no=ids("button_no").singleOrNull()?:return null
                    val label=ids("button_no_text").singleOrNull()?:return null
                    no.takeIf{label.parent==it&&ui.label(label)=="ブーストしない"}
                }else{
                    if(ids("title_count").isNotEmpty())return null
                    val s=limitedSheetNodes().filter{it.windowId==w}
                    val title=s.singleOrNull{it.viewIdResourceName=="$pkg:id/text_name"}?.let{ui.label(it)}
                    val day=s.filter{it.viewIdResourceName in setOf("$pkg:id/text_date","$pkg:id/text_period")}
                        .map{LimitedTaskPolicy.nativeDay(ui.label(it))?:return null}.distinct().singleOrNull()?:return null
                    if(!LimitedTaskPolicy.sameNativeCard(card,title,day.replace('-','/'))||
                        s.count{it.viewIdResourceName=="$pkg:id/text_attended"}!=1)return null
                    s.singleOrNull{it.viewIdResourceName=="$pkg:id/close"&&it.parent?.viewIdResourceName=="$pkg:id/headerLayout"}
                }
                return n?.takeIf{it.isEnabled&&it.isClickable&&it.actionList.any{a->a.id==AccessibilityNodeInfo.ACTION_CLICK}&&still()}
            }
            val identity=ui.officialChallengeIdentity()?:return false
            if(!still()||identity.missionId!=mission||identity.participationId!=participation)return false
            val boost=identity.boostCount==0
            val role=if(boost)"first_boost_offer" else "own_detail"
            if(!seen.add(role))return false
            val node=target(boost)?:return false
            val bounds=Rect().also{node.getBoundsInScreen(it)}
            if(bounds.isEmpty)return false
            if(!ui.clickExactSemanticOwned(node,owner){
                    still()&&target(boost)==node&&Rect().also{node.getBoundsInScreen(it)}==bounds&&still()
                })return false
            delay(1000)
        }
        return false
    }

    suspend fun closeLimitedDetail(){
        if(limitedAbort||ui.currentPackage()!=pkg||AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))return
        val close=limitedSheetNodes().firstOrNull{it.viewIdResourceName=="$pkg:id/close"&&it.isClickable}
        if(close!=null){val r=Rect();close.getBoundsInScreen(r);ui.tap(r.centerX(),r.centerY())}else if(limitedSheetNodes().isNotEmpty())ui.back()
        delay(1000)
    }

    // ------------------------------------------------------------ H14 R5 接取明日任务 (evening pass, AnaMode TOMORROW / BOTH)

    private fun anaLabels()=if(ui.currentPackage()==pkg)ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{it.isVisibleToUser}.map{ui.label(it)}.filter{it.isNotBlank()} else emptyList()
    /** null when ANA's list is not what is in front. */
    fun tomorrowLocked():Boolean? {
        ui.refreshCache()
        if(ui.currentPackage()!=pkg||AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))return null
        val l=anaLabels();if(dateLabel()!="明日")return null
        return TomorrowReservePolicy.locked(l)
    }
    /** Only return to the top when the scan has scrolled the date control off a still-visible ANA list. */
    suspend fun tomorrowLockedAfterScan(cat:Cat):Boolean? {
        tomorrowLocked()?.let{return it}
        if(stop||TokyoDate.of()!=scanDate||activeFilteredCategory!=cat||ui.currentPackage()!=pkg||
            AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)||!listShown()||dateLabel()!=null)return null
        val visible=anaLabels()
        if(MaxBoostDialogPolicy.hasCopy(visible)||ChallengeSignals.dialog(visible)||
            ui.activeNodes(pkg=pkg,foregroundOnly=true).any{it.isVisibleToUser&&
                it.viewIdResourceName in setOf("android:id/message","$pkg:id/design_bottom_sheet")})return null
        if(!scrollToTop())return null
        if(dateControls().singleOrNull()?.let{ui.label(it)}!="明日")return null
        if(tomorrowTiles().second.filter{it.kind==TomorrowCategoryStart.Kind.SELECTED}.singleOrNull()?.cat!=cat)return null
        Logger.i("TOPSHADOW","category=$cat rechecked_tomorrow_lock_after_scroll=true")
        return tomorrowLocked()
    }
    private data class UnlockFrame(val window:Int,val epoch:Long,val activity:String,val risk:Long,val control:AccessibilityNodeInfo,val bounds:Rect)
    private fun unlockFrame(prompt:Boolean,expected:Cat):UnlockFrame?{
        ui.refreshCache()
        val window=FocusedOwnedWindow.window(svc,pkg)?:return null
        val activity=AutoAccessibilityService.foregroundActivity
        val epoch=DetailEvents.generation()
        val risk=AccountSafetyStore.changeSerial
        if(!MaxBoostDialogPolicy.nativeHost(activity)||AdSdkWindows.contains(activity))return null
        val nodes=ui.foregroundNodes().filter{it.windowId==window&&it.isVisibleToUser&&it.packageName?.toString()==pkg}
        fun label(n:AccessibilityNodeInfo)=Dist.normalize(ui.label(n)).trim()
        val expectedCopy=if(prompt)TomorrowUnlockClose.WATCH else "解除する"
        val text=nodes.singleOrNull{label(it)==expectedCopy}?:return null
        if(prompt){
            val title=nodes.singleOrNull{label(it)==TomorrowUnlockClose.TITLE}?:return null
            val no=nodes.singleOrNull{label(it)==TomorrowUnlockClose.CANCEL}?:return null
            if(!TomorrowUnlockClose.exactPrompt(nodes.map(::label)))return null
            // A real native modal subtree, not labels spread across an ad or the underlying list.
            val promptRoot=nodes.singleOrNull{it.viewIdResourceName in setOf("android:id/parentPanel","$pkg:id/design_bottom_sheet")}?:return null
            fun within(n:AccessibilityNodeInfo):Boolean {
                var p=n.parent
                repeat(12){
                    val a=p?:return false
                    if(a.windowId!=window||a.packageName?.toString()!=pkg||a.className?.toString()?.contains("WebView")==true)return false
                    if(a==promptRoot)return true
                    p=a.parent
                }
                return false
            }
            if(!within(text)||!within(title)||!within(no))return null
        }else if(dateLabel()!="明日"||activeFilteredCategory!=expected||
            !TomorrowReservePolicy.locked(nodes.map(::label))||nodes.any{it.viewIdResourceName=="android:id/message"}||
            nodes.any{label(it)==TomorrowUnlockClose.TITLE||label(it)==TomorrowUnlockClose.WATCH})return null
        // Use the exact semantic control. A native TextView leaf may label its one actual clickable native parent.
        fun actionable(n:AccessibilityNodeInfo)=n.windowId==window&&n.packageName?.toString()==pkg&&n.isClickable&&n.isEnabled&&n.isVisibleToUser&&
            n.actionList.any{it.id==AccessibilityNodeInfo.ACTION_CLICK}
        val key=text.takeIf(::actionable)?:text.parent?.takeIf{actionable(it)&&it.className?.toString()?.contains("WebView")!=true&&
            nodes.count{n->n.parent==it&&label(n).isNotBlank()}==1}?:return null
        if(!key.refresh()||!actionable(key))return null
        val bounds=Rect().also{key.getBoundsInScreen(it)}
        val(w,h)=ui.screenSize()
        return UnlockFrame(window,epoch,activity,risk,key,bounds).takeIf{
            RewardClaimPolicy.onScreen(bounds.left,bounds.top,bounds.right,bounds.bottom,w,h)&&
                FocusedOwnedWindow.window(svc,pkg)==window&&DetailEvents.generation()==epoch&&
                AutoAccessibilityService.foregroundActivity==activity&&AccountSafetyStore.changeSerial==risk
        }
    }
    /**
     * 解除する → ANA's 「ロックを解除しますか？」 → 「動画を見てロックを解除」 → the video → back on ANA. [beforeTap] is called right
     * before the video button is touched (it persists the dispatch); nothing is retried here and nothing is replayed.
     */
    suspend fun tomorrowUnlock(beforeTap:()->Boolean):UnlockTap {
        val originalPass=ReserveDay.active?:return UnlockTap.REFUSED_BEFORE_TAP
        val owner=CheckinRuntime.ownership.owner()?:return UnlockTap.REFUSED_BEFORE_TAP
        val cat=activeFilteredCategory?:return UnlockTap.REFUSED_BEFORE_TAP
        fun owns()=TomorrowUnlockClose.primaryPass(originalPass,ReserveDay.active)&&!stop&&AutoAccessibilityService.isConnected()&&
            AutoAccessibilityService.instance===svc&&owner.app=="ANA"&&owner.run==originalPass.run&&
            AutoAccessibilityService.currentRunId==originalPass.run&&ReserveDay.live(originalPass.target)&&
            activeFilteredCategory==cat&&CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())&&
            AccountSafetyStore.pending(svc)==null
        fun maySend()=owns()&&ReserveDay.mayTap(TomorrowClock.nowMinute())
        if(!maySend())return UnlockTap.REFUSED_BEFORE_TAP
        if(!scrollToTop())Logger.w("TOMORROW","unlock_list_top_not_verified")
        delay(700)
        if(!maySend())return UnlockTap.REFUSED_BEFORE_TAP
        val open=unlockFrame(false,cat)?:return UnlockTap.OFFER_UNVERIFIED
        // The existing category recognizer can sample pixels and suspend; carry its exact current native frame to the edge.
        if(!TomorrowUnlockClose.originalSelected(cat,tomorrowTiles().second)||
            !maySend()||unlockFrame(false,cat)!=open)return UnlockTap.OFFER_UNVERIFIED
        val openEdge=AdDispatchProtocol.SemanticEdge()
        var openedAt:Long=-1L
        var priorSequence:Long=-1L
        if(!ui.clickExactSemanticOwned(open.control,owner){
                if(!openEdge.enter(maySend()&&unlockFrame(false,cat)==open))false
                else{
                    priorSequence=svc.activityEvent?.sequence?:0L
                    openedAt=SystemClock.uptimeMillis()
                    true
                }
            })return UnlockTap.OFFER_UNVERIFIED
        var offered:Pair<UnlockFrame,ForegroundActivityEvent>?=null
        for(i in 0 until 16){
            delay(500)
            if(!maySend())return UnlockTap.OFFER_UNVERIFIED
            val event=svc.activityEvent?:continue
            val frame=unlockFrame(true,cat)?:continue
            if(frame.epoch>open.epoch&&frame.risk==open.risk&&svc.activityEvent==event&&
                NativeOverlayTransition.followsOwnedOpen(priorSequence,openedAt,event,frame.window,SystemClock.uptimeMillis(),8_500L)){
                offered=frame to event
                break
            }
        }
        val (offer,openedOverlay)=offered?:return UnlockTap.OFFER_UNVERIFIED
        fun exactOffer()=maySend()&&svc.activityEvent==openedOverlay&&unlockFrame(true,cat)==offer&&svc.activityEvent==openedOverlay
        if(!exactOffer()||!beforeTap())return UnlockTap.OFFER_UNVERIFIED
        val dispatch=AdDispatchProtocol.SemanticEdge()
        if(!ui.clickExactSemanticOwned(offer.control,owner){
                dispatch.enter(exactOffer())
            })return if(dispatch.entered)UnlockTap.STUCK else UnlockTap.OFFER_UNVERIFIED
        Logger.i("TOMORROW","unlock_video_tap_sent")
        delay(3000)
        val close=AdUiClose(svc);close.existingInputFence{owns()};close.beginFlow()
        val until=SystemClock.elapsedRealtime()+180_000L
        val watch=TomorrowUnlockClose()
        fun finish(result:UnlockTap,reason:String):UnlockTap{
            Logger.i("TOMORROW","unlock_close_result category="+(activeFilteredCategory?.name?:"unknown")+" "+watch.summary(result,reason))
            return result
        }
        while(SystemClock.elapsedRealtime()<until){
            if(!owns())return finish(UnlockTap.STUCK,"owner_or_deadline_changed")
            if(watch.adLikeSeen)close.restoreAdAfterStore()
            ui.refreshCache()
            val ad=StalledAdRestart.watchSdk(svc)
            val inAd=ad!=null
            suspend fun exactUnlockedReturn():Boolean {
                val window=FocusedOwnedWindow.window(svc,pkg)?:return false
                val epoch=DetailEvents.generation()
                fun native()=owns()&&FocusedOwnedWindow.window(svc,pkg)==window&&DetailEvents.generation()==epoch&&
                    MaxBoostDialogPolicy.nativeHost(AutoAccessibilityService.foregroundActivity)&&dateLabel()=="明日"&&
                    tomorrowLocked()==false&&!TomorrowReservePolicy.unlockDialog(anaLabels())
                return native()&&TomorrowUnlockClose.originalSelected(cat,tomorrowTiles().second)&&native()
            }
            val returned=!inAd&&watch.adLikeSeen&&exactUnlockedReturn()
            if(watch.nativeDateReturn(inAd){returned})
                return finish(UnlockTap.RETURNED,"original_tomorrow_category_unlocked_visible")
            if(!inAd){
                // Back on ANA's own list (or its unlock dialog never turned into a video).
                if(!watch.adLikeSeen&&SystemClock.elapsedRealtime()>until-150_000L&&TomorrowReservePolicy.unlockDialog(anaLabels())){
                    return finish(UnlockTap.STUCK,"sent_but_departure_unobserved_offer_visible")}
                delay(1000);continue
            }
            val all=ui.foregroundNodes().filter{it.isVisibleToUser}.map{ui.label(it)}
            if(MedalVideoPolicy.rewardPending(all)){delay(1500);continue}
            // R5b review 2: no canvas probe touch on the unlock video either; only a visible close control is used.
            val x=close.identifyClose(allowOwnedWarningPlayback={
                watch.adLikeSeen&&owns()&&ad?.current(svc)==true
            })
            if(x!=null){
                if(!owns()||ad?.current(svc)!=true)return finish(UnlockTap.STUCK,"watch_surface_changed")
                val common=close.dispatchCommonMBridgeClose(x){owns()&&watch.adLikeSeen&&ad.current(svc)}
                if(common!=MBridgePlaybackPolicy.CommonClose.NOT_THIS_TYPE){
                    watch.candidate(false,null){common==MBridgePlaybackPolicy.CommonClose.SENT}
                    delay(2000);continue
                }
                val r=close.controlBounds(x)
                val target=r?.let{bounds->TomorrowUnlockClose.Checked(bounds.width(),bounds.height()){
                    if(owns()&&ad.current(svc))ui.tap(bounds.centerX(),bounds.centerY()) else false
                }}
                watch.candidate(close.observedTapOnly,target){owns()&&ad.current(svc)&&ui.click(x)}
                delay(2000)
            }else delay(1500)
        }
        Logger.w("TOMORROW","unlock_video_not_closed_in_180s")
        return finish(UnlockTap.STUCK,"accepted_input_result_unverified_at_deadline")
    }
    fun tomorrowDetail():TomorrowDetail {
        val d=limitedDetail()
        val sheet=limitedSheetNodes();val labels=sheet.map{ui.label(it)}
        // R5b: exactly one visible, enabled, clickable video key whose own suffix says 「〜に参加予約」.
        val keys=sheet.filter{it.viewIdResourceName=="$pkg:id/button_join_boost"}
        val suffix=sheet.filter{it.viewIdResourceName=="$pkg:id/button_join_boost_suffix_text"}.map{Dist.normalize(ui.label(it)).trim()}
        val video=keys.size==1&&keys.single().isEnabled&&keys.single().isClickable&&suffix.size==1&&suffix.single().endsWith("参加予約")
        // R5b review 2: during a pass the runner reads the period through the same parse the dispatch check uses
        // (ReserveDay.detailDate, all three layouts); a sheet it rejects has no period at all, so nothing is submitted.
        val p=ReserveDay.active
        val textDate=sheet.filter{it.viewIdResourceName=="$pkg:id/text_date"}.singleOrNull()?.let{ui.label(it)}
        val period=if(p==null)d.period else if(ReserveDay.detailDate(textDate,labels,p.target,p))p.target.replace('-','/') else null
        return TomorrowDetail(d.title,period,d.attended,TomorrowReservePolicy.reservedDay(labels),d.joinButtons,d.joinClickable,d.joinLabel,video)
    }
    /** Leaves the list on 今日 so the next 00:03 run starts from the page it always starts from. Only on ANA's own page. */
    /** Codex review B10: true only when the list is verified back on 「今日」 (or was never left); any failure is reported. */
    suspend fun tomorrowResetToToday():Boolean{
        if(limitedAbort||ui.currentPackage()!=pkg||AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))return false
        // Codex review B11/B12: only the date control itself (the one visible 「今日/明日」 node in the control band of ANA's
        // foreground window) is read and tapped; never a coordinate. Done only when that control reads 「今日」 and the list is shown.
        return runCatching{ensureListPage()&&when(TomorrowBackPolicy.of(dateControls().map{ui.label(it)})){
            TomorrowBackPolicy.DONE->listShown()
            TomorrowBackPolicy.SWITCH->switchControlToToday()
            else->false}}.getOrElse{
            if(it is kotlinx.coroutines.CancellationException)throw it;false}
    }
    @Volatile var tomorrowPage:Cat?=null;private set
    suspend fun prepareTomorrowCategory(cat:Cat,manualNative:(()->Boolean)?=null):Boolean {
        tomorrowPage=null
        val ok=prepareFilteredCategory(cat,allowLoginSubmission=false,dayOffset=1,manualNative=manualNative)&&dateLabel()=="明日"
        if(ok)tomorrowPage=cat
        return ok
    }
    suspend fun scanTomorrowCards(cat:Cat):List<TomorrowCard> = scanLimitedCards(cat,strict=true).map{TomorrowCard(cat,it.title,it.deadline)}
    suspend fun openTomorrowCard(card:TomorrowCard)=openLimitedCard(LimitedListCard(card.page,card.title,card.period))
    internal suspend fun openTomorrowCard(card:TomorrowCard,purpose:TaskRecoveryJournal.OpenPurpose)=
        openLimitedCard(LimitedListCard(card.page,card.title,card.period),purpose)

    // ------------------------------------------------------------ 基础能力

    private fun screen(): Pair<Int, Int> = ui.screenSize()

    /** 把引擎当前看到的无障碍树写入 evidence，便于事后定位（release 版也可用）。 */
    private fun dumpUi(tag: String) {
        try {
            val (w, h) = screen()
            val pkgNow = ui.currentPackage() ?: "?"
            val body = ui.dump(30)
            val nRoots = ui.roots().size
            val nNodes = ui.snapshot().size
            Evidence.write(
                svc,
                "ui_${tag}_${System.currentTimeMillis()}.txt",
                "pkg=$pkgNow size=${w}x$h windows=$nRoots nodes=$nNodes\n$body"
            )
        } catch (t: Throwable) {
            Logger.w("ENGINE", "dumpUi($tag) failed: ${t.message}")
        }
    }

    private fun topOf(n: AccessibilityNodeInfo): Int {
        val r = Rect()
        n.getBoundsInScreen(r)
        return r.top
    }

    /**
     * App 的奖励到账弹窗。
     *
     * 注意匹配必须收紧：真机里「参加中」列表有一条常驻提示
     * 「11/14まで報酬を受け取りましょう！」，早期用 contains("報酬を受け取")
     * 会把它当成奖励弹窗，导致「点了视频按钮 0.08 秒就报 reward confirmed」
     * 的荒谬结果（R6 实测）。这里排除「ましょう」这类提示语。
     */
    private fun hasRewardPopup(labels: List<String>): Boolean =
        labels.any {
            val t = it.trim()
            (t.contains("報酬をゲット") && !t.contains("報酬をゲットしよう")) ||
                t.contains("報酬が確定") ||
                t.contains("ポイントを獲得") ||
                t.contains("報酬を受け取りました") ||
                (t.contains("報酬を受け取") && !t.contains("ましょう"))
        }

    private fun tabsVisible(): Boolean {
        val labels = ui.activeLabels(pkg = pkg)
        return labels.contains("広告視聴") && labels.contains("チャレンジ")
    }

    @Suppress("DEPRECATION")
    private fun wakeScreen() {
        try {
            val pm = svc.getSystemService(Context.POWER_SERVICE) as PowerManager
            if (pm.isInteractive) {
                Logger.i("ENGINE", "screen already interactive")
                return
            }
            val wl = pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "ana:screen"
            )
            wl.acquire(90_000L)
            Logger.i("ENGINE", "screen wake requested")
        } catch (t: Throwable) {
            Logger.w("ENGINE", "wake failed: ${t.message}")
        }
    }

    private suspend fun ensureForeground() {
        if (ui.currentPackage() == pkg) {
            Logger.i("ENGINE", "app already foreground")
            return
        }
        ui.launchApp(pkg)
        delay(3000)
        if (ui.currentPackage() != pkg) {
            Logger.w("ENGINE", "launch retry")
            ui.launchApp(pkg)
            delay(3200)
        }
        Logger.i("ENGINE", "foreground=${ui.currentPackage()}")
    }

    private suspend fun goEarnTab() {
        val (w, h) = screen()
        val tab = ui.find(Sel.BOTTOM_EARN, minTop = (h * 0.82).toInt()) ?: ui.find(Sel.BOTTOM_EARN)
        if (tab != null) {val b=Rect();tab.getBoundsInScreen(b);Logger.i("CHAL","native earn tab bounds="+b);ui.tap(b.centerX(),b.centerY())} else ui.tap((w * 0.30).toInt(), (h * 0.93).toInt())
        delay(1500)
    }

    private suspend fun recoverToEarnTab() {
        // 先处理奖励弹窗：它会盖住顶部标签栏，导致 tabsVisible=false
        repeat(2) {
            val popup = ui.find(listOf("報酬をゲット", "報酬を受け取", "ポイントをゲット", "報酬が確定"))
            if (popup == null) return@repeat
            Logger.i("ENGINE", "dismiss reward popup")
            ui.find(listOf("OK", "受け取る", "閉じる"))?.let { ui.click(it) }
            delay(1200)
        }
        repeat(3) {
            if (tabsVisible()) return
            ui.back()
            delay(800)
        }
        goEarnTab()
        if (!tabsVisible()) {
            Logger.w("ENGINE", "recover: relaunch app")
            ui.launchApp(pkg)
            delay(6500)
            goEarnTab()
        }
        Logger.i("ENGINE", "recover done tabsVisible=${tabsVisible()}")
    }

    /** 读取顶部积分，优先带千分位的数字。 */
    private fun readPoints(): Int? {
        var best: Int? = null
        var bestScore = -1
        for (n in ui.snapshot()) {
            val t = n.text?.toString()?.trim() ?: continue
            if (t.isEmpty() || topOf(n) > 320) continue
            val digits = t.replace(",", "")
            if (!digits.matches(Regex("\\d+"))) continue
            val v = digits.toIntOrNull() ?: continue
            val score = if (t.contains(",")) 1_000_000 + v else v
            if (score > bestScore) {
                bestScore = score
                best = v
            }
        }
        return best
    }

    /** 读取「今日の視聴済み回数 x/y」。读不到返回 null，由调用方决定降级策略。 */
    private fun readAdDone(): Int? {
        var fallback: Int? = null
        for (n in ui.snapshot()) {
            val l = ui.label(n)
            if (l.isEmpty()) continue
            val m = Regex("(\\d+)\\s*/\\s*(\\d+)").find(l) ?: continue
            val a = m.groupValues[1].toIntOrNull() ?: continue
            val b = m.groupValues[2].toIntOrNull() ?: continue
            if (b in 1..100) {
                if (b == 25) return a
                if (fallback == null) fallback = a
            }
        }
        return fallback
    }

    // ------------------------------------------------------------ 广告任务

    private suspend fun openAdsTab(): Boolean {
        val (w, h) = screen()
        val tab = ui.find(Sel.TAB_ADS, maxTop = 300)
        if (tab != null) ui.click(tab) else ui.tap((w * 0.583).toInt(), (h * 0.145).toInt())
        delay(2200)
        val ok = tabsVisible()
        Logger.i("AD", "ads tab open=$ok")
        return ok
    }

    private suspend fun startOneAd(): Boolean {
        val (w, h) = screen()
        val btn = ui.find(Sel.WATCH_AD, minTop = 300, maxTop = (h * 0.88).toInt())
        if (btn != null) {
            Logger.i("AD", "tap node '${ui.label(btn)}'")
            ui.click(btn)
        } else {
            val x = w / 2
            val y = (h * 0.6406).toInt()
            Logger.i("AD", "no readable node, tap ($x,$y)")
            ui.tap(x, y)
        }
        delay(3500)
        if (tabsVisible()) {
            Logger.w("AD", "still on ads page -> not started")
            return false
        }
        Logger.i("AD", "ad activity detected")
        return true
    }

    private suspend fun runAds(tasks: List<AutoTask>) {
        if (!openAdsTab()) {
            for (t in tasks) {
                t.state = TaskState.FAILED
                t.error = "ads_tab_unreachable"
                t.finishedAt = System.currentTimeMillis()
            }
            return
        }

        val appDone = readAdDone()
        val localDone = RunStore.adDone(svc, Dates.today())
        val base = appDone ?: localDone
        val toRun = (st.adTarget - base).coerceAtLeast(0)
        Logger.i("AD", "done_app=${appDone ?: "unreadable"} done_local=$localDone base=$base target=${st.adTarget} toRun=$toRun")

        if (toRun == 0) {
            for (t in tasks) {
                t.state = TaskState.SKIPPED
                t.note = "目标已完成（base=$base target=${st.adTarget}）"
                t.finishedAt = System.currentTimeMillis()
            }
            Logger.i("AD", "target already satisfied, nothing to do")
            return
        }

        var pointsBefore = readPoints()
        var ran = 0
        var fails = 0

        for (t in tasks) {
            if (stop) {
                t.state = TaskState.SKIPPED
                t.note = "用户停止"
                continue
            }
            if (ran >= toRun) {
                t.state = TaskState.SKIPPED
                t.note = "已达当日目标"
                continue
            }
            ran++
            t.startedAt = System.currentTimeMillis()
            t.state = TaskState.RUNNING
            if (!tabsVisible()) {
                Logger.w("AD", "not on app tabs before ad -> recover")
                recoverToEarnTab()
                if (!openAdsTab()) {
                    t.state = TaskState.FAILED
                    t.error = "ads_tab_lost"
                    t.finishedAt = System.currentTimeMillis()
                    break
                }
            }

            if (!startOneAd()) {
                t.state = TaskState.FAILED
                t.error = "ad_not_started"
                t.finishedAt = System.currentTimeMillis()
                fails++
                if (fails >= 2) {
                    Logger.w("AD", "two consecutive start failures, abort ad section")
                    break
                }
                continue
            }

            val r = waitAdFinish()
            val pts = readPoints()
            val grew = pointsBefore != null && pts != null && pts > pointsBefore
            t.state = when {
                grew -> TaskState.SUCCESS
                r == AdOutcome.REWARD_CONFIRMED -> TaskState.SUCCESS // App 自己弹了「報酬をゲット！」
                r == AdOutcome.WATCH_COMPLETED -> TaskState.UNCONFIRMED
                r == AdOutcome.PAGE_RETURNED -> TaskState.UNCONFIRMED
                else -> TaskState.FAILED
            }
            t.note = "outcome=$r points=${pointsBefore ?: "?"}->${pts ?: "?"}"
            t.error = when (t.state) {
                TaskState.FAILED -> "outcome_$r"
                TaskState.UNCONFIRMED -> "reward_unconfirmed"
                else -> ""
            }
            t.finishedAt = System.currentTimeMillis()
            Logger.i("AD", "task=${t.id} state=${t.state} ${t.note}")

            if (grew) {
                pointsBefore = pts
                RunStore.bumpAdDone(svc, Dates.today())
                fails = 0
            } else if (r == AdOutcome.WATCH_COMPLETED || r == AdOutcome.PAGE_RETURNED) {
                // App 已返回广告页，视为一次观看被记账（奖励另行确认）
                RunStore.bumpAdDone(svc, Dates.today())
                fails = 0
            } else {
                fails++
            }

            delay(1200)
            if (!tabsVisible() && !openAdsTab()) break
        }
        Logger.i("AD", "section done ran=$ran confirmed=${tasks.count { it.state == TaskState.SUCCESS }}")
    }

    private suspend fun waitAdFinish(): AdOutcome {
        val (w, h) = screen()
        val start = System.currentTimeMillis()
        var sawEndCard = false
        var sawReward = false
        var rewardDismissTries = 0
        var closeAttempts = 0

        while (System.currentTimeMillis() - start < 90_000) {
            if (stop) {
                Logger.w("AD", "stop requested during ad")
                return AdOutcome.PAGE_RETURNED
            }
            val elapsed = System.currentTimeMillis() - start
            val pkgNow = ui.currentPackage()

            if (pkgNow != null && pkgNow != pkg) {
                if (pkgNow == "com.android.vending") {
                    // 广告 CTA 可能把 Play 商店整个拉起：先返回，仍在则点顶部关闭工作表
                    Logger.i("AD", "play store -> back")
                    ui.back()
                    delay(1600)
                    if (ui.currentPackage() == "com.android.vending") {
                        Logger.i("AD", "still vending -> close sheet")
                        ui.tap(w / 2, (h * 0.12).toInt())
                    }
                } else {
                    Logger.i("AD", "external app $pkgNow -> back")
                    ui.back()
                }
                delay(2000)
                continue
            }

            val labels = ui.snapshot().map { ui.label(it) }.filter { it.isNotEmpty() }

            if (labels.any { it.contains("看下一个") }) {
                sawEndCard = true
                Logger.i("AD", "tap 看下一个")
                ui.find(listOf("看下一个"))?.let { ui.click(it) }
                delay(3200)
                continue
            }
            if (labels.any { it.contains("关闭工作表") }) {
                Logger.i("AD", "close sheet node")
                ui.tap(w / 2, (h * 0.12).toInt())
                delay(1800)
                continue
            }
            if (labels.any { it.contains("一探究竟") }) sawEndCard = true

            if (hasBoostDialog(labels)) {
                Logger.i("AD", "boost dialog visible -> join confirmed")
                sawReward = true
                return AdOutcome.REWARD_CONFIRMED
            }

            if (hasRewardPopup(labels)) {
                if (!sawReward) Logger.i("AD", "reward popup detected -> reward confirmed by app UI")
                sawReward = true
                // 该弹窗在 WebView 里，节点不可点；最多试 2 次后直接用返回键退出，
                // 否则会一直命中同一个弹窗空耗到 90s 超时。
                if (rewardDismissTries < 2) {
                    rewardDismissTries++
                    val btn = ui.find(listOf("OK", "受け取る", "閉じる"))
                    if (btn != null) ui.click(btn) else ui.tap(w / 2, (h * 0.60).toInt())
                    delay(1200)
                } else {
                    Logger.i("AD", "reward popup persists -> back")
                    ui.back()
                    delay(1200)
                    if (hasRewardPopup(ui.snapshot().map { ui.label(it) })) {
                        ui.back()
                        delay(1000)
                    }
                    return AdOutcome.REWARD_CONFIRMED
                }
                continue
            }

            if (tabsVisible()) {
                val dur = System.currentTimeMillis() - start
                // 广告刚关的瞬间 Boost 弹窗还没渲染出来，先等一拍再判断，
                // 否则会把「参加确认弹窗」漏掉（R9 实测 rounds=1 joined=false）。
                delay(2200)
                if (hasBoostDialog(ui.snapshot().map { ui.label(it) })) {
                    Logger.i("AD", "boost dialog appeared after ad -> join confirmed")
                    return AdOutcome.REWARD_CONFIRMED
                }
                Logger.i("AD", "back on ads page after ${dur}ms endCard=$sawEndCard reward=$sawReward")
                return when {
                    sawReward -> AdOutcome.REWARD_CONFIRMED
                    sawEndCard || dur >= 12_000 -> AdOutcome.WATCH_COMPLETED
                    else -> AdOutcome.PAGE_RETURNED
                }
            }

            if (elapsed > 40_000 && closeAttempts < 3) {
                Logger.i("AD", "fallback close ${closeAttempts + 1} at ${elapsed}ms")
                tapTopRightTwice()
                closeAttempts++
                delay(2200)
                if (!tabsVisible()) {
                    ui.back()
                    delay(1000)
                }
                continue
            }
            delay(1800)
        }

        if (hasRewardPopup(ui.snapshot().map { ui.label(it) })) {
            Logger.i("AD", "reward popup at timeout -> confirmed")
            ui.find(listOf("OK", "受け取る"))?.let { ui.click(it) }
            delay(1200)
            return AdOutcome.REWARD_CONFIRMED
        }
        Logger.w("AD", "ad timeout 90s, escape")
        ui.back()
        delay(700)
        ui.back()
        return AdOutcome.TIMEOUT
    }

    /**
     * 关闭广告。
     *
     * 各家广告的关闭按钮都在右上角但位置有差异：
     * 五行广告实测 × 在 (0.94w, 0.051h)，Pangle 是「转圈→×」两步。
     * 单点一个坐标经常点不中，导致广告关不掉、也回不到详情页触发 Boost 弹窗。
     */
    private suspend fun tapTopRightTwice() {
        val (w, h) = screen()
        val candidates = listOf(
            (w * 0.94).toInt() to (h * 0.051).toInt(),
            (w * 0.917).toInt() to (h * 0.076).toInt(),
            (w * 0.88).toInt() to (h * 0.10).toInt()
        )
        for ((x, y) in candidates) {
            ui.tap(x, y)
            delay(1100)
            val pkgNow = ui.currentPackage().orEmpty()
            // 已经离开广告页就不用继续试
            if (pkgNow.isNotEmpty() && !pkgNow.contains("ad") && pkgNow != "com.android.chrome") {
                if (pkgNow == pkg) return
            }
        }
        // 两步关闭（转圈变 × 的场景）
        ui.tap(candidates[0].first, candidates[0].second)
        delay(900)
    }

    // -------------------------------------------------------- 挑战任务

    /**
     * 切到「チャレンジ」标签并等列表真正出现。
     *
     * 原来点完只等 1.7s 就断言，广告返回后页面重载较慢时会连续失败
     * （真机实测 14:08 那轮 4 张卡全部 challenge_tab_unreachable）。
     */
    private suspend fun ensureChallengeTab(): Boolean {
        val (w, h) = screen()
        fun listReady(): Boolean {
            val l = ui.activeLabels(pkg = pkg)
            return l.contains("参加可能") || l.contains("参加中") || l.contains("履歴")
        }

        if (listReady()) {
            Logger.i("CHAL", "challenge tab ok=true (already)")
            return true
        }

        // 冷启动后 App 停在「ホーム」页，顶部没有 チャレンジ tab，
        // 必须先点底部「ためる」（R18 实测：直接点顶部会 challenge_tab_unreachable）。
        clearCategoryOverlays()
        if (!tabsVisible()) {
            Logger.i("CHAL", "challenge tab: not on earn page -> go earn first")
            goEarnTab()
            delay(1200)
        }

        ui.find(listOf("チャレンジ"), maxTop = 320)?.let { ui.click(it) } ?: ui.tap(
            (w * 0.083).toInt(),
            (h * 0.145).toInt()
        )
        repeat(8) {
            delay(1000)
            if (listReady()) {
                Logger.i("CHAL", "challenge tab ok=true")
                return true
            }
        }
        // 再点一次（可能第一次落在动画中）
        ui.tap((w * 0.083).toInt(), (h * 0.145).toInt())
        repeat(4) {
            delay(1000)
            if (listReady()) {
                Logger.i("CHAL", "challenge tab ok=true (retry)")
                return true
            }
        }
        Logger.i("CHAL", "challenge tab ok=false")
        return false
    }

    /**
     * 当前日期标签。列表滚动后「今日」可能移出 380..620 的原始位置，
     * 所以不锁死 y 范围，只要求是列表页内最靠上的「今日/明日」。
     */
    private fun dateLabel(): String? {
        val n = ui.activeNodes(pkg = pkg).filter {
            val l = ui.label(it)
            l == "今日" || l == "明日"
        }.minByOrNull { topOf(it) } ?: return null
        return ui.label(n)
    }

    /** Codex review B12: visible 「今日/明日」 nodes in the date control band of ANA's foreground window (exactly one = the control). */
    private fun dateControls() = ui.activeNodes(pkg = pkg, foregroundOnly = true).filter {
        it.isVisibleToUser && ui.label(it).let { l -> l == "今日" || l == "明日" } && topOf(it) in 300..700
    }
    private fun listShown() = ui.activeNodes(pkg = pkg, foregroundOnly = true).any { it.isVisibleToUser && it.viewIdResourceName == "$pkg:id/list" }
    /** Codex review B12: the evening pass's way back. Node clicks only (no coordinate fallback); an unclear menu is left untapped. */
    private suspend fun switchControlToToday(): Boolean {
        val control = dateControls().singleOrNull()?.takeIf { ui.label(it) == "明日" } ?: return false
        val cb = Rect(); control.getBoundsInScreen(cb)
        // Codex review B13: semantic clicks only (ui.click falls back to the node's centre).
        if (!ui.clickSemantic(control)) return false
        delay(1300); ui.refreshCache()
        val option = ui.activeNodes(pkg = pkg, foregroundOnly = true).filter { n ->
            val b = Rect(); n.getBoundsInScreen(b); n.isVisibleToUser && ui.label(n) == "今日" && topOf(n) > 560 && b != cb
        }.singleOrNull() ?: run { Logger.w("CHAL", "back_to_today option_unclear"); return false }
        if (!ui.clickSemantic(option)) return false
        delay(1700); ui.refreshCache()
        val ok = TomorrowBackPolicy.of(dateControls().map { ui.label(it) }) == TomorrowBackPolicy.DONE && listShown()
        Logger.i("CHAL", "back_to_today verified=$ok")
        return ok
    }

    private suspend fun selectDate(dayOffset: Int): Boolean {
        val target = if (dayOffset == 0) "今日" else "明日"
        val (w, h) = screen()
        if (dateLabel() == target) {
            Logger.i("CHAL", "date already $target")
            return true
        }
        val node = ui.activeNodes(pkg = pkg).firstOrNull {
            val l = ui.label(it)
            (l == "今日" || l == "明日") && topOf(it) in 300..700
        }
        if (node != null) ui.click(node) else ui.tap((w * 0.083).toInt(), (h * 0.282).toInt())
        delay(1300)

        val opt = ui.activeNodes(pkg = pkg).firstOrNull { ui.label(it) == target && topOf(it) > 560 }
        if (opt != null) {
            ui.click(opt)
        } else {
            // 弹层位置兜底：选完后必须回读校验
            ui.tap((w * 0.278).toInt(), (h * 0.42).toInt())
        }
        delay(1700)

        val now = dateLabel()
        Logger.i("CHAL", "date select want=$target got=${now ?: "null"}")
        return now == target
    }

    /** 切到「参加可能」子标签，并确认切换成功（日期行出现）。 */
    private suspend fun ensureJoinableTab(): Boolean {
        repeat(2) {
            // 必须先用前台标签确认在列表页，否则可能点到后台窗口的同名节点
            val labels = ui.activeLabels(pkg = pkg)
            if (!(labels.contains("参加可能") || labels.contains("参加中") || labels.contains("履歴"))) {
                return false
            }
            if (labels.contains("今日") || labels.contains("明日")) return true

            val n = ui.find(listOf("参加可能"), minTop = 200, maxTop = 560) ?: return false
            ui.click(n)
            delay(1300)
            val after = ui.activeLabels(pkg = pkg)
            if (after.contains("今日") || after.contains("明日")) return true
        }
        return false
    }

    /** 明日列表首次需要看一条视频解锁；解锁失败则记录并继续（后续扫描会自然失败）。 */
    private suspend fun dismissUnlock() {
        val a = ui.find(listOf("解除する"))
        val b = ui.find(listOf("動画を見てロックを解除"))
        if (a == null && b == null) return
        Logger.i("CHAL", "unlock overlay present")
        a?.let { ui.click(it); delay(1600) }
        ui.find(listOf("動画を見てロックを解除"))?.let { ui.click(it); delay(2600) }
        val r = waitAdFinish()
        Logger.i("CHAL", "unlock ad outcome=$r")
        delay(1500)
        ui.find(listOf("閉じる"))?.let { ui.click(it); delay(800) }
    }

    private fun readCards(): List<CardHit> {
        val out = ArrayList<CardHit>()
        val (_, h) = screen()
        for (n in ui.snapshot()) {
            val l = ui.label(n)
            if (l.isEmpty()) continue
            val m = cardRe.find(l) ?: continue
            val cat = Cat.ofJp(m.groupValues[1]) ?: continue
            val km = m.groupValues[2].toIntOrNull() ?: continue
            val top = topOf(n)
            // 排除顶部标签栏与底部广告条区域，避免点到广告
            if (top < 300 || top > (h * 0.86).toInt()) continue
            out.add(CardHit(cat, km, n))
        }
        if (out.isEmpty()) dumpUi("nocards")
        return out
    }

    private fun detailMatch(): Pair<Cat, Int>? {
        val (_, h) = screen()
        val cands = ui.snapshot().mapNotNull { n ->
            val l = ui.label(n)
            if (l.isEmpty()) return@mapNotNull null
            val m = detailRe.find(l) ?: return@mapNotNull null
            val cat = Cat.ofJp(m.groupValues[1]) ?: return@mapNotNull null
            val km = m.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            Triple(cat, km, topOf(n))
        }.filter { it.third in 0..(h * 0.55).toInt() }
        val first = cands.minByOrNull { it.third } ?: return null
        return first.first to first.second
    }

    private suspend fun dismissOk() {
        val (_, h) = screen()
        ui.find(listOf("OK", "閉じる"), minTop = (h * 0.45).toInt())?.let {
            ui.click(it)
            delay(800)
        }
    }

    /**
     * 打开卡片并领取。只有详情页类别+公里数校验通过才允许点击「10pt に参加予約」，
     * 只有出现预约成功文案才返回 SUCCESS。
     */
    private suspend fun claimCard(hit: CardHit): ClaimResult {
        Logger.i("CHAL", "open ${hit.cat.jp} ${hit.km}km")
        ui.click(hit.node)
        delay(2400)

        val d = detailMatch()
        if (d == null) {
            Logger.w("CHAL", "detail unverified -> abort (no blind claim)")
            ui.back()
            delay(1200)
            return ClaimResult.FAIL
        }
        if (d.first != hit.cat || d.second != hit.km) {
            Logger.w("CHAL", "detail mismatch want=${hit.cat.jp}${hit.km} got=${d.first.jp}${d.second}")
            ui.back()
            delay(1200)
            return ClaimResult.FAIL
        }
        Logger.i("CHAL", "detail verified ${d.first.jp} ${d.second}km")

        val labels = ui.snapshot().map { ui.label(it) }
        if (labels.any { it.contains("参加予約日") || it.contains("参加済み") || it.contains("エントリー済み") || it.contains("参加中") }) {
            Logger.i("CHAL", "already joined/reserved")
            ui.back()
            delay(1200)
            return ClaimResult.ALREADY
        }

        val (w, h) = screen()
        ui.swipe(w / 2, (h * 0.78).toInt(), w / 2, (h * 0.45).toInt(), 300)
        delay(900)

        var ten = findFreeJoinButton()
        if (ten == null) {
            // 免费入口可能在广告条下方：把弹层内容向上滚一屏再找
            Logger.i("CHAL", "free join not visible -> scroll up inside sheet")
            ui.swipe(w / 2, (h * 0.72).toInt(), w / 2, (h * 0.42).toInt(), 420)
            delay(1100)
            ten = findFreeJoinButton()
        }
        if (ten == null) {
            Logger.w("CHAL", "free join button not found")
            dumpUi("no10pt")
            ui.back()
            delay(1200)
            return ClaimResult.FAIL
        }
        dumpUi("detail")
        val label = ui.label(ten)
        val (_, sh) = screen()
        val tr = Rect()
        ten.getBoundsInScreen(tr)
        val tx = tr.centerX()
        val ty = tr.centerY()
        Logger.i("CHAL", "tap10pt label='$label' at ($tx,$ty) screenH=$sh")
        // 坐标点击优先：WebView 虚拟节点的 ACTION_CLICK 可能上溯到卡片容器，触发广告
        ui.tap(tx, ty)

        var ok = false
        var dup = false
        var confirm = false
        var intercepted = ""
        for (i in 0 until 8) {
            delay(900)
            val pkgNow = ui.currentPackage()
            if (pkgNow != null && pkgNow != pkg) {
                intercepted = pkgNow
                Logger.w("CHAL", "tap10pt intercepted by $pkgNow")
                break
            }
            val after = ui.snapshot().map { ui.label(it) }
            if (after.any {
                    it.contains("参加予約ができました") || it.contains("参加が完了") ||
                        it.contains("予約が完了") || it.contains("エントリーが完了") ||
                        it.contains("参加登録が完了")
                }) {
                ok = true
                break
            }
            if (after.any { it.contains("既に参加") || it.contains("参加済み") }) {
                dup = true
                break
            }
            if (!confirm) {
                val btn = ui.find(listOf("参加する", "予約する", "エントリーする"), minTop = (sh * 0.40).toInt())
                if (btn != null) {
                    Logger.i("CHAL", "confirm dialog -> '${ui.label(btn)}'")
                    ui.click(btn)
                    confirm = true
                }
            }
        }
        if (intercepted.isNotEmpty()) {
            dumpUi("intercepted")
            ui.back()
            delay(1200)
            return ClaimResult.FAIL
        }
        if (ok) dumpUi("success")
        dismissOk()
        ui.back()
        delay(1300)
        return when {
            ok -> ClaimResult.SUCCESS
            dup -> ClaimResult.ALREADY
            else -> ClaimResult.FAIL
        }
    }

    /**
     * 找「免费参加」入口（页面上的「または Npt に参加」）。
     *
     * 真机实测（2026-10-26，720x1650）：
     *   1) 详情页底部常驻 [広告] 横幅，会盖住「10pt に参加」的可视区域；
     *   2) 该弹层 WebView 节点极多，自建 snapshot 会被上限截断，
     *      「または / 10pt」根本不在结果里 —— 必须用系统文本搜索。
     */
    private fun findFreeJoinButton(): AccessibilityNodeInfo? {
        val (_, h) = screen()

        // 双路取节点：系统文本搜索 + 自建遍历。二者在不同页面各有盲区，
        // 真机实测 findByText 在部分 WebView 快照里返回空，必须互补。
        fun nodesWith(text: String): List<AccessibilityNodeInfo> {
            val a = ui.findByText(text)
            if (a.isNotEmpty()) return a
            return ui.snapshot().filter { ui.label(it).contains(text) }
        }

        // 取最靠下的「または」（报酬区也有一个，那在上半屏）
        val orNode = nodesWith("または")
            .filter { topOf(it) > (h * 0.45).toInt() }
            .maxByOrNull { topOf(it) }

        if (orNode != null) {
            val oy = topOf(orNode)
            val cands = nodesWith("pt").filter { n ->
                val l = ui.label(n)
                val t = topOf(n)
                l.isNotEmpty() && !l.contains("動画") && !l.contains("広告") &&
                    t > oy && t < oy + 320
            }
            cands.minByOrNull { topOf(it) }?.let {
                Logger.i("CHAL", "free join via または: '${ui.label(it)}' @${topOf(it)}")
                return it
            }
        }

        // 兜底：直接找下半屏的「に参加」
        return nodesWith("に参加")
            .filter { n ->
                val l = ui.label(n)
                l.isNotEmpty() && !l.contains("動画") && !l.contains("広告") &&
                    topOf(n) > (h * 0.45).toInt()
            }
            .minByOrNull { topOf(it) }
    }

    /** 参加后的 Boost 询问弹窗：「チャレンジをはじめました！N回目のブーストをしますか？」 */
    private fun hasBoostDialog(labels: List<String>): Boolean =
        labels.any { it.contains("チャレンジをはじめました") } ||
            labels.any { it.contains("ブーストをしますか") }

    /**
     * 处理「参加成功 + Boost 询问」弹窗。
     *
     * 真机实测完整链路（2026-10-26 手动验证）：
     *   详情页点「動画を見て Npt〜に参加」→ 播五行广告（约 40-45s，右上角 × 关闭）
     *   → 弹「チャレンジをはじめました！1回目のブーストをしますか？」
     *   → 点「ブーストしない」→ 弹「達成目指してがんばりましょう」+ 横幅广告 → 点 OK
     *   → 卡片从「参加可能」列表消失（参加成功的唯一硬证据）
     *
     * @param doBoost 是否继续看广告刷 Boost（默认 false，符合「不做未授权广告」原则）
     * @return true 表示看到「チャレンジをはじめました」，即参加已被 App 确认
     */
    private suspend fun handleBoostDialog(doBoost: Boolean): Boolean {
        val (w, h) = screen()
        var joined = false
        var rounds = 0
        var idle = 0

        // 广告关闭后 Boost 弹窗有 1-3 秒延迟，必须等它出现再判断，
        // 否则会像 R9 那样「rounds=1 joined=false」直接错过确认弹窗。
        delay(2500)

        while (rounds < 12) {
            rounds++
            val labels = ui.snapshot().map { ui.label(it) }
            if (labels.any { it.contains("チャレンジをはじめました") }) joined = true

            if (!hasBoostDialog(labels)) {
                val okBtn = ui.find(listOf("OK"), exact = true)
                if (okBtn == null) {
                    idle++
                    if (idle >= 3 && joined) break
                    if (idle >= 5) break
                    delay(1200)
                    continue
                }
            }
            idle = 0

            if (hasBoostDialog(labels)) {
                if (doBoost) {
                    val boostBtn = ui.find(listOf("動画を見て報酬をブースト"))
                    if (boostBtn != null) {
                        Logger.i("CHAL", "boost: watch ad to boost")
                        ui.click(boostBtn)
                        delay(2500)
                        val o = waitAdFinish()
                        Logger.i("CHAL", "boost ad outcome=$o")
                        continue
                    }
                }
                val skip = ui.find(listOf("ブーストしない"))
                if (skip != null) {
                    Logger.i("CHAL", "boost: skip")
                    ui.click(skip)
                } else {
                    Logger.w("CHAL", "boost: skip button missing -> tap fallback")
                    ui.tap(w / 2, (h * 0.46).toInt())
                }
                delay(2200)
                continue
            }

            // 「達成目指してがんばりましょう」这类确认弹窗
            val ok = ui.find(listOf("OK"), exact = true)
            if (ok != null) {
                ui.click(ok)
                delay(1400)
                continue
            }
            break
        }
        Logger.i("CHAL", "boost dialog handled rounds=$rounds joined=$joined")
        return joined
    }

    /**
     * 点视频参加按钮「動画を見て Npt〜に参加」。
     *
     * 真机像素实测：蓝色主按钮在 y≈1225-1320（0.74h-0.80h），
     * 位于底部广告横幅（y≈1420-1515）上方，不会被遮挡。
     * 该按钮同时是「最高 Boost 档位」的入口（看广告参加高档位）。
     */
    private suspend fun tapVideoJoin(): Boolean {
        val (w, h) = screen()
        val n = ui.find(
            listOf("動画を見て"),
            minTop = (h * 0.60).toInt(),
            maxTop = (h * 0.90).toInt()
        )
        if (n != null) {
            val r = Rect()
            n.getBoundsInScreen(r)
            if (r.width() > 0 && r.height() > 0) {
                Logger.i("CHAL", "tapVideoJoin via node '${ui.label(n)}' at (${r.centerX()},${r.centerY()})")
                ui.tap(r.centerX(), r.centerY())
                return true
            }
        }
        // 兜底：固定比例（真机实测蓝色按钮中心 y≈0.771h）
        val x = (w * 0.52).toInt()
        val y = (h * 0.771).toInt()
        Logger.i("CHAL", "tapVideoJoin via fixed ($x,$y)")
        ui.tap(x, y)
        return true
    }

    private fun bottomOf(n: AccessibilityNodeInfo): Int {
        val r = Rect()
        n.getBoundsInScreen(r)
        return r.bottom
    }

    private suspend fun scrollTop() {
        val (w, h) = screen()
        repeat(3) {
            ui.swipe(w / 2, (h * 0.30).toInt(), w / 2, (h * 0.85).toInt(), 220)
            delay(400)
        }
        delay(400)
    }

    private suspend fun runChallengeDay(dayOffset: Int, tasks: List<AutoTask>) {
        val label = if (dayOffset == 0) "今日" else "明日"
        Logger.i("CHAL", "=== day=$label tasks=${tasks.map { "${it.cat?.name}<=${it.km}" }} ===")

        if (!tabsVisible()) {
            Logger.w("CHAL", "not on app tabs -> recover before challenge")
            recoverToEarnTab()
        }
        if (!ensureChallengeTab()) {
            failAll(tasks, "challenge_tab_unreachable")
            return
        }
        if (!selectDate(dayOffset)) {
            failAll(tasks, "date_select_failed")
            return
        }
        ensureJoinableTab()
        dismissUnlock()

        val attempted = HashSet<String>()
        val claimed = HashMap<String, Int>()
        val errors = HashMap<String, String>()

        var pass = 0
        while (pass < 2 && !stop) {
            pass++
            scrollTop()
            var screens = 0
            while (screens < 12 && !stop) {
                val pend = tasks.filter { (claimed[it.id] ?: 0) == 0 && it.state == TaskState.PENDING }
                if (pend.isEmpty()) break

                val cards = readCards()
                val hit = cards.firstOrNull { c ->
                    "${c.cat.name}|${c.km}" !in attempted &&
                        pend.any { it.cat == c.cat && c.km <= (it.km ?: 0) }
                }
                if (hit == null) {
                    val (w, h) = screen()
                    ui.swipe(w / 2, (h * 0.80).toInt(), w / 2, (h * 0.32).toInt(), 320)
                    delay(900)
                    screens++
                    continue
                }

                attempted.add("${hit.cat.name}|${hit.km}")
                val owner = tasks.first { it.cat == hit.cat && hit.km <= (it.km ?: 0) }
                val res = claimCard(hit)
                when (res) {
                    ClaimResult.SUCCESS -> claimed[owner.id] = (claimed[owner.id] ?: 0) + 1
                    ClaimResult.UNCONFIRMED -> errors[owner.id] = "unconfirmed_${hit.km}km"
                    ClaimResult.ALREADY -> {
                        owner.state = TaskState.ALREADY_DONE
                        owner.note = "已参加/已预约 ${hit.cat.jp} ${hit.km}km"
                    }
                    ClaimResult.FAIL -> errors[owner.id] = "claim_failed_${hit.km}km"
                }
                Logger.i("CHAL", "card ${hit.cat.jp}${hit.km}km -> $res")
            }
            if (tasks.none { (claimed[it.id] ?: 0) == 0 && it.state == TaskState.PENDING }) break
        }

        for (t in tasks) {
            val c = claimed[t.id] ?: 0
            when {
                c > 0 -> {
                    t.state = TaskState.SUCCESS
                    t.note = "claimed=$c"
                }
                t.state == TaskState.ALREADY_DONE -> Unit
                else -> {
                    t.state = TaskState.FAILED
                    t.error = errors[t.id] ?: "no_matching_card"
                }
            }
            t.finishedAt = System.currentTimeMillis()
            Logger.i("CHAL", "task=${t.id} state=${t.state} note=${t.note} err=${t.error}")
        }
    }

    private fun failAll(tasks: List<AutoTask>, reason: String) {
        for (t in tasks) {
            t.state = TaskState.FAILED
            t.error = reason
            t.finishedAt = System.currentTimeMillis()
            Logger.w("CHAL", "task=${t.id} failed: $reason")
        }
    }

    // ================================================== v10 卡片级发现与领取

    private data class FoundCard(val card: ChallengeCard, val screen: Int)

    /** 从列表顶部逐屏扫描到末尾，收集所有可读挑战卡片（含所在屏序号）。 */
    private suspend fun discoverAllCards(): List<FoundCard> {
        val (w, h) = screen()
        val out = ArrayList<FoundCard>()
        val seen = HashSet<String>()
        var screenIdx = 0
        var emptyStreak = 0
        var sameStreak = 0
        var prevSig = ""

        if (!ensureListPage()) {
            Logger.w("CHAL", "discover: cannot reach list page")
            return out
        }
        // 无障碍服务刚重连（例如刚装完 APK）时 rootInActiveWindow 可能为 null，
        // snapshot 会返回空列表，扫描会在 8 秒内空转退出（R10 实测 discovered=0）。
        var treeReady = false
        for (i in 0 until 12) {
            if (ui.activeNodes(pkg = pkg).isNotEmpty()) { treeReady = true; break }
            delay(600)
        }
        if (!treeReady) {
            Logger.w("CHAL", "discover: accessibility tree empty after 7s")
            return out
        }
        scrollToTop()
        // 回顶后列表可能还在 overscroll 回弹，立刻滑动会被回弹吃掉（R13 实测滚动全失效）
        delay(1300)

        while (screenIdx < 40 && !stop) {
            // 只用前台窗口的节点：snapshot() 会把后台残留页面的节点也带进来
            var nodes = ui.activeNodes(pkg = pkg)

            var added = 0
            for (n in nodes) {
                val label = ui.label(n)
                if (label.isEmpty()) continue
                val top = topOf(n)
                if (top < 300 || top > (h * 0.88).toInt()) continue
                val card = Cards.fromTitle(label) ?: continue
                if (seen.add(card.key)) {
                    out.add(FoundCard(card, screenIdx))
                    added++
                }
            }
            val sig = nodes.joinToString("|") { ui.label(it) }
            Logger.i(
                "CHAL",
                "scan[$screenIdx] nodes=${nodes.size} labels=${nodes.count { ui.label(it).isNotEmpty() }} " +
                    "added=$added emptyStreak=$emptyStreak sigLen=${sig.length} same=${sig == prevSig}"
            )
            if (screenIdx == 0) {
                // 首屏把 ANA 窗口里的文本打出来，便于判断到底停在哪
                val sample = ui.activeLabels(pkg = pkg).take(24)
                Logger.i("CHAL", "screen0 labels: " + sample.joinToString(" | "))
            }
            if (added == 0) emptyStreak++ else emptyStreak = 0
            val same = sig == prevSig
            prevSig = sig

            // 到底判定不能只看「一屏没变化」：dispatchGesture 的滑动本身就不稳定，
            // 实测会出现「1 次生效 1 次不生效」交替（R16: sigLen 1714→1714→1739→1739），
            // 如果按 same 就 break，会停在第 3 屏而卡片其实在第 7-8 屏。
            if (same) {
                sameStreak++
            } else {
                sameStreak = 0
            }
            if (sameStreak >= 2) {
                // 滚不动了：先确认是不是页面被切走了（而不是真的到底）
                val pt = pageType()
                if (pt != "CHALLENGE_LIST") {
                    Logger.w("CHAL", "scan[$screenIdx]: stuck on $pt -> recover")
                    if (!ensureListPage()) break
                    ensureJoinableTab()
                    sameStreak = 0
                    delay(900)
                    continue
                }
            }
            if (sameStreak >= 4) {
                Logger.i("CHAL", "scan: no movement for $sameStreak screens -> end")
                break
            }

            // 滚动策略（真机实测 2026-10-26）：
            //   - 短 duration 的 swipe（≈340ms）走右边距最可靠，WebView 会当成 fling；
            //   - 700ms 的慢速拖动 WebView 完全不响应（bounds 一点不变）；
            //   - scrollForward 返回 true 也可能没真滚，只作兜底。
            val sx = (w * 0.97).toInt()
            var moved = ui.swipe(sx, (h * 0.72).toInt(), sx, (h * 0.44).toInt(), 340)
            if (!moved) {
                delay(1200)
                moved = ui.scrollForward(pkg = pkg)
            }
            delay(900)
            screenIdx++

            // 滑动偶尔会被 WebView 当成点击而打开详情页：发现就退回来
            if (onDetailPage()) {
                Logger.w("CHAL", "discover: stray detail page -> back")
                ui.back()
                delay(1300)
            }
        }
        dumpUi("list_end")
        return out
    }

    private fun cardsJson(list: List<ChallengeCard>): String {
        val arr = org.json.JSONArray()
        for (c in list) {
            val o = org.json.JSONObject()
            o.put("cat", c.cat.name)
            o.put("title", c.title)
            o.put("meters", c.meters ?: org.json.JSONObject.NULL)
            o.put("distance", c.distanceLabel)
            arr.put(o)
        }
        return arr.toString(2)
    }

    private fun observeDetail(
        target: ChallengeCard? = null,
        visual: DetailVisual = DetailVisual(),
        elapsedMs: Long = 0
    ): DetailObservation {
        return detailEvaluator.evaluate(ui.detailWindows(), target, visual, elapsedMs)
    }

    /**
     * 详情距离来自前台完整标题，而非假设「徒歩/1/km」在同一个节点。
     * 真机已证明三者是独立 TextView，旧算法因此稳定返回 null。
     */
    private fun detailMeters(): Pair<Cat, Int>? {
        val obs = observeDetail()
        if (obs.state != DetailState.DETAIL_READY) return null
        val card = obs.actualCard ?: return null
        val meters = card.meters ?: return null
        return card.cat to meters
    }

    /** 扫描/返回阶段只读窗口语义，不额外截图；OPENING 也视为详情仍在打开。 */
    private fun onDetailPage(): Boolean {
        return when (observeDetail().state) {
            DetailState.DETAIL_OPENING,
            DetailState.DETAIL_READY,
            DetailState.DETAIL_VISIBLE_TREE_MISSING -> true
            else -> false
        }
    }

    /** 点击后的有界分阶段轮询，READY 需连续两次一致。 */
    private suspend fun awaitDetailReady(
        target: ChallengeCard,
        baseline: DetailVisual
    ): DetailObservation {
        val start = System.currentTimeMillis()
        var readyStreak = 0
        var visualProbes=0;var lastVisualProbe=-5000L
        var last = observeDetail(target, baseline, 0)
        while (System.currentTimeMillis() - start < 12_000L && !stop) {
            val elapsed = System.currentTimeMillis() - start
            val native=observeDetail(target,baseline,elapsed)
            val needsVisual=native.state!=DetailState.DETAIL_READY&&elapsed>=1500&&visualProbes<2&&elapsed-lastVisualProbe>=3000
            val visual=if(needsVisual){visualProbes++;lastVisualProbe=elapsed;ui.captureVisual(baseline).visual}else baseline
            val obs=if(native.state==DetailState.DETAIL_READY)native else observeDetail(target,visual,elapsed)
            last = obs
            lastDetailObservation = obs
            Logger.i("DETAIL", obs.logLine(elapsed))
            when (obs.state) {
                DetailState.DETAIL_READY -> {
                    readyStreak++
                    if (readyStreak >= 2) return obs
                }
                DetailState.WRONG_PAGE,
                DetailState.DETAIL_VISIBLE_TREE_MISSING -> {
                    dumpDetailEvidence("detail_${obs.state.name.lowercase()}", obs)
                    return obs
                }
                DetailState.CHALLENGE_LIST -> {
                    readyStreak = 0
                    if (elapsed >= 3_500L) {
                        val noResponse = obs.copy(reason = "noOpenResponseWithin3500ms")
                        lastDetailObservation = noResponse
                        dumpDetailEvidence("detail_no_open_response", noResponse)
                        return noResponse
                    }
                }
                else -> readyStreak = 0
            }
            delay(300)
        }
        val timeout = last.copy(
            state = if (last.state == DetailState.DETAIL_VISIBLE_TREE_MISSING) {
                DetailState.DETAIL_VISIBLE_TREE_MISSING
            } else DetailState.UNKNOWN,
            reason = "detailOpenTotalTimeout:last=${last.state}:${last.reason}"
        )
        lastDetailObservation = timeout
        dumpDetailEvidence("detail_open_timeout", timeout)
        return timeout
    }

    /** 保存逐窗口文本和截图，失败现场不再只剩一句 card_open_failed。 */
    private suspend fun dumpDetailEvidence(tag: String, obs: DetailObservation): String {
        var screenshot = ""
        try {
            val now = System.currentTimeMillis()
            if(ScreenshotDiagnostics.enabled(svc)){
                screenshot="${tag}_${now}.png"
                Evidence.capture(svc,ui,screenshot)
            }
            val windows = ui.detailWindows()
            val body = StringBuilder(obs.logLine(0)).append('\n')
            for ((i, w) in windows.withIndex()) {
                body.append("window[$i] pkg=${w.packageName} active=${w.active} focused=${w.focused}")
                    .append(" layer=${w.layer} type=${w.type} nodes=${w.nodeCount}\n")
                body.append("  labels=").append(w.labels.take(70).joinToString(" | ")).append('\n')
            }
            Evidence.write(svc, "${tag}_${now}.txt", body.toString())
        } catch (t: Throwable) {
            Logger.w("DETAIL", "dump evidence failed: ${t.message}")
        }
        return screenshot
    }

    /**
     * 列表页特征：顶部有 参加可能 / 参加中 / 履歴 三个 tab。
     * 三者任一存在都算「在列表页」——只认「参加可能」会误判为不在列表，
     * 因为上一次操作可能把 tab 停在了「参加中」。
     */
    private fun hasJoinableTab(): Boolean {
        val labels = ui.activeLabels(pkg = pkg)
        return labels.contains("参加可能") || labels.contains("参加中") || labels.contains("履歴")
    }

    /**
     * 前台页面类型。
     *
     * v10 需求要求「准确区分 ANA 主页面 / チャレンジ列表 / 详情 / 广告 / 外部页面」，
     * 否则一次误触跳转（例如点进「所有ポイント」明细）就会让整轮扫描读到 0 张卡片。
     */
    private fun pageType(): String {
        if(MaxBoostCoordinator.visible(svc))return "MAX_BOOST_DIALOG"
        when (observeDetail().state) {
            DetailState.DETAIL_OPENING,
            DetailState.DETAIL_READY,
            DetailState.DETAIL_VISIBLE_TREE_MISSING -> return "CHALLENGE_DETAIL"
            else -> Unit
        }
        val labels = ui.activeLabels(pkg = pkg)
        if (labels.contains("参加可能")) return "CHALLENGE_LIST"
        if (labels.any { it.contains("チャレンジをはじめました") || it.contains("ブーストをしますか") }) {
            return "BOOST_DIALOG"
        }
        if (labels.any { it == "参加する" || it == "詳細" || it.startsWith("報酬") }) {
            return "CHALLENGE_DETAIL"
        }
        if (labels.any { it == "所有ポイント" || it.contains("ポイント履歴") }) return "POINT_HISTORY"
        if (labels.contains("広告視聴") && labels.contains("チャレンジ")) return "APP_HOME"
        if (HomeNavigationPolicy.nativeHome(ui.currentPackage(),labels)) return "ANA_HOME"
        if (labels.any { it.contains("お使いの端末に必要な機能") } && labels.isEmpty()) return "UNKNOWN"
        return "OTHER"
    }

    /**
     * 确保停在挑战列表页。
     *
     * 注意：如果已经在 ANA 主界面（有 チャレンジ/広告視聴 标签）只是不在列表，
     * 按返回键会把 App 退出，所以必须先判断再决定 back 还是切 tab。
     */
    private suspend fun ensureListPage(): Boolean {
        if(ui.manualNativeInput!=null)return ui.nativeInputOk()&&listShown()&&hasJoinableTab()
        repeat(4) {
            val t = pageType()
            Logger.i("CHAL", "ensureListPage: page=$t")
            when (t) {
                "MAX_BOOST_DIALOG" -> MaxBoostCoordinator.refuseGenericNavigation(svc)
                "CHALLENGE_LIST" -> return true
                "APP_HOME", "ANA_HOME" -> {
                    ensureChallengeTab()
                    if (hasJoinableTab()) return true
                }
                "CHALLENGE_DETAIL", "POINT_HISTORY", "OTHER" -> {
                    // 误触进入的子页面（如「所有ポイント」明细）：返回一级
                    ui.back()
                    delay(1300)
                }
                "BOOST_DIALOG" -> {
                    // A Boost prompt belongs to one challenge instance. Generic navigation has no authority to
                    // decline it (ブーストしない or a blind coordinate tap); ChallengeBoost's own resume / budget
                    // exit decides for the bound task on the next run. Stop here with evidence instead.
                    FaultStore.capture(svc,AutoAccessibilityService.currentRunId,"challenge_navigation",BOOST_DIALOG_REFUSED)
                    error(BOOST_DIALOG_REFUSED)
                }
                else -> {
                    if (ui.snapshot().isEmpty()) {
                        delay(900)
                    } else {
                        ui.back()
                        delay(1300)
                    }
                }
            }
        }
        if(MaxBoostCoordinator.visible(svc))MaxBoostCoordinator.refuseGenericNavigation(svc)
        if (!tabsVisible()) recoverToEarnTab()
        if(MaxBoostCoordinator.visible(svc))MaxBoostCoordinator.refuseGenericNavigation(svc)
        if (ensureChallengeTab() && hasJoinableTab()) {
            Logger.i("CHAL", "ensureListPage final=true")
            return true
        }
        // 最后一招：重启目标 App 再进列表
        if(MaxBoostCoordinator.visible(svc))MaxBoostCoordinator.refuseGenericNavigation(svc)
        Logger.w("CHAL", "ensureListPage: relaunch target app")
        ui.launchApp(pkg)
        delay(4000)
        ensureChallengeTab()
        val ok = hasJoinableTab()
        Logger.i("CHAL", "ensureListPage final=$ok")
        if(ok)return true
        // Existing navigation retries are exhausted. Reuse the single bounded system-stop path only on pure Home.
        if(HomeNavigationPolicy.nativeHome(ui.currentPackage(),ui.activeLabels(pkg=pkg))&&
            StalledAdRestart.recover(svc,TokyoDate.of(),AutoAccessibilityService.currentRunId,"HOME")){
            if(!StartupFlow(svc,existingInputFence).prepare("HOME_RECOVERY",launch=false,allowLoginSubmission=false).ok)return false
            return ensureChallengeTab()&&hasJoinableTab()
        }
        return false
    }

    /**
     * 按用户实际操作方式选择分类图标。
     *
     * 真机布局：分类行位于「今日」同一 y；图标无 text/desc。
     * 归一化手势后（行回到最左，再左滑一次）实测坐标：
     *   徒歩≈0.30w，自転車≈0.46w，車≈0.78w。
     * 选择后必须用列表内容验证，失败返回 false 由调用方回退全列表扫描。
     */
    private suspend fun selectCategoryFilter(cat: Cat): Boolean {
        val (w, _) = screen()
        if (!scrollToTop()) {
            Logger.w("CHAL", "category: scrollToTop failed")
            return false
        }
        delay(600)
        val today = ui.activeNodes(pkg = pkg).firstOrNull { ui.label(it) == "今日" } ?: run {
            Logger.w("CHAL", "category: 今日 row not found")
            return false
        }
        val r = Rect()
        today.getBoundsInScreen(r)
        val rowY = r.centerY()
        // 行回到最左，并清除当前分类筛选。
        repeat(2) {
            ui.swipe((w * 0.20).toInt(), rowY, (w * 0.92).toInt(), rowY, 500)
            delay(450)
        }
        ui.tap((w * 0.35).toInt(), rowY) // 「すべて」
        delay(1400)

        val x = when (cat) {
            Cat.WALK -> (w * 0.30).toInt()
            Cat.BIKE -> (w * 0.46).toInt()
            Cat.CAR -> (w * 0.78).toInt()
            else -> {
                Logger.w("CHAL", "category: ${cat.name} chip mapping unsupported -> all-list fallback")
                return false
            }
        }
        ui.swipe((w * 0.92).toInt(), rowY, (w * 0.20).toInt(), rowY, 500)
        delay(700)
        ui.tap(x, rowY)
        delay(1800)

        val labels = ui.activeLabels(pkg = pkg)
        val ok = when (cat) {
            Cat.WALK -> labels.any { it.contains("徒歩") || it.contains("歩こう") }
            Cat.BIKE -> labels.any { it.contains("自転車") }
            Cat.CAR -> labels.any { it.contains("車、電車") || it.contains("車で") }
            else -> false
        }
        Logger.i("CHAL", "category ${cat.name} select=$ok rowY=$rowY x=$x labels=${labels.take(18)}")
        return ok
    }

    /**
     * 列表滚动：右边缘手势失效时用中心手势兜底，并用内容签名验证是否真的移动。
     *
     * R31 实测：ANA 搭乘/赞助区域对 x≈0.97w 的滑动无响应，
     * 中心 (350,1200)->(350,500) 立即生效；旧逻辑只看“手势已派发”，
     * 会把一次无效滑动误判成到顶或卡死。
     */
    private suspend fun swipeListWithFallback(w: Int, h: Int, towardTop: Boolean): Boolean {
        val before = ui.activeLabels(pkg = pkg).joinToString("|")
        val xr = (w * 0.97).toInt()
        if (towardTop) {
            ui.swipe(xr, (h * 0.34).toInt(), xr, (h * 0.78).toInt(), 300)
        } else {
            ui.swipe(xr, (h * 0.72).toInt(), xr, (h * 0.44).toInt(), 320)
        }
        delay(520)
        var after = ui.activeLabels(pkg = pkg).joinToString("|")
        if (after.isNotEmpty() && after != before) return true

        val xc = w / 2
        if (towardTop) {
            ui.swipe(xc, (h * 0.30).toInt(), xc, (h * 0.80).toInt(), 600)
        } else {
            ui.swipe(xc, (h * 0.72).toInt(), xc, (h * 0.32).toInt(), 600)
        }
        delay(650)
        after = ui.activeLabels(pkg = pkg).joinToString("|")
        val moved = after.isNotEmpty() && after != before
        Logger.i("CHAL", "swipeList towardTop=$towardTop rightEdgeNoMove centerMoved=$moved")
        return moved
    }

    /** 回到列表顶部：内容连续两次不变才算到底，避免单次无效滑动误判。 */
    private suspend fun scrollToTop(): Boolean {
        // 12/06 user + Codex: measure before shortening. Shadow only: the native list's own "can scroll back" answer and the
        // swipes this call spent are logged; the decision below is unchanged.
        val t0 = System.currentTimeMillis()
        val nativeTop = nativeListAtTop()
        var swipes = 0
        val ok = run {
            val (w, h) = screen()
            var prev = ""
            var sameStreak = 0
            // 挑战列表很长（实测 40+ 屏），16 次上滑远不够回到顶部
            repeat(50) {
                val labels = ui.activeLabels(pkg = pkg)
                if (labels.isEmpty()) { delay(500); return@repeat }
                val sig = labels.joinToString("|")
                if (sig == prev) sameStreak++ else sameStreak = 0
                prev = sig
                if (sameStreak >= 2) return@run true
                val moved = swipeListWithFallback(w, h, towardTop = true); swipes++
                if (moved) sameStreak = 0 else sameStreak++
                if (sameStreak >= 2) return@run true
                delay(350)
            }
            false
        }
        Logger.i("TOPSHADOW", "nativeTop=$nativeTop swipes=$swipes ok=$ok ms=${System.currentTimeMillis() - t0}")
        return ok
    }
    /** null: no visible native list node; true: the list offers no backward scroll (it says it is at its top). */
    private fun nativeListAtTop(): Boolean? = runCatching {
        val list = ui.activeNodes(pkg = pkg, foregroundOnly = true).firstOrNull { it.isVisibleToUser && it.viewIdResourceName == "$pkg:id/list" } ?: return@runCatching null
        list.actionList.none { it.id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD || it.id == AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id }
    }.getOrNull()

    /**
     * 从列表顶部逐屏下滚，按「分类 + 距离 + 标题」三重校验定位卡片后打开。
     *
     * 为什么不用节点 ACTION_CLICK：WebView 虚拟节点的点击可能上溯到错误容器，
     * v9 就出现过点「10pt」却拉起广告。这里一律用坐标点击，并在点击后校验
     * 是否真的进入了详情页。
     */
    /** 12/06 Codex review C + acceptance 1: the opener reads titles like the scan (fromTodayTitle) and matches the full normalized title. */
    /** Codex review round 3 (1B): on the today path the node's own deadline is part of the match, so tomorrow's twin is skipped. */
    private fun sameCardTitle(n: AccessibilityNodeInfo, label: String, title: String, meters: Int, cat: Cat, applyFilter: Boolean): Boolean =
        ListCardMatch.opens(label, title, meters, cat, applyFilter, scanDate) {
            nativeCardFields(n).singleOrNull { it.viewIdResourceName == "$pkg:id/text_period" }?.let { ui.label(it) }
        }
    private suspend fun openCardFromTop(cat: Cat, meters: Int, title: String, applyFilter: Boolean = true,
        resetToTop: Boolean = true,openNative:(suspend (AccessibilityNodeInfo)->Boolean)?=null): Boolean {
        val (w, h) = screen()
        lastOpenError = "card_open_failed"
        lastDetailObservation = null
        if (!ensureListPage()) return false
        // 按用户实际操作先选分类图标，避免在 ANA 搭乘/赞助等无关区块反复滚动。
        val filtered = if (applyFilter) selectCategoryFilter(cat) else activeFilteredCategory == cat
        Logger.i("CHAL", "category filter ${cat.name} applied=$filtered")
        if(!filtered)return false
        if (resetToTop) scrollToTop()
        // 回顶后列表仍有 overscroll 回弹；立即读到的 bounds 会随后移动
        // （R30 实测 1km 标题从 y=1077 回弹到 y=989，旧坐标点击未打开）。
        if(resetToTop)delay(1200)
        var tryCurrent=!resetToTop
        var tapAttempts = 0

        repeat(45) {
            if (stop) return false
            val nodes = ui.activeNodes(pkg = pkg)
            // 查找范围放宽到 0.90h（卡片经常落在 y≈1300-1450），
            // 但底部 y≈1342-1410 有常驻提示条，直接点会打开提示。
            // 所以「找到但太靠下」时先把卡片滚进安全区再点。
            val hit = nodes.firstOrNull { n ->
                val l = ui.label(n)
                if (l.isEmpty()) return@firstOrNull false
                val t = topOf(n)
                if (t < 300 || t > (h * 0.90).toInt()) return@firstOrNull false
                sameCardTitle(n, l, title, meters, cat, applyFilter)
            }
            if(tryCurrent){
                tryCurrent=false
                if(hit==null){
                    if(!scrollToTop())return false
                    delay(1200)
                    return@repeat
                }
                Logger.i("CHAL","open from current screen category=$cat title=$title")
            }
            if (hit != null) {
                delay(320)
                var r = Rect()
                hit.getBoundsInScreen(r)
                if (r.width() > 0 && r.height() > 0) {
                    // 太靠下 → 小幅上滑把它推到安全区
                    if (r.centerY() > (h * 0.74).toInt()) {
                        Logger.i("CHAL", "card too low (${r.centerY()}) -> nudge up")
                        ui.swipe(w / 2, (h * 0.70).toInt(), w / 2, (h * 0.52).toInt(), 500)
                        delay(1000)
                        val again = ui.activeNodes(pkg = pkg).firstOrNull { n ->
                            val l = ui.label(n)
                            if (l.isEmpty()) return@firstOrNull false
                            val t = topOf(n)
                            if (t < 300 || t > (h * 0.90).toInt()) return@firstOrNull false
                            sameCardTitle(n, l, title, meters, cat, applyFilter)
                        }
                        if (again != null) {
                            r = Rect()
                            again.getBoundsInScreen(r)
                        }
                    }
                    if (r.centerY() <= (h * 0.74).toInt()) {
                        if (tapAttempts >= 2) {
                            lastOpenError = "card_open_response_exhausted"
                            return false
                        }
                        // 点击前重新取一次节点与坐标，禁止使用滚动/回弹前的旧 bounds。
                        ui.refreshCache()
                        val fresh = ui.activeNodes(pkg = pkg,foregroundOnly=true).firstOrNull { n ->
                            val l = ui.label(n)
                            n.isVisibleToUser && n.isEnabled && l.isNotEmpty() && sameCardTitle(n, l, title, meters, cat, applyFilter)
                        }
                        if(fresh==null)return@repeat
                        if(!applyFilter&&!DailyCardDeadline.matches(nativeCardFields(fresh).singleOrNull{it.viewIdResourceName=="$pkg:id/text_period"}?.let{ui.label(it)},scanDate))return false
                        val fr=Rect();fresh.getBoundsInScreen(fr)
                        if(fr.width()<=0||fr.height()<=0)return@repeat
                        r=fr
                        if (r.centerY() > (h * 0.74).toInt()) {
                            Logger.w("CHAL", "card moved too low before tap (${r.centerY()}) -> scroll more")
                            ui.swipe((w * 0.97).toInt(), (h * 0.70).toInt(), (w * 0.97).toInt(), (h * 0.44).toInt(), 320)
                            delay(900)
                            return@repeat
                        }
                        tapAttempts++
                        Logger.i("CHAL", "open '$title' at (${r.centerX()},${r.centerY()}) attempt=$tapAttempts")
                        val baseline = DetailVisual() // Native detail identity first; no per-card screenshot allocation.
                        if(openNative!=null)return openNative(fresh)
                        val semantic=ui.clickSemantic(fresh)
                        val dispatched=semantic||ui.tap(r.centerX(),r.centerY())
                        Logger.i("DETAIL", "tap dispatched=$dispatched semantic=$semantic attempt=$tapAttempts")
                        val target = ChallengeCard(cat, title, meters, title)
                        val obs = awaitDetailReady(target, baseline)
                        if (obs.state == DetailState.DETAIL_READY) return true
                        lastOpenError = when (obs.state) {
                            DetailState.DETAIL_VISIBLE_TREE_MISSING -> "detail_visible_tree_missing"
                            DetailState.WRONG_PAGE -> "detail_wrong_page"
                            DetailState.UNKNOWN -> "detail_open_unknown"
                            DetailState.CHALLENGE_LIST -> "card_tap_no_response"
                            else -> "detail_open_timeout"
                        }
                        Logger.w("CHAL", "open not ready state=${obs.state} reason=${obs.reason} error=$lastOpenError")
                        if (obs.state != DetailState.CHALLENGE_LIST) return false
                        if (!ensureListPage()) return false
                        scrollToTop()
                    } else {
                        Logger.w("CHAL", "card still too low (${r.centerY()}) -> scroll more")
                        swipeListWithFallback(w, h, towardTop = false)
                        delay(900)
                    }
                }
            } else {
                val moved = swipeListWithFallback(w, h, towardTop = false)
                if (!moved) {
                    Logger.w("CHAL", "list swipe did not move -> scrollForward fallback")
                    ui.scrollForward(pkg = pkg)
                }
                delay(750)
            }
        }
        dumpUi("card_not_found")
        return false
    }

    private var lastClaimError: String = ""

    /** 已经打开详情页后的领取动作（含校验、点击、三结局判定）。 */
    private suspend fun claimOpenedDetail(cat: Cat, meters: Int): ClaimResult {
        lastClaimError = ""
        val d = detailMeters()
        if (d == null) {
            lastClaimError = "detail_unverified"
            Logger.w("CHAL", "detail unverified -> abort")
            ui.back(); delay(1200)
            return ClaimResult.FAIL
        }
        if (d.first != cat || d.second != meters) {
            lastClaimError = "detail_mismatch_${d.first.name}_${d.second}m"
            Logger.w("CHAL", "detail mismatch want=${cat.name}${meters}m got=${d.first.name}${d.second}m")
            ui.back(); delay(1200)
            return ClaimResult.FAIL
        }
        Logger.i("CHAL", "detail verified ${cat.name} ${Dist.label(meters)}")

        val currentDetail = observeDetail()
        if (currentDetail.alreadyJoined) {
            Logger.i("CHAL", "already joined/reserved")
            ui.back(); delay(1200)
            return ClaimResult.ALREADY
        }

        val (w, h) = screen()
        ui.swipe(w / 2, (h * 0.78).toInt(), w / 2, (h * 0.45).toInt(), 300)
        delay(900)

        // 免费入口「または Npt に参加」在真机上被底部广告横幅（实测 y≈1420-1515）
        // 几乎完全覆盖，没有安全可点区域。先尝试把弹层向上滚，让它移出广告区。
        var ten = findFreeJoinButton()
        var tries = 0
        while (ten == null && tries < 3) {
            tries++
            val ok = ui.swipeSlow(w / 2, (h * 0.66).toInt(), w / 2, (h * 0.40).toInt(), 1400)
            Logger.i("CHAL", "free join hidden -> swipeSlow=$ok ($tries)")
            if (!ok) ui.scrollForward(pkg = pkg)
            delay(1200)
            ten = findFreeJoinButton()
        }

        // 仍找不到 → 走视频入口（蓝色主按钮，未被遮挡）。
        // 这条路线同时是「最高 Boost 档位」的正确入口：看广告参加 100pt 档。
        if (ten == null) {
            Logger.w("CHAL", "free join unavailable -> fall back to video join")
            if (!tapVideoJoin()) {
                lastClaimError = "video_join_button_not_found"
                dumpUi("novideojoin")
                ui.back(); delay(1200)
                return ClaimResult.FAIL
            }
            val adOutcome = waitAdFinish()
            Logger.i("CHAL", "video join ad outcome=$adOutcome")

            // 广告关闭后会出现「チャレンジをはじめました！＋Boost 询问」，
            // 这一步才是 App 对参加的正式确认（真机手动验证过）。
            var joined = handleBoostDialog(doBoost = false)
            if (!joined) {
                for (i in 0 until 5) {
                    delay(900)
                    val labels = ui.snapshot().map { ui.label(it) }
                    if (labels.any {
                            it.contains("参加予約ができました") || it.contains("参加が完了") ||
                                it.contains("予約が完了") || it.contains("エントリーが完了")
                        }) { joined = true; break }
                }
            }
            dismissOk()
            // 重要：广告奖励确认 ≠ 挑战参加成功。
            // 真机实测（2026-10-26）看到「報酬をゲット」后判 SUCCESS，
            // 但卡片仍留在「参加可能」列表里 —— 说明只是看完了广告，没完成参加。
            // 因此这里最多给 UNCONFIRMED，由一轮结束后的列表比对来定论。
            return when {
                joined -> ClaimResult.SUCCESS          // 页面明确回显「参加予約ができました」
                adOutcome == AdOutcome.REWARD_CONFIRMED ||
                    adOutcome == AdOutcome.WATCH_COMPLETED -> {
                    lastClaimError = "join_unverified_after_ad_$adOutcome"
                    ClaimResult.UNCONFIRMED
                }
                else -> { lastClaimError = "video_join_failed_$adOutcome"; ClaimResult.FAIL }
            }
        }
        if (ten == null) {
            lastClaimError = "free_join_not_found"
            Logger.w("CHAL", "free join button not found")
            dumpUi("nojoin")
            ui.back(); delay(1200)
            return ClaimResult.FAIL
        }
        dumpUi("detail")
        val label = ui.label(ten)
        val tr = Rect(); ten.getBoundsInScreen(tr)
        val tx = tr.centerX(); val ty = tr.centerY()
        Logger.i("CHAL", "tapJoin label='$label' at ($tx,$ty) h=${h}")

        // 优先语义点击：免费入口常被底部广告横幅盖住（真机实测坐标点击会打开广告），
        // performAction(ACTION_CLICK) 不经过屏幕坐标，可以绕过遮挡。
        val semOk = ui.clickSemantic(ten)
        Logger.i("CHAL", "tapJoin semantic=$semOk")
        if (!semOk) {
            Logger.w("CHAL", "semantic click failed -> coordinate tap")
            ui.tap(tx, ty)
        }

        var ok = false; var dup = false; var confirm = false; var intercepted = ""
        for (i in 0 until 8) {
            delay(900)
            val pkgNow = ui.currentPackage()
            if (pkgNow != null && pkgNow != pkg) { intercepted = pkgNow; break }
            val after = ui.snapshot().map { ui.label(it) }
            if (after.any {
                    it.contains("参加予約ができました") || it.contains("参加が完了") ||
                        it.contains("予約が完了") || it.contains("エントリーが完了") ||
                        it.contains("参加登録が完了")
                }) { ok = true; break }
            if (after.any { it.contains("既に参加") || it.contains("参加済み") }) { dup = true; break }
            if (!confirm) {
                val btn = ui.find(listOf("参加する", "予約する", "エントリーする"), minTop = (h * 0.40).toInt())
                if (btn != null) { ui.click(btn); confirm = true }
            }
        }
        if (intercepted.isNotEmpty()) {
            lastClaimError = "intercepted_by_$intercepted"
            Logger.w("CHAL", "join tap intercepted by $intercepted")
            dumpUi("intercepted")
            ui.back(); delay(1200)
            return ClaimResult.FAIL
        }
        if (ok) dumpUi("success")
        dismissOk()
        ui.back(); delay(1300)
        return when {
            ok -> ClaimResult.SUCCESS
            dup -> ClaimResult.ALREADY
            else -> { lastClaimError = "no_confirm"; ClaimResult.FAIL }
        }
    }

    /**
     * 用「卡片是否仍出现在参加可能列表」做独立验证。
     *
     * 为什么必须有这一步：2026-10-26 真机实测，走视频入口看完广告后
     * App 弹了「報酬をゲット！」，引擎据此判 SUCCESS，
     * 但卡片仍留在「参加可能」列表里 —— 实际并没有完成参加。
     * 因此「点击成功 / 广告播完 / 广告奖励弹窗」都不能作为参加成功的证据，
     * 唯一可信的判据是：参加后卡片从「参加可能」列表消失。
     */
    private suspend fun verifyByListGone(dayOffset: Int, out: MutableList<AutoTask>) {
        val targets = out.filter {
            it.state == TaskState.UNCONFIRMED || it.state == TaskState.SUCCESS
        }
        if (targets.isEmpty()) return
        Logger.i("CHAL", "=== verify by list-gone: ${targets.size} tasks ===")

        if (!ensureListPage()) {
            Logger.w("CHAL", "verify: list unreachable, keep UNCONFIRMED")
            for (t in targets) if (t.state == TaskState.SUCCESS) {
                t.state = TaskState.UNCONFIRMED
                t.error = "verify_list_unreachable"
            }
            return
        }
        if (!ensureListPage()) {
            Logger.w("CHAL", "verify: list page unreachable after scan")
        }
        if (!ensureJoinableTab()) {
            Logger.w("CHAL", "verify: joinable tab unreachable")
        }
        val want = if (dayOffset == 0) "今日" else "明日"
        val dl = dateLabel()
        if (dl != null && dl != want) selectDate(dayOffset)

        val (w, h) = screen()
        val remaining = HashSet<String>()
        scrollToTop()
        var guard = 0
        while (guard < 24 && !stop) {
            for (n in ui.activeNodes(pkg = pkg)) {
                val l = ui.label(n)
                if (l.isEmpty()) continue
                val c = Cards.fromTitle(l) ?: continue
                remaining.add(c.title)
            }
            ui.swipe((w * 0.97).toInt(), (h * 0.78).toInt(), (w * 0.97).toInt(), (h * 0.36).toInt(), 320)
            delay(900)
            guard++
            if (onDetailPage()) {
                ui.back()
                delay(1200)
            }
        }
        Logger.i("CHAL", "verify: remaining cards=${remaining.size}")

        for (t in targets) {
            val still = remaining.contains(t.title)
            if (still) {
                if (t.state == TaskState.SUCCESS) {
                    t.state = TaskState.UNCONFIRMED
                    Logger.w("CHAL", "${t.id} DOWNGRADED: card still in list")
                } else {
                    Logger.w("CHAL", "${t.id} unconfirmed: card still in list")
                }
                t.error = "card_still_available"
            } else {
                t.state = TaskState.SUCCESS
                t.error = ""
                Logger.i("CHAL", "${t.id} CONFIRMED: card gone from list")
            }
        }
        Evidence.write(
            svc,
            "verify_${System.currentTimeMillis()}.json",
            cardsJson(targets.map { ChallengeCard(it.cat ?: Cat.WALK, it.title, it.meters, it.title) })
        )
    }

    private suspend fun failScopes(scopes: List<AutoTask>, reason: String, out: MutableList<AutoTask>) {
        for (s in scopes) {
            out.add(
                s.copy(
                    id = s.id + "-x",
                    state = TaskState.FAILED,
                    error = reason,
                    finishedAt = System.currentTimeMillis()
                )
            )
            Logger.w("CHAL", "scope ${s.cat?.name} failed: $reason")
        }
    }

    /**
     * v10：按 scope（日期 × 分类）发现全部符合距离上限的卡片，
     * 为每张卡片生成独立任务并逐个领取。
     */
    private suspend fun runChallengeDayV10(dayOffset: Int, scopes: List<AutoTask>, out: MutableList<AutoTask>) {
        val label = if (dayOffset == 0) "今日" else "明日"
        Logger.i("CHAL", "=== day=$label scopes=${scopes.map { "${it.cat?.name}<=${it.maxMeters}m" }} ===")
        if (!tabsVisible()) recoverToEarnTab()
        if (!ensureChallengeTab()) { failScopes(scopes, "challenge_tab_unreachable", out); return }
        // 顺序很重要：日期行只在「参加可能」子标签下才有，
        // 若停在「参加中/履歴」会读不到「今日」→ date_select_failed（R7 实测）。
        if (!ensureJoinableTab()) { failScopes(scopes, "joinable_tab_unreachable", out); return }
        if (!selectDate(dayOffset)) { failScopes(scopes, "date_select_failed", out); return }
        dismissUnlock()

        val found = discoverAllCards()
        Logger.i("CHAL", "discovered=${found.size} :: " + found.joinToString { "${it.card.cat.name}:${it.card.distanceLabel}" })
        Evidence.write(svc, "cards_${label}_${System.currentTimeMillis()}.json", cardsJson(found.map { it.card }))
        if (found.isEmpty()) { failScopes(scopes, "list_unreadable", out); return }

        val allCards = found.map { it.card }
        for (scope in scopes) {
            if (stop) break
            val cat = scope.cat ?: continue
            val sel = Cards.select(allCards, cat, scope.maxMeters)
            val note = "discovered=${sel.discovered} matched=${sel.matched.size} over=${sel.overLimit.size} unknown=${sel.unknown.size}"
            Logger.i("CHAL", "${cat.name} $note")
            if (sel.matched.isEmpty()) {
                out.add(
                    scope.copy(
                        id = "CH-$label-${cat.name}",
                        state = TaskState.FAILED,
                        error = if (sel.discovered == 0) "no_card_found" else "no_card_within_limit",
                        note = note,
                        finishedAt = System.currentTimeMillis()
                    )
                )
                continue
            }
            var seq = 0
            for (card in sel.matched) {
                if (stop) break
                seq++
                val task = AutoTask(
                    id = "CH-$label-${cat.name}-%02d".format(seq),
                    kind = TaskKind.CHALLENGE,
                    dayOffset = dayOffset,
                    date = Dates.of(dayOffset),
                    cat = cat,
                    km = (card.meters ?: 0) / 1000,
                    title = card.title,
                    meters = card.meters ?: 0,
                    maxMeters = scope.maxMeters,
                    startedAt = System.currentTimeMillis()
                )
                task.state = TaskState.RUNNING

                // 每张卡片前重新确认页面状态（可能被广告/弹窗打断）
                if (!ensureListPage()) {
                    if (!tabsVisible()) recoverToEarnTab()
                    if (!ensureChallengeTab()) {
                        task.state = TaskState.FAILED
                        task.error = "challenge_tab_unreachable"
                        task.finishedAt = System.currentTimeMillis()
                        out.add(task)
                        continue
                    }
                }
                ensureJoinableTab()
                val dl = dateLabel()
                if (dl != null && dl != label) selectDate(dayOffset)

                if (!openCardFromTop(cat, card.meters ?: 0, card.title)) {
                    task.state = TaskState.FAILED
                    task.error = lastOpenError
                } else {
                    when (claimOpenedDetail(cat, card.meters ?: 0)) {
                        ClaimResult.SUCCESS -> task.state = TaskState.SUCCESS
                        ClaimResult.ALREADY -> task.state = TaskState.ALREADY_DONE
                        ClaimResult.UNCONFIRMED -> {
                            task.state = TaskState.UNCONFIRMED
                            task.error = lastClaimError
                        }
                        ClaimResult.FAIL -> { task.state = TaskState.FAILED; task.error = lastClaimError }
                    }
                }
                task.finishedAt = System.currentTimeMillis()
                out.add(task)
                Logger.i("CHAL", "${task.id} ${card.distanceLabel} -> ${task.state} ${task.error}")
            }
        }

        // 一轮结束：用列表比对做独立验证，把 UNCONFIRMED 收敛成 SUCCESS / 保持未确认
        verifyByListGone(dayOffset, out)
    }

    // ================================================== 独立详情诊断（绝不领取）

    suspend fun runDetailDiagnostic(runId: String, observeOnly: Boolean): String {
        return if (observeOnly) observeDetailTransitions(runId) else runControlledDetailTrials(runId)
    }

    private fun detailJson(
        runId: String,
        elapsedMs: Long,
        obs: DetailObservation,
        screenshot: String,
        target: ChallengeCard? = null,
        success: Boolean? = null
    ): org.json.JSONObject {
        return org.json.JSONObject().apply {
            put("runId", runId)
            put("elapsedMs", elapsedMs)
            put("state", obs.state.name)
            put("reason", obs.reason)
            put("targetTask", target?.title ?: "")
            put("actualTitle", obs.detailTitle)
            put("actualCat", obs.actualCard?.cat?.name ?: "")
            put("actualMeters", obs.actualCard?.meters ?: org.json.JSONObject.NULL)
            put("targetMatched", obs.targetMatched)
            put("foregroundPackage", obs.foregroundPackage)
            put("foregroundNodes", obs.foregroundNodes)
            put("foregroundLayer", obs.foregroundLayer)
            put("foregroundType", obs.foregroundType)
            put("anaWindowCount", obs.anaWindowCount)
            put("backgroundList", obs.backgroundList)
            put("bannerVisible", obs.bannerVisible)
            put("freeJoinNodeVisible", obs.freeJoinNodeVisible)
            put("visualAvailable", obs.visual.available)
            put("meanLuma", obs.visual.meanLuma)
            put("topLuma", obs.visual.topLuma)
            put("bottomLuma", obs.visual.bottomLuma)
            put("dimmed", obs.visual.dimmed)
            put("sheetVisible", obs.visual.sheetVisible)
            put("windowEventAgeMs", obs.windowEventAgeMs)
            put("contentEventAgeMs", obs.contentEventAgeMs)
            put("screenshot", screenshot)
            put("success", success)
        }
    }

    /** 阶段一至四：程序不点击，人工操作，状态迁移逐条留证。 */
    private suspend fun observeDetailTransitions(runId: String): String {
        val start = System.currentTimeMillis()
        val transitions = org.json.JSONArray()
        var lastSignature = ""
        var sequence = 0
        var ready = 0
        var list = 0
        while (System.currentTimeMillis() - start < 60_000L && !stop) {
            val elapsed = System.currentTimeMillis() - start
            val visual = ui.captureVisual().visual
            val obs = observeDetail(visual = visual, elapsedMs = elapsed)
            Logger.i("DIAG", obs.logLine(elapsed))
            val signature = "${obs.state}|${obs.detailTitle}|${obs.targetMatched}|${obs.reason}"
            if (signature != lastSignature) {
                lastSignature = signature
                sequence++
                val shot = dumpDetailEvidence("detail_${runId}_${sequence}_${obs.state.name}", obs)
                transitions.put(detailJson(runId, elapsed, obs, shot))
                Evidence.write(svc, "detail_${runId}_observations.json", transitions.toString(2))
                if (obs.state == DetailState.DETAIL_READY) ready++
                if (obs.state == DetailState.CHALLENGE_LIST) list++
            }
            delay(300)
        }
        return "observe transitions=$sequence ready=$ready list=$list"
    }

    private suspend fun awaitListForDiagnostic(runId: String): DetailObservation {
        val start = System.currentTimeMillis()
        var last = observeDetail()
        while (System.currentTimeMillis() - start < 8_000L) {
            val elapsed = System.currentTimeMillis() - start
            last = observeDetail(elapsedMs = elapsed)
            Logger.i("DIAG", "closeWait ${last.logLine(elapsed)}")
            if (last.state == DetailState.CHALLENGE_LIST) return last
            if (last.state == DetailState.WRONG_PAGE) return last
            delay(300)
        }
        return last.copy(state = DetailState.UNKNOWN, reason = "closeToListTimeout:last=${last.state}")
    }

    /** 阶段五：固定断言为“目标准确 READY + 关闭返回 LIST”，失败即停止。 */
    private suspend fun runControlledDetailTrials(runId: String): String {
        wakeScreen()
        ensureForeground()
        recoverToEarnTab()
        if (!ensureChallengeTab() || !ensureJoinableTab()) return "controlled blocked=listUnreachable"
        val distances = listOf(1, 1, 1, 2, 2, 2, 3, 3, 4, 1)
        val results = org.json.JSONArray()
        var consecutive = 0
        for ((index, km) in distances.withIndex()) {
            if (stop) break
            val cycle = index + 1
            val title = "徒歩で${km}km移動しよう！"
            val target = Cards.fromTitle(title) ?: return "controlled badTarget=$title"
            val start = System.currentTimeMillis()
            Logger.i("DIAG", "trial=$cycle target=$title begin")
            val opened = openCardFromTop(target.cat, target.meters ?: 0, target.title)
            val readyObs = lastDetailObservation ?: observeDetail(target)
            val readyShot = dumpDetailEvidence("detail_${runId}_trial${cycle}_ready", readyObs)
            var closeObs: DetailObservation? = null
            var closeShot = ""
            if (opened && readyObs.state == DetailState.DETAIL_READY) {
                ui.back()
                closeObs = awaitListForDiagnostic(runId)
                closeShot = dumpDetailEvidence("detail_${runId}_trial${cycle}_closed", closeObs)
            }
            val elapsed = System.currentTimeMillis() - start
            val success = opened && readyObs.state == DetailState.DETAIL_READY &&
                readyObs.targetMatched == true && closeObs?.state == DetailState.CHALLENGE_LIST
            val item = detailJson(runId, elapsed, readyObs, readyShot, target, success).apply {
                put("trial", cycle)
                put("closeState", closeObs?.state?.name ?: "NOT_REACHED")
                put("closeReason", closeObs?.reason ?: "openFailed")
                put("closeScreenshot", closeShot)
                put("consecutiveBefore", consecutive)
            }
            results.put(item)
            Evidence.write(svc, "detail_${runId}_trials.json", results.toString(2))
            Logger.i("DIAG", "trial=$cycle success=$success elapsed=$elapsed close=${closeObs?.state}")
            if (!success) {
                return "controlled FAIL trial=$cycle consecutive=$consecutive state=${readyObs.state} close=${closeObs?.state}"
            }
            consecutive++
        }
        return "controlled PASS consecutive=$consecutive"
    }
}
