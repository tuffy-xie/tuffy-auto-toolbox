package com.anapocket.auto

import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * R5b review 3/4: last evening's reservation may have left ANA's own Boost prompt or max dialog open (the 23:23 stop, an
 * unconfirmed Boost, a final OK that was not closed, a reserve receipt the phone never saved). On the target day, before
 * today's check-in and Boost recovery, and again whenever such a dialog appears late, that dialog is only CLOSED with its
 * own native button_no (「ブーストをやめる」/「OK」): never resumed, never a receipt, never a ledger write. It is bound to
 * exactly one handed-over reservation by ANA's own ids, read twice around an unchanged frame. Anything else is left
 * exactly as before (the old flow decides).
 */
object ReserveHandover {
    private const val PKG = MaxBoostDialogPolicy.PACKAGE
    /** ANA's own copy right after a video reservation: 「参加予約ができました！」 (the reservation-only receipt). */
    const val RESERVE_RECEIPT = "参加予約ができました"

    private fun ads(row: JSONObject) = row.optJSONArray("ads")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } } ?: emptyList()

    /**
     * Pure: the single handed-over reservation that owns ANA's dialog with these ids.
     *  - joined: one of its confirmed, dispatched ads recorded exactly these mission + participation ids;
     *  - not joined (the reserve receipt was shown but never saved): its only attempt is the dispatched video reserve of
     *    this mission, and the dialog itself is ANA's reservation receipt offering the 1st Boost.
     */
    fun owner(rows: List<JSONObject>, missionId: Long, participationId: Long?, today: String, labels: List<String> = emptyList()): JSONObject? {
        if (participationId == null) return null
        val reserveReceipt = labels.any { Dist.normalize(it).contains(RESERVE_RECEIPT) } && ChallengeSignals.nextBoost(labels) == 1
        return rows.filter { row ->
            val a = ads(row)
            row.optString("reserveSource") == ReserveDay.SOURCE && ReserveDay.handedOver(row, today) &&
                if (row.optBoolean("joined"))
                    a.any { it.optString("dispatchPhase") == "DISPATCHED" && it.optBoolean("adDepartureObserved") && it.optBoolean("confirmed") } &&
                        a.any { ad -> listOf(ad.optJSONObject("officialReceiptIdentity"), ad.optJSONObject("officialBinding")).any {
                            it != null && it.optLong("missionId") == missionId && it.optLong("participationId", -1L) == participationId } }
                else {
                    val b = a.singleOrNull()?.optJSONObject("officialBinding")
                    reserveReceipt && b != null && a[0].optBoolean("initialJoin") && a[0].optString("dispatchPhase") == "DISPATCHED" &&
                        a[0].optBoolean("adDepartureObserved") && b.optLong("missionId") == missionId &&
                        (!b.has("participationId") || b.isNull("participationId"))
                }
        }.singleOrNull()
    }

    /** Pure: is this frame ANA's own Boost dialog (prompt or max)? */
    fun boostDialog(titleCount: Int, labels: List<String>) =
        titleCount == 1 && (MaxBoostDialogPolicy.hasCopy(labels) || ChallengeSignals.nextBoost(labels) != null)

    /** Pure: any trace of a Boost dialog at all (title, its buttons, an ordinal or the max copy), whatever the button state. */
    fun dialogTrace(ids: Set<String>, labels: List<String>) =
        listOf("title_count", "button_no", "button_no_text", "boost_list").any { "$PKG:id/$it" in ids } ||
            ChallengeSignals.nextBoost(labels) != null || MaxBoostDialogPolicy.hasCopy(labels)

    /** [button] is null while ANA has it disabled: ownership is still decided on the frame (R5b review 7). */
    private data class Seen(val windowId: Int, val labels: List<String>, val button: AccessibilityNodeInfo?, val text: AccessibilityNodeInfo?)

    /** [staleController] (R5b review 10, as 11/03 code43): after restoring ANA's task the last event class may still be our
     *  own MainActivity while ANA's window is really in front; only the detail/list checks below accept that. */
    private fun window(svc: AutoAccessibilityService, staleController: Boolean = false): Pair<Int, List<AccessibilityNodeInfo>>? {
        val ui = Ui(svc); ui.refreshCache()
        val root = svc.rootInActiveWindow ?: return null
        val activity = AutoAccessibilityService.foregroundActivity
        val host = MaxBoostDialogPolicy.nativeHost(activity) || staleController && activity == "com.anapocket.auto.MainActivity"
        if (root.packageName?.toString() != PKG || !host || AdSdkWindows.contains(activity)) return null
        if (svc.windows.none { it.id == root.windowId && (it.isActive || it.isFocused) }) return null
        return root.windowId to ui.foregroundNodes().filter { it.isVisibleToUser && it.windowId == root.windowId }
    }

    private fun capture(svc: AutoAccessibilityService): Seen? {
        val ui = Ui(svc)
        val (id, ns) = window(svc) ?: return null
        val labels = ns.map { ui.label(it) }
        if (!boostDialog(ns.count { it.viewIdResourceName == "$PKG:id/title_count" }, labels)) return null
        // R5b review 8: the dialog's shape alone decides "visible"; two or no button_no only means nothing may be tapped.
        val no = ns.filter { it.viewIdResourceName == "$PKG:id/button_no" }
        val button = no.singleOrNull()?.takeIf { it.isEnabled }
        val text = ns.filter { it.viewIdResourceName == "$PKG:id/button_no_text" }.singleOrNull()
        return Seen(id, labels, button, text)
    }

    /** A Boost dialog of ANA is on screen now (cheap; no ids read, no ledger). */
    fun dialogVisible(svc: AutoAccessibilityService): Boolean = capture(svc) != null

    /**
     * Positive: ANA's own page is in front (home with its bottom bar, a challenge detail, or ANA's check-in offer that may
     * sit right under the dialog), with no trace of a Boost dialog and no ad window. A dialog whose button is only disabled
     * for a moment is not "gone".
     */
    private fun cleanAfterClose(svc: AutoAccessibilityService): Boolean {
        val ui = Ui(svc)
        val (_, ns) = window(svc) ?: return false
        val labels = ns.map { ui.label(it) }; val ids = ns.mapNotNull { it.viewIdResourceName }.toSet()
        if (dialogTrace(ids, labels)) return false
        val short = ids.filter { it.startsWith("$PKG:id/") }.map { it.substringAfterLast('/') }.toSet()
        return HomeNavigationPolicy.nativeHome(PKG, labels) || HomeNavigationPolicy.nativeDetail(PKG, labels, short) ||
            StartupPolicy.loginContext(PKG, labels)
    }
    /** Pure: this native frame is the detail of [title] for [today] (its own name and day), with no dialog over it. */
    fun detailOf(ids: Set<String>, labels: List<String>, textName: String?, textDate: String?, title: String, today: String): Boolean {
        val short = ids.filter { it.startsWith("$PKG:id/") }.map { it.substringAfterLast('/') }.toSet()
        return HomeNavigationPolicy.nativeDetail(PKG, labels, short) && textName == title && ReserveDay.detailDate(textDate, labels, today, null) &&
            !dialogTrace(ids, labels) && ids.none { it == "android:id/message" }
    }
    /** Overlay markers the max journal's own classifier refuses on a list/home (MaxBoostDialogPolicy.classify), plus a detail layer. */
    private val NOT_CLEAN = setOf("android:id/message", "android:id/button1", "android:id/button2", "$PKG:id/image_close", "$PKG:id/title_count",
        "$PKG:id/title_join", "$PKG:id/button_no", "$PKG:id/button_no_text", "$PKG:id/design_bottom_sheet")
    /** Pure: ANA's own list or home, nothing over it (R5b review 12: the classifier's exclusions, and no detail sheet). */
    fun listOrHome(ids: Set<String>, labels: List<String>) = !dialogTrace(ids, labels) && ids.none { it in NOT_CLEAN } &&
        (HomeNavigationPolicy.nativeHome(PKG, labels) ||
            labels.any { it in setOf("参加可能", "参加中", "履歴") } && ids.any { it == "$PKG:id/list" || it == "$PKG:id/category_filter_compose_view" })
    private class Frame(val windowId: Int, val ids: Set<String>, val labels: List<String>, val name: String?, val date: String?, val close: List<AccessibilityNodeInfo>)
    private fun frame(svc: AutoAccessibilityService): Frame? {
        val ui = Ui(svc)
        val (wid, ns) = window(svc, staleController = true) ?: return null
        fun field(id: String) = ns.filter { it.viewIdResourceName == "$PKG:id/$id" }.singleOrNull()?.let { ui.label(it) }
        return Frame(wid, ns.mapNotNull { it.viewIdResourceName }.toSet(), ns.map { ui.label(it) }, field("text_name"), field("text_date"),
            ns.filter { it.isEnabled && it.isClickable && it.viewIdResourceName == "$PKG:id/close" })
    }

    /** NOT_OURS: nothing a reservation can be proven to own (the old flow decides). CLOSED: verified. OWNED_OPEN: it is
     *  last evening's reservation dialog but the close was refused or not verified: nobody else may act on it. */
    enum class Close { NOT_OURS, CLOSED, OWNED_OPEN }

    private fun handedOverRows(svc: AutoAccessibilityService, today: String) =
        ChallengeStore.rows(svc, today).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    /** Pure: titles whose open detail is a reservation's: only today's ledger's handed-over rows (R5b review 11: no cached
     *  title from another day), never the journal's. */
    fun reservationTitles(rows: List<JSONObject>, today: String, journalTitle: String?) =
        rows.filter { ReserveDay.handedOver(it, today) }.map { it.optString("title") }
            .filter { it.isNotBlank() && it != journalTitle }.toSet()

    /**
     * Before today's journal is driven (after a CLOSED handover, after check-in, at recovery entry): if a reservation's own
     * detail is what is left on screen, close it once with its native 「close」 (navigation only), so the journal starts
     * from ANA's list. True when no reservation detail is left (or ANA is not in front: checked again after restore).
     * R5b review 10: ANA's frame is read for real (a stale controller event is accepted only here), bounded; an ANA window
     * that never becomes readable is a stop, not "no detail"; after the close ANA's list or home must be what is left.
     */
    suspend fun leaveReservationDetail(svc: AutoAccessibilityService, today: String, journalTitle: String?): Boolean {
        if (svc.rootInActiveWindow?.packageName?.toString() != PKG) return true
        val titles = reservationTitles(handedOverRows(svc, today), today, journalTitle)
        if (titles.isEmpty()) return true
        var f: Frame? = null
        for (i in 0 until 6) { f = frame(svc); if (f != null) break; delay(500) }
        val now = f ?: return false
        val open = titles.filter { detailOf(now.ids, now.labels, now.name, now.date, it, today) }
        if (open.isEmpty()) {
            if (listOrHome(now.ids, now.labels)) verifiedClean = Clean(now.windowId, today, android.os.SystemClock.elapsedRealtime())
            return true
        }
        val title = open.singleOrNull() ?: return false
        val close = now.close.singleOrNull() ?: return false
        if (UiStopGate.refuses(AutoAccessibilityService.isRunning, AutoAccessibilityService.stopRequested) || !AccountSafety.authorize(svc, "reserve_handover_detail_close")) return false
        Logger.i("RESERVE", "handover_detail_close title=$title")
        if (!close.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return false
        repeat(10) {
            delay(500)
            val g = frame(svc)
            if (g != null && !detailOf(g.ids, g.labels, g.name, g.date, title, today) && listOrHome(g.ids, g.labels)) {
                verifiedClean = Clean(g.windowId, today, android.os.SystemClock.elapsedRealtime()); return true }
        }
        return false
    }

    const val RESUME_MESSAGE = "ブーストが中断されているチャレンジが存在します。ブーストを再開しますか？"

    /**
     * Pure (R5b review 7): ANA's anonymous 「再開する」 prompt may only be declined for a reservation when exactly one
     * handed-over reservation could own it and no today row could: then its own negative button is the only exit.
     */
    fun anonymousResumeIsReservations(rows: List<JSONObject>, today: String, routed: (JSONObject) -> Boolean): Boolean {
        val reservations = rows.count { ReserveDay.mayOwnAnonymousResume(it, today, routed(it)) }
        // R5b review 8: a today 5/5 whose final close was never verified (not ROUTED) could own it too.
        val todays = rows.count { !ReserveDay.handedOver(it, today) &&
            (it.optString("state") in setOf("AD_OPENING", "UNCONFIRMED", "JOINED") || it.optBoolean("joined") && (it.optInt("boost") < 5 || !routed(it))) }
        return reservations == 1 && todays == 0
    }

    /**
     * Pure (R5b review 8): with handed-over reservations in the ledger, today's max journal may act on ANA's max dialog only
     * when ANA's own complete ids prove it is that today row's: one of its ads recorded exactly these ids; or, for an old row
     * that never recorded ids, no handed-over reservation recorded this mission at all. Unreadable ids prove nothing.
     */
    fun journalOwns(rows: List<JSONObject>, key: String, missionId: Long?, participationId: Long?, today: String): Boolean {
        if (missionId == null || participationId == null) return false
        val row = rows.singleOrNull { it.optString("key") == key } ?: return false
        if (ReserveDay.handedOver(row, today)) return false
        fun ids(r: JSONObject) = ads(r).flatMap { ad -> listOf(ad.optJSONObject("officialReceiptIdentity"), ad.optJSONObject("officialBinding")).filterNotNull() }
        val own = ids(row)
        if (own.isNotEmpty()) return own.any { it.optLong("missionId") == missionId && it.optLong("participationId", -1L) == participationId }
        return rows.filter { ReserveDay.handedOver(it, today) }.none { r -> ids(r).any { it.optLong("missionId") == missionId } }
    }
    /** [journalOwns] on the live ledger and ANA's ids read now (no ledger write). */
    suspend fun journalOwnsNow(svc: AutoAccessibilityService, key: String, date: String): Boolean {
        val id = Ui(svc).officialChallengeIdentity()
        return journalOwns(handedOverRows(svc, date), key, id?.missionId, id?.participationId, date)
    }

    /** Codex review A6 (b): the early decline is disabled; the prompt is left pending (see [declineAnonymousResume]). */
    val earlyDeclineDisabled = true
    /** Declines ANA's anonymous resume prompt with its native 「やめる」 only when [anonymousResumeIsReservations]; verified gone. */
    suspend fun declineAnonymousResume(svc: AutoAccessibilityService, run: String, mayNavigate:()->Boolean={true}): Boolean {
        if (ReserveDay.active != null) return false
        val today = TokyoDate.of()
        val (id, ns) = window(svc) ?: return false
        val ui = Ui(svc)
        if (ns.none { it.viewIdResourceName == "android:id/message" && ui.label(it) == RESUME_MESSAGE }) return false
        val rows = handedOverRows(svc, today)
        if (!anonymousResumeIsReservations(rows, today) { MaxBoostCompletionStore.routed(svc, today, it.optString("key")) }) return false
        val no = ns.filter { it.viewIdResourceName == "android:id/button2" && it.isEnabled && it.isClickable && ui.label(it).contains("やめる") }.singleOrNull() ?: return false
        if (UiStopGate.refuses(AutoAccessibilityService.isRunning, AutoAccessibilityService.stopRequested) || !AccountSafety.authorize(svc, "reserve_handover_resume_decline")) return false
        // Codex review A6 (b): the anonymous prompt cannot tell a reservation's final dialog from an interruption of the same
        // card, so it is never declined early (no 「やめる」 here): it is left as 待核実 with the scene kept, for the bound
        // completion flow (R5b) or the 02:30 resume quota. Only the observation is written.
        if (earlyDeclineDisabled) {
            Evidence.write(svc, "reserve_handover_resume_left_" + run + "_" + System.currentTimeMillis() + ".txt",
                "window=" + id + ";JST=" + TokyoDate.time() + ";anonymous_resume_only_reservation_could_own;left_pending;no_tap;ledger_unchanged")
            Logger.i("RESERVE", "run=$run handover_anonymous_resume_left_pending no=${no.isEnabled}")
            return false
        }
        Evidence.write(svc, "reserve_handover_resume_decline_" + run + "_" + System.currentTimeMillis() + ".txt",
            "window=" + id + ";JST=" + TokyoDate.time() + ";anonymous_resume_only_reservation_could_own;declined;no_resume;ledger_unchanged")
        if (!ui.clickExactSemanticSent(no){mayNavigate()&&TokyoDate.of()==today&&window(svc)?.first==id}) return false
        repeat(10) {
            delay(500)
            val w = window(svc)
            if (w != null && w.second.none { it.viewIdResourceName == "android:id/message" && ui.label(it) == RESUME_MESSAGE }) {
                Logger.i("RESERVE", "run=$run handover_anonymous_resume_declined"); return true }
        }
        return false
    }

    /** ANA's check-in offer is what is in front, with no Boost dialog (for the routine's startup ordering). */
    fun checkinInFront(svc: AutoAccessibilityService): Boolean {
        val ui = Ui(svc)
        val (_, ns) = window(svc) ?: return false
        val labels = ns.map { ui.label(it) }
        return !dialogTrace(ns.mapNotNull { it.viewIdResourceName }.toSet(), labels) && StartupPolicy.loginContext(PKG, labels)
    }
    fun hasHandover(svc: AutoAccessibilityService, today: String = TokyoDate.of()) = handedOverRows(svc, today).any { ReserveDay.handedOver(it, today) }

    /**
     * R5b review 11: the ANA window [leaveReservationDetail] just verified as ANA's clean list or home after closing a
     * reservation's detail (day + window + time). Today's max journal may take that same clean window as LIST/HOME even
     * while the last event class is still our stale MainActivity (2 minutes, same day, same window, still clean).
     */
    private class Clean(val windowId: Int, val day: String, val at: Long)
    @Volatile private var verifiedClean: Clean? = null
    /** Pure. */
    fun cleanWindowAccepted(verifiedWindow: Int?, verifiedDay: String?, verifiedAt: Long?, windowId: Int, today: String, now: Long,
                            ids: Set<String>, labels: List<String>) =
        verifiedWindow != null && verifiedWindow == windowId && verifiedDay == today && verifiedAt != null && now - verifiedAt in 0..120_000 &&
            listOrHome(ids, labels)
    fun acceptsStaleCleanWindow(windowId: Int, ids: Set<String>, labels: List<String>): Boolean {
        val v = verifiedClean
        return cleanWindowAccepted(v?.windowId, v?.day, v?.at, windowId, TokyoDate.of(), android.os.SystemClock.elapsedRealtime(), ids, labels)
    }

    /**
     * CLOSED only when a bound leftover dialog was closed and ANA's clean page stayed for 1.5 s. Once the dialog is proven
     * to be a reservation's (ids + frame twice), any refusal or unverified close is OWNED_OPEN, never NOT_OURS.
     */
    suspend fun closeLeftover(svc: AutoAccessibilityService, run: String, mayNavigate:()->Boolean={true}): Close {
        if (ReserveDay.active != null) return Close.NOT_OURS
        val today = TokyoDate.of()
        if (handedOverRows(svc, today).none { ReserveDay.handedOver(it, today) }) return Close.NOT_OURS
        val first = capture(svc) ?: return Close.NOT_OURS
        val ui = Ui(svc)
        val official = ui.officialChallengeIdentity() ?: return Close.NOT_OURS
        val row = owner(handedOverRows(svc, today), official.missionId, official.participationId, today, first.labels) ?: return Close.NOT_OURS
        // From here the dialog is a reservation's: the same frame again, the same ids again, right before the one action.
        val second = capture(svc) ?: return Close.OWNED_OPEN
        val again = ui.officialChallengeIdentity()
        if (second.windowId != first.windowId || second.labels != first.labels || again == null || !again.sameParticipation(official)) return Close.OWNED_OPEN
        if (owner(handedOverRows(svc, today), again.missionId, again.participationId, today, second.labels)?.optString("key") != row.optString("key")) return Close.OWNED_OPEN
        if (TokyoDate.of() != today) return Close.OWNED_OPEN
        if (UiStopGate.refuses(AutoAccessibilityService.isRunning, AutoAccessibilityService.stopRequested) || !AccountSafety.authorize(svc, "reserve_handover_close")) return Close.OWNED_OPEN
        val target = when { second.button?.isClickable == true -> second.button; second.button != null && second.text?.isClickable == true -> second.text; else -> return Close.OWNED_OPEN }
        val epoch=DetailEvents.generation()
        Evidence.write(svc, "reserve_handover_close_" + run + "_" + System.currentTimeMillis() + ".txt",
            "key=" + row.optString("key") + ";reserveRunDay=" + row.optString("reserveRunDay") + ";joined=" + row.optBoolean("joined") +
                ";missionId=" + official.missionId + ";participationId=" + official.participationId + ";JST=" + TokyoDate.time() +
                ";close_only;no_resume;no_receipt;ledger_unchanged")
        if (!ui.clickExactSemanticSent(target){
                mayNavigate()&&TokyoDate.of()==today&&DetailEvents.generation()==epoch&&capture(svc)==second
            }) return Close.OWNED_OPEN
        var stable = 0
        repeat(16) {
            delay(500)
            if (cleanAfterClose(svc)) { stable++; if (stable >= 3) {
                Logger.i("RESERVE", "run=$run handover_dialog_closed key=" + row.optString("key")); return Close.CLOSED } } else stable = 0
        }
        Logger.w("RESERVE", "run=$run handover_dialog_close_not_verified key=" + row.optString("key"))
        return Close.OWNED_OPEN
    }
}
