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
        val next=Regex("\n    (suspend fun|fun|private fun|private suspend fun|@Synchronized private fun) ").find(src,start+signature.length)
        return src.substring(start,next?.range?.first?:src.length)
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
        // Every other removal/reopen goes through reserve()/reserveAgain() first.
        for(sig in listOf("private suspend fun removeTaskAndRelaunch(","suspend fun recoverBlankDaily(","suspend fun recover(")){
            val b=body(src,sig);val reserve=Regex("reserve(Again)?\\(svc").find(b)?.range?.first?:-1
            assertTrue("$sig reserves nothing",reserve>=0)
            for(action in listOf("ManagedAppCleanup.run(","startActivity("))
                b.indexOf(action).takeIf{it>=0}?.let{assertTrue("$sig: $action before reserve",reserve<it)}
        }
        // Only a proved owned reward SDK watch, never sheet text after an ambiguous action, can reach this launcher.
        assertEquals(1,Regex("return relaunchForReward\\(").findAll(src).count())
        assertFalse(source("RewardClaim.kt").contains("restartForRewardSheet("))
    }

    @Test fun theGenericCheckinWriteConsultsTheGuardBeforeItsCommit() {
        val b=body(source("CheckinStore.kt"),"fun update(")
        assertTrue(b.indexOf("CheckinWriteGuard.check(")in 0 until b.indexOf("prefs.edit()"))
    }
}
