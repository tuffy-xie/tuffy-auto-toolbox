package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
class FixedScanOrderTest {
 @Test fun jointSlotsWhereTomorrowWinsEvenIndicesStillCoverFourSlowCategoriesAcrossColdRestart(){
  val p=FixedSweepPlan;val cfg=FixedSweepPlan.Config(FixedSweepPlan.Anchor(0,true),FixedSweepPlan.Anchor(12*60,true),"v")
  val state=FixedSweepPlan.Rail.entries.associateWith{FixedSweepPlan.State.VERIFY}
  val cats=Cat.entries.filter{!it.longDistance}.take(4);assertEquals(4,cats.size)
  val db=mutableMapOf<FixedSweepPlan.Rail,String>()
  val first=mutableListOf<Cat>()
  for(day in listOf(LocalDate.parse("2026-12-09"),LocalDate.parse("2026-12-10"))){
   p.slots(cfg,day).filter{it.rails.size==2}.forEachIndexed{index,slot->
    val firstRail=if(index%2==0)FixedSweepPlan.Rail.TOMORROW else FixedSweepPlan.Rail.TODAY
    val busy=day.dayOfMonth==9&&index==2
    val win=p.choose(slot.rails,state,busy,false,firstRail).run
    if(win!=null){
      // Durably loaded from that rail only; no reliance on memory or absolute ticket modulo.
      val previous=FixedScanCursor.decode(db[win]);val next=FixedScanCursor.order(cats,previous?.cat).first()
      val run="FX"+java.util.UUID.randomUUID()
      db[win]=FixedScanCursor.encode(FixedScanCursor.begin(previous,slot.at,run,next,true)!!)
      if(win==FixedSweepPlan.Rail.TOMORROW)first+=next
      // Budget ran out after entering that one category.
    }
   }
  }
  assertEquals(cats,first.take(4));assertEquals(cats.first(),first[4])
 }
 @Test fun refusedBeforeEnteringBurnsNoCategoryDuplicateSlotDoesNotReplaceOwner(){
  val cats=Cat.entries.filter{!it.longDistance}.take(3);val run="FX"+java.util.UUID.randomUUID()
  val a=FixedScanCursor.begin(null,123,run,cats[0],true)!!
  assertNull(FixedScanCursor.begin(a,124,"FX"+java.util.UUID.randomUUID(),cats[1],false))
  assertNull(FixedScanCursor.begin(a,123,"FX"+java.util.UUID.randomUUID(),cats[1],true))
  assertEquals(cats[1],FixedScanCursor.order(cats,a.copy().cat).first())
  val second=FixedScanCursor.begin(a,123,run,cats[1],true)!!
  assertEquals(cats[2],FixedScanCursor.order(cats,second.cat).first())
 }
}
