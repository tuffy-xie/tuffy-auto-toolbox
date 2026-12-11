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
                       val armOk: Boolean = true, val cards: Int = 1,val routeOk:Boolean=true) : LimitedPort {
        var videoTaps = 0; var plainTaps = 0; var opens = 0; var reopenedDetail = false; var hold = false
        var videoBoostCloses = 0;var genericCloses=0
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
        override suspend fun routeConfirmedVideoJoin(card:LimitedListCard):Boolean { assertTrue(hold); videoBoostCloses++;return routeOk }
        override suspend fun close() {genericCloses++}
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
        assertEquals(1, p.videoBoostCloses)
        assertEquals("JOINED", st.state(id()))
        // Never again: the next run only records it.
        val p2 = Port(VideoJoinTap.RETURNED, shows = true)
        assertEquals("ALREADY_HANDLED", run(p2, st).outcomes.single().result); assertEquals(0, p2.videoTaps)
    }

    @Test fun noJoinSignalAfterTheVideoDoesNotReopenOrAdoptAnotherCard() {
        val p = Port(VideoJoinTap.RETURNED, shows = false, attendedOnReopen = true)
        assertEquals("UNCONFIRMED:video_join_not_observed", run(p).outcomes.single().let { it.result + ":" + it.reason })
        assertFalse(p.reopenedDetail); assertEquals(1, p.opens)
        assertTrue(p.hold)
        val q = Port(VideoJoinTap.RETURNED, shows = false, attendedOnReopen = false); val st = store()
        assertEquals("UNCONFIRMED:video_join_not_observed", run(q, st).outcomes.single().let { it.result + ":" + it.reason })
        assertTrue(st.blocks(id()))   // a video that went out is never played again for the same card
        assertEquals(0, q.videoBoostCloses)
    }

    @Test fun dispatchAndReceiptRejectSameTitleWithDifferentOrUnknownPeriod() {
        assertTrue(LimitedTaskPolicy.sameNativeCard(card,card.title,card.deadline))
        assertFalse(LimitedTaskPolicy.sameNativeCard(card,card.title,"2026/12/24まで"))
        assertFalse(LimitedTaskPolicy.sameNativeCard(card,card.title,null))
        assertFalse(LimitedTaskPolicy.sameNativeCard(card,"違うチャレンジ",card.deadline))
    }

    @Test fun theProductionReturnSeamRequiresTheSameMeasuredNativeListSnapshot()=runBlocking{
        data class ListProof(val window:Int,val epoch:Long,val day:String,val cat:Cat,val position:String)
        val original=ListProof(42,100,"2026-12-11",Cat.WALK,"native_list_A")
        val negative=listOf(original.copy(window=43),original.copy(epoch=101),original.copy(position="B"),
            original.copy(cat=Cat.BIKE),original.copy(day="2026-12-12"),null)
        var settled=0
        for(later in negative){
            assertFalse(NativeOverlayTransition.sameReturn(original,{true},{later},{},{settled++;true}))
        }
        assertEquals(0,settled)
        assertTrue(NativeOverlayTransition.sameReturn(original,{true},{original},{},{settled++;true}))
        assertEquals(1,settled)
    }
    @Test fun confirmedJoinWithUnverifiedRoutePreservesHoldAndDoesNotTapAnotherCard(){
        val p=Port(VideoJoinTap.RETURNED,true,cards=2,routeOk=false)
        val st=store()
        val result=run(p,st)
        assertEquals("JOINED",st.state(id()))
        assertEquals("JOINED_UNROUTED",result.outcomes.single().result)
        assertEquals(LimitedCoverage.PARTIAL,result.coverage)
        assertEquals(1,result.joined);assertEquals(1,p.opens);assertEquals(1,p.videoTaps)
        assertEquals(0,p.genericCloses);assertTrue(p.hold)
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
        val plain = LimitedDetail(oisix, "2026/12/25まで", false, 1, true, "参加する", true, emptyList(), videoJoinOk = true)
        assertEquals(LimitedKind.JOIN, LimitedTaskPolicy.detail(card, plain) { 5 }.kind)
        val over = LimitedDetail(oisix, "2026/12/25まで", false, 0, false, "", true, emptyList(), videoJoinOk = true)
        assertEquals(LimitedKind.OVER_LIMIT, LimitedTaskPolicy.detail(card, over) { 1 }.kind)
    }
}
