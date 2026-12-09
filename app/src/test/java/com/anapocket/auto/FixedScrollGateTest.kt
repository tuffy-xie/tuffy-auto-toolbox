package com.anapocket.auto
import org.junit.Test
import org.junit.Assert.*
class FixedScrollGateTest{
 @Test fun invalidatedAfterNodeRefreshIsNotAFallbackSignal(){var enabled=true;var inputs=0
  assertTrue(runCatching{FixedScrollGate.perform({enabled},{enabled=false;true},{inputs++;false})}.isFailure);assertEquals(0,inputs)
 }
 @Test fun foreignWindowOrMissingLeaseNeverScrolls(){var count=0;for(pair in listOf(true to false,false to true)){
  assertTrue(runCatching{FixedScrollGate.perform({pair.first},{pair.second},{count++;true})}.isFailure)};assertEquals(0,count)
 }
 @Test fun ordinaryFailWhileStillScopedCanRequestExistingFallback(){
  assertFalse(FixedScrollGate.perform({true},{true},{false}));assertTrue(FixedScrollGate.perform({true},{true},{true}))
 }
}
