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
        if(k.widget!=null&&(k.widgetSystem==null||s.nativeHomeEvents.systemContradiction(k.window)))return FixedHomeGate.Why.CHANGED
        val original=if(k.system!=null)!s.nativeHomeEvents.systemContradiction(k.window)&&s.nativeHomeEvents.stampFor(k.window)==null
            else if(k.legacy)AutoAccessibilityService.foregroundStamp==Triple(k.component,k.pkg,k.window)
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
        fun result(ids:Set<String> = emptySet(),exclusive:Boolean=true,obs:FixedHomeGate.Why?=null,
            sys:StaticHomeSystem.Sample?=null,epoch:Long=-1)=FixedHomeGate.classify(
            FixedHomeGate.Facts(id,pkg,home.packageName,component,event?.first,event?.second?:epoch,ids,exclusive,obs,legacy,sys?.proof))
        if(pkg!=home.packageName)return result()
        val wins=s.windows;val w=wins.singleOrNull{it.id==id&&it.isActive&&it.isFocused&&it.type==AccessibilityWindowInfo.TYPE_APPLICATION}
            ?:return no(FixedHomeGate.Why.FOCUS_NOT_UNIQUE)
        if(wins.any{it.id!=id&&(it.isFocused||it.isActive)})return no(FixedHomeGate.Why.FOCUS_NOT_UNIQUE)
        if(wins.any{it.id!=id&&it.type==AccessibilityWindowInfo.TYPE_INPUT_METHOD})return no(FixedHomeGate.Why.INPUT_METHOD)
        if(wins.any{it.id!=id&&it.type==AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY})return no(FixedHomeGate.Why.ACCESSIBILITY_OVERLAY)
        if(event!=null&&event.first!=component)return result()
        val static=event==null
        if(static&&(legacy||pkg!="com.miui.home"||component!="com.miui.home.launcher.Launcher"))return result()
        if(static&&s.nativeHomeEvents.systemContradiction(id))return no(FixedHomeGate.Why.STATIC_HOME_EVENT_CONFLICT)
        val seq=s.fixedEventSeq.get();val openedAt=SystemClock.elapsedRealtime()
        fun defaultWindows():Boolean{
            val all=s.windowsOnAllDisplays
            if(all.size()!=1||all.keyAt(0)!=android.view.Display.DEFAULT_DISPLAY)return false
            val active=all.valueAt(0).filter{it.isActive||it.isFocused}
            return active.size==1&&active[0].id==id&&active[0].isActive&&active[0].isFocused&&active[0].type==AccessibilityWindowInfo.TYPE_APPLICATION
        }
        if(static&&!defaultWindows())return no(FixedHomeGate.Why.STATIC_HOME_SOURCE_UNVERIFIED)
        if(!root.refresh())return no(FixedHomeGate.Why.TREE_REFRESH_FAILED)
        val ids=hashSetOf<String>();val spaces=mutableListOf<Rect>();var visibleHosts=0;var focusedNode=false
        val scan=object:FixedHomeTreeScan.Node<AccessibilityNodeInfo>{
            override fun ownWindow(n:AccessibilityNodeInfo)=n.windowId==id
            override fun visible(n:AccessibilityNodeInfo)=n.isVisibleToUser
            override fun ownPackage(n:AccessibilityNodeInfo)=n.packageName?.toString()==pkg
            override fun editable(n:AccessibilityNodeInfo)=n.isEditable
            override fun inspectIdAndBounds(n:AccessibilityNodeInfo){
                if(n.className?.toString()=="android.appwidget.AppWidgetHostView")visibleHosts++
                if(n.isFocused||n.isAccessibilityFocused)focusedNode=true
                n.viewIdResourceName?.let{rid->ids+=rid;if(rid==pkg+":id/workspace"){val r=Rect();n.getBoundsInScreen(r);if(!r.isEmpty)spaces+=r}}
            }
            override fun size(n:AccessibilityNodeInfo)=n.childCount
            override fun child(n:AccessibilityNodeInfo,i:Int)=n.getChild(i)
        }
        val foreign:((AccessibilityNodeInfo,List<AccessibilityNodeInfo>)->Unit)?=
            if(pkg=="com.miui.home"&&home.packageName==pkg&&component=="com.miui.home.launcher.Launcher")
                {node,parents->FixedHomeForeignNote.note(s,node,parents,id)} else null
        var hosted:HostedWorkspaceView.Shape?=null
        val certify:((AccessibilityNodeInfo,List<AccessibilityNodeInfo>)->FixedHomeGate.Why?)?=if(foreign==null)null else { node,parents->
            if(hosted!=null)FixedHomeGate.Why.WIDGET_SECOND_BRANCH
            else{
                val h=HostedWorkspaceView.inspect(node,parents,id,HostedWorkspaceView.native)
                if(h.shape!=null){hosted=h.shape;null}
                else FixedHomeGate.Why.valueOf("WIDGET_"+h.why.name)
            }
        }
        FixedHomeTreeScan.walk(root,scan,certify,foreign)?.let{return no(it)}
        HostedWorkspaceView.scene(hosted!=null,visibleHosts,focusedNode)?.let{return no(it)}
        // No package-only fallback. Reject drawer/recents/folder and missing workspace before starting any system dump.
        if(static&&ids.any{it.contains("recents",true)||it.contains("overview",true)||it.contains("folder_content",true)||it.contains("all_apps",true)})return no(FixedHomeGate.Why.RECENTS_FOLDER_OR_DRAWER)
        if(!static){val original=result(ids);if(original.key==null)return original}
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
        val mustUseSystem=static||hosted!=null
        if(hosted!=null&&(!defaultWindows()||s.nativeHomeEvents.systemContradiction(id)))return no(FixedHomeGate.Why.STATIC_HOME_SOURCE_UNVERIFIED)
        val verdict=if(mustUseSystem)StaticHomeSystem.read(s,pkg,component) else null
        val sys=verdict?.sample
        if(verdict!=null&&sys==null)return no(verdict.reason)
        if(mustUseSystem&&(!defaultWindows()||s.fixedEventSeq.get()!=seq||s.nativeHomeEvents.systemContradiction(id)))return no(FixedHomeGate.Why.CHANGED)
        if(mustUseSystem)clear(s.windows)?.let{return no(it)}
        val shape=result(ids,sys=if(static)sys else null,epoch=seq);if(shape.key==null)return shape
        if(hosted!=null&&(sys==null||workspace!=Rect(hosted!!.workspace.l,hosted!!.workspace.t,hosted!!.workspace.r,hosted!!.workspace.b)))
            return no(FixedHomeGate.Why.WIDGET_GEOMETRY_UNPROVEN)
        val at=if(hosted!=null)openedAt else sys?.since?:SystemClock.elapsedRealtime()
        val r=s.rootInActiveWindow
        if(r?.windowId!=id||r.packageName?.toString()!=pkg||!pm.isInteractive||km.isKeyguardLocked)return no(FixedHomeGate.Why.CHANGED)
        val bound=FixedHomeGate.bindHosted(shape,hosted,sys?.proof);if(bound.key==null)return bound
        val witnessed=bound.copy(edge=FixedHomeGate.Edge(seq,at))
        edge(s,witnessed)?.let{return no(it)}
        return witnessed
    }
}
