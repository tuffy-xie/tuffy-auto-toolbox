package com.anapocket.auto

/** Shared observed-node close driver; daily ads and challenge ads retain separate ledgers. */
class AdUiClose(private val svc: AutoAccessibilityService) {
    private var callerInputAllowed:(()->Boolean)?=null
    private fun nativeRewardRetained()=RewardClaimPolicy.nativeRetained(svc,
        ReserveDay.active?.runDay?:AutoAccessibilityService.activeRoutineDay()?:TokyoDate.of())
    private val ui = Ui(svc).also{it.existingInputFence={callerInputAllowed?.invoke()!=false&&!nativeRewardRetained()}}
    internal fun existingInputFence(allowed:()->Boolean){callerInputAllowed=allowed}
    private val pkg = "us.ana_pocket.ANAPocket"
    private fun closeNode() = ui.foregroundNodes().firstOrNull {
        it.isVisibleToUser && it.isEnabled && AdSignals.closeLabel(ui.label(it))
    }
    var observedStoreOverlay = false
    var observedTapOnly = false
    var verifiedFyberCorner:AdCloseControl?=null
        private set
    private var seenStoreSheet = false
    private var storeBacks = 0
    private var playbackContinueRequests=0
    private var pangleReplay = PangleStoreReplayPolicy()
    private var chromeReturn=PangleChromeReturnPolicy()
    private var googlePageReturn=GoogleAdPageReturnPolicy()
    private var flowOwner:UiOwnership.Token?=null
    private var flowRun=""
    private var flowDate=""
    private data class MBridgeSemanticClose(val node:android.view.accessibility.AccessibilityNodeInfo,
        val window:Int,val generation:Long,val risk:Long,val document:android.view.accessibility.AccessibilityNodeInfo,
        val documentBounds:android.graphics.Rect)
    private var observedMBridgeSemanticClose:MBridgeSemanticClose?=null
    private var commonMBridgeSeen=false
    private var commonMBridgeEdge=MBridgePlaybackPolicy.EndCardAction()
    private data class NativeSemanticClose(val family:NativeOwnedAdClose.Family,val node:android.view.accessibility.AccessibilityNodeInfo,
        val stamp:StalledAdRestart.WatchSdk,val control:AdCloseControl)
    private var observedNativeSemanticClose:NativeSemanticClose?=null
    private val nativeCloseEdges=mutableMapOf<NativeOwnedAdClose.Family,MBridgePlaybackPolicy.EndCardAction>()
    private var nativeSemanticSeen=false
    internal fun sharedEndCardOwnsWatch()=commonMBridgeOwnsWatch()||nativeSemanticSeen
    internal fun nativeCertifiedSubtypeVisible()=nativeSubtypeCandidate(ui.foregroundNodes())
    val returnedViaPangleLauncher: Boolean get() = pangleReplay.returnedViaLauncher
    private var opaqueSince = 0L
    private var revealCount = 0
    private var lastReveal = -100_000L
    private var lastVisualRequestAt = 0L
    private var canvasControlBounds: android.graphics.Rect? = null
    private var canvasControlAt = 0L
    private var canvasControlProof = ""
    private var stallSample:Triple<Long,IntArray,Int>?=null
    private var scrollToCloseSwipes=0
    private var unityStoreSkips=0
    private var unityStoreSeenAt=0L
    private var unityStoreCandidate:AdCloseControl?=null
    private var rightStoreAdvance:AdCloseControl?=null
    private var rightStoreSent:AdCloseControl?=null
    private var rightStoreSheetSeen=false
    private var rightStoreEndCross:AdCloseControl?=null
    val observedUnityRightStoreAdvance:Boolean get()=rightStoreAdvance!=null
    val observedUnityRightEndCross:Boolean get()=rightStoreEndCross!=null
    var observedUnityRightPlayable=false
        private set

    private fun ownedUnityWindow():Int? {
        val token=flowOwner ?: return null
        val activity=AutoAccessibilityService.foregroundActivity
        if(activity!=UnityClosePolicy.ACTIVITY || ui.currentPackage()!=pkg ||
            !AutoAccessibilityService.isRunning || AutoAccessibilityService.stopRequested ||
            AutoAccessibilityService.currentRunId!=flowRun || TokyoDate.of()!=flowDate ||
            token.app!="ANA" || token.run!=flowRun || AccountSafetyStore.pending(svc)!=null ||
            !CheckinRuntime.ownership.valid(token,android.os.SystemClock.elapsedRealtime()))return null
        val root=ui.root() ?: return null
        if(root.packageName?.toString()!=pkg ||
            svc.windows.none{it.id==root.windowId&&it.isActive&&it.isFocused})return null
        return root.windowId
    }

    private fun rightPlayableNode(skips:Int):android.view.accessibility.AccessibilityNodeInfo? {
        val window=ownedUnityWindow() ?: return null
        val nodes=ui.foregroundNodes().filter{it.windowId==window&&it.isVisibleToUser}
        val mahjong=nodes.count{it.viewIdResourceName=="btitle"&&ui.label(it)=="🧠 记忆力测试"}==1 &&
            nodes.count{it.viewIdResourceName=="ctaBtn"&&ui.label(it)=="下载"}==1
        val bingo=nodes.count{it.viewIdResourceName=="Cocos2dGameContainer"&&it.className?.toString()=="android.view.View"}==1 &&
            nodes.count{it.viewIdResourceName=="GameCanvas"&&it.className?.toString()=="android.widget.Image"}==1
        val frameVerified=(mahjong||bingo)&&nodes.count{it.isClickable&&ui.label(it)=="Privacy"}==1 &&
            nodes.none{AdSignals.closeLabel(ui.label(it)) || ui.label(it).startsWith("Skip ")}
        val m=svc.resources.displayMetrics
        return nodes.singleOrNull{node->
            val bounds=android.graphics.Rect();node.getBoundsInScreen(bounds)
            node.isEnabled && node.viewIdResourceName==null &&
                UnityClosePolicy.rightPlayableStore(AutoAccessibilityService.foregroundActivity,node.className?.toString().orEmpty(),
                ui.label(node),node.isClickable,frameVerified,bounds.left,bounds.top,bounds.width(),bounds.height(),
                m.widthPixels,m.heightPixels,skips)
        }
    }

    private fun controlOf(node:android.view.accessibility.AccessibilityNodeInfo):AdCloseControl {
        val bounds=android.graphics.Rect();node.getBoundsInScreen(bounds)
        return AdCloseControl(node.windowId,bounds.left,bounds.top,bounds.right,bounds.bottom)
    }

    private suspend fun verifyRightStoreEndCross():AdCloseControl? {
        val sent=rightStoreSent ?: return null
        if(!rightStoreSheetSeen||ownedUnityWindow()!=sent.window)return null
        // The independently verified grey X only appeared there after closing the Play sheet.
        val proof=ui.inspectBitmap { bmp ->
            val left=bmp.width*644/720;val right=bmp.width*678/720
            val top=bmp.height*109/1650;val bottom=bmp.height*143/1650
            val width=right-left;val height=bottom-top
            if(width<12||height<12)return@inspectBitmap null
            val pixels=IntArray(width*height)
            bmp.getPixels(pixels,0,width,left,top,width,height)
            if(UnityClosePolicy.rightPlayableEndCross(width,height,pixels))
                AdCloseControl(sent.window,left,top,right,bottom) else null
        }
        return proof?.takeIf{ownedUnityWindow()==sent.window}
    }

    /** These gestures advance or close the same ad. Only ANA's subsequent receipt can confirm the viewing. */
    suspend fun dispatchUnityRightStoreAction(node:android.view.accessibility.AccessibilityNodeInfo):Boolean? {
        val end=rightStoreEndCross
        if(end!=null){
            if(verifyRightStoreEndCross()!=end)return false
            val sent=ui.tapSent((end.left+end.right)/2,(end.top+end.bottom)/2){ownedUnityWindow()==end.window}
            rightStoreEndCross=null
            // A reported gesture still needs a visible return. The existing close budget bounds any later attempt.
            Logger.i("ADCLOSE","run=$flowRun sdk=unity right_playable_end_cross_dispatched=$sent")
            return sent
        }
        val expected=rightStoreAdvance ?: return null
        if(controlOf(node)!=expected)return false
        val sent=ui.tapSent((expected.left+expected.right)/2,(expected.top+expected.bottom)/2){
            val fresh=rightPlayableNode(0)
            fresh!=null&&controlOf(fresh)==expected
        }
        rightStoreAdvance=null
        if(sent)rightStoreSent=expected
        Logger.i("ADCLOSE","run=$flowRun sdk=unity right_playable_store_advance_dispatched=$sent")
        return sent
    }

