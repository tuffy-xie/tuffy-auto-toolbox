package com.anapocket.auto

import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import com.anapocket.auto.DailyAdInlineNavigation.Control
import com.anapocket.auto.DailyAdInlineNavigation.Frame
import com.anapocket.auto.DailyAdInlineNavigation.Page
import kotlinx.coroutines.delay

/** Narrow native tabs only; no controller launch, StartupFlow, global input, tap fallback or ledger writes. */
internal class DailyAdInlineNativePort(
    private val svc:AutoAccessibilityService,
    private val date:String,
    private val live:()->Boolean,
):DailyAdInlineNavigation.Port {
    private val ui=Ui(svc)
    private val close=AdUiClose(svc)
    private val owner=CheckinRuntime.ownership.owner()
    private val earn="\u305f\u3081\u308b"
    private val home="\u30db\u30fc\u30e0"
    private val ads="\u5e83\u544a\u8996\u8074"
    private val steps="\u6b69\u6570"
    private val todayCaption="\u4eca\u65e5\u306e\u8996\u8074\u6e08\u307f\u56de\u6570"
    private val rejectedIds=setOf("message","button1","button2","button_ok","title_join","title_count",
        "button_see_ad","design_bottom_sheet","image_close","close","maintenanceTitleTextView")
    private fun actionLive(checkStores:Boolean=true)=live()&&TokyoDate.of()==date&&owner!=null&&owner.run==AutoAccessibilityService.currentRunId&&
        owner.app=="ANA"&&CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())&&
        ReserveDay.active==null&&(!checkStores||(Prefs.loadBlocking(svc).adEnabled&&
            !LimitedVideoHold.active(svc,date)&&!TravelSelection.hasUnresolvedAd(svc,date)))&&
        AccountSafetyStore.pending(svc)==null&&!AdSdkWindows.contains(AutoAccessibilityService.foregroundActivity)&&
        !close.isRecoverableSurface()
    private data class Native(val frame:Frame,val target:AccessibilityNodeInfo?,val geometry:Rect?)
    private fun bounds(n:AccessibilityNodeInfo)=Rect().also(n::getBoundsInScreen)
    private fun native(control:Control?=null,checkStores:Boolean=true):Native? {
        if(!actionLive(checkStores))return null
        ui.refreshCache()
        if(ui.currentPackage()!=StartupPolicy.ANA||AutoAccessibilityService.foregroundActivity!=MaxBoostDialogPolicy.ACTIVITY)
            return null
        val id=ui.root()?.windowId?.takeIf{it>=0}?:return null
        val windows=svc.windows
        val own=windows.singleOrNull{it.id==id&&it.isActive&&it.isFocused}?:return null
        if(windows.any{it.id!=id&&(it.isActive||it.isFocused)})return null
        fun clean(r:Rect)=!r.isEmpty&&windows.none{w->w.id!=id&&w.layer>=own.layer&&
            Rect.intersects(r,Rect().also(w::getBoundsInScreen))}
        val nodes=ui.foregroundNodes().filter{it.isVisibleToUser}
        if(nodes.isEmpty()||nodes.any{it.windowId!=id||it.packageName?.toString()!=StartupPolicy.ANA||it.isEditable})return null
        val labels=nodes.map(ui::label)
        val ids=nodes.mapNotNull{it.viewIdResourceName?.substringAfterLast('/')}.toSet()
        if(ids.any{it in rejectedIds}||AdSignals.error(labels)||AdSignals.receipt(labels)||
            ChallengeSignals.dialog(labels)||StartupPolicy.loginContext(StartupPolicy.ANA,labels)||
            AccountRiskPolicy.detect(AccountSafety.frame(svc))!=null||MaxBoostCoordinator.visible(svc)||
            labels.any{it=="\u518d\u958b\u3059\u308b"||it==MaxBoostDialogPolicy.RESUME_COPY})return null
        fun text(s:String)=nodes.filter{ui.label(it).trim()==s&&it.className?.toString()=="android.widget.TextView"}
        val bottomHome=text(home).maxByOrNull{bounds(it).top}?:return null
        val hr=bounds(bottomHome)
        fun sameRow(r:Rect)=!r.isEmpty&&kotlin.math.abs(r.centerY()-hr.centerY())<=hr.height()/2
        val bottomEarn=text(earn).filter{sameRow(bounds(it))}.singleOrNull()?:return null
        // Bottom-bar siblings corroborate these controls, not an identically named dialog button.
        if(listOf("\u30ac\u30c1\u30e3","\u304a\u30c8\u30af","\u79fb\u52d5\u8a18\u9332").any {
                s->text(s).count{sameRow(bounds(it))}!=1 })return null
        val earnHeader=text(earn).singleOrNull{bounds(it).bottom<hr.top&&!sameRow(bounds(it))}
        val adsTab=text(ads).singleOrNull()
        val stepsTab=text(steps).singleOrNull()
        val counter=DailyAdNativeCounter.pick(nodes.map{
            val r=bounds(it)
            DailyAdNativeCounter.Node(ui.label(it),it.className?.toString().orEmpty(),r.left,r.top,r.right,r.bottom)
        })
        val tabs=earnHeader!=null&&adsTab!=null&&stepsTab!=null&&
            kotlin.math.abs(bounds(adsTab).centerY()-bounds(stepsTab).centerY())<=bounds(adsTab).height()/2
        fun selected(n:AccessibilityNodeInfo,other:AccessibilityNodeInfo):Boolean{
            val siblings=generateSequence(other){it.parent}.take(4).toList()
            return generateSequence(n){it.parent}.take(4).takeWhile{it !in siblings}.any{it.isSelected||it.isChecked}
        }
        val page=when{
            tabs&&counter is DailyAdNativeCounter.Found->{
                val r=with(counter.row){Rect(left,top,right,bottom)}
                if(!clean(r))return null
                Frame(Page.ADS,id,counter.count)
            }
            tabs&&labels.none{todayCaption in it}&&stepsTab!=null&&adsTab!=null&&selected(stepsTab,adsTab)->Frame(Page.EARN,id)
            // Home has a positive selected tab or header; the ubiquitous bottom labels alone are insufficient.
            !tabs&&labels.none{todayCaption in it}&&
                (selected(bottomHome,bottomEarn)||text(home).any{it!=bottomHome&&bounds(it).bottom<hr.top})->
                Frame(Page.HOME,id)
            else->return null
        }
        val textNode=when(control){
            null->null
            Control.EARN_TAB->bottomEarn.takeIf{page.page==Page.HOME}?:return null
            Control.ADS_TAB->adsTab?.takeIf{page.page==Page.EARN}?:return null
            Control.STEPS_TAB->stepsTab?.takeIf{page.page==Page.ADS}?:return null
            Control.WATCH->nodes.singleOrNull{it.isEnabled&&ui.label(it).trim() in Sel.WATCH_AD}?.takeIf{
                page.page==Page.ADS&&(page.count?:DAILY_AD_LIMIT)<DAILY_AD_LIMIT
            }?:return null
        }
        val tr=textNode?.let(::bounds)
        val target=textNode?.let{n->generateSequence(n){it.parent}.take(4).firstOrNull{
            val r=bounds(it)
            it.isVisibleToUser&&it.isEnabled&&it.isClickable&&it.windowId==id&&
                it.packageName?.toString()==StartupPolicy.ANA&&tr!=null&&r.contains(tr)&&
                r.height()<=tr.height()*4&&r.width()<=hr.width()*(if(control==Control.WATCH)8 else 4)&&clean(r)
        }?:return null}
        if((tr!=null&&!clean(tr))||!actionLive(checkStores)||ui.root()?.windowId!=id||ui.currentPackage()!=StartupPolicy.ANA||
            AutoAccessibilityService.foregroundActivity!=MaxBoostDialogPolicy.ACTIVITY)return null
        return Native(page,target,target?.let(::bounds))
    }
    override fun read():Frame?=native()?.frame
    fun canWatch(expected:Frame):Boolean=native(Control.WATCH)?.frame==expected

    fun reserve(expected:Frame,adRun:String,before:Int):AdAttempt?{
        val held=owner?:return null
        var result:AdAttempt?=null
        CheckinRuntime.ownership.action(held,SystemClock.elapsedRealtime(),false){
            val first=native(Control.WATCH)?:return@action
            if(first.frame!=expected||before!=expected.count)return@action
            result=OfficialAdStore.reserve(svc,date,adRun,before){
                val fresh=native(Control.WATCH,checkStores=false)
                fresh!=null&&fresh.frame==first.frame&&fresh.geometry==first.geometry
            }
        }
        return result
    }

    fun commitPassive(expected:Frame,adRun:String,original:AdAttempt?):Boolean{
        val held=owner?:return false
        val n=expected.count?:return false
        var saved=false
        CheckinRuntime.ownership.action(held,SystemClock.elapsedRealtime(),false){
            if(read()!=expected)return@action
            saved=OfficialAdStore.commitPassiveOfficial(svc,date,adRun,original,n){
                native(checkStores=false)?.frame==expected
            }
        }
        return saved
    }

    override fun send(expected:Frame,control:Control):Boolean{
        val held=owner?:return false
        var sent=false
        CheckinRuntime.ownership.action(held,SystemClock.elapsedRealtime(),false){
            val first=native(control)?:return@action
            if(first.frame!=expected)return@action
            // Ownership -> existing stop lock. The final resolver reads only native surface and current scope;
            // no application ledger/storage guard is taken from inside ReliableLedger.
            sent=ui.clickSemanticSent {
                val fresh=native(control,checkStores=false)?:return@clickSemanticSent null
                fresh.target?.takeIf{fresh.frame==first.frame&&fresh.geometry==first.geometry}
            }
        }
        return sent
    }
    override suspend fun waitForPage(){delay(500)}
}
