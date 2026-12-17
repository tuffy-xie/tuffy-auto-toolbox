package com.anapocket.auto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.work.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.URL
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection

/**
 * The phone's small status report: one JSON file in a private GitHub repository, where a scheduled script (no AI) opens an
 * Issue for a problem or for silence. It only reads Tuffy's records and never starts, stops or changes a task.
 */
data class CloudProblem(val kind:String,val text:String)

/** A task's planned time of today and whether it has begun. */
data class CloudTask(val title:String,val plannedAt:Long,val begun:Boolean)

object CloudStatusPolicy {
    private const val MIN=60_000L
    /** A planned task that has not begun this long after its time did not start. */
    const val START_GRACE_MS=10*MIN
    const val RUNNING_EVERY_MS=20*MIN
    const val IDLE_EVERY_MS=180*MIN
    /** Only a fine-grained token (it can be limited to the one repository). */
    fun tokenValid(t:String)=Regex("^github_pat_[A-Za-z0-9_]{20,255}$").matches(t)
    /**
     * What needs a look. A stopped run counts when nothing will retry it or when its retry stopped too ([retries] today);
     * an unfinished day or check-in only after the day's report went out. Nothing is raised for work still going on.
     */
    fun problems(connected:Boolean,safety:String?,busy:Boolean,routineState:String?,routineDetail:String,retryQueued:Boolean,retries:Int,
                 userStopped:Boolean,digestSent:Boolean,ana:DigestAna?,apps:List<DigestApp>,tasks:List<CloudTask>,now:Long):List<CloudProblem> {
        val out=mutableListOf<CloudProblem>()
        if(!connected)out.add(CloudProblem("ACCESSIBILITY","无障碍服务没有连接，任务无法执行"))
        if(safety!=null)out.add(CloudProblem("ACCOUNT_SAFETY","ANA 账号保护：$safety"))
        if(!busy){
            tasks.filter{!it.begun&&now>=it.plannedAt+START_GRACE_MS}.takeIf{it.isNotEmpty()}
                ?.let{late->out.add(CloudProblem("NOT_STARTED","到点没有启动："+late.joinToString("、"){it.title}))}
            if(routineState=="RUNNING")out.add(CloudProblem("INTERRUPTED","今日任务运行中断"))
            else if(!userStopped&&routineState in setOf("BLOCKED","STOPPED")&&(!retryQueued||retries>0))
                out.add(CloudProblem("ANA_STOPPED","今日任务异常结束"+(if(retryQueued)"，重试后仍然停止" else "，不再自动重试")+"："+routineDetail))
            else if(digestSent&&ana!=null&&!ana.done&&routineState!=null)out.add(CloudProblem("ANA_UNFINISHED","今日任务未完成："+ana.reason))
        }
        apps.filter{it.hold||digestSent&&it.finished&&it.open.isNotEmpty()}
            .forEach{out.add(CloudProblem("CHECKIN",it.title+"："+if(it.hold)"需要人工验证" else it.open.joinToString("、")))}
        return out
    }
    /** When the phone looks again by itself: during a run, right after the next planned start, or after three quiet hours. */
    fun nextCheck(now:Long,busy:Boolean,planned:List<Long>):Long=if(busy)now+RUNNING_EVERY_MS else
        minOf(now+IDLE_EVERY_MS,planned.filter{it+START_GRACE_MS>=now}.minOfOrNull{it+START_GRACE_MS+2*MIN}?:Long.MAX_VALUE)
    /** The promise the cloud checks: no report by then means the phone, its network or Tuffy is down. */
    fun nextReportBy(nextCheck:Long)=nextCheck+25*MIN
    fun due(fingerprint:String,lastFingerprint:String?,nextAt:Long,now:Long)=fingerprint!=lastFingerprint||now>=nextAt
    /** The last lines; the log itself is already redacted line by line. */
    fun tail(raw:String)=raw.lineSequence().drop(1).filter{it.isNotBlank()}.map{it.take(400)}.toList().takeLast(250)
}
object CloudStatus {
    private const val API="https://api.github.com/repos/tuffy-xie/tuffy-monitor/contents/status/latest.json"
    private const val ALIAS="com.anapocket.auto.tuffy_cloud_v1"
    private fun sp(c:Context)=c.getSharedPreferences("tuffy_cloud_v1",Context.MODE_PRIVATE)
    private fun key():SecretKey {
        val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        return (store.getKey(ALIAS,null) as? SecretKey)?:KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply{
            init(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())}.generateKey()
    }
    fun save(c:Context,token:String) {
        require(CloudStatusPolicy.tokenValid(token))
        val text=Cipher.getInstance("AES/GCM/NoPadding").run{init(Cipher.ENCRYPT_MODE,key())
            val body=doFinal(token.toByteArray());Base64.encodeToString(iv,Base64.NO_WRAP)+":"+Base64.encodeToString(body,Base64.NO_WRAP)}
        check(sp(c).edit().putString("token",text).commit())
    }
    private fun token(c:Context):String {
        val p=sp(c).getString("token","").orEmpty().split(":");if(p.size!=2)return ""
        return Cipher.getInstance("AES/GCM/NoPadding").run{init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,Base64.decode(p[0],Base64.NO_WRAP)))
            String(doFinal(Base64.decode(p[1],Base64.NO_WRAP)))}
    }
    fun configured(c:Context)=sp(c).contains("token")
    fun clear(c:Context){check(sp(c).edit().clear().commit())}
    fun label(c:Context)=sp(c).getString("status",null)?:if(configured(c))"已保存，等待上报" else "未开启"
    private fun label(c:Context,text:String)=sp(c).edit().putString("status",text).apply()

    /** When a run starts or ends and once an hour; the short delay lets the retry decision settle and joins calls close together. */
    fun check(c:Context){runCatching{
        if(!configured(c))return
        WorkManager.getInstance(c).enqueueUniqueWork("tuffy_cloud_status",ExistingWorkPolicy.REPLACE,OneTimeWorkRequestBuilder<CloudStatusWorker>()
            .setInitialDelay(30,TimeUnit.SECONDS).setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,2,TimeUnit.MINUTES).build())
    }}

    private fun logTail():List<String> = runCatching{
        RandomAccessFile(File(Logger.path()),"r").use{f->
            val size=minOf(f.length(),600_000L).toInt();f.seek(f.length()-size)
            CloudStatusPolicy.tail(String(ByteArray(size).also{b->f.readFully(b)},Charsets.UTF_8))}
    }.getOrDefault(emptyList())

    /** Looks again at [at] even if nothing else happens (the hourly digest check is the fallback). */
    private fun lookAgain(c:Context,at:Long,now:Long){
        WorkManager.getInstance(c).enqueueUniqueWork("tuffy_cloud_next",ExistingWorkPolicy.REPLACE,OneTimeWorkRequestBuilder<CloudNextWorker>()
            .setInitialDelay((at-now).coerceAtLeast(60_000L),TimeUnit.MILLISECONDS).build())
    }
    private fun todayAt(hour:Int,minute:Int,now:Long)=DailySchedulePolicy.next(hour,minute,now).let{next->
        (next-86_400_000L).takeIf{TokyoDate.of(it)==TokyoDate.of(now)}?:next}
    /** Today's planned tasks, from the same settings the alarms use. */
    private fun tasks(c:Context,date:String,now:Long):List<CloudTask>{
        val s=Prefs.loadBlocking(c);val out=mutableListOf<CloudTask>()
        if(s.enabled&&s.mode.today)out.add(CloudTask("今日任务",todayAt(s.hour,s.minute,now),RoutineStore.read(c,date)!=null))
        for(app in CheckinApp.entries){val st=CheckinStore(c,app);val k=st.config()
            if(k.enabled)out.add(CloudTask(app.title+"签到",todayAt(k.hour,k.minute,now),st.all(date).isNotEmpty()||st.hold().isNotBlank()))}
        if(s.enabled&&s.mode.tomorrow){val start=TomorrowWindowPolicy.start(s.tomorrowHour,s.tomorrowMinute)
            out.add(CloudTask("明日预约",todayAt(start/60,start%60,now),TomorrowReserveLog.line(c,date)!=null))}
        return out
    }

    /** True when nothing is left to send. [test] sends a marked test problem so the whole chain can be seen working. */
    suspend fun upload(c:Context,test:Boolean):Boolean = withContext(Dispatchers.IO) {
        val date=TokyoDate.of();val now=System.currentTimeMillis();val p=sp(c)
        val ana=DailyDigest.ana(c,date);val apps=CheckinApp.entries.mapNotNull{DailyDigest.app(c,date,it)}
        val routine=RoutineStore.read(c,date);val safety=AccountSafetyStore.pending(c)?.optString("title")
        val run=if(AutoAccessibilityService.isRunning)AutoAccessibilityService.currentRunId else CheckinRuntime.activeApp?.name.orEmpty()
        val busy=run.isNotBlank();val tasks=tasks(c,date,now)
        val found=if(test)listOf(CloudProblem("TEST","手机测试上报，不是真实故障")) else CloudStatusPolicy.problems(
            AutoAccessibilityService.isConnected(),safety,busy,routine?.optString("state"),
            TaskFailureText.short(routine?.optString("detail").orEmpty()),RoutineRetry.pendingToday(c)||DailyAdRetry.waiting(c,date),RoutineRetry.startedToday(c),
            routine!=null&&AnaProcessRecovery.userStoppedRun(c)==routine.optString("runId"),DailyDigest.sent(c,date),ana,apps,tasks,now)
        val print=listOf(date,run,routine?.optString("runId"),routine?.optString("state"),DailyDigest.sent(c,date),ana?.done,found).joinToString("|")
        if(!test&&!CloudStatusPolicy.due(print,p.getString("print",null),p.getLong("next",0),now))return@withContext true
        val planned=tasks.filter{!it.begun}.map{it.plannedAt}+tasks.map{it.plannedAt+86_400_000L}
        val next=CloudStatusPolicy.nextCheck(now,busy,planned)
        val body=JSONObject().put("schema",2).put("at",now).put("atJst",date+" "+TokyoDate.time()).put("date",date)
            .put("nextReportBy",CloudStatusPolicy.nextReportBy(next)).put("running",run.take(2).takeIf{busy}?:"")
            .put("version",BuildConfig.VERSION_NAME).put("summary",DigestPolicy.render(date,ana,apps,safety))
            .put("problems",JSONArray(found.map{JSONObject().put("kind",it.kind).put("text",LogRedaction.line(it.text))}))
        routine?.optJSONObject("steps")?.let{steps->body.put("steps",JSONObject().also{o->steps.keys().forEach{k->
            val v=steps.getJSONObject(k);o.put(k,v.optString("state")+" "+LogRedaction.line(v.optString("detail")).take(300))}})}
        if(found.isNotEmpty()&&!test)body.put("log",JSONArray(logTail()))
        val code=runCatching{put(token(c),body.toString())}.getOrDefault(0)
        val ok=code in 200..201
        if(ok&&!test){p.edit().putString("print",print).putLong("next",next).apply();lookAgain(c,next,now)}
        label(c,when{ok->"上报成功 · "+TokyoDate.time();code==401||code==403||code==404->"令牌无效或没有写入权限（$code）";else->"上报失败，稍后重试（$code）"})
        Logger.i("CLOUD","status upload code=$code busy=$busy problems="+found.joinToString(","){it.kind})
        ok
    }    /** Failures report the code only: no token, URL or response text ever reaches the log. */
    private fun put(token:String,text:String):Int {
        fun call(method:String,body:ByteArray?):Pair<Int,String> {
            val conn=URL(API).openConnection() as HttpsURLConnection
            try{
                conn.requestMethod=method;conn.connectTimeout=10_000;conn.readTimeout=20_000;conn.instanceFollowRedirects=false
                conn.setRequestProperty("Authorization","Bearer $token");conn.setRequestProperty("Accept","application/vnd.github+json")
                conn.setRequestProperty("User-Agent","tuffy-status")
                if(body!=null){conn.doOutput=true;conn.outputStream.use{it.write(body)}}
                val code=conn.responseCode
                return code to if(code in 200..299)conn.inputStream.bufferedReader().use{it.readText()} else ""
            }finally{conn.disconnect()}
        }
        val (code,old)=call("GET",null)
        if(code!=200&&code!=404)return code
        val req=JSONObject().put("message","status").put("content",Base64.encodeToString(text.toByteArray(),Base64.NO_WRAP))
        if(code==200)req.put("sha",JSONObject(old).getString("sha"))
        return call("PUT",req.toString().toByteArray()).first
    }
}

class CloudStatusWorker(ctx:Context,params:WorkerParameters):CoroutineWorker(ctx,params){
    override suspend fun doWork():Result {
        // Right after a process start the accessibility service needs a moment to reconnect.
        if(!AutoAccessibilityService.isConnected())delay(90_000)
        val done=try{CloudStatus.upload(applicationContext,false)}catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){Logger.w("CLOUD","status build failed "+e.javaClass.simpleName);false}
        return if(done||runAttemptCount>=4)Result.success() else Result.retry()
    }
}

/** Only asks for a fresh look; [CloudStatusWorker] decides whether anything is sent. */
class CloudNextWorker(ctx:Context,params:WorkerParameters):Worker(ctx,params){
    override fun doWork():Result{CloudStatus.check(applicationContext);return Result.success()}
}
