package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 2026-12-28, a Samsung A25 (720x1600, 300 dpi): the three reasons its first two runs did not get through. */
class OtherPhoneRegressionTest {
    private fun fixture(name: String, w: Int, h: Int): IntArray {
        val b = checkNotNull(javaClass.getResourceAsStream("/$name.argb-le")).use { it.readBytes() }
        check(b.size == w * h * 4)
        return IntArray(w * h).also { ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(it) }
    }
    private val skip get() = fixture("applovin/endcard-skip-grey-79x79", 79, 79)

    // Real button pixels, the same on all four stuck pages.
    @Test fun greyDiscSkipIsRecognisedOnlyByItsOwnRule() {
        assertNull(CanvasAdControl.find(79, 79, skip))
        assertTrue(CanvasAdControl.isCentredGreySkip(79, 79, skip))
        assertFalse(AdCloseIcon.isWhiteCross(79, 79, skip))
        assertFalse(AdCloseIcon.isWhiteCircleCross(79, 79, skip))
        assertFalse(AdCloseIcon.isCentredSmallCross(79, 79, skip))
    }
    @Test fun otherRealControlsAndPagesAreNotTheGreySkip() {
        for ((name, w, h) in listOf(Triple("applovin/endcard-x-grey-80x78", 80, 78), Triple("applovin/endcard-x-dark-80x80", 80, 80),
                Triple("applovin/endcard-page-80x80", 80, 80), Triple("applovin/endcard-skip-66x66", 66, 66),
                Triple("mbridge-info", 50, 50), Triple("mbridge-circle-close", 50, 50), Triple("pangle-forward", 36, 36),
                Triple("pangle-sound", 36, 36), Triple("five-close", 72, 72), Triple("fyber-native-close", 41, 41)))
            assertFalse(name, CanvasAdControl.isCentredGreySkip(w, h, fixture(name, w, h)))
    }
    @Test fun changedDiscsAndGlyphsAreRejected() {
        fun edited(f: (Int, Int, Int) -> Int) = skip.let { p -> IntArray(p.size) { f(it % 79, it / 79, p[it]) } }
        fun grey(v: Int) = 0xff000000.toInt() or (v shl 16) or (v shl 8) or v
        val white = grey(255)
        assertFalse("mirrored", CanvasAdControl.isCentredGreySkip(79, 79, skip.let { p -> IntArray(p.size) { p[it / 79 * 79 + 78 - it % 79] } }))
        assertFalse("coloured disc", CanvasAdControl.isCentredGreySkip(79, 79, edited { _, _, c -> if (c and 255 < 230) 0xff3060a6.toInt() else c }))
        assertFalse("uneven disc", CanvasAdControl.isCentredGreySkip(79, 79, edited { x, _, c -> if (c and 255 < 230 && x % 3 == 0) grey(110) else c }))
        assertFalse("triangle without its bar", CanvasAdControl.isCentredGreySkip(79, 79, edited { x, _, c -> if (x >= 44 && x < 60) grey(166) else c }))
        assertFalse("empty disc", CanvasAdControl.isCentredGreySkip(79, 79, edited { x, y, c -> if (x in 25..54 && y in 25..54) grey(166) else c }))
        assertFalse("white page", CanvasAdControl.isCentredGreySkip(79, 79, IntArray(79 * 79) { white }))
        assertFalse("too small", CanvasAdControl.isCentredGreySkip(20, 20, IntArray(400)))
        assertFalse("wrong size", CanvasAdControl.isCentredGreySkip(79, 79, IntArray(10)))
    }

