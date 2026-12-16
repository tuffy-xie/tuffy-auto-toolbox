package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TomorrowReportReconciliationTest {
    @get:Rule val tmp=TemporaryFolder()
    private val path=File(System.getProperty("b18j.tm.archive"))
    private val report by lazy{JSONObject(path.listFiles()!!.single{it.name.startsWith("raw-tomorrow-")}.readText())}
    private val source by lazy{path.resolve("app-stream.log").readLines()}
    private val day="2026-12-16"
    private val target="2026-12-17"
    private val tm="TMabba1378-21f5-4cd6-9296-50f456573f25"
    private data class Case(val card:TomorrowCard,val before:JSONObject,val end:JSONObject,val routeLine:Int)
    private fun task(i:Int):JSONObject=JSONObject(source[i-1].substringAfter(" {").let{"{$it"})
    private fun cases():List<Case> = listOf(Triple(2048,2119,2142),Triple(2615,2647,2672)).map{(initial,end,route)->
        val a=task(initial);val z=task(end);val p=Cat.valueOf(a.getString("cat"))
        val original=report.getJSONArray("outcomes").let{j->(0 until j.length()).map{j.getJSONObject(it)}}
            .single{it.getString("page")==p.name&&it.getString("title")==a.getString("title")&&it.getString("result")=="PARTIAL"}
        Case(TomorrowCard(p,original.getString("title"),original.getString("period")),a,z,route)
    }
    private fun origin(c:Case)=TomorrowReportReconciliation.origin(c.card,c.before,day,target,tm,c.before.getString("runId"))!!
    /** No raw journal was exported with the noon terminal. Project a matching journal from the exact row
     * and the observed native MAX route log, so the source digest/routing branch is actually exercised. */
    private fun journal(b:MaxBoostBinding,phase:String="ROUTED",at:Long=b.adStarted+60_000)=JSONObject().put("phase",phase).put("updatedAt",at).put("binding",
        JSONObject().put("date",b.date).put("key",b.key).put("cat",b.cat).put("title",b.title).put("meters",b.meters)
            .put("adRun",b.adRun).put("adIndex",b.adIndex).put("adStarted",b.adStarted).put("reward",b.reward).put("adsDigest",b.adsDigest))

    @Test fun restoresTwoExactOriginalParticipationsInRealNoonReportButKeepsOtherUnknowns() {
        val cs=cases().associateBy{it.card}
        val rows=report.getJSONArray("outcomes")
        val old=(0 until rows.length()).map{i->
            val o=rows.getJSONObject(i)
            val c=TomorrowCard(Cat.valueOf(o.getString("page")),o.getString("title"),o.getString("period"))
            TomorrowOutcome(c,TomorrowReservePolicy.identity(c),o.getString("result"),o.getString("reason"),cs[c]?.let(::origin))
        }
        val pages=report.getJSONArray("pages").let{a->(0 until a.length()).map{val p=a.getJSONObject(it)
            TomorrowPage(Cat.valueOf(p.getString("cat")),p.getString("result"),p.getInt("videos"))}}
        val frozen=TomorrowSummary(true,target,pages,old,held=2)
        assertEquals(19,frozen.reserved);assertEquals(2,frozen.partial)
        val fixed=TomorrowReportReconciliation.reconcile(frozen){card,id->
            val c=cs.getValue(card)
            assertTrue(source[c.routeLine-1].contains("today_verified=true continue_scan=true"))
            val b=TomorrowReportReconciliation.finalBinding(card,c.end,id)!!
            MaxBoostCompletionStore.reportRouted(b,journal(b),day)
        }
        assertEquals(21,fixed.reserved);assertEquals(0,fixed.partial)
        assertEquals(2,fixed.unconfirmed);assertEquals(3,fixed.outcomes.count{it.result=="JOIN_UNCLEAR"})
        assertEquals(old.map{it.id},fixed.outcomes.map{it.id})
        assertEquals(pages,fixed.pages);assertEquals(2,fixed.held);assertFalse(fixed.complete)
        assertSame(fixed,TomorrowReportReconciliation.reconcile(fixed){_,_->error("must be idempotent")})
    }

    @Test fun rejectsOtherDateCategoryOwnerParticipationAndStaleMaxBinding(){
        val c=cases().first()
        val id=origin(c)
        assertEquals(3951L,id.mission);assertEquals(1841427957L,id.participation)
        assertNull(TomorrowReportReconciliation.origin(c.card,c.before,day,target,"TM-other",id.child))
        assertNull(TomorrowReportReconciliation.origin(c.card,c.before,day,target,tm,"CH-old"))
        assertNull(TomorrowReportReconciliation.finalBinding(c.card.copy(page=Cat.CAR),c.end,id))
        assertNull(TomorrowReportReconciliation.finalBinding(c.card.copy(period="2026/12/18"),c.end,id))
        assertNull(TomorrowReportReconciliation.finalBinding(c.card,JSONObject(c.end.toString()).put("reserveRun","TM-older"),id))
        assertNull(TomorrowReportReconciliation.finalBinding(c.card,JSONObject(c.end.toString()).put("reserveRunDay","2026-12-15"),id))
        val changed=JSONObject(c.end.toString())
        changed.getJSONArray("ads").let{it.getJSONObject(it.length()-1)}.getJSONObject("officialReceiptIdentity").put("participationId",1)
        assertNull(TomorrowReportReconciliation.finalBinding(c.card,changed,id))
        val missing=JSONObject(c.end.toString())
        missing.getJSONArray("ads").let{it.getJSONObject(it.length()-1)}.remove("officialReceiptIdentity")
        assertNull(TomorrowReportReconciliation.finalBinding(c.card,missing,id))
        val b=TomorrowReportReconciliation.finalBinding(c.card,c.end,id)!!
        assertFalse(MaxBoostCompletionStore.reportRouted(b,journal(b,phase="DISMISSED"),day))
        assertFalse(MaxBoostCompletionStore.reportRouted(b,journal(b.copy(adsDigest="old digest")),day))
        assertFalse(MaxBoostCompletionStore.reportRouted(b,journal(b.copy(adStarted=b.adStarted-1)),day))
        assertFalse(MaxBoostCompletionStore.reportRouted(b,journal(b,at=b.adStarted+86_400_000),day))
        assertTrue(MaxBoostCompletionStore.reportRouted(b,journal(b),day))
    }

    @Test fun actualRunnerKeepsOriginalAttemptUntilAfterReadOnlyRecoveryEvidence(){
        val c=cases().first()
        val id=origin(c)
        val store=TomorrowReserveStore(FileSharedPreferences(File(tmp.root,"tm.prefs")))
        var recovered=false
        var actualReservations=0
        val port=object:TomorrowPort{
            override fun stopped()=false
            override suspend fun prepare(cat:Cat)=true
            override suspend fun locked()=false
            override suspend fun unlock(beforeTap:()->Boolean)=error("no unlock")
            override suspend fun scan(cat:Cat)=listOf(c.card)
            override suspend fun open(card:TomorrowCard)=true
            override suspend fun detail()=TomorrowDetail(c.card.title,c.card.period,false,null,0,false,"",true)
            override suspend fun reserveAndBoost(card:TomorrowCard,regular:ChallengeCard):ReserveOutcome{
                actualReservations++
                return ReserveOutcome("PARTIAL","original_1of5",1,false,id)
            }
            override suspend fun recoverUntrusted(card:TomorrowCard):Boolean{
                assertEquals("PARTIAL",store.cardState(target,TomorrowReservePolicy.identity(c.card)))
                recovered=true
                store.card(target,TomorrowReservePolicy.identity(c.card),tm,"RESERVED","existing_recovery")
                return true
            }
            override fun provedRecoveredForReport(card:TomorrowCard,origin:TomorrowReportOrigin):Boolean{
                assertTrue(recovered)
                val b=TomorrowReportReconciliation.finalBinding(card,c.end,origin)?:return false
                return MaxBoostCompletionStore.reportRouted(b,journal(b),day)
            }
            override suspend fun close(){}
            override fun log(line:String){}
        }
        val cfg=AppSettings(catEnabled=Cat.values().associate{it.name to (it==Cat.BIKE)},
            catKm=Cat.values().associate{it.name to 20},anaMode=AnaMode.BOTH.name)
        val s=runBlocking{TomorrowReserveRunner(port,store,cfg,day,tm).run()}
        assertEquals(1,actualReservations);assertEquals(1,s.outcomes.size);assertEquals(1,s.reserved)
        assertEquals("DONE",s.pages.single().result);assertTrue(s.complete)
    }

    @Test fun mismatchedDuplicateUnconfirmedAndIncompletePageDoNotBecomeComplete(){
        val c=cases().first()
        val id=origin(c)
        val row=TomorrowOutcome(c.card,TomorrowReservePolicy.identity(c.card),"PARTIAL","old",id)
        val original=TomorrowSummary(true,target,listOf(TomorrowPage(c.card.page,"PARTIAL")),
            listOf(row,row.copy(result="UNCONFIRMED")))
        assertSame(original,TomorrowReportReconciliation.reconcile(original){_,_->error("ambiguous duplicate")})
        val unconfirmed=original.copy(outcomes=listOf(row.copy(result="UNCONFIRMED")))
        assertSame(unconfirmed,TomorrowReportReconciliation.reconcile(unconfirmed){_,_->error("unknown is not eligible")})
        val stopped=original.copy(outcomes=listOf(row),stoppedEarly=true)
        val withEvidence=TomorrowReportReconciliation.reconcile(stopped){_,_->true}
        assertEquals(1,withEvidence.reserved);assertEquals("PARTIAL",withEvidence.pages.single().result);assertFalse(withEvidence.complete)
    }
}

