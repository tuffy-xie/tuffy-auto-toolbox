package com.anapocket.auto

import android.app.*
import android.content.*
import android.net.Uri
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Own component/notification and source-bound acknowledgement. Ordinary task FGS and STOP are untouched. */
class FixedSweepService:Service(){
    companion object {
        private data class Ack(val svc:FixedSweepService,val run:String)
        private val lock=Any()
        @Volatile private var expected:String?=null
        @Volatile private var ack:Ack?=null
        suspend fun ensure(c:Context,run:String,live:()->Boolean):Boolean{
            if(!live()||!UnifiedSweepFacts.id(run,"FX"))return false
            synchronized(lock){if(expected!=null)return false;expected=run}
            return try{
                ContextCompat.startForegroundService(c,Intent(c,FixedSweepService::class.java).putExtra("run",run))
                withTimeoutOrNull(3000){while(live()&&expected==run&&ack?.run!=run)delay(50);live()&&ack?.run==run}==true
            }catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:RuntimeException){false}
        }
        fun finish(run:String){synchronized(lock){
            if(expected!=run)return
            expected=null;val a=ack?.takeIf{it.run==run}
            if(a!=null){ack=null;a.svc.ids.release(run)?.let{a.svc.stopSelfResult(it)}}
        }}
    }
    private val ids=FixedSweepFgsIds()
    override fun onBind(i:Intent?):IBinder?=null
    override fun onStartCommand(i:Intent?,flags:Int,startId:Int):Int{
        val run=i?.getStringExtra("run").orEmpty()
        val stop=i?.action=="com.anapocket.auto.STOP_FIXED"
        var stopRun=false
        synchronized(lock){
        val live=AutoAccessibilityService.currentRunId==run&&AutoAccessibilityService.isRunning
        val choice=ids.command(startId,run,expected,live,stop)
        stopRun=stop&&live&&run==expected
        if(choice==FixedSweepFgsIds.Act.IGNORE_AND_STOP)stopSelfResult(startId)
        if(choice==FixedSweepFgsIds.Act.PUBLISH)try{
            val nm=getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            if(nm.getNotificationChannel("fixed_sweep")==null)nm.createNotificationChannel(NotificationChannel(
                "fixed_sweep","定时任务核对",NotificationManager.IMPORTANCE_LOW).apply{setShowBadge(false)})
            val cancel=PendingIntent.getService(this,0,Intent(this,FixedSweepService::class.java)
                .setAction("com.anapocket.auto.STOP_FIXED").setData(Uri.parse("tuffy-fixed://stop/"+run)).putExtra("run",run),PendingIntent.FLAG_IMMUTABLE)
            startForeground(9120,NotificationCompat.Builder(this,"fixed_sweep").setSmallIcon(R.drawable.ic_stat_ana)
                .setContentTitle("Tuffy 定时补扫").setContentText("正在核对未完成的任务").setOngoing(true)
                .addAction(0,"停止本次",cancel).build())
            ack=Ack(this,run)
        }catch(e:RuntimeException){ids.release(run);Logger.w("FIXED_SWEEP","foreground_denied "+e.javaClass.simpleName);stopSelfResult(startId)}
        }
        if(stopRun){val svc=AutoAccessibilityService.instance
            if(svc!=null)synchronized(svc){if(AutoAccessibilityService.instance===svc&&AutoAccessibilityService.currentRunId==run)svc.requestStop()}
        }
        return START_NOT_STICKY
    }
    override fun onDestroy(){synchronized(lock){if(ack?.svc===this)ack=null};super.onDestroy()}
}
