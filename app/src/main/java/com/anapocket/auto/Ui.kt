package com.anapocket.auto

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume

data class UiVisualCapture(val visual: DetailVisual, val png: ByteArray? = null)

/**
 * The one boundary every tap, click, swipe and Back passes. Once a running task has been asked to stop, no new
 * UI action is dispatched, whichever caller forgot to check. Reading the screen, evidence and Home stay allowed.
 * Only while a run is active: a stop flag left from a run's safety latch must not block a later check-in.
 */
object UiStopGate {
    fun refuses(running:Boolean,stopRequested:Boolean)=running&&stopRequested
}
/** The common no-new-permission send seam used by existing Android actions. */
internal object ExistingUiInput {
    fun send(clear:()->Boolean,emit:()->Boolean):Boolean=clear()&&emit()
    /** Generic Back/launch is never part of the manual Tomorrow native-only port, even when it is live. */
    fun ordinaryNavigation(manualNative:Boolean,clear:()->Boolean,emit:()->Boolean):Boolean=
        !manualNative&&send(clear,emit)
}

/**
 * 无障碍 UI 操作封装：节点查找、点击（含父节点回溯与手势兜底）、滑动、启动应用、UI 树导出。
 */
class Ui(private val svc: AutoAccessibilityService) {

    /** Optional native-only navigation bound to the one manual TM engine instance, never to ad playback. */
    internal var manualNativeInput:(()->Boolean)?=null
    /** Scoped read-only veto at the existing physical action; null keeps other lanes exactly unchanged. */
    internal var existingInputFence:(()->Boolean)?=null
    private fun inputFenceClear()=existingInputFence?.invoke()!=false
    internal fun nativeInputOk()=manualNativeInput?.invoke()!=false
    internal fun scopedScroll(n:AccessibilityNodeInfo,action:Int,listOnly:Boolean=true):Boolean{
        if(manualNativeInput==null)return ExistingUiInput.send(::inputFenceClear){n.performAction(action)}
        return FixedScrollGate.perform(::actionAllowed,{
            val root=svc.rootInActiveWindow
            val w=svc.windows.filter{it.isActive||it.isFocused}.singleOrNull()
            w!=null&&w.type==android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION&&w.isFocused&&w.isActive&&
                root!=null&&root.packageName?.toString()==StartupPolicy.ANA&&root.windowId==w.id&&n.windowId==w.id&&
                n.refresh()&&n.isVisibleToUser&&n.isEnabled&&n.packageName?.toString()==StartupPolicy.ANA&&
                (!listOnly||n.viewIdResourceName==StartupPolicy.ANA+":id/list")&&svc.rootInActiveWindow?.windowId==w.id
        },{n.performAction(action)})
    }
    /** Stop first, then account safety (see [UiStopGate]). */
    private fun actionAllowed(): Boolean {
        if(!nativeInputOk()||!inputFenceClear())return false
        if (UiStopGate.refuses(AutoAccessibilityService.isRunning, AutoAccessibilityService.stopRequested)) {
            Logger.w("UI", "action refused: stop_requested reason=" + AutoAccessibilityService.stopReason)
            return false
        }
        return AccountSafety.authorize(svc)
    }

    companion object {
        /** 只打印一次窗口诊断，避免刷屏 */
        private var DEBUG_WINDOWS = true
    }


    /** Compose may retain virtual child bounds after a gesture; reacquire instead of reusing the stale cache. */
    fun refreshCache() {
        if (Build.VERSION.SDK_INT >= 33) runCatching { svc.clearCache() }
        else runCatching { svc.rootInActiveWindow?.refresh() }
    }
    fun root(): AccessibilityNodeInfo? = svc.rootInActiveWindow

