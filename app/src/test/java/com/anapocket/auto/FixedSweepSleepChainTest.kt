package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test
class FixedSweepSleepChainTest{
 @Test fun twoConsecutiveOwnNaturalSleepsEachNeedTheirOwnObservedProof(){
  val s=FixedSweepSleepChain()
  for(r in listOf("fx1","fx2")){
   s.woke(r);val w=s.watch(r,"d",0,false,true)!!;assertTrue(s.confirm(w,"d",3000,false,true,true))
   assertFalse(s.confirm(w,"d",3001,false,true,true))
  }
 }
 @Test fun noClaimAfterUserInterventionForeignOwnerSecureLockRebootOrDateTurn(){
  val s=FixedSweepSleepChain();s.woke("r");val w=s.watch("r","d",0,true,true)!!
  assertFalse(s.confirm(w,"d",3000,true,true,true));assertFalse(s.confirm(w,"next",3000,false,true,true))
  assertFalse(s.confirm(w,"d",3000,false,true,false));assertFalse(FixedSweepSleepChain().confirm(w,"d",3000,false,true,true))
  s.invalidate();assertFalse(s.confirm(w,"d",3000,false,true,true))
  assertNull(s.watch("r","d",3000,false,true))
 }
}
