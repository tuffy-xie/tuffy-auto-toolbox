package com.anapocket.auto

import android.content.Context
import android.graphics.Rect
import android.os.PowerManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay

/** ANA 列表导航：切栏目、扫描、按标题和期限打开卡片。广告和记账在 ChallengeBoost、DailyAdTask。 */
class AutomationEngine(
    private val svc: AutoAccessibilityService,
    private val st: AppSettings
) {
    companion object {
        /** Generic list navigation found a Boost prompt; it stops instead of declining the Boost. */
        const val BOOST_DIALOG_REFUSED = "boost_dialog_requires_challenge_owner_no_skip"
    }
    private val ui = Ui(svc)
    private val pkg = "us.ana_pocket.ANAPocket"
    private val overlay = OverlayKeeper(svc)
    private val detailEvaluator = DetailStateEvaluator(pkg)
    private var lastOpenError = "card_open_failed"
    private var lastDetailObservation: DetailObservation? = null

    private val stop: Boolean get() = AutoAccessibilityService.stopRequested


    suspend fun openChallenge(card: ChallengeCard): Boolean {
        val m = card.meters ?: return false
        val fromCurrentScreen=continueInCategory==card.cat&&dayList(card.cat,"今日")!=null
        continueInCategory=null
        return openCardFromTop(card.cat, m, card.title, resetToTop = !fromCurrentScreen)
    }

    private var activeFilteredCategory: Cat? = null
    private var continueInCategory:Cat?=null
    private val skippedLogged = mutableSetOf<String>()
    private fun categoryRow(): AccessibilityNodeInfo? {
        ui.refreshCache()
        return ui.activeNodes(pkg = pkg,foregroundOnly=true).firstOrNull { it.isVisibleToUser && it.viewIdResourceName == "$pkg:id/category_filter_compose_view" }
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
    private fun visibleDailyCards(selectedCategory:Cat?=null,tail:Boolean=false): List<ChallengeCard> {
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
        val read = TodayColumnFilter.read(entries, TokyoDate.of(), selectedCategory, columnMaxMeters)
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
        val row=categoryRow()?:return false
        val strip=Rect().also(row::getBoundsInScreen)
        val before=categoryStripSignature()
        val direct=if(forward)AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id else AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id
        val generic=if(forward)AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val nodes=ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{n->val b=Rect();n.getBoundsInScreen(b);n.isVisibleToUser&&strip.contains(b)&&b.width()>=strip.width()/2&&(n.isScrollable||n.actionList.any{it.id==direct||it.id==generic})}
        for(n in nodes){
            val action=if(n.actionList.any{it.id==direct})direct else generic
            if(n.performAction(action)){delay(700);ui.refreshCache();if(categoryStripSignature()!=before&&categoryStripSignature()!="missing"){Logger.i("CHSTRIP","native action moved forward="+forward);return true}}
        }
        // 12/17: a strip without this scroll action is at its edge; 314 drags sent there since 12/06 moved nothing.
        return false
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
        check(scrollToTop(confirm=true)){"filtered_list_top_not_verified_"+cat}
        delay(700)
        check(dateLabel()=="明日"){"tomorrow_date_lost_after_category"}
        ui.refreshCache();val(_,h)=screen()
        val parsed=ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{it.isVisibleToUser&&it.viewIdResourceName=="$pkg:id/text_name"&&topOf(it) in 400..(h*.86).toInt()}
            .mapNotNull{Cards.fromTitle(ui.label(it))?.cat}
        check(TomorrowCategoryStart.listAgrees(cat,parsed)){"tomorrow_category_list_mismatch_"+cat+"_"+parsed}
        seenDailyTitles.clear(); observedDailyTitles=0
        activeFilteredCategory=cat
        Logger.i("CHQUEUE","category="+cat+" iconSelected=true tomorrow="+how+" listCats="+parsed)
        return true
    }
    private fun dayList(cat:Cat,day:String):String?{
        if(stop||TokyoDate.of()!=scanDate||activeFilteredCategory!=cat||ui.currentPackage()!=pkg||
            dateControls().singleOrNull()?.let{ui.label(it)}!=day||!listShown()||categoryRow()==null)return null
        if(MaxBoostCoordinator.visible(svc)||ui.activeNodes(pkg=pkg,foregroundOnly=true).any{
            it.isVisibleToUser&&it.viewIdResourceName=="$pkg:id/design_bottom_sheet"})return null
        return dailyPositionSignature().takeIf{it.isNotEmpty()}
    }

    /** Only the ordinary full-day owner can mark a column for a later scan. Never selects a tab. */
    internal var holdUnverifiedColumn:((Cat)->Boolean)?=null
    internal var reviewLegacyOwnerAfterClosedMax:(suspend (String)->Boolean)?=null
    internal var resumeOnCategoryPopup:(suspend ()->Boolean)?=null
    internal var deferredAfterResume:((Cat)->Boolean)?=null
    internal fun cleanTodayAfterMax(window:Int,home:Boolean=false):Boolean {
        ui.refreshCache()
        if(stop||TokyoDate.of()!=scanDate||window<0||ui.root()?.windowId!=window||
            AutoAccessibilityService.foregroundActivity!=MaxBoostDialogPolicy.ACTIVITY)return false
        val windows=svc.windows
        val own=windows.singleOrNull{it.id==window&&it.isActive&&it.isFocused}?:return false
        val nodes=ui.foregroundNodes().filter{it.isVisibleToUser}
        if(nodes.any{it.windowId!=window||it.packageName?.toString()!=pkg})return false
        val ids=nodes.mapNotNull{it.viewIdResourceName}.toSet()
        val labels=nodes.map{ui.label(it)}
        if(home){
            if(!HomeNavigationPolicy.nativeHome(ui.currentPackage(),labels)||
                !SubmittedUnknownIsolationPolicy.cleanNativePage(ui.currentPackage(),AutoAccessibilityService.foregroundActivity,
                    ids,labels,AdUiClose(svc).isRecoverableSurface())||
                ids.any{it.startsWith("android:id/button")||it.substringAfterLast('/') in
                    setOf("message","design_bottom_sheet","image_close","button_no","ok_button","close")}||
                cornerCloseNode(nodes)!=null||AdSignals.receipt(labels))return false
            val homeBounds=Rect()
            val anchors=nodes.filter{ui.label(it) in setOf("\u30db\u30fc\u30e0","\u305f\u3081\u308b")}
            if(anchors.none{ui.label(it)=="\u30db\u30fc\u30e0"}||anchors.none{ui.label(it)=="\u305f\u3081\u308b"})return false
            anchors.forEach{n->homeBounds.union(Rect().also(n::getBoundsInScreen))}
            return !homeBounds.isEmpty&&windows.none{w->w.id!=window&&(w.isFocused||w.isActive||
                w.layer>=own.layer&&Rect.intersects(homeBounds,Rect().also{w.getBoundsInScreen(it)}))}&&
                ui.root()?.windowId==window&&!stop&&TokyoDate.of()==scanDate
        }
        if(!SubmittedUnknownIsolationPolicy.cleanNativePage(ui.currentPackage(),AutoAccessibilityService.foregroundActivity,
                ids,labels,AdUiClose(svc).isRecoverableSurface())||"参加可能" !in labels||
            dateControls().singleOrNull()?.let{it.windowId==window&&ui.label(it)=="今日"}!=true||
            ids.any{it.startsWith("android:id/button")||it.substringAfterLast('/') in
                setOf("message","design_bottom_sheet","image_close","button_no","ok_button","close")}||
            cornerCloseNode(nodes)!=null||AdSignals.receipt(labels))return false
        val bounds=Rect()
        for(id in listOf("list","category_filter_compose_view")){
            val n=nodes.singleOrNull{it.viewIdResourceName=="$pkg:id/$id"}?:return false
            val r=Rect();n.getBoundsInScreen(r)
            if(r.isEmpty)return false
            bounds.union(r)
        }
        return windows.none{w->w.id!=window&&(w.isFocused||w.isActive||
            w.layer>=own.layer&&Rect.intersects(bounds,Rect().also{w.getBoundsInScreen(it)}))}&&
            ui.root()?.windowId==window&&!stop&&TokyoDate.of()==scanDate
    }

    /** The owner detail audit exits on ANA's participating list. Return using native tabs, never an old category. */
    internal suspend fun returnFromLegacyOwnerAudit():Boolean {
        val joinable="\u53c2\u52a0\u53ef\u80fd"
        val participating="\u53c2\u52a0\u4e2d"
        val all="\u3059\u3079\u3066"
        val tomorrow="\u660e\u65e5"
        fun page():ChallengeRecoveryPolicy.PostOwnerAuditPage {
            val unknown=ChallengeRecoveryPolicy.PostOwnerAuditPage.UNKNOWN
            ui.refreshCache()
            val root=ui.root()?.takeIf{it.packageName?.toString()==pkg}?:return unknown
            val id=root.windowId
            val windows=svc.windows
            val own=windows.singleOrNull{it.id==id&&it.isFocused&&it.isActive}?:return unknown
            if(stop||TokyoDate.of()!=scanDate||!AutoAccessibilityService.isConnected()||
                AutoAccessibilityService.foregroundActivity!=MaxBoostDialogPolicy.ACTIVITY)return unknown
            if(cleanTodayAfterMax(id))return ChallengeRecoveryPolicy.PostOwnerAuditPage.READY
            val nodes=ui.foregroundNodes().filter{it.isVisibleToUser&&it.windowId==id&&it.packageName?.toString()==pkg}
            val ids=nodes.mapNotNull{it.viewIdResourceName}.toSet()
            val labels=nodes.map(ui::label)
            // A participating list also contains the bottom Home label. Do not classify it as Home.
            if("$pkg:id/list" !in ids&&cleanTodayAfterMax(id,home=true))
                return ChallengeRecoveryPolicy.PostOwnerAuditPage.READY
            if(!SubmittedUnknownIsolationPolicy.cleanNativePage(ui.currentPackage(),AutoAccessibilityService.foregroundActivity,
                    ids,labels,AdUiClose(svc).isRecoverableSurface())||
                ids.any{it.startsWith("android:id/button")||it.substringAfterLast('/') in
                    setOf("message","design_bottom_sheet","image_close","button_no","ok_button","close")}||
                cornerCloseNode(nodes)!=null||"$pkg:id/list" !in ids)return unknown
            val tab=nodes.singleOrNull{ui.label(it)==joinable&&it.isEnabled}?:return unknown
            val date=dateControls().singleOrNull{it.windowId==id}
            val next=when{
                date!=null&&ui.label(date)==tomorrow&&"$pkg:id/category_filter_compose_view" in ids->
                    ChallengeRecoveryPolicy.PostOwnerAuditPage.JOINABLE_OTHER_DAY
                date==null&&participating in labels&&all in labels->ChallengeRecoveryPolicy.PostOwnerAuditPage.PARTICIPATING
                else->unknown
            }
            val target=if(next==ChallengeRecoveryPolicy.PostOwnerAuditPage.JOINABLE_OTHER_DAY)date?:return unknown else tab
            val bounds=Rect().also(target::getBoundsInScreen)
            if(bounds.isEmpty||windows.any{w->w.id!=id&&(w.isActive||w.isFocused||
                    w.layer>=own.layer&&Rect.intersects(bounds,Rect().also{w.getBoundsInScreen(it)}))})return unknown
            return next
        }
        return ChallengeRecoveryPolicy.returnFromOwnerAudit(::page,
            {page()==ChallengeRecoveryPolicy.PostOwnerAuditPage.PARTICIPATING&&selectNativeChallengeTab(joinable){
                val now=page();now==ChallengeRecoveryPolicy.PostOwnerAuditPage.READY||
                    now==ChallengeRecoveryPolicy.PostOwnerAuditPage.JOINABLE_OTHER_DAY
            }},
            {page()==ChallengeRecoveryPolicy.PostOwnerAuditPage.JOINABLE_OTHER_DAY&&switchControlToToday()})
    }

    /** Keep a proven native joinable list in place after closing the task's final Boost dialog. */
    suspend fun keepCategory(cat:Cat,dayOffset:Int=0):Boolean {
        val day=if(dayOffset==1)"明日" else "今日"
        // Scrolled down, the list hides its date and category row: go back up once instead of preparing the column again.
        if(activeFilteredCategory==cat&&listShown()&&categoryRow()==null&&!MaxBoostCoordinator.visible(svc)&&limitedSheetNodes().isEmpty())scrollToTop()
        val position=dayList(cat,day)?:return false
        val selected=try{tomorrowTiles().second.filter{it.kind==TomorrowCategoryStart.Kind.SELECTED}}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){return false}
        if(selected.singleOrNull()?.cat!=cat||dayList(cat,day)!=position)return false
        continueInCategory=cat
        Logger.i("CHQUEUE","category=$cat reused_after_max=true day=$day")
        return true
    }
    /** R40: actual icon selection inside the native strip; never fall back to all-category scanning. */
    suspend fun prepareFilteredCategory(cat: Cat, allowLoginSubmission:Boolean=true, dayOffset:Int=0,
        /** 12/06 Codex review C: the column re-check only navigates; it never writes the login record. */
        recordLogin:Boolean=dayOffset==0): Boolean {
        check(dayOffset==0||dayOffset==1){"bad_day_offset"}
        continueInCategory=null
        // H14 R5: the evening pass (dayOffset 1) only navigates; it never writes today's login record.
        wakeScreen(); ensureForeground()
        if(MaxBoostCoordinator.visible(svc))MaxBoostCoordinator.refuseGenericNavigation(svc)
        // 12/17: already on ANA's challenge list (column to column): two steady reads, once. Fresh from home or a restart: as before.
        val onList=ui.currentPackage()==pkg&&listShown()&&tabsVisible()&&hasJoinableTab()&&limitedSheetNodes().isEmpty()
        suspend fun prepareHere(tag:String):Boolean {
            val flow=StartupFlow(svc)
            val first=flow.prepare(tag+System.currentTimeMillis(),launch=false,
                allowLoginSubmission=allowLoginSubmission,recordLogin=recordLogin,steadyReads=if(onList)2 else 6)
            if(first.ok)return true
            Logger.w("CHQUEUE","category=$cat "+tag+" refused state="+first.loginState+" reason="+first.reason)
            val resume=resumeOnCategoryPopup
            return dayOffset==0&&first.reason==StartupAdSequence.CHALLENGE_RESUME&&resume!=null&&resume()&&deferredAfterResume?.invoke(cat)!=true&&
                ParkedResumeStartup.recheckNavigationOnce {
                    flow.prepare(tag+System.currentTimeMillis(),launch=false,
                        allowLoginSubmission=allowLoginSubmission,recordLogin=recordLogin)
                }
        }
        val navReady=prepareHere("NAV")
        if(deferredAfterResume?.invoke(cat)==true)return false
        check(navReady) { "startup_popup_blocks_category_navigation" }
        clearCategoryOverlays()
        check(ensureListPage() && ensureChallengeTab()) { "filtered_list_unreachable" }
        clearCategoryOverlays()
        if(!onList){
            val catNavReady=prepareHere("CATNAV")
            if(deferredAfterResume?.invoke(cat)==true)return false
            check(catNavReady){"category_popup_blocks_navigation"}
        }
        // A selected joinable tab does not expand its collapsed header when tapped again.
        check(scrollToTop()) { "filtered_navigation_top_not_verified" }
        if(categoryRow()==null){
            check(selectNativeChallengeTab("参加可能"){categoryRow()!=null&&ui.activeLabels(pkg=pkg).any{it=="今日"||it=="明日"}}){"native_joinable_tab_not_verified"}
        }
        repeat(12) { if (categoryRow() == null) delay(400) }
        check(categoryRow() != null && ensureJoinableTab() && selectDate(dayOffset)) { "native_category_strip_not_observed" }
        awaitClearCategoryFrame()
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
            check(!stop) { "user_stopped" }
            awaitClearCategoryFrame()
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
                Logger.i("CHQUEUE", "category=" + cat + " actualIconBounds=" + b + " strip=" + strip + " scan=" + scan)
                check(ui.clickSemantic(matches.single())){"category_icon_semantic_dispatch_failed"}; delay(900)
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
                        check(scrollToTop(confirm=true)) { "filtered_list_top_not_verified_"+cat }
                        delay(700)
                        seenDailyTitles.clear(); observedDailyTitles=0
                        activeFilteredCategory = cat
                        Logger.i("CHQUEUE", "category=" + cat + " iconSelected=true visibleDaily=" + cards.map { it.title })
                        return true
                    }
                    delay(400)
                }
                error("category_selection_not_verified_" + cat)
            }
            if(!scrollCategoryStrip(true)){
                // A promo can cover the target and leave other chips visible. Re-read after a verified close.
                if(scan<7&&!lateOverlayDismissed&&!stop&&TokyoDate.of()==scanDate&&dismissCategoryOverlay()){
                    lateOverlayDismissed=true
                    Logger.i("CHSTRIP","category=$cat retry_after_late_overlay=true")
                    return@repeat
                }
                check(!overlapTried){"category_strip_no_movement_"+cat};overlapTried=true
                val r=Rect();(categoryRow()?:error("category_strip_missing")).getBoundsInScreen(r)
                val before=categoryStripSignature()
                if(dayOffset==0)check(before.isNotBlank()&&before!="missing"){"category_overlap_did_not_move_"+cat}
                val plan=CategoryDragPlan.points(r.left,r.right,false)?:error("category_overlap_bounds")
                ui.swipeSlow(plan.first,r.centerY(),plan.second,r.centerY(),1400);delay(750);ui.refreshCache()
                val after=categoryStripSignature()
                check(after!=before&&(dayOffset!=0||after.isNotBlank()&&after!="missing")){"category_overlap_did_not_move_"+cat}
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
        onBoostCount:((String,String)->Unit)? = null, maxDetail: (suspend (ChallengeCard) -> Unit)? = null):List<ChallengeCard> {
        check(ensureListPage() && ensureChallengeTab()) { "participating_list_unreachable" }
        if(nativeListAtTop()==false)scrollToTop()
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
        // 12/17: 82 cards (oldest first, unclaimed ones stay for days) did not fit in 40 pages, so the read never reached today's end.
        repeat(120){page->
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
                    val boostCount=fields.singleOrNull{it.viewIdResourceName=="$pkg:id/boost_count_text"}?.let{ui.label(it)}
                    if(boostCount!=null&&card.key in requiredKeys)onBoostCount?.invoke(card.key,boostCount)
                    if(maxDetail!=null&&detailCandidate==null&&card.key in requiredKeys&&card.key !in reviewed&&boostCount=="5")
                        detailCandidate=card to n
                }
            }
            if(maxDetail!=null&&detailCandidate!=null){
                val (card, title) = detailCandidate
                reviewed.add(card.key)
                reviewParticipatingMax(card, title, maxDetail)
                if(reviewed.containsAll(requiredKeys))return found.values.toList()
                return@repeat
            }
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
            // The end was already swiped once without moving: the remaining looks only wait.
            if(stable>=1&&signature.isNotEmpty()&&!loading&&list.actionList.none{it.id==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD}){delay(500);return@repeat}
            val moved=list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);delay(500)
            if(!moved||dailyPositionSignature()==signature){val(w,h)=screen();swipeListWithFallback(w,h,false)}
            if(stable>=5&&dailyPositionSignature()==signature)return found.values.toList()
        }
        error("participating_in_progress_scan_budget_exhausted")
    }
    private suspend fun reviewParticipatingMax(card: ChallengeCard, title: AccessibilityNodeInfo,
        read: suspend (ChallengeCard) -> Unit) {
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
            val sent = if (attempt == 0 && item != null) ui.clickSemanticSent(item, ::mayOpen)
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
    suspend fun scanFilteredColumn(cat:Cat,maxMeters:Int):ColumnScan<ChallengeCard> {
        columnMaxMeters=maxMeters;columnTrace=ScanInstanceTrace();columnFrame=0
        try{
            val cards=scanFilteredCards(cat,maxMeters)
            // Codex review B6 (2): per instance within this scan only; a title seen in the list but never read is kept too.
            val unclear=columnTrace.stillUnclear{t->Cards.fromTodayTitle(t)?.let{c->c.meters==null||c.meters<=maxMeters}?:
                UnknownDailyCardPolicy.mustReview(t,true,1)}
            unclear.forEach{t->onUnplaced?.invoke(t)}
            return ColumnScan(cards,unclear)
        }finally{columnMaxMeters=null}
    }
    private suspend fun scanFilteredCards(cat:Cat,maxMeters:Int):List<ChallengeCard> {
        check(activeFilteredCategory==cat&&ensureListPage()) { "filtered_category_context_lost" }
        val found=linkedMapOf<String,ChallengeCard>();val observedInScan=mutableSetOf<String>();var stable=0;var previous=""
        var emptyEndRefusedLogged=false;var loadingWaitLogged=false
        val until=SystemClock.elapsedRealtime()+60_000L
        repeat(60){page->
            check(!stop&&AutoAccessibilityService.isConnected()&&TokyoDate.of()==scanDate){"filtered_scan_cancelled_or_date_changed"}
            check(SystemClock.elapsedRealtime()<until){"filtered_scan_time_budget_exhausted_"+cat}
            val cards=visibleDailyCards(cat)
            seenDailyTitles.addAll(cards.map{it.key});observedDailyTitles=seenDailyTitles.size;observedInScan.addAll(cards.map{it.key})
            CategoryRunSelection.plan(cards,maxMeters).forEach{found[it.key]=it}
            check(found.size<=256){"joinable_plan_capacity_exceeded"}
            val list=ui.activeNodes(pkg=pkg,foregroundOnly=true).firstOrNull{it.isVisibleToUser&&it.viewIdResourceName=="$pkg:id/list"}
                ?:error("filtered_native_list_unreadable")
            val signature=dailyPositionSignature()
            stable=if(signature==previous)stable+1 else 0;previous=signature
            val canForward=list.actionList.any{it.id==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD}
            val officialEmpty=ui.activeLabels(pkg=pkg).any{it=="参加可能なチャレンジはありません"}
            val loading=ChallengeScanPolicy.listLoading(ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{it.isVisibleToUser}.map{n->
                val r=Rect();n.getBoundsInScreen(r);ChallengeScanPolicy.ScanNode(n.className?.toString(),n.viewIdResourceName,r.left,r.top,r.right,r.bottom)})
            if(loading&&stable>=3&&!canForward&&!loadingWaitLogged){loadingWaitLogged=true;Logger.i("CHPLAN","category=$cat end_waits_on_list_loading")}
            // Codex review B6 (2): once the list has stopped (stable, nothing to scroll, nothing loading) the cards below the
            // usual band are read before the end is judged, so a column whose only card sits low on the screen still ends.
            if(stable>=3&&!canForward&&!loading){
                val tailCards=visibleDailyCards(cat,tail=true)
                seenDailyTitles.addAll(tailCards.map{it.key});observedDailyTitles=seenDailyTitles.size;observedInScan.addAll(tailCards.map{it.key})
                CategoryRunSelection.plan(tailCards,maxMeters).forEach{found[it.key]=it}
            }
            val nativeTitles=ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{it.isVisibleToUser&&it.viewIdResourceName=="$pkg:id/text_name"}.map{ui.label(it)}
            val onlyNonDaily=observedInScan.isEmpty()&&ChallengeScanPolicy.onlyKnownNonDaily(nativeTitles)
            if(observedInScan.isEmpty()&&!officialEmpty&&nativeTitles.isNotEmpty()&&!onlyNonDaily&&!emptyEndRefusedLogged&&stable>=3){
                // Review G1: why an apparently finished list was not accepted as empty (count only, no titles).
                emptyEndRefusedLogged=true;Logger.i("CHPLAN","category=$cat empty_end_refused unplaced_titles=${nativeTitles.size}")
            }
            val end=ChallengeScanPolicy.verifiedJoinableEnd(stable,canForward,loading,observedInScan.size,officialEmpty,onlyNonDaily)
            if(end){
                // Codex review B5–B6: the tail below the band was read above, before the end was judged.
                check(observedInScan.isNotEmpty()||officialEmpty||onlyNonDaily){"empty_scan_without_native_official_proof"}
                Logger.i("CHPLAN","category=$cat pages=${page+1} complete=true eligible=${found.size} source=JOINABLE")
                return found.values.toList()
            }
            // The end was already swiped once without moving: the remaining looks only wait.
            if(stable>=1&&signature.isNotEmpty()&&!canForward&&!loading){delay(650);return@repeat}
            val moved=list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);delay(650)
            if(!moved||dailyPositionSignature()==signature){val(w,h)=screen();swipeListWithFallback(w,h,false)}
        }
        error("filtered_scan_budget_exhausted_"+cat)
    }
    /** Compatibility for the existing debug category probe; shares the complete discovery implementation. */
    suspend fun nextFilteredChallenge(cat:Cat,maxMeters:Int,processed:Set<String>):ChallengeCard? =
        scanFilteredChallenges(cat,maxMeters).firstOrNull{it.key !in processed}

    // ------------------------------------------------------------ H14 R4e 接限定任务 (only when the user ticked it)

    /** Set when anything but ANA's own page shows up around a limited join; the limited step then stops. */
    @Volatile var limitedAbort=false;private set
    /** The last [scanLimitedCards] reached the end of the list. */
    @Volatile var limitedScanComplete=false;private set
    private fun cardPeriod(title:AccessibilityNodeInfo)=nativeCardFields(title).singleOrNull{it.viewIdResourceName=="$pkg:id/text_period"}?.let{ui.label(it)}
    /** Every card on the prepared category page with its own native period text. Read-only. */
    suspend fun scanLimitedCards(cat:Cat,strict:Boolean=false):List<LimitedListCard> {
        limitedScanComplete=false
        // Codex review B8 (4): [strict] (tomorrow's reservation) never returns a partial read as the page's list: a lost list
        // node, a stuck position that could still scroll, or the screen budget used up is a failed scan, not "these cards".
        fun partial(why:String):List<LimitedListCard> {check(!strict){"tomorrow_list_scan_incomplete_"+why};return emptyList()}
        check(activeFilteredCategory==cat&&ensureListPage()){"limited_category_context_lost"}
        continueInCategory=null
        check(scrollToTop()){"limited_top_not_verified"}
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
            if(stable>=3&&!canForward){limitedScanComplete=true;return found.values.toList()}
            if(stable>=5)return partial("stuck_with_scroll_left").ifEmpty{found.values.toList()}
            if((strict||stable>=1)&&!canForward&&found.isNotEmpty()&&signature.isNotEmpty()&&
                ui.activeNodes(pkg=pkg,foregroundOnly=true).none{it.isVisibleToUser&&it.className?.toString()=="android.widget.ProgressBar"}){
                delay(650)
                return@repeat
            }
            val moved=list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);delay(650)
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
    suspend fun openLimitedCard(card:LimitedListCard):Boolean {
        if(activeFilteredCategory!=card.page||!ensureListPage())return false
        // The cards are taken in list order, so the next one is here or just below; the top is only the fallback.
        val here=if(continueInCategory==card.page)findLimitedCard(card,8) else null
        if(here!=null)Logger.i("CHAL","open from current position category=${card.page} title=${card.title} ok=$here")
        else if(!scrollToTop())return false else delay(1200)
        val opened=here?:(findLimitedCard(card,40)==true)
        continueInCategory=card.page.takeIf{opened}
        return opened
    }
    /** null: the card is not within [screens] screens of here. false: it was seen but must not or did not open. */
    private suspend fun findLimitedCard(card:LimitedListCard,screens:Int):Boolean? {
        val(w,h)=screen()
        repeat(screens){
            if(stop||limitedAbort)return false
            ui.refreshCache()
            val hits=ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{it.isVisibleToUser&&it.isEnabled&&it.viewIdResourceName=="$pkg:id/text_name"&&
                ui.label(it).trim()==card.title.trim()&&cardPeriod(it)==card.deadline}
            if(hits.size>1){Logger.w("LIMITED","open_refused identical_cards=${hits.size}");return false}
            val n=hits.singleOrNull()
            if(n!=null){
                val r=Rect();n.getBoundsInScreen(r)
                if(r.width()>0&&r.centerY() in 300..(h*0.74).toInt()){
                    if(!ui.tap(r.centerX(),r.centerY()))return false
                    repeat(20){delay(400);val d=limitedSheetNodes();if(d.any{it.viewIdResourceName=="$pkg:id/text_name"&&ui.label(it).trim()==card.title.trim()})return true}
                    return false
                }
                ui.swipe((w*0.97).toInt(),(h*0.70).toInt(),(w*0.97).toInt(),(h*0.52).toInt(),400);delay(900);return@repeat
            }
            val list=ui.activeNodes(pkg=pkg,foregroundOnly=true).firstOrNull{it.isVisibleToUser&&it.viewIdResourceName=="$pkg:id/list"}?:return null
            val signature=dailyPositionSignature()
            if(!list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD))swipeListWithFallback(w,h,false)
            delay(650);if(dailyPositionSignature()==signature)return null
        }
        return null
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
    /** Exactly one visible, enabled, clickable video join key, and no 「予約」 suffix (never a reserve). 12/29 user: also next to the plain join. */
    private fun limitedVideoJoinKey(sheet:List<AccessibilityNodeInfo>):AccessibilityNodeInfo? {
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
    val limitedJoinMission:Long? get()=limitedVideoMission
    /** ANA was restarted and shows its own page again: the video that never came back is gone. */
    fun limitedVideoRecovered(){limitedAbort=false}
    suspend fun tapLimitedVideoJoin():VideoJoinTap {
        limitedVideoMission=null
        val before=limitedSheetNodes()
        val title=before.singleOrNull{it.viewIdResourceName=="$pkg:id/text_name"}?.let{ui.label(it)}?:return VideoJoinTap.NOT_SENT
        val window=ui.root()?.windowId?:return VideoJoinTap.NOT_SENT
        val identity=ui.officialChallengeIdentity()
        val after=limitedSheetNodes()
        if(ui.root()?.windowId!=window||after.singleOrNull{it.viewIdResourceName=="$pkg:id/text_name"}?.let{ui.label(it)}!=title)
            return VideoJoinTap.NOT_SENT
        val key=limitedVideoJoinKey(after)?:return VideoJoinTap.NOT_SENT
        val r=Rect();key.getBoundsInScreen(r);if(r.width()<=0||r.height()<=0)return VideoJoinTap.NOT_SENT
        limitedVideoMission=identity?.takeIf{it.participationId==null&&it.boostCount==null}?.missionId
        return watchLimitedVideo(r,"limited_video_join"){TokyoDate.of()==scanDate}.also{if(it==VideoJoinTap.STUCK)limitedAbort=true}
    }
    /** 12/29 user: one Boost video from ANA's open dialog. What it earned is read from ANA's own count afterwards. */
    suspend fun watchLimitedBoost(next:Int,mayTap:()->Boolean):VideoJoinTap {
        delay(2500) // Let the SDK replenish, as before every travel Boost.
        ui.refreshCache()
        val window=ui.root()?.windowId?:return VideoJoinTap.NOT_SENT
        val shown=ui.foregroundNodes().filter{it.windowId==window&&it.isVisibleToUser}
        if(stop||ui.currentPackage()!=pkg||ChallengeSignals.nextBoost(shown.map{ui.label(it)})!=next)return VideoJoinTap.NOT_SENT
        val key=shown.singleOrNull{it.isEnabled&&ui.label(it).contains("動画を見て報酬をブースト")}?:return VideoJoinTap.NOT_SENT
        val r=Rect();key.getBoundsInScreen(r);if(r.width()<=0||r.height()<=0)return VideoJoinTap.NOT_SENT
        return watchLimitedVideo(r,"limited_boost_$next",mayTap)
    }
    /** ANA's Boost dialog left by its own bottom button; three tries, true only once the dialog is gone. */
    suspend fun leaveLimitedBoost(max:Boolean,mayTap:()->Boolean):Boolean {
        for(attempt in 1..MaxBoostDialogPolicy.MAX_ATTEMPTS){
            ui.refreshCache()
            val window=ui.root()?.windowId
            val shown=ui.foregroundNodes().filter{it.windowId==window&&it.isVisibleToUser};val labels=shown.map{ui.label(it)}
            if(stop||!mayTap()||ui.currentPackage()!=pkg)return false
            if(shown.none{it.viewIdResourceName=="$pkg:id/title_count"})return attempt>1
            if(max!=MaxBoostDialogPolicy.hasCopy(labels)||shown.none{it.viewIdResourceName=="$pkg:id/button_no_text"&&
                    ui.label(it) in (if(max)setOf("OK") else setOf("ブーストをやめる","ブーストしない"))})return false
            val button=shown.singleOrNull{it.viewIdResourceName=="$pkg:id/button_no"&&it.isEnabled}?:return false
            val r=Rect();button.getBoundsInScreen(r)
            if(attempt==1&&button.isClickable)ui.clickSemanticSent(button){!stop&&ui.root()?.windowId==window} else ui.tap(r.centerX(),r.centerY())
            repeat(6){delay(500);ui.refreshCache();if(ui.currentPackage()==pkg&&ui.foregroundNodes().none{it.isVisibleToUser&&it.viewIdResourceName=="$pkg:id/title_count"}){
                Logger.i("LIMITED","limited_boost_dialog_left max=$max attempt=$attempt");return true}}
        }
        Logger.w("LIMITED","limited_boost_dialog_still_open max=$max");return false
    }
    private suspend fun watchLimitedVideo(r:Rect,tag:String,mayTap:()->Boolean):VideoJoinTap {
        dumpUi(tag+"_before")
        if(stop||!mayTap())return VideoJoinTap.NOT_SENT
        // Codex B18b gate (2): a false return may still have reached ANA (completion callback timed out): once the tap is
        // attempted it counts as sent; only the join check below decides, and an unproven one is never replayed.
        val sent=ui.tap(r.centerX(),r.centerY())
        Logger.i("LIMITED","$tag tap attempted sent=$sent bounds=$r")
        delay(3000)
        val close=AdUiClose(svc);close.beginFlow()
        val until=SystemClock.elapsedRealtime()+180_000L;var left=false
        while(SystemClock.elapsedRealtime()<until){
            // Codex B18 gate (2): once the tap went out, nothing here is "not sent" any more (never replayed).
            if(stop||!AutoAccessibilityService.isConnected())return VideoJoinTap.STUCK
            close.restoreAdAfterStore();ui.refreshCache()
            val inAd=ui.currentPackage()!=pkg||close.isRecoverableSurface()||AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)
            if(inAd)left=true
            if(!inAd){
                if(left){delay(1500);dumpUi(tag+"_after");Logger.i("LIMITED","$tag returned");return VideoJoinTap.RETURNED}
                // ANA still in front 60 s after the tap and no video seen: the join check decides (an unproven join is never replayed).
                if(SystemClock.elapsedRealtime()>until-120_000L){Logger.w("LIMITED","$tag never_started");dumpUi(tag+"_never_started");return VideoJoinTap.RETURNED}
                delay(1000);continue
            }
            close.watchTurn()
        }
        Logger.w("LIMITED","$tag not_closed_in_180s")
        return VideoJoinTap.STUCK
    }
    /** ANA's ordinary join only; the video-boost join is never touched here. */
    suspend fun tapLimitedPlainJoin():Boolean {
        val join=limitedSheetNodes().filter{it.viewIdResourceName=="$pkg:id/button_join"}.singleOrNull()?.takeIf{it.isClickable&&it.isEnabled}?:return false
        val r=Rect();join.getBoundsInScreen(r);if(r.width()<=0||r.height()<=0)return false
        val sent=ui.tap(r.centerX(),r.centerY());Logger.i("LIMITED","plain_join_tap sent=$sent bounds=$r");return sent
    }
    suspend fun limitedJoinObserved(card:LimitedListCard):Boolean {
        repeat(20){
            delay(500);ui.refreshCache()
            if(ui.currentPackage()!=pkg||AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)){
                limitedAbort=true;Logger.w("LIMITED","unexpected_surface_after_plain_join activity=${AutoAccessibilityService.foregroundActivity.take(80)} stop_limited_step");return false}
            if(ui.activeLabels(pkg=pkg).any{it.contains("チャレンジをはじめました")})return true
            if(limitedSheetNodes().any{it.viewIdResourceName=="$pkg:id/text_attended"})return true
        }
        return false
    }
    suspend fun closeLimitedDetail(){
        if(limitedAbort||ui.currentPackage()!=pkg||AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))return
        val close=limitedSheetNodes().firstOrNull{it.viewIdResourceName=="$pkg:id/close"&&it.isClickable}
        if(close!=null){val r=Rect();close.getBoundsInScreen(r);ui.tap(r.centerX(),r.centerY())}
        else if(limitedSheetNodes().isNotEmpty())ui.back() else return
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
    private suspend fun tapLabel(match:(String)->Boolean):Boolean {
        ui.refreshCache()
        val n=ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{it.isVisibleToUser&&match(Dist.normalize(ui.label(it)).trim())}.singleOrNull()?:return false
        val r=Rect();n.getBoundsInScreen(r);if(r.width()<=0||r.height()<=0)return false
        // ANA's buttons report ACTION_CLICK success without acting on some pages; tap the observed bounds.
        return ui.tap(r.centerX(),r.centerY())
    }
    /**
     * 解除する → ANA's 「ロックを解除しますか？」 → 「動画を見てロックを解除」 → the video → back on ANA. [beforeTap] is called right
     * before the video button is touched (it persists the dispatch); nothing is retried here and nothing is replayed.
     */
    suspend fun tomorrowUnlock(beforeTap:()->Boolean):UnlockTap {
        // 12/06 20:25 real run (B18e): the card scan leaves the list at its bottom, the lock bar sits at the top, so every
        // locked page read "not locked" here and no unlock was tried. Back to the top before reading the lock again.
        if(!scrollToTop())Logger.w("TOMORROW","unlock_list_top_not_verified")
        delay(700)
        val lockedNow=tomorrowLocked()
        if(lockedNow!=true){Logger.w("TOMORROW","unlock_lock_not_seen locked=$lockedNow");return UnlockTap.NOT_OFFERED}
        if(!tapLabel{it=="解除する"}){Logger.w("TOMORROW","unlock_button_not_tapped");return UnlockTap.NOT_OFFERED}
        var dialog=false
        repeat(16){if(!dialog){delay(500);ui.refreshCache();dialog=TomorrowReservePolicy.unlockDialog(anaLabels())}}
        if(!dialog){Logger.w("TOMORROW","unlock_dialog_not_seen");return UnlockTap.NOT_OFFERED}
        if(!beforeTap()){tapLabel{it=="今はしない"};delay(800);return UnlockTap.REFUSED_BEFORE_TAP}
        if(!tapLabel{it.contains("動画を見てロックを解除")}){Logger.w("TOMORROW","unlock_video_tap_not_sent");return UnlockTap.NOT_DISPATCHED}
        Logger.i("TOMORROW","unlock_video_tap_sent")
        delay(3000)
        val close=AdUiClose(svc);close.beginFlow()
        val until=SystemClock.elapsedRealtime()+180_000L;var left=false
        while(SystemClock.elapsedRealtime()<until){
            if(stop||!AutoAccessibilityService.isConnected())return if(left)UnlockTap.STUCK else UnlockTap.NOT_DISPATCHED
            close.restoreAdAfterStore();ui.refreshCache()
            val inAd=ui.currentPackage()!=pkg||close.isRecoverableSurface()||AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)
            if(inAd)left=true
            if(!inAd){
                // Back on ANA's own list (or its unlock dialog never turned into a video).
                if(left&&dateLabel()!=null)return UnlockTap.RETURNED
                if(!left&&SystemClock.elapsedRealtime()>until-150_000L&&TomorrowReservePolicy.unlockDialog(anaLabels())){
                    Logger.w("TOMORROW","unlock_video_never_started");tapLabel{it=="今はしない"};return UnlockTap.NOT_DISPATCHED}
                delay(1000);continue
            }
            // R5b review: never keep watching past the pass's own window, and no canvas probe touch on the unlock video.
            close.watchTurn(mayResume=ReserveDay.active?.let{ReserveDay.live(it.target)}!=false)
        }
        Logger.w("TOMORROW","unlock_video_not_closed_in_180s")
        return if(left)UnlockTap.STUCK else UnlockTap.NOT_DISPATCHED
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
    suspend fun prepareTomorrowCategory(cat:Cat)=prepareFilteredCategory(cat,allowLoginSubmission=false,dayOffset=1)&&dateLabel()=="明日"
    suspend fun scanTomorrowCards(cat:Cat):List<TomorrowCard> = scanLimitedCards(cat,strict=true).map{TomorrowCard(cat,it.title,it.deadline)}
    suspend fun openTomorrowCard(card:TomorrowCard)=openLimitedCard(LimitedListCard(card.page,card.title,card.period))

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


    private fun observeDetail(
        target: ChallengeCard? = null,
        visual: DetailVisual = DetailVisual(),
        elapsedMs: Long = 0
    ): DetailObservation {
        return detailEvaluator.evaluate(ui.detailWindows(), target, visual, elapsedMs)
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
            if(!StartupFlow(svc).prepare("HOME_RECOVERY",launch=false,allowLoginSubmission=false).ok)return false
            return ensureChallengeTab()&&hasJoinableTab()
        }
        return false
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
        var after: String
        // At the list's own top only a collapsed header can still move, and only the centre swipe opens it.
        if (!towardTop || nativeListAtTop() != true) {
            if (towardTop) {
                ui.swipe(xr, (h * 0.34).toInt(), xr, (h * 0.78).toInt(), 300)
            } else {
                ui.swipe(xr, (h * 0.72).toInt(), xr, (h * 0.44).toInt(), 320)
            }
            delay(520)
            after = ui.activeLabels(pkg = pkg).joinToString("|")
            if (after.isNotEmpty() && after != before) return true
        }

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
    private suspend fun scrollToTop(confirm:Boolean=false): Boolean {
        // 12/17: the list says it is at its top and the category row stands where a confirmed top left it: nothing to swipe.
        // [confirm]: right after a category tap the list is still changing; the swipe check also gives it that time.
        fun rowTop():Pair<String,Int>?{val day=dateControls().singleOrNull()?.let{ui.label(it)}?:return null
            return day to topOf(categoryRow()?:return null)}
        if(!confirm&&nativeListAtTop()==true&&rowTop()?.let{(day,y)->confirmedTop[day]==y}==true)return true
        val t0 = System.currentTimeMillis()
        val nativeTop = nativeListAtTop()
        var swipes = 0
        // 12/17: 82 cards took up to 31 swipes (74 s). The list pages itself up; the swipes below only confirm the top.
        var pages = 0
        while (pages < 150 && !stop) {
            ui.refreshCache()
            val list = ui.activeNodes(pkg = pkg, foregroundOnly = true).firstOrNull { it.isVisibleToUser && it.viewIdResourceName == "$pkg:id/list" } ?: break
            if (list.actionList.none { it.id == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD } ||
                !list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) break
            pages++; delay(300)
        }
        val ok = run {
            val (w, h) = screen()
            var prev = ""
            var sameStreak = 0
            // 挑战列表很长（实测 40+ 屏），16 次上滑远不够回到顶部
            repeat(120) {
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
        if(ok&&nativeListAtTop()==true)rowTop()?.let{(day,y)->confirmedTop[day]=y}
        Logger.i("TOPSHADOW", "nativeTop=$nativeTop pages=$pages swipes=$swipes ok=$ok ms=${System.currentTimeMillis() - t0}")
        return ok
    }
    private val confirmedTop=mutableMapOf<String,Int>()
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
    private fun sameCardTitle(n: AccessibilityNodeInfo, label: String, title: String, meters: Int, cat: Cat): Boolean =
        ListCardMatch.opens(label, title, meters, cat, false, scanDate) {
            nativeCardFields(n).singleOrNull { it.viewIdResourceName == "$pkg:id/text_period" }?.let { ui.label(it) }
        }
    private suspend fun openCardFromTop(cat: Cat, meters: Int, title: String, resetToTop: Boolean = true): Boolean {
        val (w, h) = screen()
        lastOpenError = "card_open_failed"
        lastDetailObservation = null
        if (!ensureListPage()) return false
        if (activeFilteredCategory != cat) return false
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
                sameCardTitle(n, l, title, meters, cat)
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
                            sameCardTitle(n, l, title, meters, cat)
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
                            n.isVisibleToUser && n.isEnabled && l.isNotEmpty() && sameCardTitle(n, l, title, meters, cat)
                        }
                        if(fresh==null)return@repeat
                        if(!DailyCardDeadline.matches(nativeCardFields(fresh).singleOrNull{it.viewIdResourceName=="$pkg:id/text_period"}?.let{ui.label(it)},scanDate))return false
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
                        val semantic = ui.clickSemantic(fresh)
                        val dispatched = semantic || ui.tap(r.centerX(), r.centerY())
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


}
