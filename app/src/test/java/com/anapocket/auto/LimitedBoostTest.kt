package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 12/29 user「看视频并加满」: a limited card joined by video is boosted until ANA shows it complete, judged only by what ANA shows. */
class LimitedBoostTest {
    @get:Rule val tmp = TemporaryFolder()

    /** ANA as the booster sees it: [official] is its count; [plays] says what each video does (default: earns one Boost). */
    private class Port(var official: Int = 0, var panel: Boolean = true, plays: List<String> = emptyList(), resumes: List<LimitedResume> = emptyList(),
                       val declineOk: Boolean = true, val armOk: Boolean = true, val clean: Boolean = true,
                       val full: Int = 5, var leaveFails: Int = 0) : LimitedBoostPort {
        override suspend fun clean() = clean
        val plays = plays.toMutableList(); val resumes = resumes.toMutableList()
        val watched = mutableListOf<Int>(); val restarts = mutableListOf<Boolean>(); val left = mutableListOf<Boolean>()
        var hold = false; var declines = 0; var stop = false
        override fun stopped() = stop
        override suspend fun view(before: Int?) = if (panel) LimitedBoostView(77, 88, official, official == full) else null
        override suspend fun watch(next: Int): VideoJoinTap {
            assertTrue("hold is written before the tap", hold); assertEquals(official + 1, next)
            val play = plays.removeFirstOrNull() ?: "gain"
            if (play != "unsent") watched.add(next)
            return when (play) {
                "gain" -> { official++; VideoJoinTap.RETURNED }
                "nothing" -> VideoJoinTap.RETURNED
                "unsent" -> VideoJoinTap.NOT_SENT
                "lost" -> { official++; panel = false; VideoJoinTap.RETURNED }
                "stop" -> { stop = true; VideoJoinTap.STUCK }
                else -> { panel = false; VideoJoinTap.STUCK }
            }
        }
        override suspend fun resume(restart: Boolean): LimitedResume {
            restarts.add(restart); val r = resumes.removeFirstOrNull() ?: LimitedResume.PANEL
            panel = r == LimitedResume.PANEL; return r
        }
        override suspend fun leave(max: Boolean): Boolean { left.add(max); if (leaveFails-- > 0) return false; panel = false; return true }
        override suspend fun decline(): Boolean { declines++; return declineOk }
        override fun arm(v: LimitedBoostView): Boolean { if (armOk) hold = true; return armOk }
        override fun clear() { hold = false }
        override fun log(line: String) {}
    }
    private fun go(p: Port, leftover: Boolean = false) = runBlocking { LimitedBooster(p).run(leftover) }

