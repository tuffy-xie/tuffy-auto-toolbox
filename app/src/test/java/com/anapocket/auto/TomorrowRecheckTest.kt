package com.anapocket.auto

import java.time.OffsetDateTime
import org.junit.Assert.*
import org.junit.Test

class TomorrowRecheckTest {
    private fun at(time:String,day:Int=16)=OffsetDateTime.parse("2026-12-$day"+'T'+time+":00+09:00").toInstant().toEpochMilli()
    private val noon=12*60
    private data class Disk(var encoded:String?=null)
    private class Alarm(val disk:Disk):TomorrowRecheck.Port {
        override val process=java.util.UUID.randomUUID().toString()
        private var memory=disk.encoded
        private val writes=TomorrowRecheck.PlanWriteGuard()
        val results=ArrayDeque<Boolean>()
        val calls=mutableListOf<Pair<Set<Long>,Set<Long>>>()
        val armedTimes=mutableSetOf<Long>()
        val armed:Long? get()=armedTimes.minOrNull()
        var rejectWrite=false
        var rejectRegistration=false
        var rejectAt:Long?=null
        var durableBegan:String?=null
        var controllerReleased:String?=null
        var unknown=false
        override fun load()=TomorrowRecheck.decode(memory)
        private fun commit(raw:String?):Boolean{
            memory=raw // Android commits memory even if disk fails.
            val saved=results.removeFirstOrNull()?:!rejectWrite
            if(saved)disk.encoded=raw
            return saved
        }
        override fun ready()=writes.ready(::commit)
        override fun save(plan:TomorrowRecheck.Plan?)=
            writes.save(memory,plan?.encode(),::commit)==TomorrowRecheck.Write.SAVED
        override fun newHold(deliveredAt:Long,now:Long)=TomorrowRecheck.Hold(deliveredAt,now,
            "TM"+java.util.UUID.randomUUID().toString(),process)
        override fun progress(hold:TomorrowRecheck.Hold)=when{
            durableBegan==hold.run->TomorrowRecheck.Progress.BEGUN
            controllerReleased==hold.run->TomorrowRecheck.Progress.NOT_BEGUN
            unknown||hold.process==process->TomorrowRecheck.Progress.UNKNOWN
            else->TomorrowRecheck.Progress.NOT_BEGUN
        }
        override fun arm(previous:Set<Long>,next:Set<Long>){
            val plan=load()
            assertTrue(plan==null&&next.isEmpty()||plan!=null&&next.all{it in plan.scheduled||it==plan.hold?.deliveredAt})
            calls+=previous to next
            armedTimes.removeAll(previous-next)
            if(!rejectRegistration)armedTimes.addAll(next.filterNot{it==rejectAt})
        }
    }
    private fun noonDefers():Alarm{
        val p=Alarm(Disk())
        assertTrue(TomorrowRecheck.schedule(p,at("11:58"),noon,true))
        assertEquals(at("12:00"),p.armed)
        val claimed=TomorrowRecheck.claim(p,at("12:00"),noon,true,at("12:00"))!!
        assertTrue(TomorrowRecheck.finish(p,claimed,at("12:00"),true))
        return p
    }

    @Test fun real274DefaultSlotWouldOverwriteDeferredWakeupButReconnectKeepsOriginalDue() {
        assertEquals(at("22:30"),TomorrowAlarm.nextAt(at("12:04"),noon)) // previously the same code replaced 12:15
        val p=noonDefers()
        assertEquals(at("12:15"),p.armed)
        assertEquals(at("22:30"),p.load()!!.nominalAt)
        val restarted=Alarm(p.disk)
        repeat(2){assertTrue(TomorrowRecheck.schedule(restarted,at("12:04"),noon,true))}
        assertEquals(at("12:15"),restarted.armed)
        assertEquals(at("12:15"),restarted.load()!!.recheckAt)
        assertNull(TomorrowRecheck.claim(restarted,at("12:14"),noon,true,at("12:15")))
        assertEquals(at("12:15"),restarted.armed)
        assertNull(TomorrowRecheck.claim(restarted,at("12:15"),noon,true,at("12:00")))
        val claimed=TomorrowRecheck.claim(restarted,at("12:16"),noon,true,at("12:15"))!!
        assertNull(TomorrowRecheck.claim(restarted,at("12:16"),noon,true,at("12:15")))
        assertTrue(TomorrowRecheck.finish(restarted,claimed,at("12:16"),false))
        assertEquals(at("22:30"),restarted.armed)
    }

