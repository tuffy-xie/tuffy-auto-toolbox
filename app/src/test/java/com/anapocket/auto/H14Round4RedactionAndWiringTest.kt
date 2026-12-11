package com.anapocket.auto

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class H14Round4RedactionAndWiringTest {
    @Test fun personalIdentifiersAndTokensAreMaskedOnOneLine() {
        val raw="user a.b+c@example.co.jp phone=+81 90-1234-5678 alt 09012345678 jp 03-1234-5678 imei 356938035643809 "+
            "serial=fakeserial0000x1 sim_id:89811000001234567890 token=abc123 bot 123456789:ZZZZsyntheticTOKENvalue0000000000\nnext"
        val out=LogRedaction.line(raw)
        listOf("a.b+c@example.co.jp","90-1234-5678","09012345678","03-1234-5678","356938035643809","fakeserial0000x1",
            "89811000001234567890","abc123","ZZZZsyntheticTOKENvalue0000000000").forEach{assertFalse(it,out.contains(it))}
        assertFalse(out.contains('\n'))
    }

    @Test fun attributionFieldsSurviveRedaction() {
        val raw="RESERVE_REFUSED task=claim run=CI_TIKTOK_550e8400-e29b-41d4-a716-446655440000 at=1796000000000 date=2026-12-01 count_2026-12-01=3 km=200 RT_1700000000000"
        assertEquals(raw,LogRedaction.line(raw))
    }

    @Test fun overlongEntriesAreCapped() {
        assertEquals(LogRedaction.MAX_CHARS+1,LogRedaction.line("x".repeat(LogRedaction.MAX_CHARS*2)).length)
    }

    private fun source(name:String)=File("src/main/java/com/anapocket/auto/$name").readText()
    private fun body(src:String,signature:String):String {
        val start=src.indexOf(signature);assertTrue("missing $signature",start>=0)
        val next=Regex("""(?m)^    (?:@\w+(?:\([^\r\n]*\))?[ \t]+)*(?:(?:internal|private|public|suspend|override)[ \t]+)*fun[ \t]+""")
            .find(src,start+signature.length)
        return src.substring(start,next?.range?.first?:src.length)
    }
    private fun ordered(body:String,vararg landmarks:String) {
        var previous=-1
        for(mark in landmarks){
            val found=body.indexOf(mark,previous+1)
            assertTrue("missing or out of order: $mark",found>previous)
            previous=found
        }
    }

    /** Source-order check of the device-only wiring (these entries need AccessibilityService and are not JVM-runnable). */
    @Test fun everyAnaRestartEntryAsksTheSupervisorBeforeAnyRemovalOrReopen() {
        val src=source("StalledAdRestart.kt")
        for(sig in listOf("suspend fun restartForRewardStuck(","suspend fun restartForUncountedDaily(")){
            val b=body(src,sig);val gate=b.indexOf("AnaRestartSupervision.gate(")
            assertTrue("$sig has no supervisor gate",gate>=0)
            for(action in listOf("ManagedAppCleanup.run(","relaunchForReward(","launchApp(","p.edit().put"))
                b.indexOf(action).takeIf{it>=0}?.let{assertTrue("$sig: $action before the gate",gate<it)}
        }
        for(sig in listOf("@Synchronized private fun reserve(","@Synchronized private fun reserveAgain(")){
            val b=body(src,sig)
            assertTrue("$sig: gate must precede its commit",b.indexOf("AnaRestartSupervision.gate(").let{it>=0&&it<b.indexOf(".commit()")})
        }
        // Generic recovery delegates its only physical path; it does not gain an unbudgeted second one.
        val delegated=body(src,"internal suspend fun recover(")
        ordered(delegated,"if(!allowed&&!loginOffer)return false","return removeTaskAndRelaunch(svc")
        assertEquals(1,Regex("""removeTaskAndRelaunch\(""").findAll(delegated).count())
        for(action in listOf("ManagedAppCleanup.run(","startActivity(","launchApp(","recoveryGlobal(","launchAfterVerifiedRemoval("))
            assertFalse("generic recover bypasses the shared budget: $action",delegated.contains(action))

        val shared=body(src,"private suspend fun removeTaskAndRelaunch(")
        ordered(shared,"TaskRecoveryJournal.prepare(","StalledAdRestartPolicy.decideAfterClaim(","reserve(svc,date,b,run)",
            "beforeRecovery()","if(finalProbeAt==null)","return false","ManagedAppCleanup.run(",
            "if(!cleanup.optBoolean(\"recentTaskRemoved\"))","return false","TaskRecoveryJournal.launchAfterVerifiedRemoval(")
        assertFalse(shared.contains("startActivity("))
        assertFalse(shared.contains("launchApp("))
        val launch=body(source("TaskRecoveryJournal.kt"),"suspend fun launchAfterVerifiedRemoval(")
        ordered(launch,"if(ack==null||stillRemoved==null)return false","afterVerifiedRemoval(",
            "removed=stillRemoved","ui.recoveryLaunch(","observeRecoveryLaunch(")

        val blank=body(src,"internal suspend fun recoverBlankDaily(")
        ordered(blank,"reserve(svc,date,b,run,tries+1)","reserveAgain(svc,date,b,run,tries+1)","ManagedAppCleanup.run(",
            "if(!cleanup.optBoolean(\"recentTaskRemoved\"))","return false","NativeDailyLaunchRecovery.recordRemoval(",
            "NativeDailyLaunchRecovery.resume(","TaskRecoveryJournal.launchAfterVerifiedRemoval(")
        // Only a proved owned reward SDK watch, never sheet text after an ambiguous action, can reach this launcher.
        assertEquals(1,Regex("return relaunchForReward\\(").findAll(src).count())
        assertFalse(source("RewardClaim.kt").contains("restartForRewardSheet("))
    }

    @Test fun sharedRestartStopsOnSupervisorClaimProbeOrRemovalRefusal()=kotlinx.coroutines.runBlocking {
        suspend fun actualPort(supervisor:Boolean=true,commit:Boolean=true,probe:Boolean=true,removed:Boolean=true):List<String> {
            val events=mutableListOf<String>()
            val finalProbe=StalledAdRestartPolicy.decideAfterClaim({true},{
                StalledAdRestartPolicy.reserve(false,0,12){
                    events+="supervisor"
                    supervisor&&commit.also{events+="commit"}
                }
            }){
                events+="final SDK proof"
                1L.takeIf{probe}
            }
            if(finalProbe==null)return events
            events+="remove ANA card"
            TaskRecoveryJournal.afterVerifiedRemoval({true},{removed},
                {current->2L.takeIf{current()}?.also{events+="start ANA launcher"}},
                {error("fixture supplies its native launch event immediately")},
                {true.also{events+="observe exact native return"}})
            return events
        }
        assertEquals(listOf("supervisor"),actualPort(supervisor=false))
        assertEquals(listOf("supervisor","commit"),actualPort(commit=false))
        assertEquals(listOf("supervisor","commit","final SDK proof"),actualPort(probe=false))
        assertEquals(listOf("supervisor","commit","final SDK proof","remove ANA card"),actualPort(removed=false))
        assertEquals(listOf("supervisor","commit","final SDK proof","remove ANA card","start ANA launcher",
            "observe exact native return"),actualPort())
    }

    @Test fun theGenericCheckinWriteConsultsTheGuardBeforeItsCommit() {
        val b=body(source("CheckinStore.kt"),"fun update(")
        assertTrue(b.indexOf("CheckinWriteGuard.check(")in 0 until b.indexOf("prefs.edit()"))
    }
}