    @Test fun fiveVideosReachTheMaximumAndItsOwnButtonClosesTheDialog() {
        val p = Port(); val r = go(p)
        assertEquals(LimitedBoostResult(LimitedBoostEnd.DONE, 5, "official_max"), r)
        assertEquals(listOf(1, 2, 3, 4, 5), p.watched); assertEquals(listOf(true), p.left); assertFalse(p.hold); assertTrue(p.restarts.isEmpty())
    }
    /** User 12/29: one Boost or five, what ANA shows as complete is complete. */
    @Test fun aCardWithOneBoostIsCompleteAfterOne() {
        val one = Port(full = 1); assertEquals(LimitedBoostResult(LimitedBoostEnd.DONE, 1, "official_max"), go(one)); assertEquals(listOf(1), one.watched)
        val gone = Port(plays = listOf("gain", "stuck"), resumes = listOf(LimitedResume.NO_PROMPT))
        assertEquals(LimitedBoostResult(LimitedBoostEnd.DONE, 1, "no_further_offer"), go(gone)); assertFalse(gone.hold)
    }
    @Test fun aDialogThatDoesNotCloseIsLeftByARestart() {
        val p = Port(official = 5, leaveFails = 1, resumes = listOf(LimitedResume.NO_PROMPT))
        assertEquals(LimitedBoostResult(LimitedBoostEnd.DONE, 5, "official_max"), go(p)); assertEquals(listOf(true), p.restarts)
        val always = Port(official = 5, leaveFails = 99); assertEquals(LimitedBoostEnd.DONE, go(always).end); assertEquals(5, always.restarts.size); assertEquals(1, always.declines)
    }
    @Test fun aHalfBoostedCardOnlyWatchesWhatIsMissingAndAFullOneNothing() {
        val p = Port(official = 3); assertEquals(LimitedBoostEnd.DONE, go(p).end); assertEquals(listOf(4, 5), p.watched)
        val full = Port(official = 5); assertEquals(LimitedBoostEnd.DONE, go(full).end); assertTrue(full.watched.isEmpty())
    }
    @Test fun aVideoThatEarnedNothingIsWatchedAgainWithinTheLimit() {
        val p = Port(plays = listOf("gain", "nothing")); assertEquals(5, go(p).count); assertEquals(listOf(1, 2, 2, 3, 4, 5), p.watched)
        val never = Port(plays = List(20) { "nothing" }); val r = go(never)
        assertEquals("video_limit", r.reason); assertEquals(0, r.count); assertEquals(LimitedBooster.MAX_VIDEOS, never.watched.size)
        assertEquals(listOf(false), never.left); assertFalse(never.hold)
    }
    @Test fun aStuckAdRestartsAnaAndGoesOnFromAnasCount() {
        val p = Port(plays = listOf("gain", "stuck", "lost")); val r = go(p)
        assertEquals(LimitedBoostEnd.DONE, r.end); assertEquals(listOf(true, true), p.restarts)
        assertEquals("the lost receipt is taken from ANA, not watched twice", listOf(1, 2, 2, 3, 4, 5), p.watched)
    }
    @Test fun aKeyThatCannotBeTappedIsNoVideoAndNeverGivesUpTheBoost() {
        val p = Port(plays = List(4) { "unsent" }); assertEquals(LimitedBoostEnd.DONE, go(p).end)
        assertEquals(listOf(true), p.restarts); assertEquals(5, p.watched.size); assertEquals(listOf(true), p.left)
    }
    @Test fun afterFiveResumesTheCardIsPutDownSoTheDayGoesOn() {
        val p = Port(plays = listOf("gain", "stuck"), resumes = List(9) { LimitedResume.FAILED }); val r = go(p)
        assertEquals(LimitedBoostResult(LimitedBoostEnd.CLOSED, 1, "resume_limit"), r)
        assertEquals(5, p.restarts.size); assertEquals(1, p.declines); assertFalse(p.hold)
        val stuck = Port(plays = listOf("stuck"), resumes = List(9) { LimitedResume.FAILED }, declineOk = false)
        assertEquals(LimitedBoostEnd.OPEN, go(stuck).end); assertTrue("unresolved: the hold stays", stuck.hold)
    }
    @Test fun anaOfferingNothingToResumeEndsTheCardCleanly() {
        val p = Port(plays = listOf("stuck"), resumes = listOf(LimitedResume.NO_PROMPT)); val r = go(p)
        assertEquals("no_further_offer", r.reason); assertEquals("ANA never counted one", LimitedBoostEnd.CLOSED, r.end); assertEquals(0, p.declines); assertFalse(p.hold)
    }
    @Test fun aLeftoverPromptIsResumedFirstWithoutARestartAndANormalMissingPanelIsNot() {
        val p = Port(official = 2, panel = false); assertEquals(LimitedBoostEnd.DONE, go(p, leftover = true).end)
        assertEquals(listOf(false), p.restarts); assertEquals(listOf(3, 4, 5), p.watched)
        val none = Port(panel = false); assertEquals(LimitedBoostEnd.NO_PANEL, go(none).end); assertTrue(none.restarts.isEmpty())
        // Something is still over ANA's page (a dialog that came late): ANA is asked again, nothing is given up.
        val late = Port(panel = false, clean = false); assertEquals(LimitedBoostEnd.DONE, go(late).end); assertEquals(listOf(true), late.restarts); assertEquals(listOf(true), late.left)
    }
    @Test fun aStopKeepsTheHoldAndAnUnsavedHoldTapsNothing() {
        val p = Port(plays = listOf("stop")); assertEquals("stopped", go(p).reason); assertTrue(p.hold); assertEquals(0, p.declines); assertTrue(p.restarts.isEmpty())
        val no = Port(armOk = false); assertEquals("hold_not_saved", go(no).reason); assertTrue(no.watched.isEmpty())
    }

