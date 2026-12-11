package com.anapocket.auto

import android.view.accessibility.AccessibilityNodeInfo

/** Reads a real ANA native navigation role; picking it does not grant a lease or authorization. */
internal object NativeEarnNavigation {
    private val earnTabs=setOf("チャレンジ","歩数","広告視聴","レシート","アンケート","ボーナス")
    internal fun related(label:String,siblings:Set<String>)=when(label){
        "ためる"->"ホーム" in siblings&&"ためる" in siblings
        in earnTabs->siblings.containsAll(earnTabs)
        "参加可能"->siblings.containsAll(setOf("参加可能","参加中","履歴"))
        else->false
    }
    internal fun actionable(clickable:Boolean,action:Boolean,selected:Boolean)=clickable&&action&&!selected
    internal fun verifiedSelected(clickable:Boolean,hasAction:Boolean,selected:Boolean,uniqueNonActionableRole:Boolean)=
        !clickable&&!hasAction&&(selected||uniqueNonActionableRole)

    /** Collapse icon + text accessibility leaves only when they name the exact same valid control. */
    internal fun <T:Any> soleControl(leaves:List<T>,parent:(T)->T?,matches:(T)->Boolean):T? =
        leaves.mapNotNull { leaf ->
            var current:T?=leaf
            var match:T?=null
            repeat(3){
                val n=current?:return@repeat
                if(matches(n)){match=n;current=null}
                else current=parent(n)
            }
            match
        }.distinct().singleOrNull()

    fun read(ui:Ui,window:Int,label:String):AccessibilityNodeInfo?=capture(ui,window,label,selectedRole=false)
    fun selected(ui:Ui,window:Int,label:String):Boolean=capture(ui,window,label,selectedRole=true)!=null
    private fun capture(ui:Ui,window:Int,label:String,selectedRole:Boolean):AccessibilityNodeInfo? {
        val pkg=StartupPolicy.ANA
        fun text(n:AccessibilityNodeInfo):Set<String>{
            val out=mutableSetOf<String>();var count=0
            fun visit(x:AccessibilityNodeInfo,depth:Int):Boolean{
                if(depth>4||++count>64||x.windowId!=window||x.packageName?.toString()!=pkg)return false
                if(!x.isVisibleToUser)return true
                ui.label(x).trim().takeIf{it.isNotEmpty()}?.let(out::add)
                for(i in 0 until x.childCount)if(!visit(x.getChild(i)?:return false,depth+1))return false
                return true
            }
            return if(visit(n,0))out else emptySet()
        }
        fun same(n:AccessibilityNodeInfo)=n.windowId==window&&n.packageName?.toString()==pkg&&n.isVisibleToUser&&n.isEnabled
        fun navView(n:AccessibilityNodeInfo):Boolean {
            var parent=n.parent
            repeat(8){
                val p=parent?:return false
                if(!same(p))return false
                if(p.viewIdResourceName==pkg+":id/nav_view")return true
                parent=p.parent
            }
            return false
        }
        val leaves=ui.activeNodes(pkg=pkg,foregroundOnly=true).filter{
            same(it)&&it.childCount==0&&ui.label(it).trim()==label
        }
        val x=soleControl(leaves,{n->n.parent?.takeIf(::same)}){n->
            same(n)&&n.className?.toString()=="android.view.View"&&text(n)==setOf(label)&&
                n.parent?.takeIf(::same)?.let{related(label,text(it))}==true&&(label!="ためる"||navView(n))&&
                (!selectedRole&&actionable(n.isClickable,n.actionList.any{it.id==AccessibilityNodeInfo.ACTION_CLICK},n.isSelected)||
                    selectedRole&&!n.isClickable&&n.actionList.none{it.id==AccessibilityNodeInfo.ACTION_CLICK})
        }?:return null
        if(!selectedRole)return x
        if(label !in earnTabs)return null
        val parent=x.parent?:return null
        val peerNodes=(0 until parent.childCount).mapNotNull{parent.getChild(it)}.filter{same(it)&&it.className?.toString()=="android.view.View"}
        val roles=peerNodes.mapNotNull{node->text(node).singleOrNull()?.takeIf{it in earnTabs}?.let{it to node}}
        if(roles.size!=earnTabs.size||roles.map{it.first}.toSet()!=earnTabs||roles.singleOrNull{it.first==label}?.second!=x)return null
        val nonActionable=roles.filter{(_,n)->!n.isClickable&&n.actionList.none{it.id==AccessibilityNodeInfo.ACTION_CLICK}}
        val unique=nonActionable.singleOrNull()?.second==x&&roles.filter{it.second!=x}.all{(_,n)->
            actionable(n.isClickable,n.actionList.any{it.id==AccessibilityNodeInfo.ACTION_CLICK},n.isSelected)}
        return x.takeIf{verifiedSelected(x.isClickable,x.actionList.any{a->a.id==AccessibilityNodeInfo.ACTION_CLICK},x.isSelected,unique)&&
            nonActionable.singleOrNull()?.second==x}
    }
}
