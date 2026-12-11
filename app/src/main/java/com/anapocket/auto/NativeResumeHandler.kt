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
    fun dispatch(svc:AutoAccessibilityService,ui:Ui,scope:Scope,scene:Scene,
        owner:UiOwnership.Token?=null,record:()->Boolean):Dispatch {
        val node=control(svc,ui,scope,scene)?:return Dispatch.NOT_SENT
        return dispatchEdge(permit={
            control(svc,ui,scope,scene)==node&&record()&&control(svc,ui,scope,scene)==node
        },perform={before->if(owner==null)ui.clickExactSemanticSent(node,before)
            else ui.clickExactSemanticOwned(node,owner,before)})
    }

    /** Durable preparation and EDGE are outside the owner lock. Inability to record a touched edge is uncertain,
     * never synchronous refusal. Also used for the exact subsequent current Watch/MAX/detail actions. */
    internal fun runPreparedPhysicalEdge(prepare:()->Boolean,edge:()->Boolean,
        emit:()->Dispatch,refused:(Boolean)->Unit,outcome:(Dispatch)->Boolean):Dispatch {
        if(!prepare())return Dispatch.NOT_SENT
        if(!edge()){refused(false);return Dispatch.NOT_SENT}
        val sent=emit()
        if(sent==Dispatch.NOT_SENT){refused(true);return sent}
        return if(outcome(sent))sent else Dispatch.INPUT_UNCERTAIN
    }
    /** An established live modal never borrows old counts or attempts for its physical operation. */
    fun startCurrent(svc:AutoAccessibilityService,ui:Ui,scope:Scope,ticket:CurrentOfficialResume.Ticket,
        scene:Scene,owner:UiOwnership.Token,departure:CurrentOfficialResume.Departure?=null,
        beforeInput:()->Boolean={true},edgeProof:()->Boolean={true},markEdge:(Long)->Unit={}):Dispatch {
        if(scope.entry==Entry.OBSERVE_ONLY||ticket.scope.owner!=owner.run||owner.app!="ANA"||
            ticket.prompt!=CurrentOfficialResume.Prompt(scene.window,scene.activity,scene.generation,true))return Dispatch.NOT_SENT
        fun exact()=scope.live()&&CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())&&
            control(svc,ui,scope,scene)!=null
        // Source conflict/history reads occur outside the dedicated durable mutation; the input itself
        // still rechecks the actual native window and exclusive owner after every durable phase.
        if(!beforeInput()||!exact())return Dispatch.NOT_SENT
        val orphan=CurrentOfficialResumeStore.pending(svc)
        if(orphan!=null&&orphan.optString("phase")==CurrentOfficialResume.Phase.PREPARED.name&&orphan.optString("owner")!=owner.run)
            CurrentOfficialResumeStore.retireOrphan(svc,orphan.optString("token"),owner.run,::exact)
        return runPreparedPhysicalEdge(
            {CurrentOfficialResumeStore.prepare(svc,ticket,departure,::exact,CurrentResumeUiConflict.qualifiedNewPrompt(svc,scene))},
            {CurrentOfficialResumeStore.edge(svc,ticket,::exact)},
            {dispatch(svc,ui,scope,scene,owner){
                // No legacy journal reconciliation or OfficialAdStore monitor under Ui's locking order.
                if(!edgeProof()||!exact())false else {markEdge(android.os.SystemClock.uptimeMillis());true}
            }},
            {entered->CurrentOfficialResumeStore.releaseLocalRefusal(svc,ticket,entered)},
            {sent->CurrentOfficialResumeStore.dispatch(svc,ticket,sent==Dispatch.SENT)})

    }

    /** The existing admitted lane remains responsible for actual watch, native MAX and selected-list access.
     * This shared wrapper guards its official resume dispatch and the independent current outcome, not old bookkeeping. */
    interface CurrentWork {
        fun begin(ticket:CurrentOfficialResume.Ticket,owner:UiOwnership.Token,live:()->Boolean)
        fun markResumeEdge(atUptime:Long)
        suspend fun initialOffer():CurrentOfficialResume.Offer?
        suspend fun offer():CurrentOfficialResume.Offer?
        suspend fun watch(offer:CurrentOfficialResume.Offer):CurrentOfficialResume.Offer?
        suspend fun finishMax(offer:CurrentOfficialResume.Offer):Boolean
        suspend fun list():CurrentOfficialResume.ListReturn?
        fun listStillCurrent(at:CurrentOfficialResume.ListReturn)=true
        fun listCommitted(at:CurrentOfficialResume.ListReturn){}
    }
    suspend fun resumeCurrent(svc:AutoAccessibilityService,ui:Ui,scope:Scope,workScope:CurrentOfficialResume.Scope,
        work:CurrentWork,previous:List<CurrentOfficialResume.Audit> = emptyList(),
        departure:CurrentOfficialResume.Departure?=null,beforeInput:()->Boolean={true},
        edgeProof:()->Boolean={true},frontier:CurrentOfficialResume.OwnedWatchFrontier?=null):CurrentOfficialResume.Outcome {
        val owner=CheckinRuntime.ownership.owner()?:return CurrentOfficialResume.Outcome.NOT_SENT
        fun live()=workScope.valid()&&owner.app=="ANA"&&owner.run==workScope.owner&&scope.live()&&
            AutoAccessibilityService.instance===svc&&AutoAccessibilityService.currentRunId==owner.run&&
            TokyoDate.of()==workScope.day&&CheckinRuntime.ownership.valid(owner,android.os.SystemClock.elapsedRealtime())&&
            NativeDailyLaunchRecovery.awakeUnlocked(svc)&&AccountSafetyStore.pending(svc)==null&&
            when(workScope.rail){
                CurrentOfficialResume.Rail.TODAY->ReserveDay.active==null
                CurrentOfficialResume.Rail.TOMORROW->ReserveDay.active?.let{
                    it.run==owner.run&&it.runDay==workScope.day&&it.target==workScope.target&&ReserveDay.live(it.target)
                }==true
            }
        if(!live())return CurrentOfficialResume.Outcome.NOT_SENT
        val exact=Scope(scope.entry,::live)
        val input=Scope(scope.entry){live()&&beforeInput()}
        val scene=prepare(svc,ui,input)?:return CurrentOfficialResume.Outcome.NOT_SENT
        if(!input.live()||!AccountSafety.authorize(svc,"current_official_native_resume"))return CurrentOfficialResume.Outcome.NOT_SENT
        val ticket=CurrentOfficialResume.Ticket(java.util.UUID.randomUUID().toString(),workScope,
            CurrentOfficialResume.Prompt(scene.window,scene.activity,scene.generation,true),System.currentTimeMillis(),
            TaskRecoveryJournal.nativeScopeBeforeResume(svc,workScope),frontier)
        work.begin(ticket,owner,exact.live)
        var currentCard:CurrentOfficialResume.Card?=null
        var linked:TaskRecoveryJournal.Ack?=null
        return CurrentOfficialResume.run(workScope,object:CurrentOfficialResume.Port {
            override fun live()=exact.live()
            override suspend fun action():Dispatch {
                linked=TaskRecoveryJournal.attachCurrent(svc,workScope,ticket.token,scene)
                val sent=startCurrent(svc,ui,exact,ticket,scene,owner,departure,beforeInput,edgeProof,work::markResumeEdge)
                if(sent==Dispatch.NOT_SENT)linked?.let{TaskRecoveryJournal.withdrawUnsentLink(svc,it,ticket.token)}
                return sent
            }
            override suspend fun initialOffer()=work.initialOffer()
            override suspend fun nativeOffer()=work.offer()
            override suspend fun watch(offer:CurrentOfficialResume.Offer)=work.watch(offer)
            override suspend fun finishMax(offer:CurrentOfficialResume.Offer)=work.finishMax(offer)
            override suspend fun nativeList()=work.list()
            override suspend fun pause(ms:Long){delay(ms)}
            override fun rememberBaseline(offer:CurrentOfficialResume.Offer):Boolean {
                if(!CurrentOfficialResumeStore.baseline(svc,ticket,offer,previous,exact.live))return false
                currentCard=offer.card
                previous.take(8).forEachIndexed{index,observed->
                    val mismatch=observed.differences(offer.card).joinToString(",").ifBlank{"none_or_unreadable"}
                    Logger.i("CHRESUME","run=${owner.run} current_resume_audit index=$index mismatch=$mismatch old_ledger_unchanged=true")
                }
                return true
            }
            override fun rememberReceipt(before:CurrentOfficialResume.Offer,after:CurrentOfficialResume.Offer):Boolean {
                if(!CurrentOfficialResumeStore.receipt(svc,ticket,before,after,exact.live))return false
                currentCard=after.card
                return true
            }
            override fun rememberRouted(at:CurrentOfficialResume.ListReturn):Boolean {
                fun applicable()=exact.live()&&work.listStillCurrent(at)
                if(!applicable())return false
                val ack=linked
                if(ack==null)return CurrentOfficialResumeStore.routed(svc,ticket,at,::applicable).also{if(it)work.listCommitted(at)}
                val card=currentCard?:return false
                if(TaskRecoveryJournal.commitMeasuredRoute(svc,ack,ticket,card,at,::applicable)){
                    work.listCommitted(at);return true
                }
                // Exact live route was measured separately. Failure to attribute an older incident is not
                // a false credit or a reason to discard the official 5/MAX and two stable list frames.
                Logger.i("CHRESUME","run=${owner.run} current_route_proved prior_incident_not_attributed")
                return CurrentOfficialResumeStore.routed(svc,ticket,at,::applicable).also{if(it)work.listCommitted(at)}
            }
        })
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
