package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test
class DayFirstReservationTest {
    @Test fun anyUnconfirmedEnabledComponentAtNoonBlocksEvenOnAnIdlePhone(){
        for(mask in 0..7){
            val f=DayFirstReservation.flags(true,true,true,mask and 1!=0,mask and 2!=0,mask and 4!=0)
            assertEquals(mask==7,f.ok)
        }
    }
    @Test fun externalOfficialTwentyFiveIsADayQuotaNotASpecificViewingReceipt(){
        val now=System.currentTimeMillis();val day=TokyoDate.of(now)
        val r=org.json.JSONObject().put("date",day).put("watched",25).put("runId","AD12345678-1234-1234-1234-123456789012").put("checkedAt",now)
        for(s in listOf("fresh_native_counter_past_original_position_no_receipt_attributed","fresh_native_shared_counter_advance_between_viewings","fresh_native_shared_counter_advance_original_receipt_unattributed")){
            r.put("source",s);assertTrue(FixedSweepEvidence.dayQuota(day,r));assertFalse(FixedSweepEvidence.goodCounter(day,r,false))
            assertFalse(FixedSweepEvidence.dayQuota("2003-01-01",r));r.put("watched",24);assertFalse(FixedSweepEvidence.dayQuota(day,r));r.put("watched",25)
        }
        r.put("source","user_estimate");assertFalse(FixedSweepEvidence.dayQuota(day,r))
    }
    @Test fun disabledDoesNotCounterfeitEvidenceAndLoginHasNoSeparateSwitch(){
        val f=DayFirstReservation.flags(false,true,true,false,false,false)
        assertTrue(f.ok);assertEquals(DayFirstReservation.Flag.NOT_ENABLED,f.login)
        val g=DayFirstReservation.flags(true,false,false,false,true,false)
        assertTrue(g.ok);assertEquals(DayFirstReservation.Flag.NOT_ENABLED,g.ads)
        assertFalse(DayFirstReservation.flags(true,false,false,true,false,true).ok)
    }
    @Test fun noonBoundaryAndLateCutoffAreEntryOnlyAndOriginalTwoHourGridRemains(){
        assertFalse(DayFirstReservation.window(719,720));assertTrue(DayFirstReservation.window(720,720))
        assertTrue(DayFirstReservation.window(1320,720));assertFalse(DayFirstReservation.window(1350,720))
        assertFalse(DayFirstReservation.window(0,720));assertFalse(DayFirstReservation.window(735,737))
    }
}