    /** The top-left skip had used the shared three tries before the product page showed its own control. */
    @Test fun usedUpTopLeftSkipsLeaveTheCornerControlItsOwnThree() = runBlocking {
        val p = object : AdInteractionPort {
            var time = 0L; var left = 0; var corner = 0; var close = 0; var dismissed = false
            override fun now() = time
            override fun stopped() = false
            override suspend fun pause(ms: Long) { time += ms }
            override suspend fun state(state: AdState) {}
            override suspend fun frame() = when {
                left < 3 -> AdFrame(true, false, adSurface = true, closeAvailable = true, advanceControl = true)
                corner == 0 -> AdFrame(true, false, adSurface = true, closeAvailable = true, advanceControl = true, cornerAdvance = true)
                close == 0 -> AdFrame(true, false, adSurface = true, closeAvailable = true)
                !dismissed -> AdFrame(true, false, receipt = true)
                else -> AdFrame(true, true, watched = 1)
            }
            override suspend fun close(): Boolean { if (left < 3) left++ else if (corner == 0) corner++ else close++; return true }
            override suspend fun dismissReceipt() { dismissed = true }
        }
        val r = AdInteraction(p).awaitReceipt(0)
        assertTrue(r.completed && r.reward); assertEquals(listOf(3, 1, 1), listOf(p.left, p.corner, p.close))
    }
    /** Going on is not a reward: a control that never answers gets three taps and the viewing stays unconfirmed. */
    @Test fun aCornerControlThatNeverAnswersIsBoundedAndNeverAReward() = runBlocking {
        val p = object : AdInteractionPort {
            var time = 0L; var taps = 0
            override fun now() = time
            override fun stopped() = false
            override suspend fun pause(ms: Long) { time += ms }
            override suspend fun state(state: AdState) {}
            override suspend fun frame() = AdFrame(true, false, adSurface = true, closeAvailable = true, advanceControl = true, cornerAdvance = true)
            override suspend fun close(): Boolean { taps++; return true }
            override suspend fun dismissReceipt() { fail("no receipt was shown") }
        }
        val r = AdInteraction(p).awaitReceipt(0)
        assertEquals(3, p.taps); assertFalse(r.completed || r.reward)
    }
    @Test fun signInAdsKeepTheSameSeparateBudget() = runBlocking {
        val p = object : StartupAdPort {
            var time = 0L; var left = 0; var corner = 0
            override fun now() = time
            override fun stopped() = false
            override fun sameDate() = true
            override suspend fun pause(ms: Long) { time += ms }
            override suspend fun observedAd() {}
            override suspend fun frame() = when {
                left < 3 -> StartupAdFrame(ad = true, close = true, advanceControl = true)
                corner == 0 -> StartupAdFrame(ad = true, close = true, advanceControl = true, cornerAdvance = true)
                else -> StartupAdFrame(normal = true)
            }
            override suspend fun close() { if (left < 3) left++ else corner++ }
        }
        assertEquals("DISMISSED", StartupAdSequence(p).run(false).state)
        assertEquals(listOf(3, 1), listOf(p.left, p.corner))
    }

    @Test fun bothPermissionsAreNeededAndNamed() {
        val dump = "android.permission.DUMP"; val usage = "android.permission.PACKAGE_USAGE_STATS"
        assertEquals(emptyList<String>(), CardIdentityAccess.missing { true })
        assertEquals(listOf(usage), CardIdentityAccess.missing { it == dump })
        assertEquals(listOf(dump), CardIdentityAccess.missing { it == usage })
        val m = CardIdentityAccess.message(CardIdentityAccess.missing { false })
        assertTrue(m.contains("DUMP、PACKAGE_USAGE_STATS") && m.contains("运行权限"))
        assertTrue(TaskFailureText.short(m).contains("卡片识别权限"))
        assertEquals("adb shell pm grant com.anapocket.auto $dump\nadb shell pm grant com.anapocket.auto $usage",
            CardIdentityAccess.commands("com.anapocket.auto"))
    }
    /** Codex review: only travel and tomorrow stop; ordinary limited joins go on, but never over an ad or dialog left open. */
    @Test fun missingPermissionsLeaveOrdinaryLimitedTasksRunning() {
        val m = CardIdentityAccess.message(CardIdentityAccess.missing { false })
        fun may(t: RoutineStepResult) = LimitedStepGate.mayRun(t.state, false, true, true, CardIdentityAccess.onlyReason(t))
        assertTrue(may(RoutineStepResult("BLOCKED", m)))
        assertFalse(may(RoutineStepResult("BLOCKED", m, false)))
        assertFalse(may(RoutineStepResult("BLOCKED", "unconfirmed_challenge_requires_evidence_review")))
    }
    @Test fun tomorrowSaysWhyNothingWasReserved() {
        val s = TomorrowSummary(false, "2026-12-29", emptyList(), emptyList(), stoppedEarly = true, note = CardIdentityAccess.reason(CardIdentityAccess.missing { false }))
        assertFalse(s.complete); assertTrue(s.line().contains("预约未开始：缺少卡片识别权限"))
    }
    /** Codex review: the part label read only after the three taps is still the same part. */
    @Test fun aLateFirstPartLabelGivesNoSecondThree() = runBlocking {
        val p = object : StartupAdPort {
            var time = 0L; var taps = 0
            override fun now() = time
            override fun stopped() = time > 60_000L
            override fun sameDate() = true
            override suspend fun pause(ms: Long) { time += ms }
            override suspend fun observedAd() {}
            override suspend fun frame() = StartupAdFrame(ad = true, close = true, advanceControl = true, cornerAdvance = true,
                part = if (taps >= 3) AdPart(1, 2) else null)
            override suspend fun close() { taps++ }
        }
        StartupAdSequence(p).run(false)
        assertEquals(3, p.taps)
    }
    @Test fun aDailyPageThatDidNotOpenSaysSo() {
        assertTrue(TelegramText.reason("official_daily_page_unavailable").contains("没能打开每日广告页面"))
        for (r in listOf("daily_official_watch_not_available", "daily_watch_not_dispatched", "daily_ad_not_returned"))
            assertFalse(r, TelegramText.reason(r).contains("执行中止"))
    }
}
