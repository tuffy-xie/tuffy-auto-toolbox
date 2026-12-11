package com.anapocket.auto

import android.view.accessibility.AccessibilityNodeInfo

/** Native observation only. A displayed count is neither a refresh nor a per-viewing receipt. */
internal object NativeDailySurface {
    private const val PKG=StartupPolicy.ANA
    private const val PAGER=PKG+":id/collecting_view_pager"
    private const val CAPTION="今日の視聴済み回数"
    private val competing=setOf("android:id/message","android:id/button1",PKG+":id/title_count",PKG+":id/design_bottom_sheet")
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
    fun read(svc:AutoAccessibilityService,ui:Ui,live:()->Boolean):Sample? {
        if(!live())return null
        val generation=DetailEvents.generation();val risk=AccountSafetyStore.changeSerial
        val w=FocusedOwnedWindow.window(svc,PKG)?:return null
        fun current()=live()&&DetailEvents.generation()==generation&&AccountSafetyStore.changeSerial==risk&&
            AutoAccessibilityService.foregroundStamp==Triple(VisibleDailyCounter.HOME,PKG,w)&&
            AutoAccessibilityService.foregroundActivity==VisibleDailyCounter.HOME&&FocusedOwnedWindow.window(svc,PKG)==w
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
            labels+=VisibleDailyCounter.Label(ui.label(n).trim(),n.className?.toString().orEmpty(),n.isClickable,parent)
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
