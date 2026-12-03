package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** 12/03 review of the R4h limited step: page choice for a card listed on several pages, and "no page opened" reporting. */
class R4hLimitedReviewTest {
    @get:Rule val tmp = TemporaryFolder()
    private val title = "冬の大移動！期間中に合計30km移動しよう！"

    private class Port(val pages: Map<Cat, List<LimitedListCard>>, val prepareOk: Boolean = true) : LimitedPort {
        val taps = mutableListOf<Cat>(); var current: LimitedListCard? = null
        override fun stopped() = false
        override suspend fun prepare(cat: Cat) = prepareOk
        override suspend fun scan(cat: Cat) = pages[cat].orEmpty()
        override suspend fun open(card: LimitedListCard): Boolean { current = card; return true }
        override suspend fun detail() = LimitedDetail(current!!.title, current!!.deadline, false, 1, true, "参加する", true, listOf("合計30km移動すると達成"))
        override suspend fun tapPlainJoin(): Boolean { taps.add(current!!.page); return true }
        override suspend fun joinedObserved(card: LimitedListCard) = true
        override suspend fun close() { current = null }
        override fun log(line: String) {}
    }
    private fun settings(km: Map<Cat, Int>) = AppSettings(catEnabled = Cat.values().associate { it.name to (it in km) },
        catKm = Cat.values().associate { it.name to (km[it] ?: 5) }, limitedEnabled = true)
    private fun run(p: Port, s: AppSettings, name: String) =
        runBlocking { LimitedTaskRunner(p, LimitedTaskStore(FileSharedPreferences(File(tmp.root, "$name.prefs"))), s, "2026-12-04", "RT_R").run() }

    @Test fun aCardOverTheFirstPagesKmIsStillJoinedFromAPageThatAdmitsIt() {
        // WALK (5 km) is scanned before CAR (150 km); the same 30 km card on both pages is joined once, from the CAR page.
        val pages = mapOf(Cat.WALK to listOf(LimitedListCard(Cat.WALK, title, "2026/12/31まで")),
            Cat.CAR to listOf(LimitedListCard(Cat.CAR, title, "2026/12/31まで")))
        val p = Port(pages)
        val r = run(p, settings(mapOf(Cat.WALK to 5, Cat.CAR to 150)), "a")
        assertEquals(listOf(Cat.CAR), p.taps)
        assertEquals("JOINED", r.outcomes.single().result)
        // Only on the 5 km page: still skipped as over the limit.
        val only = Port(mapOf(Cat.WALK to pages.getValue(Cat.WALK)))
        assertEquals("OVER_LIMIT", run(only, settings(mapOf(Cat.WALK to 5, Cat.CAR to 150)), "b").outcomes.single().result)
        assertTrue(only.taps.isEmpty())
    }

    @Test fun aCardThatDidNotOpenStillHasItsSheetClosed() {
        var closes = 0
        val p = object : LimitedPort {
            override fun stopped() = false
            override suspend fun prepare(cat: Cat) = true
            override suspend fun scan(cat: Cat) = listOf(LimitedListCard(Cat.CAR, title, "2026/12/31まで"))
            override suspend fun open(card: LimitedListCard) = false
            override suspend fun detail(): LimitedDetail = error("not opened")
            override suspend fun tapPlainJoin(): Boolean = error("never tapped")
            override suspend fun joinedObserved(card: LimitedListCard) = false
            override suspend fun close() { closes++ }
            override fun log(line: String) {}
        }
        val r = runBlocking { LimitedTaskRunner(p, LimitedTaskStore(FileSharedPreferences(File(tmp.root, "e.prefs"))),
            settings(mapOf(Cat.CAR to 150)), "2026-12-04", "RT_R").run() }
        assertEquals("OPEN_FAILED", r.outcomes.single().result); assertEquals(1, closes)
    }

    @Test fun noPageOpenedIsNotReportedAsZeroJoined() {
        val r = run(Port(emptyMap(), prepareOk = false), settings(mapOf(Cat.WALK to 5, Cat.CAR to 150)), "c")
        assertTrue(r.ran); assertTrue(r.noPageOpened); assertEquals(2, r.pagesTried); assertEquals(0, r.pagesPrepared)
        val ok = run(Port(emptyMap()), settings(mapOf(Cat.WALK to 5)), "d")
        assertFalse(ok.noPageOpened); assertEquals(1, ok.pagesPrepared)
        assertFalse(LimitedSummary(false, emptyList()).noPageOpened)
    }
}
