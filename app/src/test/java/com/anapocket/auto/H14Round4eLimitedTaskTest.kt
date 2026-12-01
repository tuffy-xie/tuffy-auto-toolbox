package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * H14 R4e 接限定任务: the production runner, policy and store, with only the phone UI replaced by a scripted port.
 * The real-record replay uses 1,560 (page, snapshot day, title, period) rows Tuffy recorded on the four category pages.
 */
class H14Round4eLimitedTaskTest {
    @get:Rule val tmp = TemporaryFolder()
    private val oisix = "徒歩2㎞で達成！Oisixの「おせち」をお得にGETしよう！"
    private val one = "ONEコラボ記念！1週間で徒歩7km移動しよう！"

    private class FakePort(val pages: Map<Cat, List<LimitedListCard>>, val details: Map<String, LimitedDetail>,
                           val tapOk: Boolean = true, val joinShows: Boolean = true) : LimitedPort {
        val prepared = mutableListOf<Cat>(); val opened = mutableListOf<String>(); val taps = mutableListOf<String>(); var current: LimitedListCard? = null
        val lines = mutableListOf<String>()
        override fun stopped() = false
        override suspend fun prepare(cat: Cat): Boolean { prepared.add(cat); return true }
        override suspend fun scan(cat: Cat) = pages[cat].orEmpty()
        override suspend fun open(card: LimitedListCard): Boolean { current = card; opened.add(LimitedTaskPolicy.identity(card)); return details.containsKey(LimitedTaskPolicy.identity(card)) }
        override suspend fun detail() = details.getValue(LimitedTaskPolicy.identity(current!!))
        override suspend fun tapPlainJoin(): Boolean { taps.add(LimitedTaskPolicy.identity(current!!)); return tapOk }
        override suspend fun joinedObserved(card: LimitedListCard) = joinShows
        override suspend fun close() { current = null }
        override fun log(line: String) { lines.add(line) }
    }
    private fun plain(title: String, deadline: String, text: List<String> = listOf("徒歩で2km移動するとポイント獲得"), attended: Boolean = false,
                      joins: Int = 1, boost: Boolean = true) = LimitedDetail(title, deadline, attended, joins, joins == 1, "参加する", boost, text)
    private fun settings(vararg on: Cat, ticked: Boolean = true) =
        AppSettings(catEnabled = Cat.values().associate { it.name to (it in on) }, limitedEnabled = ticked)
    private fun store(name: String = "l") = LimitedTaskStore(FileSharedPreferences(File(tmp.root, "$name.prefs")))
    private fun run(port: FakePort, s: AppSettings, st: LimitedTaskStore = store(), today: String = "2026-12-01", run: String = "RT_1") =
        runBlocking { LimitedTaskRunner(port, st, s, today, run).run() }

    @Test fun switchIsOffByDefaultAndThenNothingIsScannedOrTapped() {
        assertFalse(AppSettings().limitedEnabled)
        assertFalse(AppSettings.fromJson("""{"enabled":true,"hour":0,"minute":3}""").limitedEnabled)  // configs saved before R4e
        assertTrue(AppSettings.fromJson(AppSettings(limitedEnabled = true).toJson()).limitedEnabled)
        val port = FakePort(mapOf(Cat.WALK to listOf(LimitedListCard(Cat.WALK, oisix, "2026/12/25まで"))), emptyMap())
        val r = run(port, settings(Cat.WALK, ticked = false))
        assertFalse(r.ran); assertTrue(port.prepared.isEmpty() && port.opened.isEmpty() && port.taps.isEmpty())
        assertFalse(LimitedStepGate.mayRun("DONE", false, true, false))
        assertTrue(LimitedStepGate.mayRun("DONE", false, true, true))
        assertTrue(LimitedStepGate.mayRun("PARTIALLY_COMPLETED", false, true, true))
        assertFalse(LimitedStepGate.mayRun("BLOCKED", false, true, true))
        assertFalse(LimitedStepGate.mayRun("DONE", true, true, true))
    }

