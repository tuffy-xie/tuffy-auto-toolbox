package com.anapocket.auto

import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import org.json.JSONObject
import java.io.File

/** Private receiver: no service launch, UI acquisition, notification, device wake-up, or ledger write. */
class DayReviewReceiver:BroadcastReceiver(){
    override fun onReceive(context:Context,intent:Intent?){
        val entered=SystemClock.elapsedRealtime()
        val action=intent?.action?:return
        if(action!=DayReviewFacts.ACTION&&action !in DayReviewLocal.clockActions)return
        if(action in DayReviewLocal.clockActions)DayReviewFacts.sawClockEvent(entered)
        val app=context.applicationContext
        val id=intent.getStringExtra("localReviewId");val stage=intent.getIntExtra("localReviewStage",0)
        if(action==DayReviewFacts.ACTION&&(id.isNullOrBlank()||stage !in 1..2))return
        val receipt=goAsync()
        TomorrowReceiveReceipt.start(entered,{receipt.finish()},{
            if(action==DayReviewFacts.ACTION)DayReviewLocal.receive(app,id,stage,entered)
            else DayReviewLocal.invalidate(app,entered)
        })
    }
}

internal object DayReviewLocal{
    val clockActions=setOf(Intent.ACTION_TIME_CHANGED,Intent.ACTION_TIMEZONE_CHANGED,Intent.ACTION_BOOT_COMPLETED,Intent.ACTION_MY_PACKAGE_REPLACED)
    private val lane=TomorrowDispatchLane(SystemClock::elapsedRealtime)
    private var instance:DayReviewChain?=null
    private fun manager(c:Context)=instance?:DayReviewChain(c.getSharedPreferences("tm_day_review_local_v1",0),
        {DayReviewFacts.Time(System.currentTimeMillis(),SystemClock.elapsedRealtime())},{id,stage,at->
            if(lane.remaining()<=0L)false else try{
                val am=c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                val pi=PendingIntent.getBroadcast(c,DayReviewFacts.REQUEST,Intent(c,DayReviewReceiver::class.java)
                    .setAction(DayReviewFacts.ACTION).putExtra("localReviewId",id).putExtra("localReviewStage",stage),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                if(lane.remaining()<=0L||at<=System.currentTimeMillis())false else{
                    // Ordinary inexact non-wakeup RTC: no exact permission, idle exemption or competition for business idle quota.
                    am.set(AlarmManager.RTC,at,pi)
                    true
                }
            }catch(e:SecurityException){false}catch(e:IllegalStateException){false}
        },{java.util.UUID.randomUUID().toString()},{lane.remaining()>0L}).also{instance=it}
    private fun device(c:Context):DayReviewFacts.Device?{
        val safety=AccountSafetyStore.safeEpoch(c)?:return null
        @Suppress("DEPRECATION") val app=c.packageManager.getPackageInfo(c.packageName,0).lastUpdateTime
        @Suppress("DEPRECATION") val ana=c.packageManager.getPackageInfo(StartupPolicy.ANA,0).lastUpdateTime
        val boot=Settings.Global.getInt(c.contentResolver,Settings.Global.BOOT_COUNT,-1)
        return if(boot<0||app<=0||ana<=0)null else DayReviewFacts.Device(boot,app,ana,safety)
    }
    private fun terminalMatches(c:Context,e:DayReviewFacts.End):Boolean{
        if(!Regex("TM[0-9a-fA-F-]{36}").matches(e.run)||e.name!="tomorrow_"+e.run+"_"+e.at+".json")return false
        val f=File(File(c.getExternalFilesDir(null)?:c.filesDir,"evidence"),e.name)
        if(!f.isFile||f.length() !in 1..196608L)return false
        val bytes=f.readText(Charsets.UTF_8)
        if(DayReviewFacts.sha(bytes)!=e.fileHash)return false
        val j=JSONObject(bytes)
        return j.optString("day")==e.day&&j.optString("target")==e.target&&j.optString("run")==e.run&&
            j.optBoolean("ran")&&!j.optBoolean("complete",true)&&j.optBoolean("logFirstCommit")&&j.optBoolean("logSaved")
    }
    private fun row(c:Context,e:DayReviewFacts.End,key:String):JSONObject?{
        if(lane.remaining()<=0L)return null
        return try{ReliableLedger.existingDayReviewRow(c,e.target,key)}
        catch(e:android.database.sqlite.SQLiteException){null}
        catch(e:org.json.JSONException){null}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:IllegalStateException){if(e.message=="durable_ledger_unavailable_restart_required")null else throw e}
        catch(e:SecurityException){null}
    }
    private fun operation(entered:Long,f:()->Unit){
        try{lane.run({},{f();"done"},entered)}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:InterruptedException){Thread.currentThread().interrupt()}
        catch(e:Exception){android.util.Log.w("AnaAuto","local_tm_review unavailable:"+e.javaClass.simpleName)}
    }
    fun issueAfterExit(c:Context,o:DayReviewFacts.Origin,e:DayReviewFacts.End){
        val entered=SystemClock.elapsedRealtime()
        operation(entered){
            val s=Prefs.tomorrowSelectionForAlarm(c,lane.remaining())?:return@operation
            if(TokyoDate.of()!=e.day||s.tomorrowEpoch!=o.tmEpoch||s.reviewEpoch!=o.reviewEpoch||
                !s.settings.enabled||!s.settings.mode.tomorrow||DayReviewFacts.sha(DayReviewFacts.scope(s.settings))!=o.scope||
                AutoAccessibilityService.activeRunForRetry==e.run||CheckinRuntime.ownership.owner()?.run==e.run||
                !terminalMatches(c,e))return@operation
            val snap=TomorrowReserveLog.dayReviewSnapshot(c,e)?:return@operation
            val dev=device(c)?:return@operation
            val anchors=e.keys.distinct().take(16).mapNotNull{k->
                DayReviewFacts.anchor(row(c,e,k),e)
            }
            // No backfill: this is reachable only from this actual tagged controller's normal completion and lease release.
            manager(c).issue(o,e,snap,dev,anchors)
        }
    }
    fun receive(c:Context,id:String?,stage:Int,entered:Long)=operation(entered){
        val summary=manager(c).deliver(id,stage){j,e,anchors->
            fun exact():Boolean{
                val s=Prefs.tomorrowSelectionForAlarm(c,lane.remaining())?:return false
                val d=device(c)?:return false
                val clock=c.getSharedPreferences("tm_day_review_clock_v1",0)
                val invalidated=DayReviewFacts.clockMark()>=j.getLong("issuedMono")||
                    (clock.getInt("boot",-1)==d.boot&&clock.getLong("mono",-1)>=j.getLong("issuedMono"))
                return !invalidated&&lane.remaining()>0&&s.settings.enabled&&s.settings.mode.tomorrow&&s.tomorrowEpoch==j.optString("tmEpoch")&&
                    s.reviewEpoch==j.optString("reviewEpoch")&&DayReviewFacts.sha(DayReviewFacts.scope(s.settings))==j.optString("cfg")&&
                    d.boot==j.optInt("boot")&&d.appVersion==j.optLong("app")&&d.anaVersion==j.optLong("ana")&&d.safetyEpoch==j.optString("safety")&&
                    TomorrowReserveLog.dayReviewSnapshot(c,e)==j.optString("snapshot")&&
                    AutoAccessibilityService.activeRunForRetry!=e.run&&CheckinRuntime.ownership.owner()?.run!=e.run
            }
            if(!exact()||!terminalMatches(c,e))return@deliver DayReviewFacts.Check.INVALID
            val owner=CheckinRuntime.ownership.owner()
            val kg=c.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager?:return@deliver DayReviewFacts.Check.INVALID
            val pm=c.getSystemService(Context.POWER_SERVICE) as? PowerManager?:return@deliver DayReviewFacts.Check.INVALID
            val result=when{
                kg.isKeyguardLocked||!pm.isInteractive->DayReviewFacts.Check.TEMP_LOCKED
                AutoAccessibilityService.isRunning||owner!=null||CheckinRuntime.activeApp!=null->DayReviewFacts.Check.TEMP_OTHER
                else->DayReviewFacts.localEvidence(e,anchors,System.currentTimeMillis()){key->row(c,e,key)}
            }
            if(exact())result else DayReviewFacts.Check.INVALID
        }
        // The committed one-row per-day summary is authoritative; log is an optional local copy, no external sends.
        if(summary!=null){Logger.init(c);Logger.i("TM_DAY_LOCAL",summary)}
    }
    fun invalidate(c:Context,entered:Long){
        // Independent of the ticket/receiver lane. The in-process marker was set at actual OS entry.
        // Durability and Android process survival are not atomic. Normal monotonic/date/boot checks still apply.
        try{
            val boot=Settings.Global.getInt(c.contentResolver,Settings.Global.BOOT_COUNT,-1)
            val p=c.getSharedPreferences("tm_day_review_clock_v1",0)
            synchronized(this){if(boot>=0&&(p.getInt("boot",-1)!=boot||p.getLong("mono",-1)<entered))
                p.edit().putInt("boot",boot).putLong("mono",entered).commit()}
        }catch(e:RuntimeException){android.util.Log.w("AnaAuto","local_tm_review clock_mark_unverified")}
        operation(entered){manager(c).invalidateAt(entered)}
    }
}
