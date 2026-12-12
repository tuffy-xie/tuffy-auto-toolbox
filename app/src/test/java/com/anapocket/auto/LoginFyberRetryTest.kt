package com.anapocket.auto

import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class LoginFyberRetryTest {
    private val day="2026-12-13"
    private val key=LoginFyberRetry.Key(day,"RTsource",100L,300_125L)
    private val before=ForegroundActivityEvent(VisibleDailyCounter.HOME,StartupPolicy.ANA,21,1,90)
    private val ad=ForegroundActivityEvent(LoginFyberRetry.SDK,StartupPolicy.ANA,25,2,151)
    private val held=LoginFyberRetry().apply{changed(ad)}
    private val old=checkNotNull(held.screen(ad,"root",3))
    private val fresh=old.copy(event=ad.copy(sequence=6,atUptime=910_001))
    private val edge=MBridgePlaybackPolicy.EndCardAction()
    private fun save(block:LoginFyberRetry.First.()->Unit={}){
        val first=LoginFyberRetry.First(before,100)
        first.observe(old,151);first.block()
        held.remember(key,first,edge,300_000)
    }
    private class Clock {var at=910_000L;var clicks=0}
    private suspend fun poll(clock:Clock,t:LoginFyberRetry.Ticket?,sample:()->LoginFyberRetry.Screen?,
        home:()->Int?={21},live:()->Boolean={true},verdict:Boolean=true,exact:Boolean=true,ready:()->Boolean={true}):Boolean {
        return held.observe(945_000,t,{clock.at},live,sample,home,{p,_->
            if(!ready())false else{
                p.edge.dispatch(true,live,{exact}){enter->if(enter()){clock.clicks++;verdict}else false}
                true
            }
        },{clock.at+=it})
    }
    @Test fun realTimeoutThenScheduledRetryCanSpendOnlyOriginalUnusedEdge()=runBlocking{
        val first=LoginFyberRetry.First(before,100)
        var elapsed=0L
        val r=StartupAdSequence(object:StartupAdPort{
            override fun now()=elapsed
            override fun stopped()=false
            override fun sameDate()=true
            override suspend fun frame()=StartupAdFrame(ad=true)
            override suspend fun observedAd(){first.observe(old,elapsed)}
            override suspend fun pause(ms:Long){elapsed+=ms}
            override suspend fun close(){fail()}
        }).run(true)
        assertEquals(LoginFyberRetry.TIMEOUT,r.reason);assertEquals(300_000L,elapsed)
        held.remember(key,first,edge,elapsed)
        assertEquals(10,RoutineRetryPolicy.nextDelay("BLOCKED",r.reason,false,0,0,10,false,true))
        held.publish("retry",true)
        assertTrue(held.takeAdmission("retry"));assertFalse(held.takeAdmission("retry"))
        val c=Clock()
        assertTrue(poll(c,held.take(key),{if(c.clicks==0)fresh else null},ready={c.at>911_000}))
        assertEquals(1,c.clicks);assertTrue(edge.entered);assertNull(held.take(key))
        assertTrue(c.at<945_000)
        assertNull(LoginHistoryPolicy.credit(day,"2026/12/12","ログインボーナス","20pt"))
        assertEquals(20,LoginHistoryPolicy.credit(day,"2026/12/13","ログインボーナス","20pt"))
    }
    @Test fun legacyClaimAloneCannotCloseOrConfirm()=runBlocking{
        val row=JSONObject().put("state","UNCONFIRMED").put("date",day).put("runId",key.run)
            .put("dispatchPhase","DISPATCHED").put("adDepartureObserved",true).put("adActivity",LoginFyberRetry.SDK)
            .put("reason",LoginFyberRetry.TIMEOUT).put("startedAt",key.started).put("finishedAt",key.finished)
        assertEquals(key,LoginFyberRetry.original(row,day))
        val c=Clock()
        assertFalse(poll(c,held.take(key),{fresh}))
        assertEquals(0,c.clicks);assertEquals(945_000L,c.at)
        assertNull(LoginFyberRetry.original(row,"2026-12-14"))
        assertNull(LoginFyberRetry.original(row.put("adActivity","com.google.android.gms.ads.AdActivity"),day))
        assertNull(LoginFyberRetry.original(row.put("adActivity",LoginFyberRetry.SDK).put("state","REWARD_CONFIRMED"),day))
    }
    @Test fun enteredUnknownRefusedAndUnprovenNeverReuse()=runBlocking{
        save{attempted()};assertNull(held.take(key))
        save{observe(null,300)};assertNull(held.take(key))
        save{observe(fresh.copy(root="new"),300)};assertNull(held.take(key))
        save();assertNull(held.take(key.copy(started=1L)))
        save();val c=Clock()
        assertFalse(poll(c,held.take(key),{fresh},exact=false))
        assertEquals(0,c.clicks);assertNull(held.take(key))
        save();val d=Clock()
        assertFalse(poll(d,held.take(key),{fresh},verdict=false))
        assertEquals(1,d.clicks);assertNull(held.take(key))
        save();assertNull(held.take(key))
    }
    @Test fun replacedWindowRootCompetitionOrStopNeverSends()=runBlocking{
        for(f in listOf(fresh.copy(root="different"),fresh.copy(risk=4),
            fresh.copy(event=ad.copy(window=90)),fresh.copy(event=ad.copy(component="other")))){
            save();val c=Clock()
            assertFalse(poll(c,held.take(key),{if(c.at==910_000L)f else fresh}))
            assertEquals(0,c.clicks)
        }
        save();val c=Clock()
        assertFalse(poll(c,held.take(key),{fresh},live={false}));assertEquals(0,c.clicks)
        save();assertFalse(poll(c,held.take(key),{c.at=945_000L;fresh}));assertEquals(0,c.clicks)
        save();held.publish("manual",false);assertFalse(held.takeAdmission("manual"));assertNull(held.take(key))
    }
    @Test fun inputWithoutRealReturnFailsAndNaturalHomeIsOnlyHistoryCandidate()=runBlocking{
        save();val c=Clock()
        assertFalse(poll(c,held.take(key),{if(c.clicks==0)fresh else null},home={null}))
        assertEquals(1,c.clicks)
        val d=Clock()
        assertTrue(poll(d,null,{if(d.at<911_000)fresh else null}))
        assertEquals(0,d.clicks)
        assertFalse(StartupPolicy.loginConfirmed(true,true,false,true))
    }
    @Test fun competingAnaWindowBeforeRememberCannotBeForgotten(){
        val first=LoginFyberRetry.First(before,100)
        first.observe(old,151)
        held.changed(before);held.changed(fresh.event)
        held.remember(key,first,edge,300_000)
        assertNull(held.take(key))
    }
    @Test fun replacementAfterTakeAndBeforeLateXRevokesOriginal()=runBlocking{
        save()
        val t=checkNotNull(held.take(key))
        var attempted=0
        val c=Clock()
        val result=held.observe(945_000,t,{c.at},{true},{fresh},{null},
            {_,_->if(c.at==910_000L)false else {attempted++;true}},
            {held.changed(before);held.changed(fresh.event);c.at+=it})
        assertFalse(result);assertEquals(0,attempted);assertFalse(held.current(t))
    }
    @Test fun lockAloneDoesNotRevokeButExternalClickOrStopDoes(){
        save();val t=checkNotNull(held.take(key))
        held.changed(before.copy(pkg="com.android.systemui"));held.changed(fresh.event)
        assertTrue(held.current(t))
        held.clicked(fresh.event.window);assertFalse(held.current(t))
        val newer=checkNotNull(held.screen(fresh.event,"root",3))
        val first=LoginFyberRetry.First(before,100)
        first.observe(newer,151)
        held.remember(key,first,edge,300_000)
        val second=checkNotNull(held.take(key))
        held.invalidate();assertFalse(held.current(second))
    }
    @Test fun transientUnknownAfterCloseDoesNotLoseLaterHistoryOrRearmX()=runBlocking{
        save();val c=Clock()
        val restored=poll(c,held.take(key),{if(c.clicks==0)fresh else null},home={if(c.at<913_000)null else 21})
        assertTrue(restored);assertEquals(1,c.clicks);assertTrue(c.at>=916_250)
        assertFalse(StartupPolicy.loginConfirmed(true,true,false,true))
    }
    private fun firstSession()=LoginFyberRetry.First(before,100).apply{observe(old,151)}

    // Same two-pass protocol as Ui.exactSemanticOwned: only the final callback may touch Android.
    private fun send(first:LoginFyberRetry.First,action:MBridgePlaybackPolicy.EndCardAction=edge,
                     admitted:Boolean=true,live:()->Boolean={true},lastFence:()->Boolean={true},emit:()->Boolean)=
        first.dispatch(action,{admitted},live){check,atBoundary->
            check()&&ExistingUiInput.send(lastFence){atBoundary(check,emit)}
        }

    @Test fun lastFenceAndChangedTargetAreBothZeroInput(){
        for(i in 0..2){
            val first=firstSession()
            var checks=0
            val result=send(first,admitted=i!=0,live={++checks==1},lastFence={i!=1}){error("input")}
            assertEquals(MBridgePlaybackPolicy.CommonClose.REFUSED,result)
            assertEquals(i,checks)
            assertFalse(edge.entered)
            assertEquals(LoginFyberRetry.First.Phase.PREPARED,first.phase)
            held.remember(key,first,edge,300_000)
            assertSame(edge,held.take(key)?.edge)
        }
    }
    @Test fun dispatchedFalseThrowAndCancellationNeverRearmEvenIfNothingClosed(){
        for(i in 0..3){
            val first=firstSession()
            val action=MBridgePlaybackPolicy.EndCardAction()
            val boom=if(i==3)kotlinx.coroutines.CancellationException("cancel") else IllegalStateException("binder")
            var sends=0
            val outcome=runCatching{
                send(first,action){
                    sends++
                    assertTrue(action.entered)
                    assertEquals(LoginFyberRetry.First.Phase.INPUT_ENTERED,first.phase)
                    if(i>1)throw boom
                    i==0
                }
            }
            if(i>1)assertSame(boom,outcome.exceptionOrNull())
            else assertEquals(if(i==0)MBridgePlaybackPolicy.CommonClose.SENT else MBridgePlaybackPolicy.CommonClose.UNCERTAIN,outcome.getOrThrow())
            assertEquals(MBridgePlaybackPolicy.CommonClose.REFUSED,send(first,action){sends++;true})
            assertEquals(MBridgePlaybackPolicy.CommonClose.REFUSED,send(first,MBridgePlaybackPolicy.EndCardAction()){sends++;true})
            held.remember(key,first,action,300_000)
            assertNull(held.take(key));assertEquals(1,sends)
            assertEquals(LoginFyberRetry.First.Phase.INPUT_ENTERED,first.phase)
        }
    }
    @Test fun firstSessionThenFormalRetryOnlyForConfirmedNoInput()=runBlocking {
        for(mode in 0..3){
            val first=firstSession();val action=MBridgePlaybackPolicy.EndCardAction()
            var elapsed=0L;var sends=0;var prepares=0;var receipts=0
            val result=StartupAdSequence(object:StartupAdPort{
                override fun now()=elapsed
                override fun stopped()=false
                override fun sameDate()=true
                override suspend fun frame()=when{
                    sends==1&&mode==2->StartupAdFrame(receipt=true)
                    sends==1&&mode==3->{first.returnedToAna();StartupAdFrame(normal=true)}
                    else->StartupAdFrame(ad=true,close=!action.entered)
                }
                override suspend fun observedAd(){}
                override suspend fun pause(ms:Long){elapsed+=ms}
                override suspend fun confirmedReceipt(){receipts++;first.returnedToAna()}
                override suspend fun close(){
                    assertTrue(elapsed>=90_000)
                    prepares++
                    send(first,action,lastFence={mode!=0}){sends++;true}
                }
            }).run(true)
            assertEquals(if(mode==0)3 else 1,prepares)
            assertEquals(if(mode==0)0 else 1,sends)
            assertEquals(if(mode==2)1 else 0,receipts)
            if(mode<2){assertEquals(300_000L,elapsed);assertEquals(LoginFyberRetry.TIMEOUT,result.reason)}
            if(mode==2)assertEquals("REWARD_CONFIRMED",result.state)
            if(mode==3)assertEquals("UNCONFIRMED",result.state)
            assertEquals(when(mode){
                0->LoginFyberRetry.First.Phase.PREPARED
                1->LoginFyberRetry.First.Phase.INPUT_ENTERED
                else->LoginFyberRetry.First.Phase.ANA_RETURNED
            },first.phase)
            held.remember(key,first,action,300_000)
            val c=Clock()
            assertEquals(mode==0,poll(c,held.take(key),{if(c.clicks==0)fresh else null}))
            assertEquals(if(mode==0)1 else 0,c.clicks)
            assertNull(held.take(key))
        }
    }
    @Test fun nativeFirstPathHasNoGestureFallbackOrCrossFamilyConsumption(){
        val source=listOf(File("src/main/java/com/anapocket/auto"),File("app/src/main/java/com/anapocket/auto")).first{it.isDirectory}
        val close=File(source,"AdUiClose.kt").readText().substringAfter("fun firstLoginFyber(").substringBefore("internal fun observeOwnedDailyClose")
        assertTrue(close.contains("seen.node!=n||seen.family!=NativeOwnedAdClose.Family.FYBER"))
        assertTrue(close.contains("allowed()&&!nativeRewardRetained()"))
        assertTrue(close.contains("clickExactSemanticOwnedAtBoundary(n,owner,check,atEdge)"))
        assertTrue(close.contains("ui.clickExactSemanticOwned(n,owner,edge)"))
        assertFalse(close.contains(".tap("))
        val flow=File(source,"StartupFlow.kt").readText().substringAfter("override suspend fun close(){")
        assertTrue(flow.indexOf("close.firstLoginFyber(n,first,::existingAllowed)") in 0 until flow.indexOf("first?.attempted()"))
        assertTrue(flow.contains("thisSessionSawAd&&!blocked()&&sameDate()})return"))
    }
    @Test fun admissionAndNarrowPathOnly(){
        val source=listOf(File("src/main/java/com/anapocket/auto"),File("app/src/main/java/com/anapocket/auto")).first{it.isDirectory}
        fun src(n:String)=File(source,"$n.kt").readText()
        val service=src("AutoAccessibilityService")
        assertTrue(service.indexOf("loginFyberRetry.publish(run,retryRefusal!=null&&retryDebit!=null")>
            service.indexOf("if(result!=IndependentRetryCollision.Admission.STARTED)return result"))
        val routine=src("DailyRoutine")
        assertTrue(routine.contains("retry=svc.loginFyberRetry.takeAdmission(run)"))
        assertTrue(routine.contains("checked.ok&&checked.loginState==\"UNCONFIRMED\"&&StartupFlow(svc).reconcileLoginHistory(run,date)"))
        val startup=src("StartupFlow")
        val branch=startup.substringAfter("if(scheduledRetry&&").substringBefore("if(!allowLoginSubmission)")
        assertTrue(branch.contains("minOf(originalDeadline,until)"))
        assertTrue(branch.contains("returnTimedOutBlankLogin(run,date,prior)"))
        val body=startup.substringAfter("private suspend fun recoverFyber").substringBefore("private var pinnedSourceDay")
        for(op in listOf("beginFlow(","session(","tap(","dismissAd(","ui.back(","LoginBonusStore.save","REWARD_CONFIRMED"))
            assertFalse(op,body.contains(op))
        assertTrue(body.contains("fun clear()=synchronized(ReliableLedger)"))
        assertTrue(body.contains("OfficialAdStore.attemptsInLedger(svc,date,readOnly=true)"))
        assertFalse(body.contains("OfficialAdStore.attempts("))
        assertTrue(body.contains("observeProtectedClose()"))
        assertTrue(body.contains("NativeOwnedAdClose.Family.FYBER"))
    }
}
