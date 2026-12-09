package com.anapocket.auto
import org.junit.Test
import org.junit.Assert.*
import java.time.LocalDate
import java.util.UUID
class FixedSweepMoreEdgesTest{
 @Test fun screenFirstKeyguardLaterBeforeStabilityAndUserCanRevoke(){
  val s=FixedSweepSleepChain();val stable=LockScreenConfirmation();s.woke("r");val w=s.watch("r","d",1,false,true)!!
  assertFalse(stable.observe(1050,true,false));assertFalse(stable.observe(1200,true,true))
  assertFalse(stable.observe(2000,true,true));assertTrue(stable.observe(3900,true,true))
  assertTrue(s.confirm(w,"d",3900,false,true,true))
  s.woke("r2");val next=s.watch("r2","d",4000,true,true)!!;s.invalidate();assertFalse(s.confirm(next,"d",7000,false,true,true))
 }
 @Test fun futureJumpAndSystemClockCorrectionAllowTrueFutureButNeverOldDelivery(){
  val p=FixedSweepPlan;val d=LocalDate.parse("2026-12-09")
  val c=FixedSweepPlan.Config(FixedSweepPlan.Anchor(3,true),FixedSweepPlan.Anchor(720,true),"g")
  var raw:String?=null;val tokens=mutableMapOf<Long,String>()
  val b=FixedSweepBook({raw},{raw=it},{UUID.randomUUID().toString()})
  fun reset(n:Long,correct:Boolean=false){tokens.clear();b.refresh(c,n,{tokens[it.slot.at]=it.token},{_,_->},correct)}
  val first=p.at(d,840);val second=p.at(d,843)
  reset(first-1);val a=tokens.getValue(first);val initial=tokens.getValue(second);assertNotNull(b.consume(c,first,a,first))
  reset(p.at(d.plusMonths(4),600));reset(first-60_000,true)
  assertFalse(tokens.containsKey(first));assertTrue(tokens.containsKey(second));assertNotEquals(initial,tokens[second])
  assertNull(b.consume(c,second,initial,second));assertNotNull(b.consume(c,second,tokens.getValue(second),second))
 }
}
