package com.anapocket.auto

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.atomic.AtomicReference

/** Observation of the first *already rejected* visible foreign node. Never an authority.
 * No additional tree read, raw package/class/id, label, text, description, absolute bounds, screenshot or hash is exported. */
internal object FixedHomeForeignNote {
    enum class Pkg { EMPTY, ANDROID, SYSTEM_UI, OTHER }
    enum class Role { EDIT, WEB, STANDARD_HOST, CONTAINER, TEXT, IMAGE, OTHER }
    enum class Area { UNKNOWN, DISJOINT, INSIDE, INTERSECTS }
    data class Box(val l:Int,val t:Int,val r:Int,val b:Int){fun valid()=l<r&&t<b}
    fun area(n:Box?,p:Box?):Area=when{
        n==null||p==null||!n.valid()||!p.valid()->Area.UNKNOWN
        n.r<=p.l||n.l>=p.r||n.b<=p.t||n.t>=p.b->Area.DISJOINT
        p.l<=n.l&&p.t<=n.t&&p.r>=n.r&&p.b>=n.b->Area.INSIDE
        else->Area.INTERSECTS
    }
    fun bucket(pkg:String?)=when(pkg){null,""->Pkg.EMPTY;"android"->Pkg.ANDROID;"com.android.systemui"->Pkg.SYSTEM_UI;else->Pkg.OTHER}
    fun role(cls:String?)=when(cls){
        "android.widget.EditText"->Role.EDIT;"android.webkit.WebView"->Role.WEB
        "android.appwidget.AppWidgetHostView"->Role.STANDARD_HOST
        "android.view.ViewGroup","android.widget.FrameLayout","android.widget.LinearLayout","android.widget.RelativeLayout"->Role.CONTAINER
        "android.widget.TextView"->Role.TEXT;"android.widget.ImageView"->Role.IMAGE;else->Role.OTHER
    }
    class Once {
        private val last=AtomicReference("")
        fun reserve(run:String):Boolean{
            if(!UnifiedSweepFacts.id(run,"FX")&&!UnifiedSweepFacts.id(run,"TM"))return false
            val old=last.get();return old!=run&&last.compareAndSet(old,run)
        }
    }
    private val once=Once()
    private fun box(n:AccessibilityNodeInfo?):Box?=n?.let{val r=Rect();it.getBoundsInScreen(r);Box(r.left,r.top,r.right,r.bottom)}
    fun note(s:AutoAccessibilityService,n:AccessibilityNodeInfo,parents:List<AccessibilityNodeInfo>,window:Int){
        val run=AutoAccessibilityService.currentRunId
        if(AutoAccessibilityService.instance!==s||AutoAccessibilityService.stopRequested||n.windowId!=window||
            parents.isEmpty()||!once.reserve(run))return
        val before=s.fixedEventSeq.get()
        // Only references already on the walker's stack. Do not open the foreign subtree or issue a second traversal.
        val ws=parents.lastOrNull{it.packageName?.toString()=="com.miui.home"&&it.viewIdResourceName=="com.miui.home:id/workspace"}
        val host=parents.any{it.packageName?.toString()=="com.miui.home"&&role(it.className?.toString())==Role.STANDARD_HOST}
        val b=box(n)
        val message="pkg="+bucket(n.packageName?.toString())+" role="+role(n.className?.toString())+
            " under_workspace="+(ws!=null)+" standard_host_ancestor="+host+" parent="+role(parents.last().className?.toString())+
            " parent_area="+area(b,box(parents.last()))+" workspace_area="+area(b,box(ws))+" has_children="+(n.childCount>0)+
            " click="+n.isClickable+" long_click="+n.isLongClickable+" focusable="+n.isFocusable+
            " focused="+n.isFocused+" a11y_focused="+n.isAccessibilityFocused+" editable="+n.isEditable+
            " scroll="+n.isScrollable+" checkable="+n.isCheckable
        if(s.fixedEventSeq.get()==before&&AutoAccessibilityService.instance===s&&AutoAccessibilityService.currentRunId==run&&!AutoAccessibilityService.stopRequested)
            Logger.i("FIXED_HOME","run="+run+" phase=first_foreign_rejected same_window=true "+message)
    }
}
