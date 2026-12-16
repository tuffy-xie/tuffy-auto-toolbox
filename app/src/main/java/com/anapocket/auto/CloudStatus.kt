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

object CloudStatusPolicy {
    const val HEARTBEAT_MS=5*60*60_000L
    /** Only a fine-grained token (it can be limited to the one repository). */
    fun tokenValid(t:String)=Regex("^github_pat_[A-Za-z0-9_]{20,255}$").matches(t)
    /**
     * What needs a look. A stopped run counts only when no retry is queued; an unfinished day or check-in only after the
     * day's report went out, so nothing is raised while the phone still works on it.
     */
    fun problems(connected:Boolean,safety:String?,running:Boolean,routineState:String?,routineDetail:String,retryQueued:Boolean,
                 userStopped:Boolean,digestSent:Boolean,ana:DigestAna?,apps:List<DigestApp>):List<CloudProblem> {
        val out=mutableListOf<CloudProblem>()
        if(!connected)out.add(CloudProblem("ACCESSIBILITY","无障碍服务没有连接，任务无法执行"))
        if(safety!=null)out.add(CloudProblem("ACCOUNT_SAFETY","ANA 账号保护：$safety"))
        if(!running&&!userStopped&&!retryQueued&&routineState in setOf("BLOCKED","STOPPED"))
            out.add(CloudProblem("ANA_STOPPED","今日任务停止，且不再自动重试：$routineDetail"))
        else if(!running&&digestSent&&ana!=null&&!ana.done)out.add(CloudProblem("ANA_UNFINISHED","今日任务未完成："+ana.reason))
        apps.filter{it.hold||digestSent&&(!it.finished||it.open.isNotEmpty())}
            .forEach{out.add(CloudProblem("CHECKIN",it.title+"："+when{it.hold->"需要人工验证";!it.finished->"今天还没执行";else->it.open.joinToString("、")}))}
        return out
    }
    fun due(fingerprint:String,lastFingerprint:String?,lastAt:Long,now:Long)=fingerprint!=lastFingerprint||now-lastAt !in 0 until HEARTBEAT_MS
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

    /** After every run and once an hour; the short delay lets the retry decision settle and joins calls close together. */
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

    /** True when nothing is left to send. [test] sends a marked test problem so the whole chain can be seen working. */
    suspend fun upload(c:Context,test:Boolean):Boolean = withContext(Dispatchers.IO) {
        val date=TokyoDate.of();val now=System.currentTimeMillis();val p=sp(c)
        val ana=DailyDigest.ana(c,date);val apps=CheckinApp.entries.mapNotNull{DailyDigest.app(c,date,it)}
        val routine=RoutineStore.read(c,date);val safety=AccountSafetyStore.pending(c)?.optString("title")
        val found=if(test)listOf(CloudProblem("TEST","手机测试上报，不是真实故障")) else CloudStatusPolicy.problems(
            AutoAccessibilityService.isConnected(),safety,AutoAccessibilityService.isRunning,routine?.optString("state"),
            TaskFailureText.short(routine?.optString("detail").orEmpty()),RoutineRetry.pendingToday(c),
            routine!=null&&AnaProcessRecovery.userStoppedRun(c)==routine.optString("runId"),DailyDigest.sent(c,date),ana,apps)
        val print=listOf(date,routine?.optString("runId"),routine?.optString("state"),DailyDigest.sent(c,date),ana?.done,found).joinToString("|")
        if(!test&&!CloudStatusPolicy.due(print,p.getString("print",null),p.getLong("at",0),now))return@withContext true
        val body=JSONObject().put("schema",1).put("at",now).put("atJst",date+" "+TokyoDate.time()).put("date",date)
            .put("version",BuildConfig.VERSION_NAME).put("summary",DigestPolicy.render(date,ana,apps,safety))
            .put("problems",JSONArray(found.map{JSONObject().put("kind",it.kind).put("text",it.text)}))
        if(found.isNotEmpty()&&!test)body.put("log",JSONArray(logTail()))
        val code=runCatching{put(token(c),body.toString())}.getOrDefault(0)
        val ok=code in 200..201
        if(ok&&!test)p.edit().putString("print",print).putLong("at",now).apply()
        label(c,when{ok->"上报成功 · "+TokyoDate.time();code==401||code==403||code==404->"令牌无效或没有写入权限（$code）";else->"上报失败，稍后重试（$code）"})
        Logger.i("CLOUD","status upload code=$code problems="+found.joinToString(","){it.kind})
        ok
    }
    /** Failures report the code only: no token, URL or response text ever reaches the log. */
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