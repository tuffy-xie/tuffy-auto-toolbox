package com.anapocket.auto

import android.graphics.Rect
import android.graphics.Region
import android.view.Display
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo

/** A window title, screen percentage or package alone cannot establish a system bar.
 * Keep this proof local to one read of the windows of today's native ANA host. */
internal object NativeSystemBars {
    data class Box(val left:Int,val top:Int,val right:Int,val bottom:Int)
    enum class Kind { STATUS, NAVIGATION }
    enum class Block { SCOPE, NOT_SYSTEM, NOT_SYSTEM_UI, NO_METRICS, NOT_BAR, DUPLICATE, TARGET_OVERLAP, CHANGED }
    data class Frame(val screen:Box,val top:Int,val bottom:Int) {
        private fun valid()=screen.left==0&&screen.top==0&&screen.right>0&&screen.bottom>0&&
            top in 0..screen.bottom/8&&bottom in 0..screen.bottom/8
        fun identify(region:Box):Kind? {
            val h=screen.bottom
            if(!valid())return null
            return when {
                top>0&&region==screen.copy(bottom=top)->Kind.STATUS
                bottom>0&&region==screen.copy(top=h-bottom)->Kind.NAVIGATION
                else->null
            }
        }
        fun contains(target:Box)=valid()&&target.left>=0&&target.top>=top&&target.right<=screen.right&&
            target.bottom<=screen.bottom-bottom&&target.left<target.right&&target.top<target.bottom
    }
    class Proof(private val frame:Frame,private val target:Box?) {
        private val seen=mutableSetOf<Kind>()
        fun check(region:Box,owner:String?,visible:Boolean,rectangular:Boolean):Block? {
            if(owner!="com.android.systemui"||!visible)return Block.NOT_SYSTEM_UI
            if(!rectangular)return Block.NOT_BAR
            val kind=frame.identify(region)?:return Block.NOT_BAR
            if(!seen.add(kind))return Block.DUPLICATE
            if(target!=null&&!frame.contains(target))return Block.TARGET_OVERLAP
            return null
        }
    }

    private fun Rect.box()=Box(left,top,right,bottom)
    private fun readFrame(svc:AutoAccessibilityService,bounds:Rect?=null):Frame? {
        val metrics=svc.getSystemService(WindowManager::class.java)?.currentWindowMetrics?:return null
        if(bounds!=null&&metrics.bounds!=bounds)return null
        val insets=metrics.windowInsets
        if(insets.isVisible(WindowInsets.Type.ime()))return null
        val status=insets.getInsets(WindowInsets.Type.statusBars())
        val nav=insets.getInsets(WindowInsets.Type.navigationBars())
        if(status.left!=0||status.bottom!=0||status.right!=0||nav.left!=0||nav.top!=0||nav.right!=0)return null
        if(status.top>0&&status!=insets.getInsetsIgnoringVisibility(WindowInsets.Type.statusBars()))return null
        if(nav.bottom>0&&nav!=insets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()))return null
        return Frame(metrics.bounds.box(),status.top,nav.bottom)
    }

    fun scope(run:String,day:String?,today:String,reserving:Boolean,event:ForegroundActivityEvent?,window:Int)=
        run.startsWith("RT")&&day==today&&!reserving&&window>=0&&
            event?.stamp()==Triple(MaxBoostDialogPolicy.ACTIVITY,StartupPolicy.ANA,window)

    // Reads may ignore a proved edge bar. Physical taps in the same host still have to miss it.
    fun safeTap(svc:AutoAccessibilityService,x:Int,y:Int):Boolean {
        val run=AutoAccessibilityService.currentRunId
        if(!run.startsWith("RT")||ReserveDay.active!=null||
            AutoAccessibilityService.foregroundActivity!=MaxBoostDialogPolicy.ACTIVITY)return true
        val event=svc.activityEvent
        return try {
            readFrame(svc)?.contains(Box(x,y,x+1,y+1))==true&&event!=null&&svc.activityEvent==event&&
                AutoAccessibilityService.instance===svc&&AutoAccessibilityService.currentRunId==run&&
                !AutoAccessibilityService.stopRequested&&event.component==MaxBoostDialogPolicy.ACTIVITY&&event.pkg==StartupPolicy.ANA
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(_:RuntimeException){false}
    }

    fun systemLayer(type:Int,active:Boolean,focused:Boolean,layer:Int,appLayer:Int,display:Int,appDisplay:Int)=
        type==AccessibilityWindowInfo.TYPE_SYSTEM&&!active&&!focused&&layer>appLayer&&
            display==Display.DEFAULT_DISPLAY&&display==appDisplay

    class Sample(private val svc:AutoAccessibilityService,private val focus:AccessibilityWindowInfo,
                 private val bounds:Rect,private val target:Rect?) {
        private val event=svc.activityEvent
        private val run=AutoAccessibilityService.currentRunId
        private var proof:Proof?=null
        fun live()=scope(run,AutoAccessibilityService.activeRoutineDay(),TokyoDate.of(),ReserveDay.active!=null,event,focus.id)&&
            svc.activityEvent==event&&AutoAccessibilityService.instance===svc&&
            AutoAccessibilityService.currentRunId==run&&
            !AutoAccessibilityService.stopRequested
        fun check(w:AccessibilityWindowInfo):Block? {
            if(!live())return Block.SCOPE
            if(!systemLayer(w.type,w.isActive,w.isFocused,w.layer,focus.layer,w.displayId,focus.displayId))return Block.NOT_SYSTEM
            val root=w.root?:return Block.NOT_SYSTEM_UI
            if(root.windowId!=w.id)return Block.NOT_SYSTEM_UI
            val region=Region().also(w::getRegionInScreen)
            val p=proof?:Proof(readFrame(svc,bounds)?:return Block.NO_METRICS,target?.box()).also{proof=it}
            return p.check(region.bounds.box(),root.packageName?.toString(),root.isVisibleToUser,region.isRect)
        }
    }
}