    @Test fun exactCoincidentNominalAndRecheckOrDelayedBothAreConsumedOnce(){
        for(delay in listOf("22:30","22:31")){
            val p=Alarm(Disk())
            assertTrue(TomorrowRecheck.schedule(p,at("11:58"),noon,true))
            val c=TomorrowRecheck.claim(p,at("22:15"),noon,true,at("12:00"))!!
            assertTrue(TomorrowRecheck.finish(p,c,at("22:15"),true))
            assertEquals(at("22:30"),p.load()!!.recheckAt)
            val c2=TomorrowRecheck.claim(p,at(delay),noon,true,at("22:30"))!!
            assertNull(c2.recheckAt)
            assertEquals(at("12:00",17),p.armed)
            assertNull(TomorrowRecheck.claim(p,at(delay),noon,true,at("22:30")))
        }
    }

    @Test fun startRefusedKeepsRegularRescanEvenIfRecheckIsLater(){
        val p=Alarm(Disk())
        TomorrowRecheck.schedule(p,at("11:58"),noon,true)
        val c=TomorrowRecheck.claim(p,at("22:20"),noon,true,at("12:00"))!!
        assertTrue(TomorrowRecheck.finish(p,c,at("22:20"),true))
        assertEquals(at("22:30"),p.armed)
        assertEquals(at("22:35"),p.load()!!.recheckAt)
        val c2=TomorrowRecheck.claim(p,at("22:30"),noon,true,at("22:30"))!!
        // If this nominal scan is also denied, it does not postpone the already valid 22:35 recheck.
        assertTrue(TomorrowRecheck.finish(p,c2,at("22:30"),true))
        assertEquals(at("22:35"),p.armed)
        val c3=TomorrowRecheck.claim(p,at("22:35"),noon,true,at("22:35"))!!
        assertTrue(TomorrowRecheck.finish(p,c3,at("22:35"),false))
        assertEquals(at("12:00",17),p.armed)
    }

    @Test fun disablingChangingSlotCrossingJstOrTooLateRejectsHistoricTicket(){
        var p=noonDefers()
        assertTrue(TomorrowRecheck.schedule(p,at("12:04"),noon,false))
        assertNull(p.armed);assertNull(p.load())
        assertNull(TomorrowRecheck.claim(p,at("12:15"),noon,false,at("12:15")))
        p=noonDefers()
        assertTrue(TomorrowRecheck.schedule(p,at("12:04"),13*60,true))
        assertEquals(at("13:00"),p.armed)
        assertNull(TomorrowRecheck.claim(p,at("12:15"),13*60,true,at("12:15")))
        p=noonDefers()
        assertNull(TomorrowRecheck.claim(p,at("23:25"),noon,true,at("12:15")))
        assertEquals(at("12:00",17),p.armed)
        p=noonDefers()
        assertNull(TomorrowRecheck.claim(p,at("00:03",17),noon,true,at("12:15")))
        assertEquals(at("12:00",17),p.armed)
        assertNull(TomorrowRecheck.claim(p,at("12:00",17),noon,true,null))
    }

    @Test fun failedWriteDoesNotDispatchAndFailedAlarmRegistrationRetainsTheOriginalTicket(){
        val p=noonDefers()
        p.rejectWrite=true
        val armCount=p.calls.size
        assertNull(TomorrowRecheck.claim(p,at("12:15"),noon,true,at("12:15")))
        assertEquals(armCount,p.calls.size)
        assertEquals(at("12:15"),p.load()!!.recheckAt)
        val cold=Alarm(p.disk)
        cold.rejectRegistration=true
        assertTrue(TomorrowRecheck.schedule(cold,at("12:04"),noon,true))
        assertNull(cold.armed)
        assertEquals(at("12:15"),cold.load()!!.recheckAt)
        cold.rejectRegistration=false
        assertTrue(TomorrowRecheck.schedule(cold,at("12:16"),noon,true))
        assertEquals(at("12:15"),cold.armed)
        assertNotNull(TomorrowRecheck.claim(cold,at("12:16"),noon,true,at("12:15")))
    }

