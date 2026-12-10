package com.anapocket.auto

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo as A

/** Bounded inventory of a single passive RemoteViews island. This is NOT a HOME authority.
 * Caller must separately prove current HOME with both OS services and the complete normal launcher surface on every frame.
 * No content/description/widget IDs are read or retained. The provider name and shape live only within one launch decision. */
internal object HostedWorkspaceView {
    enum class Why{OK,SCOPE_UNKNOWN,ANCESTOR_UNPROVEN,ANCESTOR_INTERACTIVE,HOST_INTERACTIVE,GEOMETRY_UNPROVEN,SOURCE_CHANGED,
        CHILD_INTERACTIVE,UNKNOWN_ACTION,CLASS_UNPROVEN,TREE_INCOMPLETE,OVER_BUDGET}
    data class B(val l:Int,val t:Int,val r:Int,val b:Int){
        fun encloses(x:B)=right()&&x.right()&&l<=x.l&&t<=x.t&&r>=x.r&&b>=x.b
        private fun right()=l<r&&t<b
    }
    data class N(val window:Int,val pkg:String?,val cls:String?,val box:B,val visible:Boolean,val active:Boolean,
        val interactive:Boolean,val actions:List<Int>,val children:Int,val workspace:Boolean=false)
    data class Part(val cls:String,val box:B,val children:Int,val actions:List<Int>)
    data class Shape(val source:String,val window:Int,val workspace:B,val host:B,val anchorPath:List<Pair<String,B>>,val parts:List<Part>)
    data class Seen(val why:Why,val shape:Shape?=null)
    interface Nodes<T>{fun facts(n:T):N;fun child(n:T,i:Int):T?}
    private const val home="com.miui.home"
    private const val hostClass="android.appwidget.AppWidgetHostView"
    private val containers=setOf("android.view.ViewGroup","android.widget.FrameLayout","android.widget.LinearLayout","android.widget.RelativeLayout")
    private val leaves=setOf("android.widget.TextView","android.widget.ImageView")
    // Merely making a semantic item visible to assistive technology is not a business action. Any other standard or OEM action rejects.
    private val passiveActions=setOf(A.ACTION_ACCESSIBILITY_FOCUS,A.ACTION_CLEAR_ACCESSIBILITY_FOCUS)
    fun <T:Any> inspect(root:T,parents:List<T>,window:Int,port:Nodes<T>):Seen{
        fun err(w:Why)=Seen(w)
        if(parents.size !in 3..45)return err(Why.ANCESTOR_UNPROVEN)
        val chain=parents.map{port.facts(it)}
        if(chain.any{it.pkg!=home||it.window!=window||!it.visible||it.active||it.cls.isNullOrBlank()||
                it.cls.contains("WebView",true)||it.cls.contains("SurfaceView",true)||it.cls.contains("TextureView",true)||
                it.cls.contains("EditText",true)})return err(Why.ANCESTOR_UNPROVEN)
        val wi=chain.indices.singleOrNull{chain[it].workspace}?:return err(Why.ANCESTOR_UNPROVEN)
        if(wi>=chain.lastIndex||chain.indices.filter{chain[it].cls==hostClass}!=listOf(chain.lastIndex))return err(Why.ANCESTOR_UNPROVEN)
        // The launcher workspace itself may page between screens. Strictly BELOW it, no wrapper may intercept
         // an input or advertise an unexplained action on behalf of a seemingly inert descendant.
         if(chain.subList(wi+1,chain.lastIndex).any{it.interactive||it.actions.any{a->a !in passiveActions}})
             return err(Why.ANCESTOR_INTERACTIVE)
         val host=chain.last();if(host.children!=1||port.child(parents.last(),0)!=root)return err(Why.ANCESTOR_UNPROVEN)
        if(host.interactive||host.actions.any{it !in passiveActions})return err(Why.HOST_INTERACTIVE)
        if(chain.zipWithNext().any{(p,c)->!p.box.encloses(c.box)}||!chain[wi].box.encloses(host.box))return err(Why.GEOMETRY_UNPROVEN)
        val top=port.facts(root);val provider=top.pkg
        if(provider.isNullOrBlank()||provider in setOf(home,"android","com.android.systemui")||top.window!=window)return err(Why.SCOPE_UNKNOWN)
        if(top.cls !in containers||top.children<=0)return err(Why.CLASS_UNPROVEN)
        val parts=mutableListOf<Part>()
        fun walk(node:T,depth:Int,parent:B):Why{
            if(parts.size>=32||depth>5)return Why.OVER_BUDGET
            val f=port.facts(node)
            if(f.window!=window||f.pkg!=provider)return Why.SOURCE_CHANGED
            if(!f.visible)return Why.TREE_INCOMPLETE
            if(!parent.encloses(f.box)||!host.box.encloses(f.box))return Why.GEOMETRY_UNPROVEN
            if(f.active||f.interactive)return Why.CHILD_INTERACTIVE
            if(f.actions.any{it !in passiveActions})return Why.UNKNOWN_ACTION
            if(f.children !in 0..8)return Why.OVER_BUDGET
            val cls=f.cls?:return Why.CLASS_UNPROVEN
            if(if(f.children==0)cls !in leaves else cls !in containers)return Why.CLASS_UNPROVEN
            parts+=Part(cls,f.box,f.children,f.actions.sorted())
            for(i in 0 until f.children){val child=port.child(node,i)?:return Why.TREE_INCOMPLETE
                val result=walk(child,depth+1,f.box);if(result!=Why.OK)return result}
            return Why.OK
        }
        val result=walk(root,0,host.box)
        return if(result==Why.OK)Seen(Why.OK,Shape(provider,window,chain[wi].box,host.box,chain.map{it.cls!! to it.box},parts.toList())) else err(result)
    }
    fun scene(hosted:Boolean,visibleHosts:Int,focusedElsewhere:Boolean):FixedHomeGate.Why?=when{
         !hosted->null
         visibleHosts!=1->FixedHomeGate.Why.WIDGET_SECOND_BRANCH
         focusedElsewhere->FixedHomeGate.Why.WIDGET_ANCESTOR_INTERACTIVE
         else->null
     }
     val native=object:Nodes<A>{
        override fun facts(n:A):N{
            val r=Rect();n.getBoundsInScreen(r)
            val active=n.isFocused||n.isAccessibilityFocused||n.isEditable||n.isPassword
            val interaction=n.isClickable||n.isLongClickable||n.isFocusable||n.isScrollable||n.isCheckable||n.isChecked||
                n.isContextClickable||n.isScreenReaderFocusable||n.isDismissable||n.isSelected||n.canOpenPopup()||n.collectionInfo!=null||n.collectionItemInfo!=null||n.rangeInfo!=null||
                n.movementGranularities!=0||n.inputType!=0
            return N(n.windowId,n.packageName?.toString(),n.className?.toString(),B(r.left,r.top,r.right,r.bottom),
                n.isVisibleToUser,active,interaction,n.actionList.let{if(it.size>16)listOf(Int.MIN_VALUE) else it.map{a->a.id}},n.childCount,n.packageName?.toString()==home&&n.viewIdResourceName=="com.miui.home:id/workspace")
        }
        override fun child(n:A,i:Int)=n.getChild(i)
    }
}
