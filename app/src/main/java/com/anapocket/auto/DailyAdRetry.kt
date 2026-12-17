package com.anapocket.auto

import android.content.Context
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone

/**
 * User 12/17: ads that stop paying are a pause, not the end of the day (on 12/17 ad 6 paid after a reopen, 7-9 did not, and
 * the other 23 hours were lost). The daily ads come back alone, as "仅运行每日广告", after growing waits.
 */
internal object DailyAdRetryPolicy {
    val delaysMinutes=listOf(10,30,45,60,120)
    /** All automatic returns of one day together, also those that gained something. */
    const val MAX_STARTS=10
    const val BUSY_MINUTES=10
    /** [misses] returns in a row without a higher official count; [at] the next alarm, 0 for none. */
    data class Day(val date:String,val starts:Int=0,val misses:Int=0,val countAtStart:Int=-1,val at:Long=0,val over:Boolean=false)

    /** A return that raised a known count begins the waits again at 10 minutes. */
    fun ended(d:Day,count:Int?)=if(count!=null&&d.countAtStart>=0&&count>d.countAtStart)d.copy(misses=0) else d.copy(misses=d.misses+1)
    /** The next wait in minutes; null when the day's chances are used up. */
    fun delay(d:Day,nowMinute:Int):Int? =delaysMinutes.getOrNull(d.misses)
        ?.takeIf{d.starts<MAX_STARTS&&nowMinute+it<=RoutineRetryPolicy.LAST_START_MINUTE}
}

internal object DailyAdRetry {
    const val REASON="auto_recover"
    private fun sp(c:Context)=c.getSharedPreferences("ana_daily_ad_retry_v1",Context.MODE_PRIVATE)
    private fun minute()=Calendar.getInstance(TimeZone.getTimeZone("Asia/Tokyo")).let{it.get(Calendar.HOUR_OF_DAY)*60+it.get(Calendar.MINUTE)}
    private fun read(c:Context,date:String):DailyAdRetryPolicy.Day =sp(c).getString("day",null)?.let{JSONObject(it)}?.takeIf{it.getString("date")==date}
        ?.let{DailyAdRetryPolicy.Day(date,it.getInt("starts"),it.getInt("misses"),it.getInt("countAtStart"),it.getLong("at"),it.getBoolean("over"))}
        ?:DailyAdRetryPolicy.Day(date)
    private fun save(c:Context,d:DailyAdRetryPolicy.Day)=check(sp(c).edit().putString("day",JSONObject().put("date",d.date).put("starts",d.starts)
        .put("misses",d.misses).put("countAtStart",d.countAtStart).put("at",d.at).put("over",d.over).toString()).commit()){"daily_ad_retry_write_failed"}

    fun waiting(c:Context,date:String=TokyoDate.of())=read(c,date).at>0
    /** For the home page and the report; null when the ads are done or nothing was paused. */
    fun note(c:Context,date:String):String? {
        if(DailyViewingStore.read(c,date).done)return null
        val d=read(c,date)
        return when{
            d.at>0->"每日广告暂时不增加次数\n"+TokyoDate.time(d.at).substring(11,16)+" 自动再试"
            d.over->"每日广告多次恢复后仍未看满\n今天不再自动尝试"
            else->null
        }
    }

