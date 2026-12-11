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

    data class NativeLayer(val id:Int,val display:Int,val level:Int,val application:Boolean,val owner:String,
        val active:Boolean,val focused:Boolean,val floating:Boolean)
    internal fun lowerNativeDetail(top:NativeLayer,all:List<NativeLayer>):Int? {
        if(!top.active||!top.focused||!top.application||top.floating||top.owner!=PKG||top.display!=0||
            all.count{it.id==top.id}!=1||all.any{it.id!=top.id&&(it.active||it.focused||it.level>top.level)})return null
        // Multiple ANA lower windows are ambiguous, even if one has familiar words. Pair only a single exact lower
        // native application; its unique verified bottom sheet is then reconciled with current active fragments.
        return all.filter{it.id!=top.id&&it.display==top.display&&it.level<top.level&&it.application&&
            it.owner==PKG&&!it.floating}.singleOrNull()?.id
    }
    private data class NativeDetail(val title:String,val deadline:String,val attended:String,val window:Int,val all:List<String>)
    private fun pairedDetail(svc:AutoAccessibilityService,ui:Ui,upper:Int):NativeDetail? {
        if(android.os.Build.VERSION.SDK_INT<30)return null
        val windows=svc.windows.toList()
        val layers=windows.map{w->NativeLayer(w.id,w.displayId,w.layer,w.type==android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION,
            w.root?.packageName?.toString().orEmpty(),w.isActive,w.isFocused,w.isInPictureInPictureMode)}
        val top=layers.singleOrNull{it.id==upper}?:return null
        val lower=lowerNativeDetail(top,layers)?:return null
        val base=windows.singleOrNull{it.id==lower}?.root?:return null
        if(!base.refresh()||base.packageName?.toString()!=PKG)return null
        fun one(root:AccessibilityNodeInfo,id:String)=root.findAccessibilityNodeInfosByViewId("$PKG:id/"+id).singleOrNull{
            it.windowId==lower&&it.packageName?.toString()==PKG&&it.isVisibleToUser&&
                NativeDailyRewardHandoff.nativeViewClass(it.className)
        }
        val sheet=one(base,"design_bottom_sheet")?:return null
        // A root behind an SDK must never be inspected. An ANA sheet that Android reports as not visible is not evidence.
        if(one(sheet,"close")==null||base.findAccessibilityNodeInfosByViewId("android:id/message").any{it.isVisibleToUser})return null
        val title=one(sheet,"text_name")?.let(ui::label)?:return null
        val ends=one(sheet,"text_date")?.let(ui::label)?:return null
        val joined=one(sheet,"text_attended")?.let(ui::label)?:return null
        val copy=ArrayList<String>()
        fun visit(n:AccessibilityNodeInfo?,depth:Int) {
            if(n==null||depth>10||copy.size>=120||n.windowId!=lower||!n.isVisibleToUser)return
            copy.add(ui.label(n))
            for(i in 0 until n.childCount)visit(n.getChild(i),depth+1)
        }
        visit(sheet,0)
        if(copy.size>=120)return null
        return NativeDetail(title,ends,joined,lower,copy)
    }

    suspend fun read(svc:AutoAccessibilityService,ui:Ui,scope:CurrentOfficialResume.Scope,live:()->Boolean,
        currentContinuity:(Int)->Boolean,previous:CurrentOfficialResume.Card?=null):Frame?{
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
        val companion=if(directTitle==null||!directDate)pairedDetail(svc,ui,window)?.takeIf{
            ReserveDay.detailDate(it.deadline,it.all,scope.target)&&ChallengeDetailReceipt.attendedOn(it.attended,scope.target)
        }else null
        val title=if(directDate&&directTitle!=null)directTitle else companion?.title
        val dateValid=directDate||companion!=null
        // ANA sometimes covers the verified card with its own progress/MAX fragment. In that case current,
        // positively equal live fragment IDs can carry the already measured card (never a historical lookup).
        val official=ui.officialChallengeIdentity()
        val actual=if(title!=null&&dateValid){
            if(companion!=null&&(official?.participationId==null||official.boostCount==null||
                pairedDetail(svc,ui,window)!=companion))return null
            val card=Cards.fromTodayTitle(title)?:return null
            val meters=card.meters?:return null
            CurrentOfficialResume.Card(scope.target,card.cat,title,meters,official?.missionId,official?.participationId)
        }else{
            val prior=previous?:return null
            if(title!=null&&!Cards.sameListTitle(title,prior.title)||prior.mission==null||
                official==null||official.missionId!=prior.mission||official.participationId==null||
                prior.participant?.let{it!=official.participationId}==true)return null
            prior.copy(participant=official.participationId)
        }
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
