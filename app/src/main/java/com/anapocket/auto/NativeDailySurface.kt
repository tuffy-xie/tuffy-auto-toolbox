package com.anapocket.auto

import android.view.accessibility.AccessibilityNodeInfo

/** Native observation only. A displayed count is neither a refresh nor a per-viewing receipt. */
internal object NativeDailySurface {
    private const val PKG=StartupPolicy.ANA
    private const val PAGER=PKG+":id/collecting_view_pager"
    private const val CAPTION="今日の視聴済み回数"
    private val COUNT=Regex("^(?:[0-9]|1[0-9]|2[0-5])/25$")
    internal fun nativeChallengePane(copy:List<String>,ids:Set<String>)=
        ids.containsAll(setOf(PKG+":id/challenge_view_pager",PKG+":id/list"))&&
            setOf("チャレンジ","参加可能","参加中","履歴").all{it in copy}&&
            copy.none{it.startsWith(CAPTION)||COUNT.matches(it)}&&
            !AdSignals.receipt(copy)&&!AdSignals.error(copy)&&copy.none{it==ReserveHandover.RESUME_MESSAGE}
    private val competing=setOf("android:id/message","android:id/button1",PKG+":id/title_count",PKG+":id/design_bottom_sheet")
    internal fun <T:Any> challengeListStructure(nodes:List<T>,id:(T)->String?,parent:(T)->T?,owned:(T)->Boolean):Boolean{
        fun one(role:String)=nodes.singleOrNull{id(it)==PKG+":id/"+role&&owned(it)}
        val list=one("list")?:return false
        val pager=one("challenge_view_pager")?:return false
        val nav=one("challenge_tab_compose_view")?:return false
        val group=parent(pager)?:return false
        if(!owned(group)||parent(nav)!=group)return false
        var current=parent(list)
        repeat(12){
            val n=current?:return false
            if(!owned(n))return false
            if(n==pager)return true
            current=parent(n)
        }
        return false
    }
    data class Sample(val window:Int,val value:Int,val generation:Long,val safety:Long)
    internal fun authenticPane(inPager:Boolean,sameCaptionAndCount:Boolean,sdk:Boolean,otherModal:Boolean)=
        inPager&&sameCaptionAndCount&&!sdk&&!otherModal
    internal fun parse(labels:List<VisibleDailyCounter.Label>,ids:List<String?>,editable:Boolean):Int?{
        if(labels.size!=ids.size)return null
        val visible=labels.map{it.text}
        val nonNullIds=ids.filterNotNull().toSet()
        if(editable||AdSignals.receipt(visible)||AdSignals.error(visible)||
            AccountRiskPolicy.detect(RiskFrame(PKG,false,visible,nonNullIds,editable))!=null)return null
        val value=VisibleDailyCounter.parse(labels)?:return null
        val pager=ids.indices.singleOrNull{ids[it]==PAGER}?:return null
        val pane=labels.single{it.text==VisibleDailyCounter.TITLE}.parent?:return null
        val caption=labels.singleOrNull{it.text.startsWith(CAPTION)&&it.type==VisibleDailyCounter.TEXT&&!it.clickable}?:return null
        var walk:Int?=pane
        var inPager=false
        repeat(20){val i=walk?:return@repeat;if(i==pager)inPager=true;walk=labels.getOrNull(i)?.parent}
        val sdk=nonNullIds.any{it.startsWith(PKG+":id/mbridge_")||it.startsWith(PKG+":id/ia_")||
            it.startsWith(PKG+":id/tt_")||it=="app-interstitial-slot"}
        val modal=nonNullIds.any{it in competing}
        return value.takeIf{authenticPane(inPager,caption.parent==pane,sdk,modal)}
    }
    /** Unverified copy is a reason to retain the scene, never a receipt or a click target. */
    fun unverifiedReceiptCopy(svc:AutoAccessibilityService,ui:Ui):Boolean {
        val window=FocusedOwnedWindow.window(svc,PKG)?:return false
        val stamp=AutoAccessibilityService.foregroundStamp
        val (cls,seenPkg,seenWindow)=stamp
        if(seenPkg==PKG&&seenWindow==window&&AdSdkWindows.contains(cls))return false
        val gen=DetailEvents.generation()
        val nodes=ui.activeNodes(pkg=PKG,foregroundOnly=true).filter{it.windowId==window&&it.isVisibleToUser&&it.packageName?.toString()==PKG}
        val ids=nodes.filter{it.viewIdResourceName?.startsWith(PKG+":id/")==true}
            .groupBy({it.viewIdResourceName.orEmpty().substringAfterLast('/')},{ui.label(it)})
        return AdSignals.receipt(nodes.map{ui.label(it)})&&!RewardClaimPolicy.knownRewardAck(ids)&&gen==DetailEvents.generation()&&
            AutoAccessibilityService.foregroundStamp==stamp&&FocusedOwnedWindow.window(svc,PKG)==window
    }
    internal fun sameOfficialHome(window:Int,stamp:Triple<String,String,Int>,activity:String,focused:()->Int?):Boolean =
        stamp==Triple(VisibleDailyCounter.HOME,PKG,window)&&activity==VisibleDailyCounter.HOME&&focused()==window
    fun read(svc:AutoAccessibilityService,ui:Ui,live:()->Boolean):Sample? {
        if(!live())return null
        ui.refreshCache()
        val generation=DetailEvents.generation();val risk=AccountSafetyStore.changeSerial
        val w=FocusedOwnedWindow.window(svc,PKG)?:return null
        fun current()=live()&&DetailEvents.generation()==generation&&AccountSafetyStore.changeSerial==risk&&
            sameOfficialHome(w,AutoAccessibilityService.foregroundStamp,AutoAccessibilityService.foregroundActivity){
                FocusedOwnedWindow.window(svc,PKG)
            }
        if(!current())return null
        val root=svc.rootInActiveWindow?:return null
        if(root.windowId!=w||root.packageName?.toString()!=PKG||!root.refresh())return null
        val labels=mutableListOf<VisibleDailyCounter.Label>()
        val ids=mutableListOf<String?>();var editable=false;var total=0
        fun visit(n:AccessibilityNodeInfo,parent:Int?,depth:Int):Boolean {
            if(++total>2000||depth>40)return false
            if(!n.isVisibleToUser)return true
            if(n.windowId!=w||n.packageName?.toString()!=PKG)return false
            val index=labels.size
            val copy=ui.label(n).trim()
            if((copy==VisibleDailyCounter.TITLE||copy.startsWith(CAPTION)||COUNT.matches(copy))&&
                (!n.refresh()||!n.isVisibleToUser||n.windowId!=w||n.packageName?.toString()!=PKG||ui.label(n).trim()!=copy))return false
            labels+=VisibleDailyCounter.Label(copy,n.className?.toString().orEmpty(),n.isClickable,parent)
            ids+=n.viewIdResourceName
            editable=editable||n.isEditable
            for(i in 0 until n.childCount){
                val child=n.getChild(i)?:return false
                if(!visit(child,index,depth+1))return false
            }
            return true
        }
        if(!visit(root,null,0))return null
        val value=parse(labels,ids,editable)?:return null
        return Sample(w,value,generation,risk).takeIf{current()}
    }
}
