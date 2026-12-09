package com.anapocket.auto

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** No alarms/leases, network, UI, or business write API. One short-lived low priority writer; overload drops diagnostics only. */
internal class UnifiedSweepDispatch {
    private val pool=ThreadPoolExecutor(0,1,20L,TimeUnit.SECONDS,ArrayBlockingQueue<Runnable>(16),{r->
        Thread(r,"tuffy-local-sweep-facts").apply{isDaemon=true;priority=Thread.MIN_PRIORITY}
    },ThreadPoolExecutor.AbortPolicy())
    fun offer(work:()->Unit):Boolean=try{
        pool.execute{try{work()}catch(e:Exception){if(e is InterruptedException)Thread.currentThread().interrupt()}}
        true
    }catch(e:java.util.concurrent.RejectedExecutionException){false}
    fun stopForTest(){pool.shutdownNow()}
}

internal object UnifiedSweepJournal {
    private val dispatch=UnifiedSweepDispatch()
    private fun post(c:Context,work:(Context)->Unit){
        try{val app=c.applicationContext;dispatch.offer{work(app)}}catch(e:SecurityException){/* unavailable; never wait for storage */}
    }
    private fun capped(f:File,max:Int):String?{
        if(!f.isFile||f.length() !in 1L..max.toLong())return null
        return f.inputStream().use{stream->
            val bytes=java.io.ByteArrayOutputStream();val buf=ByteArray(4096)
            while(true){val n=stream.read(buf);if(n<0)break;if(bytes.size()+n>max)return null;bytes.write(buf,0,n)}
            bytes.toString(Charsets.UTF_8.name())
        }
    }
    private fun prefs(c:Context,name:String):Map<String,String?>?{
        val dir=File(c.applicationInfo.dataDir,"shared_prefs");val f=File(dir,name+".xml");val bak=File(dir,name+".xml.bak")
        if(bak.exists())return null
        val raw=capped(f,1024*1024)?:return null
        return TomorrowHome.parsePrefsXml(raw)?.takeIf{!bak.exists()}
    }
    private fun storage(c:Context):UnifiedSweepLedger{
        val f=File(c.noBackupFilesDir,"unified_sweep_diagnostic_v1.json");val atomic=AtomicFile(f)
        return UnifiedSweepLedger({
            // Missing is distinct from unreadable or corrupt; never replace unreadable history with a fresh success.
            if(!f.exists()&&!File(f.path+".bak").exists())null else atomic.openRead().use{s->
                val b=java.io.ByteArrayOutputStream();val buf=ByteArray(4096)
                while(true){val n=s.read(buf);if(n<0)break;if(b.size()+n>65536)throw IOException("diagnostic_size");b.write(buf,0,n)}
                b.toString(Charsets.UTF_8.name())}
        },{payload->
            if(c.noBackupFilesDir.usableSpace<16*1024L*1024L)false else{
                val stream=atomic.startWrite()
                try{stream.write(payload.toByteArray(Charsets.UTF_8));atomic.finishWrite(stream);capped(f,65536)==payload}
                catch(e:IOException){atomic.failWrite(stream);false}
            }
        })
    }
    /** Caller is OUTSIDE any source lock, after a checked RoutineStore.update returned. No disk or waiting on caller. */
    fun progress(c:Context,h:UnifiedSweepFacts.Hint){if(h.stage in UnifiedSweepFacts.stages&&h.status!="RUNNING")post(c){app->
        val o=UnifiedSweepFacts.progress(h)?:return@post
        o.put("sourceHash",UnifiedSweepFacts.hash(o.toString()));storage(app).record(o)
    }}
    fun terminal(c:Context,h:UnifiedSweepFacts.Hint,links:UnifiedSweepFacts.Links,origin:String)=post(c){app->
        val o=inspectRoutine(app,h,links,origin)?:return@post;storage(app).record(o)
    }
    /** Exact receipt only. Also usable for a passive reconstruction when the hook was lost. No write, wake or broad backfill. */
    internal fun inspectRoutine(c:Context,h:UnifiedSweepFacts.Hint,links:UnifiedSweepFacts.Links=UnifiedSweepFacts.Links(),
                                origin:String="HISTORICAL_SOURCE"):JSONObject?{
        val kind=origin.takeIf{it in setOf("NORMAL_RETURN","CANCELLED_RETURN","EXCEPTION_RETURN","HISTORICAL_SOURCE")}?:return null
        if(!h.terminal||!UnifiedSweepFacts.day(h.date)||!UnifiedSweepFacts.id(h.run,"RT"))return null
        val history=prefs(c,"ana_daily_routine_v1")?.get("history")?.let{JSONArray(it)}?:return null
        val source=UnifiedSweepFacts.terminalRow(history,h)?:return null
        fun maybe(f:()->JSONObject?)=try{f()}catch(e:org.json.JSONException){null}catch(e:IOException){null}
            catch(e:SecurityException){null}
        val official=maybe{prefs(c,"ana_official_ads_v1")?.get("counter_"+h.date)?.let{JSONObject(it)}}
        val scans=if(links.travel.isEmpty())emptyMap() else{
            val rs=prefs(c,"ana_challenge_scans_v1")
            Cat.entries.associateWith{cat->maybe{rs?.get(h.date+":"+cat.name)?.let{JSONObject(it)}}}
        }
        val out=UnifiedSweepFacts.routine(h,source,links,official,scans,kind)
        // Idempotence is about the original checked business receipt, NOT independent side readings.
        return out.put("sourceHash",UnifiedSweepFacts.hash(source.toString()))
    }
    fun tomorrow(c:Context,date:String,target:String,run:String,at:Long,name:String,terminal:String){
        if(terminal.length>196608)return
        post(c){app->
            val o=inspectTomorrow(app,date,target,run,at,name,terminal)?:return@post
            storage(app).record(o)
        }
    }
    internal fun inspectTomorrow(c:Context,date:String,target:String,run:String,at:Long,name:String,terminal:String):JSONObject?{
        if(!UnifiedSweepFacts.day(date)||!UnifiedSweepFacts.id(run,"TM")||name!="tomorrow_"+run+"_"+at+".json")return null
        val original=prefs(c,"tomorrow_reserve_runs_v1")?.get(date)?.let{JSONObject(it)}?:return null
        val f=File(File(c.getExternalFilesDir(null)?:c.filesDir,"evidence"),name)
        val text=capped(f,196608)?:return null
        val verified=UnifiedSweepFacts.tm(date,target,run,at,terminal,original,text)?:return null
        return verified.put("sourceHash",UnifiedSweepFacts.hash(text))
    }
}
