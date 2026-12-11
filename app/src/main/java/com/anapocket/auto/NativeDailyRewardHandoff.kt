package com.anapocket.auto

import android.os.SystemClock
import android.view.accessibility.AccessibilityWindowInfo

/** Negative reward admission only: no actions, no stored ticket, no replay/review/ledger authority.
 * The original restart coordinator must prove its own eligibility again after RoutineSequence returns. */
internal object NativeDailyRewardHandoff {
    const val EXACT="native_daily_loader_recovery_precedes_rewards"
    const val UNSAFE="native_daily_reward_handoff_foreground_or_owner_unavailable"
    data class Scene(val normalLanding:Boolean,val loaderWindow:Int?,val observedWindow:Int?=null)
    private val unknown=Scene(false,null)
    /** A missing close control, partial tree or stale HomeActivity class alone cannot establish that the dialog departed. */
    /** An embedded (also app-owned) WebView may keep normal bottom tabs behind it. Its labels are not native landing proof. */
    fun nativeViewClass(klass:CharSequence?):Boolean=
        !klass.isNullOrBlank()&&!klass.contains("WebView",ignoreCase=true)
    fun landing(activity:String?,complete:Boolean,frame:RiskFrame):Scene {
        if(activity!=VisibleDailyCounter.HOME||!complete||frame.pkg!=StartupPolicy.ANA||frame.sdk||frame.editable||
            AccountRiskPolicy.detect(frame)!=null||AdSignals.receipt(frame.labels)||AdSignals.error(frame.labels)||
            StartupPolicy.loginContext(frame.pkg,frame.labels)||frame.ids.any{it.substringAfterLast('/') in
                setOf("progressBar","loadingImage","detailLink","button_see_ad","button_ok","image_close")})return unknown
        return Scene(HomeNavigationPolicy.nativeHome(frame.pkg,frame.labels)||
            (VisibleDailyCounter.TAB in frame.labels&&VisibleDailyCounter.TITLE in frame.labels&&AdSignals.watched(frame.labels)!=null),null)
    }
    fun probe(read:()->RoutineStepResult?):RoutineStepResult?=try{read()}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:java.io.IOException){held(UNSAFE)}
        catch(e:android.os.RemoteException){held(UNSAFE)}
        catch(e:SecurityException){held(UNSAFE)}
        catch(e:IllegalStateException){held(UNSAFE)}
        catch(e:android.database.sqlite.SQLiteException){held(UNSAFE)}
        catch(e:RuntimeException){if(e.cause is android.os.RemoteException||e is android.os.BadParcelableException)held(UNSAFE) else throw e}
    private fun held(reason:String)=RoutineStepResult("DEFERRED",reason)

    const val ADS_RESUME_UNCONFIRMED="startup_challenge_resume_unconfirmed"
    const val NATIVE_RESUME_STILL_PRESENT="native_challenge_resume_still_present_defer_rewards"
    data class ResumeScene(val window:Int,val activity:String)
    /** This observation is a veto, never proof of receipt ownership or authority to act on absence. */
    fun resumeScene(window:Int,pkg:String?,activity:String,focused:Boolean,messages:List<String>):ResumeScene?=
        if(window>=0&&pkg==StartupPolicy.ANA&&focused&&MaxBoostDialogPolicy.nativeHost(activity)&&
            messages.singleOrNull()==ReserveHandover.RESUME_MESSAGE)ResumeScene(window,activity) else null
    fun decideResume(cause:String?,observe:()->ResumeScene?):RoutineStepResult? =
        if(cause==ADS_RESUME_UNCONFIRMED&&observe()!=null)held(NATIVE_RESUME_STILL_PRESENT) else null
    fun readResume(svc:AutoAccessibilityService,run:String,date:String):ResumeScene? {
        val owner=CheckinRuntime.ownership.owner()?:return null
        fun live()=AutoAccessibilityService.instance===svc&&AutoAccessibilityService.currentRunId==run&&
            AutoAccessibilityService.activeRoutineDay()==date&&TokyoDate.of()==date&&!AutoAccessibilityService.stopRequested&&
            owner.app=="ANA"&&owner.run==run&&CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())&&
            NativeDailyLaunchRecovery.awakeUnlocked(svc)&&AccountSafetyStore.pending(svc)==null
        return readObservedResume(svc,::live)
    }
    /** Read-only recognition for all native-popup routes; local observation is not action authority. */
    fun readObservedResume(svc:AutoAccessibilityService,live:()->Boolean):ResumeScene? {
        val ui=Ui(svc)
        fun observe():ResumeScene? {
            val root=svc.rootInActiveWindow?:return null
            val win=root.windowId
            val pkg=root.packageName?.toString()
            val activity=AutoAccessibilityService.foregroundActivity
            fun focused()=svc.windows.filter{it.isActive||it.isFocused}.let{
                it.size==1&&it[0].id==win&&it[0].type==AccessibilityWindowInfo.TYPE_APPLICATION&&it[0].isActive&&it[0].isFocused
            }
            if(pkg!=StartupPolicy.ANA||!MaxBoostDialogPolicy.nativeHost(activity)||!focused()||!root.refresh())return null
            val labels=root.findAccessibilityNodeInfosByViewId("android:id/message")
                .filter{it.isVisibleToUser&&it.windowId==win&&it.packageName?.toString()==pkg&&nativeViewClass(it.className)}
                .map{ui.label(it)}
            val after=svc.rootInActiveWindow
            return if(after?.windowId==win&&after.packageName?.toString()==pkg&&AutoAccessibilityService.foregroundActivity==activity)
                resumeScene(win,pkg,activity,focused(),labels) else null
        }
        // For this new veto only, a lost read does not convert a historic reason into live modal proof.
        return try{if(!live())null else observe()?.takeIf{live()}}
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:android.os.RemoteException){null}
            catch(_:SecurityException){null}
            catch(_:IllegalStateException){null}
            catch(_:android.os.BadParcelableException){null}
    }

    fun decide(proof:StalledAdRestartPolicy.NativeLoadingProof,run:String,date:String,a:AdAttempt?,
               resolved:()->Boolean,live:()->Boolean,scene:()->Scene,wall:()->Long,elapsed:()->Long):RoutineStepResult? {
        if(a==null||a.date!=date)return null
        val key=StalledAdRestart.dailyKey(date,a)
        if(!proof.belongsToRewardHandoff(run,key))return null
        // A known lock/stop/foreign foreground never triggers a tree traversal or reward navigation on this path.
        if(!live())return held(UNSAFE)
        val s=scene()
        if(!live())return held(UNSAFE)
        if(s.loaderWindow==null)return if(s.normalLanding&&s.observedWindow!=null&&!proof.sameOriginalRewardWindow(s.observedWindow))null else held(UNSAFE)
        if(resolved()||!live()||!StalledAdRestartPolicy.nativeLoadingCandidate(a,wall())||!proof.matches(run,key,s.loaderWindow,elapsed()))
            return held(UNSAFE) // a live loader is not a safe reward list; never bind an expired or different window
        return held(EXACT)
    }
    fun observe(svc:AutoAccessibilityService,run:String,date:String,proof:StalledAdRestartPolicy.NativeLoadingProof):RoutineStepResult? {
        val ui=Ui(svc)
        fun live():Boolean {
            if(AutoAccessibilityService.instance!==svc||AutoAccessibilityService.currentRunId!=run||
                AutoAccessibilityService.stopRequested||TokyoDate.of()!=date||!NativeDailyLaunchRecovery.awakeUnlocked(svc))return false
            val owner=CheckinRuntime.ownership.owner()?:return false
            return owner.app=="ANA"&&owner.run==run&&CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())&&
                AccountSafetyStore.pending(svc)==null
        }
        if(!live())return held(UNSAFE)
        val a=OfficialAdStore.attempts(svc,date).lastOrNull()?:return null
        fun scene():Scene {
            if(!live())return Scene(false,null)
            val root=svc.rootInActiveWindow?:return Scene(false,null)
            val window=root.windowId
            if(root.packageName?.toString()!=StartupPolicy.ANA)return Scene(false,null)
            val focus=svc.windows.filter{it.isActive||it.isFocused}
            if(focus.none{it.isActive&&it.isFocused}||focus.any{it.id!=window||it.type!=AccessibilityWindowInfo.TYPE_APPLICATION})
                return Scene(false,null)
            val activity=AutoAccessibilityService.foregroundActivity
            val read=when(activity){
                "androidx.activity.ComponentDialog"->AdNativeLoadingWindow.find(ui,StartupPolicy.ANA)?.windowId?.takeIf{it==window}
                    ?.let{Scene(false,it)}?:unknown
                VisibleDailyCounter.HOME->{
                    val labels=ArrayList<String>();val ids=HashSet<String>();var editable=false;var count=0
                    fun visit(n:android.view.accessibility.AccessibilityNodeInfo,depth:Int):Boolean{
                        if(++count>1200||depth>40||n.windowId!=window)return false
                        if(!n.isVisibleToUser)return true
                        if(n.packageName?.toString()!=StartupPolicy.ANA||!nativeViewClass(n.className))return false
                        labels+=ui.label(n);n.viewIdResourceName?.let{ids+=it};editable=editable||n.isEditable
                        for(i in 0 until n.childCount){if(!visit(n.getChild(i)?:return false,depth+1))return false}
                        return true
                    }
                    val complete=root.refresh()&&root.packageName?.toString()==StartupPolicy.ANA&&root.windowId==window&&visit(root,0)
                    landing(activity,complete,RiskFrame(StartupPolicy.ANA,false,labels,ids,editable))
                }
                else->unknown
            }
            val now=svc.rootInActiveWindow
            val end=svc.windows.filter{it.isActive||it.isFocused}
            return if(now?.windowId==window&&now.packageName?.toString()==StartupPolicy.ANA&&AutoAccessibilityService.foregroundActivity==activity&&
                end.any{it.isActive&&it.isFocused}&&end.all{it.id==window&&it.type==AccessibilityWindowInfo.TYPE_APPLICATION})read.copy(observedWindow=window) else unknown
        }
        return decide(proof,run,date,a,{OfficialAdStore.hasRecordedReceipt(svc,date,a)||
            OfficialLoadFailurePolicy.key(a) in OfficialAdStore.reviewedKeys(svc,date)},::live,::scene,System::currentTimeMillis,SystemClock::elapsedRealtime)
    }
}
