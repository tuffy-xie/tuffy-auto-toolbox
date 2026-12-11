package com.anapocket.auto

import android.content.SharedPreferences
import java.time.LocalDate

/**
 * H14 R5「接取明日任务」(user, 12/04–12/05).
 *
 * ANA lists tomorrow's regular travel cards under チャレンジ → 参加可能 → 「明日 ▼」. Each category tab there is covered by
 * 「LOCKED 動画視聴で事前参加のロックを解除（各タブごとに一回のみ必要）」 until one video is watched; then a card is reserved
 * with its VIDEO key 「動画を見てNpt〜に参加予約」, which answers 「参加予約ができました！ 1回目のブーストをしますか？」, and is
 * Boosted to 5/5 in that same official dialog (R5b, user 12/05; the free 「Nptに参加予約」 gives 5 pt and no Boost: never used).
 *
 * User decisions:
 *  - a three-way mode: today only (default) / tomorrow only / both; switching never touches a run already going;
 *  - tomorrow's pass starts at 19:00 by default, today's run stays at 00:03; a pass that is not finished by 23:30 simply stops,
 *    and whatever is left becomes an ordinary today card for the 00:03 run;
 *  - one unlock video per category tab that is actually needed, never twice for the same tab and day;
 *  - every step first checks whether it was already done (tab unlocked, card reserved / joined) and then skips it.
 */
enum class AnaMode(val label: String, val today: Boolean, val tomorrow: Boolean) {
    TODAY("只做今日", true, false), TOMORROW("只做明日", false, true), BOTH("今日+明日", true, true);
    companion object { fun of(name: String?) = entries.firstOrNull { it.name == name } ?: TODAY }
}

/** The evening window, in JST minutes of the day. */
object TomorrowWindowPolicy {
    const val DEFAULT_HOUR = 19
    const val DEFAULT_MINUTE = 0
    /** Second sweep for cards ANA adds later in the evening; done steps are skipped, so it costs no extra video. */
    const val RESCAN_MINUTE = 22 * 60 + 30
    /** Nothing new is started after this; 23:58 protection and the 00:03 run must find the phone free. */
    const val STOP_MINUTE = 23 * 60 + 30
    /** A pass needs at least this much room before [STOP_MINUTE] to start at all. */
    const val MIN_ROOM_MINUTES = 10
    const val RECHECK_MINUTES = 15
    fun start(hour: Int, minute: Int) = (hour.coerceIn(0, 23) * 60 + minute.coerceIn(0, 59)).coerceAtMost(STOP_MINUTE - 30)
    /** The day's alarm slots: the start and, when it is clearly later, the rescan. */
    fun slots(start: Int) = listOfNotNull(start, RESCAN_MINUTE.takeIf { it >= start + 30 })
    /** Next alarm slot strictly after [now] today, or null when today's slots are over (then tomorrow's first). */
    fun nextSlot(now: Int, start: Int) = slots(start).firstOrNull { it > now }
    fun hasRoom(now: Int) = now <= STOP_MINUTE - MIN_ROOM_MINUTES
}

sealed class TomorrowGateResult {
    object Start : TomorrowGateResult()
    data class Defer(val reason: String) : TomorrowGateResult()
    data class Skip(val reason: String) : TomorrowGateResult()
}

/**
 * Whether the evening pass may take the phone now. Today's work always wins: a running routine, a queued same-day retry
 * (including the reward no-fill retries), or a check-in that is running or pending all defer the pass; it never cancels them.
 */
object TomorrowGate {
    /** Today's routine was dispatched and its stored row is no longer RUNNING. */
    fun todaySettled(dispatched: Boolean, routineState: String?) = dispatched && routineState != null && routineState != "RUNNING"
    fun decide(mode: AnaMode, scheduleOn: Boolean, now: Int, start: Int, connected: Boolean, running: Boolean,
               checkinBusy: Boolean, todayRetryPending: Boolean, todaySettled: Boolean, safetyPending: Boolean): TomorrowGateResult = when {
        !mode.tomorrow -> TomorrowGateResult.Skip("mode_" + mode.name.lowercase())
        !scheduleOn -> TomorrowGateResult.Skip("schedule_disabled")
        safetyPending -> TomorrowGateResult.Skip("account_safety_pending")
        now < start -> TomorrowGateResult.Skip("before_window")
        !TomorrowWindowPolicy.hasRoom(now) -> TomorrowGateResult.Skip("too_late")
        !connected -> TomorrowGateResult.Defer("service_not_connected")
        running -> TomorrowGateResult.Defer("another_run_active")
        checkinBusy -> TomorrowGateResult.Defer("checkin_pending")
        mode.today && todayRetryPending -> TomorrowGateResult.Defer("today_retry_pending")
        // Review P1-2: dispatched is not enough; today's run must have ended (no RUNNING row) with no retry queued.
        mode.today && !todaySettled -> TomorrowGateResult.Defer("today_run_not_settled")
        else -> TomorrowGateResult.Start
    }
}

