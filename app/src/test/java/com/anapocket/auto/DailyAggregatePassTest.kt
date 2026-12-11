package com.anapocket.auto

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DailyAggregatePassTest {
    private class NativeLoop(private val initial:Int?,private val results:List<Pair<Boolean,Int?>>,
        private val returning:Boolean=true,private val capVerified:Boolean=true):DailyAggregatePass.Port {
        var started=0
        var closed=0
        var waits=mutableListOf<Long>()
        var commits=mutableListOf<Int>()
        override fun live()=true
        override suspend fun starting()=initial
        override suspend fun watch(before:Int):DailyAggregatePass.Return {
            val complete=results[started++].first
            var now=0L
            var read=0
            val receipt=AdInteraction(object:AdInteractionPort {
                override fun now()=now
                override fun stopped()=false
                override suspend fun pause(ms:Long){now+=ms}
                override suspend fun state(state:AdState)=Unit
                override suspend fun dismissReceipt()=Unit
                override suspend fun close()=true.also{closed++}
                override suspend fun frame():AdFrame {
                    read++
                    if(!returning&&now>4000L)return AdFrame(false,false,blocked=true)
                    if(read<=4)return AdFrame(true,false,closeAvailable=read==4,adSurface=true)
                    return AdFrame(true,true,if(now<6000L)before else (results[started-1].second?:before))
                }
            }).awaitReceipt(before)
            return DailyAggregatePass.Return(true,returning&&receipt.reason!="accessibility_or_keyguard",complete)
        }
        override suspend fun counter(graceMs:Long):Int? {
            waits.add(graceMs)
            return if(graceMs>0L)results[started-1].second
                else commits.lastOrNull()?:initial
        }
        override fun settled(value:Int)=true.also{commits.add(value)}
        override suspend fun cap()=capVerified
    }

    @Test fun actualSharedProductionEntryUsesAggregateAndNativeProofBeforeCapOrWatch(){
        val roots=listOf(File("src/main/java/com/anapocket/auto"),File("app/src/main/java/com/anapocket/auto"))
        val root=roots.first{it.isDirectory}
        val runtime=File(root,"DailyAdTask.kt").readText()
        val wired=runtime.substringAfter("internal suspend fun runDailyAggregate")
            .substringBefore("suspend fun run(runId: String")
        assertTrue(File(root,"DailyRoutine.kt").readText().contains(".runDailyAggregate(child,date)"))
        assertTrue(runtime.contains("return runDailyAggregate(runId,only.day,request.maxAttempts)"))
        assertTrue(wired.contains("refreshOfficialEntry(runId,date,::roundLive)"))
        assertTrue(wired.contains("clickExactSemanticOwnedAtBoundary"))
        assertTrue(wired.contains("completedDailyRenderer(window,observed.activity)"))
        assertTrue(wired.contains("watchSdk(svc)"))
        assertTrue(wired.contains("ownsNativeReturn"))
        assertFalse(wired.contains("OfficialAdStore.reserve"))
        assertFalse(wired.contains("commitReceipt"))
    }

    @Test fun exactNativeCapUsesZeroWatchAndUnprovedCountIsNotComplete()=runBlocking{
        val full=NativeLoop(25,emptyList())
        assertTrue(DailyAggregatePass.run(full,25).done)
        assertEquals(0,full.started)
        val old=NativeLoop(25,emptyList(),capVerified=false)
        assertFalse(DailyAggregatePass.run(old,25).done)
        assertEquals(0,old.started)
    }

    @Test fun twoCompletedFlatStopWithGraceAndNoPretendIndividualCredit()=runBlocking{
        val loop=NativeLoop(12,listOf(true to 12,true to 12))
        val result=DailyAggregatePass.run(loop,25)
        assertEquals(DailyAggregatePass.TWO_COMPLETED_NO_RISE,result.reason)
        assertEquals(2,loop.started)
        assertEquals(listOf(0L,15_000L,0L,15_000L),loop.waits)
        assertEquals(listOf(12,12),loop.commits)
    }

    @Test fun delayedOfficialRiseResetsStreakAndUnknownDoesNotSettle()=runBlocking{
        val loop=NativeLoop(23,listOf(true to 23,true to 24,true to 24,true to 25))
        assertTrue(DailyAggregatePass.run(loop,25).done)
        assertEquals(listOf(23,24,24,25),loop.commits)
        val uncertain=NativeLoop(10,listOf(false to 10),returning=false)
        assertEquals("daily_watch_outcome_unverified",DailyAggregatePass.run(uncertain,25).reason)
        assertTrue(uncertain.commits.isEmpty())
        assertEquals(1,uncertain.started)
    }

    @Test fun onlyExactCurrentEffectCanBeSettled(){
        val edge=DailyAggregatePass.Edge("2026-12-11","native run",19,"same nonce")
        val raw=DailyAggregatePass.edgeState(null,edge)!!
        assertNull(DailyAggregatePass.edgeState(raw,edge.copy(nonce="other")))
        assertNull(DailyAggregatePass.settleState(raw,edge.copy(nonce="other"),20,false))
        assertNull(DailyAggregatePass.settleState(raw,edge,18,false))
        assertEquals("RETURNED",DailyAggregatePass.settleState(raw,edge,19,false)?.getString("phase"))
        assertEquals("NO_INPUT",DailyAggregatePass.settleState(raw,edge,null,true)?.getString("phase"))
    }
}
