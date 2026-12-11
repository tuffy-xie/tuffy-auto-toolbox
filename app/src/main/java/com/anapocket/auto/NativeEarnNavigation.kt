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
        val leaf=ui.activeNodes(pkg=pkg,foregroundOnly=true).singleOrNull{
            it.isVisibleToUser&&it.isEnabled&&it.windowId==window&&it.childCount==0&&ui.label(it).trim()==label
        }?:return null
        var x=leaf
        repeat(3){
            if(x.windowId!=window||x.packageName?.toString()!=pkg)return null
            val parent=x.parent?:return null
            if(x.isEnabled&&x.isVisibleToUser&&x.className?.toString()=="android.view.View"&&text(x)==setOf(label)&&related(label,text(parent))){
                val action=x.actionList.any{it.id==AccessibilityNodeInfo.ACTION_CLICK}
                if(!selectedRole)return x.takeIf{actionable(x.isClickable,action,x.isSelected)}
                if(label !in earnTabs)return null
                val peerNodes=(0 until parent.childCount).mapNotNull{parent.getChild(it)}.filter{it.isVisibleToUser&&
                    it.isEnabled&&it.windowId==window&&it.packageName?.toString()==pkg&&it.className?.toString()=="android.view.View"}
                val roles=peerNodes.mapNotNull{node->text(node).singleOrNull()?.takeIf{it in earnTabs}?.let{it to node}}
                if(roles.size!=earnTabs.size||roles.map{it.first}.toSet()!=earnTabs||roles.singleOrNull{it.first==label}?.second!=x)return null
                val nonActionable=roles.filter{(_,n)->!n.isClickable&&n.actionList.none{it.id==AccessibilityNodeInfo.ACTION_CLICK}}
                val unique=nonActionable.singleOrNull()?.second==x&&roles.filter{it.second!=x}.all{(_,n)->
                    actionable(n.isClickable,n.actionList.any{it.id==AccessibilityNodeInfo.ACTION_CLICK},n.isSelected)}
                return x.takeIf{verifiedSelected(x.isClickable,action,x.isSelected,unique)&&nonActionable.singleOrNull()?.second==x}
            }
            x=parent
        }
        return null
    }
}
