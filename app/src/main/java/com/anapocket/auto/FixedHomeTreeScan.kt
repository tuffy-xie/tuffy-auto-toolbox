package com.anapocket.auto

/** Enumerated native-tree failures only. No node text, ids, package names, account, or bounds are logged. */
internal object FixedHomeTreeScan {
    interface Node<N> {
        fun ownWindow(n:N):Boolean
        fun visible(n:N):Boolean
        fun ownPackage(n:N):Boolean
        fun editable(n:N):Boolean
        fun inspectIdAndBounds(n:N)
        fun size(n:N):Int
        fun child(n:N,i:Int):N?
    }
    fun <N:Any> walk(root:N,p:Node<N>,verifiedForeign:((N,List<N>)->FixedHomeGate.Why?)?=null,onForeign:((N,List<N>)->Unit)?=null):FixedHomeGate.Why?{
        var count=0;val path=if(onForeign!=null||verifiedForeign!=null)mutableListOf<N>() else null
        fun scan(n:N,depth:Int):FixedHomeGate.Why?{
            if(++count>1600)return FixedHomeGate.Why.TREE_NODE_LIMIT
            if(depth>45)return FixedHomeGate.Why.TREE_DEPTH_LIMIT
            if(!p.ownWindow(n))return FixedHomeGate.Why.TREE_WINDOW_CHANGED
            if(!p.visible(n))return null
            if(!p.ownPackage(n)){
                var rejection=FixedHomeGate.Why.TREE_FOREIGN_VISIBLE
                if(verifiedForeign!=null&&path!=null){
                    try{
                        val why=verifiedForeign(n,path)
                        if(why==null)return null // The independent bounded checker read EVERY child. No IDs from it enter HOME facts.
                        rejection=why
                    }catch(_:RuntimeException){rejection=FixedHomeGate.Why.WIDGET_TREE_INCOMPLETE}
                }
                if(onForeign!=null&&path!=null)try{onForeign(n,path)}catch(_:RuntimeException){/* observation can never release a rejected node */}
                return rejection
            }
            if(p.editable(n))return FixedHomeGate.Why.TREE_EDITABLE_VISIBLE
            p.inspectIdAndBounds(n)
            path?.add(n)
            for(i in 0 until p.size(n)){
                val child=p.child(n,i)?:return FixedHomeGate.Why.TREE_CHILD_MISSING
                scan(child,depth+1)?.let{return it}
            }
            path?.removeAt(path.lastIndex)
            return null
        }
        return scan(root,0)
    }
}
