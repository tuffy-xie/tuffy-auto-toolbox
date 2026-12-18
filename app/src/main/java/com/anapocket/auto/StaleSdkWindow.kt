package com.anapocket.auto

/** The recorded ad SDK window no longer exists and ANA's own (different) window is the active one. */
object StaleSdkWindow {
    fun cleared(stampPkg: String, stampWindow: Int, windowIds: List<Int>, rootPkg: String?, rootWindow: Int?): Boolean =
        stampPkg == MaxBoostDialogPolicy.PACKAGE && stampWindow >= 0 && stampWindow !in windowIds &&
            rootPkg == MaxBoostDialogPolicy.PACKAGE && rootWindow != null && rootWindow != stampWindow && rootWindow in windowIds
}
