package com.anapocket.auto
import org.junit.Test
import org.junit.Assert.*
class FixedPlainPolicyTest {
 private val a=FixedPlainPolicy.Before("2026-12-09","BIKE|a",1,null,10,true,true,false,1,"参加する",false,false)
 @Test fun onlyNativeUnambiguousNoCostExactDate(){assertTrue(FixedPlainPolicy.permits(a))
  listOf(a.copy(attended=true),a.copy(alternative=true),a.copy(offeredSpendOrAd=true),a.copy(actionLabel="10ptで参加"),a.copy(periodMatches=false),
      a.copy(participation=42),a.copy(buttonCount=2),a.copy(titleMatches=false)).forEach{assertFalse(FixedPlainPolicy.permits(it))}
 }
 @Test fun sameCardAndActualParticipationIdRequired(){assertFalse(FixedPlainPolicy.same(a,a.copy(mission=2)))
  assertFalse(FixedPlainPolicy.credited(a,2,33,true,true));assertFalse(FixedPlainPolicy.credited(a,1,null,true,true))
  assertFalse(FixedPlainPolicy.credited(a,1,33,false,true));assertFalse(FixedPlainPolicy.credited(a,1,33,true,false))
  assertTrue(FixedPlainPolicy.credited(a,1,33,true,true))}
}