    /** The ads of [date] ended short of the official limit: wait and come back, or say once that the day's chances are gone. */
    @Synchronized fun after(c:Context,date:String,returned:Boolean=false,userStopped:Boolean=false){
        if(TokyoDate.of()!=date)return
        val now=DailyViewingStore.read(c,date);val s=Prefs.loadBlocking(c);var d=read(c,date)
        if(now.done||userStopped||!s.enabled||!s.adEnabled||AccountSafetyStore.pending(c)!=null){if(d.at>0)save(c,d.copy(at=0));return}
        if(d.over||!returned&&d.at>0)return
        if(returned)d=DailyAdRetryPolicy.ended(d,now.observed)
        val wait=DailyAdRetryPolicy.delay(d,minute())
        if(wait!=null){arm(c,d,wait);return}
        giveUp(c,d,now.observed)
    }
    private fun giveUp(c:Context,d:DailyAdRetryPolicy.Day,count:Int?){
        save(c,d.copy(at=0,over=true))
        Logger.i("ADRETRY","over count=$count starts=${d.starts} misses=${d.misses}")
        DailyDigest.alert(c,"DAILY_ADS","⚠️ Tuffy｜每日广告今天没有看满\n官方次数 "+(count?.toString()?:"—")+"/25，自动恢复了 ${d.starts} 次仍未看满，今天不再自动尝试。其他任务不受影响。")
    }
    /** Saved first: [rearm] sets an alarm that failed or was lost. */
    private fun arm(c:Context,d:DailyAdRetryPolicy.Day,minutes:Int){
        val at=System.currentTimeMillis()+minutes*60_000L
        save(c,d.copy(at=at));Scheduler.scheduleDailyAdRetry(c,at,d.date)
        Logger.i("ADRETRY","next_in=${minutes}min starts=${d.starts} misses=${d.misses}")
    }
    /** After a reboot, an update or a killed run. Setting the same alarm again changes nothing. */
    @Synchronized fun rearm(c:Context){
        val d=read(c,TokyoDate.of())
        if(d.at>0&&!AutoAccessibilityService.isRunning)Scheduler.scheduleDailyAdRetry(c,maxOf(d.at,System.currentTimeMillis()+60_000L),d.date)
    }
    @Synchronized fun revoke(c:Context){val d=read(c,TokyoDate.of());if(d.at>0)save(c,d.copy(at=0))}

    /** Only the daily ads, and only while nothing else uses or waits for the phone. */
    @Synchronized fun fire(c:Context,date:String?){
        if(date==null||TokyoDate.of()!=date)return
        val d=read(c,date);if(d.at==0L)return
        val s=Prefs.loadBlocking(c);val now=DailyViewingStore.read(c,date)
        if(now.done||!s.enabled||!s.adEnabled||AccountSafetyStore.pending(c)!=null){save(c,d.copy(at=0));return}
        // A last return cut off by a process death is not repeated.
        if(d.starts>=DailyAdRetryPolicy.MAX_STARTS||minute()>RoutineRetryPolicy.LAST_START_MINUTE){giveUp(c,d,now.observed);return}
        // `at` stays until the run ends, so a process death in between is picked up by [rearm].
        val started=!AutoAccessibilityService.isRunning&&CheckinRuntime.activeApp==null&&!CheckinRuntime.hasPending(c)&&
            AutoAccessibilityService.instance?.startDailyAds(REASON,resume=true)==true
        if(!started){arm(c,d,DailyAdRetryPolicy.BUSY_MINUTES);return}
        save(c,d.copy(starts=d.starts+1,countAtStart=now.observed?:-1))
        Logger.i("ADRETRY","start ${d.starts+1} count=${now.observed}")
    }

    /** The routine had only the ads left and they are done now: its saved result says so, without running it again. */
    fun settleRoutine(c:Context,date:String){
        val row=RoutineStore.read(c,date)?:return
        if(!DailyViewingStore.read(c,date).done||row.optString("state")!="BLOCKED"||!row.has("finishedAt")||RoutineRetry.pendingToday(c))return
        if(!DayCompletion.judge(DayCompletion.facts(c,date,Prefs.loadBlocking(c))).complete)return
        val run=row.getString("runId");val done=RoutineOutcome("DONE","今日流程已处理",emptyMap())
        RoutineStore.update(c,date,run,"ADS","LIMIT_REACHED","已完成（ANA官方上限）")
        RoutineStore.finish(c,date,run,done,RoutineSummary.build(c,date,done,run),evidenceComplete=true)
        Logger.i("ADRETRY","routine_settled run=$run")
    }
}