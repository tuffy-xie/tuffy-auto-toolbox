package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test
class FixedHomeTreeScanTest {
    private class N(val window:Boolean=true,val visible:Boolean=true,val own:Boolean=true,val edit:Boolean=false,val kids:List<N?> = emptyList())
    private val p=object:FixedHomeTreeScan.Node<N>{
        override fun ownWindow(n:N)=n.window;override fun visible(n:N)=n.visible
        override fun ownPackage(n:N)=n.own;override fun editable(n:N)=n.edit
        override fun inspectIdAndBounds(n:N){}
        override fun size(n:N)=n.kids.size;override fun child(n:N,i:Int)=n.kids[i]
    }
    @Test fun nonNeutralIncompleteAndWrongWindowNeverBecomeComplete(){
        fun why(n:N)=FixedHomeTreeScan.walk(n,p)
        assertNull(why(N(kids=listOf(N(),N(visible=false,own=false,edit=true)))))
        assertEquals(FixedHomeGate.Why.TREE_CHILD_MISSING,why(N(kids=listOf(N(),null))))
        assertEquals(FixedHomeGate.Why.TREE_FOREIGN_VISIBLE,why(N(kids=listOf(N(own=false)))))
        assertEquals(FixedHomeGate.Why.TREE_EDITABLE_VISIBLE,why(N(kids=listOf(N(edit=true)))))
        assertEquals(FixedHomeGate.Why.TREE_WINDOW_CHANGED,why(N(kids=listOf(N(window=false,visible=false)))))
    }
    @Test fun limitsAreSeparateAndRemainFailClosed(){
        var n=N();repeat(46){n=N(kids=listOf(n))}
        assertEquals(FixedHomeGate.Why.TREE_DEPTH_LIMIT,FixedHomeTreeScan.walk(n,p))
        assertEquals(FixedHomeGate.Why.TREE_NODE_LIMIT,FixedHomeTreeScan.walk(N(kids=List(1600){N()}),p))
    }
}
