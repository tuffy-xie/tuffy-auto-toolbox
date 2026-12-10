package com.anapocket.auto
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class StaticHomeAuthorityTest {
    private val p="com.miui.home";private val c="com.miui.home.launcher.Launcher"
    // The MIUI phone at 18:52 supplied the syntax only. These deliberately synthetic ids are not authority.
    private val window=listOf("WINDOW MANAGER LAST ANR (dumpsys window lastanr)","WINDOW MANAGER DISPLAY CONTENTS (dumpsys window displays)",
        "  Display: mDisplayId=0 (organized)","  mCurrentFocus=Window{cafe01 u0 $p/$c}","  mFocusedApp=ActivityRecord{ace01 u0 $p/.launcher.Launcher t2}",
        "WINDOW MANAGER TOKENS (dumpsys window tokens)","WINDOW MANAGER WINDOWS (dumpsys window windows)","  mGlobalConfiguration=<redacted>",
        "  mHasPermanentDpad=false","  mTopFocusedDisplayId=0","WINDOW MANAGER TRACE (dumpsys window trace)",
        "WINDOW MANAGER CONSTANTS","  system_gestures_excluded_by_pre_q_sticky_immersive=false")
    private val activities=listOf("ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)",
        "Display #0 (activities from top to bottom):","  * Task{root}","    * Task{child}","      isSleeping=false",
        "      topResumedActivity=ActivityRecord{ace01 u0 $p/.launcher.Launcher t2}","      * Hist #0: ActivityRecord{redacted}",
        "  * Task{next}","ActivityTaskSupervisor state:","  mCurrentFocus=Window{cafe01 u0 other/pkg.OldWindow}",
        "  mFocusedApp=ActivityRecord{aaa u0 other/.OldWindow t9}")
    private fun view(w:List<String> =window,a:List<String> =activities):StaticHomeAuthority.Match? {
        val wm=StaticHomeAuthority.Fields(true);val atm=StaticHomeAuthority.Fields(false)
        w.forEach(wm::line);a.forEach(atm::line);return StaticHomeAuthority.agree(wm,atm,p,c)
    }
    @Test fun currentPrimaryUserRequiredBeforeAndAfterSnapshot(){
        fun accepted(before:Boolean=true,after:Boolean=true)=StaticHomeAuthority.user(true,true,before,true,false)&&StaticHomeAuthority.user(true,true,after,true,false)
        assertTrue(accepted());assertFalse(accepted(false,true));assertFalse(accepted(true,false))
        assertFalse(StaticHomeAuthority.user(false,true,true,true,false));assertFalse(StaticHomeAuthority.user(true,false,true,true,false))
        assertFalse(StaticHomeAuthority.user(true,true,true,false,false));assertFalse(StaticHomeAuthority.user(true,true,true,true,true))
    }
    @Test fun onlyAuthorizedObservedSourcesAreNamed(){
        assertEquals("system_focused_home",FixedHomeGate.source(record(view())))
        assertEquals("exact_home_event",FixedHomeGate.source(record(null,event=c)))
        assertNull(FixedHomeGate.source(record(null)))
    }
    @Test fun exactActiveAndFocusedAndResumedMatchRelativeAndLongNames(){assertNotNull(view())}
    @Test fun realSectionBoundariesCannotBeForgedByLastAnrHistoryOrEmbeddedWindowOrPartialDump(){
        val af=activities.first{it.contains("topResumedActivity=")}
        val wf=window.first{it.contains("mCurrentFocus=")};val global=window.first{it.contains("mTopFocusedDisplayId=")}
        assertNull(view(window.filterNot{it==wf}.toMutableList().apply{add(1,wf)}))
        assertNull(view(window.filterNot{it==global}+global))
        assertNull(view(window.filterNot{it==global}))
        assertNull(view(a=activities.filterNot{it==af}+af))
        assertNull(view(a=activities.filterNot{it.contains("ActivityTaskSupervisor")}))
        assertNull(view(a=activities.map{it.replace("isSleeping=false","isSleeping=true")}))
        assertNull(view(a=listOf("Activity manager dump options:","top-resumed")))
        assertNull(view(window.takeWhile{!it.startsWith("WINDOW MANAGER CONSTANTS")}))
    }
    @Test fun packagesAloneAndSamePackageRecentsAreNotAuthority(){
        assertNull(view(window.map{it.replace("/"+c,"/com.miui.home.recents.RecentsActivity")}))
        assertNull(view(a=activities.map{it.replace(".launcher.Launcher",".recents.RecentsActivity")}))
        assertNull(view(a=activities.map{it.replace(p,"different.package")}))
        assertNull(view(a=listOf("Display #0 (activities from top to bottom):","Hist #0: ActivityRecord{ace01 u0 $p/.launcher.Launcher t2}")))
    }
    @Test fun badTokenTaskUserFocusOrSecondaryDisplayNeverPass(){
        for(a in listOf(activities.map{it.replace("ace01","dead")},activities.map{it.replace("t2}","t3}")},
                activities.map{it.replace("u0","u10")},activities+activities.first{it.contains("topResumedActivity=")},activities+"Display #2 (activities from top to bottom):"))
            assertNull(view(a=a))
        for(w in listOf(window.dropLast(1),window.map{it.replace("DisplayId=0","DisplayId=2")},window+window.first{it.contains("mCurrentFocus=")},
                window+"DUMP TIMEOUT",window.map{it.replace("cafe01 u0","cafe01 u10")},window.map{it.replace("mCurrentFocus=","oldFocus=")}))
            assertNull(view(w))
    }
    @Test fun knownRecentsRemainsVetoForSameWindowNotPoisonForDifferentWindow(){
        val e=NativeHomeEvents()
        assertFalse(e.systemContradiction(7));e.observe(p,"com.miui.home.recents.RecentsActivity",7)
        e.observe(p,"android.widget.FrameLayout",7);assertTrue(e.systemContradiction(7));assertFalse(e.systemContradiction(8))
        e.observe(p,"com.miui.home.recents.RecentsActivity",8);assertTrue(e.systemContradiction(7))
        e.observe(p,c,8);assertTrue(e.systemContradiction(7));assertFalse(e.systemContradiction(8))
        e.observe(p,"android.widget.FrameLayout",7);assertTrue(e.systemContradiction(7))
        e.observe(p,c,7);assertFalse(e.systemContradiction(7))
        for(i in 0..33)e.observe(p,"com.miui.home.recents.RecentsActivity",i)
        assertTrue(e.systemContradiction(79))
    }
    private fun record(sys:StaticHomeAuthority.Match?,ids:Set<String> = setOf("$p:id/workspace"),event:String?=null,seq:Long=40):FixedHomeGate.Result =
        FixedHomeGate.classify(FixedHomeGate.Facts(4,p,p,c,event,seq,ids,true,null,false,sys)).copy(edge=FixedHomeGate.Edge(seq,100))
    @Test fun actualGateOnlyLaunchesOneOfficialIntentWithThreeIndependentStableSources()=runBlocking {
        for(invalidate in listOf("none","recents","external","token","late","event","owner")){
            var input=0;var probes=0;val valid=view()!!
            val out=FixedHomeGate.enter(object:FixedHomeGate.Port{
                override fun current()=true;override fun quick()=invalidate!="owner"
                override fun observe():FixedHomeGate.Result{
                    probes++
                    if(probes==3){
                        if(invalidate=="external")return record(null)
                        if(invalidate=="recents")return record(valid,setOf("$p:id/workspace","$p:id/recents_view"))
                        if(invalidate=="token")return record(valid.copy(windowToken="another"))
                    }
                    return record(valid)
                }
                override fun edge(result:FixedHomeGate.Result)=FixedHomeGate.finalEdge(result.edge,if(invalidate=="event")41 else 40,
                    if(invalidate=="late")601 else 101,true)
                override suspend fun pause(){}
                override fun open(probe:()->FixedHomeGate.Result?,last:(FixedHomeGate.Result)->Boolean)=
                    FixedHomeCommit.run(Any(),Any(),probe,last){input++;true}
            })
            assertEquals(invalidate,if(invalidate=="none")1 else 0,input)
            assertEquals(invalidate,invalidate=="none",out==FixedHomeGate.Why.READY)
        }
    }
}
