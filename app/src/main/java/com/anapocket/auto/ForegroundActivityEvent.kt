package com.anapocket.auto

/** One real WINDOW_STATE_CHANGED record; content/layout changes cannot produce it. */
internal data class ForegroundActivityEvent(val component:String,val pkg:String,val window:Int,val sequence:Long,val atUptime:Long) {
    fun stamp()=Triple(component,pkg,window)
    companion object {
        /** The caller admits only Android WINDOW_STATE_CHANGED, never view/text updates. */
        fun fromWindowState(component:String,pkg:String,window:Int,uptime:Long,nextSequence:()->Long):ForegroundActivityEvent?=
            if(component.contains("Activity")||component.endsWith("Dialog")||AdSdkWindows.contains(component))
                ForegroundActivityEvent(component,pkg,window,nextSequence(),uptime) else null
    }
}
/** Bind a genuinely new native overlay to the action which opened it, not to content repaint alone. */
internal object NativeOverlayTransition {
    fun followsOwnedOpen(previousSequence:Long,edge:Long,shown:ForegroundActivityEvent?,focusedWindow:Int,now:Long,maxMs:Long):Boolean=
        edge>=0L&&shown!=null&&shown.pkg==StartupPolicy.ANA&&shown.sequence>previousSequence&&shown.window==focusedWindow&&
            shown.atUptime in (edge+1)..now&&now-edge in 1L..maxMs&&MaxBoostDialogPolicy.nativeHost(shown.component)
    suspend fun <T:Any> sameReturn(first:T,live:()->Boolean,read:suspend ()->T?,settle:suspend ()->Unit,finish:()->Boolean):Boolean {
        if(!live())return false
        settle()
        return live()&&read()==first&&live()&&finish()
    }
}
