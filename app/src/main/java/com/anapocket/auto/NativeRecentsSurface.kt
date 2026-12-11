package com.anapocket.auto

import android.view.accessibility.AccessibilityNodeInfo

/** One reader of the genuine system task switcher. Neither search, restore, remove nor launch is authorized here. */
internal object NativeRecentsSurface {
    const val LAUNCHER="com.miui.home"
    private const val CONTAINER="com.miui.home:id/recents_view"
    data class Frame(val window:Int,val container:AccessibilityNodeInfo,val observed:List<AccessibilityNodeInfo>) {
        fun contains(n:AccessibilityNodeInfo):Boolean {
            var parent=n.parent
            repeat(14){
                val p=parent?:return false
                if(p.windowId!=window||p.packageName?.toString()!=LAUNCHER)return false
                if(p==container)return true
                parent=p.parent
            }
            return false
        }
    }
    fun current(svc:AutoAccessibilityService,ui:Ui):Frame? {
        val w=FocusedOwnedWindow.window(svc,LAUNCHER)?:return null
        val nodes=ui.activeNodes(pkg=LAUNCHER,foregroundOnly=true)
            .filter{it.windowId==w&&it.isVisibleToUser&&it.packageName?.toString()==LAUNCHER}
        val frame=nodes.singleOrNull{it.viewIdResourceName==CONTAINER}?:return null
        return Frame(w,frame,nodes).takeIf{FocusedOwnedWindow.window(svc,LAUNCHER)==w}
    }
}
