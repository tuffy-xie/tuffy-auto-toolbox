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

    private data class Seen(val windowId: Int, val labels: List<String>, val button: AccessibilityNodeInfo, val text: AccessibilityNodeInfo?)

    private fun window(svc: AutoAccessibilityService): Pair<Int, List<AccessibilityNodeInfo>>? {
        val ui = Ui(svc); ui.refreshCache()
        val root = svc.rootInActiveWindow ?: return null
        val activity = AutoAccessibilityService.foregroundActivity
        if (root.packageName?.toString() != PKG || !MaxBoostDialogPolicy.nativeHost(activity) || AdSdkWindows.contains(activity)) return null
        if (svc.windows.none { it.id == root.windowId && (it.isActive || it.isFocused) }) return null
        return root.windowId to ui.foregroundNodes().filter { it.isVisibleToUser && it.windowId == root.windowId }
    }

    private fun capture(svc: AutoAccessibilityService): Seen? {
        val ui = Ui(svc)
        val (id, ns) = window(svc) ?: return null
        val labels = ns.map { ui.label(it) }
        if (!boostDialog(ns.count { it.viewIdResourceName == "$PKG:id/title_count" }, labels)) return null
        val button = ns.filter { it.isEnabled && it.viewIdResourceName == "$PKG:id/button_no" }.singleOrNull() ?: return null
        val text = ns.filter { it.viewIdResourceName == "$PKG:id/button_no_text" }.singleOrNull()
        return Seen(id, labels, button, text)
    }

    /** A Boost dialog of ANA is on screen now (cheap; no ids read, no ledger). */
    fun dialogVisible(svc: AutoAccessibilityService): Boolean = capture(svc) != null

    /**
     * Positive: ANA's own navigable page is in front (home with its bottom bar, or a challenge detail), with no trace of a
     * Boost dialog and no ad window. A dialog whose button is only disabled for a moment is not "gone".
     */
    private fun navigableAnaPage(svc: AutoAccessibilityService): Boolean {
        val ui = Ui(svc)
        val (_, ns) = window(svc) ?: return false
        val labels = ns.map { ui.label(it) }; val ids = ns.mapNotNull { it.viewIdResourceName }.toSet()
        if (dialogTrace(ids, labels)) return false
        val short = ids.filter { it.startsWith("$PKG:id/") }.map { it.substringAfterLast('/') }.toSet()
        return HomeNavigationPolicy.nativeHome(PKG, labels) || HomeNavigationPolicy.nativeDetail(PKG, labels, short)
    }

    private fun handedOverRows(svc: AutoAccessibilityService, today: String) =
        ChallengeStore.rows(svc, today).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    /** True only when a bound leftover dialog was closed and ANA's navigable page stayed clean for 1.5 s. */
    suspend fun closeLeftover(svc: AutoAccessibilityService, run: String): Boolean {
        if (ReserveDay.active != null) return false
        val today = TokyoDate.of()
        if (handedOverRows(svc, today).none { ReserveDay.handedOver(it, today) }) return false
        val first = capture(svc) ?: return false
        val ui = Ui(svc)
        val official = ui.officialChallengeIdentity() ?: return false
        val row = owner(handedOverRows(svc, today), official.missionId, official.participationId, today, first.labels) ?: return false
        // The same frame again, and the same ids again, right before the one action.
        val second = capture(svc) ?: return false
        val again = ui.officialChallengeIdentity()
        if (second.windowId != first.windowId || second.labels != first.labels || again == null || !again.sameParticipation(official)) return false
        if (owner(handedOverRows(svc, today), again.missionId, again.participationId, today, second.labels)?.optString("key") != row.optString("key")) return false
        if (TokyoDate.of() != today) return false
        if (UiStopGate.refuses(AutoAccessibilityService.isRunning, AutoAccessibilityService.stopRequested) || !AccountSafety.authorize(svc, "reserve_handover_close")) return false
        val target = when { second.button.isClickable -> second.button; second.text?.isClickable == true -> second.text; else -> return false }
        Evidence.write(svc, "reserve_handover_close_" + run + "_" + System.currentTimeMillis() + ".txt",
            "key=" + row.optString("key") + ";reserveRunDay=" + row.optString("reserveRunDay") + ";joined=" + row.optBoolean("joined") +
                ";missionId=" + official.missionId + ";participationId=" + official.participationId + ";JST=" + TokyoDate.time() +
                ";close_only;no_resume;no_receipt;ledger_unchanged")
        if (!target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return false
        var stable = 0
        repeat(16) {
            delay(500)
            if (navigableAnaPage(svc)) { stable++; if (stable >= 3) { Logger.i("RESERVE", "run=$run handover_dialog_closed key=" + row.optString("key")); return true } } else stable = 0
        }
        Logger.w("RESERVE", "run=$run handover_dialog_close_not_verified key=" + row.optString("key"))
        return false
    }
}