data class TomorrowCard(val page: Cat, val title: String, val period: String?)
data class TomorrowDetail(val title: String?, val period: String?, val attended: Boolean, val reservedDay: String?,
                          val joinButtons: Int, val joinClickable: Boolean, val joinLabel: String,
                          /** R5b: the sheet's single 「動画を見てNpt〜に参加予約」 key (button_join_boost), visible and clickable. */
                          val videoReserve: Boolean = false)
enum class TomorrowKind { RESERVE, NOT_REGULAR, WRONG_DAY, CATEGORY_OFF, OTHER_CATEGORY, OVER_LIMIT, DISTANCE_UNREAD,
    ALREADY_RESERVED, MISMATCH, JOIN_UNCLEAR, PERIOD_UNREAD }
data class TomorrowVerdict(val kind: TomorrowKind, val reason: String, val card: ChallengeCard? = null)

object TomorrowReservePolicy {
    private val dateRe = Regex("(\\d{4})/(\\d{1,2})/(\\d{1,2})")
    /** "YYYY-MM-DD" of the first "YYYY/M/D" in a label. */
    // Codex review B8 (4): an impossible date (2026/2/30) is an unread period, never "another day".
    fun day(label: String?): String? = label?.let { dateRe.find(Dist.normalize(it)) }?.let { m ->
        runCatching { LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()).toString() }.getOrNull() }
    fun target(today: String): String = LocalDate.parse(today).plusDays(1).toString()
    /** Only a completed, explicitly unlocked native scan supplies these rows. No stalled/unknown title is absence. */
    internal fun noEligibleInTypedNonemptyList(cards:List<TomorrowCard>,cat:Cat,target:String,settings:AppSettings):Boolean=
        cards.isNotEmpty()&&cards.all{c->c.page==cat&&when(list(c,target,settings).kind){
            TomorrowKind.WRONG_DAY,TomorrowKind.OVER_LIMIT->true
            TomorrowKind.NOT_REGULAR->Cards.NON_DAILY.containsMatchIn(c.title)
            else->false
        }}
    fun identity(c: TomorrowCard) = Dist.normalize(c.title).trim() + "|" + (day(c.period) ?: "?")

    /** The tab is still covered by ANA's lock layer. */
    fun locked(labels: List<String>): Boolean {
        val n = labels.map { Dist.normalize(it).trim() }
        return n.any { it.contains("事前参加のロックを解除") } || (n.any { it == "LOCKED" } && n.any { it == "解除する" })
    }
    /** ANA's own confirm dialog after 解除する, with the video button. */
    fun unlockDialog(labels: List<String>) = labels.any { Dist.normalize(it).contains("動画を見てロックを解除") }
    fun reservedReceipt(labels: List<String>) = labels.any { Dist.normalize(it).contains("参加予約ができました") }
    /** 「参加予約日：2026/12/5」 on the detail: the card is reserved for that day. */
    // Codex review B9: a 参加予約日 label whose date is not valid is a mismatch ("unreadable"), never "no reservation shown".
    // (A label without any date text keeps the earlier reading: no day.)
    fun reservedDay(labels: List<String>) = labels.firstOrNull { Dist.normalize(it).contains("参加予約日") }?.let {
        day(it) ?: if (dateRe.containsMatchIn(Dist.normalize(it))) "unreadable" else null }

    /**
     * Only tomorrow's regular daily travel cards are reserved: the same titles the 00:03 run joins, of an enabled category,
     * within that category's km setting, ending on the target day. Anything else is left for the user or the day run.
     */
    fun list(c: TomorrowCard, target: String, settings: AppSettings): TomorrowVerdict {
        val card = Cards.fromTitle(c.title) ?: return TomorrowVerdict(TomorrowKind.NOT_REGULAR, "not_regular_daily_title")
        val seen = day(c.period)
        if (seen != null && seen != target) return TomorrowVerdict(TomorrowKind.WRONG_DAY, "period=$seen", card)
        if (card.cat != c.page) return TomorrowVerdict(TomorrowKind.OTHER_CATEGORY, "listed_under_" + c.page + "_is_" + card.cat, card)
        if (!settings.catOn(card.cat)) return TomorrowVerdict(TomorrowKind.CATEGORY_OFF, "category_off", card)
        val m = card.meters ?: return TomorrowVerdict(TomorrowKind.DISTANCE_UNREAD, "distance_unread", card)
        if (m > settings.kmOf(card.cat).toLong() * 1000) return TomorrowVerdict(TomorrowKind.OVER_LIMIT, "over_km:" + settings.kmOf(card.cat), card)
        // Codex review B7: an otherwise eligible card whose period could not be read is 待核実, never "another day".
        if (seen == null) return TomorrowVerdict(TomorrowKind.PERIOD_UNREAD, "period_unread", card)
        return TomorrowVerdict(TomorrowKind.RESERVE, "within_km", card)
    }

    /**
     * The open sheet must be this card (same title AND a readable period on the target day), not reserved yet, with ANA's video
     * reservation key (R5b). Codex review 12/05 P1-5: a missing period, or a reservation for another day, is a mismatch.
     * The controller checks the same sheet again, strictly, right before the dispatch.
     */
    fun detail(c: TomorrowCard, d: TomorrowDetail, target: String): TomorrowVerdict {
        if (d.title?.let { Dist.normalize(it).trim() } != Dist.normalize(c.title).trim()) return TomorrowVerdict(TomorrowKind.MISMATCH, "detail_title_mismatch")
        val seen = day(d.period)
        if (seen != target) return TomorrowVerdict(TomorrowKind.MISMATCH, "detail_period_" + (seen ?: "unread"))
        if (d.reservedDay != null && d.reservedDay != target) return TomorrowVerdict(TomorrowKind.MISMATCH, "reserved_for_other_day_" + d.reservedDay)
        if (d.reservedDay == target || d.attended) return TomorrowVerdict(TomorrowKind.ALREADY_RESERVED,
            if (d.reservedDay != null) "reserved_for_" + d.reservedDay else "detail_shows_joined")
        if (!d.videoReserve) return TomorrowVerdict(TomorrowKind.JOIN_UNCLEAR, "video_reserve_key_unclear")
        return TomorrowVerdict(TomorrowKind.RESERVE, "video_reserve")
    }
}

