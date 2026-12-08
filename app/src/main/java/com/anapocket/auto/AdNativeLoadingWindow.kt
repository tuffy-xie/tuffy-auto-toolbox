package com.anapocket.auto

/** Only the observed ANA loading dialog, never an SDK, reward, or resume control. */
object AdNativeLoadingWindow {
    fun find(ui:Ui,pkg:String):android.view.accessibility.AccessibilityNodeInfo? {
        if(AutoAccessibilityService.foregroundActivity!="androidx.activity.ComponentDialog"||ui.currentPackage()!=pkg)return null
        val root=ui.root()?:return null
        val nodes=ui.foregroundNodes().filter{it.windowId==root.windowId&&it.isVisibleToUser&&it.packageName?.toString()==pkg}
        val message=nodes.singleOrNull{it.viewIdResourceName=="$pkg:id/message"}?:return null
        val progress=nodes.any{it.viewIdResourceName=="$pkg:id/progressBar"&&it.className?.toString()=="android.widget.ProgressBar"}
        val close=nodes.singleOrNull{it.viewIdResourceName=="$pkg:id/close"&&it.className?.toString()=="android.widget.ImageButton"&&it.isEnabled&&it.isClickable}
        return close?.takeIf{AdSignals.nativeLoadingDialog(AutoAccessibilityService.foregroundActivity,ui.label(message),progress,true)}
    }
}
