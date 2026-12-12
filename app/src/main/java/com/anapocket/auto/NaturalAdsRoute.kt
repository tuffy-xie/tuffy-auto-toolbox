package com.anapocket.auto

/** Natural daily Ads only: keep the original native path one-way with at most two semantic effects. */
internal class NaturalAdsRoute {
    enum class Control(val label:String) { EARN("ためる"), ADS("広告視聴") }
    private enum class Phase { ORIGINAL, AFTER_EARN, AFTER_ADS, STOP }
    private var phase=Phase.ORIGINAL
    private var earnGeneration=0L
    private var windowOfRoute:Int?=null
    fun acceptsWindow(window:Int):Boolean=window>=0&&(windowOfRoute==null||windowOfRoute==window)
    var sentControl=false
        private set

    val waitingForPane get()=phase==Phase.AFTER_ADS

    /** ADS is an owned Earn-tab role. Earn originates only on a certified native home or list in the same window. */
    fun <Node:Any> next(window:Int,generation:Long,ads:()->Node?,earnFrom:()->Int?,homeEarn:()->Node?,
        selectedAds:()->Boolean={false}):Pair<Control,Node>? {
        if(!acceptsWindow(window)||phase==Phase.STOP||waitingForPane||phase==Phase.AFTER_EARN&&generation<=earnGeneration)return null
        // A certified selected tab wins even if the old clickable group is still visible during repaint.
        if(selectedAds()){windowOfRoute=window;phase=Phase.AFTER_ADS;return null}
        ads()?.let{return Control.ADS to it}
        return if(phase==Phase.ORIGINAL&&earnFrom()==window)homeEarn()?.let{Control.EARN to it} else null
    }

    fun dispatch(control:Control,window:Int,generation:Long,invoke:()->Boolean):Boolean {
        val allowed=phase==Phase.ORIGINAL||phase==Phase.AFTER_EARN&&control==Control.ADS&&generation>earnGeneration
        if(!allowed||!acceptsWindow(window))return false
        // A refusal or throw cannot choose another control after this attempted edge.
        windowOfRoute=window
        phase=Phase.STOP
        if(!invoke())return false
        sentControl=true
        phase=when(control){
            Control.EARN->{earnGeneration=generation;Phase.AFTER_EARN}
            Control.ADS->Phase.AFTER_ADS
        }
        return true
    }
}