    @Test fun oneConsumedWakeupDoesNotTurnAnActiveOwnerIntoAnEligibleAppointment(){
        val p=noonDefers()
        val c=TomorrowRecheck.claim(p,at("12:15"),noon,true,at("12:15"))!!
        assertEquals(TomorrowGateResult.Defer("another_run_active"),
            TomorrowGate.decide(AnaMode.BOTH,true,12*60+15,noon,true,true,false,false,true,false))
        assertTrue(TomorrowRecheck.finish(p,c,at("12:15"),true))
        assertEquals(at("12:30"),p.armed)
        assertEquals(at("22:30"),p.load()!!.nominalAt)
        assertNull(TomorrowRecheck.claim(p,at("12:16"),noon,true,at("12:15")))
    }
    @Test fun reconnectRetainsUndeliveredNominalButClockCorrectionCannotReopenAConsumedSlot() {
        val p=Alarm(Disk())
        assertTrue(TomorrowRecheck.schedule(p,at("11:58"),noon,true))
        assertTrue(TomorrowRecheck.schedule(p,at("12:04"),noon,true))
        assertEquals(at("12:00"),p.armed) // delivery was late, not consumed
        val claim=TomorrowRecheck.claim(p,at("12:05"),noon,true,at("12:00"))!!
        assertTrue(TomorrowRecheck.finish(p,claim,at("12:05"),false))
        val rescan=TomorrowRecheck.claim(p,at("22:30"),noon,true,at("22:30"))!!
        assertTrue(TomorrowRecheck.finish(p,rescan,at("22:31"),false))
        assertTrue(TomorrowRecheck.schedule(p,at("22:25"),noon,true))
        assertEquals(at("12:00",17),p.armed)
        assertNull(TomorrowRecheck.claim(p,at("22:30"),noon,true,at("22:30")))
    }
    @Test fun coldDeathAfterDeliveryBeforeBeginKeepsSameRunAndLaterNormalSlot(){
        val p=noonDefers()
        val delivery=TomorrowRecheck.claim(p,at("12:15"),noon,true,at("12:15"))!!
        assertEquals(at("12:15"),delivery.hold!!.deliveredAt)
        assertEquals(setOf(at("22:30")),p.armedTimes)
        assertNull(TomorrowRecheck.claim(p,at("12:15"),noon,true,at("12:15")))
        val cold=Alarm(p.disk)
        assertTrue(TomorrowRecheck.schedule(cold,at("12:17"),noon,true))
        assertEquals(setOf(at("12:15"),at("22:30")),cold.armedTimes)
        val resumed=TomorrowRecheck.claim(cold,at("12:18"),noon,true,at("12:15"))!!
        assertEquals(delivery.hold.run,resumed.hold!!.run)
        assertNotEquals(delivery.hold.process,resumed.hold.process)
        assertNull(TomorrowRecheck.claim(cold,at("12:18"),noon,true,at("12:15")))
        assertTrue(TomorrowRecheck.finish(cold,resumed,at("12:18"),false))
        assertEquals(setOf(at("22:30")),cold.armedTimes)
    }

    @Test fun exactDurableBeginAndUnknownReaderNeverCreateASecondBusinessEntry(){
        val p=noonDefers()
        val delivery=TomorrowRecheck.claim(p,at("12:15"),noon,true,at("12:15"))!!
        val cold=Alarm(p.disk)
        cold.unknown=true // malformed/unreadable existing business marker: no eager retry
        assertTrue(TomorrowRecheck.schedule(cold,at("12:17"),noon,true))
        assertEquals(setOf(at("22:30")),cold.armedTimes)
        assertNull(TomorrowRecheck.claim(cold,at("12:17"),noon,true,at("12:15")))
        cold.unknown=false
        cold.durableBegan=delivery.hold!!.run
        assertTrue(TomorrowRecheck.schedule(cold,at("12:18"),noon,true))
        assertNull(cold.load()!!.hold)
        assertNull(TomorrowRecheck.claim(cold,at("12:18"),noon,true,at("12:15")))
        assertEquals(setOf(at("22:30")),cold.armedTimes)
    }

