package com.anapocket.auto

import android.view.accessibility.AccessibilityNodeInfo

/** Observes the current native page only. An older saved challenge is not used to identify this card. */
internal object LiveCurrentBoostOffer {
    private const val PKG=StartupPolicy.ANA
    data class Frame(val offer:CurrentOfficialResume.Offer,val control:AccessibilityNodeInfo?,val safety:Long,val activity:String)
    /** Direct native control and its real text child, shared with the historically matched protected route. */
    internal fun nativeControl(nodes:List<AccessibilityNodeInfo>,ui:Ui):AccessibilityNodeInfo? =
        NativeResumeEpisode.selectNativeBoostControl(nodes,{it.viewIdResourceName},{ui.label(it)},
            {it.isEnabled&&it.isClickable&&it.actionList.any{a->a.id==AccessibilityNodeInfo.ACTION_CLICK}},
            {control,text->text.isEnabled&&text.parent==control})

    /** The focused pane alone can be anonymous. Never coalesce a lower unrelated title with these IDs. */
    internal fun attributedCard(scope:CurrentOfficialResume.Scope,visible:CurrentOfficialResume.Card?,
        prior:CurrentOfficialResume.Card?,official:OfficialChallengeIdentity?,
        availableCurrentOpen:CurrentOfficialResume.Card?=null):CurrentOfficialResume.Card? {
        if(visible!=null){
            val exact=visible.copy(mission=official?.missionId,participant=official?.participationId)
            return exact.takeIf{it.validFor(scope)&&(prior==null||prior.isSame(it))}
        }
        val causal=prior?:availableCurrentOpen?:return null
        if(causal.mission==null||official==null||official.missionId!=causal.mission||official.participationId==null||
            causal.participant?.let{it!=official.participationId}==true)return null
        return causal.copy(participant=official.participationId).takeIf{it.validFor(scope)}
    }

    suspend fun read(svc:AutoAccessibilityService,ui:Ui,scope:CurrentOfficialResume.Scope,live:()->Boolean,
        currentContinuity:(Int)->Boolean,previous:CurrentOfficialResume.Card?=null,
        availableCurrentOpen:CurrentOfficialResume.Card?=null):Frame?{
        if(!scope.valid()||!live())return null
        ui.refreshCache()
        val window=FocusedOwnedWindow.window(svc,PKG)?:return null
        val generation=DetailEvents.generation()
        val activity=AutoAccessibilityService.foregroundActivity
        val safety=AccountSafetyStore.changeSerial
        fun current()=live()&&currentContinuity(window)&&generation==DetailEvents.generation()&&
            activity==AutoAccessibilityService.foregroundActivity&&safety==AccountSafetyStore.changeSerial&&
            FocusedOwnedWindow.window(svc,PKG)==window
        if(!current()||!MaxBoostDialogPolicy.nativeHost(activity)||AdSdkWindows.contains(activity))return null
        val nodes=ui.foregroundNodes().filter{it.windowId==window&&it.isVisibleToUser&&
            it.packageName?.toString()==PKG&&NativeDailyRewardHandoff.nativeViewClass(it.className)}
        val ls=nodes.map{ui.label(it)}
        val ids=nodes.mapNotNull{it.viewIdResourceName}.toSet()
        fun text(id:String)=nodes.singleOrNull{it.viewIdResourceName=="$PKG:id/$id"}?.let{ui.label(it).trim()}
        if(AdSignals.limit(ls)||AdSignals.error(ls)||MaxBoostDialogPolicy.RESUME_COPY in ls||
            "android:id/message" in ids||nodes.any{it.isEditable})return null
        val max=MaxBoostDialogPolicy.nativeShape(PKG,activity,true,ids,ls)
        val directTitle=text("text_name")
        val directDate=ReserveDay.detailDate(text("text_date"),ls,scope.target)&&
            ChallengeDetailReceipt.attendedOn(text("text_attended"),scope.target)
        val visible=if(directTitle!=null&&directDate){
            val card=Cards.fromTodayTitle(directTitle)?:return null
            CurrentOfficialResume.Card(scope.target,card.cat,directTitle,card.meters?:return null)
        }else null
        // The binding parser cross-checks actual active ANA fragments, not a background view or a prior ledger.
        val official=ui.officialChallengeIdentity()
        if(!current()||directTitle!=null&&previous!=null&&!Cards.sameListTitle(directTitle,previous.title))return null
        val actual=attributedCard(scope,visible,previous,official,availableCurrentOpen)?:return null
        val latest=Prefs.loadBlocking(svc)
        if(!latest.catOn(actual.cat)||actual.meters>latest.kmOf(actual.cat)*1000||!actual.validFor(scope))return null
        val count=if(max)5 else ChallengeSignals.nextBoost(listOf(text("title_count")?:return null))?.minus(1)?:return null
        val points=text("current_point")?.trim()?.removeSuffix("pt")?.replace(",","")?.toIntOrNull()?:return null
        val steps=ChallengeSignals.increments(nodes.filter{it.viewIdResourceName=="$PKG:id/point"}.map{ui.label(it)})
        if(steps.size!=5||points<=0)return null
        val control=if(max)null else nativeControl(nodes,ui)
        if(!max&&control==null)return null
        if(!current()||official?.boostCount?.let{it!=count}==true)return null
        val offer=CurrentOfficialResume.Offer(window,generation,actual,count,points,steps,control!=null,max,true)
        return Frame(offer,control,safety,activity).takeIf{offer.valid(scope)&&current()}
    }
}
