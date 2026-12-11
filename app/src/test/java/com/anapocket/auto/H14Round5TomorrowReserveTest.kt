package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

/** H14 R5 接取明日任务: mode, window, gate, policy, store and the production runner with only the phone UI scripted. */
class H14Round5TomorrowReserveTest {
    @get:Rule val tmp = TemporaryFolder()
    private val today = "2026-12-05"; private val target = "2026-12-06"
    private val walk500 = "徒歩で500m移動しよう！"; private val walk2 = "徒歩で2km移動しよう！"; private val walk7 = "徒歩で7km移動しよう！"
    private val any5 = "移動手段問わず5km移動しよう！"

    private class FakePort(val pages: Map<Cat, List<TomorrowCard>>, val locked: MutableSet<Cat>, val details: Map<String, TomorrowDetail>,
                           val unlockResult: UnlockTap = UnlockTap.RETURNED, val unlockClears: Boolean = true,
                           val outcome: ReserveOutcome = ReserveOutcome("RESERVED", "done", 5, true), val stopAfterPrepares: Int = Int.MAX_VALUE, val scanFails: Set<Cat> = emptySet(),
                           val stopAtUnlockDialog: Boolean = false, val unlockFlow:(suspend ()->UnlockTap)?=null) : TomorrowPort {
        var manualUnit:()->Boolean={true}
        var ordinaryCloseCalls=0
        override suspend fun manualUnitEligible()=manualUnit()
        val prepared = mutableListOf<Cat>(); val unlocks = mutableListOf<Cat>(); val joins = mutableListOf<String>(); val lines = mutableListOf<String>()
        var page: Cat? = null; var current: TomorrowCard? = null; var inDialog = false; var latched = false
        override fun stopped(): Boolean { if (stopAtUnlockDialog && inDialog) latched = true; return prepared.size >= stopAfterPrepares || latched }
        override suspend fun prepare(cat: Cat): Boolean { prepared.add(cat); page = cat; return true }
        override suspend fun locked() = page in locked
        override suspend fun unlock(beforeTap: () -> Boolean): UnlockTap {
            inDialog = true
            if (!beforeTap()) { inDialog = false; return UnlockTap.REFUSED_BEFORE_TAP }
            inDialog = false
            unlocks.add(page!!);val result=unlockFlow?.invoke()?:unlockResult
            if (result == UnlockTap.RETURNED && unlockClears) locked.remove(page!!)
            return result
        }
        override suspend fun scan(cat: Cat): List<TomorrowCard>? = if (cat in scanFails) null else pages[cat].orEmpty()
        override suspend fun open(card: TomorrowCard): Boolean { current = card; return details.containsKey(TomorrowReservePolicy.identity(card)) }
        override suspend fun detail() = details.getValue(TomorrowReservePolicy.identity(current!!))
        val regulars = mutableListOf<ChallengeCard>()
        override suspend fun reserveAndBoost(card: TomorrowCard, regular: ChallengeCard): ReserveOutcome {
            joins.add(TomorrowReservePolicy.identity(current!!)); regulars.add(regular); return outcome }
        override suspend fun close() { ordinaryCloseCalls++;current = null }
        override fun log(line: String) { lines.add(line) }
    }
    private fun card(cat: Cat, title: String, period: String = "2026/12/6まで") = TomorrowCard(cat, title, period)
    private fun free(title: String, period: String = "2026/12/6まで", reservedDay: String? = null, attended: Boolean = false, joinLabel: String = "5ptに参加予約", joins: Int = 1,
                     video: Boolean = true) =
        TomorrowDetail(title, period, attended, reservedDay, joins, joins == 1, joinLabel, video)
    private fun details(vararg c: TomorrowCard) = c.associate { TomorrowReservePolicy.identity(it) to free(it.title, it.period!!) }
    private fun settings(mode: AnaMode = AnaMode.BOTH, vararg on: Cat = arrayOf(Cat.WALK, Cat.MOV_ANY), km: Int = 5) =
        AppSettings(anaMode = mode.name, catEnabled = Cat.values().associate { it.name to (it in on) }, catKm = Cat.values().associate { it.name to km })
    private fun store(name: String = "t") = TomorrowReserveStore(FileSharedPreferences(File(tmp.root, "$name.prefs")))
    private fun run(port: FakePort, s: AppSettings, st: TomorrowReserveStore = store(), run: String = "TM_1") =
        runBlocking { TomorrowReserveRunner(port, st, s, today, run).run() }
    private fun jst(h: Int, m: Int, day: Int = 5) = ZonedDateTime.of(2026, 12, day, h, m, 0, 0, ZoneId.of("Asia/Tokyo")).toInstant().toEpochMilli()

