package com.anapocket.auto

import android.graphics.Rect
import android.view.accessibility.AccessibilityWindowInfo

/** Actual focused application surface, not a cached or background root. */
internal object FocusedOwnedWindow {
    fun window(svc:AutoAccessibilityService,pkg:String):Int? {
        val root=svc.rootInActiveWindow?:return null
        if(root.packageName?.toString()!=pkg||!root.isVisibleToUser)return null
        val bounds=Rect();root.getBoundsInScreen(bounds)
        if(bounds.isEmpty)return null
        val id=root.windowId
        val windows=svc.windows
        val focus=windows.singleOrNull{it.id==id&&it.isFocused&&it.isActive&&it.type==AccessibilityWindowInfo.TYPE_APPLICATION}?:return null
        return id.takeUnless{windows.any{w->w.id!=id&&(w.isFocused||w.isActive||
            w.type==AccessibilityWindowInfo.TYPE_INPUT_METHOD||w.type==AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY||
            w.layer>=focus.layer&&FixedHomeProbe.area(w,bounds)!=null)}}
    }
}
