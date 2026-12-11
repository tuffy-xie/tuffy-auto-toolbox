package com.anapocket.auto

import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay

/** One ANA popup input boundary. A route supplies authority; it does not choose another click implementation. */
internal object NativeResumeHandler {
    enum class Entry { ORDINARY_ROUTINE, KNOWN_CHALLENGE, UNASSIGNED_CHALLENGE, TOMORROW, MAX_FINAL, OBSERVE_ONLY }
    enum class Dispatch { NOT_SENT, INPUT_UNCERTAIN, SENT }
    data class Scope(val entry:Entry,val live:()->Boolean)
    data class Scene(val window:Int,val activity:String,val generation:Long)
    data class Started(val dispatch:Dispatch,val ticket:NativeResumeEpisode.Ticket?,val live:()->Boolean)

    fun read(svc:AutoAccessibilityService,scope:Scope):Scene? {
        if(!scope.live())return null
        val generation=DetailEvents.generation()
        val scene=NativeDailyRewardHandoff.readObservedResume(svc,scope.live)?:return null
        if(DetailEvents.generation()!=generation||!scope.live())return null
        return Scene(scene.window,scene.activity,generation)
    }
    private fun current(svc:AutoAccessibilityService,scope:Scope,scene:Scene)=scope.live()&&
        scene.generation==DetailEvents.generation()&&scene.activity==AutoAccessibilityService.foregroundActivity&&
        GridOriginalFront.clear(svc,scene.window)
    fun control(svc:AutoAccessibilityService,ui:Ui,scope:Scope,scene:Scene):AccessibilityNodeInfo? {
        if(scope.entry==Entry.OBSERVE_ONLY||!current(svc,scope,scene)||read(svc,scope)!=scene)return null
        val root=svc.rootInActiveWindow?:return null
        val labels=ui.foregroundNodes().filter{it.windowId==scene.window&&it.isVisibleToUser}.map{ui.label(it)}
        if(AdSignals.limit(labels)||AdSignals.error(labels))return null
        val own=root.findAccessibilityNodeInfosByViewId("android:id/button1").singleOrNull{
            it.windowId==scene.window&&it.packageName?.toString()==StartupPolicy.ANA&&it.isVisibleToUser&&
                it.isEnabled&&it.isClickable&&NativeDailyRewardHandoff.nativeViewClass(it.className)&&
                it.actionList.any{a->a.id==AccessibilityNodeInfo.ACTION_CLICK}&&ui.label(it)=="再開する"
        }
        return own?.takeIf{current(svc,scope,scene)}
    }
    suspend fun prepare(svc:AutoAccessibilityService,ui:Ui,scope:Scope,expectedWindow:Int?=null):Scene? {
        val first=read(svc,scope)?:return null
        if((expectedWindow!=null&&first.window!=expectedWindow)||control(svc,ui,scope,first)==null)return null
        delay(350)
        return first.takeIf{control(svc,ui,scope,it)!=null}
    }
    /** Distinguish a refused guard from an uncertain native delivery; no retries or fallback inputs here. */
    internal fun dispatchEdge(permit:()->Boolean,perform:((()->Boolean)->Boolean)):Dispatch {
        var entered=false
        val confirmed=perform{
            if(!permit())false else {entered=true;true}
        }
        return if(confirmed&&entered)Dispatch.SENT else if(entered)Dispatch.INPUT_UNCERTAIN else Dispatch.NOT_SENT
    }
    fun dispatch(svc:AutoAccessibilityService,ui:Ui,scope:Scope,scene:Scene,record:()->Boolean):Dispatch {
        val node=control(svc,ui,scope,scene)?:return Dispatch.NOT_SENT
        return dispatchEdge(permit={
            control(svc,ui,scope,scene)==node&&record()&&control(svc,ui,scope,scene)==node
        },perform={before->ui.clickExactSemanticSent(node,before)})
    }

    /** An already-admitted legacy policy may supply its own prior checks, not its own second native episode. */
    fun startAdapter(svc:AutoAccessibilityService,ui:Ui,scope:Scope,scene:Scene,day:String,
        finalProof:()->Boolean={true},maxBinding:MaxBoostBinding?=null,record:()->Boolean):Started {
        if(scope.entry in setOf(Entry.ORDINARY_ROUTINE,Entry.OBSERVE_ONLY)||NativeResumeEpisode.hasPending(svc))
            return Started(Dispatch.NOT_SENT,null,scope.live)
        val ticket=NativeResumeEpisode.adapterTicket(day,scope.entry.name,System.currentTimeMillis())
        fun same()=scope.live()&&control(svc,ui,scope,scene)!=null&&finalProof()
        var prepared=false
        var entered=false
        val outcome=dispatch(svc,ui,scope,scene) {
            if(!same()||NativeResumeEpisode.hasPending(svc)||!record())return@dispatch false
            prepared=NativeResumeEpisode.claimAdapter(svc,ticket,maxBinding,::same)
            if(!prepared)return@dispatch false
            entered=NativeResumeEpisode.enterEdge(svc,ticket,::same)
            entered&&same()
        }
        if(outcome==Dispatch.NOT_SENT){
            if(prepared)NativeResumeEpisode.notSent(svc,ticket,localCallbackRefused=entered)
            return Started(outcome,null,scope.live)
        }
        val sent=outcome==Dispatch.SENT&&NativeResumeEpisode.sent(svc,ticket)
        return Started(if(sent)Dispatch.SENT else Dispatch.INPUT_UNCERTAIN,ticket,scope.live)
    }

    /** Same durable return fence for either type of completed original. Read the receipt before opening a write transaction. */
    fun finishExact(svc:AutoAccessibilityService,started:Started,verifiedReturn:()->Boolean):Boolean {
        val ticket=started.ticket?:return false
        return started.dispatch==Dispatch.SENT&&started.live()&&verifiedReturn()&&
            NativeResumeEpisode.finish(svc,ticket,NativeResumeEpisode.Terminal.EXACT_ROUTED,started.live)
    }
    fun finishAnonymous(svc:AutoAccessibilityService,ticket:NativeResumeEpisode.Ticket,proof:()->Boolean):Boolean =
        NativeResumeEpisode.finish(svc,ticket,NativeResumeEpisode.Terminal.NO_CREDIT,proof)
}
