package com.anapocket.auto

import java.time.OffsetDateTime
import org.junit.Assert.*
import org.junit.Test

class TomorrowRecheckTest {
    private fun at(time:String,day:Int=16)=OffsetDateTime.parse("2026-12-$day"+'T'+time+":00+09:00").toInstant().toEpochMilli()
    private val noon=12*60
    private data class Disk(var encoded:String?=null)
    private class Alarm(val disk:Disk):TomorrowRecheck.Port {
        val calls=mutableListOf<Pair<Long?,Long?>>()
        var armed:Long?=null
        var rejectWrite=false
        var rejectRegistration=false
        override fun load()=TomorrowRecheck.decode(disk.encoded)
        override fun save(plan:TomorrowRecheck.Plan?):Boolean{
            if(rejectWrite)return false
            disk.encoded=plan?.encode()
            return true
        }
        override fun arm(previous:Long?,next:Long?){
            assertEquals(next,load()?.alarmAt) // registration always references the durable identity
            calls+=previous to next
            if(!rejectRegistration)armed=next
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
        assertNotNull(TomorrowRecheck.claim(p,at("22:30"),noon,true,at("22:30")))
        assertTrue(TomorrowRecheck.schedule(p,at("22:25"),noon,true))
        assertEquals(at("12:00",17),p.armed)
        assertNull(TomorrowRecheck.claim(p,at("22:30"),noon,true,at("22:30")))
    }
}