    @Test fun manualReadFailureAfterFirstCardStopsFollowingUnitsWithoutTouchingNightUnlockAuthority()=runBlocking{
        val a=card(Cat.WALK,walk500);val b=card(Cat.WALK,walk2);val st=store("fenced")
        val f=FakePort(mapOf(Cat.WALK to listOf(a,b)),mutableSetOf(),details(a,b))
        val guard=ManualTomorrowFaultFence();var failures=0;val opened=mutableListOf<String>()
        val p=object:TomorrowPort by f{
            override fun stopped()=guard.stopped||f.stopped()
            override suspend fun open(card:TomorrowCard):Boolean{opened+=card.title;return f.open(card)}
            override suspend fun close(){guard.step(Unit,{failures++}){throw IllegalStateException("classification_unreadable")}}
        }
        val result=TomorrowReserveRunner(p,st,settings(AnaMode.BOTH,Cat.WALK,Cat.CAR),today,"TM_manual",onlyOpenCategories=true).run()
        assertTrue(result.stoppedEarly);assertEquals(1,failures);assertEquals(listOf(a.title),opened)
        assertEquals(listOf(TomorrowReservePolicy.identity(a)),f.joins);assertEquals(listOf(Cat.WALK),f.prepared)
        assertTrue(st.mayUnlock(target,Cat.WALK));assertNull(st.tabState(target,Cat.WALK))
        assertNull(st.cardState(target,TomorrowReservePolicy.identity(b)))
        var action=0;guard.step(Unit,{failures++}){action++};assertEquals(0,action)
    }

    @Test fun manualReservedMarkDoesNotSettleTheEveningRowOrOpenAnAmbiguousPriorCard()=runBlocking{
        val a=card(Cat.WALK,walk500);val b=card(Cat.WALK,walk2);val st=store("inspect_only")
        assertTrue(st.submit(target,TomorrowReservePolicy.identity(b),"TM_noon"))
        val f=FakePort(mapOf(Cat.WALK to listOf(a,b)),mutableSetOf(),details(a,b)+
            (TomorrowReservePolicy.identity(a) to free(a.title,reservedDay=target)))
        val opened=mutableListOf<String>();val p=object:TomorrowPort by f{
            override suspend fun open(card:TomorrowCard):Boolean{opened+=card.title;return f.open(card)}
        }
        val result=TomorrowReserveRunner(p,st,settings(AnaMode.BOTH,Cat.WALK),today,"TM_manual",onlyOpenCategories=true).run()
        assertEquals(listOf(a.title),opened);assertTrue(f.joins.isEmpty());assertFalse(result.complete)
        assertEquals(listOf("OBSERVED_RESERVED","UNCONFIRMED"),result.outcomes.map{it.result})
        assertFalse(result.supportsExistingLocalReview)
        assertNull(st.cardState(target,TomorrowReservePolicy.identity(a)))
        assertEquals("SUBMITTED",st.cardState(target,TomorrowReservePolicy.identity(b)))
        assertNull(st.tabState(target,Cat.WALK))
    }

    @Test fun bookingOnlyAndSeparatelyUnconfirmedCardRetainTheOriginalLocalReviewWithoutResubmit(){
        val a=card(Cat.WALK,walk500);val b=card(Cat.WALK,walk2)
        val st=store("mixed_booking")
        assertTrue(st.submit(target,TomorrowReservePolicy.identity(b),"TM_noon"))
        val f=FakePort(mapOf(Cat.WALK to listOf(a,b)),mutableSetOf(),details(a,b)+
            (TomorrowReservePolicy.identity(a) to free(a.title,reservedDay=target)))
        val r=run(f,settings(AnaMode.BOTH,Cat.WALK),st)
        assertEquals(listOf("OBSERVED_RESERVED","UNCONFIRMED"),r.outcomes.map{it.result})
        assertTrue(r.supportsExistingLocalReview)
        assertFalse(r.complete);assertEquals(0,r.reserved);assertTrue(f.joins.isEmpty())
        assertEquals("SUBMITTED",st.cardState(target,TomorrowReservePolicy.identity(b)))
    }
    @Test fun finalCardFocusLossCannotPublishCompletionEvenIfNoFollowingUnitReadsTheFence()=runBlocking{
        val a=card(Cat.WALK,walk500);val f=FakePort(mapOf(Cat.WALK to listOf(a)),mutableSetOf(),details(a))
        var focus=true
        val p=object:TomorrowPort by f {
            override fun stopped()=!focus||f.stopped()
            override suspend fun close(){focus=false}
        }
        val raw=TomorrowReserveRunner(p,store("last_lost"),settings(AnaMode.BOTH,Cat.WALK),today,"TM_f",onlyOpenCategories=true).run()
        assertEquals(1,raw.reserved)
        val terminal=ManualTomorrowPolicy.terminal(raw){!p.stopped()}
        assertTrue(terminal.stoppedEarly);assertFalse(terminal.complete);assertEquals(1,terminal.reserved)
        assertTrue(ManualTomorrowPolicy.terminal(raw.copy(stoppedEarly=false)){true}.complete)
        assertFalse(ManualTomorrowPolicy.terminal(raw){throw IllegalStateException("unreadable")}.complete)
    }

