package com.anapocket.auto

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.Region
import android.os.Build
import android.os.SystemClock
import android.os.PowerManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.CancellationException

/** Reads only existing accessibility surfaces. Logs only an enum reason; no app names, content, window ids or screenshots. */
internal object FixedHomeProbe {
    private fun rect(w:AccessibilityWindowInfo,r:Rect):Boolean?=try{
        if(Build.VERSION.SDK_INT>=30){val z=Region();w.getRegionInScreen(z);if(z.isEmpty)false else z.op(r,Region.Op.INTERSECT)}
        else{val z=Rect();w.getBoundsInScreen(z);if(z.isEmpty)null else Rect.intersects(z,r)}
    }catch(e:RuntimeException){null}
    internal fun area(w:AccessibilityWindowInfo,r:Rect):FixedHomeGate.Why?{
        val kind=when(w.type){AccessibilityWindowInfo.TYPE_APPLICATION->FixedHomeGate.Layer.APP
            AccessibilityWindowInfo.TYPE_SYSTEM->FixedHomeGate.Layer.SYSTEM;AccessibilityWindowInfo.TYPE_INPUT_METHOD->FixedHomeGate.Layer.IME
            AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY->FixedHomeGate.Layer.A11Y;else->FixedHomeGate.Layer.OTHER}
        val overlap=rect(w,r)
        val visible=if(overlap==false)null else w.root?.isVisibleToUser
        return FixedHomeGate.obstruction(kind,w.isActive||w.isFocused,true,overlap,visible)
    }
    fun observe(s:AutoAccessibilityService):FixedHomeGate.Result=try{read(s)}
        catch(e:CancellationException){throw e}catch(e:Exception){FixedHomeGate.Result(FixedHomeGate.Why.PROBE_API_UNAVAILABLE)}
    /** No binder, database, settings load or window traversal in the last test before the system launch. */
    fun edge(s:AutoAccessibilityService,r:FixedHomeGate.Result):FixedHomeGate.Why?{
        val k=r.key?:return FixedHomeGate.Why.CHANGED
        val original=if(k.legacy)AutoAccessibilityService.foregroundStamp==Triple(k.component,k.pkg,k.window)
            else s.nativeHomeEvents.stampFor(k.window)==(k.component to k.epoch)
        return FixedHomeGate.finalEdge(r.edge,s.fixedEventSeq.get(),SystemClock.elapsedRealtime(),original&&AutoAccessibilityService.instance===s)
    }
    private fun read(s:AutoAccessibilityService):FixedHomeGate.Result {
        fun no(x:FixedHomeGate.Why)=FixedHomeGate.Result(x)
        if(AutoAccessibilityService.instance!==s)return no(FixedHomeGate.Why.OWNER_LOST)
        val pm=s.getSystemService(Context.POWER_SERVICE) as PowerManager
        val km=s.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        FixedHomeGate.screen(pm.isInteractive,km.isKeyguardLocked,km.isDeviceSecure||km.isKeyguardSecure)?.let{return no(it)}
        val home=s.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
            ?:return no(FixedHomeGate.Why.DEFAULT_HOME_UNKNOWN)
        val component=home.name.let{if(it.startsWith("."))home.packageName+it else it}
        val root=s.rootInActiveWindow?:return no(FixedHomeGate.Why.ROOT_MISSING)
        val id=root.windowId;val pkg=root.packageName?.toString()?:return no(FixedHomeGate.Why.ROOT_MISSING)
        val legacy=pkg!="com.miui.home"
        fun source():Pair<String,Long>?=if(!legacy)s.nativeHomeEvents.stampFor(id) else
            AutoAccessibilityService.foregroundStamp.takeIf{it==Triple(component,pkg,id)}?.let{component to s.fixedEventSeq.get()}
        val event=source()
        fun result(ids:Set<String> = emptySet(),exclusive:Boolean=true,obs:FixedHomeGate.Why?=null)=FixedHomeGate.classify(
            FixedHomeGate.Facts(id,pkg,home.packageName,component,event?.first,event?.second?:-1,ids,exclusive,obs,legacy))
        if(pkg!=home.packageName)return result()
        val wins=s.windows;val w=wins.singleOrNull{it.id==id&&it.isActive&&it.isFocused&&it.type==AccessibilityWindowInfo.TYPE_APPLICATION}
            ?:return no(FixedHomeGate.Why.FOCUS_NOT_UNIQUE)
        if(wins.any{it.id!=id&&(it.isFocused||it.isActive)})return no(FixedHomeGate.Why.FOCUS_NOT_UNIQUE)
        if(wins.any{it.id!=id&&it.type==AccessibilityWindowInfo.TYPE_INPUT_METHOD})return no(FixedHomeGate.Why.INPUT_METHOD)
        if(wins.any{it.id!=id&&it.type==AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY})return no(FixedHomeGate.Why.ACCESSIBILITY_OVERLAY)
        if(event==null||event.first!=component)return result()
        val seq=s.fixedEventSeq.get();if(!root.refresh())return no(FixedHomeGate.Why.TREE_REFRESH_FAILED)
        val ids=hashSetOf<String>();val spaces=mutableListOf<Rect>()
        val scan=object:FixedHomeTreeScan.Node<AccessibilityNodeInfo>{
            override fun ownWindow(n:AccessibilityNodeInfo)=n.windowId==id
            override fun visible(n:AccessibilityNodeInfo)=n.isVisibleToUser
            override fun ownPackage(n:AccessibilityNodeInfo)=n.packageName?.toString()==pkg
            override fun editable(n:AccessibilityNodeInfo)=n.isEditable
            override fun inspectIdAndBounds(n:AccessibilityNodeInfo){
                n.viewIdResourceName?.let{rid->ids+=rid;if(rid==pkg+":id/workspace"){val r=Rect();n.getBoundsInScreen(r);if(!r.isEmpty)spaces+=r}}
            }
            override fun size(n:AccessibilityNodeInfo)=n.childCount
            override fun child(n:AccessibilityNodeInfo,i:Int)=n.getChild(i)
        }
        FixedHomeTreeScan.walk(root,scan)?.let{return no(it)}
        val shape=result(ids);if(shape.key==null)return shape
        val workspace=spaces.singleOrNull()?:return no(FixedHomeGate.Why.WORKSPACE_MISSING)
        fun clear(v:List<AccessibilityWindowInfo>):FixedHomeGate.Why?{
            val active=v.singleOrNull{it.id==id&&it.isActive&&it.isFocused&&it.type==AccessibilityWindowInfo.TYPE_APPLICATION}
                ?:return FixedHomeGate.Why.FOCUS_NOT_UNIQUE
            for(x in v.filter{it.id!=id}){
                if(x.type==AccessibilityWindowInfo.TYPE_INPUT_METHOD)return FixedHomeGate.Why.INPUT_METHOD
                if(x.type==AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY)return FixedHomeGate.Why.ACCESSIBILITY_OVERLAY
                if(x.isActive||x.isFocused)return FixedHomeGate.Why.FOCUS_NOT_UNIQUE
                if(x.layer>=active.layer)area(x,workspace)?.let{return it}
            }
            return null
        }
        clear(wins)?.let{return no(it)};clear(s.windows)?.let{return no(it)}
        val at=SystemClock.elapsedRealtime()
        val r=s.rootInActiveWindow
        if(r?.windowId!=id||r.packageName?.toString()!=pkg||!pm.isInteractive||km.isKeyguardLocked)return no(FixedHomeGate.Why.CHANGED)
        val witnessed=shape.copy(edge=FixedHomeGate.Edge(seq,at))
        edge(s,witnessed)?.let{return no(it)}
        return witnessed
    }
}