    /** User-authorized DUMP read, ANA component only. No shell, bitmap, retained dump or background watcher. */
    suspend fun officialChallengeIdentity(): OfficialChallengeIdentity? {
        // Native BottomSheetDialog events replace the accessibility class name with a Dialog.
        // The scoped dump below, not that event label, must prove the actual resumed HomeActivity.
        fun native():Boolean {
            if(currentPackage()!=StartupPolicy.ANA)return false
            if(!AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))return true
            // Share AdUiClose's actual native-receipt authority over stale SDK Activity events.
            // The scoped diagnostic must additionally prove the resumed HomeActivity and exact IDs.
            val visible=foregroundNodes().filter{it.isVisibleToUser}
            return NativeChallengeReceiptPolicy.panel(currentPackage(),visible.mapNotNull{it.viewIdResourceName}.toSet(),visible.map{label(it)})
        }
        refreshCache();val window=root()?.windowId?:return null
        if(!native()||svc.checkSelfPermission("android.permission.DUMP")!=android.content.pm.PackageManager.PERMISSION_GRANTED)return null
        val result=kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO){
            var process:Process?=null
            try {
                process=ProcessBuilder("/system/bin/dumpsys","-t","8","activity","us.ana_pocket.ANAPocket/.views.home.HomeActivity").redirectErrorStream(true).start()
                val out=StringBuilder();val buffer=CharArray(4096)
                process.inputStream.bufferedReader().use{reader->
                    while(true){val n=reader.read(buffer);if(n<0)break;if(out.length+n>524288)return@withContext null;out.append(buffer,0,n)}
                }
                val exit=process.waitFor()
                if(exit!=0){Logger.w("OFFICIALID","ANA scoped diagnostic exit="+exit);null}
                else OfficialChallengeBinding.parse(out.toString()).also {
                    if (it == null) Logger.w("OFFICIALID","ANA active Fragment identity unavailable; timeout="+out.contains("DUMP TIMEOUT")+
                        " activity="+out.contains("ACTIVITY us.ana_pocket.ANAPocket/.views.home.HomeActivity ")+
                        " resumed="+out.contains("mResumed=true mStopped=false mFinished=false")+
                        " detail="+out.contains("ChallengeDetailFragment{")+
                        " parent="+out.contains("ChallengeDetailBottomSheetDialogFragment{")+" chars="+out.length)
                }
            }catch(e:Exception){Logger.w("OFFICIALID","ANA identity diagnostic failed: "+e.javaClass.simpleName);null}finally{process?.destroy()}
        }
        refreshCache()
        val stable=native()&&root()?.windowId==window
        if(result!=null&&!stable)Logger.w("OFFICIALID","ANA window changed during identity read; observation discarded")
        return result.takeIf{stable}
    }

    /**
     * 所有窗口的根节点。
     *
     * 为什么需要：ANA Pocket 的挑战详情是 BottomSheet，真机实测
     * rootInActiveWindow 只返回了说明文字所在的那一棵，
     * 参加按钮所在的 WebView 在另一个窗口里，导致「按钮不存在」。
     * 必须遍历 windows 才能拿全。
     */
    fun roots(): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>(4)
        try {
            for (w in svc.windows) {
                val r = try { w.root } catch (t: Throwable) { null } ?: continue
                out.add(r)
            }
        } catch (t: Throwable) {
            Logger.w("UI", "roots() failed: ${t.message}")
        }
        if (out.isEmpty()) root()?.let { out.add(it) }
        return out
    }

    fun snapshot(maxNodes: Int = 2000): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>(256)
        val rs = roots()
        // 注意：这里**不能**用 Thread.sleep 重试。
        // 无障碍服务的回调跑在主线程，阻塞会让 dispatchGesture 的滑动全部失效
        // （R12 实测：加了 sleep 后列表完全滚不动，discovered 从 20 掉到 0）。
        // 空树重试交给协程调用方用 delay() 处理。
        if (rs.isEmpty()) return out

        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || out.size >= maxNodes || depth > 40) return
            out.add(n)
            var i = 0
            while (i < n.childCount) {
                walk(n.getChild(i), depth + 1)
                i++
            }
        }
        for (r in rs) walk(r, 0)
        return out
    }

    /**
     * 逐窗口快照：详情识别必须保留 active/focused/layer，
     * 不能像 snapshot() 一样把前台详情和后台列表混成一个标签池。
     */
    fun detailWindows(maxNodesPerWindow: Int = 1200): List<DetailWindowData> {
        val out = ArrayList<DetailWindowData>(4)
        val windows = try { svc.windows } catch (t: Throwable) { emptyList() }
        for (w in windows) {
            val r = try { w.root } catch (t: Throwable) { null } ?: continue
            val labels = ArrayList<String>(64)
            var count = 0
            fun walk(n: AccessibilityNodeInfo?, depth: Int) {
                if (n == null || count >= maxNodesPerWindow || depth > 40) return
                count++
                val text = label(n)
                if (text.isNotEmpty()) labels.add(text)
                var i = 0
                while (i < n.childCount) {
                    walk(n.getChild(i), depth + 1)
                    i++
                }
            }
            walk(r, 0)
            out.add(
                DetailWindowData(
                    packageName = try { r.packageName?.toString().orEmpty() } catch (t: Throwable) { "" },
                    active = try { w.isActive } catch (t: Throwable) { false },
                    focused = try { w.isFocused } catch (t: Throwable) { false },
                    layer = try { w.layer } catch (t: Throwable) { 0 },
                    type = try { w.type } catch (t: Throwable) { 0 },
                    nodeCount = count,
                    labels = labels
                )
            )
        }
        return out
    }

    /** API 30+ 屏幕亮度探针；includePng 仅在诊断证据落盘时开启。 */
    suspend fun captureVisual(
        baseline: DetailVisual? = null,
        includePng: Boolean = false
    ): UiVisualCapture {
        MemoryTrace.imageRequested(includePng)
        if (Build.VERSION.SDK_INT < 30) {
            return UiVisualCapture(DetailVisual(error = "api<30"))
        }
        return captureVisualApi30(baseline, includePng)
    }

    @RequiresApi(30)
    private suspend fun captureVisualApi30(
        baseline: DetailVisual?,
        includePng: Boolean
    ): UiVisualCapture {
        return withTimeoutOrNull(1800L) {
            suspendCancellableCoroutine<UiVisualCapture> { cont ->
                try {
                    svc.takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        svc.mainExecutor,
                        object : AccessibilityService.TakeScreenshotCallback {
                            override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                                val buffer=result.hardwareBuffer
                                if(!cont.isActive){buffer.close();return}
                                var bitmap: Bitmap? = null
                                var hardware: Bitmap? = null
                                try {
                                    hardware = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                                    bitmap = hardware?.copy(Bitmap.Config.ARGB_8888, false)
                                    val bmp = bitmap
                                    if (bmp == null) {
                                        cont.resume(UiVisualCapture(DetailVisual(error = "bitmapCopyFailed")))
                                        return
                                    }
                                    MemoryTrace.bitmapAllocated(bmp.allocationByteCount)
                                    val visual = analyzeVisual(bmp, baseline)
                                    val png = if (includePng) {
                                        val stream = ByteArrayOutputStream()
                                        bmp.compress(Bitmap.CompressFormat.PNG, 100, stream)
                                        stream.toByteArray()
                                    } else null
                                    cont.resume(UiVisualCapture(visual, png))
                                } catch (t: Throwable) {
                                    if (cont.isActive) {
                                        cont.resume(UiVisualCapture(DetailVisual(error = t.javaClass.simpleName)))
                                    }
                                } finally {
                                    buffer.close()
                                    bitmap?.recycle()
                                    if (hardware != null && hardware != bitmap && !hardware.isRecycled) hardware.recycle()
                                }
                            }

                            override fun onFailure(errorCode: Int) {
                                if (cont.isActive) {
                                    cont.resume(UiVisualCapture(DetailVisual(error = "screenshotError:$errorCode")))
                                }
                            }
                        }
                    )
                } catch (t: Throwable) {
                    if (cont.isActive) {
                        cont.resume(UiVisualCapture(DetailVisual(error = t.javaClass.simpleName)))
                    }
                }
            }
        } ?: UiVisualCapture(DetailVisual(error = "screenshotTimeout"))
    }

    /** On-demand recognition only. Consumer may return scalar/bounds data, never retain the bitmap. */
    @RequiresApi(30)
    suspend fun <T> inspectBitmap(onFailure:((Int)->Unit)?=null,inspect:(Bitmap)->T):T? {
        if(Build.VERSION.SDK_INT<30)return null
        MemoryTrace.imageRequested(false)
        return withTimeoutOrNull(1800L){suspendCancellableCoroutine<T?>{cont->
            try{svc.takeScreenshot(Display.DEFAULT_DISPLAY,svc.mainExecutor,object:AccessibilityService.TakeScreenshotCallback{
                override fun onSuccess(result:AccessibilityService.ScreenshotResult){
                    val buffer=result.hardwareBuffer;var hardware:Bitmap?=null;var bitmap:Bitmap?=null
                    try{
                        if(!cont.isActive)return
                        hardware=Bitmap.wrapHardwareBuffer(buffer,result.colorSpace);bitmap=hardware?.copy(Bitmap.Config.ARGB_8888,false)
                        val image=bitmap
                        if(image==null){if(cont.isActive)cont.resume(null);return}
                        MemoryTrace.bitmapAllocated(image.allocationByteCount)
                        val value=inspect(image)
                        if(cont.isActive)cont.resume(value)
                    }catch(t:Exception){if(cont.isActive)cont.resume(null)}
                    finally{bitmap?.recycle();hardware?.recycle();buffer.close()}
                }
                override fun onFailure(errorCode:Int){onFailure?.invoke(errorCode);if(cont.isActive)cont.resume(null)}
            })}catch(t:Exception){if(cont.isActive)cont.resume(null)}
        }}
    }

    private fun analyzeVisual(bitmap: Bitmap, baseline: DetailVisual?): DetailVisual {
        val w = bitmap.width
        val h = bitmap.height
        val step = 8
        var allSum = 0.0
        var allCount = 0
        var topSum = 0.0
        var topCount = 0
        var bottomSum = 0.0
        var bottomCount = 0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val c = bitmap.getPixel(x, y)
                val luma = 0.2126 * ((c shr 16) and 0xff) +
                    0.7152 * ((c shr 8) and 0xff) + 0.0722 * (c and 0xff)
                allSum += luma
                allCount++
                if (y < h * 0.45) {
                    topSum += luma
                    topCount++
                } else if (y > h * 0.55) {
                    bottomSum += luma
                    bottomCount++
                }
                x += step
            }
            y += step
        }
        val mean = if (allCount > 0) allSum / allCount else 0.0
        val top = if (topCount > 0) topSum / topCount else 0.0
        val bottom = if (bottomCount > 0) bottomSum / bottomCount else 0.0
        val dimmed = baseline?.available == true && baseline.meanLuma - mean > 30.0
        val contrastSheet = bottom > 200.0 && bottom - top > 45.0
        val blankLightSheet = top > 210.0 && bottom > 225.0
        return DetailVisual(
            available = true,
            meanLuma = mean,
            topLuma = top,
            bottomLuma = bottom,
            dimmed = dimmed,
            sheetVisible = contrastSheet || blankLightSheet || (dimmed && bottom > 200.0)
        )
    }

    /** 当前 active/focused 的最高层窗口；没有焦点信息时取 layer 最高者。 */
    fun foregroundWindow(): DetailWindowData? {
        val windows = detailWindows()
        return windows.filter { it.active || it.focused }.maxByOrNull { it.layer }
            ?: windows.maxByOrNull { it.layer }
    }

    /** Exact active root; never fall back to a hidden window of the requested package. */
    fun foregroundNodes(): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        fun visit(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 40 || out.size >= 2000) return
            out.add(n)
            for (i in 0 until n.childCount) visit(n.getChild(i), depth + 1)
        }
        visit(root(), 0)
        return out
    }

    fun foregroundLabels(): List<String> = foregroundWindow()?.labels ?: emptyList()

    fun label(n: AccessibilityNodeInfo): String {
        val t = n.text?.toString()?.trim().orEmpty()
        if (t.isNotEmpty()) return t
        return n.contentDescription?.toString()?.trim().orEmpty()
    }

    private fun boundsOf(n: AccessibilityNodeInfo): Rect {
        val r = Rect()
        n.getBoundsInScreen(r)
        return r
    }

    fun find(
        candidates: List<String>,
        exact: Boolean = false,
        minTop: Int = 0,
        maxTop: Int = Int.MAX_VALUE
    ): AccessibilityNodeInfo? {
        if (candidates.isEmpty()) return null
        val nodes = snapshot()
        for (c in candidates) {
            if (c.isBlank()) continue
            val hit = nodes.firstOrNull { n ->
                val l = label(n)
                if (l.isEmpty()) {
                    false
                } else {
                    val matched = if (exact) l == c else l.contains(c, ignoreCase = true)
                    if (!matched) {
                        false
                    } else {
                        val r = boundsOf(n)
                        r.top >= minTop && r.top <= maxTop
                    }
                }
            }
            if (hit != null) return hit
        }
        return null
    }

    fun findByRegex(pattern: Regex, minTop: Int = 0, maxTop: Int = Int.MAX_VALUE): AccessibilityNodeInfo? {
        return snapshot().firstOrNull { n ->
            val l = label(n)
            if (l.isEmpty() || !pattern.containsMatchIn(l)) {
                false
            } else {
                val r = boundsOf(n)
                r.top >= minTop && r.top <= maxTop
            }
        }
    }

    /**
     * 用系统 API 在整棵树里按文本查找（大小写不敏感的包含匹配）。
     *
     * 为什么需要它：ANA Pocket 的挑战详情页是 WebView 弹层，节点数量极大，
     * 自建的 snapshot 递归会因上限被截断，导致底部按钮（「または 10pt に参加」）
     * 根本不在返回结果里。findAccessibilityNodeInfosByText 由系统遍历，
     * 不受我们自己的数量/深度限制。
     */
    fun findByText(text: String): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>()
        for (r in roots()) {
            try {
                r.findAccessibilityNodeInfosByText(text)?.let { out.addAll(it) }
            } catch (t: Throwable) {
                Logger.w("UI", "findByText('$text') failed: ${t.message}")
            }
        }
        return out
    }

    /**
     * 标准无障碍滚动。
     *
     * 真机实测：ANA Pocket 详情页 BottomSheet 对 dispatchGesture 合成滑动**不响应**
     * （树里 bounds 完全不变），但系统 input swipe 能滚。因此优先用
     * ACTION_SCROLL_FORWARD，让目标 View 自己处理滚动。
     */
    fun scrollForward(pkg: String? = null): Boolean {
        val nodes = if (pkg != null) activeNodes(pkg = pkg) else snapshot()
        val scrollables = nodes.filter { it.isScrollable && it.isVisibleToUser && it.childCount > 0 }
        if (scrollables.isEmpty()) {
            Logger.w("UI", "scrollForward: no scrollable node")
            return false
        }
        // 优先 RecyclerView（挑战列表主体），否则取可视面积最大的那个，
        // 避免滚到外层容器或小尺寸横向 chip 列表。
        val target = scrollables.firstOrNull {
            it.className?.toString()?.contains("RecyclerView") == true
        } ?: scrollables.maxByOrNull {
            val r = boundsOf(it)
            r.width().toLong() * r.height()
        } ?: return false
        val cls = target.className?.toString()?.substringAfterLast('.') ?: "?"
        val r = boundsOf(target)
        val ok=inputFenceClear()&&target.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        Logger.i("UI", "scrollForward on $cls [${r.top}..${r.bottom}] -> $ok")
        return ok
    }

    /**
     * 选「真正要操作的那个窗口」的根节点。
     *
     * rootInActiveWindow 并不可靠：真机实测（2026-10-26）在 ANA 挑战页上
     * 它只返回了 80-183 个节点（状态栏/overlay），而目标 App 的窗口在
     * windows 里另有 456 个节点。传入 pkg 时优先取包名匹配的窗口。
     */
    private fun pickRoot(pkg: String?): AccessibilityNodeInfo? {
        if (pkg != null) {
            val hit = try {
                svc.windows.firstOrNull { w ->
                    val p = try { w.root?.packageName?.toString() } catch (t: Throwable) { null }
                    p == pkg
                }?.root
            } catch (t: Throwable) {
                null
            }
            if (hit != null) return hit
        }
        return root()
    }

    /**
     * 只读**前台窗口**的文本标签。
     *
     * 为什么需要：roots() 会把所有窗口都遍历进来，其中包含未销毁的后台窗口。
     * 真机实测（2026-10-26）：停在「所有ポイント」明细页时，roots() 仍能读到
     * 后台チャレンジ页的「参加可能」，导致 hasJoinableTab() 误判成「已在列表页」，
     * 于是扫描的是积分明细页 → discovered=0。
     * 页面类型判断必须只看前台窗口。
     */
    /**
     * 只读**前台窗口**的节点对象（含坐标，可用于点击）。
     *
     * 列表扫描必须用它：snapshot() 会把后台残留窗口（例如误触打开的
     * 「所有ポイント」明细）的节点也带进来，实测导致扫描到的是别的页面内容。
     */
    fun activeNodes(
        maxNodes: Int = 1200,
        maxDepth: Int = 40,
        pkg: String? = null,
        foregroundOnly:Boolean=false
    ): List<AccessibilityNodeInfo> {
        val out = ArrayList<AccessibilityNodeInfo>(256)
        val r = if(foregroundOnly&&pkg!=null){
            val foreground=root()?:return out
            if(foreground.packageName?.toString()!=pkg)return out
            val ws=runCatching{svc.windows.toList()}.getOrDefault(emptyList())
            val descriptions=ws.mapIndexed{i,w->NavigationWindow(i,runCatching{w.root?.packageName?.toString()}.getOrNull().orEmpty(),w.isActive,w.isFocused,w.layer)}
            NavigationWindowPolicy.choose(pkg,foreground.packageName?.toString(),descriptions)?.let{ws[it].root}?:foreground
        }else pickRoot(pkg)
        if(r==null)return out
        if (DEBUG_WINDOWS) {
            DEBUG_WINDOWS = false
            try {
                Logger.i("UI", "windows=${svc.windows.size} want=$pkg")
                for ((i, w) in svc.windows.withIndex()) {
                    val rr = try { w.root } catch (t: Throwable) { null }
                    val pn = try { rr?.packageName?.toString() } catch (t: Throwable) { null }
                    var cnt = 0
                    fun count(n: AccessibilityNodeInfo?, d: Int) {
                        if (n == null || d > 12) return
                        cnt++
                        var j = 0
                        while (j < n.childCount) { count(n.getChild(j), d + 1); j++ }
                    }
                    count(rr, 0)
                    Logger.i("UI", "  win[$i] pkg=$pn nodes~$cnt")
                }
            } catch (t: Throwable) {
                Logger.w("UI", "window dump failed: ${t.message}")
            }
        }
        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || out.size >= maxNodes || d > maxDepth) return
            out.add(n)
            var i = 0
            while (i < n.childCount) {
                walk(n.getChild(i), d + 1)
                i++
            }
        }
        walk(r, 0)
        return out
    }

    fun activeLabels(maxDepth: Int = 40, pkg: String? = null): List<String> {
        val r = pickRoot(pkg) ?: return emptyList()
        val out = ArrayList<String>(128)
        fun walk(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > maxDepth) return
            val l = label(n)
            if (l.isNotEmpty()) out.add(l)
            var i = 0
            while (i < n.childCount) {
                walk(n.getChild(i), d + 1)
                i++
            }
        }
        walk(r, 0)
        return out
    }

    fun currentPackage(): String? = root()?.packageName?.toString()

    /**
     * 屏幕尺寸。
     *
     * 必须用 displayMetrics，**不能**用 rootInActiveWindow 的 bounds：
     * 真机实测（2026-10-26）rootInActiveWindow 有时返回状态栏等小窗口，
     * 高度只有几十像素，按它算出的滑动/点击坐标全错，
     * 会把页面误切到顶部别的 tab（チャレンジ → ボーナス）。
     */
    fun screenSize(): Pair<Int, Int> {
        val dm = svc.resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    suspend fun waitFor(
        candidates: List<String>,
        timeoutMs: Long,
        intervalMs: Long = 300,
        minTop: Int = 0,
        maxTop: Int = Int.MAX_VALUE
    ): AccessibilityNodeInfo? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val n = find(candidates, false, minTop, maxTop)
            if (n != null) return n
            delay(intervalMs)
        }
        return null
    }

    suspend fun click(n: AccessibilityNodeInfo): Boolean {
        if(!actionAllowed())return false
        var cur: AccessibilityNodeInfo? = n
        var guard = 0
        while (cur != null && guard < 10) {
            if(!inputFenceClear())return false
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            cur = cur.parent
            guard++
        }
        val r = boundsOf(n)
        if (r.width() <= 0 || r.height() <= 0) return false
        return tap(r.centerX(), r.centerY())
    }

    /**
     * 只做语义点击（performAction(ACTION_CLICK)），不做坐标兜底。
     *
     * 用途：详情页的「Npt に参加」被广告横幅盖住，坐标点击必然落到广告上。
     * 语义点击不经过屏幕坐标，可绕过遮挡。
     */
    fun clickSemantic(n: AccessibilityNodeInfo): Boolean {
        if(!actionAllowed())return false
        var cur: AccessibilityNodeInfo? = n
        var guard = 0
        while (cur != null && guard < 8) {
            if (cur.isClickable) {
                val ok=inputFenceClear()&&cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                if (ok) {
                    Logger.i("UI", "semantic click ok on '${label(cur).take(20)}'")
                    return true
                }
            }
            cur = cur.parent
            guard++
        }
        return false
    }

    data class ObservedTapResult(val dispatched:Boolean,val completed:Boolean?,val detail:String)
    suspend fun tapObserved(x:Int,y:Int,mayDispatch:(()->Boolean)?=null):ObservedTapResult =
        tapObservedImpl(x,y,null,mayDispatch)
    internal suspend fun tapObservedOwned(x:Int,y:Int,owner:UiOwnership.Token,mayDispatch:()->Boolean):ObservedTapResult =
        tapObservedImpl(x,y,owner,mayDispatch)
    internal suspend fun tapObservedOwnedAtBoundary(x:Int,y:Int,owner:UiOwnership.Token,mayDispatch:()->Boolean,
        atBoundary:(()->Boolean,()->Boolean)->Boolean):ObservedTapResult=tapObservedImpl(x,y,owner,mayDispatch,atBoundary)
    private suspend fun tapObservedImpl(x:Int,y:Int,owner:UiOwnership.Token?,mayDispatch:(()->Boolean)?,
        atBoundary:((()->Boolean,()->Boolean)->Boolean)?=null):ObservedTapResult {
        if(!actionAllowed())return ObservedTapResult(false,false,"account_safety_blocked")
        val gesture=GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(Path().apply{moveTo(x.toFloat(),y.toFloat())},0,60)).build()
        var accepted=false
        return withTimeoutOrNull(3000L){
            suspendCancellableCoroutine<ObservedTapResult>{cont->
                fun native()=svc.dispatchGesture(gesture,object:AccessibilityService.GestureResultCallback(){
                        override fun onCompleted(d:GestureDescription?){refreshCache();if(cont.isActive)cont.resume(ObservedTapResult(true,true,"onCompleted"))}
                        override fun onCancelled(d:GestureDescription?){refreshCache();if(cont.isActive)cont.resume(ObservedTapResult(true,false,"onCancelled"))}
                    },null)
                // Keep checks before arming any Join/Boost attempt. emit remains the Android call.
                fun safePoint()=NativeSystemBars.safeTap(svc,x,y)
                fun send()=ExistingUiInput.send(::inputFenceClear){
                    if(atBoundary!=null&&mayDispatch!=null)
                        atBoundary({safePoint()&&actionAllowed()&&inputFenceClear()&&mayDispatch()},::native) else native()
                }
                accepted=if(mayDispatch==null)safePoint()&&send()
                    else synchronized(ReliableLedger){
                        if(owner==null)safePoint()&&mayDispatch()&&send()
                        else synchronized(AccountSafetyStore){
                            var entered=false
                            val live=CheckinRuntime.ownership.action(owner,android.os.SystemClock.elapsedRealtime(),false){
                                if(safePoint()&&mayDispatch())entered=send()
                            }
                            live&&entered
                        }
                    }
                if(!accepted&&cont.isActive)cont.resume(ObservedTapResult(false,false,"dispatch_rejected"))
            }
        }?:ObservedTapResult(accepted,null,"callback_timeout")
    }

    /**
     * Codex review A5: the last stop check ([mayDispatch]) and the dispatch of one tap happen under the lock
     * [AutoAccessibilityService.requestStop] takes, so a stop either comes before the check or after the dispatch.
     * True once Android accepted the gesture: that is a sent tap, whatever its completion callback says later.
     */
    fun tapSent(x:Int,y:Int,mayDispatch:()->Boolean):Boolean {
        if(!actionAllowed())return false
        val gd=GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(Path().apply{moveTo(x.toFloat(),y.toFloat())},0,60)).build()
        return synchronized(ReliableLedger){inputFenceClear()&&NativeSystemBars.safeTap(svc,x,y)&&mayDispatch()&&svc.dispatchGesture(gd,null,null)}
    }
    /** [clickSemantic] with the same stop/dispatch serialization as [tapSent]. */
    /** Exact existing native action only: unlike clickSemanticSent, cannot climb to a different clickable ancestor. */
    fun clickExactSemanticSent(n:AccessibilityNodeInfo,mayDispatch:()->Boolean):Boolean = synchronized(ReliableLedger){
        actionAllowed()&&n.refresh()&&n.isVisibleToUser&&n.isEnabled&&n.isClickable&&
            inputFenceClear()&&mayDispatch()&&ExistingUiInput.send(::inputFenceClear){n.performAction(AccessibilityNodeInfo.ACTION_CLICK)}
    }

    /** One exact local node while the same admitted UI token and the STOP/safety fences still own input. */
    internal fun clickExactSemanticOwned(n:AccessibilityNodeInfo,owner:UiOwnership.Token,mayDispatch:()->Boolean):Boolean=
        exactSemanticOwned(n,owner,mayDispatch){_,emit->emit()}

    internal fun clickExactSemanticOwnedAtBoundary(n:AccessibilityNodeInfo,owner:UiOwnership.Token,mayDispatch:()->Boolean,
        atBoundary:(()->Boolean,()->Boolean)->Boolean):Boolean=exactSemanticOwned(n,owner,mayDispatch,atBoundary)

    private fun exactSemanticOwned(n:AccessibilityNodeInfo,owner:UiOwnership.Token,mayDispatch:()->Boolean,
        atBoundary:(()->Boolean,()->Boolean)->Boolean):Boolean=
        synchronized(ReliableLedger){synchronized(AccountSafetyStore){
            var sent=false
            val owned=CheckinRuntime.ownership.action(owner,android.os.SystemClock.elapsedRealtime(),false){
                if(actionAllowed()&&n.refresh()&&n.isVisibleToUser&&n.isEnabled&&n.isClickable&&inputFenceClear()&&mayDispatch())
                    sent=ExistingUiInput.send(::inputFenceClear){atBoundary(
                        {actionAllowed()&&inputFenceClear()&&mayDispatch()},
                        {n.performAction(AccessibilityNodeInfo.ACTION_CLICK)})}
            }
            owned&&sent
        }}
    fun clickSemanticSent(n:AccessibilityNodeInfo,mayDispatch:()->Boolean):Boolean {
        if(!actionAllowed())return false
        var cur:AccessibilityNodeInfo?=n;var guard=0
        while(cur!=null&&guard<8){
            val c=cur
            if(c.isClickable)return synchronized(ReliableLedger){inputFenceClear()&&mayDispatch()&&c.performAction(AccessibilityNodeInfo.ACTION_CLICK)}
            cur=c.parent;guard++
        }
        return false
    }

    suspend fun tap(x: Int, y: Int): Boolean {
        if(!actionAllowed())return false
        val path = Path().apply { moveTo(x.toFloat(), y.toFloat()) }
        val gd = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 60))
            .build()
        return withTimeoutOrNull(3000L) {
            suspendCancellableCoroutine<Boolean> { cont ->
                val ok=NativeSystemBars.safeTap(svc,x,y)&&inputFenceClear()&&svc.dispatchGesture(
                    gd,
                    object : AccessibilityService.GestureResultCallback() {
                        override fun onCompleted(d: GestureDescription?) {
                            refreshCache()
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onCancelled(d: GestureDescription?) {
                            if (cont.isActive) cont.resume(false)
                        }
                    },
                    null
                )
                if (!ok && cont.isActive) cont.resume(false)
            }
        } ?: false
    }

    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 320,dispatchOwned:((()->Boolean)->Boolean)?=null): Boolean {
        if(!actionAllowed())return false
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            lineTo(x2.toFloat(), y2.toFloat())
        }
        val gd = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        return withTimeoutOrNull(4000L) {
            suspendCancellableCoroutine<Boolean> { cont ->
                fun send()=inputFenceClear()&&svc.dispatchGesture(
                    gd,
                    object : AccessibilityService.GestureResultCallback() {
                        override fun onCompleted(d: GestureDescription?) {
                            refreshCache()
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onCancelled(d: GestureDescription?) {
                            if (cont.isActive) cont.resume(false)
                        }
                    },
                    null
                )
                val ok=dispatchOwned?.invoke(::send)?:send()
                if (!ok && cont.isActive) cont.resume(false)
            }
        } ?: false
    }

    /**
     * 慢速多点滑动手势。
     *
     * 真机实测：320-480ms 的直线 swipe 在 ANA Pocket 的 BottomSheet 上
     * 完全不生效（树里 bounds 一点不变），而系统 `input swipe` 能滚。
     * 差异在于合成手势的采样点太少、太快，WebView 判定为 fling 后丢弃。
     * 这里把 duration 拉到 1.5s，并在路径上插 24 个中间点，
     * 尽量贴近真实手指拖动。
     */
    suspend fun swipeSlow(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long = 1500): Boolean {
        if(!actionAllowed())return false
        val steps = 24
        val path = Path().apply {
            moveTo(x1.toFloat(), y1.toFloat())
            for (i in 1..steps) {
                lineTo(
                    x1 + (x2 - x1) * i / steps.toFloat(),
                    y1 + (y2 - y1) * i / steps.toFloat()
                )
            }
        }
        val gd = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        val ok = withTimeoutOrNull(durationMs + 3000) {
            suspendCancellableCoroutine<Boolean> { cont ->
                val dispatched=inputFenceClear()&&svc.dispatchGesture(
                    gd,
                    object : AccessibilityService.GestureResultCallback() {
                        override fun onCompleted(d: GestureDescription?) {
                            refreshCache()
                            if (cont.isActive) cont.resume(true)
                        }

                        override fun onCancelled(d: GestureDescription?) {
                            if (cont.isActive) cont.resume(false)
                        }
                    },
                    null
                )
                if (!dispatched && cont.isActive) cont.resume(false)
            }
        } ?: false
        Logger.i("UI", "swipeSlow ($x1,$y1)->($x2,$y2) ${durationMs}ms -> $ok")
        return ok
    }

    suspend fun clickText(candidates: List<String>, timeoutMs: Long = 3000L): Boolean {
        val n = waitFor(candidates, timeoutMs) ?: return false
        return click(n)
    }

    fun back(): Boolean = ExistingUiInput.ordinaryNavigation(manualNativeInput!=null,
        {actionAllowed()&&inputFenceClear()}){svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)}

    /** Recovery only. Ordinary navigation keeps the existing Back behavior. */
    internal fun recoveryGlobal(action:Int,owner:UiOwnership.Token,confirmedSnapshot:()->Boolean):Boolean =
        synchronized(ReliableLedger){synchronized(AccountSafetyStore){
            var sent=false
            val owned=CheckinRuntime.ownership.action(owner,android.os.SystemClock.elapsedRealtime(),false){
                if(manualNativeInput==null&&actionAllowed()&&inputFenceClear()&&confirmedSnapshot())
                    sent=ExistingUiInput.send({inputFenceClear()&&confirmedSnapshot()}){svc.performGlobalAction(action)}
            }
            owned&&sent
        }}

    /** An existing native list's own semantic scroll. No Back, gesture, parent or launch fallback. */
    internal fun ownedNativeListScroll(node:AccessibilityNodeInfo,owner:UiOwnership.Token,action:Int,
        verifiedScene:()->Boolean):Boolean = synchronized(ReliableLedger){synchronized(AccountSafetyStore){
        var sent=false
        val held=CheckinRuntime.ownership.action(owner,android.os.SystemClock.elapsedRealtime(),false){
            if(action in setOf(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.id)&&actionAllowed()&&verifiedScene()&&
                node.refresh()&&node.isVisibleToUser&&node.isEnabled&&node.packageName?.toString()==StartupPolicy.ANA&&
                node.viewIdResourceName==StartupPolicy.ANA+":id/list"&&node.actionList.any{it.id==action}&&verifiedScene())
                sent=node.performAction(action)
        }
        held&&sent
    }}

    /** Standard launcher intent only; exact recovery ownership and verified Recents are checked at emission. */
    internal fun recoveryLaunch(owner:UiOwnership.Token,intent:Intent,verifiedRecents:()->Boolean):Long? =
        synchronized(ReliableLedger){synchronized(AccountSafetyStore){
            var sent:Long?=null
            val held=CheckinRuntime.ownership.action(owner,android.os.SystemClock.elapsedRealtime(),false){
                if(manualNativeInput==null&&actionAllowed()&&inputFenceClear()&&verifiedRecents()){
                    val edge=android.os.SystemClock.uptimeMillis()
                    try {OrdinaryAndroidEntry.send(svc,intent);sent=edge}
                    catch(e:RuntimeException){Logger.w("UI","protected_recovery_launch_not_confirmed type="+e.javaClass.simpleName)}
                }
            }
            sent.takeIf{held}
        }}

    fun home():Boolean=ExistingUiInput.send(::inputFenceClear){svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)}

    fun launchApp(pkg: String): Boolean {
        if(manualNativeInput!=null||!inputFenceClear())return false
        return try {
            if(pkg==StartupPolicy.ANA){
                val i=OrdinaryAndroidEntry.anaIntent(svc,OrdinaryAndroidEntry.Launch.ORIGINAL_DAILY)?:return false
                ExistingUiInput.ordinaryNavigation(manualNativeInput!=null,::inputFenceClear){OrdinaryAndroidEntry.send(svc,i);true}
            }else{
                val i=svc.packageManager.getLaunchIntentForPackage(pkg)?:return false
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                ExistingUiInput.ordinaryNavigation(manualNativeInput!=null,::inputFenceClear){svc.startActivity(i);true}
            }
        } catch (t: Throwable) {
            Logger.e("UI", "launchApp failed: ${t.message}", t)
            false
        }
    }

    /** 导出当前窗口可读节点，用于真机调试与证据留存 */
    fun dump(depth: Int = 30): String {
        val sb = StringBuilder()
        val rs = roots()
        if (rs.isEmpty()) return "(no root)"
        fun walk(n: AccessibilityNodeInfo, d: Int) {
            if (d > depth) return
            val l = label(n)
            if (l.isNotEmpty()) {
                val cls = n.className?.toString()?.substringAfterLast('.') ?: "?"
                val b = boundsOf(n)
                sb.append("  ".repeat(d))
                    .append(cls).append(" '").append(l).append("' ")
                    .append('[').append(b.left).append(',').append(b.top).append("][")
                    .append(b.right).append(',').append(b.bottom).append("]\n")
            }
            var i = 0
            while (i < n.childCount) {
                val c = n.getChild(i)
                if (c != null) walk(c, d + 1)
                i++
            }
        }
        for ((idx, r) in rs.withIndex()) {
            sb.append("--- window #").append(idx).append(" ---\n")
            walk(r, 0)
        }
        return sb.toString()
    }
}