    @Test fun originalGridActuallyUsesTheControllerOnceButKnownRefusalAndLockedClassNeverSubmit()=runBlocking{
        val a=card(Cat.WALK,walk500);val key=TomorrowReservePolicy.identity(a)
        suspend fun runCase(tag:String,lock:Boolean,ok:Boolean,out:ReserveOutcome):Pair<FakePort,TomorrowReserveStore>{
            val st=store(tag);val f=FakePort(mapOf(Cat.WALK to listOf(a)),(if(lock)setOf(Cat.WALK)else emptySet()).toMutableSet(),details(a),outcome=out)
            val p=object:TomorrowPort by f {override suspend fun gridInitialAvailable(c:TomorrowCard,card:ChallengeCard)=ok}
            TomorrowReserveRunner(p,st,settings(AnaMode.BOTH,Cat.WALK),today,"TM_test",onlyOpenCategories=true,grid=true).run()
            return f to st
        }
        val (yes,s)=runCase("gok",false,true,ReserveOutcome("RESERVED","official",5,true))
        assertEquals(1,yes.joins.size);assertEquals("RESERVED",s.cardState(target,key))
        val (denied,s2)=runCase("gd",false,false,ReserveOutcome("RESERVED","unused",5,true))
        assertTrue(denied.joins.isEmpty());assertNull(s2.cardState(target,key))
        val (locked,s3)=runCase("glock",true,true,ReserveOutcome("RESERVED","unused",5,true))
        assertTrue(locked.unlocks.isEmpty());assertTrue(locked.joins.isEmpty());assertNull(s3.cardState(target,key))
        val (_,s4)=runCase("gnosend",false,true,ReserveOutcome("GRID_NO_SUBMIT","guard"))
        assertNull(s4.cardState(target,key))
    }
    @Test fun modeDefaultsToTodayOnlyAndRoundTrips() {
        assertEquals(AnaMode.TODAY, AppSettings().mode)
        assertEquals(AnaMode.TODAY, AppSettings.fromJson("""{"enabled":true,"hour":0,"minute":3}""").mode)  // configs saved before R5
        assertEquals(19, AppSettings().tomorrowHour); assertEquals(0, AppSettings().tomorrowMinute)
        val s = AppSettings.fromJson(AppSettings(anaMode = "BOTH", tomorrowHour = 20, tomorrowMinute = 15).toJson())
        assertEquals(AnaMode.BOTH, s.mode); assertEquals(20, s.tomorrowHour); assertEquals(15, s.tomorrowMinute)
        assertEquals(AnaMode.TODAY, AppSettings.fromJson("""{"anaMode":"garbage"}""").mode)
        assertTrue(AnaMode.TODAY.today && !AnaMode.TODAY.tomorrow)
        assertTrue(!AnaMode.TOMORROW.today && AnaMode.TOMORROW.tomorrow)
        assertTrue(AnaMode.BOTH.today && AnaMode.BOTH.tomorrow)
    }

    @Test fun windowStartsAt19RescansAt2230AndNeverStartsLate() {
        assertEquals(19 * 60, TomorrowWindowPolicy.start(19, 0))
        assertEquals(23 * 60, TomorrowWindowPolicy.start(23, 50))  // capped: at least 30 min before 23:30
        assertEquals(listOf(19 * 60, 22 * 60 + 30), TomorrowWindowPolicy.slots(19 * 60))
        assertEquals(listOf(22 * 60 + 15), TomorrowWindowPolicy.slots(22 * 60 + 15))  // rescan too close to the start
        assertEquals(22 * 60 + 30, TomorrowWindowPolicy.nextSlot(19 * 60, 19 * 60))
        assertNull(TomorrowWindowPolicy.nextSlot(22 * 60 + 30, 19 * 60))
        assertTrue(TomorrowWindowPolicy.hasRoom(23 * 60 + 20)); assertFalse(TomorrowWindowPolicy.hasRoom(23 * 60 + 21))
    }

    @Test fun alarmGoesToTodaysNextSlotThenTomorrowsStartInJst() {
        val start = 19 * 60
        assertEquals(jst(19, 0), TomorrowAlarm.nextAt(jst(0, 3), start))
        assertEquals(jst(22, 30), TomorrowAlarm.nextAt(jst(19, 0), start))
        assertEquals(jst(22, 30), TomorrowAlarm.nextAt(jst(20, 10), start))
        assertEquals(jst(19, 0, day = 6), TomorrowAlarm.nextAt(jst(22, 30), start))
        assertEquals(jst(19, 0, day = 6), TomorrowAlarm.nextAt(jst(23, 59), start))
    }

