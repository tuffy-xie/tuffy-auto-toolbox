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

    private class Port(val tap: VideoJoinTap, val shows: Boolean, val attendedOnReopen: Boolean = false, val videoOk: Boolean = true) : LimitedPort {
        var videoTaps = 0; var plainTaps = 0; var opens = 0; var reopenedDetail = false
        override fun stopped() = false
        override suspend fun prepare(cat: Cat) = true
        override suspend fun scan(cat: Cat) = listOf(LimitedListCard(Cat.WALK, "徒歩2㎞で達成！Oisixの「おせち」をお得にGETしよう！", "2026/12/25まで"))
        override suspend fun open(card: LimitedListCard): Boolean { opens++; return true }
        override suspend fun detail(): LimitedDetail {
            val again = videoTaps > 0
            if (again) reopenedDetail = true
            return LimitedDetail("徒歩2㎞で達成！Oisixの「おせち」をお得にGETしよう！", "2026/12/25まで", again && attendedOnReopen, 0, false, "", true,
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

    @Test fun nothingSentMayBeTriedAgainButAStuckVideoNever() {
        val st = store()
        assertEquals("MANUAL:video_join_not_sent", run(Port(VideoJoinTap.NOT_SENT, false), st).outcomes.single().let { it.result + ":" + it.reason })
        assertFalse(st.blocks(id()))
        val again = Port(VideoJoinTap.STUCK, false)
        assertEquals("UNCONFIRMED:video_not_returned", run(again, st).outcomes.single().let { it.result + ":" + it.reason })
        assertEquals(1, again.videoTaps); assertTrue(st.blocks(id()))
    }

    @Test fun anUnusableVideoKeyStaysManualAndAPlainJoinStaysPlain() {
        val p = Port(VideoJoinTap.RETURNED, true, videoOk = false)
        assertEquals("MANUAL:ad_join_only", run(p).outcomes.single().let { it.result + ":" + it.reason }); assertEquals(0, p.videoTaps)
        val plain = LimitedDetail(oisix, "2026/12/25まで", false, 1, true, "参加する", true, emptyList(), videoJoinOk = true)
        assertEquals(LimitedKind.JOIN, LimitedTaskPolicy.detail(card, plain) { 5 }.kind)
        val over = LimitedDetail(oisix, "2026/12/25まで", false, 0, false, "", true, emptyList(), videoJoinOk = true)
        assertEquals(LimitedKind.OVER_LIMIT, LimitedTaskPolicy.detail(card, over) { 1 }.kind)
    }
}
