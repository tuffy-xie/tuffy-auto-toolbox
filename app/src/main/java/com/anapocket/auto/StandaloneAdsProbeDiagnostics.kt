package com.anapocket.auto

/** Fixed outcome tags for the existing read-only Settings handoff. No node identity or UI copy is retained. */
internal enum class StandaloneAdsProbeGate {
    NOT_EVALUATED, NO_ROOT, OTHER_ROOT, ROOT_NOT_VISIBLE, EMPTY_ROOT_BOUNDS, FOCUS_WINDOW_NOT_OWNED,
    NON_UNIQUE_FOCUS_MATCH, OTHER_ACTIVE_WINDOW, INPUT_METHOD, ACCESSIBILITY_OVERLAY,
    HIGH_APPLICATION_WINDOW, SYSTEM_OVERLAP, OVERLAP_UNKNOWN, OTHER_HIGH_WINDOW, FOCUS_CHANGED,
    NO_IDLE_ADMISSION, DEVICE_NOT_AWAKE, SERVICE_OR_KEYGUARD,
    DAY_STOP_OR_LOCK, ACCOUNT_SAFETY, SDK_ACTIVITY_STAMP, LIMITED_HOLD_RECORD, NATIVE_REWARD_SCENE,
    CACHED_EVENT_MISSING, CACHED_EVENT_OTHER_APP, CACHED_EVENT_WRONG_WINDOW, CACHED_EVENT_WRONG_HOST,
    VISIBLE_MODAL_OR_SHEET, UNVERIFIED_RECEIPT, CHALLENGE_DIALOG, ERROR_COPY, RESERVATION_DIALOG,
    MAX_DIALOG, LIMIT_COPY_UNVERIFIED, NATIVE_SHAPE_UNRECOGNIZED, NATIVE_STAMP_CHANGED, SESSION_OR_EPOCH_CHANGED,
    CURRENT_SDK, CURRENT_RESUME, CLEAN
}

/** Request-local only. Retains flags and fixed tags, never a sampled window, event or session value. */
internal class StandaloneAdsProbeDiagnostics(private val started:Long,private val now:()->Long) {
    enum class End { OBSERVATION_ENDED, CLAIM_REFUSED }
    private enum class Kind { NONE, HOME, LIST, DAILY, DAILY_FULL }
    private var samples=0
    private var clean=0
    private var firstFocus=-1L
    private var focusedNow=false
    private var firstShape=Kind.NONE
    private var lastShape=Kind.NONE
    private var gate=StandaloneAdsProbeGate.NOT_EVALUATED
    private var last=StandaloneAdsProbeGate.NOT_EVALUATED
    private var lastFocused=StandaloneAdsProbeGate.NOT_EVALUATED
    private var early=StandaloneAdsProbeGate.NOT_EVALUATED
    private var sessionOrEpochChanged=false
    fun noteEpochChange(changed:Boolean){if(changed)sessionOrEpochChanged=true}

    fun beginSample(){
        samples=(samples+1).coerceAtMost(30)
        gate=StandaloneAdsProbeGate.NOT_EVALUATED
        focusedNow=false
    }
    /** Preserve the first rejected condition within this observation. */
    fun reject(reason:StandaloneAdsProbeGate){
        if(gate==StandaloneAdsProbeGate.NOT_EVALUATED)gate=reason
    }
    fun rejectFocus(reason:FocusedOwnedWindow.Failure){
        reject(when(reason){
            FocusedOwnedWindow.Failure.NO_ROOT->StandaloneAdsProbeGate.NO_ROOT
            FocusedOwnedWindow.Failure.OTHER_ROOT->StandaloneAdsProbeGate.OTHER_ROOT
            FocusedOwnedWindow.Failure.ROOT_NOT_VISIBLE->StandaloneAdsProbeGate.ROOT_NOT_VISIBLE
            FocusedOwnedWindow.Failure.EMPTY_ROOT_BOUNDS->StandaloneAdsProbeGate.EMPTY_ROOT_BOUNDS
            FocusedOwnedWindow.Failure.FOCUS_WINDOW_NOT_OWNED->StandaloneAdsProbeGate.FOCUS_WINDOW_NOT_OWNED
            FocusedOwnedWindow.Failure.NON_UNIQUE_FOCUS_MATCH->StandaloneAdsProbeGate.NON_UNIQUE_FOCUS_MATCH
            FocusedOwnedWindow.Failure.OTHER_ACTIVE_WINDOW->StandaloneAdsProbeGate.OTHER_ACTIVE_WINDOW
            FocusedOwnedWindow.Failure.INPUT_METHOD->StandaloneAdsProbeGate.INPUT_METHOD
            FocusedOwnedWindow.Failure.ACCESSIBILITY_OVERLAY->StandaloneAdsProbeGate.ACCESSIBILITY_OVERLAY
            FocusedOwnedWindow.Failure.HIGH_APPLICATION_WINDOW->StandaloneAdsProbeGate.HIGH_APPLICATION_WINDOW
            FocusedOwnedWindow.Failure.SYSTEM_OVERLAP->StandaloneAdsProbeGate.SYSTEM_OVERLAP
            FocusedOwnedWindow.Failure.OVERLAP_UNKNOWN->StandaloneAdsProbeGate.OVERLAP_UNKNOWN
            FocusedOwnedWindow.Failure.OTHER_HIGH_WINDOW->StandaloneAdsProbeGate.OTHER_HIGH_WINDOW
            FocusedOwnedWindow.Failure.OWNED_DIFFERENT_WINDOW->StandaloneAdsProbeGate.FOCUS_CHANGED
        })
    }
    fun endEarly(reason:StandaloneAdsProbeGate){
        if(early==StandaloneAdsProbeGate.NOT_EVALUATED)early=reason
    }
    fun sawFocus(){focusedNow=true;if(firstFocus<0L)firstFocus=elapsed()}
    private fun elapsed()=(now()-started).coerceIn(0L,30_000L)
    fun sample(result:StandaloneAdsOnly.Probe<StandaloneAdsOnly.Focused<CurrentOfficialResume.Neutral>>) {
        val cleanFrame=when(result){is StandaloneAdsOnly.Probe.Clean->result.frame;else->null}
        if(cleanFrame==null){
            last=gate
            if(focusedNow)lastFocused=last
            return
        }
        clean=(clean+1).coerceAtMost(30)
        last=StandaloneAdsProbeGate.CLEAN
        if(focusedNow)lastFocused=last
        val kind=when(cleanFrame.scene.shape){
            "NATIVE_HOME"->Kind.HOME
            "NATIVE_LIST"->Kind.LIST
            "NATIVE_DAILY"->Kind.DAILY
            StandaloneAdsOnly.NATIVE_DAILY_FULL->Kind.DAILY_FULL
            else->Kind.NONE
        }
        if(firstShape==Kind.NONE)firstShape=kind
        lastShape=kind
    }
    fun summary(end:End):String =
        "phase="+end.name+" elapsed_ms="+elapsed()+" samples="+samples+" clean="+clean+
            " first_focus_ms="+firstFocus+" first_shape="+firstShape.name+" last_shape="+lastShape.name+
            " last_gate="+last.name+" last_focused_gate="+lastFocused.name+
            " early_stop="+early.name+" epoch_changed="+sessionOrEpochChanged+
            " stable_native="+(end==End.CLAIM_REFUSED)
}