    @Test fun gateLetsTodaysWorkWinAndSkipsOutsideTheWindow() {
        val start = 19 * 60
        fun d(mode: AnaMode = AnaMode.BOTH, on: Boolean = true, now: Int = 19 * 60, connected: Boolean = true, running: Boolean = false,
              checkin: Boolean = false, retry: Boolean = false, dispatched: Boolean = true, safety: Boolean = false) =
            TomorrowGate.decide(mode, on, now, start, connected, running, checkin, retry, dispatched, safety)
        assertTrue(TomorrowGate.todaySettled(true, "DONE")); assertTrue(TomorrowGate.todaySettled(true, "BLOCKED"))
        assertFalse(TomorrowGate.todaySettled(true, "RUNNING")); assertFalse(TomorrowGate.todaySettled(true, null))
        assertFalse(TomorrowGate.todaySettled(false, "DONE"))
        assertEquals(TomorrowGateResult.Start, d())
        assertEquals(TomorrowGateResult.Skip("mode_today"), d(mode = AnaMode.TODAY))
        assertEquals(TomorrowGateResult.Skip("schedule_disabled"), d(on = false))
        assertEquals(TomorrowGateResult.Skip("account_safety_pending"), d(safety = true))
        assertEquals(TomorrowGateResult.Skip("before_window"), d(now = 18 * 60 + 59))
        assertEquals(TomorrowGateResult.Skip("too_late"), d(now = 23 * 60 + 25))
        assertEquals(TomorrowGateResult.Defer("service_not_connected"), d(connected = false))
        assertEquals(TomorrowGateResult.Defer("another_run_active"), d(running = true))
        assertEquals(TomorrowGateResult.Defer("checkin_pending"), d(checkin = true))
        assertEquals(TomorrowGateResult.Defer("today_retry_pending"), d(retry = true))
        assertEquals(TomorrowGateResult.Defer("today_run_not_settled"), d(dispatched = false))
        assertEquals(TomorrowGateResult.Start, d(mode = AnaMode.TOMORROW, dispatched = false))  // tomorrow only has no today run to wait for
    }

    @Test fun policyReadsLockReceiptAndReservedDay() {
        assertTrue(TomorrowReservePolicy.locked(listOf("LOCKED", "動画視聴で事前参加のロックを解除（各タブごとに一回のみ必要）", "解除する")))
        assertTrue(TomorrowReservePolicy.locked(listOf("LOCKED", "解除する")))
        assertFalse(TomorrowReservePolicy.locked(listOf("徒歩で500m移動しよう！", "解除")))
        assertTrue(TomorrowReservePolicy.unlockDialog(listOf("ロックを解除しますか？", "動画を見てロックを解除", "今はしない")))
        assertTrue(TomorrowReservePolicy.reservedReceipt(listOf("参加予約ができました！", "OK")))
        assertEquals("2026-12-05", TomorrowReservePolicy.reservedDay(listOf("RESERVED", "参加予約日：2026/12/5")))
        assertEquals(target, TomorrowReservePolicy.target(today))
        assertEquals("2027-01-01", TomorrowReservePolicy.target("2026-12-31"))
    }

    @Test fun listTakesOnlyTomorrowsRegularCardsWithinTheUsersKm() {
        val s = settings(km = 5)
        assertEquals(TomorrowKind.RESERVE, TomorrowReservePolicy.list(card(Cat.WALK, walk2), target, s).kind)
        assertEquals(TomorrowKind.OVER_LIMIT, TomorrowReservePolicy.list(card(Cat.WALK, walk7), target, s).kind)
        assertEquals(TomorrowKind.WRONG_DAY, TomorrowReservePolicy.list(card(Cat.WALK, walk2, "2026/12/5まで"), target, s).kind)
        assertEquals(TomorrowKind.CATEGORY_OFF, TomorrowReservePolicy.list(card(Cat.BIKE, "自転車で3km移動しよう！"), target, s).kind)
        assertEquals(TomorrowKind.NOT_REGULAR, TomorrowReservePolicy.list(card(Cat.WALK, "ONEコラボ記念！1週間で徒歩7km移動しよう！"), target, s).kind)
        assertEquals(TomorrowKind.OTHER_CATEGORY, TomorrowReservePolicy.list(card(Cat.MOV_ANY, walk2), target, s).kind)
    }

    @Test fun detailNeedsTheSameCardAndTheVideoReserveKey() {
        val c = card(Cat.WALK, walk2)
        assertEquals(TomorrowKind.RESERVE, TomorrowReservePolicy.detail(c, free(walk2), target).kind)
        assertEquals(TomorrowKind.MISMATCH, TomorrowReservePolicy.detail(c, free(walk500), target).kind)
        assertEquals(TomorrowKind.ALREADY_RESERVED, TomorrowReservePolicy.detail(c, free(walk2, reservedDay = target), target).kind)
        assertEquals(TomorrowKind.ALREADY_RESERVED, TomorrowReservePolicy.detail(c, free(walk2, attended = true), target).kind)
        assertEquals(TomorrowKind.MISMATCH, TomorrowReservePolicy.detail(c, free(walk2, period = "2026/12/5まで"), target).kind)
        // Review P1-5: an unread period, or a reservation for another day, never passes as this card.
        assertEquals(TomorrowKind.MISMATCH, TomorrowReservePolicy.detail(c, TomorrowDetail(walk2, null, false, null, 1, true, "5ptに参加予約"), target).kind)
        assertEquals(TomorrowKind.MISMATCH, TomorrowReservePolicy.detail(c, free(walk2, reservedDay = "2026-12-05"), target).kind)
        // R5b: the free 「5ptに参加予約」 alone is never enough; the video key decides (the free control is never used).
        assertEquals(TomorrowKind.JOIN_UNCLEAR, TomorrowReservePolicy.detail(c, free(walk2, video = false), target).kind)
        assertEquals(TomorrowKind.RESERVE, TomorrowReservePolicy.detail(c, free(walk2, joins = 0), target).kind)
    }

