package com.anapocket.auto

import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.time.LocalDate
import java.time.ZoneId

class LegacyRetryServiceLossTest {
    @get:Rule val tmp=TemporaryFolder()
    private val day="2026-12-09";private val source="RT00000000-0000-4000-a000-000000000011";private val epoch="00000000-0000-4000-a000-000000000022"
    private val zone=ZoneId.of("Asia/Tokyo");private fun at(h:Int,m:Int)=LocalDate.parse(day).atTime(h,m).atZone(zone).toInstant().toEpochMilli()
    private val now=at(12,0)
    private fun file(name:String)=File(tmp.root,name)
    private fun seed(name:String,actualEpoch:String?=epoch):FileSharedPreferences{
        val p=FileSharedPreferences(file(name));val e=p.edit().putString("pending_"+day,source).putInt("count_"+day,3).putInt("nofill_count_"+day,2)
            .putString("pending_2026-12-10","next-source").putInt("count_2026-12-10",2)
        if(actualEpoch!=null)e.putString("selection_epoch_"+day,actualEpoch)
        assertTrue(e.commit());return p
    }
    private fun loss(p:SharedPreferences,received:String=epoch,entered:Long=now,clock:()->Long={now})=
        LegacyRetryServiceLoss.beforeDebit(true,p,day,source,received,entered,clock)
    private fun full(name:String)=FileSharedPreferences(file(name))
    @Test fun serviceCanDisappearAfterLegacyConnectedCheckRetiresOnlyTheOriginalWithoutChargingOrRetainingNoonPriority(){
        for(maint in listOf(false,true))for(nf in listOf(false,true)){
            val name="source-"+maint+nf;val p=seed(name)
            p.edit().putBoolean("maint_"+day,maint).putBoolean("nofill_"+day,nf).commit()
            val selection=RetrySettings(AppSettings(anaMode=AnaMode.BOTH.name),epoch)
            assertTrue(RegularRetrySelection.permits(p,day,source,selection))
            var available=true;assertTrue(available);available=false
            val evidence=LegacyRetryServiceLoss.beforeDebit(!available,p,day,source,epoch,now,{now})
            assertEquals(LegacyRetryServiceLoss.Fact.RETIRED_LOCAL_NO_DEBIT,evidence)
            val persisted=full(name);assertFalse(persisted.contains("pending_"+day))
            assertFalse(RegularRetrySelection.permits(persisted,day,source,selection))
            assertEquals(3,persisted.getInt("count_"+day,-1));assertEquals(2,persisted.getInt("nofill_count_"+day,-1))
            assertEquals(maint,persisted.getBoolean("maint_"+day,!maint));assertFalse(persisted.getBoolean("nofill_"+day,true))
            assertEquals("next-source",persisted.getString("pending_2026-12-10",null))
            val commits=p.commits;assertEquals(LegacyRetryServiceLoss.Fact.STALE_SOURCE_OR_SELECTION,loss(p));assertEquals(commits,p.commits)
        }
    }
    @Test fun nonnullFinalCheckDoesNotReadAnythingOrHoldAServiceAndHistoricalBranchesRemainLiterallyTheSame(){
        val p=seed("positive");val poison=object:SharedPreferences by p{
            override fun getString(k:String?,d:String?):String?=error("must not touch prefs")
        };val commits=p.commits
        assertNull(LegacyRetryServiceLoss.beforeDebit(false,poison,day,source,epoch,now,{error("clock")},{error("day")}))
        assertEquals(commits,p.commits)
        val base=listOf(File("src/main/java/com/anapocket/auto"),File("app/src/main/java/com/anapocket/auto")).first{it.isDirectory}
        val src=File(base,"RoutineRetry.kt").readText().replace("\r\n","\n")
        fun sha(s:String)=MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString(""){"%02x".format(it)}
        val oldServiceCheck=src.indexOf("        if(CheckinRuntime.activeApp!=null||!AutoAccessibilityService.isConnected()){")
        val flags=src.indexOf("        val waitingForService=",oldServiceCheck)
        val missing=src.indexOf("LegacyRetryServiceLoss.beforeDebit(svc==null",flags)
        val admit=src.indexOf("svc.startScheduledRoutineRetry(date",missing)
        assertTrue(oldServiceCheck>=0&&flags>oldServiceCheck&&missing>flags&&admit>missing)
        assertTrue(src.substring(missing,admit).contains("if(lost!=null)")&&src.substring(missing,admit).contains(";return}"))
        assertEquals("5f8704278015c68fd16a3c52961fc817a8465fc84e0147bbe881c8ee510befa7",sha(src.substring(oldServiceCheck,flags)))
        assertTrue(src.substring(admit).contains("debit={IndependentRetryCollision.debit("))
        assertTrue(src.substring(admit).contains("LegacyRetryServiceLoss.beforeDebit(true,p,date,sourceRun,receivedEpoch,enteredWall)"))
        for(forbidden in listOf("Scheduler.","AlarmManager","RunForegroundService.","AnaProcessRecovery.","startDailyRoutine(",".requestStop("))
            assertFalse(forbidden,File(base,"LegacyRetryServiceLoss.kt").readText().contains(forbidden))
    }
    @Test fun oldEpochOrSourceCannotClearAReplacementAndAVerifiedLegacyInitialSourceStillUsesOldEpochRule(){
        val p=seed("mismatch");val before=p.commits
        assertEquals(LegacyRetryServiceLoss.Fact.STALE_SOURCE_OR_SELECTION,loss(p,"00000000-0000-4000-a000-000000000033"));assertEquals(before,p.commits)
        p.edit().putString("pending_"+day,"new-rt").commit();val new=p.commits
        assertEquals(LegacyRetryServiceLoss.Fact.STALE_SOURCE_OR_SELECTION,loss(p));assertEquals(new,p.commits)
        assertEquals("new-rt",full("mismatch").getString("pending_"+day,null))
        val old=seed("initial",null);assertEquals(LegacyRetryServiceLoss.Fact.RETIRED_LOCAL_NO_DEBIT,loss(old,RetrySettings.INITIAL))
    }
    @Test fun malformedOrWrongFamilyNeverRetiresAndTwoCompleteButDifferentPastMarksCanStillBeSameLocalSource(){
        val p=seed("format")
        for((src,ep) in listOf("" to epoch,("TM"+source.drop(2)) to epoch,"RT-truncated" to epoch,
            source to "",source to "old-unknown",source to "00000000-0000-1000-a000-000000000022")){
            p.edit().putString("pending_"+day,src).putString("selection_epoch_"+day,ep).commit();val baseline=p.all
            assertEquals(LegacyRetryServiceLoss.Fact.UNBOUND_SOURCE_OR_SELECTION,LegacyRetryServiceLoss.beforeDebit(true,p,day,src,ep,now,{now}))
            assertEquals(baseline,p.all)
        }
        val q=seed("historical-marks");q.edit().putLong("selection_due_"+day,now-1000)
            .putLong("selection_armed_"+day,now-2000).putString("ind_source_"+day,source).putLong("ind_at_"+day,now-3000).commit()
        assertEquals(LegacyRetryServiceLoss.Fact.RETIRED_LOCAL_NO_DEBIT,loss(q));assertFalse(q.contains("pending_"+day))
    }
    @Test fun preexistingFutureMarkersAreNotProofOfAnAlarmNorAnExcuseToMoveOrCancelOne(){
        for(type in listOf("selection","collision")){
            val p=seed(type);val due=now+600000
            if(type=="selection")p.edit().putLong("selection_due_"+day,due).putLong("selection_armed_"+day,now-900).commit()
            else p.edit().putString("ind_source_"+day,source).putLong("ind_at_"+day,due).commit()
            val before=p.all;assertEquals(LegacyRetryServiceLoss.Fact.RECORDED_FUTURE_UNVERIFIED,loss(p))
            assertEquals(before,full(type).all)
        }
        val bad=seed("bad");bad.edit().putString("ind_source_"+day,"other-run").putLong("ind_at_"+day,now+1000).commit()
        val before=bad.all;assertEquals(LegacyRetryServiceLoss.Fact.INCONSISTENT_OR_CHANGED,loss(bad));assertEquals(before,full("bad").all)
    }
    @Test fun deadlineAndClockIfTheyChangeNeverRearmOrTouchTheNextDay(){
        for(t in listOf(at(22,59)+59999,at(23,0),at(23,0)+59999,at(23,1))){
            val p=seed(t.toString());p.edit().putString("ind_source_"+day,source).putLong("ind_at_"+day,t-1000).commit()
            assertEquals(LegacyRetryServiceLoss.Fact.RETIRED_LOCAL_NO_DEBIT,loss(p,entered=t,clock={t}))
            assertEquals(3,p.getInt("count_"+day,-1));assertEquals("next-source",p.getString("pending_2026-12-10",null))
        }
        val p=seed("midnight");val baseline=p.all;val n=at(23,59)+60000
        assertEquals(LegacyRetryServiceLoss.Fact.OTHER_DAY,loss(p,entered=n-1,clock={n}));assertEquals(baseline,p.all)
        assertEquals(LegacyRetryServiceLoss.Fact.CLOCK_ROLLED_BACK,loss(p,entered=now+1,clock={now}));assertEquals(baseline,p.all)
        var i=0;assertEquals(LegacyRetryServiceLoss.Fact.CLOCK_ROLLED_BACK,loss(p,clock={if(i++==0)now+50 else now}));assertEquals(baseline,p.all)
    }
    @Test fun replacementBeforeLastCheckFalseCommitAndReadFailureCannotClaimDurableSuccess(){
        val p=seed("swap");var reads=0
        val changing=object:SharedPreferences by p{
            override fun getString(k:String?,d:String?):String?{
                if(k=="pending_"+day&&++reads==2)p.edit().putString("selection_epoch_"+day,"replacement").commit()
                return p.getString(k,d)}
        }
        assertEquals(LegacyRetryServiceLoss.Fact.STALE_SOURCE_OR_SELECTION,loss(changing))
        assertEquals("replacement",full("swap").getString("selection_epoch_"+day,null))
        val failed=seed("fail");failed.failCommits=1
        assertEquals(LegacyRetryServiceLoss.Fact.STORAGE_UNVERIFIED,loss(failed));assertEquals(source,full("fail").getString("pending_"+day,null))
        assertEquals(3,failed.getInt("count_"+day,-1))
        // Another permitted result of a failed/ambiguous write: state was changed but acknowledgement is false.
        val ambiguous=seed("ambiguous")
        val reflected=object:SharedPreferences by ambiguous{
            override fun edit():SharedPreferences.Editor{
                val real=ambiguous.edit()
                return object:SharedPreferences.Editor by real{
                    override fun remove(k:String?):SharedPreferences.Editor{real.remove(k);return this}
                    override fun putBoolean(k:String?,b:Boolean):SharedPreferences.Editor{real.putBoolean(k,b);return this}
                    override fun commit():Boolean{real.commit();return false}
                }
            }
        }
        assertEquals(LegacyRetryServiceLoss.Fact.STORAGE_UNVERIFIED,loss(reflected));assertFalse(full("ambiguous").contains("pending_"+day))
        assertEquals(3,full("ambiguous").getInt("count_"+day,-1))
        val unread=object:SharedPreferences by failed{override fun getString(k:String?,d:String?):String?=throw SecurityException("unreadable")}
        assertEquals(LegacyRetryServiceLoss.Fact.STORAGE_UNVERIFIED,loss(unread))
        val cancelled=object:SharedPreferences by failed{override fun getString(k:String?,d:String?):String?=throw CancellationException("stop")}
        try{loss(cancelled);fail("cancellation swallowed")}catch(_:CancellationException){}
    }
}