/**
 * Persistent facts per target day. A card is marked SUBMITTED before the tap; SUBMITTED, RESERVED, UNCONFIRMED and ALREADY
 * are never tapped again. A tab's unlock is marked AD_DISPATCHED before the video tap and is never offered a second video
 * for the same day, whatever happened.
 */
class TomorrowReserveStore(private val p: SharedPreferences) {
    companion object {
        fun of(c: android.content.Context) = TomorrowReserveStore(c.getSharedPreferences("tomorrow_reserve_v1", android.content.Context.MODE_PRIVATE))
        /** PARTIAL: reserved, Boost stopped before 5/5 (23:30, stop, an unconfirmed Boost). Never a second reservation video. */
        const val BOOKING_ONLY="OBSERVED_RESERVED"
        private val BOOKING_ONLY_STATES=setOf("ALREADY",BOOKING_ONLY)
        val CARD_BLOCKING = setOf("SUBMITTED", "RESERVED", "UNCONFIRMED", "PARTIAL", "UNROUTED")+BOOKING_ONLY_STATES
        /** Blocking but not settled: counted as open in the target day's ledger. */
        val CARD_OPEN = setOf("SUBMITTED", "UNCONFIRMED", "PARTIAL", "UNROUTED")+BOOKING_ONLY_STATES
        /** Settled facts; SUBMITTED / UNCONFIRMED still block a tap but are not "done" (Codex review 12/05 P1-4). */
        val CARD_SETTLED = setOf("RESERVED")
        fun bookingOnly(state:String?)=state in BOOKING_ONLY_STATES
        /** One lock for every instance: [of] makes a new instance per call (Codex review 12/05). */
        private val LOCK = Any()
    }
    private fun ck(t: String, id: String) = "C|$t|$id"
    private fun tk(t: String, cat: Cat) = "U|$t|${cat.name}"
    fun cardState(t: String, id: String): String? = p.getString(ck(t, id), null)?.substringBefore('|')
    fun cardBlocks(t: String, id: String) = cardState(t, id) in CARD_BLOCKING
    fun cardSettled(t: String, id: String) = cardState(t, id) in CARD_SETTLED
    fun submit(t: String, id: String, run: String): Boolean = synchronized(LOCK) {
        if (cardBlocks(t, id)) return false
        p.edit().putString(ck(t, id), "SUBMITTED|$run|" + System.currentTimeMillis()).commit()
    }
    fun card(t: String, id: String, run: String, state: String, reason: String) = synchronized(LOCK) {
        check(p.edit().putString(ck(t, id), "$state|$run|" + System.currentTimeMillis() + "|" + reason).commit()) { "tomorrow_card_write_failed" }
    }
    fun tabState(t: String, cat: Cat): String? = p.getString(tk(t, cat), null)?.substringBefore('|')
    /** One video per tab and day: only a tab never dispatched (or refused before the tap) may still get one. */
    fun mayUnlock(t: String, cat: Cat) = tabState(t, cat).let { it == null || it == "NOT_DISPATCHED" }
    fun tab(t: String, cat: Cat, run: String, state: String) = synchronized(LOCK) {
        check(p.edit().putString(tk(t, cat), "$state|$run|" + System.currentTimeMillis()).commit()) { "tomorrow_tab_write_failed" }
    }
    fun dispatchUnlock(t: String, cat: Cat, run: String): Boolean = synchronized(LOCK) {
        if (!mayUnlock(t, cat)) return false
        p.edit().putString(tk(t, cat), "AD_DISPATCHED|$run|" + System.currentTimeMillis()).commit()
    }
    fun unlockVideos(t: String) = Cat.values().count { tabState(t, it) in setOf("AD_DISPATCHED", "UNLOCKED_BY_AD", "UNLOCK_UNCONFIRMED") }
    fun openCards(t: String) = p.all.keys.count { it.startsWith("C|$t|") && cardState(t, it.removePrefix("C|$t|")) in CARD_OPEN }
    fun reserved(t: String) = p.all.keys.count { key->
        key.startsWith("C|$t|")&&cardState(t,key.removePrefix("C|$t|")).let{it=="RESERVED"||bookingOnly(it)}
    }
}