    @Test fun onlyAnasBoundDialogCounts() {
        val offer = listOf("1回目のブーストをしますか？", "動画を見て報酬をブースト", "ブーストしない")
        assertEquals(LimitedBoostView(7, 9, 0, false), LimitedBoostPolicy.view(OfficialChallengeIdentity(7, 9, 0), offer))
        assertNull(LimitedBoostPolicy.view(OfficialChallengeIdentity(7, 9, 1), offer))      // the words are behind the count
        assertNull(LimitedBoostPolicy.view(OfficialChallengeIdentity(7, null, null), offer))
        assertNull(LimitedBoostPolicy.view(null, offer)); assertNull(LimitedBoostPolicy.view(OfficialChallengeIdentity(7, 9, 0), listOf("参加中")))
        assertTrue(LimitedBoostPolicy.view(OfficialChallengeIdentity(7, 9, 5), listOf("チャレンジ達成後の報酬が最大値に到達しました！"))!!.max)
    }
    @Test fun anasNamelessPromptIsNeverTakenFromATravelCard() {
        val day = "2026-12-30"
        fun row(s: String): JSONObject { return JSONObject(s) }
        fun free(vararg r: JSONObject) = LimitedBoostPolicy.noLedgerOwner(r.toList(), day) { it.optBoolean("routed") }
        assertTrue(free()); assertTrue(free(row("""{"date":"$day","state":"BOOST_MAX_CONFIRMED","joined":true,"boost":5,"routed":true}""")))
        assertFalse(free(row("""{"date":"$day","state":"BOOST_MAX_CONFIRMED","joined":true,"boost":5}""")))
        assertFalse(free(row("""{"date":"$day","state":"JOINED","joined":true,"boost":3}""")))
        assertFalse(free(row("""{"date":"$day","state":"UNCONFIRMED"}""")))
        val owned = row("""{"ads":[{"officialBinding":{"missionId":7,"participationId":9}}]}""")
        assertTrue(LimitedBoostPolicy.ledgerOwns(listOf(owned), LimitedBoostView(7, 9, 0, false)))
        assertFalse(LimitedBoostPolicy.ledgerOwns(listOf(owned), LimitedBoostView(8, 9, 0, false)))
    }
    @Test fun theHoldTellsABoostFromAJoin() {
        val p = FileSharedPreferences(File(tmp.root, "h.prefs")); val d = "2026-12-30"
        assertTrue(LimitedVideoHold.arm(p, d, "title|2027-01-20", "RT_1")); assertFalse(LimitedVideoHold.boostLeft(p, d))
        assertFalse(LimitedVideoHold.arm(p, d, LimitedBoostPolicy.HOLD + 77, "RT_1"))
        assertTrue(LimitedVideoHold.takeOver(p, d, LimitedBoostPolicy.HOLD + 77, "RT_1")); assertTrue(LimitedVideoHold.boostLeft(p, d))
        LimitedVideoHold.clear(p, d, "RT_2", LimitedBoostPolicy.HOLD + 77); assertTrue(LimitedVideoHold.boostLeft(p, d))
        LimitedVideoHold.clear(p, d, "RT_1", LimitedBoostPolicy.HOLD + 77); assertNull(LimitedVideoHold.owner(p, d))
    }