    @Test fun storeAllowsOneUnlockVideoPerTabAndDay() {
        val st = store()
        assertTrue(st.mayUnlock(target, Cat.WALK)); assertTrue(st.dispatchUnlock(target, Cat.WALK, "A"))
        assertFalse(st.dispatchUnlock(target, Cat.WALK, "B")); assertFalse(st.mayUnlock(target, Cat.WALK))
        st.tab(target, Cat.WALK, "A", "UNLOCK_UNCONFIRMED"); assertFalse(st.mayUnlock(target, Cat.WALK))
        assertTrue(st.mayUnlock("2026-12-07", Cat.WALK)); assertTrue(st.mayUnlock(target, Cat.MOV_ANY))
        st.tab(target, Cat.CAR, "A", "NOT_DISPATCHED"); assertTrue(st.mayUnlock(target, Cat.CAR))
        assertEquals(1, st.unlockVideos(target))
        assertTrue(st.submit(target, "x", "A")); assertFalse(st.submit(target, "x", "B"))
    }

    @Test fun todayOnlyModeTouchesNothing() {
        val w = card(Cat.WALK, walk2)
        val port = FakePort(mapOf(Cat.WALK to listOf(w)), mutableSetOf(Cat.WALK), details(w))
        val r = run(port, settings(AnaMode.TODAY))
        assertFalse(r.ran); assertTrue(port.prepared.isEmpty() && port.unlocks.isEmpty() && port.joins.isEmpty())
    }

    @Test fun lockedTabGetsOneVideoThenEveryWantedCardIsReservedOnce() {
        val a = card(Cat.WALK, walk500); val b = card(Cat.WALK, walk2); val far = card(Cat.WALK, walk7)
        val st = store()
        val port = FakePort(mapOf(Cat.WALK to listOf(a, b, far)), mutableSetOf(Cat.WALK), details(a, b, far))
        val r = run(port, settings(AnaMode.BOTH, Cat.WALK), st)
        assertEquals(listOf(Cat.WALK), port.unlocks)
        assertEquals(2, r.reserved); assertEquals(1, r.videos); assertTrue(r.complete)
        assertEquals(setOf(TomorrowReservePolicy.identity(a), TomorrowReservePolicy.identity(b)), port.joins.toSet())
        assertEquals("UNLOCKED_BY_AD", st.tabState(target, Cat.WALK))
        // The 22:30 rescan: no second video, no second tap.
        val again = FakePort(mapOf(Cat.WALK to listOf(a, b, far)), mutableSetOf(), details(a, b, far))
        val r2 = run(again, settings(AnaMode.BOTH, Cat.WALK), st, "TM_2")
        assertTrue(again.unlocks.isEmpty() && again.joins.isEmpty()); assertEquals(0, r2.reserved); assertEquals(2, r2.already); assertTrue(r2.complete)
    }

    @Test fun explicitManualThenOriginalEveningPassCannotReplayOldReservationButNewCardCanEnter()=runBlocking{
        val day="2026-12-09";val target="2026-12-10";val period="2026/12/10まで"
        val old=card(Cat.WALK,walk500,period);val held=card(Cat.WALK,walk2,period);val fresh=card(Cat.WALK,walk7,period)
        val st=store("user_and_slot");st.card(target,TomorrowReservePolicy.identity(old),"noon","RESERVED","5/5")
        assertTrue(st.submit(target,TomorrowReservePolicy.identity(held),"noon"))
        val settings=settings(AnaMode.BOTH,Cat.WALK,km=10)
        val access=ManualTomorrowClaim(FileSharedPreferences(File(tmp.root,"one_manual")));val src=ManualTomorrowPolicy.Source(day,target,"TM827250f8-218f-4ae6-b1e7-9f778f330047","parent")
        val id="TM00000000-0000-4000-a000-000000000123"
        fun ui()=FakePort(mapOf(Cat.WALK to listOf(old,held,fresh)),mutableSetOf(),details(old,held,fresh))
        val m=ui();assertTrue(access.claim(src,id){true});val one=TomorrowReserveRunner(m,st,settings,day,id,onlyOpenCategories=true).run()
        assertEquals(listOf(TomorrowReservePolicy.identity(fresh)),m.joins);assertEquals(1,one.unconfirmed);assertFalse(one.complete)
        assertFalse(access.claim(src,id){true});val eve=ui();val two=TomorrowReserveRunner(eve,st,settings,day,"TM_evening").run()
        assertTrue(eve.prepared.isNotEmpty());assertTrue(eve.joins.isEmpty());assertTrue(eve.unlocks.isEmpty());assertEquals(2,two.already);assertEquals(1,two.unconfirmed)
    }

