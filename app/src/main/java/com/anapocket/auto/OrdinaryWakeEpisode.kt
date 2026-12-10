package com.anapocket.auto

/** One Activity/OS callback sequence. No instance survives a real run, restoration, service death or competing user. */
internal class OrdinaryWakeEpisode(val initiallyLocked:Boolean) {
    enum class Phase{QUEUED,DISPLAY,DISMISSING,CONFIRMED,RESTORING,CANCELLED}
    var phase=Phase.QUEUED;private set
    private var on=false;private var observedPresent=false
    fun restoring():Boolean {if(phase!=Phase.CONFIRMED)return false;phase=Phase.RESTORING;return true}
    fun cancel(){phase=Phase.CANCELLED}
    fun display(stillOff:Boolean):Boolean {
        if(phase!=Phase.QUEUED||!stillOff){cancel();return false}
        phase=Phase.DISPLAY;return true
    }
    fun screen(onNow:Boolean,userPresent:Boolean,verifiedNoKeyguard:Boolean=false):Boolean {
        if(!onNow||phase==Phase.CANCELLED||phase==Phase.QUEUED||!userPresent&&on||
            userPresent&&(observedPresent||if(initiallyLocked)phase !in setOf(Phase.DISMISSING,Phase.CONFIRMED,Phase.RESTORING)
                else !verifiedNoKeyguard||phase !in setOf(Phase.DISPLAY,Phase.CONFIRMED,Phase.RESTORING))){cancel();return false}
        if(!userPresent)on=true else observedPresent=true
        return true
    }
    fun focus(interactive:Boolean,locked:Boolean):Phase {
        if(phase!=Phase.DISPLAY||!interactive||!on)return phase
        phase=when{initiallyLocked&&!locked->Phase.CANCELLED;locked->Phase.DISMISSING;else->Phase.CONFIRMED}
        return phase
    }
    fun callback(success:Boolean)=if(phase==Phase.DISMISSING&&success){phase=Phase.CONFIRMED;true}else{cancel();false}
}
