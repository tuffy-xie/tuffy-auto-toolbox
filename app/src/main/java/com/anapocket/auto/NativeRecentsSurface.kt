package com.anapocket.auto

import android.view.accessibility.AccessibilityNodeInfo

/** One reader of the genuine system task switcher. Neither search, restore, remove nor launch is authorized here. */
internal object NativeRecentsSurface {
    const val LAUNCHER="com.miui.home"
    private const val CONTAINER="com.miui.home:id/recents_view"
    data class Frame(val window:Int,val container:AccessibilityNodeInfo,val observed:List<AccessibilityNodeInfo>) {
        fun contains(n:AccessibilityNodeInfo):Boolean {
            var parent=n.parent
            repeat(14){
                val p=parent?:return false
                if(p.windowId!=window||p.packageName?.toString()!=LAUNCHER)return false
                if(p==container)return true
                parent=p.parent
            }
            return false
        }
    }
    /** Direct native task roles on this actual ScrollView, including disabled or clipped peers.
     * Null means incomplete/unrecognised; this is not Android's global task inventory. */
    fun nativeCardLabels(frame:Frame):List<String>? = readTaskRoles(frame.container,
        {it.childCount},{node,i->node.getChild(i)},{it.className?.toString()},{it.viewIdResourceName},
        {it.contentDescription?.toString()},{parent,c->c.windowId==frame.window&&c.packageName?.toString()==LAUNCHER&&c.parent==parent})
    internal fun <N:Any> readTaskRoles(container:N,childCount:(N)->Int,child:(N,Int)->N?,classOf:(N)->String?,
        idOf:(N)->String?,description:(N)->String?,isRealChild:(N,N)->Boolean):List<String>? {
        fun children(parent:N,budget:Int):List<N>? {
            val n=childCount(parent)
            if(n !in 0..budget)return null
            val out=(0 until n).map{i->child(parent,i)?:return null}
            return out.takeIf{childCount(parent)==n&&it.all{c->isRealChild(parent,c)}}
        }
        if(idOf(container)!="$LAUNCHER:id/recents_view")return null
        val scroll=children(container,12)?.singleOrNull{classOf(it)=="android.widget.ScrollView"}?:return null
        val roles=children(scroll,64)?:return null
        return roles.map{card->
            if(classOf(card)!="android.widget.FrameLayout")return null
            val elements=children(card,12)?:return null
            if(elements.count{idOf(it)=="$LAUNCHER:id/task_view_thumbnail"}!=1||
                elements.count{idOf(it)=="$LAUNCHER:id/task_view_header"}!=1)return null
            val label=description(card)?.trim().orEmpty()
            if(label.indexOfFirst{it==','||it=='，'}<=0)return null
            label
        }
    }
    fun sameObservedRemoval(before:List<String>?,after:List<String>?,isOriginal:(String)->Boolean):Boolean =
        before!=null&&after!=null&&before.count(isOriginal)==1&&after.none(isOriginal)&&
            after.isNotEmpty()&&before.filterNot(isOriginal).sorted()==after.sorted()
    fun current(svc:AutoAccessibilityService,ui:Ui):Frame? {
        val w=FocusedOwnedWindow.window(svc,LAUNCHER)?:return null
        val nodes=ui.activeNodes(pkg=LAUNCHER,foregroundOnly=true)
            .filter{it.windowId==w&&it.isVisibleToUser&&it.packageName?.toString()==LAUNCHER}
        val frame=nodes.singleOrNull{it.viewIdResourceName==CONTAINER}?:return null
        return Frame(w,frame,nodes).takeIf{FocusedOwnedWindow.window(svc,LAUNCHER)==w}
    }
}