    /** H14 review 12/29: a hold left by an earlier run never keeps the daily ads off all day. */
    @Test fun anEarlierRunsHoldEndsOnAnasCleanPageOnly() {
        val d = "2026-12-30"
        for ((i, id) in listOf("title|2027-01-20", LimitedBoostPolicy.HOLD + 77).withIndex()) {
            val p = FileSharedPreferences(File(tmp.root, "e$i.prefs")); var pauses = 0
            fun release(run: String, clean: () -> Boolean) = runBlocking { LimitedVideoHold.releaseEarlier(p, d, run, { pauses++ }, clean) }
            assertFalse(release("RT_2") { true })                                   // no hold at all
            assertTrue(LimitedVideoHold.arm(p, d, id, "RT_1"))
            assertFalse("this run's own", release("RT_1") { true }); assertNotNull(LimitedVideoHold.owner(p, d)); assertEquals(0, pauses)
            assertFalse("prompt, dialog or ad in front", release("RT_2") { false }); assertNotNull(LimitedVideoHold.owner(p, d))
            var reads = 0; assertFalse("the prompt comes late", release("RT_2") { ++reads < 9 }); assertNotNull(LimitedVideoHold.owner(p, d))
            pauses = 0; assertTrue(release("RT_2") { true }); assertEquals("15 s", 10, pauses)
            assertNull("the daily ads may run", LimitedVideoHold.owner(p, d))
            // A hold written meanwhile is another one.
            LimitedVideoHold.arm(p, d, id, "RT_1"); assertFalse(release("RT_2") { LimitedVideoHold.takeOver(p, d, id, "RT_3") }); assertTrue(LimitedVideoHold.owner(p, d)!!.startsWith("RT_3|"))
        }
    }

    // ---- the limited step around it
    private val title = "5周年記念！期間中に徒歩で55km移動しよう！"
    private val card = LimitedListCard(Cat.WALK, title, "2027/1/20まで")
    private inner class Step(val tap: VideoJoinTap, val shows: Boolean, val boost: LimitedBoostResult?, val back: LimitedResume = LimitedResume.FAILED,
                             val attendedAfter: Boolean = false, val videoOk: Boolean = true, val cards: Int = 1) : LimitedPort {
        var videos = 0; var plain = 0; var boosts = 0; var recovers = 0; var hold = false; var over = false
        override fun stopped() = false
        override fun expired() = over
        override suspend fun prepare(cat: Cat) = true
        override suspend fun scan(cat: Cat) = (0 until cards).map { card.copy(deadline = "2027/1/2${it}まで") }
        override suspend fun open(card: LimitedListCard) = true
        override suspend fun detail() = LimitedDetail(title, null, videos > 0 && attendedAfter, 1, true, "参加する", true, listOf("期間中に徒歩で累計55km移動すると達成"), videoOk)
        override suspend fun tapPlainJoin(): Boolean { plain++; return true }
        override suspend fun tapVideoJoin(): VideoJoinTap { videos++; return tap }
        override suspend fun recoverVideo(): LimitedResume { recovers++; return back }
        override suspend fun boost(): LimitedBoostResult? { assertFalse("the join's hold is settled first", hold); boosts++; return boost }
        override fun armVideoHold(id: String): Boolean { hold = true; return true }
        override fun clearVideoHold(id: String) { hold = false }
        override suspend fun joinedObserved(card: LimitedListCard) = shows
        override suspend fun close() {}
        override fun log(line: String) {}
    }
    private var n = 0
    private fun store() = LimitedTaskStore(FileSharedPreferences(File(tmp.root, "s${n++}.prefs")))
    private fun step(p: LimitedPort, st: LimitedTaskStore = store(), run: String = "RT_1") = runBlocking {
        LimitedTaskRunner(p, st, AppSettings(catEnabled = Cat.values().associate { it.name to (it == Cat.WALK) },
            catKm = Cat.values().associate { it.name to 5 }, limitedEnabled = true), "2026-12-30", run).run() }
    private val full = LimitedBoostResult(LimitedBoostEnd.DONE, 5, "official_max")