/** How the evening's unlock video went, from the device side. */
enum class UnlockTap { NOT_OFFERED, REFUSED_BEFORE_TAP, NOT_DISPATCHED, RETURNED, STUCK, OFFER_UNVERIFIED }

interface TomorrowPort {
    /** Stop request, lost service, or the 23:30 stop. */
    fun stopped(): Boolean
    /** List → 参加可能 → 明日 → this category's icon selected. */
    suspend fun prepare(cat: Cat): Boolean
    /** null when the page cannot be read. */
    suspend fun locked(): Boolean?
    suspend fun lockedAfterScan(cat: Cat): Boolean? = locked()
    /** 解除する → 「動画を見てロックを解除」 → watch → back on ANA. [beforeTap] persists the dispatch and may refuse it. */
    suspend fun unlock(beforeTap: () -> Boolean): UnlockTap
    /** null when the list could not be read completely; never confused with an empty page. */
    suspend fun scan(cat: Cat): List<TomorrowCard>?
    suspend fun verifiesEmptyForIncident(cat:Cat):Boolean=false
    fun verifiedWholeEmptyForIncident(scanned:Map<Cat,Int>){}
    suspend fun open(card: TomorrowCard): Boolean
    suspend fun detail(): TomorrowDetail
    /**
     * R5b: the video reservation and its five Boosts for the open card, through ChallengeTaskController (same code as a today
     * card). RESERVED = 5/5 confirmed and the final dialog closed back on the 明日 category; PARTIAL = reservation confirmed,
     * Boost stopped earlier; UNCONFIRMED = no confirmed reservation receipt. The page is only trusted again after RESERVED.
     */
    suspend fun reserveAndBoost(card: TomorrowCard, regular: ChallengeCard): ReserveOutcome
    suspend fun manualUnitEligible():Boolean=false
    suspend fun gridInitialAvailable(c:TomorrowCard,card:ChallengeCard):Boolean=false
    suspend fun close()
    fun log(line: String)
    /**
     * 12/06 (user): the page is not trusted after a card (e.g. an ad stuck after its one Back). ANA is closed from Recents,
     * the way today's run restarts it; true lets the pass prepare the page again. Nothing is replayed, the card keeps its state.
     */
    suspend fun recoverUntrusted(card: TomorrowCard): Boolean = false
}

