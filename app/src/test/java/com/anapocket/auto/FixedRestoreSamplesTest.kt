package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class FixedRestoreSamplesTest {
    private val rejected=FixedHomeGate.Result(FixedHomeGate.Why.ANA_NOT_NEUTRAL)
    private val home=FixedHomeGate.Result(FixedHomeGate.Why.READY,FixedHomeGate.Key(7,3,"launcher","Home"))

    private inner class Probe {
        var ms=0
        var until=10_000
        var reads=0
        var seq=0L
        var gap:(Int)->Boolean={false}
        var window:(Int)->Int?={null}
        var launcher:()->FixedHomeGate.Result={rejected}
        var edge:()->Boolean={true}
        fun sample(today:Boolean=true)=runBlocking {
            FixedRestoreSamples.read(today,{ms<until},{seq},{gap(ms)},
                {reads++;window(ms)}, {launcher()}, {edge()}, {ms+=180})
        }
    }

    @Test fun finalPauseNowChecksTheSecondCleanFrameWithinTheSameBudget() {
        // Baseline probes 0..1980 then waits until 2160 and drops the result.
        fun late()=Probe().apply{window={if(it>=1980)17 else null}}
        val old=late()
        assertNull(old.sample(today=false))
        assertEquals(2160,old.ms)
        val today=late()
        assertEquals(17,today.sample()?.native)
        assertEquals(2160,today.ms)
        assertEquals(12,today.reads)
    }

    @Test fun outgoingWakeOrNoRootCannotUseUpTheTwoRestoredFrames() {
        val p=Probe().apply{gap={it<2700};window={if(it>=2700)17 else null}}
        assertEquals(17,p.sample()?.native)
        assertEquals(2880,p.ms)
        assertEquals(2,p.reads)
    }

    @Test fun noSecondWakeOrLastFrameAfterOwnershipLossOrDeadline() {
        val missing=Probe().apply{gap={true}}
        assertNull(missing.sample())
        assertEquals(0,missing.reads)
        val stopped=Probe().apply{until=350;window={17}}
        assertNull(stopped.sample())
        assertEquals(1,stopped.reads)
        val late=Probe().apply{window={if(reads==2)ms=until;17}}
        assertNull(late.sample())
        val stale=Probe().apply{gap={ms=until;false};window={17}}
        assertNull(stale.sample())
        assertEquals(0,stale.reads)
    }

    @Test fun ownerOrEventsChangingDuringAReadInvalidateThePair() {
        val noisy=Probe().apply{window={seq++;17}}
        assertNull(noisy.sample())
        assertEquals(12,noisy.reads)
        val recovered=Probe().apply{window={if(reads==2)seq++;17}}
        assertEquals(17,recovered.sample()?.native)
        assertEquals(4,recovered.reads)
        val switched=Probe().apply{window={17+reads%2}}
        assertNull(switched.sample())
    }

    @Test fun oneFrameOrNonNeutralActivityCannotStandInForTwoSamples() {
        val one=Probe().apply{window={if(reads==12)17 else null}}
        assertNull(one.sample())
        val split=Probe().apply{window={if(reads%2==0)17 else null};launcher={home}}
        assertNull(split.sample())
        for(reason in listOf(FixedHomeGate.Why.SYSTEM_BLOCKS_WORKSPACE,
            FixedHomeGate.Why.WIDGET_ANCESTOR_INTERACTIVE,FixedHomeGate.Why.ANA_NOT_NEUTRAL,
            FixedHomeGate.Why.EXTERNAL_FOREGROUND,FixedHomeGate.Why.OVERLAP_UNKNOWN)) {
            val p=Probe().apply{launcher={FixedHomeGate.Result(reason)}}
            assertNull(p.sample())
            assertEquals(12,p.reads)
        }
    }

    @Test fun launcherRequiresSameKeyAndFreshEdgeAndNeverActsAsAna() {
        assertEquals(home,Probe().apply{launcher={home}}.sample()?.home)
        assertNull(Probe().apply{launcher={home};edge={false}}.sample())
        assertNull(Probe().apply{launcher={home};edge={seq++;true}}.sample())
        assertNull(Probe().apply{launcher={home.copy(key=home.key!!.copy(epoch=reads.toLong()))}}.sample())
    }

    @Test fun originalReservationRetainsImmediateFirstSampleAndNeverWaitsForHandoff() {
        val tm=Probe().apply{gap={error("TODAY only")};window={17}}
        assertEquals(17,tm.sample(today=false)?.native)
        assertEquals(180,tm.ms)
    }
}
