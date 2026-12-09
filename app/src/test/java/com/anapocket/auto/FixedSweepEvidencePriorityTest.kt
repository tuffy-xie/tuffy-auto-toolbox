package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test
class FixedSweepEvidencePriorityTest{
 @Test fun oldUnprovenSignInHistoryDoesNotConsumeAllJointSlots(){
  val td=FixedSweepPlan.Rail.TODAY;val tm=FixedSweepPlan.Rail.TOMORROW
  val waiting=FixedSweepEvidence.Facts(false,true,false,false,emptyList(),"history")
  assertEquals(FixedSweepPlan.State.VERIFY,waiting.state())
  val seen=mapOf(td to waiting.state(),tm to FixedSweepPlan.State.VERIFY)
  assertEquals(tm,FixedSweepPlan.choose(listOf(td,tm),seen,false,false,tm).run)
  assertEquals(td,FixedSweepPlan.choose(listOf(td,tm),seen,false,false,td).run)
  assertEquals(tm,FixedSweepPlan.choose(listOf(td,tm),seen+(tm to FixedSweepPlan.State.ACTIONABLE),false,false,td).run)
 }
}
