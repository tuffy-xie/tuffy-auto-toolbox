package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Codex review of B9/A9 (6917dfb), local synthetic states only. */
class StateIntegrityRound9Test {
    @get:Rule val tmp = TemporaryFolder()
    private val date="2026-12-06";private val target="2026-12-07"

    /** Codex B9 (regression): an invalid 参加予約日 date is a mismatch, never "not reserved" (which led to ALREADY). */
    @Test fun anInvalidReservationDayIsAMismatch(){
        assertEquals("unreadable",TomorrowReservePolicy.reservedDay(listOf("参加予約日：2026/2/30")))
        assertNull("a label without any date keeps the earlier reading",TomorrowReservePolicy.reservedDay(listOf("参加予約日")))
        val c=TomorrowCard(Cat.WALK,"徒歩で2km移動しよう！","2026/12/7まで")
        val d=TomorrowDetail(c.title,"2026/12/7まで",true,"unreadable",1,true,"5ptに参加予約",true)
        assertEquals(TomorrowKind.MISMATCH,TomorrowReservePolicy.detail(c,d,target).kind)
    }

    /** Codex B9: the unread card of a locked read is settled only by the same title read once, on the target day. */
    private class Port(val before:List<TomorrowCard>,val after:List<TomorrowCard>):TomorrowPort {
        var unlocked=false
        override fun stopped()=false
        override suspend fun prepare(cat:Cat)=true
        override suspend fun locked()=!unlocked
        override suspend fun unlock(beforeTap:()->Boolean):UnlockTap{if(!beforeTap())return UnlockTap.REFUSED_BEFORE_TAP;unlocked=true;return UnlockTap.RETURNED}
        override suspend fun scan(cat:Cat):List<TomorrowCard>? = if(cat!=Cat.WALK)emptyList() else if(unlocked)after else before
        override suspend fun open(card:TomorrowCard)=true
        override suspend fun detail()=TomorrowDetail("徒歩で2km移動しよう！","2026/12/7まで",true,"2026-12-07",1,true,"5ptに参加予約",true)
        override suspend fun reserveAndBoost(card:TomorrowCard,regular:ChallengeCard)=ReserveOutcome("RESERVED","x",5,true)
        override suspend fun close(){}
        override fun log(line:String){}
    }
    private fun run(before:List<TomorrowCard>,after:List<TomorrowCard>,name:String):TomorrowSummary{
        val s=AppSettings(anaMode="BOTH",catEnabled=Cat.values().associate{it.name to (it==Cat.WALK)},catKm=Cat.values().associate{it.name to 5})
        return runBlocking{TomorrowReserveRunner(Port(before,after),TomorrowReserveStore(FileSharedPreferences(File(tmp.root,"$name.prefs"))),s,date,"TM").run()}
    }
    @Test fun anotherDaysSameTitleNeverSettlesAnUnreadCard(){
        val ok=TomorrowCard(Cat.WALK,"徒歩で2km移動しよう！","2026/12/7まで")
        val unread=TomorrowCard(Cat.WALK,"徒歩で3km移動しよう！",null)
        val otherDay=TomorrowCard(Cat.WALK,"徒歩で3km移動しよう！","2026/12/6まで")
        assertTrue(run(listOf(ok,unread),listOf(ok,otherDay),"a").outcomes.any{it.result=="PERIOD_UNREAD"&&it.card.title==unread.title})
        val twin1=TomorrowCard(Cat.WALK,"徒歩で3km移動しよう！","2026/12/7まで");val twin2=TomorrowCard(Cat.WALK,"徒歩で3km移動しよう！","2026/12/8まで")
        assertTrue("two same titles: which was the unread one is unknown",
            run(listOf(ok,unread),listOf(ok,twin1,twin2),"b").outcomes.any{it.result=="PERIOD_UNREAD"&&it.card.title==unread.title})
    }

    /** Codex B9: the digest's ✅ needs this day's own final DONE, fully written. */
    @Test fun theDigestNeedsAFullyWrittenFinalDone(){
        val done=JSONObject().put("date",date).put("state","DONE").put("finishedAt",1L)
        assertTrue(DigestPolicy.routineFinished(done,date))
        assertFalse(DigestPolicy.routineFinished(JSONObject(done.toString()).put("state","PARTIALLY_COMPLETED"),date))
        assertFalse("half-written final",DigestPolicy.routineFinished(JSONObject(done.toString()).apply{remove("finishedAt")},date))
        assertFalse(DigestPolicy.routineFinished(JSONObject(done.toString()).put("date","2026-12-05"),date))
        assertFalse(DigestPolicy.routineFinished(JSONObject(done.toString()).apply{remove("date")},date))
        assertFalse(DigestPolicy.routineFinished(null,date))
    }

    /** Codex B9: a result changed by the last check never keeps the finished-looking summary. */
    @Test fun aChangedResultGetsItsOwnSummary(){
        val s=RoutineFinalPolicy.changedSummary(RoutineOutcome("STOPPED","收尾前已按请求停止",emptyMap()))
        assertTrue(s.contains("STOPPED"));assertFalse(s.contains("今日流程已处理"))
    }
}
