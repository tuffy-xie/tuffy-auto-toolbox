package com.anapocket.auto

import kotlinx.coroutines.delay

/** Moloco's fullscreen ad exposes a labelled corner Skip that leads to its labelled Close. Observed on the real phone. */
object MolocoClosePolicy {
    fun skip(activity:String,className:String,label:String,clickable:Boolean,left:Int,top:Int,width:Int,height:Int)=
        activity.startsWith("com.moloco.sdk.")&&className=="android.widget.Button"&&clickable&&label.trim()=="Skip"&&
            left>=width*.7&&top<=height*.15
}

/**
 * AppLovin's end-card close is a blank clickable FrameLayout wrapping one blank View (Nov 9, 626,133-680,187).
 * Shape alone never authorizes a tap: the caller still needs the painted cross inside these bounds.
 */
object AppLovinClosePolicy {
    fun isActivity(name:String)=name.startsWith("com.applovin.adview.AppLovinFullscreen")
    fun wrapper(activity:String,className:String,label:String,clickable:Boolean,childCount:Int,left:Int,top:Int,screenWidth:Int,screenHeight:Int)=
        isActivity(activity)&&className in setOf("android.widget.FrameLayout","android.view.View")&&clickable&&label.isBlank()&&childCount==1&&
            left>=screenWidth*.5&&top<=screenHeight*.25
    /**
     * The video's top-left skip control, a blank View (Nov 9, 22,63-88,129). It only leads to the end card with the real close,
     * so it is tried after the close and never confirms a reward.
     */
    fun skip(activity:String,className:String,label:String,clickable:Boolean,left:Int,top:Int,width:Int,height:Int,screenWidth:Int,screenHeight:Int,density:Float)=
        isActivity(activity)&&className=="android.view.View"&&clickable&&label.isBlank()&&left<screenWidth*.2&&top<screenHeight*.12&&
            density>0&&width/density in 24f..44f&&height/density in 24f..44f
}

/** Only foreground ANA receipt text and its explicitly labelled watched counter are trusted. */
object AdSignals {
    const val NATIVE_LOADING_TIMEOUT="ad_timeout_native_loading_95s"
    fun nativeLoadingDialog(activity: String, message: String, progress: Boolean, close: Boolean) =
        activity == "androidx.activity.ComponentDialog" &&
            message.trim() == "\u5e83\u544a\u8aad\u307f\u8fbc\u307f\u4e2d" && progress && close
    fun closeLabel(value: String): Boolean = value.trim().lowercase(java.util.Locale.ROOT) in setOf(
        "閉じる", "広告を閉じる", "close", "close ad", "关闭广告", "广告关闭", "×", "✕", "✖", "閉じるボタン", "closebutton", "close_button", "close-button")
    fun pangleNativeClose(activity: String, label: String): Boolean =
        AdSdkWindows.contains(activity) && activity.startsWith("com.bytedance.sdk.openadsdk.activity.") &&
            label.trim() in setOf("default_close", "广告关闭")
    fun unityEndCard(labels: List<String>): Boolean = labels.any { it.trim() == "Close" } && labels.any { it.trim() == "Privacy" }
    fun watched(labels: List<String>): Int? {
        val text = labels.joinToString(" ")
        val m = Regex("今日の視聴済み回数\\s*[:：]?\\s*(\\d+)\\s*/\\s*25").find(text) ?: return null
        return m.groupValues[1].toIntOrNull()?.takeIf { it in 0..25 }
    }
    fun part(labels: List<String>): AdPart? {
        val m = Regex("^Ad\\s+(\\d+)\\s+of\\s+(\\d+)$", RegexOption.IGNORE_CASE)
        return labels.asSequence().mapNotNull { m.matchEntire(it.trim()) }.mapNotNull {
            val current = it.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            val total = it.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            if (total in 1..5 && current in 1..total) AdPart(current, total) else null
        }.firstOrNull()
    }
    fun playSheet(packageName: String?, labels: List<String>): Boolean = packageName == "com.android.vending" &&
        labels.any {
            it.trim() in setOf("关闭工作表", "Close sheet", "シートを閉じる")
        }
    fun playHome(packageName: String?, labels: List<String>): Boolean = packageName == "com.android.vending" &&
        labels.map { it.trim() }.distinct().count { it in setOf("游戏", "应用", "搜索", "图书", "我") } >= 3
    fun receipt(labels: List<String>): Boolean = labels.any {
        it.trim() in setOf("報酬をゲット！", "報酬をゲット!", "報酬を受け取りました", "ポイントを獲得しました")
    }
    fun limit(labels: List<String>): Boolean = watched(labels) == 25 || labels.any {
        it.contains("本日の視聴回数の上限") || it.contains("本日の視聴上限") ||
            it.contains("本日は終了") || it.contains("本日の広告視聴は終了")
    }
    fun loadFailure(labels: List<String>): Boolean = labels.any { it.trim().startsWith("広告表示に失敗しました") }
    fun error(labels: List<String>): Boolean = loadFailure(labels) || labels.any {
        it.contains("広告を読み込めません") || it.contains("広告の読み込みに失敗") ||
            it.contains("通信エラー") || it.contains("ネットワークエラー") || it == "エラー"
    }
}