    @Test fun onlyTheUsersOwnCategoriesAreScannedAndOtherModesAreOnlyListed() {
        val walkPage = listOf(
            LimitedListCard(Cat.WALK, oisix, "2026/12/25まで"),
            LimitedListCard(Cat.WALK, "夏のおでかけ！1カ月間で徒歩と自転車にて合計150km移動しよう！", "2026/12/31まで"),
            LimitedListCard(Cat.WALK, "4周年ありがとう 自転車で4km移動チャレンジ！", "2026/12/31まで"))
        val port = FakePort(mapOf(Cat.WALK to walkPage, Cat.BIKE to walkPage), mapOf(
            LimitedTaskPolicy.identity(walkPage[0]) to plain(oisix, "2026/12/25まで")))
        val r = run(port, settings(Cat.WALK))
        assertEquals(listOf(Cat.WALK), port.prepared.distinct())                 // BIKE/CAR/MOV_ANY/FLIGHT pages are never opened
        assertEquals(listOf(LimitedTaskPolicy.identity(walkPage[0])), port.taps)  // only the walk-only card is joined
        val listed = r.outcomes.associate { it.card.title to (it.result + ":" + it.reason) }
        assertEquals("CATEGORY_NOT_ENABLED:needs:BIKE", listed.getValue(walkPage[1].title))
        assertEquals("CATEGORY_NOT_ENABLED:needs:BIKE", listed.getValue(walkPage[2].title))
        // A combined card counts only when every component category is on and its condition is explicit.
        val both = FakePort(mapOf(Cat.WALK to listOf(walkPage[1])), mapOf(LimitedTaskPolicy.identity(walkPage[1]) to
            plain(walkPage[1].title, "2026/12/31まで", listOf("期間中に徒歩と自転車で合計150km移動すると達成"))))
        assertEquals("JOINED", run(both, settings(Cat.WALK, Cat.BIKE), store("b")).outcomes.single().result)
    }

    @Test fun sameTitleWithDifferentPeriodsAreTwoTasksAndOneCardOnTwoPagesIsOne() {
        val a = LimitedListCard(Cat.WALK, oisix, "2026/11/30まで"); val b = LimitedListCard(Cat.WALK, oisix, "2026/12/25まで")
        val again = LimitedListCard(Cat.MOV_ANY, oisix, "2026/12/25まで")
        assertNotEquals(LimitedTaskPolicy.identity(a), LimitedTaskPolicy.identity(b))
        assertEquals(LimitedTaskPolicy.identity(b), LimitedTaskPolicy.identity(again))
        val port = FakePort(mapOf(Cat.WALK to listOf(a, b), Cat.MOV_ANY to listOf(again)),
            mapOf(LimitedTaskPolicy.identity(a) to plain(oisix, "2026/11/30まで"), LimitedTaskPolicy.identity(b) to plain(oisix, "2026/12/25まで")))
        val r = run(port, settings(Cat.WALK, Cat.MOV_ANY), today = "2026-11-05")
        assertEquals(2, port.taps.size); assertEquals(port.taps.toSet().size, port.taps.size)
        assertEquals(listOf("JOINED", "JOINED"), r.outcomes.map { it.result })
        // A detail sheet showing the other period is never joined for this card.
        val wrong = FakePort(mapOf(Cat.WALK to listOf(b)), mapOf(LimitedTaskPolicy.identity(b) to plain(oisix, "2026/11/30まで")))
        assertEquals("MANUAL:detail_period_mismatch_or_unreadable", run(wrong, settings(Cat.WALK), store("w")).outcomes.single().let { it.result + ":" + it.reason })
        assertTrue(wrong.taps.isEmpty())
    }

