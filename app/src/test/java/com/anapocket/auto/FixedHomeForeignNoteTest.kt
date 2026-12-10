package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test

class FixedHomeForeignNoteTest {
    @Test fun firstRejectedPathOnlyNoForeignDescendantsOrSubsequentNodesVisited(){
        data class V(val id:String,val foreign:Boolean=false,val children:List<V> = emptyList())
        val root=V("home",children=listOf(V("workspace",children=listOf(V("foreign",true,listOf(V("never"))))),V("later")))
        val ids=mutableListOf<String>();val notices=mutableListOf<String>()
        val p=object:FixedHomeTreeScan.Node<V>{
            override fun ownWindow(n:V)=true;override fun visible(n:V)=true;override fun ownPackage(n:V)=!n.foreign
            override fun editable(n:V)=false;override fun inspectIdAndBounds(n:V){ids+=n.id}
            override fun size(n:V)=n.children.size;override fun child(n:V,i:Int)=n.children[i]
        }
        val refusal=FixedHomeGate.Why.TREE_FOREIGN_VISIBLE
        assertEquals(refusal,FixedHomeTreeScan.walk(root,p){n,parents->notices+=(parents.map{it.id}+n.id).joinToString("/")})
        assertEquals(listOf("home/workspace/foreign"),notices);assertEquals(listOf("home","workspace"),ids)
        assertEquals(refusal,FixedHomeTreeScan.walk(root,p){_,_->throw IllegalStateException("diagnostic failed")})
        assertEquals(refusal,FixedHomeTreeScan.walk(root,p))
    }
    @Test fun outputOnlyUsesClosedCategoriesNeverEmitsArbitraryServiceOrClassNames(){
        assertEquals(FixedHomeForeignNote.Pkg.EMPTY,FixedHomeForeignNote.bucket(null))
        assertEquals(FixedHomeForeignNote.Pkg.SYSTEM_UI,FixedHomeForeignNote.bucket("com.android.systemui"))
        assertEquals(FixedHomeForeignNote.Pkg.OTHER,FixedHomeForeignNote.bucket("arbitrary.private.value"))
        assertEquals(FixedHomeForeignNote.Role.OTHER,FixedHomeForeignNote.role("something.AppWidgetHostView"))
        assertEquals(FixedHomeForeignNote.Role.STANDARD_HOST,FixedHomeForeignNote.role("android.appwidget.AppWidgetHostView"))
    }
    @Test fun areaIsCoarseAndUnknownWhenTheWorkspaceWasNotOnTheVisitedPath(){
        val p=FixedHomeForeignNote.Box(0,0,10,10)
        assertEquals(FixedHomeForeignNote.Area.UNKNOWN,FixedHomeForeignNote.area(p,null))
        assertEquals(FixedHomeForeignNote.Area.INSIDE,FixedHomeForeignNote.area(p,p))
        assertEquals(FixedHomeForeignNote.Area.INTERSECTS,FixedHomeForeignNote.area(p,p.copy(l=9,r=11)))
        assertEquals(FixedHomeForeignNote.Area.DISJOINT,FixedHomeForeignNote.area(p,p.copy(l=10,r=12)))
    }
    @Test fun oneCoarseNotePerRealRunAndNeverForUnrelatedOwnership(){
        val r=FixedHomeForeignNote.Once();val u="11111111-1111-4111-8111-111111111111"
        assertFalse(r.reserve("invalid"));assertFalse(r.reserve("CH"+u));assertTrue(r.reserve("FX"+u))
        assertFalse(r.reserve("FX"+u));assertTrue(r.reserve("TM"+u));assertFalse(r.reserve("TM"+u))
    }
}