data class AdPart(val current: Int, val total: Int)

data class AdCloseControl(val window:Int,val left:Int,val top:Int,val right:Int,val bottom:Int) {
    fun overlaps(other:AdCloseControl):Boolean =
        left<other.right&&right>other.left&&top<other.bottom&&bottom>other.top
}

data class AdFrame(
    val anaForeground: Boolean,
    val entry: Boolean,
    val watched: Int? = null,
    val receipt: Boolean = false,
    val closeAvailable: Boolean = false,
    val limit: Boolean = false,
    val error: Boolean = false,
    val blocked: Boolean = false,
    val adSurface: Boolean = false,
    val part: AdPart? = null,
    val storeOverlay: Boolean = false,
    val nativePangleRender: Boolean = false,
    val unitySkipStoreVideo: Boolean = false,
    val manualRequired:Boolean=false,
    val advanceControl:Boolean=false,
    /** AppLovin playable with its corner video (ids playable/application-canvas/ad_video, a 「Close video」 button). */
    val animatedPlayable:Boolean=false,
    val closeControl:AdCloseControl?=null,
    val verifiedFyberCorner:Boolean=false,
    val nativeLoadingWindow:Int?=null,
    val unityRightPlayable:Boolean=false,
    val nativeChallengeDisplayError:NativeChallengeDisplayError?=null,
    val unverifiedNativeDailyCopy:Boolean=false
)

/** This observation lives only in the active routine's call chain. Never restore it from evidence or the ledger. */
data class NativeLoadingObservation(val windowId:Int,val observedAtElapsed:Long) {
    override fun toString()="[in-run observation]"
}

data class AdReceipt(
    val state: AdState, val completed: Boolean = false, val reward: Boolean = false,
    val after: Int = -1, val reason: String = "", val nativeLoadingObservation:NativeLoadingObservation?=null,
    val nativeChallengeDisplayError:NativeChallengeDisplayError?=null
)

/** Transport is injected for controlled integration tests; production uses Accessibility only. */
interface AdInteractionPort {
    fun now(): Long
    fun stopped(): Boolean
    fun stopReason(): String = "user_stopped"
    suspend fun frame(): AdFrame
    suspend fun close(): Boolean
    /** Only an already-authorized exact close on this watch may precede a mature segment timeout. */
    fun preferFirstCertifiedCloseAtTimeout():Boolean = false
    /** Any extra recovery may only carry the actual last eligible frame from this still-owned watch. */
    fun timeoutFrame(last:AdFrame,frameAt:Long) {}
    suspend fun dismissReceipt()
    /** Must finish successfully before diagnostics, receipt dismissal or subsequent irreversible actions. */
    suspend fun receiptObserved(frame:AdFrame,before:Int) {}
    suspend fun completionObserved(frame:AdFrame,before:Int,reward:Boolean) {}
    suspend fun pause(ms: Long) { delay(ms) }
    suspend fun state(state: AdState)
    suspend fun progress(part: AdPart) {}
    suspend fun observationBudgetChanged(ms: Long) {}
    /** Which observed format granted the extended budget ("native_pangle" or "unity_skip_store_video"). */
    suspend fun extendedObservationSource(source: String) {}
    /** Optional, exception-only probe. Null means no reliable stall proof, not permission to restart. */
    suspend fun stallProgressKey():String? = null
    suspend fun stallReviewed(quietMs:Long,key:String) {}
    /** Tier 4: one system Back after proven no-progress. True only when the Back was actually dispatched. */
    suspend fun stallBack(animated:Boolean=false):Boolean = false
    suspend fun diagnostic(reason:String) {}
}

