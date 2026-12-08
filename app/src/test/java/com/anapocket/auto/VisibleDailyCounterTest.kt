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
    @Test fun realControllerUsesOnlySidecarBeforeNavigationAndDoesNotConsumeItsReturn(){
        val folder=listOf("src/main/java/com/anapocket/auto","app/src/main/java/com/anapocket/auto").map{java.io.File(it)}.first{it.isDirectory}
        val routine=java.io.File(folder,"DailyRoutine.kt").readText().substringAfter("val result:RoutineOutcome")
        val invocation="if(!challengesOnly&&settings.adEnabled)VisibleCounterDiagnostic.collect(svc,date,run)"
        assertEquals(1,routine.split(invocation).size-1)
        assertTrue(routine.indexOf(invocation) in 0 until routine.indexOf("val passive="))
        assertTrue(routine.indexOf(invocation)<routine.indexOf("overlay.show()"))
        val a=java.io.File(folder,"VisibleCounterDiagnostic.kt").readText()
        for(s in listOf("readOnly=true","AccountRiskPolicy.detect","it.isActive&&it.isFocused","!live()",
            "CheckinRuntime.ownership.valid","awakeUnlocked(svc)","latest()!=original","Evidence.write","observedAtJst"))assertTrue(s,a.contains(s))
        for(s in listOf("ui.tap","ui.click","launchApp","refreshOfficialEntry","DeviceReady.ensure","overlay.show",
            "OfficialAdStore.observe","OfficialAdStore.reserve","OfficialAdStore.finish","hasRecordedReceipt(","AccountSafety.authorize",
            "ReliableLedger.","RoutineRetry.","RoutineStore.","FaultStore.","Evidence.capture"))assertFalse(s,a.contains(s))
    }
}
