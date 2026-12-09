package com.anapocket.auto
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import org.junit.Assert.*
import org.junit.Test
class FixedPlainDispatchTest{
 private val a=FixedPlainPolicy.Before("2026-12-09","k",1,null,5,true,true,false,1,"参加する",false,false)
 @Test fun changesAfterReservationCannotTouchSameWindow()=runBlocking {
  for(changed in listOf(a.copy(mission=2),a.copy(participation=3),a.copy(offeredSpendOrAd=true),a.copy(alternative=true))){
   var clicks=0;val ok=FixedPlainDispatch.send(a,{true},{FixedPlainDispatch.Stamp(changed,9,1)},{true},{9},{10}){if(it()){clicks++;true}else false}
   assertFalse(ok);assertEquals(0,clicks)
  }
 }
 @Test fun eventBetweenFinalReadAndPhysicalInputCanStillCancel()=runBlocking{
  var e=9L;var n=0;val ok=FixedPlainDispatch.send(a,{true},{FixedPlainDispatch.Stamp(a,e,2)},{true},{e},{20}){e++;if(it()){n++;true}else false}
  assertFalse(ok);assertEquals(0,n)
 }
 @Test fun userDeselectsWhileWaitingRealSelectionMutex()=runBlocking {
  val mutex=TravelSelection.mutex
  mutex.lock();var enabled=true;var taps=0;var timestamp=0L
  val pending=kotlinx.coroutines.CoroutineScope(coroutineContext).async(start=kotlinx.coroutines.CoroutineStart.UNDISPATCHED){
   FixedPlainDispatch.send(a,{true},{FixedPlainDispatch.Stamp(a,3,timestamp)},{true},{3},{timestamp}){guard->
    TravelSelection.reserveIf({enabled}){if(guard()){taps++;true}else false}==true
   }
  }
  enabled=false;timestamp=800L;mutex.unlock()
  assertFalse(pending.await());assertEquals(0,taps)
 }
 @Test fun onceWithUnchangedFinalProof()=runBlocking{
  var n=0;assertTrue(FixedPlainDispatch.send(a,{true},{FixedPlainDispatch.Stamp(a,3,5)},{true},{3},{15}){if(it()){n++;true}else false});assertEquals(1,n)
 }
}