    @Test fun aCardWithBothKeysIsJoinedByVideoAndBoosted() {
        val p = Step(VideoJoinTap.RETURNED, true, full); val r = step(p)
        assertEquals("JOINED:video_join_observed;boost=5:official_max", r.outcomes.single().let { it.result + ":" + it.reason })
        assertEquals(listOf(1, 0, 1), listOf(p.videos, p.plain, p.boosts)); assertEquals(0, r.boostShort)
        assertEquals("DONE", LimitedStepReport.step(r).state)
    }
    @Test fun aFailedVideoNeverFallsBackToThePlainJoin() {
        for (p in listOf(Step(VideoJoinTap.NOT_SENT, false, full), Step(VideoJoinTap.STUCK, false, full), Step(VideoJoinTap.RETURNED, false, full), Step(VideoJoinTap.RETURNED, true, full, videoOk = false))) {
            val st = store(); step(p, st); step(p, st, "RT_2"); assertEquals(0, p.plain); assertEquals(0, p.boosts)
        }
    }
    @Test fun aStuckJoinIsSettledByAnaItselfAfterARestart() {
        val joined = Step(VideoJoinTap.STUCK, false, full, LimitedResume.PANEL); assertEquals("JOINED", step(joined).outcomes.single().result); assertEquals(1, joined.boosts)
        // Not joined after all: the day goes on, the card is tried again by later runs only, three videos in total.
        val not = Step(VideoJoinTap.STUCK, false, full, LimitedResume.NO_PROMPT, cards = 2); val st = store(); val r = step(not, st)
        assertEquals(listOf("UNCONFIRMED", "UNCONFIRMED"), r.outcomes.map { it.result }); assertFalse(not.hold); assertEquals(2, not.videos)
        step(not, st); assertEquals("same run: never again", 2, not.videos)
        step(not, st, "RT_2"); step(not, st, "RT_3"); step(not, st, "RT_4"); assertEquals(6, not.videos)
        val open = Step(VideoJoinTap.STUCK, false, full, LimitedResume.FAILED, cards = 2); step(open); assertTrue(open.hold); assertEquals(1, open.videos)
    }
    @Test fun anUnfinishedBoostIsReportedAndAnOpenOneEndsTheStep() {
        val short = step(Step(VideoJoinTap.RETURNED, true, LimitedBoostResult(LimitedBoostEnd.CLOSED, 2, "resume_limit"), cards = 2))
        assertEquals(2, short.joined); assertEquals("DONE", LimitedStepReport.step(short).state); assertTrue(LimitedStepReport.step(short).detail.endsWith("加成未满 2"))
        val open = step(Step(VideoJoinTap.RETURNED, true, LimitedBoostResult(LimitedBoostEnd.OPEN, 2, "stopped"), cards = 2))
        assertEquals(1, open.outcomes.size); assertEquals("PARTIAL", LimitedStepReport.step(open).state)
        val none = Step(VideoJoinTap.RETURNED, true, LimitedBoostResult(LimitedBoostEnd.NO_PANEL, 0, "not_offered")); assertEquals(0, step(none).boostShort)
        // Joined is done, whatever its Boost did: the limited step and the day are not failed or retried for it.
        val last = LimitedStepReport.step(step(Step(VideoJoinTap.RETURNED, true, LimitedBoostResult(LimitedBoostEnd.OPEN, 2, "resume_limit_not_left"))))
        assertEquals("DONE", last.state); assertTrue(last.detail.endsWith("加成未满 1"))
    }
    @Test fun outOfTimeOpensNoFurtherCard() {
        val p = object : LimitedPort by Step(VideoJoinTap.RETURNED, true, full, cards = 3) { var boosts = 0
            override suspend fun boost(): LimitedBoostResult? { boosts++; return full }
            override fun expired() = boosts > 0 }
        val r = step(p); assertEquals(1, r.joined); assertEquals(2, r.cardsUnvisited); assertEquals("PARTIAL", LimitedStepReport.step(r).state)
    }
}