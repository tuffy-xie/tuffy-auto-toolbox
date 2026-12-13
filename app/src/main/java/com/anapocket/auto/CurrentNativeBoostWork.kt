package com.anapocket.auto

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay

/** The current live ANA dialog has a separate receipt chain, but uses the same ad watch, provider close,
 * MAX completion and selected native category reader as an independently matched older task. */
internal class CurrentNativeBoostWork(
    private val svc:AutoAccessibilityService,private val ui:Ui,private val engine:AutomationEngine,
    private val mayWatch:()->Boolean
):NativeResumeHandler.CurrentWork {
    private lateinit var ticket:CurrentOfficialResume.Ticket
    private lateinit var owner:UiOwnership.Token
    private lateinit var alive:()->Boolean
    private var previous:CurrentOfficialResume.Card?=null
    private var availableCurrentOpen:CurrentOfficialResume.Card?=null
    private var last:LiveCurrentBoostOffer.Frame?=null
    private var routed:SharedChallengeContinuation.ListStamp?=null
    private var inFlight=false
    private var parentWindowAfterPrompt:Int?=null
    private var resumeBeforeEvent=0L
    private var resumeEdgeAt=Long.MAX_VALUE
    private var reviewedReopen:TaskRecoveryJournal.Ack?=null
    class LatePrompt(val scene:NativeResumeHandler.Scene,val current:()->Boolean)
    /** First read missed. Only this known, ended watch's verified Home may settle into its own native prompt. */
    suspend fun latePrompt(native:NativeResumeHandler.Scope,allowed:()->Boolean):LatePrompt? {
        val ack=reviewedReopen?:return null
        if(inFlight||ticket.scope.rail!=CurrentOfficialResume.Rail.TODAY||ack.scope.token!=owner||
            ack.scope.day!=ticket.scope.day||ack.scope.target!=ticket.scope.target)return null
        val home=TaskRecoveryJournal.reopenedHomeAnchor(svc,ack)?:return null
        val session=svc.resumeObservationSession
        val since=SystemClock.uptimeMillis()
        fun owned()=!inFlight&&reviewedReopen===ack&&svc.resumeObservationSession==session&&
            TaskRecoveryJournal.reopenedHomeAnchor(svc,ack)===home
        // Same read-only allowance as ordinary Boost: one initial read plus at most seven samples.
        repeat(7){
            if(!owned()||!allowed()||svc.activityEvent!==home||
                !CurrentResumeUiConflict.unobstructedHome(svc,ticket.scope.day,home.window)||
                svc.activityEvent!==home||SystemClock.uptimeMillis()-since !in 0L..4200L)return null
            delay(600L)
            if(!owned()||!allowed()||SystemClock.uptimeMillis()-since !in 0L..4800L)return null
            ui.refreshCache()
            val event=svc.activityEvent?:return null
            val scene=NativeResumeHandler.read(svc,native)?:return@repeat
            if(event.sequence!=home.sequence+1||event.component!=scene.activity||event.atUptime<=home.atUptime||
                !NativeOverlayTransition.followsOwnedOpen(home.sequence,since,event,scene.window,SystemClock.uptimeMillis(),4800L))
                return null
            val active=CurrentOfficialResumeStore.pending(svc)?:return null
            if(active.optString("token")!=ticket.token||active.optJSONObject("reopened")?.optString("incident")!=ack.key)return null
            // The normal two reads and final control check still run; pin their actual host to this arrival.
            fun current()=owned()&&svc.activityEvent===event&&DetailEvents.generation()==scene.generation&&
                AutoAccessibilityService.foregroundActivity==scene.activity&&svc.rootInActiveWindow?.windowId==scene.window
            return if(current())LatePrompt(scene,::current) else null
        }
        return null
    }

    fun provenReissue(next:NativeResumeHandler.Scene):CurrentOfficialResume.Departure? {
        val rebuilt=reviewedReopen?:return null
        if(inFlight||!nativeLive()||!TaskRecoveryJournal.hasLiveNormalReopen(svc,rebuilt)||
            FocusedOwnedWindow.window(svc,StartupPolicy.ANA)!=next.window||
            next.generation!=DetailEvents.generation())return null
        return CurrentOfficialResume.Departure(ticket.token,ticket.prompt.window,next.window,true,true,rebuilt.key)
    }
    override fun begin(ticket:CurrentOfficialResume.Ticket,owner:UiOwnership.Token,live:()->Boolean){
        this.ticket=ticket;this.owner=owner;alive=live;nativeMaxIssued=null;nativeMaxUncertain=null;finalListProof=null
        resumeBeforeEvent=svc.activityEvent?.sequence?:0L
        availableCurrentOpen=ticket.actualCardBefore
    }
    override fun markResumeEdge(atUptime:Long){resumeEdgeAt=atUptime}
    private fun currentSdk(since:Long)=StalledAdRestart.watchSdk(svc)?.takeIf{sdk->
        val event=svc.activityEvent
        event!=null&&event.atUptime>since&&event.window==sdk.window&&event.component==sdk.activity&&
            event.pkg==StartupPolicy.ANA&&sdk.current(svc)
    }
    override suspend fun initialOffer():CurrentOfficialResume.Offer? {
        val until=SystemClock.elapsedRealtime()+25_000L
        while(alive()&&SystemClock.elapsedRealtime()<until){
            offer()?.let{return it}
            val sdk=currentSdk(resumeEdgeAt)
            if(sdk!=null){
                val event=svc.activityEvent?.takeIf{it.pkg==StartupPolicy.ANA&&it.window==sdk.window&&
                    it.component==sdk.activity&&it.atUptime>resumeEdgeAt}?:return null
                if(!CurrentOfficialResumeStore.firstProviderObserved(svc,ticket,sdk.window,sdk.activity,event.atUptime){
                        alive()&&svc.activityEvent==event&&sdk.current(svc)
                    })return null
                // Continue the viewer already shown by the true official resume action. No ad offer is
                // sent while the previous segment might be alive, and this return never credits old viewing.
                return awaitOwnedViews(null,resumeEdgeAt)
            }
            delay(350L)
        }
        return null
    }
    override suspend fun offer():CurrentOfficialResume.Offer? {
        val frame=read()?:return null
        parentWindowAfterPrompt=frame.offer.window
        previous=frame.offer.card
        last=frame
        return frame.offer
    }
    private suspend fun read()=LiveCurrentBoostOffer.read(svc,ui,ticket.scope,::nativeLive,{window->
        // We are only entered after the current accepted command. It is not safe to use the underlying
        // cached view before that positive transition, even if its title/points happen to be the same.
        window==parentWindowAfterPrompt||
            svc.activityEvent?.let{it.pkg==StartupPolicy.ANA&&it.window==window&&it.sequence>resumeBeforeEvent&&
                it.atUptime>resumeEdgeAt&&MaxBoostDialogPolicy.nativeHost(it.component)}==true
    },previous,availableCurrentOpen)
    private fun nativeLive()=alive()&&AccountSafetyStore.pending(svc)==null&&
        !AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)&&
        !RewardClaimPolicy.nativeRetained(svc,ticket.scope.day)&&!NativeDailySurface.unverifiedReceiptCopy(svc,ui)
    private var nativeMaxIssued:Pair<TodayMaxInput.Key,String>?=null
    private var nativeMaxUncertain:CurrentOfficialResume.Offer?=null
    private var finalListProof:Pair<CurrentOfficialResume.ListReturn,()->Boolean>?=null
    private fun todayMaxEdge(offer:CurrentOfficialResume.Offer,n:AccessibilityNodeInfo,current:()->Boolean):MaxBoostEdge {
        val key=TodayMaxInput.Key.of(offer.card)?:return MaxBoostEdge.HELD_OR_UNCERTAIN
        fun exact()=alive()&&nativeLive()&&current()
        if(!exact()||!CurrentOfficialResumeStore.armNative(svc,ticket,offer,"MAX",::exact)||
            !CurrentOfficialResumeStore.nativeOutcome(svc,ticket,offer,"MAX","EDGE",::exact))return MaxBoostEdge.HELD_OR_UNCERTAIN
        val nonce=java.util.UUID.randomUUID().toString()
        var physical=TodayMaxInput.Result.KNOWN_ZERO
        try{ui.clickExactSemanticOwnedAtBoundary(n,owner,::exact){live,emit->
            physical=TodayMaxInput.send(svc,key,nonce,live,emit)
            physical==TodayMaxInput.Result.ACCEPTED
        }}catch(e:kotlinx.coroutines.CancellationException){throw e}
          catch(_:RuntimeException){physical=TodayMaxInput.Result.HELD_OR_UNCERTAIN}
        return when(physical){
            TodayMaxInput.Result.KNOWN_ZERO->
                if(CurrentOfficialResumeStore.nativeOutcome(svc,ticket,offer,"MAX","NOT_ENTERED"){alive()})
                    MaxBoostEdge.KNOWN_ZERO else MaxBoostEdge.HELD_OR_UNCERTAIN
            TodayMaxInput.Result.OWN_ENTERED_UNCERTAIN->{
                nativeMaxIssued=key to nonce
                if(!CurrentOfficialResumeStore.nativeOutcome(svc,ticket,offer,"MAX","ENTERED_UNCERTAIN"))
                    MaxBoostEdge.HELD_OR_UNCERTAIN
                else {nativeMaxUncertain=offer;MaxBoostEdge.OWN_ENTERED_UNCERTAIN}
            }
            TodayMaxInput.Result.HELD_OR_UNCERTAIN->{
                CurrentOfficialResumeStore.nativeOutcome(svc,ticket,offer,"MAX","UNCERTAIN")
                MaxBoostEdge.HELD_OR_UNCERTAIN
            }
            TodayMaxInput.Result.ACCEPTED->{
                nativeMaxIssued=key to nonce
                if(CurrentOfficialResumeStore.nativeOutcome(svc,ticket,offer,"MAX","ACCEPTED"))MaxBoostEdge.ACCEPTED
                else if(CurrentOfficialResumeStore.nativeOutcome(svc,ticket,offer,"MAX","ENTERED_UNCERTAIN")){
                    nativeMaxUncertain=offer;MaxBoostEdge.OWN_ENTERED_UNCERTAIN
                }else MaxBoostEdge.HELD_OR_UNCERTAIN
            }
        }
    }
    private fun send(offer:CurrentOfficialResume.Offer,kind:String,n:AccessibilityNodeInfo,
        beforeEmit:()->Unit={},current:()->Boolean):Boolean {
        val after=NativeResumeHandler.runPreparedPhysicalEdge(
            {alive()&&current()&&CurrentOfficialResumeStore.armNative(svc,ticket,offer,kind,::nativeLive)},
            {current()&&CurrentOfficialResumeStore.nativeOutcome(svc,ticket,offer,kind,"EDGE",::nativeLive)},
            {NativeResumeHandler.dispatchEdge(permit={
                if(current()&&nativeLive()){beforeEmit();true}else false
            }){guard->ui.clickExactSemanticOwned(n,owner,guard)}},
            {entered->if(entered)CurrentOfficialResumeStore.nativeOutcome(svc,ticket,offer,kind,"NOT_ENTERED")},
            {sent->CurrentOfficialResumeStore.nativeOutcome(svc,ticket,offer,kind,
                if(sent==NativeResumeHandler.Dispatch.SENT)"ACCEPTED" else "UNCERTAIN")})
        return after==NativeResumeHandler.Dispatch.SENT
    }

    override suspend fun watch(offer:CurrentOfficialResume.Offer):CurrentOfficialResume.Offer? {
        if(!mayWatch()||!nativeLive()||!offer.nextAllowed()||inFlight)return null
        val first=read()?.takeIf{it.offer.sameScene(offer)}?:return null
        val atEdge=first.offer
        val action=first.control?:return null
        val scopeRevision=Prefs.fixedRevision.get()
        if(!ticket.scope.allowsCurrentCard(atEdge.card,Prefs.loadBlocking(svc))||!Prefs.fixedLive(scopeRevision))return null
        var edgeAt=Long.MAX_VALUE
        fun fresh()=mayWatch()&&Prefs.fixedLive(scopeRevision)&&nativeLive()&&AccountSafetyStore.changeSerial==first.safety&&
            FocusedOwnedWindow.window(svc,StartupPolicy.ANA)==atEdge.window&&DetailEvents.generation()==atEdge.generation&&
            AutoAccessibilityService.foregroundActivity==first.activity&&
            LiveCurrentBoostOffer.nativeControl(ui.foregroundNodes().filter{it.windowId==offer.window&&
                it.packageName?.toString()==StartupPolicy.ANA&&it.isVisibleToUser},ui)==action
        if(!send(atEdge,"WATCH",action,{edgeAt=SystemClock.uptimeMillis()},::fresh))return null
        inFlight=true
        return try{awaitOwnedViews(offer,edgeAt)}finally{inFlight=false}
    }
    private suspend fun awaitOwnedViews(before:CurrentOfficialResume.Offer?,acceptedAt:Long):CurrentOfficialResume.Offer? {
        val closeDriver=AdUiClose(svc).also{it.beginFlow()}
        val probe=AdUiClose(svc)
        data class Close(val node:AccessibilityNodeInfo,val sdk:StalledAdRestart.WatchSdk,val gen:Long)
        var close:Close?=null
        var acceptedDeparture:ForegroundActivityEvent?=null
        var receipt:CurrentOfficialResume.Offer?=null
        var priorEntered:Triple<StalledAdRestart.WatchEvidence,AccessibilityNodeInfo,Long>?=null
        var lastSdkFrame:Pair<AdFrame,StalledAdRestart.WatchSdk>?=null
        var terminalSdk:StalledAdRestart.WatchEvidence?=null
        fun scene(sdk:StalledAdRestart.WatchSdk)=closeDriver.stallTreeKey()?.let{tree->
            StalledAdRestart.WatchEvidence(sdk,tree).takeIf{sdk.current(svc)}
        }
        val attempted=mutableSetOf<Pair<Int,String>>()
        fun watchedSdk()=currentSdk(acceptedAt)
        val port=object:AdInteractionPort {
            override fun now()=SystemClock.elapsedRealtime()
            override fun stopped()=!alive()||before!=null&&!inFlight||AccountSafetyStore.pending(svc)!=null
            override suspend fun frame():AdFrame {
                close=null
                val sdk=watchedSdk()
                if(sdk!=null){
                    val event=svc.activityEvent
                    if(event!=null&&event.component==sdk.activity&&event.window==sdk.window&&event.atUptime>acceptedAt)
                        acceptedDeparture=event
                    val epoch=DetailEvents.generation()
                    close=closeDriver.observeProtectedClose(allowMBridgeWebEndCard=true)?.takeIf{
                        sdk.current(svc)&&DetailEvents.generation()==epoch&&((it.windowId to sdk.activity) !in attempted)
                    }?.let{Close(it,sdk,epoch)}
                    return AdFrame(true,false,closeAvailable=close!=null,adSurface=true,
                        part=AdSignals.part(ui.foregroundNodes().map(ui::label))).also{lastSdkFrame=it to sdk}
                }
                val sdkEvent=acceptedDeparture
                val returnEvent=svc.activityEvent
                if(sdkEvent==null||returnEvent==null||!nativeLive()||returnEvent.pkg!=StartupPolicy.ANA||
                    returnEvent.sequence<=sdkEvent.sequence||returnEvent.atUptime<=sdkEvent.atUptime||
                    !MaxBoostDialogPolicy.nativeHost(returnEvent.component)||
                    FocusedOwnedWindow.window(svc,StartupPolicy.ANA)!=returnEvent.window)return AdFrame(ui.currentPackage()==StartupPolicy.ANA,false)
                val fresh=read()?.takeIf{svc.activityEvent==returnEvent}
                if(fresh!=null&&(before==null||fresh.offer.follows(before))){
                    receipt=fresh.offer
                    // When resuming an already-shown provider, this is only a newly measured native
                    // baseline. It is never an SDK reward, old-ad receipt, or +1 to any legacy attempt.
                    return AdFrame(true,true,watched=if(before==null)1 else fresh.offer.count,receipt=true)
                }
                return AdFrame(true,fresh!=null,watched=fresh?.offer?.count)
            }
            override fun preferFirstCertifiedCloseAtTimeout()=close!=null
            override fun timeoutFrame(last:AdFrame,frameAt:Long){
                val observed=lastSdkFrame?:return
                if(observed.first===last&&last.adSurface&&!last.error&&!last.limit&&!last.receipt&&now()-frameAt in 0..3500L)
                    terminalSdk=scene(observed.second)
            }
            override suspend fun close():Boolean{
                val c=close?:return false
                val key=c.node.windowId to c.sdk.activity
                if(key in attempted)return false
                val observed=scene(c.sdk)
                return closeDriver.sendProtectedAdAction(c.node,ui,owner,{
                    !stopped()&&watchedSdk()==c.sdk&&c.sdk.current(svc)&&DetailEvents.generation()==c.gen
                }){
                    attempted.add(key)
                    observed?.let{priorEntered=Triple(it,c.node,SystemClock.elapsedRealtime())}
                }
            }
            override suspend fun dismissReceipt()=Unit // MAX and the next native offer belong to the outer protocol.
            override suspend fun state(state:AdState){
                if(before!=null)Logger.i("CHBOOST","run="+ticket.scope.owner+" current_ordinal="+(before.count+1)+" state="+state.name+" historical_ledger_unchanged=true")
                else Logger.i("CHBOOST","run="+ticket.scope.owner+" observed_return_from_current_resume state="+
                    (if(state==AdState.REWARD_CONFIRMED) "NATIVE_BASELINE_OBSERVED_NO_CREDIT" else state.name))
            }
        }
        val expected=(before?.count?:0)+1
        val result=AdInteraction(port).awaitReceipt(expected-1)
        val measured=receipt
        if(measured==null||!result.completed||!result.reward||result.after!=expected||!liveReadAfterReceipt(measured,before)){
            val current=terminalSdk
            if(current!=null&&measured==null&&alive()&&acceptedDeparture!=null&&
                CurrentOfficialResumeStore.endedWatch(svc,ticket,before,result.reason,alive)){
                val persisted=CurrentOfficialResumeStore.acceptedUnknown(svc,ticket,before,result.reason)
                if(persisted!=null){
                    val at=persisted.getLong("at")
                    val ordinal=before?.let{it.count+1}
                    val operation=if(ordinal==null)"FIRST_PROVIDER_AFTER_RESUME" else "WATCH_"+ordinal
                    val once="current_watch:"+ticket.token+":"+ticket.scope.target+":"+operation+":"+at
                    fun sameAttempt()=CurrentOfficialResumeStore.acceptedUnknown(svc,ticket,before,result.reason)?.toString()==persisted.toString()
                    fun stillUnclosable():Boolean {
                        val entered=priorEntered?:return false
                        val n=probe.observeProtectedClose(allowMBridgeWebEndCard=true)
                        return scene(current.sdk)==current&&entered.first==current&&n==entered.second&&
                            SystemClock.elapsedRealtime()-entered.third>=OpaqueRecoveryPolicy.STALL_QUIET_MS
                    }
                    suspend fun progress(fresh:Boolean):String? {
                        if(!stillUnclosable())return null
                        val content=when(closeDriver.stalledMBridgeSurface()){
                            MBridgePlaybackPolicy.StallSurface.VERIFIED_WEB_END_CARD->
                                closeDriver.stallProgressKey(forceFresh=fresh,exactMBridgeEndCard=true)
                            MBridgePlaybackPolicy.StallSurface.UNVERIFIED->null
                            MBridgePlaybackPolicy.StallSurface.DIFFERENT->if(closeDriver.isStallReviewSurface())
                                closeDriver.stallProgressKey(forceFresh=fresh) else null
                        }
                        return content?.takeIf{stillUnclosable()}?.let(current::digest)
                    }
                    val pass=ReserveDay.active?.takeIf{it.target==ticket.scope.target}
                    val card=before?.card
                    var incident:TaskRecoveryJournal.Ack?=null
                    val recovered=StalledAdRestart.recoverOwnedWatch(svc,ticket.scope.target,ticket.scope.owner,
                        StalledAdRestart.OwnedAttempt(once,at,result.reason,true,true,true,false,"current_"+ticket.token+"_"+operation,legacyCapture=false),
                        owner,current,null,alive,::sameAttempt,::stillUnclosable,::progress,pass,
                        TaskRecoveryJournal.ClosingTask(index=ordinal,started=at,lastAction=if(priorEntered!=null)TaskRecoveryJournal.Action.CLOSE_PROVIDER
                            else if(ordinal==null)TaskRecoveryJournal.Action.OFFICIAL_RESUME else TaskRecoveryJournal.Action.WATCH_PROVIDER,
                            exactOpenId=card?.let{TaskRecoveryJournal.exactOpening(svc,it.day,it.cat,it.title,it.meters)?.id},
                            subject=card?.let{
                            TaskRecoveryJournal.Subject(it.title,it.meters,category=it.cat,count=before?.count,
                                points=before?.points,mission=it.mission,participant=it.participant)
                        }),{incident=it})
                    val exact=incident
                    if(recovered&&exact!=null&&TaskRecoveryJournal.hasLiveNormalReopen(svc,exact)&&
                        CurrentOfficialResumeStore.recoveredWatch(svc,ticket,before,exact.key,alive)){
                        // The first already-shown provider's ordinal is unknown; physical removal is useful but
                        // it proves neither no credit nor the right to send another native action into that episode.
                        if(before!=null)reviewedReopen=exact
                    }
                }
            }
            return null
        }
        if(before==null){parentWindowAfterPrompt=measured.window;previous=measured.card}
        return measured
    }
    private suspend fun liveReadAfterReceipt(measured:CurrentOfficialResume.Offer,before:CurrentOfficialResume.Offer?):Boolean {
        if(!nativeLive()||before!=null&&!measured.follows(before))return false
        delay(350L)
        return nativeLive()&&read()?.offer?.sameScene(measured)==true
    }
    override suspend fun finishMax(offer:CurrentOfficialResume.Offer):Boolean{
        if(!offer.max||!nativeLive()||last?.offer?.sameScene(offer)!=true)return false
        routed=MaxBoostCoordinator.finishCurrent(svc,engine,ticket.scope,offer,::nativeLive,
            {read()?.offer?.sameScene(offer)==true},{role,node,still->
                if(role=="MAX"&&ticket.scope.rail==CurrentOfficialResume.Rail.TODAY)todayMaxEdge(offer,node,still)
                else if(send(offer,role,node,current=still))MaxBoostEdge.ACCEPTED else MaxBoostEdge.HELD_OR_UNCERTAIN
            })
        return routed!=null
    }
    override suspend fun list():CurrentOfficialResume.ListReturn? {
        val prior=routed?:return null
        val pass=ReserveDay.active?.takeIf{it.target==ticket.scope.target}
        val fresh=engine.observeSharedCategoryStamp(prior.category,prior.day,::nativeLive,pass,menu=pass==null)?:return null
        if(fresh!=prior)return null
        val actual=CurrentOfficialResume.ListReturn(fresh.window,fresh.day,fresh.category,fresh.position)
        if(ticket.scope.rail!=CurrentOfficialResume.Rail.TODAY)return actual
        val same=engine.pinTodaySharedList(fresh,::nativeLive)?:return null
        val uncertain=nativeMaxUncertain
        if(uncertain!=null&&!CurrentOfficialResumeStore.verifyUncertainMaxReturn(svc,ticket,uncertain,actual,same))return null
        if(!same())return null
        finalListProof=actual to same
        return actual
    }
    override fun listStillCurrent(at:CurrentOfficialResume.ListReturn):Boolean=
        ticket.scope.rail!=CurrentOfficialResume.Rail.TODAY||finalListProof?.let{it.first==at&&it.second()}==true
    override fun listCommitted(at:CurrentOfficialResume.ListReturn){
        nativeMaxIssued?.let{(key,nonce)->TodayMaxInput.routed(svc,key,nonce){listStillCurrent(at)}}
    }
}
