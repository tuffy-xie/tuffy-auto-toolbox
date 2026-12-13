package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class VisibleDailyCounterTest {
    private val row=AdAttempt("ADold","d",1,10,state=AdState.UNCONFIRMED,finishedAt=99,failureReason="ad_timeout_95s",
        officialBefore=0,dispatchPhase="DISPATCHED")
    private fun layout(n:String)=listOf(
        VisibleDailyCounter.Label("","android.view.View",true,null),
        VisibleDailyCounter.Label(VisibleDailyCounter.TAB,VisibleDailyCounter.TEXT,false,0),
        VisibleDailyCounter.Label("",VisibleDailyCounter.SCROLL,false,null),
        VisibleDailyCounter.Label(VisibleDailyCounter.TITLE,VisibleDailyCounter.TEXT,false,2),
        VisibleDailyCounter.Label(n,VisibleDailyCounter.TEXT,false,2))
    @Test fun recordedPhoneLayoutDoesNotRequireResourceIDsOrCoordinates(){
        for(n in listOf(0,1,24,25))assertEquals(n,VisibleDailyCounter.parse(layout("$n/25")))
        for(n in listOf("01/25","26/25","0/30","earned 2/25"))assertNull(VisibleDailyCounter.parse(layout(n)))
        val v=layout("0/25")
        assertNull(VisibleDailyCounter.parse(v+v.last()));assertNull(VisibleDailyCounter.parse(v+v[3]))
        assertNull(VisibleDailyCounter.parse(v.dropLast(1)+v.last().copy(parent=0)))
        assertNull(VisibleDailyCounter.parse(v.dropLast(1)+v.last().copy(clickable=true)))
        assertNull(VisibleDailyCounter.parse(v.map{if(it.text==VisibleDailyCounter.TAB)it.copy(text="other")else it}))
    }
    @Test fun terminalGenericAndNativeWithNoDepartureOnly(){
        assertTrue(VisibleDailyCounter.candidate(row,"d"));assertTrue(VisibleDailyCounter.candidate(row.copy(failureReason=AdSignals.NATIVE_LOADING_TIMEOUT),"d"))
        assertFalse(VisibleDailyCounter.candidate(row,"tomorrow"))
        for(a in listOf(row.copy(adDepartureObserved=true),row.copy(rewardConfirmed=true),row.copy(completed=true),
            row.copy(dispatchPhase="ARMED"),row.copy(finishedAt=0),row.copy(state=AdState.REWARD_CONFIRMED),
            row.copy(failureReason="counter_jump_ambiguous"),row.copy(officialBefore=-1)))assertFalse(VisibleDailyCounter.candidate(a,"d"))
    }
    @Test fun displayedZeroGrowthAndCapHaveNoAuthority()=runBlocking {
        for((before,v,relation) in listOf(Triple(0,0,"unchanged"),Triple(0,1,"advanced_unattributed"),Triple(0,25,"advanced_unattributed"),Triple(3,0,"regressed"))){
            var now=0L;var reads=0;val records=mutableListOf<VisibleDailyCounter.Observation>()
            VisibleDailyCounter.observe(before,{reads++;VisibleDailyCounter.Frame(987,v)},{now},{now+=1000L}){records+=it}
            assertEquals(4,reads);assertEquals(listOf(VisibleDailyCounter.Observation(v,relation)),records)
            assertFalse(OfficialLoadFailurePolicy.resolved(row,emptySet()))
        }
    }
    @Test fun losingIdentityOrAmbiguousFrameOrStallReturnsWithNoEvidence()=runBlocking {
        val initial=VisibleDailyCounter.Frame(17,0)
        for(changed in listOf<VisibleDailyCounter.Frame?>(null,initial.copy(window=18),initial.copy(value=1),initial.copy(value=26))){
            var n=0;var at=0L
            VisibleDailyCounter.observe(0,{if(n++==0)initial else changed},{at},{at+=1000}){fail("must not write")}
            assertEquals(2,n)
        }
        VisibleDailyCounter.observe(0,{null},{0},{fail("do not wait on nonmatching frame")}){fail()}
        var clock=0L
        VisibleDailyCounter.observe(0,{initial},{clock},{clock+=6000}){fail("late sample")}
    }
    @Test fun sharedReadOnlyNativeCounterRequiresActualFocusAndRefusesRiskOrSdkCopy(){
        val pkg=StartupPolicy.ANA
        val home=VisibleDailyCounter.HOME
        val exact=Triple(home,pkg,47)
        assertTrue(NativeDailySurface.sameOfficialHome(47,exact,home){47})
        assertFalse(NativeDailySurface.sameOfficialHome(47,exact,home){null})
        assertFalse(NativeDailySurface.sameOfficialHome(47,exact,home){48})
        assertFalse(NativeDailySurface.sameOfficialHome(47,Triple(home,"foreign.app",47),home){fail("do not accept foreign stamp");47})
        assertFalse(NativeDailySurface.sameOfficialHome(47,exact,"com.google.android.gms.ads.AdActivity"){fail("not native");47})
        // B198 structure in real traversal order: tab, pager, scroll pane, its title/count/caption.
        val basic=layout("9/25")
        val labels=basic.take(2)+listOf(VisibleDailyCounter.Label("","android.view.View",false,null),
            basic[2].copy(parent=2),basic[3].copy(parent=3),basic[4].copy(parent=3),
            VisibleDailyCounter.Label("今日の視聴済み回数：",VisibleDailyCounter.TEXT,false,3))
        val ids=listOf<String?>(null,null,pkg+":id/collecting_view_pager",null,null,null,null)
        assertEquals(9,NativeDailySurface.parse(labels,ids,false))
        assertNull(NativeDailySurface.parse(labels,ids,true))
        for(risk in listOf("recaptcha-anchor",pkg+":id/mbridge_reward_root_container","android:id/message")){
            assertNull(risk,NativeDailySurface.parse(labels,ids.mapIndexed{i,id->if(i==0)risk else id},false))
        }
        assertNull(NativeDailySurface.parse(labels.mapIndexed{i,n->if(i==6)n.copy(parent=0)else n},ids,false))
        assertNull(NativeDailySurface.parse(labels.mapIndexed{i,n->if(i==3)n.copy(parent=null)else n},ids,false))
    }
    @Test fun realControllerUsesOnlySidecarBeforeNavigationAndDoesNotConsumeItsReturn(){
        val folder=listOf("src/main/java/com/anapocket/auto","app/src/main/java/com/anapocket/auto").map{java.io.File(it)}.first{it.isDirectory}
        val routine=java.io.File(folder,"DailyRoutine.kt").readText().substringAfter("val result:RoutineOutcome")
        val invocation="if(!challengesOnly&&settings.adEnabled)VisibleCounterDiagnostic.collect(svc,date,run)"
        assertEquals(1,routine.split(invocation).size-1)
        assertTrue(routine.indexOf(invocation) in 0 until routine.indexOf("val passive="))
        assertTrue(routine.indexOf(invocation)<routine.indexOf("overlay.show()"))
        val a=java.io.File(folder,"VisibleCounterDiagnostic.kt").readText()
        for(s in listOf("readOnly=true","!live()","CheckinRuntime.ownership.valid","awakeUnlocked(svc)",
            "NativeDailySurface.read(svc,ui,::live)?.takeIf{live()&&latest()==original}","Evidence.write",
            "observedAtJst","serverRefreshed\",false","receiptAttributed\",false"))assertTrue(s,a.contains(s))
        val native=java.io.File(folder,"NativeDailySurface.kt").readText()
        val focused=java.io.File(folder,"FocusedOwnedWindow.kt").readText()
        val current=native.substringAfter("fun current()=").substringBefore("if(!current())")
        assertTrue(current.contains("sameOfficialHome(w,AutoAccessibilityService.foregroundStamp,AutoAccessibilityService.foregroundActivity)"))
        assertTrue(current.contains("FocusedOwnedWindow.window(svc,PKG)"))
        assertTrue(native.contains("AccountRiskPolicy.detect("))
        val exactFocusSelection=Regex(
            """val focus=windows\.singleOrNull\{([A-Za-z_][A-Za-z_0-9]*)->\s*"""+
                """\(\1\.id==id&&\1\.isFocused&&\1\.isActive&&\1\.type==AccessibilityWindowInfo\.TYPE_APPLICATION\)\.also\{if\(it\)matched\+\+\}\s*\}\?:return no\("""
        )
        // The expression-bodied entry delegates to inspect. Other readers can sit between them.
        val window=Regex("""(?ms)^    fun window\([^\r\n]*\):Int\?\s*=\s*(.*?)(?=^    (?:private |internal )?fun )""")
        assertEquals("inspect(svc,pkg,null,null,onReject)",window.findAll(focused).single().groupValues[1].trim())
        val focusReader=Regex("""(?ms)^    private fun inspect\(.*?^    \}\r?$""").findAll(focused).single().value
        assertEquals(1,exactFocusSelection.findAll(focusReader).count())
        for(source in listOf(a,native,focused))for(s in listOf("ui.tap","ui.click","launchApp","refreshOfficialEntry","DeviceReady.ensure","overlay.show",
            "OfficialAdStore.observe","OfficialAdStore.reserve","OfficialAdStore.finish","hasRecordedReceipt(","AccountSafety.authorize",
            "ReliableLedger.","RoutineRetry.","RoutineStore.","FaultStore.","Evidence.capture"))assertFalse(s,source.contains(s))
    }
}
