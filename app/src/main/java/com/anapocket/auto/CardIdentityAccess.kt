package com.anapocket.auto

import android.content.Context
import android.content.pm.PackageManager

/**
 * [Ui.officialChallengeIdentity] proves which ANA card is open through Android's own diagnostic, and Android allows that only
 * with these two permissions. Neither has a switch in the system settings: a computer grants them once with adb.
 * 12/28 (Samsung A25): without them every run opened the first card, stopped there and said nothing about a permission.
 * There is no fallback: a title or a point value cannot tell two cards apart, so travel does not start without them.
 */
object CardIdentityAccess {
    val PERMISSIONS=listOf("android.permission.DUMP","android.permission.PACKAGE_USAGE_STATS")
    const val TAG="card_identity_permission_missing"
    fun missing(granted:(String)->Boolean)=PERMISSIONS.filterNot(granted)
    fun missing(ctx:Context)=missing{ctx.checkSelfPermission(it)==PackageManager.PERMISSION_GRANTED}
    fun names(missing:List<String>)=missing.joinToString("、"){it.substringAfterLast('.')}
    fun reason(missing:List<String>)="缺少卡片识别权限（"+names(missing)+"），没有打开新的卡片；开启方法在「设置 → 运行权限」"
    fun message(missing:List<String>)=reason(missing)+"（"+TAG+"）"
    /** Travel ended for this reason alone: no ad or dialog is open, so the ordinary limited joins (no video) may still run. */
    fun onlyReason(travel:RoutineStepResult?)=travel!=null&&travel.state=="BLOCKED"&&travel.continueRun&&travel.detail.contains(TAG)
    /** Both commands every time: granting one again changes nothing. */
    fun commands(pkg:String)=PERMISSIONS.joinToString("\n"){"adb shell pm grant $pkg $it"}
}
