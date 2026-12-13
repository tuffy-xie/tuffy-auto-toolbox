package com.anapocket.auto

import android.graphics.Rect
import android.view.accessibility.AccessibilityWindowInfo

/** Actual focused application surface, not a cached or background root. */
internal object FocusedOwnedWindow {
    enum class Failure {
        NO_ROOT, OTHER_ROOT, ROOT_NOT_VISIBLE, EMPTY_ROOT_BOUNDS, FOCUS_WINDOW_NOT_OWNED, NON_UNIQUE_FOCUS_MATCH,
        OTHER_ACTIVE_WINDOW, INPUT_METHOD, ACCESSIBILITY_OVERLAY, HIGH_APPLICATION_WINDOW, SYSTEM_OVERLAP,
        OVERLAP_UNKNOWN, OTHER_HIGH_WINDOW, OWNED_DIFFERENT_WINDOW
    }
    internal fun obstructionFailure(why:FixedHomeGate.Why):Failure=when(why){
        FixedHomeGate.Why.OTHER_APP_ABOVE->Failure.HIGH_APPLICATION_WINDOW
        FixedHomeGate.Why.SYSTEM_BLOCKS_WORKSPACE->Failure.SYSTEM_OVERLAP
        FixedHomeGate.Why.OVERLAP_UNKNOWN->Failure.OVERLAP_UNKNOWN
        FixedHomeGate.Why.FOCUS_NOT_UNIQUE->Failure.OTHER_ACTIVE_WINDOW
        FixedHomeGate.Why.INPUT_METHOD->Failure.INPUT_METHOD
        FixedHomeGate.Why.ACCESSIBILITY_OVERLAY->Failure.ACCESSIBILITY_OVERLAY
        else->Failure.OTHER_HIGH_WINDOW
    }

    fun window(svc:AutoAccessibilityService,pkg:String,onReject:((Failure)->Unit)?=null):Int? =
        inspect(svc,pkg,null,null,onReject)

    fun cardWindow(svc:AutoAccessibilityService,pkg:String,target:Rect?,
                   blocked:(NativeSystemBars.Block)->Unit,onReject:(Failure)->Unit):Int? =
        inspect(svc,pkg,target,blocked,onReject)

    fun panelFocus(svc:AutoAccessibilityService,initialRt:Boolean):OrdinaryPanelSettlement.Focus {
        var why:Failure?=null
        var gap=false
        val id=inspect(svc,StartupPolicy.ANA,null,null,{why=it},if(initialRt){{gap=true}}else null)
        return OrdinaryPanelSettlement.Focus(id,why,gap)
    }

    private fun inspect(svc:AutoAccessibilityService,pkg:String,target:Rect?,
                        blocked:((NativeSystemBars.Block)->Unit)?,onReject:((Failure)->Unit)?,
                        passiveGap:(()->Unit)?=null):Int? {
        fun no(reason:Failure):Int? {onReject?.invoke(reason);return null}
        val root=svc.rootInActiveWindow?:return no(Failure.NO_ROOT)
        if(root.packageName?.toString()!=pkg)return no(Failure.OTHER_ROOT)
        if(!root.isVisibleToUser)return no(Failure.ROOT_NOT_VISIBLE)
        val bounds=Rect();root.getBoundsInScreen(bounds)
        if(bounds.isEmpty)return no(Failure.EMPTY_ROOT_BOUNDS)
        val id=root.windowId
        val windows=svc.windows
        var matched=0
        val focus=windows.singleOrNull{w->
            (w.id==id&&w.isFocused&&w.isActive&&w.type==AccessibilityWindowInfo.TYPE_APPLICATION).also{if(it)matched++}
        }?:return no(if(matched>1)Failure.NON_UNIQUE_FOCUS_MATCH else Failure.FOCUS_WINDOW_NOT_OWNED)
        var bars:NativeSystemBars.Sample?=null
        var covered=false
        for(w in windows){
            if(w.id==id)continue
            if(w.isFocused||w.isActive)return no(Failure.OTHER_ACTIVE_WINDOW)
            if(w.type==AccessibilityWindowInfo.TYPE_INPUT_METHOD)return no(Failure.INPUT_METHOD)
            if(w.type==AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY)return no(Failure.ACCESSIBILITY_OVERLAY)
            if(w.layer>=focus.layer){
                val why=FixedHomeProbe.area(w,bounds)
                if(why==FixedHomeGate.Why.SYSTEM_BLOCKS_WORKSPACE&&pkg==StartupPolicy.ANA){
                    val reason=try {
                        val sample=bars?:NativeSystemBars.Sample(svc,focus,bounds,target).also{bars=it}
                        sample.check(w)
                    }catch(e:kotlinx.coroutines.CancellationException){throw e}
                    catch(_:RuntimeException){NativeSystemBars.Block.NO_METRICS}
                    if(reason==null)continue
                    // SYSTEM_BLOCKS_WORKSPACE also includes OTHER. Do not infer the owner from the reason.
                    if(passiveGap!=null&&NativeSystemBars.systemLayer(w.type,w.isActive,w.isFocused,w.layer,
                            focus.layer,w.displayId,focus.displayId)&&w.root?.let{
                            it.windowId==w.id&&it.isVisibleToUser&&it.packageName?.toString()=="com.android.systemui"
                        }==true){
                        covered=true
                        continue // Check all other layers for a hard rejection before reporting this gap.
                    }
                    blocked?.invoke(reason)
                }
                if(why!=null)return no(obstructionFailure(why))
            }
        }
        if(covered){passiveGap?.invoke();return no(Failure.SYSTEM_OVERLAP)}
        if(bars?.live()==false){blocked?.invoke(NativeSystemBars.Block.CHANGED);return no(Failure.OWNED_DIFFERENT_WINDOW)}
        return id
    }
}
