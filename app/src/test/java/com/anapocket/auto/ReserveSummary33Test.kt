package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * #33 (12/20 12:00 on 7f4399c): 移動手段問わず5km stuck at Boost 3 (PARTIAL boost=2), ANA was restarted, the resume brought it
 * to 5/5 at 12:06; 車20km the same at 12:58. The summary still said 未满5次 2 (未全部完成) and the pass was retried at 13:11.
 */
class ReserveSummary33Test {
    @get:Rule val tmp = TemporaryFolder()
    private val runDay = "2026-12-05"; private val target = "2026-12-06"
    private val a = TomorrowCard(Cat.WALK, "徒歩で1km移動しよう！", "2026/12/6まで")
    private val b = TomorrowCard(Cat.WALK, "徒歩で2km移動しよう！", "2026/12/6まで")
    private fun settings() = AppSettings(anaMode = "BOTH", catEnabled = Cat.values().associate { it.name to (it == Cat.WALK) },
        catKm = Cat.values().associate { it.name to 5 })
    private fun store(n: String = "r") = TomorrowReserveStore(FileSharedPreferences(File(tmp.root, "$n.prefs")))

    /** A scripted phone; [afterRecover] runs when the page is prepared again after a stuck card (where the resume happens). */
    private open inner class Port(val cards: List<TomorrowCard>, val outcomes: ArrayDeque<ReserveOutcome>,
                                  val afterRecover: () -> Unit = {}) : TomorrowPort {
        var current: TomorrowCard? = null; var recovered = false; val logs = mutableListOf<String>()
        override fun stopped() = false
        override suspend fun prepare(cat: Cat): Boolean { if (recovered) { recovered = false; afterRecover() }; return true }
        override suspend fun locked() = false
        override suspend fun unlock(beforeTap: () -> Boolean) = UnlockTap.NOT_OFFERED
        override suspend fun scan(cat: Cat): List<TomorrowCard> = cards.filter { it.page == cat }
        override suspend fun open(card: TomorrowCard): Boolean { current = card; return true }
        override suspend fun detail() = TomorrowDetail(current!!.title, "2026/12/6", false, null, 1, true, "5ptに参加予約", true)
        override suspend fun reserveAndBoost(card: TomorrowCard, regular: ChallengeCard) = outcomes.removeFirst()
        override suspend fun recoverUntrusted(card: TomorrowCard): Boolean { recovered = true; return true }
        override suspend fun close() {}
        override fun log(line: String) { logs.add(line) }
    }

    @Test fun aStuckCardThatTheResumeBroughtToMaxCountsAsReserved() {
        val st = store()
        val port = Port(listOf(a, b), ArrayDeque(listOf(ReserveOutcome("PARTIAL", "error:ad_timeout", 2), ReserveOutcome("RESERVED", "done", 5, true)))) {
            // The resume after the restart writes RESERVED only on a routed 5/5 (TomorrowReserveStep resumed()).
            st.card(target, TomorrowReservePolicy.identity(a), "TM_1", "RESERVED", "resumed:boost=5")
        }
        val r = runBlocking { TomorrowReserveRunner(port, st, settings(), runDay, "TM_1").run() }
        assertEquals(2, r.reserved); assertEquals(0, r.partial); assertEquals(0, r.held); assertTrue(r.complete)
        assertFalse(r.line().contains("未满5次")); assertFalse(r.line().contains("未全部完成"))
        assertTrue(r.outcomes.first().reason.endsWith(";resumed_to_max"))
        assertTrue(port.logs.any { it.startsWith("TOMORROW summary_resumed_to_max was=PARTIAL now=RESERVED") })
    }

    @Test fun withoutTheResumeTheCardStaysOpen() {
        val st = store()
        val port = Port(listOf(a, b), ArrayDeque(listOf(ReserveOutcome("PARTIAL", "error:ad_timeout", 2), ReserveOutcome("RESERVED", "done", 5, true))))
        val r = runBlocking { TomorrowReserveRunner(port, st, settings(), runDay, "TM_1").run() }
        assertEquals(1, r.reserved); assertEquals(1, r.partial); assertFalse(r.complete)
        assertEquals("PARTIAL", st.cardState(target, TomorrowReservePolicy.identity(a)))
    }

    @Test fun onlyAProvedMaxUpgradesAndNothingElse() {
        fun o(c: TomorrowCard, result: String, reason: String = "x") = TomorrowOutcome(c, TomorrowReservePolicy.identity(c), result, reason)
        val states = mapOf(TomorrowReservePolicy.identity(a) to "RESERVED", TomorrowReservePolicy.identity(b) to "ALREADY")
        val got = TomorrowReservePolicy.settledLater(listOf(o(a, "UNROUTED"), o(b, "PARTIAL"))) { states[it] }
        assertEquals("RESERVED", got[0].result)
        assertEquals("ALREADY is not a 5/5 of this pass", "PARTIAL", got[1].result)
        // A card tapped before this pass counts as already handled, never as a new reservation.
        assertEquals("ALREADY_HANDLED", TomorrowReservePolicy.settledLater(listOf(o(a, "UNCONFIRMED", "prior_state=SUBMITTED:x"))) { states[it] }[0].result)
        assertEquals("ALREADY_HANDLED", TomorrowReservePolicy.settledLater(listOf(o(a, "UNCONFIRMED", "submit_refused"))) { states[it] }[0].result)
        // Read problems never become done.
        for (bad in listOf("OPEN_FAILED", "MISMATCH", "JOIN_UNCLEAR", "PERIOD_UNREAD", "DEFERRED"))
            assertEquals(bad, TomorrowReservePolicy.settledLater(listOf(o(a, bad))) { states[it] }[0].result)
    }

    @Test fun aPageIsDoneOnlyWhenAllItsCardsSettled() {
        fun o(c: TomorrowCard, result: String) = TomorrowOutcome(c, TomorrowReservePolicy.identity(c), result, "x")
        val page = listOf(TomorrowPage(Cat.WALK, "PARTIAL"))
        val spans = mapOf(Cat.WALK to (0 until 2))
        assertEquals("DONE", TomorrowReservePolicy.settledPages(page, spans, listOf(o(a, "RESERVED"), o(b, "RESERVED"))).single().result)
        assertEquals("PARTIAL", TomorrowReservePolicy.settledPages(page, spans, listOf(o(a, "RESERVED"), o(b, "OPEN_FAILED"))).single().result)
        assertEquals("no card on record", "PARTIAL", TomorrowReservePolicy.settledPages(page, mapOf(Cat.WALK to (0 until 0)), emptyList()).single().result)
        assertEquals("other page results stay", "STOPPED",
            TomorrowReservePolicy.settledPages(listOf(TomorrowPage(Cat.WALK, "STOPPED")), spans, listOf(o(a, "RESERVED"), o(b, "RESERVED"))).single().result)
    }
}
