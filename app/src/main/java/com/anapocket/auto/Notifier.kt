package com.anapocket.auto

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/** Local OS submission only. This cannot ask for permission or attest to delivery. */
internal object LocalNoticeDelivery {
    enum class Result { REQUEST_ACCEPTED, PERMISSION_DENIED, APP_DISABLED, SECURITY_REJECTED }
    internal fun <T> attempt(sdk:Int,permission:()->Boolean,appEnabled:()->Boolean,
        prepare:()->T,send:(T)->Result):Result = try {
        if(sdk>=Build.VERSION_CODES.TIRAMISU&&!permission())Result.PERMISSION_DENIED
        else if(!appEnabled())Result.APP_DISABLED
        else {
            val built=prepare()
            if(!appEnabled())Result.APP_DISABLED else send(built)
        }
    }catch(_:SecurityException){
        Result.SECURITY_REJECTED
    }
}

/** 完成通知：广告 / 今日挑战 / 明日预约 / 全部完成 / 部分失败需人工处理。 */
object Notifier {
    private const val CHANNEL = "ana_run"
    private const val ID_SUMMARY = 9001
    private const val ID_SERVICE = 9002

    fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL) != null) return
        val ch = NotificationChannel(CHANNEL, "执行结果", NotificationManager.IMPORTANCE_DEFAULT)
        ch.description = "自动化任务完成与失败提醒"
        nm.createNotificationChannel(ch)
    }

    private fun postLocal(ctx:Context,id:Int,build:()->Notification):Boolean {
        val manager=NotificationManagerCompat.from(ctx)
        val result=LocalNoticeDelivery.attempt(Build.VERSION.SDK_INT,
            {ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED},
            manager::areNotificationsEnabled,build){notification->
            // Preparing a notification can read disk. Check the actual runtime permission again immediately
            // at the one local submission edge, then handle a system-side revocation without retrying.
            if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.TIRAMISU&&
                ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)
                LocalNoticeDelivery.Result.PERMISSION_DENIED
            else try {
                manager.notify(id,notification)
                LocalNoticeDelivery.Result.REQUEST_ACCEPTED
            }catch(_:SecurityException){
                LocalNoticeDelivery.Result.SECURITY_REJECTED
            }
        }
        return when(result){
            LocalNoticeDelivery.Result.REQUEST_ACCEPTED->true
            LocalNoticeDelivery.Result.PERMISSION_DENIED->{Logger.w("NOTIFY","POST_NOTIFICATIONS not granted");false}
            LocalNoticeDelivery.Result.APP_DISABLED->{Logger.w("NOTIFY","notifications disabled");false}
            LocalNoticeDelivery.Result.SECURITY_REJECTED->{Logger.w("NOTIFY","local notification permission rejected at submission");false}
        }
    }

    private fun base(ctx: Context, title: String, text: String): NotificationCompat.Builder {
        val i = Intent(ctx, MainActivity::class.java)
        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags = flags or PendingIntent.FLAG_IMMUTABLE
        val pi = PendingIntent.getActivity(ctx, 0, i, flags)
        return NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_ana)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
    }

    fun recoveryNeedsReview(ctx: Context, incident: String, stage: String) {
        val location = when (stage) {
            "STARTUP" -> "签到广告"
            "ADS" -> "每日广告"
            "CHALLENGES", "MAX_BOOST" -> "出行挑战"
            "TOMORROW" -> "明日预约"
            else -> "ANA 导航"
        }
        TelegramNotifier.enqueue(ctx, "ANA_INCIDENT_" + incident,
            "$location 恢复未确认｜原因待查｜${TokyoDate.time()} JST／$incident")
    }

    fun readinessResult(ctx:Context,run:String,ok:Boolean,reason:String){
        val text=if(ok)"手机已解锁并打开ANA；未启动观看，原任务记录未改变。" else "未启动任务："+TaskFailureText.short(reason)
        ensureChannel(ctx)
        runCatching{postLocal(ctx,9004){base(ctx,if(ok)"锁屏启动自检通过" else "锁屏启动需要处理",text).build()}}
        TelegramNotifier.enqueue(ctx,"READINESS_"+run,(if(ok)"🔓 锁屏启动自检通过\n" else "⚠ 锁屏启动自检未通过\n")+text)
    }

    fun finishIssue(ctx:Context,run:String){
        val text="ANA任务结果已保存，已退出前台；自动锁屏未确认，请检查手机。"
        ensureChannel(ctx)
        runCatching{postLocal(ctx,9005){base(ctx,"任务收尾需要检查",text).build()}}
    }

    fun safetyPause(ctx:Context,row:org.json.JSONObject){
        val text="⚠ ANA任务已暂停\n"+row.optString("title")+"\n请手动处理后回Tuffy复核；已保留执行记录"
        TelegramNotifier.enqueue(ctx,"SAFETY_"+row.optString("id"),text)
        ensureChannel(ctx)
        runCatching{postLocal(ctx,9003){base(ctx,"需要人工处理",text).build()}}
    }

    fun summary(ctx: Context, o: RunOutcome) {
        ensureChannel(ctx)
        val title = when {
            o.success == 0 && o.failed == 0 && o.unconfirmed == 0 -> "本次无可执行任务"
            o.partial -> "任务部分完成，需要人工确认"
            else -> "所选任务已全部完成"
        }
        val text = "${o.short()}\n已参加/已预约 ${o.already} · 跳过 ${o.skipped}" +
            (if (o.stopped) "\n（已按请求停止）" else "") +
            "\n运行 ID: ${o.runId}"
        try {
            if(postLocal(ctx,ID_SUMMARY){base(ctx,title,text).build()})
                Logger.i("NOTIFY","summary submission accepted: $title | ${o.short()}")
        } catch (t: Throwable) {
            Logger.w("NOTIFY", "post failed: ${t.message}")
        }
    }

    fun dailyAdSummary(ctx: Context, r: DailyAdResult) {
        DailyDigest.evaluate(ctx)
        ensureChannel(ctx)
        try {
            val submitted=postLocal(ctx,ID_SUMMARY){
                val daily=DayReceiptFacts.counter(ctx,r.date)
                val title=when {
                    r.blockedReason.isNotEmpty() -> "广告任务被阻塞"
                    r.limitReached&&daily.complete -> "今日广告已核实达到 25/25"
                    r.limitReached -> "广告任务已停止：官方上限待核对"
                    r.failed > 0 || r.unconfirmed > 0 -> "广告任务部分完成，需要人工确认"
                    r.stopped -> "广告任务已停止"
                    else -> "本次广告任务已结束"
                }
                val text=TelegramText.officialDaily(r.date,daily.official,DailyAdStore.allAttempts(ctx,r.date).count{it.runId==r.runId&&it.completed},r.unconfirmed,
                    if(r.blockedReason.isNotBlank()||r.stopped)TelegramText.reason(if(r.stopped)"user_stopped" else r.blockedReason) else "")
                base(ctx,title,text).build()
            }
            if(submitted)Logger.i("NOTIFY","ad summary submission accepted: ${r.line()}")
        } catch (t: Throwable) {
            Logger.w("NOTIFY", "ad summary failed: ${t.message}")
        }
    }

    /** Every run, retry and resume posts here; Telegram only hears about the day through DailyDigest. */
    fun routineSummary(ctx:Context,runId:String,text:String){
        DailyDigest.evaluate(ctx)
        ensureChannel(ctx)
        if(postLocal(ctx,ID_SUMMARY){base(ctx,"每日流程执行结果",text).build()})
            Logger.i("NOTIFY","routine summary submission accepted run="+runId)
    }

    fun challengeSummary(ctx: Context, runId: String, result: String) {
        DailyDigest.evaluate(ctx)
        ensureChannel(ctx)
        if(postLocal(ctx,ID_SUMMARY){
                base(ctx,"挑战接取与 Boost 执行结果",result+"\n任务奖励额度变更不代表积分已到账。\n"+runId).build()
            })Logger.i("NOTIFY","challenge summary submission accepted: "+runId+" "+result)
    }

    fun storageBlocked(ctx: Context) {
        ensureChannel(ctx)
        postLocal(ctx,ID_SUMMARY){base(ctx,"广告任务已阻止启动","计数记录无法可靠读取或写入，请查看执行日志后处理。").build()}
    }

    fun scheduleVerified(ctx: Context) {
        ensureChannel(ctx)
        postLocal(ctx,ID_SUMMARY){base(ctx,"本机调度自检已触发","系统闹钟已送达；本次未启动广告。"+TokyoDate.time()+" JST").build()}
    }

    fun serviceRestored(ctx:Context){runCatching{NotificationManagerCompat.from(ctx).cancel(ID_SERVICE)}}

    fun needService(ctx: Context) {
        val text = "定时任务已触发，但无障碍服务未连接，无法操作界面。请打开应用并确认无障碍服务处于开启状态。"
        DailyDigest.alert(ctx, "ACCESSIBILITY", "⚠️ Tuffy｜需要你处理\n$text")
        ensureChannel(ctx)
        try {
            if(postLocal(ctx,ID_SERVICE){base(ctx,"需要开启无障碍服务",text).build()})
                Logger.w("NOTIFY","service-needed notification submission accepted")
        } catch (_: Throwable) {
        }
    }
}