class AdInteraction(private val port: AdInteractionPort) {
    suspend fun awaitReceipt(before: Int, previousDepartureObserved:Boolean=false): AdReceipt {
        val start = port.now()
        val diagnostic = DiagnosticCapturePolicy()
        var leftEntry = previousDepartureObserved
        var reward = false
        var returnedAt: Long? = null
        var loadingWindow:Int?=null
        var loadingSince=0L
        var completed = false
        var after = -1
        var lastState = AdState.AD_OPENING
        var closeTries = 0
        val attemptedCloseControls=mutableSetOf<AdCloseControl>()
        var triedFyberCorner:AdCloseControl?=null
        var fyberCornerTries=0
        var advanceTries = 0
        var storeCloseTries = 0
        var partStartedAt = start
        var observedPart: AdPart? = null
        var nativePangleWait = false
        var stallKey:String? = null
        var stallQuietSince=0L
        var backUsed=false
        var backGraceUntil=Long.MIN_VALUE/2
        var reviewBeforeBack:Pair<Long,String>?=null
        var lastClose = Long.MIN_VALUE / 2
        var lastReceiptDismiss = Long.MIN_VALUE / 2
        var receiptDismissRetries = 0
        var lastFrame:Pair<AdFrame,Long>?=null
        fun timedOut(reason:String):AdReceipt {
            lastFrame?.let{(frame,at)->port.timeoutFrame(frame,at)}
            return AdReceipt(AdState.UNCONFIRMED,reward=reward,reason=reason)
        }
        suspend fun emit(s: AdState) {
            if (lastState != s) { lastState = s; port.state(s) }
        }
        while (port.now() - start < 300_000L) {
            if (port.stopped()) return AdReceipt(AdState.UNCONFIRMED, reward = reward, reason = port.stopReason())
            val f = port.frame()
            val frameAt = port.now()
            lastFrame=f to frameAt
            if(loadingWindow!=f.nativeLoadingWindow){
                loadingWindow=f.nativeLoadingWindow
                loadingSince=frameAt
            }
            if(f.manualRequired)return AdReceipt(AdState.BLOCKED,reward=reward,reason="account_safety_human_required")
            if(f.unverifiedNativeDailyCopy)return AdReceipt(AdState.UNCONFIRMED,reward=reward,reason="native_daily_receipt_shape_unverified")
            // A new foreground receipt must follow a departure from the entry page.
            if (!f.blocked && !f.error && leftEntry && f.anaForeground && f.receipt && !reward) {
                port.receiptObserved(f,before)
                reward = true
                emit(AdState.REWARD_CONFIRMED)
                port.dismissReceipt()
                lastReceiptDismiss = port.now()
            } else if (reward && !f.blocked && !f.error && f.anaForeground && f.receipt &&
                receiptDismissRetries < 5 && port.now() - lastReceiptDismiss >= 2000L) {
                // The official counter stays hidden behind this dialog, so one missed tap must not end in a timeout.
                receiptDismissRetries++
                lastReceiptDismiss = port.now()
                port.dismissReceipt()
            }
            if(!f.receipt && diagnostic.shouldCapture(port.now()-start,f.adSurface,!f.entry&&!f.receipt&&!f.closeAvailable)) port.diagnostic("slow_or_unrecognized_ad")
            val progress = f.part
            if (f.anaForeground && f.adSurface && progress != null && progress != observedPart) {
                val previous = observedPart
                if (previous == null || progress.total == previous.total && progress.current > previous.current) {
                    if (previous != null) {
                        partStartedAt = port.now(); closeTries = 0; advanceTries = 0; storeCloseTries = 0
                        attemptedCloseControls.clear()
                    }
                    observedPart = progress
                    port.progress(progress)
                }
            }
            if (!nativePangleWait && observedPart == null && f.anaForeground && f.adSurface && !f.blocked && !f.error &&
                (f.nativePangleRender || f.unitySkipStoreVideo || f.unityRightPlayable)) {
                nativePangleWait = true
                port.extendedObservationSource(when {
                    f.nativePangleRender->"native_pangle"
                    f.unityRightPlayable->"unity_right_playable_store"
                    else->"unity_skip_store_video"
                })
                port.observationBudgetChanged(300_000L)
            }
            val segmentBudget = if (nativePangleWait && observedPart == null) 300_000L else 95_000L
            // After the single Back: give ANA's own return/receipt path the floor, and never call a native page a stalled ad.
            val backPending=backUsed&&reviewBeforeBack!=null&&(port.now()<backGraceUntil||!f.adSurface)
            val firstCertifiedClose=leftEntry&&closeTries==0&&!backUsed&&!f.entry&&!f.receipt&&!f.blocked&&!f.error&&
                f.anaForeground&&f.adSurface&&f.closeAvailable&&!f.storeOverlay&&!f.advanceControl&&
                frameAt-lastClose>=2000L&&port.preferFirstCertifiedCloseAtTimeout()
            if(firstCertifiedClose&&frameAt-partStartedAt>=segmentBudget){
                // A newly available native close gets its original action, then a new quiet interval if it stays.
                stallKey=null
                stallQuietSince=frameAt
            }
            if (!backPending && !firstCertifiedClose && port.now() - partStartedAt >= segmentBudget &&
                !(leftEntry&&f.anaForeground&&f.entry&&!f.blocked&&!f.error&&reward&&f.watched==before+1)) {
                reviewBeforeBack?.let{(quiet,key)->
                    // The Back was ignored: the ad is still in front, so the proof taken before it stands for the restart.
                    port.stallReviewed(quiet,key)
                    return timedOut("ad_timeout_95s")
                }
                if(loadingWindow!=null&&loadingWindow>=0&&frameAt-loadingSince>=30_000L&&!leftEntry&&!reward&&
                    f.anaForeground&&!f.entry&&!f.receipt&&!f.adSurface&&!f.error&&!f.blocked&&!f.storeOverlay) {
                    // DailyRoutine's existing coordinator owns all restart actions. Never click here.
                    return AdReceipt(AdState.UNCONFIRMED,reason=AdSignals.NATIVE_LOADING_TIMEOUT,
                        nativeLoadingObservation=NativeLoadingObservation(loadingWindow,frameAt))
                }
                val key=if(!f.blocked&&!f.error&&!f.manualRequired&&f.adSurface)port.stallProgressKey() else null
                if(key!=null){
                    if(key!=stallKey){stallKey=key;stallQuietSince=port.now()}
                    // 11/27 (user-approved): this playable never stops animating, so it never looked quiet and every first
                    // join waited the full 300 s. Its one Back comes after 65 s of play instead; if the ad stays, the proof
                    // taken here stands for the restart exactly as after the quiet Back.
                    if(OpaqueRecoveryPolicy.mayAnimatedPlayableBack(port.now()-partStartedAt,f.adSurface,f.animatedPlayable,backUsed,
                            f.closeAvailable||f.storeOverlay||f.receipt)){
                        backUsed=true
                        if(port.stallBack(animated=true)){
                            reviewBeforeBack=(port.now()-stallQuietSince) to key
                            backGraceUntil=port.now()+OpaqueRecoveryPolicy.STALL_BACK_GRACE_MS
                            port.pause(800L)
                            continue
                        }
                    }
                    val quiet=port.now()-stallQuietSince
                    if(quiet>=OpaqueRecoveryPolicy.STALL_QUIET_MS){
                        val mayBack=OpaqueRecoveryPolicy.mayStallBack(port.now()-partStartedAt,quiet,f.adSurface,backUsed)
                        backUsed=true
                        if(mayBack&&port.stallBack()){
                            reviewBeforeBack=quiet to key
                            backGraceUntil=port.now()+OpaqueRecoveryPolicy.STALL_BACK_GRACE_MS
                            port.pause(800L)
                            continue
                        }
                        port.stallReviewed(quiet,key)
                        return timedOut("ad_timeout_95s")
                    }
                }else return timedOut(if(observedPart==null||observedPart!!.total==1)"ad_timeout_95s" else "ad_part_timeout_95s")
            }
            if (f.blocked) return AdReceipt(AdState.BLOCKED, reward = reward, reason = "accessibility_or_keyguard")
            if (f.error && f.anaForeground) return AdReceipt(AdState.FAILED, reward = reward, reason = "official_error_dialog",
                nativeChallengeDisplayError=f.nativeChallengeDisplayError?.takeIf{!leftEntry&&!reward&&!f.adSurface&&!f.storeOverlay})
            if (f.adSurface && !f.entry && !f.receipt) {
                leftEntry = true
                emit(AdState.AD_PLAYING)
            }
            if (leftEntry && f.anaForeground && f.entry) {
                emit(AdState.AD_RETURNED)
                if (returnedAt == null) returnedAt = port.now()
                if (f.watched != null && f.watched == before + 1) {
                    port.completionObserved(f,before,reward)
                    emit(AdState.AD_FINISHED)
                    completed = true
                    after = f.watched
                    if (reward || port.now() - returnedAt!! >= 8000L) return AdReceipt(if (reward) AdState.REWARD_CONFIRMED else AdState.UNCONFIRMED,
                        completed = true, reward = reward, after = f.watched,
                        reason = if (reward) "" else "reward_receipt_missing")
                }
                if (f.watched != null && f.watched > before + 1) {
                    return AdReceipt(AdState.UNCONFIRMED, reward = reward, after = f.watched, reason = "counter_jump_ambiguous")
                }
                if (port.now() - returnedAt!! >= 8_000L) {
                    return AdReceipt(AdState.UNCONFIRMED, completed = completed, reward = reward, after = after, reason = if (completed) "reward_receipt_missing" else "completion_not_confirmed")
                }
            }
            if (f.anaForeground && f.limit && !leftEntry) return AdReceipt(AdState.LIMIT_REACHED, reason = "official_limit")
            // A timer never creates a close button. Only a visible enabled labelled node can be tapped.
            // 12/07: a Fyber end card exposed its distinct corner close after the mid-screen control exhausted its tries.
            // Give that verified control the usual three attempts, each bound to the same window and bounds.
            val fyberCorner=f.closeControl
            val extraCorner=!f.storeOverlay&&!f.advanceControl&&f.adSurface&&f.verifiedFyberCorner&&fyberCornerTries<3&&
                closeTries>=3&&fyberCorner!=null&&
                (triedFyberCorner==fyberCorner||triedFyberCorner==null&&attemptedCloseControls.isNotEmpty()&&
                    attemptedCloseControls.none{it.overlaps(fyberCorner)})
            val closeBudget = if (f.storeOverlay) storeCloseTries < 2 else if(f.advanceControl) advanceTries < 3 else closeTries < 3||extraCorner
            if ((leftEntry || f.storeOverlay) && !f.entry && !f.receipt && f.closeAvailable && closeBudget && port.now() - lastClose >= 2000L) {
                emit(AdState.AD_CLOSE_AVAILABLE)
                lastClose = port.now()
                if (f.storeOverlay) storeCloseTries++ else if(f.advanceControl) advanceTries++ else if(extraCorner){
                    triedFyberCorner=fyberCorner
                    fyberCornerTries++
                }else{
                    closeTries++
                    f.closeControl?.let{attemptedCloseControls.add(it)}
                }
                port.close()
            }
            port.pause(800L)
        }
        return timedOut("ad_timeout_300s")
    }
}
