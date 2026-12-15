package com.anapocket.auto

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import kotlinx.coroutines.delay

/** Independent observation. Never reads or writes the playing, receipt or quota-admission stores. */
internal class DailyAdCounterObserver(
    private val nativeRead: (Session) -> Sample,
    private val waitForFreshSample: suspend () -> Unit,
) {
    data class Session(val day: String, val run: String, val generation: Long)
    data class Frame(val session: Session, val window: Int, val counterBounds: String, val count: Int, val elapsed: Long)
    enum class Rejected {
        WRONG_DAY, OWNER, NO_OFFICIAL_PAGE, WINDOW, OBSCURED, COUNTER_MISSING,
        COUNTER_AMBIGUOUS, OUT_OF_RANGE, UNSTABLE, STALE, REGRESSION, READ_FAILED
    }
    sealed interface Sample {
        data class Read(val frame: Frame) : Sample
        data class RejectedSample(val reason: Rejected) : Sample
    }
    sealed interface Result {
        // quotaObserved reports a fact, not safe-to-leave, an ACK, or a playback permission.
        data class Observed(val frame: Frame) : Result {
            val count: Int get() = frame.count
            val quotaObserved: Boolean get() = frame.count == 25
            val evidenceId: String get() = with(frame) { "${session.day}:${session.run}:${session.generation}:$window:$elapsed" }
        }
        data class Unavailable(val reason: Rejected) : Result
    }

    // A display/evidence projection in this observer's process only; loses all authority on restart.
    private var last: Frame? = null

    suspend fun observe(session: Session): Result {
        val first = sample(session)
        if (first !is Sample.Read) return unavailable(first)
        waitForFreshSample()
        val second = sample(session)
        if (second !is Sample.Read) return unavailable(second)
        return commit(session, first.frame, second.frame)
    }

    @Synchronized private fun commit(session: Session, first: Frame, second: Frame): Result {
        val verified = sample(session)
        if (verified !is Sample.Read) return unavailable(verified)
        val frame = verified.frame
        fun reject(r: Rejected) = Result.Unavailable(r)
        if (listOf(first, second, frame).any { it.session.day != session.day }) return reject(Rejected.WRONG_DAY)
        if (listOf(first, second, frame).any { it.session != session }) return reject(Rejected.OWNER)
        if (listOf(first, second).any { it.window != frame.window || it.counterBounds != frame.counterBounds })
            return reject(Rejected.WINDOW)
        if (listOf(first, second, frame).any { it.count !in 0..25 }) return reject(Rejected.OUT_OF_RANGE)
        if (second.elapsed - first.elapsed < 600 || frame.elapsed < second.elapsed ||
            frame.elapsed - first.elapsed > 3_000) return reject(Rejected.STALE)
        if (listOf(first, second).any { it.count != frame.count }) return reject(Rejected.UNSTABLE)
        val prior = last?.takeIf { it.session.day == session.day }
        if (prior != null && frame.elapsed < prior.elapsed) return reject(Rejected.STALE)
        if (prior != null && frame.count < prior.count) return reject(Rejected.REGRESSION)
        last = frame
        return Result.Observed(frame)
    }

    private fun sample(session: Session): Sample = try {
        nativeRead(session)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (_: RuntimeException) {
        Sample.RejectedSample(Rejected.READ_FAILED)
    }

    private fun unavailable(sample: Sample): Result = Result.Unavailable((sample as Sample.RejectedSample).reason)

    companion object {
        fun currentOfficialPage(svc: AutoAccessibilityService): DailyAdCounterObserver {
            val native = NativeDailyAdCounter(svc)
            return DailyAdCounterObserver(native::read) { delay(750) }
        }
    }
}

/** Acquisition only from the existing foreground page; no clicks/launch, close, refresh-tab or recovery. */
private class NativeDailyAdCounter(private val svc: AutoAccessibilityService) {
    private val ui = Ui(svc)
    private val driver = AdUiClose(svc)
    private val keyguard = svc.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
    private val overlayIds = setOf("message", "button1", "title_join", "title_count", "button_see_ad",
        "design_bottom_sheet", "image_close")

    fun read(session: DailyAdCounterObserver.Session): DailyAdCounterObserver.Sample {
        fun reject(reason: DailyAdCounterObserver.Rejected) = DailyAdCounterObserver.Sample.RejectedSample(reason)
        val t = CheckinRuntime.ownership.owner() ?: return reject(DailyAdCounterObserver.Rejected.OWNER)
        fun validOwner() = t.app == "ANA" && t.run == session.run && t.generation == session.generation &&
            AutoAccessibilityService.currentRunId == session.run &&
            CheckinRuntime.ownership.valid(t, SystemClock.elapsedRealtime()) &&
            AutoAccessibilityService.isConnected() && !AutoAccessibilityService.stopRequested
        if (TokyoDate.of() != session.day) return reject(DailyAdCounterObserver.Rejected.WRONG_DAY)
        if (!validOwner()) return reject(DailyAdCounterObserver.Rejected.OWNER)
        if (keyguard.isKeyguardLocked || AccountSafetyStore.pending(svc) != null || driver.isRecoverableSurface())
            return reject(DailyAdCounterObserver.Rejected.OBSCURED)
        ui.refreshCache()
        if (ui.currentPackage() != StartupPolicy.ANA ||
            AutoAccessibilityService.foregroundActivity != MaxBoostDialogPolicy.ACTIVITY)
            return reject(DailyAdCounterObserver.Rejected.NO_OFFICIAL_PAGE)
        val id = ui.root()?.windowId?.takeIf { it >= 0 } ?: return reject(DailyAdCounterObserver.Rejected.WINDOW)
        val nodes = ui.foregroundNodes().filter { it.isVisibleToUser }
        if (nodes.any { it.windowId != id || it.packageName?.toString() != StartupPolicy.ANA })
            return reject(DailyAdCounterObserver.Rejected.WINDOW)
        val labels = nodes.map(ui::label)
        if (nodes.any { it.viewIdResourceName?.substringAfterLast('/') in overlayIds } ||
            AdSignals.error(labels) || AdSignals.receipt(labels) || ChallengeSignals.dialog(labels) || MaxBoostCoordinator.visible(svc))
            return reject(DailyAdCounterObserver.Rejected.OBSCURED)
        val value = DailyAdNativeCounter.pick(nodes.map { node ->
            val bounds = Rect().also(node::getBoundsInScreen)
            DailyAdNativeCounter.Node(ui.label(node), node.className?.toString().orEmpty(), bounds.left,
                bounds.top, bounds.right, bounds.bottom)
        })
        if (value is DailyAdNativeCounter.Missing) return reject(value.reason)
        val reading = value as DailyAdNativeCounter.Found
        val r = reading.row.let { Rect(it.left, it.top, it.right, it.bottom) }
        val windows = svc.windows
        val own = windows.singleOrNull { it.id == id && it.isActive && it.isFocused }
            ?: return reject(DailyAdCounterObserver.Rejected.WINDOW)
        if (r.isEmpty || windows.any { w -> w.id != id && (w.isActive || w.isFocused ||
            w.layer >= own.layer && Rect.intersects(r, Rect().also(w::getBoundsInScreen))) })
            return reject(DailyAdCounterObserver.Rejected.OBSCURED)
        if (TokyoDate.of() != session.day) return reject(DailyAdCounterObserver.Rejected.WRONG_DAY)
        if (!validOwner()) return reject(DailyAdCounterObserver.Rejected.OWNER)
        if (ui.root()?.windowId != id || ui.currentPackage() != StartupPolicy.ANA ||
            AutoAccessibilityService.foregroundActivity != MaxBoostDialogPolicy.ACTIVITY)
            return reject(DailyAdCounterObserver.Rejected.WINDOW)
        return DailyAdCounterObserver.Sample.Read(DailyAdCounterObserver.Frame(session, id,
            r.flattenToString(), reading.count, SystemClock.elapsedRealtime()))
    }
}

/** Geometry binds the visible native caption and value; never concatenate the whole window. */
internal object DailyAdNativeCounter {
    private const val caption = "\u4eca\u65e5\u306e\u8996\u8074\u6e08\u307f\u56de\u6570"
    private val captionOnly = Regex("^" + caption + "\\s*[:\uff1a]?$")
    private val ratio = Regex("^(\\d+)\\s*/\\s*25$")
    private val combined = Regex("^" + caption + "\\s*[:\uff1a]?\\s*(\\d+)\\s*/\\s*25$")
    data class Node(val label: String, val clazz: String, val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val valid get() = clazz == "android.widget.TextView" && left < right && top < bottom
    }
    sealed interface Pick
    data class Found(val count: Int, val row: Node) : Pick
    data class Missing(val reason: DailyAdCounterObserver.Rejected) : Pick

    fun pick(nodes: List<Node>): Pick {
        fun reject(reason: DailyAdCounterObserver.Rejected) = Missing(reason)
        val labels = nodes.filter { caption in it.label }
        if (labels.size > 1) return reject(DailyAdCounterObserver.Rejected.COUNTER_AMBIGUOUS)
        val a = labels.singleOrNull()?.takeIf { it.valid }
            ?: return reject(DailyAdCounterObserver.Rejected.COUNTER_MISSING)
        val adjacent = nodes.filter { n -> n.valid && n.left in a.right..(a.right + (a.bottom - a.top) / 2) &&
            minOf(n.bottom, a.bottom) - maxOf(n.top, a.top) >= (a.bottom - a.top) * 3 / 4 &&
            ratio.matches(n.label.trim()) }
        if (adjacent.size > 1) return reject(DailyAdCounterObserver.Rejected.COUNTER_AMBIGUOUS)
        val one = combined.matchEntire(a.label.trim())
        if (one != null && adjacent.isNotEmpty()) return reject(DailyAdCounterObserver.Rejected.COUNTER_AMBIGUOUS)
        val n = adjacent.singleOrNull()
        val raw = one?.groupValues?.get(1) ?: n?.takeIf { captionOnly.matches(a.label.trim()) }
            ?.let { ratio.matchEntire(it.label.trim())?.groupValues?.get(1) }
            ?: return reject(DailyAdCounterObserver.Rejected.COUNTER_MISSING)
        val count = raw.toIntOrNull()?.takeIf { it in 0..25 }
            ?: return reject(DailyAdCounterObserver.Rejected.OUT_OF_RANGE)
        return Found(count, n?.let { a.copy(right = it.right, top = minOf(a.top, it.top), bottom = maxOf(a.bottom, it.bottom)) } ?: a)
    }
}
