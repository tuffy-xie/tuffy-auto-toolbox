package com.anapocket.auto

import android.os.SystemClock
import kotlinx.coroutines.delay

/** The fact an old input still has no result isn't a current physical lock on otherwise independent business. */
internal object CurrentResumeUiConflict {
    private fun live(svc:AutoAccessibilityService,day:String,owner:UiOwnership.Token)=
        AutoAccessibilityService.instance===svc&&AutoAccessibilityService.currentRunId==owner.run&&owner.app=="ANA"&&
            TokyoDate.of()==day&&!AutoAccessibilityService.stopRequested&&NativeDailyLaunchRecovery.awakeUnlocked(svc)&&
            AccountSafetyStore.pending(svc)==null&&CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())
    private fun neutral(svc:AutoAccessibilityService,day:String,standaloneCap:Boolean=false,
        diagnostic:StandaloneAdsProbeDiagnostics?=null):CurrentOfficialResume.Neutral? {
        fun no(reason:StandaloneAdsProbeGate):CurrentOfficialResume.Neutral? {diagnostic?.reject(reason);return null}
        if(TokyoDate.of()!=day||AutoAccessibilityService.stopRequested||!NativeDailyLaunchRecovery.awakeUnlocked(svc))
            return no(StandaloneAdsProbeGate.DAY_STOP_OR_LOCK)
        if(AccountSafetyStore.pending(svc)!=null)return no(StandaloneAdsProbeGate.ACCOUNT_SAFETY)
        if(AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity))return no(StandaloneAdsProbeGate.SDK_ACTIVITY_STAMP)
        if(LimitedVideoHold.active(svc,day))return no(StandaloneAdsProbeGate.LIMITED_HOLD_RECORD)
        if(RewardClaimPolicy.nativeRetained(svc,day))return no(StandaloneAdsProbeGate.NATIVE_REWARD_SCENE)
        val state=svc.activityEvent?:return no(StandaloneAdsProbeGate.CACHED_EVENT_MISSING)
        val ui=Ui(svc)
        ui.refreshCache()
        val window=FocusedOwnedWindow.window(svc,StartupPolicy.ANA,diagnostic?.let{it::rejectFocus})?:return null
        if(state.pkg!=StartupPolicy.ANA)return no(StandaloneAdsProbeGate.CACHED_EVENT_OTHER_APP)
        if(state.window!=window)return no(StandaloneAdsProbeGate.CACHED_EVENT_WRONG_WINDOW)
        if(state.component!=MaxBoostDialogPolicy.ACTIVITY)return no(StandaloneAdsProbeGate.CACHED_EVENT_WRONG_HOST)
        val all=ui.foregroundNodes().filter{it.windowId==window&&it.isVisibleToUser&&it.packageName?.toString()==StartupPolicy.ANA}
        val labels=all.map(ui::label)
        val ids=all.mapNotNull{it.viewIdResourceName}
        if(ids.any{it=="android:id/message"||it.endsWith("/title_count")||it.endsWith("/current_point")||
                it.endsWith("/design_bottom_sheet")||it.endsWith("/image_close")})
            return no(StandaloneAdsProbeGate.VISIBLE_MODAL_OR_SHEET)
        if(NativeDailySurface.unverifiedReceiptCopy(svc,ui))return no(StandaloneAdsProbeGate.UNVERIFIED_RECEIPT)
        if(ChallengeSignals.dialog(labels))return no(StandaloneAdsProbeGate.CHALLENGE_DIALOG)
        if(AdSignals.receipt(labels))return no(StandaloneAdsProbeGate.UNVERIFIED_RECEIPT)
        if(AdSignals.error(labels))return no(StandaloneAdsProbeGate.ERROR_COPY)
        if(ReserveHandover.dialogVisible(svc))return no(StandaloneAdsProbeGate.RESERVATION_DIALOG)
        if(MaxBoostCoordinator.visible(svc))return no(StandaloneAdsProbeGate.MAX_DIALOG)
        val limitCopy=AdSignals.limit(labels)
        if(limitCopy&&!standaloneCap)return no(StandaloneAdsProbeGate.LIMIT_COPY_UNVERIFIED)
        val measured=NativeDailySurface.read(svc,ui){TokyoDate.of()==day&&svc.activityEvent==state}?.takeIf{it.window==window}
        val strictShape=if(standaloneCap)StandaloneAdsOnly.nativeDailyShape(measured?.value,limitCopy) else null
        if(limitCopy&&strictShape==null)return no(StandaloneAdsProbeGate.LIMIT_COPY_UNVERIFIED)
        val shape=when{
            strictShape!=null->strictShape
            measured!=null->"NATIVE_DAILY"
            ManualTomorrow.nativeShape(svc,false,list=true)==window->"NATIVE_LIST"
            ManualTomorrow.landing(svc)==window->"NATIVE_HOME"
            else->return no(StandaloneAdsProbeGate.NATIVE_SHAPE_UNRECOGNIZED)
        }
        val result=CurrentOfficialResume.Neutral(svc.resumeObservationSession,day,state.sequence,state.atUptime,window,shape)
        if(svc.activityEvent!=state)return no(StandaloneAdsProbeGate.NATIVE_STAMP_CHANGED)
        if(FocusedOwnedWindow.window(svc,StartupPolicy.ANA,diagnostic?.let{it::rejectFocus})!=window)return no(StandaloneAdsProbeGate.FOCUS_CHANGED)
        return result
    }
    /** Shared actual neutral ANA reader; ads has to acquire its own lease and verify the target control. */
    fun nativeForStandaloneAds(svc:AutoAccessibilityService,day:String,diagnostic:StandaloneAdsProbeDiagnostics?=null)=
        neutral(svc,day,standaloneCap=true,diagnostic=diagnostic)

    // Observation only before a lease or for an already narrowly permitted lane. Not an input or receipt grant.
    fun possibleIndependent(svc:AutoAccessibilityService,day:String):Boolean=try{
        val prior=CurrentOfficialResumeStore.pending(svc)
        val legacy=NativeResumeEpisode.activeLegacyInput(svc)
        (prior==null&&!legacy)||(!legacy&&prior?.optString("phase")==CurrentOfficialResume.Phase.PREPARED.name)||
            neutral(svc,day)!=null
    }catch(e:kotlinx.coroutines.CancellationException){throw e}
     catch(_:RuntimeException){false}
    /** Genuine current native navigable menu or home, not a verdict about old business receipts. */
    suspend fun stableTodayTravelAnchor(svc:AutoAccessibilityService,day:String,verifiedAdsHandback:(()->Boolean)?=null):Boolean {
        val owner=CheckinRuntime.ownership.owner()?:return false
        val epoch=svc.anaForeignWindowSequence.get()
        fun sample():CurrentOfficialResume.Neutral? {
            val currentAds=verifiedAdsHandback?.invoke()==true
            return neutral(svc,day,standaloneCap=currentAds)?.takeIf{
                (it.shape in setOf("NATIVE_LIST","NATIVE_HOME")||it.shape==StandaloneAdsOnly.NATIVE_DAILY_FULL&&currentAds&&
                    verifiedAdsHandback?.invoke()==true)&&
                    live(svc,day,owner)&&ReserveDay.active==null&&AutoAccessibilityService.nativeTodayScopeDay()==day&&
                    svc.anaForeignWindowSequence.get()==epoch
            }
        }
        val first=sample()?:return false
        delay(350L)
        return sample()==first
    }
    fun unobstructedHome(svc:AutoAccessibilityService,day:String,window:Int)=
        neutral(svc,day)?.let{it.shape=="NATIVE_HOME"&&it.window==window}==true
    fun unobstructedList(svc:AutoAccessibilityService,day:String,window:Int)=
        neutral(svc,day)?.let{it.shape=="NATIVE_LIST"&&it.window==window}==true
    fun witnessedNeutralList(svc:AutoAccessibilityService,day:String,window:Int):CurrentOfficialResume.Neutral? =
        neutral(svc,day)?.takeIf{it.shape=="NATIVE_LIST"&&it.window==window}
            ?.copy(atUptime=SystemClock.uptimeMillis())
    /** Same raw native recognition, no action permission by itself; a scheduler still requires its existing admission. */
    fun possibleCurrentAfterNeutral(svc:AutoAccessibilityService,day:String):Boolean=try{
        if(TokyoDate.of()!=day)false else {
            val saved=CurrentOfficialResumeStore.read(svc)
            val past=saved?.optJSONObject("active")
            val neutral=saved?.optJSONObject("neutralObserved")
            val scene=NativeResumeHandler.read(svc,NativeResumeHandler.Scope(NativeResumeHandler.Entry.OBSERVE_ONLY){
                TokyoDate.of()==day&&NativeDailyLaunchRecovery.awakeUnlocked(svc)&&AccountSafetyStore.pending(svc)==null
            })
            val next=scene?.let{qualifiedNewPrompt(svc,it)}
            val v2=CurrentOfficialResumeStore.pending(svc)!=null
            val legacy=NativeResumeEpisode.activeLegacyInput(svc)
            (v2||legacy)&&next!=null&&
                (!v2||past!=null&&neutral!=null&&neutral.optString("token")==past.optString("token")&&
                    neutral.optString("sourceDay")==day&&next.observationSession==neutral.optString("observationSession")&&
                    next.sequence>neutral.optLong("sequence")&&next.atUptime>neutral.optLong("elapsed"))&&
                (!legacy||CurrentOfficialResume.legacyRenewed(saved,NativeResumeEpisode.pendingEdgeFingerprint(svc),day,next))
        }
    }catch(e:kotlinx.coroutines.CancellationException){throw e}
     catch(_:RuntimeException){false}
    suspend fun permitIndependent(svc:AutoAccessibilityService,day:String):Boolean {
        val owner=CheckinRuntime.ownership.owner()?:return false
        if(AutoAccessibilityService.instance!==svc||AutoAccessibilityService.currentRunId!=owner.run||owner.app!="ANA"||
            TokyoDate.of()!=day||AutoAccessibilityService.stopRequested||
            !CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime()))return false
        val prior=CurrentOfficialResumeStore.pending(svc)
        // Do not add an unlocked/foreground precondition to real scheduling when there is no input conflict.
        if(prior==null&&!NativeResumeEpisode.activeLegacyInput(svc))return true
        if(prior!=null&&prior.optString("phase")==CurrentOfficialResume.Phase.PREPARED.name&&prior.optString("owner")!=owner.run)
            CurrentOfficialResumeStore.retireOrphan(svc,prior.optString("token"),owner.run){
                AutoAccessibilityService.instance===svc&&AutoAccessibilityService.currentRunId==owner.run&&TokyoDate.of()==day&&
                    !AutoAccessibilityService.stopRequested&&CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())
            }
        val saved=CurrentOfficialResumeStore.pending(svc)
        val legacy=NativeResumeEpisode.activeLegacyInput(svc)
        if(saved==null&&!legacy)return true
        val oldFingerprint=if(legacy)NativeResumeEpisode.pendingEdgeFingerprint(svc)?:return false else null
        if(!live(svc,day,owner))return false
        if(saved?.optString("owner")==owner.run)return false
        val a=neutral(svc,day)?:return false
        delay(350L)
        if(!live(svc,day,owner)||neutral(svc,day)!=a)return false
        // An already queued WINDOW_STATE event must be older than this actual second neutral observation,
        // even if the stale Home Activity's event source timestamp was earlier.
        val second=a.copy(atUptime=SystemClock.uptimeMillis())
        fun stillWitnessed()=live(svc,day,owner)&&svc.activityEvent?.sequence==a.sequence&&
            FocusedOwnedWindow.window(svc,StartupPolicy.ANA)==a.window
        if(saved!=null&&!CurrentOfficialResumeStore.rememberNeutral(svc,saved.optString("token"),owner.run,second,::stillWitnessed))
            return false
        if(oldFingerprint!=null&&!CurrentOfficialResumeStore.rememberLegacyNeutral(svc,oldFingerprint,second){
                stillWitnessed()&&NativeResumeEpisode.pendingEdgeFingerprint(svc)==oldFingerprint
            })return false
        return stillWitnessed()
    }
    fun qualifiedNewPrompt(svc:AutoAccessibilityService,scene:NativeResumeHandler.Scene):CurrentOfficialResume.NativeRenewal? {
        val event=svc.activityEvent?:return null
        if(event.pkg!=StartupPolicy.ANA||event.window!=scene.window||event.component!=scene.activity)return null
        return CurrentOfficialResume.NativeRenewal(svc.resumeObservationSession,event.sequence,event.atUptime,event.window,event.component)
    }
}
