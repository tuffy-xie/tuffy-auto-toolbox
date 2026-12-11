package com.anapocket.auto

/** Per routine, default ordinary. Only a retained ticket with no new UI action may suppress ordinary device cleanup. */
class RoutineExitFence(preflightPending:Boolean=false) {
    @Volatile private var passive=preflightPending
    @Volatile private var eventSafety=!preflightPending
    fun retainedNativePreflight(){passive=true;eventSafety=false}
    fun ordinaryClassified(){passive=false;eventSafety=true}
    fun nativeLaunchSent(){passive=false} // still a scoped continuation, not permission to scan an unrelated activity
    fun deviceActionOrSequenceStarted(){ordinaryClassified()}
    fun eventSafetyOpen()=eventSafety
    suspend fun deviceExit(block:suspend ()->Unit){if(!passive)block()}
}

/** One asynchronous scan cannot act on, or capture for, a later run. Competing run publication shares this lock. */
class EventRiskScope(private val lock:Any,private val allowed:()->Boolean) {
    fun current()=allowed()
    fun dispatch(block:()->Unit):Boolean=synchronized(lock){if(!allowed())false else {block();true}}
}

/** Exact Launcher events have their own ephemeral channel: never overwrite the historical SDK Activity stamp. */
internal class NativeHomeEvents {
    @Volatile private var window:Int?=null
    private var epoch=0L
    // A real disqualifying state on this same MIUI window is never an absence of evidence.
    // Older unrelated windows/apps do not poison a new window. No positive system result is stored here.
    private val conflicts=hashSetOf<Int>()
    private var conflictOverflow=false
    private fun conflict(id:Int){if(id<0||id in conflicts)return;if(conflicts.size>=32){conflictOverflow=true;return};conflicts.add(id)}
    @Synchronized fun systemContradiction(id:Int)=id>=0&&(conflictOverflow||id in conflicts)
    @Synchronized fun observe(pkg:String,component:String,id:Int) {
        val old=window
        if(pkg=="com.miui.home"&&id>=0){
            if(component=="com.miui.home.launcher.Launcher")conflicts.remove(id)
            else if(component.isNotBlank()&&!component.startsWith("android.view.")&&!component.startsWith("android.widget."))conflict(id)
        }else if(id>=0&&id==window)conflict(id)
        window=when {
            pkg!="com.miui.home"||id<0->null
            component=="com.miui.home.launcher.Launcher"->id
            window==id&&component in setOf("android.view.View","android.widget.FrameLayout")->id
            else->null
        }
        if(window!=old)epoch++
    }
    @Synchronized fun stampFor(id:Int):Pair<String,Long>?=activityFor(id)?.let{it to epoch}
    fun activityFor(id:Int):String?=if(id>=0&&window==id)"com.miui.home.launcher.Launcher" else null
}

/** This ticket can authorize opening ANA only. It never authorizes Recents, ad playback, or a ledger change. */
internal object NativeDailyLaunch {
    const val WAIT="NATIVE_REMOVED_AWAITING_LAUNCH_V1"
    const val CLAIMED="NATIVE_LAUNCH_CLAIMED_V1"
    const val OBSERVED="NATIVE_LAUNCH_FOREGROUND_VERIFIED_V1"
    const val WINDOW=30*60_000L // allow the existing 10/20-minute retry, never schedule one
    enum class Scene { HOME, NATIVE, OTHER }
    enum class Result { NONE, HOLD, SENT, VERIFIED, REVIEW_ONLY }
    /** Only an actual ticket transition is progress; passive observations cannot restart a routine. */
    fun repeatAfter(r:Result)=r==Result.VERIFIED
    /** A failed retained-state observation is unknown, not ordinary permission. An independent live
     * native lane can positively clear it, but the passive fence stays set if re-observation fails. */
    internal suspend fun resolvePassiveProbe(eligible:Boolean,readOnlyProbe:()->Boolean,
        verifiedIndependentNative:suspend ()->Boolean,onUnknown:()->Unit):Boolean {
        if(!eligible)return false
        return try{readOnlyProbe()}catch(e:Exception){
            onUnknown()
            if(e is kotlinx.coroutines.CancellationException||!verifiedIndependentNative())throw e
            false
        }
    }
    /** Ordinary overlay is an input preparation, not part of native passive readiness. */
    internal fun prepareOrdinary(passive:Boolean,clear:()->Boolean,show:()->Unit){
        if(!passive&&clear())show()
    }
    /** A retained native ticket cannot use generic wake/dismiss/unlock, even if the lock is non-secure. */
    suspend fun readiness(passive:Boolean,awakeUnlocked:()->Boolean,ordinary:suspend ()->DeviceReadyResult):DeviceReadyResult =
        if(!passive)ordinary() else if(awakeUnlocked())DeviceReadyResult(true,"native_ticket_already_awake_unlocked")
        else DeviceReadyResult(false,"native_ticket_locked_or_screen_off_no_input")
    data class Stamp(val boot:Int,val appInstall:Long,val anaInstall:Long,val riskEpoch:String,val lastStopped:String){
        fun valid()=boot>=0&&appInstall>0L&&anaInstall>0L&&riskEpoch.isNotBlank()&&lastStopped.isNotBlank()
    }
    data class Ticket(val key:String,val date:String,val source:String,val incident:String,val removedAt:Long,val stamp:Stamp) {
        fun validFor(currentKey:String,today:String,current:Stamp?,now:Long)=key==currentKey&&date==today&&
            key.isNotBlank()&&source.isNotBlank()&&incident.isNotBlank()&&stamp.valid()&&stamp==current&&
            stamp.lastStopped!=source&&removedAt>=0&&now>=removedAt&&now-removedAt<=WINDOW
    }
    fun launcherHome(pkg:String,defaultHome:String?,activity:String?,ids:Set<String>)=
        pkg=="com.miui.home"&&pkg==defaultHome&&activity=="com.miui.home.launcher.Launcher"&&
            "com.miui.home:id/workspace" in ids&&ids.none{it.contains("recents")||it.contains("folder_content")||it.contains("all_apps")}

    interface Port {
        fun state():String?
        fun safe():Boolean // stricter: still eligible to launch or record successful recovery
        fun readable():Boolean // safe, same unresolved original, no source stop; observation grants no credit
        fun scene():Scene
        fun transition(from:String,to:String):Boolean
        fun owned(action:()->Unit):Boolean
        fun open():Boolean
    }
    fun step(p:Port):Result {
        val state=p.state()
        if(state!=WAIT&&state!=CLAIMED)return if(state==OBSERVED)Result.REVIEW_ONLY else Result.NONE
        if(!p.readable())return Result.HOLD
        when(p.scene()){
            Scene.NATIVE -> {
                var result=Result.HOLD
                p.owned {
                    if(p.readable()&&p.scene()==Scene.NATIVE)result=when {
                        !p.safe()->Result.REVIEW_ONLY // old/expired context: observation only; no record attribution
                        p.transition(state,OBSERVED)->Result.VERIFIED
                        else->Result.HOLD
                    }
                }
                return result
            }
            Scene.HOME -> if(state!=WAIT||!p.safe())return Result.HOLD
            Scene.OTHER -> return Result.HOLD
        }
        var sent=false
        p.owned{
            if(p.safe()&&p.scene()==Scene.HOME&&p.transition(WAIT,CLAIMED)){
                // A crash or no-op after this durable claim is ambiguous. Never emit a second launch.
                if(p.state()==CLAIMED&&p.safe()&&p.scene()==Scene.HOME)sent=p.open()
            }
        }
        return if(sent)Result.SENT else Result.HOLD
    }
}