    @Test fun alreadyJoinedOrUncertainCardsAreNeverTappedAgain() {
        val c = LimitedListCard(Cat.WALK, oisix, "2026/12/25まで"); val id = LimitedTaskPolicy.identity(c)
        // The detail sheet already shows it joined.
        val seen = FakePort(mapOf(Cat.WALK to listOf(c)), mapOf(id to plain(oisix, "2026/12/25まで", attended = true)))
        val st = store()
        assertEquals("ALREADY_JOINED", run(seen, settings(Cat.WALK), st).outcomes.single().result)
        assertTrue(seen.taps.isEmpty()); assertEquals("JOINED", st.state(id))
        val next = FakePort(mapOf(Cat.WALK to listOf(c)), mapOf(id to plain(oisix, "2026/12/25まで")))
        assertEquals("ALREADY_HANDLED", run(next, settings(Cat.WALK), st, run = "RT_2").outcomes.single().result)
        assertTrue(next.opened.isEmpty() && next.taps.isEmpty())
        // A join whose result was not observed stays UNCONFIRMED and survives a restart (new store over the same file).
        val unclear = FakePort(mapOf(Cat.WALK to listOf(c)), mapOf(id to plain(oisix, "2026/12/25まで")), joinShows = false)
        assertEquals("UNCONFIRMED", run(unclear, settings(Cat.WALK), store("u")).outcomes.single().result)
        val after = FakePort(mapOf(Cat.WALK to listOf(c)), mapOf(id to plain(oisix, "2026/12/25まで")))
        assertEquals("ALREADY_HANDLED", run(after, settings(Cat.WALK), store("u"), run = "RT_3").outcomes.single().result)
        assertTrue(after.taps.isEmpty())
        // A reservation left by a killed process blocks the tap as well.
        val killed = store("k"); assertTrue(killed.reserve(id, "RT_dead"))
        val p = FakePort(mapOf(Cat.WALK to listOf(c)), mapOf(id to plain(oisix, "2026/12/25まで")))
        run(p, settings(Cat.WALK), store("k")); assertTrue(p.taps.isEmpty())
    }

    @Test fun unclearOrExtraConditionsAreListedAndNeverSubmitted() {
        val cards = listOf(
            LimitedListCard(Cat.WALK, "【徒歩1km移動】＋【アンケート合計1,000pt】のW達成で＋1,500pt！", "2026/12/15まで"),
            LimitedListCard(Cat.WALK, "冬のおでかけ 徒歩3km移動チャレンジ", "2026/12/20まで"),   // detail asks for a check-in
            LimitedListCard(Cat.WALK, "冬の特別チャレンジ 5km", "2026/12/21まで"),               // no mode anywhere
            LimitedListCard(Cat.WALK, "歳末ウォーク 徒歩4km", "2026/12/22まで"),                  // only a video-boost join
            LimitedListCard(Cat.WALK, "年末ウォーク 徒歩6km", "2026/12/23まで"),                  // detail is another card
            LimitedListCard(Cat.WALK, "期限不明ウォーク 徒歩1km", null))
        val d = mapOf(
            LimitedTaskPolicy.identity(cards[1]) to plain(cards[1].title, "2026/12/20まで", listOf("対象店舗でチェックインして徒歩3km")),
            LimitedTaskPolicy.identity(cards[2]) to plain(cards[2].title, "2026/12/21まで", listOf("期間中に5km達成")),
            LimitedTaskPolicy.identity(cards[3]) to plain(cards[3].title, "2026/12/22まで", joins = 0, boost = true),
            LimitedTaskPolicy.identity(cards[4]) to plain("別のチャレンジ", "2026/12/23まで"))
        val port = FakePort(mapOf(Cat.WALK to cards), d)
        val r = run(port, settings(Cat.WALK, Cat.BIKE, Cat.CAR, Cat.MOV_ANY))
        assertTrue("nothing may be tapped", port.taps.isEmpty())
        assertEquals(listOf("MANUAL:extra_condition:アンケート", "MANUAL:extra_condition:店舗", "MANUAL:condition_unclear",
            "MANUAL:ad_join_only", "MANUAL:detail_title_mismatch", "MANUAL:deadline_unreadable"),
            r.outcomes.map { it.result + ":" + it.reason })
        // Manual entries do not block a later, clearer look; joined/reserved/unconfirmed do.
        assertFalse(store().blocks(LimitedTaskPolicy.identity(cards[2])))
    }

