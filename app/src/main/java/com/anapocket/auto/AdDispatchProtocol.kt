package com.anapocket.auto

/** Shared irreversible-action fence; failure before a durable write cannot reach the gesture. */
object AdDispatchProtocol {
    internal class SemanticEdge {
        var entered=false
            private set
        fun enter(current:Boolean):Boolean {
            if(!current||entered)return false
            entered=true
            return true
        }
    }
    internal enum class ObservedEdge { NOT_SENT, SENT, UNCERTAIN }
    internal fun classifyGesture(dispatched:Boolean,completed:Boolean?,detail:String):ObservedEdge = when {
        dispatched&&completed==true->ObservedEdge.SENT
        !dispatched&&completed==false&&detail in setOf("dispatch_rejected","account_safety_blocked")->ObservedEdge.NOT_SENT
        else->ObservedEdge.UNCERTAIN
    }
    /** ARMED survives a process exit before the platform result. Only affirmative rejection may retire it as not sent. */
    internal suspend fun dispatchObserved(persist:suspend(String)->Unit,gesture:suspend()->Ui.ObservedTapResult):ObservedEdge {
        persist("ARMED")
        val result=gesture()
        val edge=classifyGesture(result.dispatched,result.completed,result.detail)
        if(edge==ObservedEdge.SENT)persist("DISPATCHED")
        return edge
    }
    suspend fun dispatch(persist:suspend(String)->Unit,gesture:suspend()->Boolean):Boolean {
        persist("ARMED")
        val dispatched=gesture()
        if(dispatched)persist("DISPATCHED")
        return dispatched
    }
}
