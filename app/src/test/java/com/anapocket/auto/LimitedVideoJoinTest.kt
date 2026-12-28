package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 12/06 user: a limited card ANA offers only through its video join is joined by watching that video. */
class LimitedVideoJoinTest {
    @get:Rule val tmp = TemporaryFolder()
    private val oisix = "徒歩2㎞で達成！Oisixの「おせち」をお得にGETしよう！"
    private val card = LimitedListCard(Cat.WALK, oisix, "2026/12/25まで")

    private class Port(val tap: VideoJoinTap, val shows: Boolean, val attendedOnReopen: Boolean = false, val videoOk: Boolean = true,
                       val armOk: Boolean = true, val cards: Int = 1) : LimitedPort {
        var videoTaps = 0; var plainTaps = 0; var opens = 0; var reopenedDetail = false; var hold = false
        override fun armVideoHold(id: String): Boolean { if (armOk) hold = true; return armOk }
        override fun clearVideoHold(id: String) { hold = false }
        override fun stopped() = false
        override suspend fun prepare(cat: Cat) = true
        override suspend fun scan(cat: Cat) = (0 until cards).map { LimitedListCard(Cat.WALK, "徒歩2㎞で達成！Oisixの「おせち」をお得にGETしよう！", "2026/12/2${5 - it}まで") }
        override suspend fun open(card: LimitedListCard): Boolean { opens++; return true }
        override suspend fun detail(): LimitedDetail {
            val again = videoTaps > 0
            if (again) reopenedDetail = true
            return LimitedDetail("徒歩2㎞で達成！Oisixの「おせち」をお得にGETしよう！", null, again && attendedOnReopen, 0, false, "", true,
                listOf("徒歩で2km移動"), videoOk)
        }
        override suspend fun tapPlainJoin(): Boolean { plainTaps++; return true }
        override suspend fun tapVideoJoin(): VideoJoinTap { videoTaps++; return tap }
        override suspend fun joinedObserved(card: LimitedListCard) = shows
        override suspend fun close() {}
        override fun log(line: String) {}
    }
    private fun settings() = AppSettings(catEnabled = Cat.values().associate { it.name to (it == Cat.WALK) }, catKm = Cat.values().associate { it.name to 5 }, limitedEnabled = true)
    private var stores = 0
    private fun store() = LimitedTaskStore(FileSharedPreferences(File(tmp.root, "l${stores++}.prefs")))
    private fun run(p: Port, st: LimitedTaskStore = store()) = runBlocking { LimitedTaskRunner(p, st, settings(), "2026-12-06", "RT_1").run() }
    private fun id() = LimitedTaskPolicy.identity(card)

    @Test fun aVideoOnlyCardIsJoinedByItsVideo() {
        val p = Port(VideoJoinTap.RETURNED, shows = true); val st = store()
        val r = run(p, st)
        assertEquals(listOf("JOINED:video_join_observed"), r.outcomes.map { it.result + ":" + it.reason })
        assertEquals(1, p.videoTaps); assertEquals(0, p.plainTaps)
        assertEquals("JOINED", st.state(id()))
        // Never again: the next run only records it.
        val p2 = Port(VideoJoinTap.RETURNED, shows = true)
        assertEquals("ALREADY_HANDLED", run(p2, st).outcomes.single().result); assertEquals(0, p2.videoTaps)
    }

    @Test fun noJoinSignalAfterTheVideoReopensTheCardAndReadsIt() {
        val p = Port(VideoJoinTap.RETURNED, shows = false, attendedOnReopen = true)
        assertEquals("JOINED:video_join_observed", run(p).outcomes.single().let { it.result + ":" + it.reason })
        assertTrue(p.reopenedDetail); assertEquals(2, p.opens)
        val q = Port(VideoJoinTap.RETURNED, shows = false, attendedOnReopen = false); val st = store()
        assertEquals("UNCONFIRMED:video_join_not_observed", run(q, st).outcomes.single().let { it.result + ":" + it.reason })
        assertTrue(st.blocks(id()))   // a video that went out is never played again for the same card
    }

