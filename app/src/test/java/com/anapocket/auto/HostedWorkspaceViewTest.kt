package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking

class HostedWorkspaceViewTest {
    private val box=HostedWorkspaceView.B(10,10,70,70)
    private val big=HostedWorkspaceView.B(0,0,100,100)
    private val home="com.miui.home";private val source="synthetic.provider";private val container="android.widget.FrameLayout"
    private fun f(pkg:String=source,cls:String=container,b:HostedWorkspaceView.B=box,k:Int=0)=
        HostedWorkspaceView.N(7,pkg,cls,b,true,false,false,emptyList(),k)
    private data class V(val f:HostedWorkspaceView.N,val ks:List<V?> = emptyList())
    private val n=object:HostedWorkspaceView.Nodes<V>{
        override fun facts(n:V)=n.f;override fun child(n:V,i:Int)=n.ks.getOrNull(i)
    }
    private val leaf=V(f(cls="android.widget.TextView"))
    private fun island(vararg ks:V?)=V(f(k=ks.size),ks.toList())
    private fun chain(root:V):List<V>{
        val host=V(f(home,"android.appwidget.AppWidgetHostView",k=1),listOf(root))
        val workspace=V(f(home,b=big,k=1).copy(workspace=true),listOf(host))
        return listOf(V(f(home,b=big,k=1),listOf(workspace)),workspace,host)
    }
    private fun seen(node:V)=HostedWorkspaceView.inspect(node,chain(node),7,n)
    @Test fun observedContainerAloneIsNotEnoughPositiveRequiresEveryDescendantAndDirectSingleHost(){
        val v=island(leaf);assertEquals(HostedWorkspaceView.Why.OK,seen(v).why);assertEquals(2,seen(v).shape!!.parts.size)
        assertEquals(HostedWorkspaceView.Why.TREE_INCOMPLETE,seen(island(null)).why)
        val p=chain(v).toMutableList();p[2]=p[2].copy(f=p[2].f.copy(children=2),ks=listOf(v,leaf))
        assertEquals(HostedWorkspaceView.Why.ANCESTOR_UNPROVEN,HostedWorkspaceView.inspect(v,p,7,n).why)
        val h=chain(v).toMutableList();h[2]=h[2].copy(f=h[2].f.copy(interactive=true))
        assertEquals(HostedWorkspaceView.Why.HOST_INTERACTIVE,HostedWorkspaceView.inspect(v,h,7,n).why)
    }
    @Test fun refusesDescendantClickFocusEditUnknownActionsSourceWindowClassAndBounds(){
        val cases=listOf(leaf.f.copy(interactive=true) to HostedWorkspaceView.Why.CHILD_INTERACTIVE,
            leaf.f.copy(active=true) to HostedWorkspaceView.Why.CHILD_INTERACTIVE,
            leaf.f.copy(actions=listOf(16)) to HostedWorkspaceView.Why.UNKNOWN_ACTION,
            leaf.f.copy(actions=listOf(1234567)) to HostedWorkspaceView.Why.UNKNOWN_ACTION,
            leaf.f.copy(actions=listOf(16908342)) to HostedWorkspaceView.Why.UNKNOWN_ACTION,
            leaf.f.copy(pkg=null) to HostedWorkspaceView.Why.SOURCE_CHANGED,
            leaf.f.copy(pkg="other") to HostedWorkspaceView.Why.SOURCE_CHANGED,
            leaf.f.copy(window=8) to HostedWorkspaceView.Why.SOURCE_CHANGED,
            leaf.f.copy(cls="android.webkit.WebView") to HostedWorkspaceView.Why.CLASS_UNPROVEN,
            leaf.f.copy(cls="android.view.SurfaceView") to HostedWorkspaceView.Why.CLASS_UNPROVEN,
            leaf.f.copy(cls="android.widget.Button") to HostedWorkspaceView.Why.CLASS_UNPROVEN,
            leaf.f.copy(visible=false) to HostedWorkspaceView.Why.TREE_INCOMPLETE,
            leaf.f.copy(box=box.copy(r=100)) to HostedWorkspaceView.Why.GEOMETRY_UNPROVEN)
        for((f,r) in cases)assertEquals(r,seen(island(V(f))).why)
        assertEquals(HostedWorkspaceView.Why.OVER_BUDGET,seen(island(*Array(9){leaf})).why)
    }
    @Test fun noWorkspaceOrWrongAncestorGeometryNeverConfersWidgetProvenance(){
        val v=island(leaf);val p=chain(v)
        assertNull(HostedWorkspaceView.inspect(v,listOf(p[0],p[1].copy(f=p[1].f.copy(workspace=false)),p[2]),7,n).shape)
        assertNull(HostedWorkspaceView.inspect(v,listOf(p[0],p[1].copy(f=p[1].f.copy(box=box.copy(r=30))),p[2]),7,n).shape)
        assertNull(HostedWorkspaceView.inspect(v,listOf(p[0],p[1],p[2].copy(f=p[2].f.copy(pkg="other"))),7,n).shape)
    }
    @Test fun needsWindowMatchedSystemPairEvenWithLauncherEventAndThreeConsistentShapes()=runBlocking{
        val base=FixedHomeGate.Result(FixedHomeGate.Why.READY,FixedHomeGate.Key(7,40,home,home+".launcher.Launcher"))
        val os=StaticHomeAuthority.Match(StaticHomeAuthority.Activity("record",home,home+".launcher.Launcher","2"),"focus")
        val v=seen(island(leaf)).shape!!
        fun snap(h:HostedWorkspaceView.Shape=v,m:StaticHomeAuthority.Match?=os)=FixedHomeGate.bindHosted(base,h,m)
        assertNull(snap(m=null).key);assertNull(snap(h=v.copy(window=8)).key)
        assertNull(snap(m=os.copy(activity=os.activity.copy(pkg="different"))).key)
        suspend fun run(states:List<FixedHomeGate.Result>):Int{
            var i=0;var count=0
            FixedHomeGate.enter(object:FixedHomeGate.Port{
                override fun current()=true;override fun quick()=true;override fun edge(result:FixedHomeGate.Result):FixedHomeGate.Why?=null
                override fun observe()=states[i++];override suspend fun pause(){}
                override fun open(probe:()->FixedHomeGate.Result?,last:(FixedHomeGate.Result)->Boolean)=
                    FixedHomeCommit.run(Any(),Any(),probe,last){count++;true}
            });return count
        }
        assertEquals(1,run(listOf(snap(),snap(),snap())))
        assertEquals(0,run(listOf(snap(),snap(),snap(h=v.copy(source="synthetic.other")))))
        assertEquals(0,run(listOf(snap(),snap(),snap(m=os.copy(windowToken="changed")))))
        assertEquals(0,run(listOf(snap(),snap(),snap(m=null))))
    }
    @Test fun secondStandardHostWithNoForeignChildOrOtherFocusedHomeItemBlocksTheNewPath(){
         assertEquals(FixedHomeGate.Why.WIDGET_SECOND_BRANCH,HostedWorkspaceView.scene(true,2,false))
         assertEquals(FixedHomeGate.Why.WIDGET_ANCESTOR_INTERACTIVE,HostedWorkspaceView.scene(true,1,true))
         assertNull(HostedWorkspaceView.scene(true,1,false));assertNull(HostedWorkspaceView.scene(false,2,true))
     }
     @Test fun launcherOwnedWrapperBelowWorkspaceThatCanDelegateClickOrCustomActionIsNeverAdmitted(){
         val v=island(leaf);val c=chain(v)
         for(wrapped in listOf(f(home,b=big,k=1).copy(interactive=true),f(home,b=big,k=1).copy(actions=listOf(8675309)))){
             val wrap=V(wrapped,listOf(c[2]))
             val scoped=listOf(c[0],c[1].copy(ks=listOf(wrap)),wrap,c[2])
             repeat(3){
                 val result=HostedWorkspaceView.inspect(v,scoped,7,n)
                 assertEquals(HostedWorkspaceView.Why.ANCESTOR_INTERACTIVE,result.why);assertNull(result.shape)
             }
         }
         val passive=V(f(home,b=big,k=1),listOf(c[2]))
         assertNotNull(HostedWorkspaceView.inspect(v,listOf(c[0],c[1].copy(ks=listOf(passive)),passive,c[2]),7,n).shape)
         // A normal pager ABOVE the island is still checked by the original complete neutral launcher/WM guards.
         assertNotNull(HostedWorkspaceView.inspect(v,listOf(c[0],c[1].copy(f=c[1].f.copy(actions=listOf(4096))),c[2]),7,n).shape)
     }
 }