    @Test fun manualOnlyOpenCategoriesNeverAttemptAnyLockAndTwoVerifiedFreshCardsMayContinue()=runBlocking{
        val a=card(Cat.WALK,walk2);val b=card(Cat.WALK,walk7);val locked=card(Cat.MOV_ANY,any5)
        val st=store("open_only");val cfg=settings(AnaMode.BOTH,Cat.WALK,Cat.MOV_ANY,km=10)
        fun port()=FakePort(mapOf(Cat.WALK to listOf(a,b),Cat.MOV_ANY to listOf(locked)),mutableSetOf(Cat.MOV_ANY),details(a,b,locked))
        val v=port();val s=TomorrowReserveRunner(v,st,cfg,today,"TM_manual",onlyOpenCategories=true).run()
        assertEquals(2,s.reserved);assertFalse(s.complete);assertTrue(v.unlocks.isEmpty());assertNull(st.tabState(target,Cat.MOV_ANY))
        assertEquals("MANUAL_LOCKED_REVIEW",s.pages.single{it.cat==Cat.MOV_ANY}.result)
        val other=port();var permits=0;other.manualUnit={++permits==1}
        val s2=TomorrowReserveRunner(other,store("changed"),cfg,today,"TM_other",onlyOpenCategories=true).run()
        assertEquals(1,s2.reserved);assertTrue(s2.stoppedEarly);assertEquals(1,other.joins.size);assertTrue(other.unlocks.isEmpty())
    }

    @Test fun lockedTabWithNothingWantedSpendsNoVideo() {
        val far = card(Cat.WALK, walk7)
        val port = FakePort(mapOf(Cat.WALK to listOf(far)), mutableSetOf(Cat.WALK), details(far))
        val r = run(port, settings(AnaMode.TOMORROW, Cat.WALK))
        assertTrue(port.unlocks.isEmpty()); assertEquals("NOTHING_TO_RESERVE", r.pages.single().result); assertTrue(r.complete)
    }

    @Test fun anUnconfirmedUnlockIsNeverOfferedASecondVideo() {
        val a = card(Cat.WALK, walk2); val st = store()
        val first = FakePort(mapOf(Cat.WALK to listOf(a)), mutableSetOf(Cat.WALK), details(a), unlockClears = false)
        val r = run(first, settings(AnaMode.BOTH, Cat.WALK), st)
        assertEquals(1, first.unlocks.size); assertTrue(first.joins.isEmpty()); assertFalse(r.complete)
        assertEquals("UNLOCK_UNCONFIRMED", st.tabState(target, Cat.WALK))
        val second = FakePort(mapOf(Cat.WALK to listOf(a)), mutableSetOf(Cat.WALK), details(a))
        val r2 = run(second, settings(AnaMode.BOTH, Cat.WALK), st, "TM_2")
        assertTrue(second.unlocks.isEmpty()); assertEquals("LOCKED_VIDEO_USED", r2.pages.single().result)
    }

    @Test fun aStuckVideoStopsThePassAndANoReceiptIsNeverTappedAgain() {
        val a = card(Cat.WALK, walk2); val m = card(Cat.MOV_ANY, any5)
        val stuck = FakePort(mapOf(Cat.WALK to listOf(a), Cat.MOV_ANY to listOf(m)), mutableSetOf(Cat.MOV_ANY, Cat.WALK), details(a, m), unlockResult = UnlockTap.STUCK)
        val r = run(stuck, settings(AnaMode.BOTH, Cat.WALK, Cat.MOV_ANY), store("s"))
        assertTrue(r.stoppedEarly); assertEquals(1, stuck.unlocks.size); assertTrue(stuck.joins.isEmpty())
        val st = store("n")
        val noReceipt = FakePort(mapOf(Cat.WALK to listOf(a)), mutableSetOf(), details(a), outcome = ReserveOutcome("UNCONFIRMED", "x"))
        val r2 = run(noReceipt, settings(AnaMode.BOTH, Cat.WALK), st)
        assertEquals(1, r2.unconfirmed); assertFalse(r2.complete)
        val retry = FakePort(mapOf(Cat.WALK to listOf(a)), mutableSetOf(), details(a))
        run(retry, settings(AnaMode.BOTH, Cat.WALK), st, "TM_2")
        assertTrue(retry.joins.isEmpty())
    }

    @Test fun observedUnlockWithStaleBoundsCannotReachClickOrCoordinatesWhileOrdinaryControlIsUnchanged()=runBlocking{
        val watch=TomorrowUnlockClose();var coords=0;var general=0
        fun box(w:Int,h:Int,ok:Boolean)=TomorrowUnlockClose.Checked(w,h){coords++;ok}
        for(bad in listOf(null,box(0,8,true),box(8,-1,true))){
            watch.candidate(true,bad){general++;true}
        }
        assertEquals(0,coords);assertEquals(0,general)
        watch.candidate(true,box(9,8,true)){general++;true}
        watch.candidate(true,box(9,8,false)){general++;true}
        assertEquals(2,coords);assertEquals(0,general) // callback false does not authorize a different input
        watch.candidate(false,null){general++;true}
        watch.candidate(false,box(9,8,true)){general++;false}
        assertEquals(2,coords);assertEquals(2,general)
        val diag=watch.summary(watch.unreturned(),"deadline")
        assertTrue(diag.contains("observedInvalidSkipped=3 coordGestureCompleted=1 coordUnconfirmed=1"))
        assertTrue(diag.contains("generalCallTrue=1 generalUnconfirmed=1"))
    }