    /** 12/28: a phone without the card-identity permissions plays none of these videos and the step is not finished. */
    @Test fun withoutAVideoBudgetTheCardWaitsUntouched() {
        val p = Port(VideoJoinTap.RETURNED, shows = true); val st = store()
        val r = runBlocking { LimitedTaskRunner(p, st, settings(), "2026-12-06", "RT_1", maxVideoJoins = 0).run() }
        assertEquals("DEFERRED:video_join_budget", r.outcomes.single().let { it.result + ":" + it.reason })
        assertEquals(0, p.videoTaps); assertFalse(p.hold); assertFalse(st.blocks(id())); assertEquals(LimitedCoverage.PARTIAL, r.coverage)
    }
    @Test fun nothingSentMayBeTriedAgainButAStuckVideoNever() {
        val st = store()
        assertEquals("MANUAL:video_join_not_sent", run(Port(VideoJoinTap.NOT_SENT, false), st).outcomes.single().let { it.result + ":" + it.reason })
        assertFalse(st.blocks(id()))
        val again = Port(VideoJoinTap.STUCK, false)
        assertEquals("UNCONFIRMED:video_not_returned", run(again, st).outcomes.single().let { it.result + ":" + it.reason })
        assertEquals(1, again.videoTaps); assertTrue(st.blocks(id()))
    }

    /** Codex B18 gate (1)/(2): the day's hold is armed before the tap, cleared only once joined; an unproven video ends the step. */
    @Test fun theHoldIsClearedOnlyWhenJoinedAndAnUnprovenVideoEndsTheStep() {
        val ok = Port(VideoJoinTap.RETURNED, shows = true); run(ok); assertFalse(ok.hold)
        val stuck = Port(VideoJoinTap.STUCK, shows = false, cards = 2)
        val r = run(stuck)
        assertTrue(stuck.hold); assertEquals(1, stuck.videoTaps)
        assertEquals(1, r.outcomes.size); assertEquals(1, r.cardsUnvisited); assertEquals(LimitedCoverage.PARTIAL, r.coverage)
        val noArm = Port(VideoJoinTap.RETURNED, shows = true, armOk = false); val st = store()
        assertEquals("MANUAL:video_hold_not_saved", run(noArm, st).outcomes.single().let { it.result + ":" + it.reason })
        assertEquals(0, noArm.videoTaps); assertFalse(st.blocks(id()))
    }

    /** Codex B18b gate (3): a second card never writes over, nor clears, the first card's unproven hold. */
    @Test fun aSecondCardNeverReplacesOrClearsTheFirstHold() {
        val p = FileSharedPreferences(File(tmp.root, "hold.prefs")); val d = "2026-12-06"
        assertTrue(LimitedVideoHold.arm(p, d, "A|2026-12-25", "RT_1"))
        assertFalse(LimitedVideoHold.arm(p, d, "B|2026-12-24", "RT_1"))
        assertFalse(LimitedVideoHold.arm(p, d, "B|2026-12-24", "RT_2"))
        LimitedVideoHold.clear(p, d, "RT_1", "B|2026-12-24"); LimitedVideoHold.clear(p, d, "RT_2", "A|2026-12-25")
        assertTrue(LimitedVideoHold.owner(p, d)!!.startsWith("RT_1|A|2026-12-25|"))
        LimitedVideoHold.clear(p, d, "RT_1", "A|2026-12-25"); assertNull(LimitedVideoHold.owner(p, d))
        assertTrue(LimitedVideoHold.arm(p, "2026-12-07", "B|2026-12-24", "RT_3"))   // another day is its own
    }

    @Test fun anUnusableVideoKeyStaysManualAndAPlainJoinStaysPlain() {
        val p = Port(VideoJoinTap.RETURNED, true, videoOk = false)
        assertEquals("MANUAL:ad_join_only", run(p).outcomes.single().let { it.result + ":" + it.reason }); assertEquals(0, p.videoTaps)
        val plain = LimitedDetail(oisix, "2026/12/25まで", false, 1, true, "参加する", false, emptyList())
        assertEquals(LimitedKind.JOIN, LimitedTaskPolicy.detail(card, plain, "2026-12-07") { 5 }.kind)
        // 12/29 user: both keys → the video one; a video key that cannot be used now never falls back to the plain join.
        val both = plain.copy(boostPresent = true, videoJoinOk = true)
        assertEquals(LimitedKind.JOIN_VIDEO, LimitedTaskPolicy.detail(card, both, "2026-12-07") { 5 }.kind)
        assertEquals("video_join_unusable", LimitedTaskPolicy.detail(card, both.copy(videoJoinOk = false), "2026-12-07") { 5 }.reason)
        val over = LimitedDetail(oisix, "2026/12/25まで", false, 0, false, "", true, emptyList(), videoJoinOk = true)
        assertEquals(LimitedKind.OVER_LIMIT, LimitedTaskPolicy.detail(card, over, "2026-12-23") { 1 }.kind)
    }
}