    /** Last resort on a Unity playable with no close. */
    private fun unityStoreSkip(allowUnityRightPlayableAdvance:Boolean):android.view.accessibility.AccessibilityNodeInfo? {
        if(ui.currentPackage()!=pkg||AutoAccessibilityService.stopRequested)return null
        val m=svc.resources.displayMetrics
        val right=if(allowUnityRightPlayableAdvance)rightPlayableNode(unityStoreSkips) else null
        if(right!=null)observedUnityRightPlayable=true
        val hit=right ?: ui.foregroundNodes().filter{n->val r=android.graphics.Rect();n.getBoundsInScreen(r)
            n.isVisibleToUser&&n.isEnabled&&UnityClosePolicy.storeSkip(AutoAccessibilityService.foregroundActivity,n.className?.toString().orEmpty(),
                ui.label(n),n.isClickable,r.left,r.top,r.width(),r.height(),m.widthPixels,m.heightPixels,unityStoreSkips)}.singleOrNull()
            ?:run{unityStoreSeenAt=0L;unityStoreCandidate=null;return null}
        val control=controlOf(hit)
        val now=android.os.SystemClock.elapsedRealtime()
        if(unityStoreSeenAt==0L||unityStoreCandidate!=control){unityStoreSeenAt=now;unityStoreCandidate=control}
        // The playable keeps counting while it is shown; the control is pressed only after it stood alone for a while.
        if(!UnityClosePolicy.storeSkipDue(now-unityStoreSeenAt))return null
        unityStoreSeenAt=0L;unityStoreSkips++;observedTapOnly=true;observedAdvanceControl=true
        if(right!=null)rightStoreAdvance=control
        Logger.i("ADCLOSE","sdk=unity storeSkipToClose request=$unityStoreSkips right_playable="+(right!=null))
        return hit
    }
    val recentlyRevealed: Boolean get() = android.os.SystemClock.elapsedRealtime() - lastReveal < 5000L
    fun beginFlow(knownStoreSheet: Boolean = false) {
        seenStoreSheet = knownStoreSheet; storeBacks = 0; opaqueSince = 0; revealCount = 0; playbackContinueRequests=0
        pangleReplay = PangleStoreReplayPolicy()
        chromeReturn=PangleChromeReturnPolicy();googlePageReturn=GoogleAdPageReturnPolicy();flowOwner=CheckinRuntime.ownership.owner()
        flowRun=AutoAccessibilityService.currentRunId;flowDate=TokyoDate.of()
        lastReveal = -100_000L; canvasControlBounds = null; canvasControlProof = "";stallSample=null;scrollToCloseSwipes=0;unityStoreSkips=0;unityStoreSeenAt=0L
        unityStoreCandidate=null;rightStoreAdvance=null;rightStoreSent=null;rightStoreSheetSeen=false;rightStoreEndCross=null
        observedUnityRightPlayable=false
        commonMBridgeSeen=false;observedMBridgeSemanticClose=null;commonMBridgeEdge=MBridgePlaybackPolicy.EndCardAction()
        observedNativeSemanticClose=null;nativeCloseEdges.clear();nativeSemanticSeen=false
    }
    fun releaseVisualCache(){canvasControlBounds=null;flowOwner=null;stallSample=null;observedMBridgeSemanticClose=null;observedNativeSemanticClose=null}
    /** Called only after the existing segment timeout; normal identification never calls this. */
    suspend fun stallProgressKey(forceFresh:Boolean=false,exactMBridgeEndCard:Boolean=false):String? {
        fun unavailable(reason:String):String? {Logger.w("ADSTALL","run="+AutoAccessibilityService.currentRunId+" probe_unavailable="+reason+"; original UNKNOWN kept");return null}
        ui.refreshCache()
        val foreground=ui.currentPackage();val activity=AutoAccessibilityService.foregroundActivity
        val locked=(svc.getSystemService(android.content.Context.KEYGUARD_SERVICE) as android.app.KeyguardManager).isKeyguardLocked
        val capturable=DiagnosticPrivacy.canCapture(foreground,locked)
        val ids=if(foreground==pkg||capturable)ui.foregroundNodes().filter{it.isVisibleToUser}.mapNotNull{it.viewIdResourceName}.toSet() else emptySet()
        val bridge=if(exactMBridgeEndCard)readCommonMBridgeEndCard()?:return unavailable("exact_endcard_document_unproven") else null
        if(bridge!=null&&!capturable)return unavailable("exact_endcard_capture_unavailable")
        (if(bridge==null)OpaqueRecoveryPolicy.stallProbeFailure(android.os.Build.VERSION.SDK_INT,foreground,pkg,activity,ids)
            else if(android.os.Build.VERSION.SDK_INT<30)"sdk_below_30" else null)?.let{reason->
            return unavailable(reason+" "+OpaqueRecoveryPolicy.stallShape(foreground,capturable,activity,ids,
                svc.windows.map{it.type.toString()+":"+(if(it.isActive)"A" else "-")+(if(it.isFocused)"F" else "-")}))
        }
        val root=svc.rootInActiveWindow?:return unavailable("root_missing")
        if(root.packageName?.toString()!=pkg||svc.windows.none{it.id==root.windowId&&(it.isActive||it.isFocused)})return unavailable("window_owner_changed")
        val visible=ui.foregroundNodes().filter{it.isVisibleToUser&&it.windowId==root.windowId}
        val canvas=bridge?.document?:visible.singleOrNull{it.viewIdResourceName=="application-canvas"}
            ?:visible.singleOrNull{it.viewIdResourceName=="image"}
            ?:visible.singleOrNull{it.viewIdResourceName=="interactive-html-stage"}
            ?:visible.singleOrNull{it.viewIdResourceName=="pixiview"}?:return unavailable("canvas_missing_or_ambiguous")
        val area=android.graphics.Rect();canvas.getBoundsInScreen(area)
        if(bridge!=null&&(canvas.windowId!=bridge.window||bridge.documentBounds!=area||area.width()<32||area.height()<32))
            return unavailable("endcard_crop_unverified")
        val now=android.os.SystemClock.elapsedRealtime();val previous=stallSample
        if(forceFresh||previous==null||now-previous.first>=OpaqueRecoveryPolicy.STALL_SAMPLE_MS){
            kotlinx.coroutines.delay(OpaqueRecoveryPolicy.stallCaptureDelay(lastVisualRequestAt,now))
            if(bridge!=null&&readCommonMBridgeEndCard()!=bridge)return unavailable("endcard_changed_before_capture")
            lastVisualRequestAt=android.os.SystemClock.elapsedRealtime()
            val pixels=ui.inspectBitmap(onFailure={code->Logger.w("ADSTALL","run="+AutoAccessibilityService.currentRunId+" screenshot_error="+code+"; no restart proof")}) { bitmap->
                if(area.width()<16||area.height()<16||!android.graphics.Rect(0,0,bitmap.width,bitmap.height).contains(area))null
                else IntArray(256){i->bitmap.getPixel(area.left+(area.width()*(.1+.8*((i%16)+.5)/16)).toInt(),
                    area.top+(area.height()*(.1+.8*((i/16)+.5)/16)).toInt())}
            }?:return unavailable("bitmap_or_bounds_unavailable")
            if(bridge!=null&&readCommonMBridgeEndCard()!=bridge)return unavailable("endcard_changed_during_capture")
            val moved=previous!=null&&(if(bridge==null)OpaqueRecoveryPolicy.visualProgress(previous.second,pixels)
                else MBridgePlaybackPolicy.endCardMovement(previous.second,pixels))
            val sequence=(previous?.third?:0)+if(moved)1 else 0
            stallSample=Triple(android.os.SystemClock.elapsedRealtime(),pixels,sequence)
        }
        if(bridge!=null&&readCommonMBridgeEndCard()!=bridge)return unavailable("endcard_changed_after_capture")
        val semantic=visible.map{ui.label(it)}.filter{it.isNotBlank()}.take(12).joinToString("|"){it.take(160)}
        val source=if(bridge==null)"" else "mbridge_web_pixels:$area:"
        return "$source${root.windowId}:${AutoAccessibilityService.foregroundActivity}:${stallSample?.third}:$semantic"
    }
    /**
     * Fallback no-progress evidence when no canvas can be sampled: a digest of the ANA-process SDK window's visible
     * nodes (class, id, label, bounds). A countdown, part label or moving control changes it. Null when nothing
     * trustworthy is readable (other app in front, locked, empty tree). Only a digest is kept, never the labels.
     */
    fun stallTreeKey():String? {
        ui.refreshCache()
        if(ui.currentPackage()!=pkg)return null
        if((svc.getSystemService(android.content.Context.KEYGUARD_SERVICE) as android.app.KeyguardManager).isKeyguardLocked)return null
        val nodes=ui.foregroundNodes().filter{it.isVisibleToUser}
        if(nodes.isEmpty())return null
        val r=android.graphics.Rect()
        val text=nodes.joinToString("\n"){n->n.getBoundsInScreen(r);"${n.className}|${n.viewIdResourceName}|${ui.label(n).take(80)}|${r.left},${r.top},${r.right},${r.bottom}"}
        return "tree:"+OpaqueRecoveryPolicy.treeDigest(AutoAccessibilityService.foregroundActivity+"\n"+text)
    }
    /** Observation only. This must never authorize a reveal touch or a painted control tap. */
    fun isStallReviewSurface():Boolean {
        if(ui.currentPackage()!=pkg)return false
        val ids=ui.foregroundNodes().filter{it.isVisibleToUser}.mapNotNull{it.viewIdResourceName}.toSet()
        return OpaqueRecoveryPolicy.stallSurface(AutoAccessibilityService.foregroundActivity,ids)
    }
    fun isOpaquePlayable(): Boolean {
        if (ui.currentPackage() != pkg) return false
        val n = ui.foregroundNodes().filter { it.isVisibleToUser }
        return n.any { it.viewIdResourceName == "playable" } && n.any { it.viewIdResourceName == "application-canvas" }
    }
    /** Observation only: the corner-video playable that keeps animating (see [OpaqueRecoveryPolicy.animatedVideoPlayable]). */
    fun isAnimatedVideoPlayable(): Boolean {
        if (ui.currentPackage() != pkg) return false
        val n = ui.foregroundNodes().filter { it.isVisibleToUser }
        return OpaqueRecoveryPolicy.animatedVideoPlayable(n.mapNotNull { it.viewIdResourceName }.toSet(),
            n.filter { it.className?.toString() == "android.widget.Button" }.map { ui.label(it) })
    }
    /** One tap reveals hidden player controls. It never creates a completion/reward receipt. */
    suspend fun revealIfNeeded(): Boolean {
        if (AutoAccessibilityService.stopRequested || nativeRewardRetained()||!ownedFlow()||sharedEndCardOwnsWatch()||nativeCertifiedSubtypeVisible()||!isOpaquePlayable()||
            ui.foregroundNodes().filter{it.isVisibleToUser}.let{mbridgeWait(it,it.map{n->ui.label(n).trim()})}) return false
        val now = android.os.SystemClock.elapsedRealtime()
        if (opaqueSince == 0L) { opaqueSince = now; return false }
        if (!ControlRevealPolicy.canReveal(now - opaqueSince, revealCount, now - lastReveal, false)) return false
        val canvas=ui.foregroundNodes().singleOrNull{it.isVisibleToUser&&it.viewIdResourceName=="application-canvas"}?:return false
        val stamp=AutoAccessibilityService.foregroundStamp
        val gen=DetailEvents.generation();val risk=AccountSafetyStore.changeSerial
        val r=android.graphics.Rect().also{canvas.getBoundsInScreen(it)}
        if(stamp.second!=pkg||stamp.third!=canvas.windowId||!GridOriginalFront.clear(svc,canvas.windowId))return false
        if (r.width() < svc.resources.displayMetrics.widthPixels * .8 || r.height() < svc.resources.displayMetrics.heightPixels * .8) return false
        // A single touch in the actual player/canvas centre, away from the observed bottom install CTA.
        val x = r.centerX(); val y = r.centerY()
        if (ui.foregroundNodes().any {
            val b = android.graphics.Rect(); it.getBoundsInScreen(b)
            ControlRevealTarget.blocks(it.isVisibleToUser && it.isClickable, b.contains(x, y))
        }) return false
        revealCount++; lastReveal = now
        Logger.i("ADREVEAL", "single tap on observed canvas count=$revealCount bounds=$r point=$x,$y")
        val sent=ui.tapObserved(x,y){
            ui.refreshCache()
            val visible=ui.foregroundNodes().filter{it.isVisibleToUser&&it.windowId==canvas.windowId}
            ownedFlow()&&AutoAccessibilityService.foregroundStamp==stamp&&DetailEvents.generation()==gen&&
                AccountSafetyStore.changeSerial==risk&&GridOriginalFront.clear(svc,canvas.windowId)&&!nativeSubtypeCandidate(visible)&&
                !mbridgeWait(visible,visible.map{ui.label(it)})&&
                visible.singleOrNull{it.viewIdResourceName=="application-canvas"}==canvas&&
                android.graphics.Rect().also{canvas.getBoundsInScreen(it)}==r&&
                visible.none{n->ControlRevealTarget.blocks(n.isClickable,
                    android.graphics.Rect().also{n.getBoundsInScreen(it)}.contains(x,y))}
        }
        if(!sent.dispatched)return false
        kotlinx.coroutines.delay(120)
        Evidence.capture(svc,ui,"ad_${AutoAccessibilityService.currentRunId}_${lastReveal}_controls_reveal_${revealCount}.png")
        return true
    }
    /** A painted control uses its observed glyph bounds, never the entire canvas centre. */
    /** One live protected watch's actual close; both current and previously matched watches use this boundary. */
    internal fun sendProtectedAdAction(node:android.view.accessibility.AccessibilityNodeInfo,ui:Ui,
        owner:UiOwnership.Token,mayAct:()->Boolean,before:()->Unit={}):Boolean {
        if(!mayAct())return false
        return when(dispatchCommonMBridgeClose(node,mayAct,null,null,before)){
            MBridgePlaybackPolicy.CommonClose.NOT_THIS_TYPE->{
                val r=controlBounds(node)?:return false
                if(!node.refresh()||!node.isVisibleToUser||!node.isEnabled||!node.isClickable||controlBounds(node)!=r)return false
                ui.clickExactSemanticOwnedAtBoundary(node,owner,mayAct){allowed,emit->
                    if(!allowed())false else {before();emit()}
                }
            }
            MBridgePlaybackPolicy.CommonClose.SENT->true
            else->false
        }
    }
    fun controlBounds(node: android.view.accessibility.AccessibilityNodeInfo): android.graphics.Rect? {
        rightStoreEndCross?.let{
            if(ownedUnityWindow()!=it.window)return null
            return android.graphics.Rect(it.left,it.top,it.right,it.bottom)
        }
        canvasControlBounds?.let {
            if (android.os.SystemClock.elapsedRealtime() - canvasControlAt > 1500L || !isOpaquePlayable()) return null
            return android.graphics.Rect(it)
        }
        if (!node.refresh() || !node.isVisibleToUser || !node.isEnabled) return null
        val r = android.graphics.Rect(); node.getBoundsInScreen(r)
        return r.takeIf { it.width() > 0 && it.height() > 0 }
    }
    private suspend fun paintedCanvasControl(): android.view.accessibility.AccessibilityNodeInfo? {
        if (revealCount == 0 || !isOpaquePlayable()) return null
        val canvas = ui.foregroundNodes().firstOrNull { it.isVisibleToUser && it.isEnabled && it.viewIdResourceName == "application-canvas" } ?: return null
        val r = android.graphics.Rect(); canvas.getBoundsInScreen(r)
        lastVisualRequestAt=android.os.SystemClock.elapsedRealtime()
        val result = ui.inspectBitmap { bitmap ->
            val height = (r.height() * .22).toInt()
            if (r.left < 0 || r.top < 0 || r.width() <= 0 || height <= 0 || r.right > bitmap.width || r.top + height > bitmap.height) null else {
                val pixels = IntArray(r.width() * height)
                bitmap.getPixels(pixels, 0, r.width(), r.left, r.top, r.width(), height)
                CanvasAdControl.find(r.width(), height, pixels)
            }
        } ?: return null
        // Triangle/bar is also used by the observed Google Play promotion pill.
        // Geometry alone cannot authorize a skip tap.
        if (!CanvasControlPolicy.canTap(result.kind)) return null
        val b = result.bounds
        canvasControlBounds = android.graphics.Rect(r.left+b.left, r.top+b.top, r.left+b.right, r.top+b.bottom)
        canvasControlAt = lastVisualRequestAt
        observedTapOnly = true
        val proof = result.kind + ":" + canvasControlBounds
        if (proof != canvasControlProof) {
            canvasControlProof = proof
            Logger.i("ADCLOSE", "observedPaintedCanvasControl=" + result.kind + " bounds=" + canvasControlBounds)
            Evidence.capture(svc,ui,"ad_"+AutoAccessibilityService.currentRunId+"_"+canvasControlAt+"_painted_"+result.kind+".png")
        }
        return canvas
    }
    suspend fun restoreAdAfterStore() {
        if(nativeRewardRetained()||sharedEndCardOwnsWatch())return // a certified end-card can't drop to Store/Back when its exact control repaints
        ui.refreshCache()
        val now=android.os.SystemClock.elapsedRealtime()
        val token=flowOwner
        fun live()=token!=null&&token.app=="ANA"&&token.run==flowRun&&
            CheckinRuntime.ownership.valid(token,android.os.SystemClock.elapsedRealtime())&&
            AutoAccessibilityService.currentRunId==flowRun&&AutoAccessibilityService.isRunning&&
            !AutoAccessibilityService.stopRequested&&TokyoDate.of()==flowDate
        val activity=AutoAccessibilityService.foregroundActivity
        val nativePangle=ui.currentPackage()==pkg&&AdSdkWindows.contains(activity)&&
            activity.startsWith("com.bytedance.sdk.openadsdk.activity.")
        val chromePage=ui.currentPackage()=="com.android.chrome"&&
            activity=="org.chromium.chrome.browser.ChromeTabbedActivity"
        if(chromeReturn.shouldBack(now,nativePangle,chromePage,live())){
            Evidence.write(svc,"ad_"+flowRun+"_chrome_return_"+System.currentTimeMillis()+".txt",
                "Same observed Pangle ad -> ChromeTabbedActivity; one bounded Back. No new ad or reward inferred.")
            var returned=false
            if(token!=null)CheckinRuntime.ownership.action(token,android.os.SystemClock.elapsedRealtime(),false){
                if(live()&&ui.currentPackage()=="com.android.chrome"&&
                    AutoAccessibilityService.foregroundActivity=="org.chromium.chrome.browser.ChromeTabbedActivity")returned=ui.back()
            }
            Logger.i("ADBROWSER","bound Pangle Chrome return Back attempts=1 dispatched="+returned)
            kotlinx.coroutines.delay(900);ui.refreshCache();return
        }
        // H14 R4f: Google's own page reached from this ad flow (see GoogleAdPageReturnPolicy); bounded Back only.
        val googlePage=GoogleAdPageReturnPolicy.page(ui.currentPackage(),activity)
        if(googlePageReturn.shouldBack(now,!googlePage&&isRecoverableSurface(),googlePage,live())){
            Evidence.write(svc,"ad_"+flowRun+"_google_page_return_"+System.currentTimeMillis()+".txt",
                "Observed ad/store surface -> "+activity+"; one bounded Back ("+googlePageReturn.backs+"/"+GoogleAdPageReturnPolicy.MAX_BACKS+"). No reward inferred.")
            var returned=false
            if(token!=null)CheckinRuntime.ownership.action(token,android.os.SystemClock.elapsedRealtime(),false){
                if(live()&&GoogleAdPageReturnPolicy.page(ui.currentPackage(),AutoAccessibilityService.foregroundActivity))returned=ui.back()
            }
            Logger.i("ADGOOGLEPAGE","run="+flowRun+" Back from "+activity+" request="+googlePageReturn.backs+" dispatched="+returned)
            kotlinx.coroutines.delay(1200);ui.refreshCache();return
        }
        val l = ui.foregroundNodes().filter { it.isVisibleToUser }.map { ui.label(it) }
        if(PlayStoreReturnPolicy.mayBackFromIntro(ui.currentPackage(),l,seenStoreSheet,storeBacks)){
            Evidence.write(svc,"ad_"+AutoAccessibilityService.currentRunId+"_play_notification_intro_"+System.currentTimeMillis()+".txt","Observed Play notification introduction after this ad store sheet; normal Back only; no permission or install action.")
            storeBacks++
            Logger.i("ADSTORE","dismiss observed Play notification introduction with Back; bound sheet=true back="+storeBacks)
            ui.back();kotlinx.coroutines.delay(900);ui.refreshCache();return
        }
        val home = seenStoreSheet && !AdSignals.playSheet(ui.currentPackage(), l) && AdSignals.playHome(ui.currentPackage(), l)
        if (pangleReplay.shouldReturn(home)) {
            Evidence.write(svc, "ad_" + AutoAccessibilityService.currentRunId + "_pangle_store_replay.txt", pangleReplay.description())
            Evidence.capture(svc,ui,"ad_"+AutoAccessibilityService.currentRunId+"_pangle_store_replay.png")
            if (ui.launchApp(pkg)) {
                pangleReplay.markReturned()
                Logger.i("ADSTORE", "same Pangle document repeated after store return; launch ANA once, no receipt inferred")
                kotlinx.coroutines.delay(1800)
                return
            }
        }
        if (seenStoreSheet && storeBacks < 2 && !AdSignals.playSheet(ui.currentPackage(), l) && AdSignals.playHome(ui.currentPackage(), l)) {
            storeBacks++
            Logger.i("ADSTORE", "return from observed Play home after sheet dismissal back=$storeBacks")
            ui.back()
            kotlinx.coroutines.delay(900)
        }
    }
    private fun pangleSurface(): Boolean = ui.currentPackage() == pkg && (
        AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity) && AutoAccessibilityService.foregroundActivity.startsWith("com.bytedance.sdk.openadsdk.activity.") ||
        ui.foregroundNodes().any { it.isVisibleToUser && it.viewIdResourceName == "__root_view__" })
    private fun fyberSurface(): Boolean = ui.currentPackage() == pkg && ui.foregroundNodes().any {
        it.isVisibleToUser && (it.contentDescription?.toString() == "IAInterstitialView" || it.viewIdResourceName == "$pkg:id/ia_endcard_video_overlay")
    }
    private fun unitySurface(): Boolean = ui.currentPackage() == pkg && (
        AutoAccessibilityService.foregroundActivity == "com.unity3d.ads.adplayer.FullScreenWebViewDisplay" ||
        AdSignals.unityEndCard(ui.foregroundNodes().filter { it.isVisibleToUser && it.className?.toString() == "android.widget.Button" }.map { ui.label(it) }) ||
        UnityClosePolicy.privacyOverlay(ui.foregroundNodes().filter{it.isVisibleToUser}.map{ui.label(it)}))
    private fun mbridgeSurface(): Boolean = ui.currentPackage() == pkg && (
        AutoAccessibilityService.foregroundActivity.startsWith("com.mbridge.msdk.") ||
        ui.foregroundNodes().any { it.isVisibleToUser && it.viewIdResourceName?.startsWith("$pkg:id/mbridge_") == true })
    private fun ogurySurface():Boolean {val n=ui.foregroundNodes().filter{it.isVisibleToUser};return OguryClosePolicy.surface(ui.currentPackage(),AutoAccessibilityService.foregroundActivity,n.mapNotNull{it.viewIdResourceName}.toSet(),n.map{ui.label(it)})}
    private fun dialogNodes():List<Pair<android.view.accessibility.AccessibilityNodeInfo,DialogNode>> =
        ui.foregroundNodes().filter{it.isVisibleToUser}.map{n->val r=android.graphics.Rect();n.getBoundsInScreen(r)
            n to DialogNode(n.className?.toString().orEmpty(),n.viewIdResourceName,ui.label(n),n.isClickable,r.left,r.top,r.right,r.bottom)}
    private fun nativeDialogAdSurface():Boolean {
        if(ui.currentPackage()!=pkg||AutoAccessibilityService.foregroundActivity!=NativeDialogAdClosePolicy.ACTIVITY)return false
        val m=svc.resources.displayMetrics
        return NativeDialogAdClosePolicy.surface(ui.currentPackage(),AutoAccessibilityService.foregroundActivity,dialogNodes().map{it.second},m.widthPixels,m.heightPixels)
    }
    fun isNativeChallengeReceipt():Boolean {val n=ui.foregroundNodes().filter{it.isVisibleToUser};return NativeChallengeReceiptPolicy.panel(ui.currentPackage(),n.mapNotNull{it.viewIdResourceName}.toSet(),n.map{ui.label(it)})}
    fun isAdSurface(): Boolean = ui.currentPackage() == pkg && !isNativeChallengeReceipt() && (
        AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity) || ui.foregroundNodes().any{it.isVisibleToUser&&it.viewIdResourceName=="app-interstitial-slot"} || pangleSurface() || fyberSurface() || unitySurface() || mbridgeSurface() || ogurySurface() || isOpaquePlayable() || nativeDialogAdSurface())
    fun isRecoverableSurface(): Boolean = isAdSurface() || AdSignals.playSheet(ui.currentPackage(),
        ui.foregroundNodes().filter { it.isVisibleToUser }.map { ui.label(it) }) ||
        seenStoreSheet && (AdSignals.playHome(ui.currentPackage(), ui.foregroundNodes().map { ui.label(it) }) ||
            PlayStoreReturnPolicy.notificationIntro(ui.currentPackage(),ui.foregroundNodes().filter{it.isVisibleToUser}.map{ui.label(it)}))
    fun isNativePangleRender(): Boolean = pangleSurface() && ui.foregroundNodes().any {
        it.isVisibleToUser && it.className?.toString() == "android.view.ViewGroup" && ui.label(it) == "virtualNode"
    }
    var observedAdvanceControl=false
        private set
    private fun exactMBridgeWebCloseDocument(node:android.view.accessibility.AccessibilityNodeInfo,
        activity:String,root:android.view.accessibility.AccessibilityNodeInfo,
        visible:List<android.view.accessibility.AccessibilityNodeInfo>,labels:List<String>):android.view.accessibility.AccessibilityNodeInfo? {
        if(activity!=MBridgePlaybackPolicy.REWARDED_PLAYER||node.viewIdResourceName!=MBridgePlaybackPolicy.WEB_CLOSE_ID)return null
        // Unlike the outer creative, the two-WebView SDK template has the observed named native parents.
        val proof=MBridgePlaybackPolicy.protectedWebScope(node,visible,pkg,{it.parent},{it.viewIdResourceName},
            {it.className?.toString().orEmpty()},{it.windowId==root.windowId&&it.packageName?.toString()==pkg})?:return null
        val info=proof.info
        if(!info.isEnabled||!info.isClickable)return null
        val r=android.graphics.Rect();root.getBoundsInScreen(r)
        fun box(n:android.view.accessibility.AccessibilityNodeInfo):MBridgePlaybackPolicy.WebControlBox {
            val b=android.graphics.Rect();n.getBoundsInScreen(b)
            return MBridgePlaybackPolicy.WebControlBox(b.left-r.left,b.top-r.top,b.width(),b.height())
        }
        val headerOk=MBridgePlaybackPolicy.protectedWebHeader(box(node),box(info),r.width(),r.height(),
            svc.resources.displayMetrics.density,sameHeader=true)
        return proof.document.takeIf{MBridgePlaybackPolicy.protectedWebEndCard(activity,root.packageName?.toString()==pkg&&node.windowId==root.windowId,
            proof.templateIds,labels,node.viewIdResourceName,node.className?.toString().orEmpty(),
            ui.label(node),node.isEnabled,node.isClickable,node.actionList.any{it.id==android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK},
            headerOk)}
    }

    /** Terminal copy alone does not prove this renderer's playback finished. */
    internal fun dailyRendererSample(window:Int,activity:String):DailyAggregatePass.Renderer? {
        ui.refreshCache()
        val generation=DetailEvents.generation()
        if(activity!=MBridgePlaybackPolicy.REWARDED_PLAYER||AutoAccessibilityService.foregroundActivity!=activity||
            !GridOriginalFront.clear(svc,window))return null
        val nodes=ui.foregroundNodes().filter{it.isVisibleToUser&&it.windowId==window&&it.packageName?.toString()==pkg}
        val labels=nodes.map(ui::label)
        val ids=nodes.mapNotNull{it.viewIdResourceName}.toSet()
        if("$pkg:id/mbridge_reward_root_container" !in ids)return null
        val bad=labels.any{it.contains("Skip Ad",ignoreCase=true)}||observedStoreOverlay||
            MBridgePlaybackPolicy.potentialNativeWarning(pkg,activity,ids,labels)||UnityClosePolicy.privacyOverlay(labels)||
            ids.any{it in setOf("m-playable-skip","m-playable-close")}
        val n=MBridgePlaybackPolicy.remaining(labels)
        val terminal=!bad&&(n==null||n==0)&&
            (MBridgePlaybackPolicy.nativeEndCard(ids)||readCommonMBridgeEndCard()?.window==window)
        return DailyAggregatePass.Renderer(n,terminal,bad).takeIf{
            DetailEvents.generation()==generation&&GridOriginalFront.clear(svc,window)&&AutoAccessibilityService.foregroundActivity==activity
        }
    }

    /** Known web-close subtype in the exact reward activity; suspect twins or a malformed header are still owned
     * by this recognizer and cannot fall through to a geometry/Store/canvas/stall-Back retry. */
    internal fun commonMBridgeOwnsWatch():Boolean {
        if(!commonMBridgeSeen&&ui.currentPackage()==pkg){
            val ids=ui.foregroundNodes().filter{it.isVisibleToUser}.mapNotNull{it.viewIdResourceName}.toSet()
            commonMBridgeSeen=MBridgePlaybackPolicy.ownsBareWebSubtype(pkg,AutoAccessibilityService.foregroundActivity,ids)
        }
        return commonMBridgeSeen
    }

    private fun readCommonMBridgeEndCard():MBridgeSemanticClose? {
        ui.refreshCache()
        val activity=AutoAccessibilityService.foregroundActivity
        val generation=DetailEvents.generation()
        val risk=AccountSafetyStore.changeSerial
        val root=ui.root()?:return null
        if(activity!=MBridgePlaybackPolicy.REWARDED_PLAYER||!GridOriginalFront.clear(svc,root.windowId))return null
        val active=ui.foregroundNodes().filter{it.isVisibleToUser&&it.windowId==root.windowId}
        val labels=active.map{ui.label(it)}
        if(mbridgeWait(active,labels)||GoogleNativeClosePolicy.scrollToClose(activity,labels)||UnityClosePolicy.privacyOverlay(labels))return null
        val n=active.singleOrNull{it.viewIdResourceName==MBridgePlaybackPolicy.WEB_CLOSE_ID}?:return null
        val document=exactMBridgeWebCloseDocument(n,activity,root,active,labels)?:return null
        val documentBounds=android.graphics.Rect().also{document.getBoundsInScreen(it)}
        if(documentBounds.isEmpty)return null
        return MBridgeSemanticClose(n,root.windowId,generation,risk,document,documentBounds).takeIf{
            DetailEvents.generation()==generation&&
                AccountSafetyStore.changeSerial==risk&&AutoAccessibilityService.foregroundActivity==activity&&GridOriginalFront.clear(svc,root.windowId)
        }
    }

    internal fun stalledMBridgeSurface()=MBridgePlaybackPolicy.stallSurface(commonMBridgeOwnsWatch(),readCommonMBridgeEndCard()!=null)

    private fun observeCommonMBridge(allowed:Boolean):android.view.accessibility.AccessibilityNodeInfo? {
        observedMBridgeSemanticClose=null
        if(!allowed||commonMBridgeEdge.entered)return null
        return readCommonMBridgeEndCard()?.also{observedMBridgeSemanticClose=it}?.node
    }

    private fun nativeSubtypeCandidate(nodes:List<android.view.accessibility.AccessibilityNodeInfo>)=
        nodes.any{it.isVisibleToUser&&NativeOwnedAdClose.role(it.viewIdResourceName)!=null}
    private fun readCommonNativeClose():NativeSemanticClose?{
        val stamp=StalledAdRestart.watchSdk(svc)?:return null
        val active=ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{it.windowId==stamp.window&&it.isVisibleToUser&&it.packageName?.toString()==pkg}
        val (family,node)=NativeOwnedAdClose.unique(active){it.viewIdResourceName}?:return null
        val copy=active.map{ui.label(it)}
        val warning=mbridgeWait(active,copy)||AdSignals.limit(copy)||AdSignals.error(copy)
        val rect=android.graphics.Rect().also{node.getBoundsInScreen(it)}
        val screen=svc.resources.displayMetrics
        fun bounds(n:android.view.accessibility.AccessibilityNodeInfo)=android.graphics.Rect().also{n.getBoundsInScreen(it)}
        val nested=when(family){
            NativeOwnedAdClose.Family.MBRIDGE->node.parent?.let{it.windowId==stamp.window&&it.packageName?.toString()==pkg&&
                it.isVisibleToUser&&bounds(it).contains(rect)}==true
            NativeOwnedAdClose.Family.FYBER->node.takeIf{it.childCount==1}?.getChild(0)?.takeIf{it.childCount==1}?.let{parent->
                val child=parent.getChild(0)?:return@let false
                parent.isVisibleToUser&&child.isVisibleToUser&&parent.windowId==stamp.window&&child.windowId==stamp.window&&
                    parent.packageName?.toString()==pkg&&child.packageName?.toString()==pkg&&
                    AdCloseIcon.isFyberNativeCloseWrapper(stamp.activity,node.className?.toString().orEmpty(),parent.viewIdResourceName,
                        child.viewIdResourceName,bounds(parent)==rect&&bounds(child)==rect,
                        rect.top<screen.heightPixels*.18&&rect.right>screen.widthPixels*.8)
            }==true
        }
        val visibleBounds=!rect.isEmpty&&rect.left>=0&&rect.top>=0&&rect.right<=screen.widthPixels&&rect.bottom<=screen.heightPixels&&
            (family!=NativeOwnedAdClose.Family.FYBER||screen.density>0f&&rect.width()/screen.density in 12f..64f&&rect.height()/screen.density in 12f..64f)
        if(!NativeOwnedAdClose.eligible(family,stamp.activity,stamp.current(svc),ui.label(node),node.isEnabled&&node.isClickable,
                node.actionList.any{it.id==android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK},visibleBounds,nested,warning))return null
        return NativeSemanticClose(family,node,stamp,controlOf(node))
    }
    private fun observeCommonNativeSubtype():android.view.accessibility.AccessibilityNodeInfo?{
        nativeSemanticSeen=true
        val observed=readCommonNativeClose()
        observedNativeSemanticClose=observed
        return observed?.takeIf{nativeCloseEdges[it.family]?.entered!=true}?.node
    }
    internal fun fyberEdge()=nativeCloseEdges.getOrPut(NativeOwnedAdClose.Family.FYBER){MBridgePlaybackPolicy.EndCardAction()}

    /** Rebind ownership only. Do not restart a flow, reset an edge, or fall back to a gesture. */
    internal fun carryFyberClose(n:android.view.accessibility.AccessibilityNodeInfo,owner:UiOwnership.Token,
                               edge:MBridgePlaybackPolicy.EndCardAction,live:()->Boolean) {
        val seen=observedNativeSemanticClose?:return
        if(seen.family!=NativeOwnedAdClose.Family.FYBER||seen.node!=n||flowOwner!=null||
            nativeCloseEdges.isNotEmpty()||edge.entered||!live())return
        flowOwner=owner;flowRun=owner.run;flowDate=TokyoDate.of()
        nativeCloseEdges[seen.family]=edge
        try { dispatchCommonMBridgeClose(n,live) } finally { releaseVisualCache() }
    }

    private fun ownedFlow():Boolean {
        val owner=flowOwner?:return false
        return AutoAccessibilityService.instance===svc&&AutoAccessibilityService.isRunning&&
            !AutoAccessibilityService.stopRequested&&AutoAccessibilityService.currentRunId==flowRun&&
            TokyoDate.of()==flowDate&&owner.app=="ANA"&&owner.run==flowRun&&
            CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())&&AccountSafetyStore.pending(svc)==null
    }

    /** Exactly one semantic action on the certified node; the consumer still owns its receipt/return. */
    internal fun dispatchCommonMBridgeClose(n:android.view.accessibility.AccessibilityNodeInfo,callerLive:()->Boolean)=
        dispatchCommonMBridgeClose(n,callerLive,null,null)

    /** A matched login control owns this frame even if the final fence refuses it. */
    internal fun firstLoginFyber(n:android.view.accessibility.AccessibilityNodeInfo,first:LoginFyberRetry.First,
                                 allowed:()->Boolean,callerLive:()->Boolean):Boolean {
        val seen=observedNativeSemanticClose?:return false
        if(seen.node!=n||seen.family!=NativeOwnedAdClose.Family.FYBER)return false
        dispatchCommonMBridgeClose(n,callerLive,first,allowed)
        return true
    }
    private fun dispatchCommonMBridgeClose(n:android.view.accessibility.AccessibilityNodeInfo,callerLive:()->Boolean,
            first:LoginFyberRetry.First?,allowed:(()->Boolean)?,protectedEntered:(()->Unit)?=null):MBridgePlaybackPolicy.CommonClose {
        // Known native reward acknowledgement is never an SDK close, even when its previous activity stamp is stale.
        if(nativeRewardRetained())return MBridgePlaybackPolicy.CommonClose.REFUSED
        // Same SDK warning can appear after the caller's earlier close scan; it owns this late frame, too.
        val warningNodes=ui.foregroundNodes().filter{it.isVisibleToUser}
        if(mbridgeWait(warningNodes,warningNodes.map{ui.label(it)}))return MBridgePlaybackPolicy.CommonClose.REFUSED
        val native=observedNativeSemanticClose
        if(native?.node==n){
            val owner=flowOwner?:return MBridgePlaybackPolicy.CommonClose.REFUSED
            fun live()=callerLive()&&ownedFlow()&&flowOwner==owner&&native.stamp.current(svc)&&controlOf(n)==native.control
            val action=nativeCloseEdges.getOrPut(native.family){MBridgePlaybackPolicy.EndCardAction()}
            fun admitted()=live()&&AccountSafety.authorize(svc,"certified_native_ad_close")
            fun exact()=live()&&readCommonNativeClose()==native&&live()
            if(first!=null){
                if(native.family!=NativeOwnedAdClose.Family.FYBER||allowed==null)return MBridgePlaybackPolicy.CommonClose.REFUSED
                // Same live vetoes, without treating reads of the startup fence as other input.
                val login=Ui(svc).also{it.existingInputFence={allowed()&&!nativeRewardRetained()}}
                return first.dispatch(action,::admitted,::exact){check,atEdge->
                    login.clickExactSemanticOwnedAtBoundary(n,owner,check,atEdge)
                }
            }
            if(protectedEntered!=null)return action.dispatchProtected(::admitted,::exact,protectedEntered){check,atEdge->
                ui.clickExactSemanticOwnedAtBoundary(n,owner,check,atEdge)
            }
            return action.dispatch(true,::admitted,::exact){edge->ui.clickExactSemanticOwned(n,owner,edge)}
        }
        if(first!=null)return MBridgePlaybackPolicy.CommonClose.REFUSED
        if(nativeSubtypeCandidate(warningNodes)||NativeOwnedAdClose.role(n.viewIdResourceName)!=null)
            return MBridgePlaybackPolicy.CommonClose.REFUSED
        if(nativeSemanticSeen)return MBridgePlaybackPolicy.CommonClose.REFUSED
        val observed=observedMBridgeSemanticClose
        if(observed?.node!=n)return if(commonMBridgeSeen)MBridgePlaybackPolicy.CommonClose.REFUSED else MBridgePlaybackPolicy.CommonClose.NOT_THIS_TYPE
        fun live()=callerLive()&&ownedFlow()&&
            AccountSafetyStore.changeSerial==observed.risk&&DetailEvents.generation()==observed.generation&&
            AutoAccessibilityService.foregroundActivity==MBridgePlaybackPolicy.REWARDED_PLAYER&&GridOriginalFront.clear(svc,observed.window)
        fun admitted()=live()&&AccountSafety.authorize(svc,"mbridge_end_card_close")
        fun exact()=live()&&readCommonMBridgeEndCard()==observed&&live()
        val verdict=if(protectedEntered!=null)commonMBridgeEdge.dispatchProtected(::admitted,::exact,protectedEntered){check,atEdge->
            flowOwner?.let{ui.clickExactSemanticOwnedAtBoundary(n,it,check,atEdge)}==true
        }else commonMBridgeEdge.dispatch(true,::admitted,::exact){edge->
            flowOwner?.let{ui.clickExactSemanticOwned(n,it,edge)}==true}
        if(verdict in setOf(MBridgePlaybackPolicy.CommonClose.SENT,MBridgePlaybackPolicy.CommonClose.UNCERTAIN))
            Logger.i("ADCLOSE","run=$flowRun sdk=mbridge_common_end_card close=$verdict receipt_unverified")
        return verdict
    }

    /** Protected original: strictly observe a supported existing close, without invoking the general driver. */
    internal fun observeOwnedDailyClose(window:Int,activity:String):android.view.accessibility.AccessibilityNodeInfo? {
        if(!GridOriginalFront.clear(svc,window)||AutoAccessibilityService.foregroundActivity!=activity)return null
        observeProtectedClose(allowMBridgeWebEndCard=true)?.takeIf{it.windowId==window}?.let{return it}
        if(activity!=MBridgePlaybackPolicy.REWARDED_PLAYER||!GridOriginalFront.clear(svc,window))return null
        val visible=ui.foregroundNodes().filter{it.windowId==window&&it.isVisibleToUser&&it.packageName?.toString()==pkg}
        val ids=visible.mapNotNull{it.viewIdResourceName}.toSet()
        val ls=visible.map(ui::label)
        if(mbridgeWait(visible,ls)||UnityClosePolicy.privacyOverlay(ls))return null
        val display=svc.resources.displayMetrics
        return visible.singleOrNull{n->
            val bounds=android.graphics.Rect().also(n::getBoundsInScreen)
            n.isEnabled&&n.actionList.any{it.id==android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK}&&
                MBridgePlaybackPolicy.endCardCornerClose(ids,n.viewIdResourceName,n.className?.toString().orEmpty(),
                    n.isClickable,ui.label(n),n.childCount,bounds.left,bounds.top,bounds.width(),bounds.height(),
                    display.widthPixels,display.heightPixels,display.density,ls)
        }?.takeIf{GridOriginalFront.clear(svc,window)&&AutoAccessibilityService.foregroundActivity==activity}
    }

    internal fun observeProtectedClose(allowMBridgeWebEndCard:Boolean=false):android.view.accessibility.AccessibilityNodeInfo? {
        verifiedFyberCorner=null;rightStoreAdvance=null;rightStoreEndCross=null;observedAdvanceControl=false
        observedStoreOverlay=false;observedTapOnly=false;canvasControlBounds=null
        observedMBridgeSemanticClose=null;observedNativeSemanticClose=null
        if(commonMBridgeOwnsWatch())return observeCommonMBridge(allowMBridgeWebEndCard)
        if(nativeSubtypeCandidate(ui.foregroundNodes()))return observeCommonNativeSubtype()
        val root=ui.root()?:return null
        val activity=AutoAccessibilityService.foregroundActivity
        if(!GridOriginalFront.clear(svc,root.windowId)||isNativeChallengeReceipt())return null
        val active=ui.foregroundNodes().filter{it.isVisibleToUser&&it.windowId==root.windowId}
        val labels=active.map{ui.label(it)}
        val warning=mbridgeWait(active,labels)||
            GoogleNativeClosePolicy.scrollToClose(activity,labels)||
            UnityClosePolicy.privacyOverlay(labels)
        return SharedChallengeContinuation.oneNativeClose(ui.currentPackage(),activity,warning,active){n->
            if(!n.isEnabled||!n.isClickable)return@oneNativeClose false
            val r=android.graphics.Rect();n.getBoundsInScreen(r)
            if(r.isEmpty)return@oneNativeClose false
            val name=ui.label(n)
            val type=n.className?.toString().orEmpty()
            val id=n.viewIdResourceName
            val sdk=svc.resources.displayMetrics
            val oguryClose=ogurySurface()&&OguryClosePolicy.control(pkg,activity,active.mapNotNull{it.viewIdResourceName}.toSet(),
                labels,id,name,type,r.width()/sdk.density,r.height()/sdk.density)
            oguryClose||
                GoogleNativeClosePolicy.matches(activity,type,name,n.isVisibleToUser,n.isEnabled,n.isClickable)
        }
    }

    private data class SameAdWarning(val node:android.view.accessibility.AccessibilityNodeInfo,
        val window:Int,val generation:Long,val risk:Long)
    private fun exactOwnedMBridgeWarning(callerLive:()->Boolean):SameAdWarning? {
        ui.refreshCache()
        val activity=AutoAccessibilityService.foregroundActivity
        val generation=DetailEvents.generation()
        val risk=AccountSafetyStore.changeSerial
        val root=svc.rootInActiveWindow?:return null
        val window=root.windowId
        fun same()=callerLive()&&ownedFlow()&&GridOriginalFront.clear(svc,window)&&generation==DetailEvents.generation()&&
            risk==AccountSafetyStore.changeSerial&&AutoAccessibilityService.foregroundActivity==activity&&
            AutoAccessibilityService.foregroundStamp==Triple(activity,pkg,window)
        if(activity!=MBridgePlaybackPolicy.REWARDED_PLAYER||!same())return null
        val nodes=ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{it.windowId==window&&it.isVisibleToUser&&it.packageName?.toString()==pkg}
        val labels=nodes.map{ui.label(it).trim()}
        val exact=MBridgePlaybackPolicy.warningRoles.mapValues{(id,label)->
            nodes.singleOrNull{it.viewIdResourceName=="$pkg:id/mbridge_video_common_alertview_"+id&&ui.label(it).trim()==label}
                ?:return null
        }
        val action=nodes.singleOrNull{
            MBridgePlaybackPolicy.exactWarningControl(pkg,activity,labels,it.viewIdResourceName,it.className?.toString().orEmpty(),
                ui.label(it),it.isEnabled,it.isClickable,it.actionList.any{a->a.id==android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK})
        }?:return null
        val parent=action.parent?:return null
        val bounds=android.graphics.Rect().also{parent.getBoundsInScreen(it)}
        val area=android.graphics.Rect().also{root.getBoundsInScreen(it)}
        if(action!=exact["cancel_button"]||parent.className?.toString()!="android.widget.RelativeLayout"||!parent.isVisibleToUser||
            parent.windowId!=window||parent.packageName?.toString()!=pkg||bounds==area||!area.contains(bounds)||bounds.isEmpty||
            exact["confirm_button"]?.let{it.isEnabled&&it.isClickable}!=true||exact.values.any{n->
                n.parent!=parent||!bounds.contains(android.graphics.Rect().also{n.getBoundsInScreen(it)})
            })return null
        return SameAdWarning(action,window,generation,risk).takeIf{same()}
    }

    /** Continue only the already-owned ad after the exact provider warning; never a generic word or a new view. */
    private fun continueOwnedMBridgeWarning(callerLive:()->Boolean) {
        val owner=flowOwner?:return
        if(playbackContinueRequests!=0||commonMBridgeEdge.entered||!callerLive()||!ownedFlow()||
            !AccountSafety.authorize(svc,"mbridge_same_ad_continue"))return
        val found=exactOwnedMBridgeWarning(callerLive)?:return
        if(exactOwnedMBridgeWarning(callerLive)!=found)return
        val sent=ui.clickExactSemanticOwned(found.node,owner){
            if(playbackContinueRequests!=0||flowOwner!=owner||!callerLive()||!ownedFlow()||commonMBridgeEdge.entered||
                DetailEvents.generation()!=found.generation||AccountSafetyStore.changeSerial!=found.risk||
                AutoAccessibilityService.foregroundStamp!=Triple(MBridgePlaybackPolicy.REWARDED_PLAYER,pkg,found.window)||
                !GridOriginalFront.clear(svc,found.window))false else{
                playbackContinueRequests++
                true
            }
        }
        if(playbackContinueRequests>0)Logger.i("ADPLAYBACK","sdk=mbridge exact_same_ad_continue sent=$sent receipt_unverified")
    }

    private fun mbridgeWait(visible:List<android.view.accessibility.AccessibilityNodeInfo>,labels:List<String>) =
        MBridgePlaybackPolicy.potentialNativeWarning(ui.currentPackage(),AutoAccessibilityService.foregroundActivity,
            visible.mapNotNull{it.viewIdResourceName}.toSet(),labels)||
            mbridgeSurface()&&MBridgePlaybackPolicy.mustWait(labels)

    suspend fun identifyClose(allowUnityRightPlayableAdvance:Boolean=false,allowOwnedWarningPlayback:(()->Boolean)?=null): android.view.accessibility.AccessibilityNodeInfo? {
        verifiedFyberCorner=null
        rightStoreAdvance=null;rightStoreEndCross=null
        observedAdvanceControl=false
        canvasControlBounds = null
        observedMBridgeSemanticClose=null;observedNativeSemanticClose=null
        if(nativeRewardRetained()||isNativeChallengeReceipt())return null
        val commonMBridge=commonMBridgeOwnsWatch()
        val activeNodes = ui.foregroundNodes()
        val activeLabels = activeNodes.filter { it.isVisibleToUser }.map { ui.label(it) }
        if(mbridgeWait(activeNodes.filter{it.isVisibleToUser},activeLabels)){
            allowOwnedWarningPlayback?.let(::continueOwnedMBridgeWarning)
            return null // Countdown/warning owns the frame; never fall through to X or a creative control.
        }
        if(commonMBridge){
            observedStoreOverlay=false;observedTapOnly=false
            return observeCommonMBridge(allowed=true)
        }
        if(nativeSemanticSeen||nativeSubtypeCandidate(activeNodes)){
            observedStoreOverlay=false;observedTapOnly=false
            return observeCommonNativeSubtype()
        }
        observedStoreOverlay = AdSignals.playSheet(ui.currentPackage(), activeLabels)
        pangleReplay.observeSheet(observedStoreOverlay)
        if (observedStoreOverlay){
            seenStoreSheet=true
            if(rightStoreSent!=null)rightStoreSheetSeen=true
        }
        observedTapOnly = observedStoreOverlay
        if (ui.currentPackage() == "com.android.vending") {
            if (!observedStoreOverlay) return null
            return activeNodes.filter { it.isVisibleToUser && it.isEnabled && ui.label(it).trim() in setOf("关闭", "Close", "閉じる") }.singleOrNull()
                ?: activeNodes.filter { it.isVisibleToUser && it.isEnabled && ui.label(it).trim() in setOf("关闭工作表", "Close sheet", "シートを閉じる") }.singleOrNull()
        }
        if (ui.currentPackage() != pkg) return null
        activeNodes.firstOrNull{n->
            val b=android.graphics.Rect();n.getBoundsInScreen(b);val m=svc.resources.displayMetrics
            n.isVisibleToUser&&n.isEnabled&&MolocoClosePolicy.skip(AutoAccessibilityService.foregroundActivity,n.className?.toString().orEmpty(),ui.label(n),n.isClickable,b.left,b.top,m.widthPixels,m.heightPixels)
        }?.let{observedTapOnly=true;observedAdvanceControl=true;Logger.i("ADCLOSE","sdk=moloco observedSkip=true");return it}
        // 11/12 00:20: a Google ad said "Scroll to bottom of ad to close" and has no close until the page is scrolled.
        if(GoogleNativeClosePolicy.scrollToClose(AutoAccessibilityService.foregroundActivity,activeLabels)&&
            scrollToCloseSwipes<GoogleNativeClosePolicy.MAX_SCROLLS&&!AutoAccessibilityService.stopRequested){
            scrollToCloseSwipes++
            val m=svc.resources.displayMetrics
            // A plain upward swipe on the side margin; a moving gesture is not a tap on the ad links.
            ui.swipe((m.widthPixels*.5).toInt(),(m.heightPixels*.78).toInt(),(m.widthPixels*.5).toInt(),(m.heightPixels*.30).toInt(),450)
            Logger.i("ADCLOSE","sdk=google scrollToClose swipe="+scrollToCloseSwipes)
            kotlinx.coroutines.delay(700);ui.refreshCache()
            return null
        }
        activeNodes.singleOrNull{GoogleNativeClosePolicy.matches(AutoAccessibilityService.foregroundActivity,
            it.className?.toString().orEmpty(),ui.label(it),it.isVisibleToUser,it.isEnabled,it.isClickable)}?.let{
            observedTapOnly=true;Logger.i("ADCLOSE","sdk=google observedNativeInterstitialCloseButton=true");return it
        }
        if(AutoAccessibilityService.foregroundActivity==NativeDialogAdClosePolicy.ACTIVITY){
            val m=svc.resources.displayMetrics;val all=dialogNodes()
            NativeDialogAdClosePolicy.close(ui.currentPackage(),AutoAccessibilityService.foregroundActivity,all.map{it.second},m.widthPixels,m.heightPixels,m.density)?.let{hit->
                all.firstOrNull{it.second==hit}?.first?.let{
                    observedTapOnly=true
                    Logger.i("ADCLOSE","sdk=native_dialog observedCornerClose=true bounds=Rect(${hit.left}, ${hit.top} - ${hit.right}, ${hit.bottom})")
                    return it
                }
            }
        }
        if (pangleSurface()) pangleReplay.observeDocument(activeNodes.filter { it.isVisibleToUser }.mapNotNull { it.viewIdResourceName })
        val google = GoogleDismissPolicy.interstitialActivity(AutoAccessibilityService.foregroundActivity) &&
            activeNodes.any { it.viewIdResourceName == "app-interstitial-slot" }
        if (unitySurface() || mbridgeSurface() || google || pangleSurface()) observedTapOnly = true
        if(ogurySurface()){
            val visible=activeNodes.filter{it.isVisibleToUser};val ids=visible.mapNotNull{it.viewIdResourceName}.toSet();val labels=visible.map{ui.label(it)};val density=svc.resources.displayMetrics.density
            visible.filter{n->val r=android.graphics.Rect();n.getBoundsInScreen(r);n.isEnabled&&n.isClickable&&OguryClosePolicy.control(ui.currentPackage(),AutoAccessibilityService.foregroundActivity,ids,labels,n.viewIdResourceName,ui.label(n),n.className.toString(),r.width()/density,r.height()/density)}.singleOrNull()?.let{
                observedTapOnly=true;Logger.i("ADCLOSE","sdk=ogury observedVendorClose=true resource="+it.viewIdResourceName);return it
            }
        }
        val unity=unitySurface()
        if(unity&&UnityClosePolicy.privacyOverlay(activeNodes.filter{it.isVisibleToUser}.map{ui.label(it)})){
            val back=activeNodes.filter{it.isVisibleToUser&&it.isEnabled&&it.isClickable&&ui.label(it)=="button:privacy-back"}.singleOrNull()
            if(back!=null){observedTapOnly=true;Logger.i("ADCLOSE","sdk=unity privacy_back_navigation_only");return back}
            return null
        }
        fun unitySafe(n:android.view.accessibility.AccessibilityNodeInfo):Boolean{
            if(!unity)return true
            val b=android.graphics.Rect();n.getBoundsInScreen(b);val m=svc.resources.displayMetrics
            return UnityClosePolicy.endControl(b.left,b.top,b.width(),b.height(),m.widthPixels,m.heightPixels,m.density) ||
                UnityClosePolicy.labelledEndControl(ui.label(n),n.className.toString(),n.isClickable,activeLabels,
                    b.left,b.top,b.width(),b.height(),m.widthPixels,m.heightPixels,m.density)
        }
        val googleIds=if(google)activeNodes.filter{it.isVisibleToUser}.mapNotNull{it.viewIdResourceName}.toSet() else emptySet()
        fun labelledClose(n:android.view.accessibility.AccessibilityNodeInfo):Boolean {
            if(mbridgeSurface()&&n.viewIdResourceName==MBridgePlaybackPolicy.WEB_CLOSE_ID)return false
            if(!n.isVisibleToUser||!n.isEnabled||!AdSignals.closeLabel(ui.label(n))||GoogleNativeClosePolicy.scrollPrompt(ui.label(n))||!unitySafe(n))return false
            val b=android.graphics.Rect();n.getBoundsInScreen(b)
            if(b.isEmpty)return false
            if(!google)return true
            return !GoogleDismissPolicy.creativeClose(true,googleIds,n.viewIdResourceName,b.top,svc.resources.displayMetrics.heightPixels)
        }
        // SDK stages precede generic HTML Close labels; an advance never confirms a reward.
        if(google){
            fun advance(n:android.view.accessibility.AccessibilityNodeInfo)=n.isVisibleToUser&&n.isEnabled&&
                GoogleDismissPolicy.advanceControl(ui.currentPackage(),AutoAccessibilityService.foregroundActivity,
                    googleIds,n.className.toString(),n.isClickable,ui.label(n))
            GoogleDismissPolicy.stageControl(activeNodes,
                dismiss={n->n.isVisibleToUser&&n.isEnabled&&GoogleDismissPolicy.noThanks(ui.currentPackage(),
                    AutoAccessibilityService.foregroundActivity,googleIds,n.viewIdResourceName,n.className.toString(),n.isClickable,
                    (0 until n.childCount).mapNotNull{i->n.getChild(i)?.takeIf{it.isVisibleToUser}?.let{ui.label(it)}})},
                advance=::advance,close=::labelledClose)?.let{
                observedTapOnly=true;observedAdvanceControl=advance(it)
                Logger.i("ADCLOSE","sdk=google stageControl advance="+observedAdvanceControl+" id="+it.viewIdResourceName)
                return it
            }
        }
        activeNodes.firstOrNull(::labelledClose)?.let{return it}
        activeNodes.firstOrNull { it.isVisibleToUser && it.isEnabled &&
            AdSignals.pangleNativeClose(AutoAccessibilityService.foregroundActivity, ui.label(it)) }?.let {
            observedTapOnly = true
            Logger.i("ADCLOSE", "sdk=pangle observedNativeCloseLabel=" + ui.label(it))
            return it
        }
        if (mbridgeSurface()) {
            val m=svc.resources.displayMetrics
            val playable=activeNodes.filter{n->val r=android.graphics.Rect();n.getBoundsInScreen(r)
                n.isVisibleToUser&&n.isEnabled&&MBridgePlaybackPolicy.playableControl(n.viewIdResourceName,n.className.toString(),
                    n.isClickable,r.left,r.top,r.width(),r.height(),m.widthPixels,m.heightPixels,m.density,activeLabels)}
            playable.singleOrNull()?.let{observedTapOnly=true
                Logger.i("ADCLOSE","sdk=mbridge observedPlayableControl="+it.viewIdResourceName+" candidates="+playable.size);return it}
            val visibleIds=activeNodes.filter{it.isVisibleToUser}.mapNotNull{it.viewIdResourceName}.toSet()
            activeNodes.filter{n->val r=android.graphics.Rect();n.getBoundsInScreen(r)
                n.isVisibleToUser&&n.isEnabled&&MBridgePlaybackPolicy.endCardCornerClose(visibleIds,n.viewIdResourceName,
                    n.className?.toString().orEmpty(),n.isClickable,ui.label(n),n.childCount,r.left,r.top,r.width(),r.height(),
                    m.widthPixels,m.heightPixels,m.density,activeLabels)}.singleOrNull()?.let{
                observedTapOnly=true
                val r=android.graphics.Rect();it.getBoundsInScreen(r)
                Logger.i("ADCLOSE","sdk=mbridge observedEndCardCornerClose=true bounds="+r)
                return it
            }
        }
        if(allowUnityRightPlayableAdvance){
            val proof=verifyRightStoreEndCross()
            val root=ui.root()
            if(proof!=null&&root?.windowId==proof.window){
                rightStoreEndCross=proof;observedTapOnly=true
                Logger.i("ADCLOSE","run=$flowRun sdk=unity right_playable_end_cross_verified=true")
                return root
            }
        }
        paintedCanvasControl()?.let { return it }
        val fyber = fyberSurface()
        if (fyber) {
            val matches = activeNodes.filter { n ->
                val l = ui.label(n)
                n.isVisibleToUser && n.isEnabled && n.isClickable && n.className?.toString() == "android.widget.Button" &&
                    l.startsWith("svg+xml;base64,") && runCatching {
                        AdCloseIcon.isCloseSvg(String(android.util.Base64.decode(l.substringAfter(','), android.util.Base64.DEFAULT), Charsets.UTF_8))
                    }.getOrDefault(false)
            }
            matches.singleOrNull()?.let {
                observedTapOnly = true
                val r = android.graphics.Rect(); it.getBoundsInScreen(r)
                Logger.i("ADCLOSE", "sdk=fyber observedSvgCross=true bounds=$r")
                return it
            }
        }
        val pangle = pangleSurface()
        val knownFullscreen = AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity) || isOpaquePlayable()
        if (!pangle && !fyber && !knownFullscreen) return unityStoreSkip(allowUnityRightPlayableAdvance)
        val density = svc.resources.displayMetrics.density
        val applovin = AppLovinClosePolicy.isActivity(AutoAccessibilityService.foregroundActivity)
        val candidates = ui.foregroundNodes().filter {
            val r = android.graphics.Rect(); it.getBoundsInScreen(r)
            it.isVisibleToUser && it.isEnabled && ui.label(it).isBlank() &&
                (it.childCount == 0 || AppLovinClosePolicy.wrapper(AutoAccessibilityService.foregroundActivity,it.className?.toString().orEmpty(),ui.label(it),it.isClickable,it.childCount,r.left,r.top,svc.resources.displayMetrics.widthPixels,svc.resources.displayMetrics.heightPixels)) &&
                (if (fyber) false // Namespaced native X has its own exact semantic branch; HTML SVG stays distinct above.
                else if (pangle) it.className?.toString() in setOf("android.widget.Image", "android.widget.ImageView") &&
                    r.top < svc.resources.displayMetrics.heightPixels * .25 && r.left > svc.resources.displayMetrics.widthPixels * .5 &&
                    r.width() / density in 12f..64f && r.height() / density in 12f..64f
                else it.isClickable && it.className?.toString() in setOf("android.widget.ImageView", "android.widget.ImageButton", "android.view.View", "android.widget.FrameLayout") &&
                    r.width() / density in 12f..64f && r.height() / density in 12f..64f)
        }
        val m = svc.resources.displayMetrics
        val applovinSkip = if (!applovin) null else ui.foregroundNodes().filter {
            val r = android.graphics.Rect(); it.getBoundsInScreen(r)
            it.isVisibleToUser && it.isEnabled && AppLovinClosePolicy.skip(AutoAccessibilityService.foregroundActivity, it.className?.toString().orEmpty(), ui.label(it), it.isClickable, r.left, r.top, r.width(), r.height(), m.widthPixels, m.heightPixels, m.density)
        }.singleOrNull()
        fun advanceToEndCard() = applovinSkip?.also { observedTapOnly = true; observedAdvanceControl = true; Logger.i("ADCLOSE", "sdk=applovin observedSkipToEndCard=true") }
        if (candidates.isEmpty()) return advanceToEndCard() ?: unityStoreSkip(allowUnityRightPlayableAdvance)
        lastVisualRequestAt=android.os.SystemClock.elapsedRealtime()
        val visualControls=ui.inspectBitmap { bmp ->
            val advance=mutableListOf<android.view.accessibility.AccessibilityNodeInfo>()
            val matches = candidates.filter { n ->
                if(!unitySafe(n))return@filter false
                val r = android.graphics.Rect(); n.getBoundsInScreen(r)
                if (r.left < 0 || r.top < 0 || r.right > bmp.width || r.bottom > bmp.height) false else {
                    val pixels = IntArray(r.width() * r.height())
                    bmp.getPixels(pixels, 0, r.width(), r.left, r.top, r.width(), r.height())
                    // This right-corner advance was observed on a native AppLovin control, separate from the ad canvas.
                    if(applovin&&n.childCount==1&&r.left>=m.widthPixels*.8&&r.top<m.heightPixels*.1&&
                        CanvasAdControl.find(r.width(),r.height(),pixels)?.kind=="SKIP")advance.add(n)
                    AdCloseIcon.isWhiteCross(r.width(), r.height(), pixels) || AdCloseIcon.isWhiteCircleCross(r.width(), r.height(), pixels) ||
                        pangle && AdCloseIcon.isWhiteForward(r.width(), r.height(), pixels) ||
                        // Only the top-right single-child AppLovin wrapper (see AppLovinClosePolicy.wrapper) may use the inner half.
                        applovin && n.childCount == 1 && AdCloseIcon.isCentredSmallCross(r.width(), r.height(), pixels)
                }
            }
            matches.singleOrNull() to advance.singleOrNull()
        }
            val matched=visualControls?.first
            observedTapOnly = pangle || fyber || applovin
            if (matched != null) {
                val r = android.graphics.Rect(); matched.getBoundsInScreen(r)
                if(fyber&&r.top<m.heightPixels*.18&&r.right>m.widthPixels*.8&&ui.root()?.windowId==matched.windowId)
                    verifiedFyberCorner=AdCloseControl(matched.windowId,r.left,r.top,r.right,r.bottom)
                Logger.i("ADCLOSE", "run=" + AutoAccessibilityService.currentRunId + " sdk=" + (if (fyber) "fyber_native" else if (pangle) "pangle" else if (applovin) "applovin" else "five") + " observedVisualEndControl=true bounds=" + r)
                Evidence.capture(svc,ui,"ad_"+AutoAccessibilityService.currentRunId+"_five_close_observed.png")
            }
            return matched ?: visualControls?.second?.also {
                observedAdvanceControl=true
                Logger.i("ADCLOSE","sdk=applovin observedRightSkipToEndCard=true")
            } ?: advanceToEndCard() ?: unityStoreSkip(allowUnityRightPlayableAdvance)
    }

}
