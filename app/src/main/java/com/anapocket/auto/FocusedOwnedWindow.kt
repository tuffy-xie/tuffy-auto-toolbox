package com.anapocket.auto

import android.graphics.Rect
import android.view.accessibility.AccessibilityWindowInfo

/** Actual focused application surface, not a cached or background root. */
internal object FocusedOwnedWindow {
    fun window(svc:AutoAccessibilityService,pkg:String,diagnostic:StandaloneAdsProbeDiagnostics?=null):Int? {
        fun no(reason:StandaloneAdsProbeGate):Int? {diagnostic?.reject(reason);return null}
        val root=svc.rootInActiveWindow?:return no(StandaloneAdsProbeGate.NO_ROOT)
        if(root.packageName?.toString()!=pkg)return no(StandaloneAdsProbeGate.OTHER_ROOT)
        if(!root.isVisibleToUser)return no(StandaloneAdsProbeGate.ROOT_NOT_VISIBLE)
        val bounds=Rect();root.getBoundsInScreen(bounds)
        if(bounds.isEmpty)return no(StandaloneAdsProbeGate.EMPTY_ROOT_BOUNDS)
        val id=root.windowId
        val windows=svc.windows
        val focus=windows.singleOrNull{it.id==id&&it.isFocused&&it.isActive&&it.type==AccessibilityWindowInfo.TYPE_APPLICATION}
            ?:return no(StandaloneAdsProbeGate.FOCUS_WINDOW_NOT_OWNED)
        for(w in windows){
            if(w.id==id)continue
            if(w.isFocused||w.isActive)return no(StandaloneAdsProbeGate.OTHER_ACTIVE_WINDOW)
            if(w.type==AccessibilityWindowInfo.TYPE_INPUT_METHOD||w.type==AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY)
                return no(StandaloneAdsProbeGate.IME_OR_OVERLAY)
            if(w.layer>=focus.layer&&FixedHomeProbe.area(w,bounds)!=null)return no(StandaloneAdsProbeGate.OVERLAPPING_WINDOW)
        }
        return id
    }
}
