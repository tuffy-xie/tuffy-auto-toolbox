package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test
// H14 X5: 「今日任务完成」 comes only from the shared DayCompletion verdict ([complete]); the lists are shown as before.
class RoutineMessageTest {
 @Test fun incompleteListsWhatWasDoneAndWhatWasNot(){val text=RoutineMessage.render("2026-10-28",listOf("签到","徒步"),listOf("汽车"),listOf("飞机"),emptyList(),"官方8/25","已领取","网络失败",true,false);assertTrue(text.contains("已完成：签到、徒步"));assertTrue(text.contains("待完成：汽车"));assertTrue(text.contains("未开启：飞机"));assertFalse(text.contains("今日任务完成"));assertTrue(text.contains('\n'));assertFalse(text.contains("\\n"))}
 @Test fun unknownNeverBecomesCompleteOrPendingWork(){val t=RoutineMessage.render("D",listOf("徒步"),emptyList(),emptyList(),listOf("广告4次"),"官方25/25","已领取","",false,false);assertTrue(t.contains("结果待核对"));assertFalse(t.contains("今日任务完成"))}
 @Test fun missingSigninIsNotClaimed(){val t=RoutineMessage.render("D",listOf("徒步"),emptyList(),emptyList(),emptyList(),"官方25/25","未检查","",false,false);assertFalse(t.contains("今日任务完成"));assertTrue(t.contains("未检查"))}
 @Test fun onlyTheVerdictReportsComplete(){
  assertTrue(RoutineMessage.render("D",listOf("签到","徒步"),emptyList(),listOf("飞机"),emptyList(),"官方25/25","已领取","",false,true).contains("今日任务完成"))
  // The same lists without the verdict are never 「完成」.
  assertFalse(RoutineMessage.render("D",listOf("签到","徒步"),emptyList(),listOf("飞机"),emptyList(),"官方25/25","已领取","",false,false).contains("今日任务完成"))
 }
}