    @Test fun regularWeeklyDailyAndSameDayCardsAreNotTreatedAsLimited() {
        val today = "2026-12-01"; val all: (Cat) -> Boolean = { true }
        fun kind(t: String, d: String?) = LimitedTaskPolicy.list(LimitedListCard(Cat.WALK, t, d), today, all).let { it.kind.name + ":" + it.reason }
        assertEquals("NOT_LIMITED:regular_card", kind("徒歩で2km移動しよう！", "2026/12/2まで"))
        assertEquals("NOT_LIMITED:regular_card", kind("車、電車、モノレールで50km移動しよう！", "2026/12/9まで"))
        assertEquals("NOT_LIMITED:recurring_weekly", kind("【毎週月曜日更新】移動手段問わず1週間で500km移動しよう！", "2026/12/6まで"))
        assertEquals("NOT_LIMITED:daily_card", kind("元気にお出かけ💪1日5km歩こう🚶", "2026/12/3まで"))
        assertEquals("NOT_LIMITED:same_day_card", kind("徒歩や自転車で合計2kmのエコ移動をしよう！", "2026/12/1まで"))
        assertEquals("CANDIDATE:movement_condition", kind(oisix, "2026/12/25まで"))
        assertEquals("CANDIDATE:movement_condition", kind(one, "2026/12/7まで"))
    }

    @Test fun realRecordsYieldOnlyTheThreeLimitedMovementCards() {
        val rows = javaClass.getResourceAsStream("/h14r4e/real_cards_with_deadlines.tsv")!!.bufferedReader(Charsets.UTF_8).readLines()
            .filter { it.isNotBlank() }.map { it.split('\t') }
        assertEquals(1560, rows.size)
        // 3 rows came from snapshots whose page could not be read from the file name; they are left out, not guessed.
        val known = rows.filter { r -> Cat.values().any { it.name == r[0] } }
        assertEquals(1557, known.size)
        val candidates = linkedSetOf<String>(); val manual = linkedSetOf<String>()
        for ((page, day, title, deadline) in known) {
            val card = LimitedListCard(Cat.valueOf(page), title, deadline)
            val v = LimitedTaskPolicy.list(card, day) { true }
            when (v.kind) { LimitedKind.CANDIDATE -> candidates.add(LimitedTaskPolicy.identity(card)); LimitedKind.MANUAL -> manual.add(LimitedTaskPolicy.identity(card) + " " + v.reason); else -> {} }
        }
        assertEquals(setOf("徒歩2kmで達成！Oisixの「おせち」をお得にGETしよう！|2026-11-30", "徒歩2kmで達成！Oisixの「おせち」をお得にGETしよう！|2026-12-25",
            "ONEコラボ記念！1週間で徒歩7km移動しよう！|2026-11-01"), candidates)
        // Listed for the user, never opened: the survey card, and travel-mode cards whose title states no distance.
        assertTrue(manual.toString(), "【徒歩1km移動】＋【アンケート合計1,000pt】のW達成で＋1,500pt！|2026-11-15 extra_condition:アンケート" in manual)
        for (m in manual) {
            assertTrue(m, m.contains(" extra_condition:") || m.endsWith("distance_not_in_title"))
            if (m.endsWith("distance_not_in_title")) assertTrue(m, LimitedTaskPolicy.modes(m.substringBefore('|')).isNotEmpty())
        }
        println("H14R4E_REAL candidates=$candidates manual=$manual")
    }
}
