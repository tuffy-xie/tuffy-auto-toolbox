package com.anapocket.auto

import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import org.json.JSONObject

/**
 * R5b review 3: last evening's reservation may have left ANA's own Boost prompt or max dialog open (the 23:23 stop, an
 * unconfirmed Boost, a final OK that was not closed). On the target day, before today's check-in and Boost recovery, that
 * dialog is only CLOSED with its own native button_no (「ブーストをやめる」/「OK」): never resumed, never a receipt, never a
 * ledger write. It is bound to exactly one handed-over reservation by ANA's own mission + participation ids, read twice
 * around an unchanged frame. Anything else is left exactly as before (the old flow decides).
 */
object ReserveHandover {
    private const val PKG = MaxBoostDialogPolicy.PACKAGE

    private fun ads(row: JSONObject) = row.optJSONArray("ads")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } } ?: emptyList()

    /** Pure: the single handed-over, actually joined reservation whose recorded official ids are these. */
    fun owner(rows: List<JSONObject>, missionId: Long, participationId: Long?, today: String): JSONObject? {
        if (participationId == null) return null
        return rows.filter { row ->
            row.optString("reserveSource") == ReserveDay.SOURCE && ReserveDay.handedOver(row, today) && row.optBoolean("joined") &&
                ads(row).any { it.optString("dispatchPhase") == "DISPATCHED" && it.optBoolean("adDepartureObserved") && it.optBoolean("confirmed") } &&
                ads(row).any { ad -> listOf(ad.optJSONObject("officialReceiptIdentity"), ad.optJSONObject("officialBinding")).any {
                    it != null && it.optLong("missionId") == missionId && it.optLong("participationId", -1L) == participationId } }
        }.singleOrNull()
    }

    /** Pure: is this frame ANA's own Boost dialog (prompt or max)? */
    fun boostDialog(titleCount: Int, labels: List<String>) =
        titleCount == 1 && (MaxBoostDialogPolicy.hasCopy(labels) || ChallengeSignals.nextBoost(labels) != null)

    private data class Seen(val windowId: Int, val labels: List<String>, val button: AccessibilityNodeInfo, val text: AccessibilityNodeInfo?)

    private fun capture(svc: AutoAccessibilityService): Seen? {
        val ui = Ui(svc); ui.refreshCache()
        val root = svc.rootInActiveWindow ?: return null
        val activity = AutoAccessibilityService.foregroundActivity
        if (root.packageName?.toString() != PKG || !MaxBoostDialogPolicy.nativeHost(activity) || AdSdkWindows.contains(activity)) return null
        if (svc.windows.none { it.id == root.windowId && (it.isActive || it.isFocused) }) return null
        val ns = ui.foregroundNodes().filter { it.isVisibleToUser && it.windowId == root.windowId }
        val labels = ns.map { ui.label(it) }
        if (!boostDialog(ns.count { it.viewIdResourceName == "$PKG:id/title_count" }, labels)) return null
        val button = ns.filter { it.isEnabled && it.viewIdResourceName == "$PKG:id/button_no" }.singleOrNull() ?: return null
        val text = ns.filter { it.viewIdResourceName == "$PKG:id/button_no_text" }.singleOrNull()
        return Seen(root.windowId, labels, button, text)
    }

    /** ANA's own page is in front, with no Boost dialog and no ad window. */
    private fun cleanAnaPage(svc: AutoAccessibilityService): Boolean {
        val root = svc.rootInActiveWindow ?: return false
        val activity = AutoAccessibilityService.foregroundActivity
        return root.packageName?.toString() == PKG && MaxBoostDialogPolicy.nativeHost(activity) && !AdSdkWindows.contains(activity) && capture(svc) == null
    }

    /** True only when a bound leftover dialog was closed and ANA's page stayed clean for 1.5 s. */
    suspend fun closeLeftover(svc: AutoAccessibilityService, run: String): Boolean {
        if (ReserveDay.active != null) return false
        val today = TokyoDate.of()
        val first = capture(svc) ?: return false
        val ui = Ui(svc)
        val official = ui.officialChallengeIdentity() ?: return false
        val rows = ChallengeStore.rows(svc, today).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
        val row = owner(rows, official.missionId, official.participationId, today) ?: return false
        // The same frame again, and the same ids again, right before the one action.
        val second = capture(svc) ?: return false
        val again = ui.officialChallengeIdentity()
        if (second.windowId != first.windowId || second.labels != first.labels || again == null || !again.sameParticipation(official)) return false
        if (owner(ChallengeStore.rows(svc, today).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }, again.missionId, again.participationId, today)
                ?.optString("key") != row.optString("key")) return false
        if (UiStopGate.refuses(AutoAccessibilityService.isRunning, AutoAccessibilityService.stopRequested) || !AccountSafety.authorize(svc, "reserve_handover_close")) return false
        val target = when { second.button.isClickable -> second.button; second.text?.isClickable == true -> second.text; else -> return false }
        Evidence.write(svc, "reserve_handover_close_" + run + "_" + System.currentTimeMillis() + ".txt",
            "key=" + row.optString("key") + ";reserveRunDay=" + row.optString("reserveRunDay") + ";missionId=" + official.missionId +
                ";participationId=" + official.participationId + ";JST=" + TokyoDate.time() + ";close_only;no_resume;no_receipt;ledger_unchanged")
        if (!target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return false
        var stable = 0
        repeat(16) {
            delay(500)
            if (cleanAnaPage(svc)) { stable++; if (stable >= 3) { Logger.i("RESERVE", "run=$run handover_dialog_closed key=" + row.optString("key")); return true } } else stable = 0
        }
        Logger.w("RESERVE", "run=$run handover_dialog_close_not_verified key=" + row.optString("key"))
        return false
    }
}