    @Test fun failedRecheckSetCannotSwallowARealNormalAlarmAndBothDueAreClaimedOnce(){
        val p=Alarm(Disk())
        assertTrue(TomorrowRecheck.schedule(p,at("11:58"),noon,true))
        val c=TomorrowRecheck.claim(p,at("12:00"),noon,true,at("12:00"))!!
        assertEquals(setOf(at("22:30")),p.armedTimes)
        p.rejectAt=at("12:15")
        assertTrue(TomorrowRecheck.finish(p,c,at("12:00"),true))
        assertEquals(at("12:15"),p.load()!!.recheckAt)
        assertEquals(setOf(at("22:30")),p.armedTimes)
        val next=TomorrowRecheck.claim(p,at("22:30"),noon,true,at("22:30"))!!
        assertEquals(at("22:30"),next.hold!!.deliveredAt)
        assertNull(next.recheckAt)
        assertNull(TomorrowRecheck.claim(p,at("22:30"),noon,true,at("12:15")))
        assertNull(TomorrowRecheck.claim(p,at("22:30"),noon,true,at("22:30")))
        assertTrue(TomorrowRecheck.finish(p,next,at("22:31"),false))
        assertEquals(setOf(at("12:00",17)),p.armedTimes)
    }

    @Test fun failedCommitWithMemoryMutationRestoresOrHoldsUntilAConfirmedRestore(){
        val p=noonDefers()
        val original=p.disk.encoded
        val priorAlarms=p.calls.size
        p.rejectWrite=true // both original write and restoring write fail after touching memory
        assertNull(TomorrowRecheck.claim(p,at("12:15"),noon,true,at("12:15")))
        assertEquals(original,p.disk.encoded)
        assertFalse(TomorrowRecheck.schedule(p,at("12:16"),noon,true))
        assertNull(TomorrowRecheck.claim(p,at("12:16"),noon,true,at("12:15")))
        assertEquals(priorAlarms,p.calls.size)
        p.rejectWrite=false
        assertTrue(TomorrowRecheck.schedule(p,at("12:16"),noon,true))
        val resumed=TomorrowRecheck.claim(p,at("12:16"),noon,true,at("12:15"))!!
        assertEquals(at("12:15"),resumed.hold!!.deliveredAt)
        // A failed attempt with a successful restore still cannot confer an initial dispatch.
        val q=noonDefers()
        q.results.add(false);q.results.add(true)
        assertNull(TomorrowRecheck.claim(q,at("12:15"),noon,true,at("12:15")))
        assertEquals(at("12:15"),q.load()!!.recheckAt)
        assertNull(q.load()!!.hold)
        assertNotNull(TomorrowRecheck.claim(q,at("12:16"),noon,true,at("12:15")))
    }
    @Test fun sameProcessServiceReconnectNeedsProofThatOldControllerEndedBeforeBegin(){
        val p=noonDefers()
        val original=TomorrowRecheck.claim(p,at("12:15"),noon,true,at("12:15"))!!
        assertTrue(TomorrowRecheck.schedule(p,at("12:16"),noon,true))
        assertEquals(setOf(at("22:30")),p.armedTimes)
        assertNull(TomorrowRecheck.claim(p,at("12:16"),noon,true,at("12:15")))
        p.controllerReleased=original.hold!!.run
        assertTrue(TomorrowRecheck.schedule(p,at("12:17"),noon,true))
        assertEquals(setOf(at("12:15"),at("22:30")),p.armedTimes)
        val continued=TomorrowRecheck.claim(p,at("12:17"),noon,true,at("12:15"))!!
        assertEquals(original.hold.run,continued.hold!!.run)
        p.controllerReleased=null
        assertNull(TomorrowRecheck.claim(p,at("12:17"),noon,true,at("12:15")))
    }
    @Test fun admissionCarriesOriginalJstDayRunAndClosingMinuteThroughReady(){
        val accepted=at("23:20")
        val claim=TomorrowRecheck.Hold(accepted,accepted,"TM-locked","former-process")
        val permit=TomorrowRecheck.admission(claim)
        assertEquals("2026-12-16",permit.day)
        assertEquals(at("23:21"),permit.expiresAt)
        assertTrue(permit.mayBegin(at("23:21")-1,"TM-locked",false))
        assertFalse(permit.mayBegin(accepted,"TM-next",false))
        assertFalse(permit.mayBegin(accepted,"TM-locked",true))
        assertFalse(permit.mayBegin(accepted-1,"TM-locked",false))
        assertFalse(permit.mayBegin(at("23:21"),"TM-locked",false))
        assertFalse(permit.mayBegin(at("00:00",17),"TM-locked",false))
    }