    @Test fun completedCloseGestureCannotAdvanceTheRunnerWithoutNativeDateAndAFreshUnlockedPage(){
        val a=card(Cat.WALK,walk2);val m=card(Cat.MOV_ANY,any5)
        for((landed,clear) in listOf(false to false,true to false,true to true)){
            val st=store("unlock_"+landed+"_"+clear);val watch=TomorrowUnlockClose();var calls=0
            val port=FakePort(mapOf(Cat.MOV_ANY to listOf(m),Cat.WALK to listOf(a)),mutableSetOf(Cat.MOV_ANY),details(m,a),
                unlockClears=clear,unlockFlow={
                    assertFalse(watch.nativeDateReturn(false){fail("no observed ad-like scene yet");true})
                    assertFalse(watch.nativeDateReturn(true){fail("do not read a native date on an ad-like scene");true})
                    watch.candidate(true,TomorrowUnlockClose.Checked(9,8){calls++;true}){fail("unexpected generic click");false}
                    if(watch.nativeDateReturn(false){landed})UnlockTap.RETURNED else watch.unreturned()
                })
            val out=run(port,settings(AnaMode.BOTH,Cat.MOV_ANY,Cat.WALK),st)
            assertEquals(1,calls);assertEquals(listOf(Cat.MOV_ANY),port.unlocks)
            assertEquals(landed&&clear,TomorrowReservePolicy.identity(m) in port.joins)
            if(!landed){
                assertTrue(out.stoppedEarly);assertEquals("UNLOCK_STUCK",out.pages.single().result)
                assertFalse(Cat.WALK in port.prepared)
            }
            if(!clear){
                assertEquals("UNLOCK_UNCONFIRMED",st.tabState(target,Cat.MOV_ANY))
                val later=FakePort(mapOf(Cat.MOV_ANY to listOf(m)),mutableSetOf(Cat.MOV_ANY),details(m))
                run(later,settings(AnaMode.BOTH,Cat.MOV_ANY),st,"TM_later")
                assertTrue(later.unlocks.isEmpty()&&later.joins.isEmpty())
            }else{
                assertEquals("UNLOCKED_BY_AD",st.tabState(target,Cat.MOV_ANY));assertTrue(out.complete)
            }
        }
    }

    @Test fun productionUnlockUsesTheCheckedCandidateAndKeepsNativeReturnAndOriginalTimeout(){
        val engine=listOf("src/main/java/com/anapocket/auto/AutomationEngine.kt","app/src/main/java/com/anapocket/auto/AutomationEngine.kt")
            .map{File(it)}.first{it.isFile}.readText()
        val block=engine.substringAfter("suspend fun tomorrowUnlock(").substringBefore("fun tomorrowDetail(")
        assertTrue(block.contains("val r=close.controlBounds(x)"))
        assertTrue(block.contains("watch.candidate(close.observedTapOnly,target){owns()&&ad.current(svc)&&ui.click(x)}"))
        assertTrue(block.contains("watch.nativeDateReturn(inAd){returned}"))
        assertTrue(block.contains("frame.epoch>open.epoch&&frame.risk==open.risk&&svc.activityEvent==event"))
        assertTrue(block.contains("offered=frame to event"))
        assertTrue(block.contains("tomorrowLocked()==false"))
        assertTrue(block.contains("return finish(UnlockTap.STUCK,\"accepted_input_result_unverified_at_deadline\")"))
        assertFalse(block.contains("tapLabel{"))
        assertTrue(block.indexOf("!beforeTap()") in 0 until block.indexOf("clickExactSemanticOwned(offer.control"))
        assertTrue(block.contains("NativeOverlayTransition.followsOwnedOpen"))
        assertTrue(block.contains("+180_000L"));assertFalse(block.contains("else ui.click(x)"))
    }