/** [pageTrusted]: the final dialog was closed and the same 明日 category re-verified; only then may the pass go on. */
data class ReserveOutcome(val result: String, val reason: String, val boost: Int = 0, val pageTrusted: Boolean = false)
data class TomorrowOutcome(val card: TomorrowCard, val id: String, val result: String, val reason: String,
    val ordinaryBookingForReadOnlyReview:Boolean=false)
data class TomorrowPage(val cat: Cat, val result: String, val videos: Int = 0)
data class TomorrowSummary(val ran: Boolean, val target: String, val pages: List<TomorrowPage>, val outcomes: List<TomorrowOutcome>,
                           val stoppedEarly: Boolean = false,
                           /** Target-day ledger cards still SUBMITTED / UNCONFIRMED / PARTIAL, listed or not. */
                           val held: Int = 0) {
    val reserved get() = outcomes.count { it.result == "RESERVED" }
    val already get() = outcomes.count { it.result == "ALREADY_HANDLED" }
    val observedBookingOnly get()=outcomes.count{TomorrowReserveStore.bookingOnly(it.result)||it.result=="ALREADY_RESERVED"}
    // The original, local-only 1007 audit used evidence at least one card was booked, not a Boost receipt.
    val supportsExistingLocalReview get()=reserved+already>0||outcomes.any{
        it.ordinaryBookingForReadOnlyReview&&TomorrowReserveStore.bookingOnly(it.result)
    }
    /** Prior taps whose reservation is still not visible: never tapped again, but the day is not "done" either. */
    val unconfirmed get() = outcomes.count { it.result == "UNCONFIRMED" }
    val videos get() = pages.sumOf { it.videos }
    val complete get() = ran && !stoppedEarly && held == 0 && pages.all { it.result in setOf("DONE", "NOTHING_TO_RESERVE") } &&
        observedBookingOnly==0&&outcomes.none { it.result in setOf("UNCONFIRMED", "PARTIAL", "UNROUTED", "OPEN_FAILED", "DEFERRED", "MISMATCH", "JOIN_UNCLEAR", "PERIOD_UNREAD") }
    val partial get() = outcomes.count { it.result == "PARTIAL" }
    fun line() = "明日($target)预约+Boost5：新约 $reserved · 已有 $already" + (if (partial > 0) " · 未满5次 $partial" else "") +
        (if (unconfirmed > 0) " · 未确认 $unconfirmed" else "") + (if (held > 0) " · 账本未结 $held" else "") +
        (if(observedBookingOnly>0)" · 已预约但 Boost 5/5 未证 $observedBookingOnly" else "")+
        " · 解锁视频 $videos" + (if (complete) "" else "（未全部完成）")
}

