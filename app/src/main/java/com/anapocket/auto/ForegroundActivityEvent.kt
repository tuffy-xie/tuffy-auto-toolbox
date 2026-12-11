package com.anapocket.auto

/** One real WINDOW_STATE_CHANGED record; content/layout changes cannot produce it. */
internal data class ForegroundActivityEvent(val component:String,val pkg:String,val window:Int,val sequence:Long,val atUptime:Long) {
    fun stamp()=Triple(component,pkg,window)
}