    @Test fun consumedNoonWithFailedClaimSchedulesOneOriginalReassertionAndKeepsTheRealRescan(){
        val p=Alarm(Disk())
        val noonAt=at("12:00")
        assertTrue(TomorrowRecheck.schedule(p,at("11:58"),noon,true))
        p.armedTimes.remove(noonAt) // Android has really delivered the one-shot noon trigger.
        p.results.add(false);p.results.add(true) // claim fails, original restore confirmed
        assertNull(TomorrowRecheck.claim(p,noonAt,noon,true,noonAt))
        assertNull(p.load()!!.hold)
        assertEquals(noonAt,p.load()!!.recoveryAt)
        assertEquals(at("22:30"),p.load()!!.nominalAt)
        assertEquals(setOf(noonAt,at("22:30")),p.armedTimes)
        assertTrue(TomorrowRecheck.schedule(p,at("12:01"),noon,true))
        assertEquals(setOf(at("22:30")),p.calls.last().second) // routine reconnect neither reissues nor cancels saved recovery
        assertEquals(setOf(noonAt,at("22:30")),p.armedTimes)
        p.armedTimes.remove(noonAt)
        p.results.add(false);p.results.add(true)
        assertNull(TomorrowRecheck.claim(p,at("12:01"),noon,true,noonAt))
        assertEquals(setOf(at("22:30")),p.armedTimes) // consumed the recovery attempt; do not loop
        assertTrue(TomorrowRecheck.schedule(p,at("12:02"),noon,true))
        assertEquals(setOf(at("22:30")),p.armedTimes)
        assertNotNull(TomorrowRecheck.claim(p,at("22:30"),noon,true,at("22:30")))
        assertNull(p.load()!!.recoveryAt)
    }

    @Test fun failedRecoveryMarkerStillDoesNotInventAReplacement(){
        val p=Alarm(Disk())
        val noonAt=at("12:00")
        assertTrue(TomorrowRecheck.schedule(p,at("11:58"),noon,true))
        p.armedTimes.remove(noonAt)
        val armCount=p.calls.size
        p.results.add(false);p.results.add(true) // claim cannot persist
        p.results.add(false);p.results.add(false) // recovery marker and its rollback cannot persist
        assertNull(TomorrowRecheck.claim(p,noonAt,noon,true,noonAt))
        assertEquals(armCount,p.calls.size)
        assertTrue(p.armedTimes.isEmpty())
        assertNull(TomorrowRecheck.decode(p.disk.encoded)!!.recoveryAt)
        assertEquals(noonAt,TomorrowRecheck.decode(p.disk.encoded)!!.nominalAt)
    }
    @Test fun failedRescanAfterRecoveryWasOfferedDoesNotRearmTheConsumedRescanInALoop(){
        val p=Alarm(Disk())
        val noonAt=at("12:00");val eveningAt=at("22:30")
        assertTrue(TomorrowRecheck.schedule(p,at("11:58"),noon,true))
        p.armedTimes.remove(noonAt)
        p.results.add(false);p.results.add(true)
        assertNull(TomorrowRecheck.claim(p,noonAt,noon,true,noonAt))
        p.armedTimes.remove(noonAt)
        p.armedTimes.remove(eveningAt)
        p.results.add(false);p.results.add(true)
        assertNull(TomorrowRecheck.claim(p,eveningAt,noon,true,eveningAt))
        assertFalse(eveningAt in p.calls.last().second)
        assertTrue(p.armedTimes.isEmpty())
        assertEquals(noonAt,p.load()!!.recoveryAt)
        assertEquals(eveningAt,p.load()!!.nominalAt)
    }
}
