package com.anapocket.auto

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SharedDailyNativeEdgeTest {
    /** Actual Dec 8 nodes 33 and 43–47 from the daily-ad 9/25 no-credit capture. */
    @Test fun exactDailyPageAndClickableComposeContainerNotTheChildText() {
        val copy=listOf("広告視聴","毎日25回視聴可能！","今日の視聴済み回数：","9/25","視聴する")
        val ids=setOf(StartupPolicy.ANA+":id/collecting_view_pager")
        assertTrue(DailyWatchControlPolicy.page(9,copy,ids))
        assertFalse(DailyWatchControlPolicy.page(9,copy,emptySet()))
        assertFalse(DailyWatchControlPolicy.page(8,copy,ids))
        assertFalse(DailyWatchControlPolicy.page(9,copy+"報酬を受け取りました",ids))
        assertFalse(DailyWatchControlPolicy.page(9,copy+"今日の視聴済み回数：",ids))
        assertTrue(DailyWatchControlPolicy.exactParent("android.view.View",true,true,true,true,true,true))
        assertFalse(DailyWatchControlPolicy.exactParent("android.widget.TextView",true,false,false,true,true,false))
        assertFalse(DailyWatchControlPolicy.exactParent("android.view.View",true,true,true,false,true,true))
        assertFalse(DailyWatchControlPolicy.exactParent("android.view.View",true,true,true,true,false,true))
    }
    @Test fun dailyNineAndTwentyFiveRequireNativePaneRatherThanAnAdWithTheSameCopy(){
        fun v(text:String,kind:String,parent:Int?)=VisibleDailyCounter.Label(text,kind,false,parent)
        val genuine=listOf(v("","android.view.View",null),v("","androidx.viewpager2.widget.ViewPager2",0),
            v("広告視聴","android.widget.TextView",0),v("","android.widget.ScrollView",1),
            v("毎日25回視聴可能！","android.widget.TextView",3),v("今日の視聴済み回数：","android.widget.TextView",3),
            v("9/25","android.widget.TextView",3))
        val ids=listOf(null,StartupPolicy.ANA+":id/collecting_view_pager",null,null,null,null,null)
        fun parse(l:List<VisibleDailyCounter.Label> = genuine,n:List<String?> = ids,e:Boolean=false)=NativeDailySurface.parse(l,n,e)
        assertEquals(9,parse())
        val max=genuine.dropLast(1)+genuine.last().copy(text="25/25")
        assertEquals(25,parse(max))
        assertNull(parse(genuine.toMutableList().apply{this[3]=this[3].copy(parent=0)}))
        assertNull(parse(genuine.toMutableList().apply{this[5]=this[5].copy(parent=1)}))
        assertNull(parse(max,ids.toMutableList().apply{this[0]=StartupPolicy.ANA+":id/mbridge_video_templete_container"}))
        assertNull(parse(max,ids.toMutableList().apply{this[0]="android:id/message"}))
        assertNull(parse(max+v("報酬を受け取りました","android.widget.TextView",0),ids+listOf(null)))
        assertNull(parse(e=true))
    }
    @Test fun receiptLikeUnverifiedNativeCopyNeverWritesOrDismissesOriginal()=runBlocking{
        var calls=0
        val port=object:AdInteractionPort{
            override fun now()=10L
            override fun stopped()=false
            override suspend fun frame()=AdFrame(true,false,unverifiedNativeDailyCopy=true)
            override suspend fun receiptObserved(frame:AdFrame,before:Int){calls++}
            override suspend fun dismissReceipt(){calls++}
            override suspend fun close():Boolean{calls++;return true}
            override suspend fun state(state:AdState){calls++}
            override suspend fun pause(ms:Long){calls++}
        }
        val r=AdInteraction(port).awaitReceipt(9,previousDepartureObserved=true)
        assertEquals("native_daily_receipt_shape_unverified",r.reason)
        assertFalse(r.reward);assertFalse(r.completed);assertEquals(0,calls)
    }
    @Test fun gestureFalseAndCrashAfterArmedAreDifferentFromProvenNoEntry()=runBlocking{
        class Edge {
            val edge=AdDispatchProtocol.SemanticEdge()
            val writes=mutableListOf<String>()
            suspend fun attempt(current:Boolean,result:Boolean):Boolean=AdDispatchProtocol.dispatch({writes+=it;Unit}){
                edge.enter(current)&&result
            }
        }
        val no=Edge();assertFalse(no.attempt(false,false));assertFalse(no.edge.entered)
        val unclear=Edge();assertFalse(unclear.attempt(true,false));assertTrue(unclear.edge.entered)
        val sent=Edge();assertTrue(sent.attempt(true,true));assertTrue(sent.edge.entered)
        assertEquals(listOf("ARMED"),no.writes);assertEquals(listOf("ARMED"),unclear.writes)
        assertEquals(listOf("ARMED","DISPATCHED"),sent.writes)
        val a=AdAttempt("AD-test","2026-12-11",3,1000L,AdState.UNCONFIRMED,finishedAt=1600L,
            failureReason=OfficialLoadFailurePolicy.FRESH_GUARD_NO_INPUT,officialBefore=2,dispatchPhase="NOT_DISPATCHED",
            dispatchArmedAt=1020L,officialBinding=org.json.JSONObject().put("source","ANA_native_daily_counter_v1")
                .put("date","2026-12-11").put("runId","AD-test").put("index",3).put("startedAt",1000L)
                .put("controllerRun","RT-owner").put("observedAt",1000L).put("officialBefore",2).toString())
        assertTrue(OfficialLoadFailurePolicy.undispatched(a))
        assertFalse(OfficialLoadFailurePolicy.undispatched(a.copy(officialBinding="{}")))
        assertFalse(OfficialLoadFailurePolicy.undispatched(a.copy(index=4)))
        assertFalse(OfficialLoadFailurePolicy.undispatched(a.copy(dispatchPhase="ARMED")))
        assertFalse(OfficialLoadFailurePolicy.undispatched(a.copy(dispatchPhase="DISPATCHED")))
        assertFalse(OfficialLoadFailurePolicy.undispatched(a.copy(adDepartureObserved=true)))
        assertFalse(OfficialLoadFailurePolicy.resolved(a,emptySet()))
        assertTrue(OfficialLoadFailurePolicy.resolved(a,setOf(OfficialLoadFailurePolicy.key(a))))
        assertFalse(OfficialLoadFailurePolicy.mayReviewBlank(listOf(a),a.date,a.date,3,true,false,60_000L,emptySet(),true))
        assertTrue(OfficialLoadFailurePolicy.mayReviewBlank(listOf(a),a.date,a.date,2,true,false,60_000L,emptySet(),true))
    }
}
