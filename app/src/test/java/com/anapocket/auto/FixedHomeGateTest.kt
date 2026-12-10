package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
class FixedHomeGateTest{
    private val pkg="com.miui.home";private val cl="com.miui.home.launcher.Launcher";private val win=19
    private fun input()=FixedHomeGate.Facts(win,pkg,pkg,cl,cl,5L,setOf(pkg+":id/workspace"),true,null)
    @Test fun oldGlobalActivityStampRejectsRealLauncherButSeparateExactHomeEventCanProveIt(){
        val source=NativeHomeEvents()
        source.observe(pkg,cl,win)
        // D4 compared the historical SDK/activity stamp directly; Launcher does not contain "Activity".
        val old=Triple("old.NativeActivity",StartupPolicy.ANA,22)
        assertNotEquals(Triple(cl,pkg,win),old);assertFalse(cl.contains("Activity"))
        val proof=source.stampFor(win)!!
        assertEquals(FixedHomeGate.Why.READY,FixedHomeGate.classify(input().copy(nativeEvent=proof.first,epoch=proof.second)).why)
        assertNull(source.stampFor(win+1));val n=proof.second
        source.observe(pkg,"android.view.View",win);assertEquals(n,source.stampFor(win)!!.second)
        source.observe(pkg,"com.miui.home.RecentsActivity",win);assertNull(source.stampFor(win))
        source.observe(pkg,cl,win);assertNotEquals(n,source.stampFor(win)!!.second)
    }
    @Test fun externalOrSamePackageNonHomeOrUnknownStampNeverAuthorizesLaunch(){
        val f=input()
        val rows=listOf(f.copy(root="other") to FixedHomeGate.Why.EXTERNAL_FOREGROUND,f.copy(root=StartupPolicy.ANA) to FixedHomeGate.Why.ANA_NOT_NEUTRAL,
            f.copy(root="com.android.systemui") to FixedHomeGate.Why.SYSTEM_TRANSITION,f.copy(nativeEvent=null) to FixedHomeGate.Why.HOME_EVENT_MISSING,
            f.copy(defaultClass=cl+"Alias") to FixedHomeGate.Why.HOME_COMPONENT_MISMATCH,f.copy(exclusive=false) to FixedHomeGate.Why.FOCUS_NOT_UNIQUE,
            f.copy(ids=emptySet()) to FixedHomeGate.Why.WORKSPACE_MISSING,f.copy(ids=f.ids+(pkg+":id/recents_view")) to FixedHomeGate.Why.RECENTS_FOLDER_OR_DRAWER,
            f.copy(ids=f.ids+(pkg+":id/folder_content")) to FixedHomeGate.Why.RECENTS_FOLDER_OR_DRAWER)
        rows.forEach{(facts,expected)->assertEquals(expected,FixedHomeGate.classify(facts).why)}
        assertNull(FixedHomeGate.screen(true,false,true));assertEquals(FixedHomeGate.Why.CREDENTIAL_LOCK,FixedHomeGate.screen(true,true,true))
        assertEquals(FixedHomeGate.Why.SCREEN_OFF,FixedHomeGate.screen(false,false,false))
    }
    @Test fun existingNonMiuiDefaultActivityMustHaveBothItsExactOriginalSourceAndNeutralWorkspace(){
        val q="vendor.launch";val act=q+".HomeActivity"
        val id=input().copy(root=q,defaultPkg=q,defaultClass=act,nativeEvent=act,legacy=true,ids=setOf(q+":id/workspace"))
        assertEquals(FixedHomeGate.Why.READY,FixedHomeGate.classify(id).why)
        assertEquals(FixedHomeGate.Why.HOME_EVENT_MISSING,FixedHomeGate.classify(id.copy(nativeEvent=null)).why)
        assertEquals(FixedHomeGate.Why.WORKSPACE_MISSING,FixedHomeGate.classify(id.copy(ids=emptySet())).why)
        assertEquals(FixedHomeGate.Why.RECENTS_FOLDER_OR_DRAWER,FixedHomeGate.classify(id.copy(ids=id.ids+(q+":id/recents"))).why)
    }
    @Test fun threeNonfocusedSystemBarRegionsAloneDoNotBlockButRealOrUnknownCoverDoes(){
        val g=FixedHomeGate
        repeat(3){assertNull(g.obstruction(FixedHomeGate.Layer.SYSTEM,false,true,false,null))}
        assertEquals(FixedHomeGate.Why.OVERLAP_UNKNOWN,g.obstruction(FixedHomeGate.Layer.SYSTEM,false,true,true,false))
        assertEquals(FixedHomeGate.Why.SYSTEM_BLOCKS_WORKSPACE,g.obstruction(FixedHomeGate.Layer.SYSTEM,false,true,true,true))
        assertEquals(FixedHomeGate.Why.OVERLAP_UNKNOWN,g.obstruction(FixedHomeGate.Layer.SYSTEM,false,true,true,null))
        assertEquals(FixedHomeGate.Why.INPUT_METHOD,g.obstruction(FixedHomeGate.Layer.IME,false,true,false,false))
        assertEquals(FixedHomeGate.Why.ACCESSIBILITY_OVERLAY,g.obstruction(FixedHomeGate.Layer.A11Y,false,true,false,false))
    }
    @Test fun stopOrSafetyHeldDuringFinalRemoteScanObtainsTheRealCommitLockAndPreventsAnyLaunch(){
        for(safetyCase in listOf(false,true)){
            val stop=Any();val safety=Any();var allowed=true;var sent=0
            val scanning=java.util.concurrent.CountDownLatch(1);val resume=java.util.concurrent.CountDownLatch(1)
            val result=java.util.concurrent.atomic.AtomicReference<Boolean?>(null)
            val thread=Thread{
                result.set(FixedHomeCommit.run(stop,safety,{
                    scanning.countDown()
                    if(resume.await(3,java.util.concurrent.TimeUnit.SECONDS))"frozen" else null
                },{allowed},{sent++;true}))
            }
            thread.start()
            try{
                assertTrue(scanning.await(2,java.util.concurrent.TimeUnit.SECONDS))
                // A real second thread acquires the same monitor while the final scan remains paused.
                val changed=java.util.concurrent.CountDownLatch(1)
                val stopper=Thread{synchronized(if(safetyCase)safety else stop){allowed=false};changed.countDown()}
                stopper.start();assertTrue(changed.await(1,java.util.concurrent.TimeUnit.SECONDS))
                resume.countDown();thread.join(2500);stopper.join(500)
                assertEquals(false,result.get());assertEquals(0,sent)
            }finally{resume.countDown();thread.join(3000)}
        }
    }
    @Test fun singleLaunchRequiresFirstSecondAndFinalCurrentWindowAndRealRun()=runBlocking{
        fun good()=FixedHomeGate.classify(input()).copy(edge=FixedHomeGate.Edge(88L,1000L))
        suspend fun go(seq:List<FixedHomeGate.Result>,still:Boolean=true,changed:Boolean=false,late:Boolean=false):Pair<FixedHomeGate.Why,Int>{
            var i=0;var sent=0
            val reason=FixedHomeGate.enter(object:FixedHomeGate.Port{
                override fun current()=true;override fun quick()=still;override fun observe()=seq[i++]
                override fun edge(result:FixedHomeGate.Result)=FixedHomeGate.finalEdge(result.edge,if(changed)89L else 88L,if(late)1501L else 1001L,true)
                override suspend fun pause(){}
                override fun open(probe:()->FixedHomeGate.Result?,last:(FixedHomeGate.Result)->Boolean)=
                    FixedHomeCommit.run(Any(),Any(),probe,last){sent++;true}
            });return reason to sent
        }
        assertEquals(FixedHomeGate.Why.READY to 1,go(List(3){good()}))
        assertEquals(FixedHomeGate.Why.CHANGED to 0,go(List(3){good()},changed=true))
        assertEquals(FixedHomeGate.Why.SAMPLE_EXPIRED to 0,go(List(3){good()},late=true))
        assertEquals(FixedHomeGate.Why.OWNER_LOST to 0,go(List(3){good()},false))
        assertEquals(FixedHomeGate.Why.CHANGED to 0,go(listOf(good(),FixedHomeGate.classify(input().copy(window=23)))))
        assertEquals(FixedHomeGate.Why.CHANGED to 0,go(listOf(good(),good(),FixedHomeGate.classify(input().copy(epoch=7)))))
        assertEquals(FixedHomeGate.Why.EXTERNAL_FOREGROUND to 0,go(listOf(good(),good(),FixedHomeGate.classify(input().copy(root="other")))))
    }
}
