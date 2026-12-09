package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.util.UUID
import org.json.JSONObject
class FixedSweepIntegrationPolicyTest {
    private val p=FixedSweepPlan
    private val d=LocalDate.parse("2026-12-09")
    private val td=FixedSweepPlan.Rail.TODAY
    private val tm=FixedSweepPlan.Rail.TOMORROW
    @Test fun ownerAlreadyHeldBeforeAppPublishedIsNeverReplaced(){
        val u=UiOwnership();val taken=u.acquire("TIKTOK","CI_1",10,1000,false)!!
        assertNull(u.reserveIdleFixed("FX"+UUID.randomUUID()));assertEquals(taken,u.owner())}
    @Test fun fixedLeaseRefusedToAllOtherWorkersAndOldCleanupCannotClearSuccessor(){
        val u=UiOwnership();val fx=u.reserveIdleFixed("FX"+UUID.randomUUID())!!
        assertNull(u.reserveIdleTomorrow("TM"+UUID.randomUUID()));assertNull(u.acquire("STEAK","CI_2",1,100,false))
        assertTrue(u.release(fx));val next=u.acquire("RAKUTEN","CI_3",2,100,false)!!
        assertFalse(u.release(fx));assertEquals(next,u.owner())}
    @Test fun fixedOwnerUsesExistingNeutralCollisionNotTomorrowStop(){
        assertEquals(IndependentRetryCollision.Wait.INDEPENDENT,IndependentRetryCollision.wait("FX"+UUID.randomUUID(),0,50,false))
        assertNull(IndependentRetryCollision.wait("FXinvalid",0,50,false))}
    @Test fun displayedCounterNotInItselfReceipt(){
        val row=JSONObject().put("date",d.toString()).put("watched",25).put("checkedAt",p.at(d,20))
            .put("source","fresh_native_reopened_entry_stable_4samples_3seconds").put("runId","AD"+UUID.randomUUID())
        assertFalse(FixedSweepEvidence.goodCounter(d.toString(),row,false))
        assertTrue(FixedSweepEvidence.goodCounter(d.toString(),row,true))
        assertFalse(FixedSweepEvidence.goodCounter(d.toString(),row.put("watched","25"),true))}
    @Test fun separateLoginReceiptRequiresActualFlagsAndCorrectDay(){
        val o=JSONObject().put("date",d.toString()).put("state","REWARD_CONFIRMED").put("rewardConfirmed",true)
            .put("completed",false).put("startedAt",p.at(d,10)).put("runId","RT"+UUID.randomUUID())
            .put("dispatchPhase","DISPATCHED").put("evidence","fresh_foreground_ANA_reward_receipt_after_reserved_login_ad")
        assertFalse(FixedSweepEvidence.goodLogin(d.toString(),o))
        assertTrue(FixedSweepEvidence.goodLogin(d.toString(),o.put("completed",true)))
        assertFalse(FixedSweepEvidence.goodLogin(d.plusDays(1).toString(),o))}
    @Test fun twoReadOnlyRailsCanAlternateWithoutStarvingActualNeededWork(){
        val verify=mapOf(td to FixedSweepPlan.State.VERIFY,tm to FixedSweepPlan.State.VERIFY)
        assertEquals(tm,p.choose(listOf(td,tm),verify,false,false,tm).run)
        assertEquals(td,p.choose(listOf(td,tm),verify,false,false,td).run)
        assertEquals(td,p.choose(listOf(td,tm),verify+(td to FixedSweepPlan.State.ACTIONABLE),false,false,tm).run)}
    @Test fun nearbyDueAreSeparateAndLaterSlotSurvivesDelayedOsCallback(){
        val cfg=FixedSweepPlan.Config(FixedSweepPlan.Anchor(3,true),FixedSweepPlan.Anchor(720,true),"g")
        val log=mutableMapOf<Long,String>();var raw:String?=null
        val b=FixedSweepBook({raw},{raw=it},{UUID.randomUUID().toString()})
        val start=p.at(d,839)
        b.refresh(cfg,start,{log[it.slot.at]=it.token},{_,_->})
        val first=p.at(d,840);val second=p.at(d,843)
        assertEquals(listOf(tm),b.consume(cfg,first,log.getValue(first),first)?.rails)
        assertNull(b.consume(cfg,second,log.getValue(second),second+FixedSweepPlan.LATE_MS+1))
        val next=p.at(d,963)
        assertEquals(listOf(td),b.consume(cfg,next,log.getValue(next),next)?.rails)}
}