class TomorrowReserveRunner(private val port: TomorrowPort, private val store: TomorrowReserveStore, private val settings: AppSettings,
                            private val today: String, private val run: String, private val maxReserves: Int = 40, private val onlyOpenCategories:Boolean=false,private val grid:Boolean=false) {
    suspend fun run(): TomorrowSummary {
        val target = TomorrowReservePolicy.target(today)
        val mode = AnaMode.of(settings.anaMode)
        if (!mode.tomorrow) { port.log("TOMORROW mode=${mode.name} nothing_done"); return TomorrowSummary(false, target, emptyList(), emptyList()) }
        val pages = mutableListOf<TomorrowPage>(); val out = mutableListOf<TomorrowOutcome>()
        var reserves = 0; var stoppedEarly = false
        val enabled=Cat.values().filter { settings.catOn(it) && !it.longDistance }
        val incidentEmpty=mutableSetOf<Cat>()
        for (cat in enabled) {
            if (port.stopped()) { stoppedEarly = true; break }
            if (!port.prepare(cat)) { pages.add(TomorrowPage(cat, "PREPARE_FAILED")); port.log("TOMORROW page=$cat prepare_failed"); continue }
            val lock = port.locked()
            if (lock == null) { pages.add(TomorrowPage(cat, "UNREADABLE")); continue }
            if(lock&&onlyOpenCategories){
                pages.add(TomorrowPage(cat,"MANUAL_LOCKED_REVIEW"));port.log("MANUAL_LOCKED_REVIEW page=$cat no_unlock_no_scan");continue
            }
            // The cards stay readable under the lock layer: no video is spent on a tab with nothing left to reserve.
            fun wanted(list: List<TomorrowCard>) = list.filter { c ->
                TomorrowReservePolicy.list(c, target, settings).kind == TomorrowKind.RESERVE && !store.cardBlocks(target, TomorrowReservePolicy.identity(c)) }
            var cards = port.scan(cat)
            if (cards == null) { pages.add(TomorrowPage(cat, "SCAN_FAILED")); port.log("TOMORROW page=$cat scan_failed"); continue }
            var videos = 0
            // Codex review B8 (4): unread-period candidates of the first (locked) read; the scan after the unlock replaces the
            // list, so each one must be read again there with a valid period, or it stays PERIOD_UNREAD.
            var carriedUnread = emptyList<TomorrowCard>()
            if (lock) {
                // An empty list under the lock may be a read problem as well as an empty day: never a video for it (review P1-4).
                if (cards.isEmpty()) { pages.add(TomorrowPage(cat, "LOCKED_EMPTY")); port.log("TOMORROW page=$cat locked empty_list no_video"); continue }
                if (wanted(cards).isEmpty()) {
                    // Codex review B7: a card whose period was unread is not "nothing to reserve": no video, the page stays open.
                    val unread = cards.filter { TomorrowReservePolicy.list(it, target, settings).kind == TomorrowKind.PERIOD_UNREAD }
                    for (c in unread) { out.add(TomorrowOutcome(c, TomorrowReservePolicy.identity(c), "PERIOD_UNREAD", "period_unread_locked"))
                        port.log("TOMORROW result=PERIOD_UNREAD reason=period_unread_locked page=${c.page} title=${c.title}") }
                    pages.add(TomorrowPage(cat, if (unread.isEmpty()) "NOTHING_TO_RESERVE" else "PERIOD_UNREAD"))
                    port.log("TOMORROW page=$cat locked nothing_to_reserve no_video period_unread=${unread.size}"); continue
                }
                carriedUnread = cards.filter { TomorrowReservePolicy.list(it, target, settings).kind == TomorrowKind.PERIOD_UNREAD }
                if (!store.mayUnlock(target, cat)) { pages.add(TomorrowPage(cat, "LOCKED_VIDEO_USED")); port.log("TOMORROW page=$cat locked state=" + store.tabState(target, cat) + " no_second_video"); continue }
                if (port.stopped()) { stoppedEarly = true; break }
                var dispatched = false
                // The stop / 23:30 / run identity check happens again at the last moment, right before the record and the tap.
                val tap = port.unlock { (!port.stopped() && store.dispatchUnlock(target, cat, run)).also { dispatched = it } }
                if (dispatched) videos = 1
                when (tap) {
                    UnlockTap.NOT_OFFERED, UnlockTap.NOT_DISPATCHED -> {
                        if (dispatched) store.tab(target, cat, run, "UNLOCK_UNCONFIRMED") else store.tab(target, cat, run, "NOT_DISPATCHED")
                        pages.add(TomorrowPage(cat, "UNLOCK_NOT_STARTED", videos)); port.log("TOMORROW page=$cat unlock=$tap"); continue
                    }
                    UnlockTap.REFUSED_BEFORE_TAP -> {
                        if (port.stopped()) { stoppedEarly = true; pages.add(TomorrowPage(cat, "STOPPED")); break }
                        pages.add(TomorrowPage(cat, "LOCKED_VIDEO_USED")); continue
                    }
                    UnlockTap.OFFER_UNVERIFIED -> {
                        if(dispatched)store.tab(target,cat,run,"UNLOCK_UNCONFIRMED")
                        pages.add(TomorrowPage(cat,"UNLOCK_NATIVE_OFFER_UNVERIFIED",videos));stoppedEarly=true;break
                    }
                    UnlockTap.STUCK -> { store.tab(target, cat, run, "UNLOCK_UNCONFIRMED"); pages.add(TomorrowPage(cat, "UNLOCK_STUCK", videos)); stoppedEarly = true; break }
                    UnlockTap.RETURNED -> {}
                }
                // Read the tab again from a fresh navigation; only a visible absence of the lock counts as unlocked.
                val again = port.prepare(cat) && port.locked() == false
                store.tab(target, cat, run, if (again) "UNLOCKED_BY_AD" else "UNLOCK_UNCONFIRMED")
                port.log("TOMORROW page=$cat unlock_video_returned unlocked=$again")
                if (!again) { pages.add(TomorrowPage(cat, "UNLOCK_UNCONFIRMED", videos)); continue }
                cards = port.scan(cat)
                if (cards == null) { pages.add(TomorrowPage(cat, "SCAN_FAILED", videos)); port.log("TOMORROW page=$cat scan_failed_after_unlock"); continue }
                // Codex review B8 (4): an empty list right after the unlock is a read problem, never "all done".
                if (cards.isEmpty()) {
                    if(!onlyOpenCategories&&port.verifiesEmptyForIncident(cat))incidentEmpty.add(cat)
                    pages.add(TomorrowPage(cat,"EMPTY_UNCONFIRMED",videos));port.log("TOMORROW page=$cat unlocked_empty_after_video");continue
                }
            } else {
                // H14 R5c (Codex review R5c-2): "no lock text" read before the list loaded is not proof. The lock is read
                // again after the scan; a lock that is not clearly absent then, or an empty list, records nothing about the
                // tab (a later slot may still unlock it) and the page is not done.
                val after = port.lockedAfterScan(cat)
                if (after != false) { pages.add(TomorrowPage(cat, "UNREADABLE")); port.log("TOMORROW page=$cat lock_after_scan=$after no_tab_record"); continue }
                if (cards.isEmpty()) {
                    if(!onlyOpenCategories&&port.verifiesEmptyForIncident(cat))incidentEmpty.add(cat)
                    pages.add(TomorrowPage(cat,"EMPTY_UNCONFIRMED"));port.log("TOMORROW page=$cat unlocked_empty_list no_tab_record");continue
                }
                if (!onlyOpenCategories && store.tabState(target, cat) == null) store.tab(target, cat, run, "OBSERVED_UNLOCKED")
            }
            if(!onlyOpenCategories&&carriedUnread.isEmpty()&&
                TomorrowReservePolicy.noEligibleInTypedNonemptyList(cards,cat,target,settings)&&port.lockedAfterScan(cat)==false&&
                port.verifiesEmptyForIncident(cat))
                incidentEmpty.add(cat)
            var pageResult = "DONE"
            // Codex review B8 (4): a locked-read candidate with an unread period that the new list does not show again with a
            // valid period (same title) is listed as PERIOD_UNREAD; the page is not done.
            for (u in carriedUnread) {
                // Codex review B9: read again on the target day (a same-title card of another day settles nothing); and only when
                // that title shows once in the new list (two of them: which one was the unread card is unknown).
                val same = cards.filter { Dist.normalize(it.title).trim() == Dist.normalize(u.title).trim() }
                val again = same.size == 1 && TomorrowReservePolicy.day(same.single().period) == target
                if (!again) { out.add(TomorrowOutcome(u, TomorrowReservePolicy.identity(u), "PERIOD_UNREAD", "period_unread_before_unlock_not_read_again"))
                    port.log("TOMORROW result=PERIOD_UNREAD reason=period_unread_before_unlock_not_read_again page=${u.page} title=${u.title}"); pageResult = "PARTIAL" }
            }
            for (c in cards) {
                val id = TomorrowReservePolicy.identity(c)
                fun record(result: String, reason: String, ordinaryBookingForReadOnlyReview:Boolean=false) {
                    out.add(TomorrowOutcome(c, id, result, reason,ordinaryBookingForReadOnlyReview))
                    port.log("TOMORROW result=$result reason=$reason page=${c.page} period=${c.period.orEmpty()} title=${c.title}")
                }
                val listed = TomorrowReservePolicy.list(c, target, settings)
                if (listed.kind == TomorrowKind.PERIOD_UNREAD) { record("PERIOD_UNREAD", listed.reason); pageResult = "PARTIAL"; continue }
                if (listed.kind != TomorrowKind.RESERVE) continue
                if (port.stopped()) { stoppedEarly = true; pageResult = "STOPPED"; break }
                if (store.cardSettled(target, id)) { record("ALREADY_HANDLED", "state=" + store.cardState(target, id)); continue }
                val stored=store.cardState(target,id)
                if(TomorrowReserveStore.bookingOnly(stored)){
                    record(TomorrowReserveStore.BOOKING_ONLY,"prior_reservation_not_boost_receipt",
                        ordinaryBookingForReadOnlyReview=!onlyOpenCategories)
                    pageResult="PARTIAL";continue
                }
                val prior = store.cardBlocks(target, id)  // SUBMITTED / UNCONFIRMED: read-only reconcile, never a second tap
                if(onlyOpenCategories&&prior){
                    val state=store.cardState(target,id)
                    record(if(state=="PARTIAL"||state=="UNROUTED")state else "UNCONFIRMED","manual_did_not_open_prior")
                    pageResult="PARTIAL";continue
                }
                if (!prior && reserves >= maxReserves) { record("DEFERRED", "reserve_budget"); continue }
                if (!port.open(c)) { record("OPEN_FAILED", "card_not_opened"); port.close(); pageResult = "PARTIAL"; if (!port.prepare(cat)) break; continue }
                val d = TomorrowReservePolicy.detail(c, port.detail(), target)
                when {
                    // R5b review 3: a card this pass already tapped keeps its own state; a visible reservation mark never
                    // upgrades a PARTIAL / UNCONFIRMED one to ALREADY (its Boosts may not be 5/5).
                    prior -> { val s = store.cardState(target, id); record(if (s == "PARTIAL" || s == "UNROUTED") s else "UNCONFIRMED", "prior_state=$s:" + d.reason); pageResult = "PARTIAL" }
                    d.kind == TomorrowKind.ALREADY_RESERVED -> {
                        // Shared fact across passes: official reservation exists, not an official Boost 5/5 receipt.
                        // A narrow manual/extra pass does not write the primary's reservation ledger.
                        if(!onlyOpenCategories)store.card(target,id,run,TomorrowReserveStore.BOOKING_ONLY,d.reason)
                        record(TomorrowReserveStore.BOOKING_ONLY,"visible_reservation_not_boost_receipt:"+d.reason,
                            ordinaryBookingForReadOnlyReview=!onlyOpenCategories)
                        pageResult="PARTIAL"
                    }
                    d.kind == TomorrowKind.RESERVE -> {
                        if(onlyOpenCategories&&!port.manualUnitEligible()){record("DEFERRED","manual_authority_changed");stoppedEarly=true;pageResult="STOPPED";break}
                        if (port.stopped()) { record("DEFERRED", "stopped_before_tap"); port.close(); stoppedEarly = true; pageResult = "STOPPED"; break }
                        if (grid&&!port.gridInitialAvailable(c,listed.card!!)){record("DEFERRED","fixed_origin_not_proven_no_submit");pageResult="PARTIAL"}
                        else if (!grid&&!store.submit(target, id, run)) { record("UNCONFIRMED", "submit_refused"); pageResult = "PARTIAL" }
                        else {
                            reserves++
                            val o = port.reserveAndBoost(c, listed.card!!)
                            if(grid&&o.result=="GRID_NO_SUBMIT"){
                                record("DEFERRED",o.reason);pageResult="PARTIAL";stoppedEarly=true;break
                            }
                            // R5b review 2: 5/5 whose final dialog was not closed back on the 明日 page is not settled.
                            val state = when (o.result) { "RESERVED" -> if (o.pageTrusted) "RESERVED" else "UNROUTED"; "PARTIAL" -> "PARTIAL"; else -> "UNCONFIRMED" }
                            store.card(target, id, run, state, o.reason + ":boost=" + o.boost)
                            record(state, o.reason + ":boost=" + o.boost)
                            if (state != "RESERVED") pageResult = "PARTIAL"
                            // Only a closed final dialog back on the 明日 category lets the pass continue (review E).
                            if (!o.pageTrusted) {
                                // 12/06 user: a stuck ad no longer ends the whole pass. Restart ANA, prepare this page again and
                                // go on; the card keeps its own state and is never tapped again (cardBlocks).
                                // Codex B18h: only a card without a 5/5 (UNROUTED keeps its native dialog for the handover), and
                                // the port restarts only over a live ANA ad window. After 23:23 it only clears that ad, then stops.
                                val recovered = o.result != "RESERVED" && port.recoverUntrusted(c)
                                if (recovered && !port.stopped() && port.prepare(cat)) { port.log("TOMORROW page=$cat recovered_after_untrusted"); continue }
                                stoppedEarly = true; break
                            }
                        }
                    }
                    else -> { record(d.kind.name, d.reason); pageResult = "PARTIAL" }
                }
                port.close()
            }
            pages.add(TomorrowPage(cat, pageResult, videos))
            if (stoppedEarly) break
        }
        // R5b review 3: cards that left the 明日 list (moved to 予約中) are still counted from the target day's own ledger.
        if(!stoppedEarly&&!onlyOpenCategories&&enabled.isNotEmpty()&&incidentEmpty.containsAll(enabled)&&!port.stopped())
            port.verifiedWholeEmptyForIncident(enabled.associateWith{settings.kmOf(it)*1000})
        return TomorrowSummary(true, target, pages, out, stoppedEarly, store.openCards(target))
    }
}

