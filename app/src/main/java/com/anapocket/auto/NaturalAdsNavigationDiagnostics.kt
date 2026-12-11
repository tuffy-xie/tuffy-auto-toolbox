package com.anapocket.auto

/** One failed-path observation. Only fixed enums and bounded counts are retained. */
internal class NaturalAdsNavigationDiagnostics {
    enum class Reason {
        CURRENT_DAILY_EDGE, ROUND_NOT_LIVE, EXISTING_INPUT_VETO, RECOVERABLE_AD_SURFACE, UNVERIFIED_RECEIPT,
        FOCUSED_WINDOW_INVALID, HOME_STAMP_MISMATCH, CHALLENGE_DIALOG, MAX_DIALOG, CURRENT_RESUME,
        EMPTY_NAVIGATION_BOUNDS, CONTROL_NOT_INVOKED, CONTROL_OUTCOME_UNVERIFIED,
        NAVIGATION_ROLE_NOT_PROVEN, OFFICIAL_PANE_NOT_REACHED
    }
    private enum class Control { NOT_EVALUATED, NOT_INVOKED, INVOKED_RESULT_UNKNOWN, INVOKED_ACCEPTED }

    private var reason:Reason?=null
    private var focus:FocusedOwnedWindow.Failure?=null
    private var polls=0
    private var invocations=0
    private var control=Control.NOT_EVALUATED

    fun poll(){polls=(polls+1).coerceAtMost(12)}
    fun reject(why:Reason,focusReason:FocusedOwnedWindow.Failure?=null):Boolean {
        if(reason==null){reason=why;focus=focusReason}
        return false
    }
    fun beginControl(){control=Control.NOT_INVOKED}
    fun invokeControl(emit:()->Boolean):Boolean {
        control=Control.INVOKED_RESULT_UNKNOWN
        invocations=(invocations+1).coerceAtMost(2)
        return emit()
    }
    fun controlResult(sent:Boolean):Boolean {
        if(sent){control=Control.INVOKED_ACCEPTED;return true}
        return reject(if(control==Control.NOT_INVOKED)Reason.CONTROL_NOT_INVOKED else Reason.CONTROL_OUTCOME_UNVERIFIED)
    }
    fun paneUnproven(foundRole:Boolean)=reject(if(foundRole)Reason.OFFICIAL_PANE_NOT_REACHED else Reason.NAVIGATION_ROLE_NOT_PROVEN)
    fun summary():String?=reason?.let{
        "daily_navigation_rejected before_watch=true reason="+it.name+
            " focus_gate="+(focus?.name?:"NOT_EVALUATED")+" polls="+polls+
            " semantic_invocations="+invocations+" last_control="+control.name
    }
}
