package com.anapocket.auto

import android.graphics.Rect
import android.view.accessibility.AccessibilityWindowInfo

/** Actual focused application surface, not a cached or background root. */
internal object FocusedOwnedWindow {
    enum class Failure {
        NO_ROOT, OTHER_ROOT, ROOT_NOT_VISIBLE, EMPTY_ROOT_BOUNDS, FOCUS_WINDOW_NOT_OWNED, NON_UNIQUE_FOCUS_MATCH,
        OTHER_ACTIVE_WINDOW, INPUT_METHOD, ACCESSIBILITY_OVERLAY, HIGH_APPLICATION_WINDOW, SYSTEM_OVERLAP,
        OVERLAP_UNKNOWN, OTHER_HIGH_WINDOW, OWNED_DIFFERENT_WINDOW
    }
    internal fun obstructionFailure(why:FixedHomeGate.Why):Failure=when(why){
        FixedHomeGate.Why.OTHER_APP_ABOVE->Failure.HIGH_APPLICATION_WINDOW
        FixedHomeGate.Why.SYSTEM_BLOCKS_WORKSPACE->Failure.SYSTEM_OVERLAP
        FixedHomeGate.Why.OVERLAP_UNKNOWN->Failure.OVERLAP_UNKNOWN
        FixedHomeGate.Why.FOCUS_NOT_UNIQUE->Failure.OTHER_ACTIVE_WINDOW
        FixedHomeGate.Why.INPUT_METHOD->Failure.INPUT_METHOD
        FixedHomeGate.Why.ACCESSIBILITY_OVERLAY->Failure.ACCESSIBILITY_OVERLAY
        else->Failure.OTHER_HIGH_WINDOW
    }

    fun window(svc:AutoAccessibilityService,pkg:String,onReject:((Failure)->Unit)?=null):Int? {
        fun no(reason:Failure):Int? {onReject?.invoke(reason);return null}
        val root=svc.rootInActiveWindow?:return no(Failure.NO_ROOT)
        if(root.packageName?.toString()!=pkg)return no(Failure.OTHER_ROOT)
        if(!root.isVisibleToUser)return no(Failure.ROOT_NOT_VISIBLE)
        val bounds=Rect();root.getBoundsInScreen(bounds)
        if(bounds.isEmpty)return no(Failure.EMPTY_ROOT_BOUNDS)
        val id=root.windowId
        val windows=svc.windows
        var matched=0
        val focus=windows.singleOrNull{w->
            (w.id==id&&w.isFocused&&w.isActive&&w.type==AccessibilityWindowInfo.TYPE_APPLICATION).also{if(it)matched++}
        }?:return no(if(matched>1)Failure.NON_UNIQUE_FOCUS_MATCH else Failure.FOCUS_WINDOW_NOT_OWNED)
        for(w in windows){
            if(w.id==id)continue
            if(w.isFocused||w.isActive)return no(Failure.OTHER_ACTIVE_WINDOW)
            if(w.type==AccessibilityWindowInfo.TYPE_INPUT_METHOD)return no(Failure.INPUT_METHOD)
            if(w.type==AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY)return no(Failure.ACCESSIBILITY_OVERLAY)
            if(w.layer>=focus.layer){
                val why=FixedHomeProbe.area(w,bounds)
                if(why!=null)return no(obstructionFailure(why))
            }
        }
        return id
    }
}
