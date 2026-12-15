package com.anapocket.auto

/** The same startup control is exercised by the production port and by the model tests. */
internal object ParkedResumeStartup {
    const val WAIT_REASON="shared_native_resume_waiting_for_verified_owner_or_page"
    fun waitStep(result:Outcome):RoutineStepResult? =
        if(result==Outcome.SHARED_WAIT)RoutineStepResult("BLOCKED",WAIT_REASON,false)else null

    suspend fun recheckNavigationOnce(prepare:suspend ()->StartupResult):Boolean {
        val result=prepare()
        if(!result.ok&&result.reason==StartupAdSequence.CHALLENGE_RESUME)error(WAIT_REASON)
        return result.ok
    }

    data class Inventory<T>(val rows:T,val nativeCaption:Boolean,val managedParked:Boolean)

    /** Called where legacy arbitration is about to use these rows, not as a separate earlier UI poll. */
    suspend fun <T> inventoryForArbitration(read:()->Inventory<T>,resume:(suspend ()->Boolean)?):T {
        val before=read()
        if(!before.nativeCaption||!before.managedParked||resume==null)return before.rows
        if(!resume())error(WAIT_REASON)
        val fresh=read()
        if(fresh.nativeCaption)error(WAIT_REASON)
        return fresh.rows
    }

    enum class Surface { ABSENT, NATIVE_DISABLED_OR_OCCLUDED, NATIVE_READY }
    enum class Outcome { UNCHANGED, PAGE_READY, SHARED_WAIT }
    fun nativeSurface(seenCaption:Boolean,ready:Boolean):Surface =
        if(ready)Surface.NATIVE_READY else if(seenCaption)Surface.NATIVE_DISABLED_OR_OCCLUDED else Surface.ABSENT
    data class Target(val window:Int,val left:Int,val top:Int,val right:Int,val bottom:Int)
    fun targetStillMatches(old:Target,current:Target?,sameNode:Boolean,clearAtActualPoint:Boolean):Boolean =
        sameNode&&clearAtActualPoint&&old==current
    interface Port {
        fun surface(): Surface
        suspend fun readExistingPanel(): Boolean
        fun canUseOriginalQuota(): Boolean
        suspend fun requestOneExistingResume(): Boolean
        suspend fun leaveVerifiedDetail(): Boolean
        fun navigable(): Boolean
    }

    suspend fun run(port:Port):Outcome {
        val initial=port.surface()
        if(port.readExistingPanel())return if(port.navigable()||port.leaveVerifiedDetail())Outcome.PAGE_READY else Outcome.SHARED_WAIT
        if(initial==Surface.ABSENT)return Outcome.UNCHANGED
        if(port.navigable())return Outcome.PAGE_READY
        if(port.surface()!=Surface.NATIVE_READY||!port.canUseOriginalQuota())return Outcome.SHARED_WAIT
        val exactReceipt=port.requestOneExistingResume()
        // The tap and even an exact receipt do not prove the screen is now navigable.
        return if(port.navigable()||exactReceipt&&port.leaveVerifiedDetail())Outcome.PAGE_READY else Outcome.SHARED_WAIT
    }
}