    @Test fun aCardAlreadyReservedByHandIsRecordedWithoutATap() {
        val a = card(Cat.MOV_ANY, any5)
        val port = FakePort(mapOf(Cat.MOV_ANY to listOf(a)), mutableSetOf(),
            mapOf(TomorrowReservePolicy.identity(a) to free(any5, reservedDay = target)))
        val st=store("observed");val id=TomorrowReservePolicy.identity(a)
        val cfg=settings(AnaMode.BOTH,Cat.MOV_ANY,km=40)
        val r=run(port,cfg,st)
        assertTrue(port.joins.isEmpty());assertTrue(port.unlocks.isEmpty())
        assertEquals(0,r.already);assertEquals(1,r.observedBookingOnly);assertFalse(r.complete)
        assertTrue(r.supportsExistingLocalReview)
        assertTrue(r.outcomes.none{it.result in setOf("JOIN_UNCLEAR","UNCONFIRMED","PARTIAL")}) // not enough for 1007 alone
        assertEquals("OBSERVED_RESERVED",st.cardState(target,id));assertFalse(st.cardSettled(target,id))
        assertEquals(1,st.openCards(target));assertFalse(st.submit(target,id,"another_run"))
        assertTrue(r.line().contains("Boost 5/5 未证"))
        for(state in listOf("ALREADY","OBSERVED_RESERVED")){
            st.card(target,id,"prior",state,"prior booking mark")
            val shown=FakePort(mapOf(Cat.MOV_ANY to listOf(a)),mutableSetOf(),details(a))
            val repeat=run(shown,cfg,st,"TM_again")
            assertFalse(repeat.complete);assertEquals(1,repeat.observedBookingOnly)
            assertNull(shown.current);assertTrue(shown.joins.isEmpty());assertTrue(shown.unlocks.isEmpty())
            val omitted=run(FakePort(emptyMap(),mutableSetOf(),emptyMap()),cfg,st,"TM_hidden")
            assertFalse(omitted.complete);assertEquals(1,omitted.held);assertFalse(omitted.supportsExistingLocalReview)
        }
        st.card(target,id,"max","RESERVED","exact 5/5 and routed")
        val done=run(FakePort(mapOf(Cat.MOV_ANY to listOf(a)),mutableSetOf(),details(a)),cfg,st,"TM_done")
        assertTrue(done.complete);assertEquals(1,done.already);assertEquals(0,done.observedBookingOnly)
    }

    @Test fun aFailedOrEmptyListUnderTheLockSpendsNoVideoAndIsNotDone() {
        val w = card(Cat.WALK, walk2)
        val failed = FakePort(mapOf(Cat.WALK to listOf(w)), mutableSetOf(Cat.WALK), details(w), scanFails = setOf(Cat.WALK))
        val r = run(failed, settings(AnaMode.BOTH, Cat.WALK), store("f"))
        assertTrue(failed.unlocks.isEmpty()); assertEquals("SCAN_FAILED", r.pages.single().result); assertFalse(r.complete)
        val empty = FakePort(emptyMap(), mutableSetOf(Cat.WALK), emptyMap())
        val r2 = run(empty, settings(AnaMode.BOTH, Cat.WALK), store("e"))
        assertTrue(empty.unlocks.isEmpty()); assertEquals("LOCKED_EMPTY", r2.pages.single().result); assertFalse(r2.complete)
    }

    @Test fun aStopThatArrivesWhileTheUnlockDialogIsOpenRecordsAndWatchesNothing() {
        val w = card(Cat.WALK, walk2); val st = store()
        val port = FakePort(mapOf(Cat.WALK to listOf(w)), mutableSetOf(Cat.WALK), details(w), stopAtUnlockDialog = true)
        val r = run(port, settings(AnaMode.BOTH, Cat.WALK), st)
        assertTrue(port.unlocks.isEmpty()); assertTrue(st.mayUnlock(target, Cat.WALK)); assertEquals(0, st.unlockVideos(target))
        assertTrue(r.stoppedEarly); assertFalse(r.complete)
    }

    // R5b review: a reservation mark proves the reservation, not its five Boosts; a prior tap is never upgraded to ALREADY.
    @Test fun aPriorSubmitIsReconciledReadOnlyAndNeverUpgradedByAReservationMark() {
        val a = card(Cat.WALK, walk2); val id = TomorrowReservePolicy.identity(a); val st = store()
        assertTrue(st.submit(target, id, "TM_0"))  // a tap whose outcome was never seen
        val notYet = FakePort(mapOf(Cat.WALK to listOf(a)), mutableSetOf(), details(a))
        val r = run(notYet, settings(AnaMode.BOTH, Cat.WALK), st)
        assertTrue(notYet.joins.isEmpty()); assertEquals(1, r.unconfirmed); assertEquals(0, r.already); assertFalse(r.complete)
        val seen = FakePort(mapOf(Cat.WALK to listOf(a)), mutableSetOf(), mapOf(id to free(walk2, reservedDay = target)))
        val r2 = run(seen, settings(AnaMode.BOTH, Cat.WALK), st, "TM_2")
        assertTrue(seen.joins.isEmpty()); assertEquals(0, r2.already); assertEquals(1, r2.unconfirmed); assertFalse(r2.complete)
        assertEquals("SUBMITTED", st.cardState(target, id)); assertEquals(1, r2.held)
    }

    @Test fun stopAt2330EndsThePassBeforeTheNextPage() {
        val a = card(Cat.WALK, walk2); val m = card(Cat.MOV_ANY, any5)
        val port = FakePort(mapOf(Cat.WALK to listOf(a), Cat.MOV_ANY to listOf(m)), mutableSetOf(), details(a, m), stopAfterPrepares = 1)
        val r = run(port, settings(AnaMode.BOTH, Cat.WALK, Cat.MOV_ANY, km = 40))
        assertTrue(r.stoppedEarly); assertFalse(r.complete); assertEquals(1, port.prepared.size)
    }
}
