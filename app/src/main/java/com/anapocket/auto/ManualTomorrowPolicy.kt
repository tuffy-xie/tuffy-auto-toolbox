package com.anapocket.auto

import org.json.JSONArray
import org.json.JSONObject

/** Only two deliberate foreground interactions, neither an alarm nor permission to start a daily routine. */
/** Only for a user-started pass: an incomplete accessibility read poisons this pass's later actions. */
internal class ManualTomorrowFaultFence {
    @Volatile var stopped=false
        private set
    suspend fun <T> step(fallback:T, failure:(Exception)->Unit, block:suspend ()->T):T {
        if(stopped)return fallback
        return try{block()}catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){stopped=true;failure(e);fallback}
    }
}

internal object ManualTomorrowPolicy {
    suspend fun terminal(s:TomorrowSummary,trusted:suspend ()->Boolean):TomorrowSummary {
        val ok=try{trusted()}catch(x:kotlinx.coroutines.CancellationException){throw x}catch(x:Exception){false}
        return if(ok)s else s.copy(stoppedEarly=true)
    }
    /** Manual 5/5 postcondition, never a navigation fallback. */
    suspend fun observedMaxReturn(page:MaxBoostPage,valid:suspend ()->Boolean,sameList:suspend ()->Boolean):Boolean {
        if(page!=MaxBoostPage.LIST||!valid())return false
        return try{sameList()&&valid()}catch(x:kotlinx.coroutines.CancellationException){throw x}catch(x:Exception){false}
    }
    const val SESSION=2*60_000L
    const val MAX_JOB=35*60_000L
    const val GUARD=10*60_000L
    data class Source(val day:String,val target:String,val run:String,val digest:String)
    data class Snapshot(val src:Source,val settings:String,val due:Long,val safe:String,val scope:String)
    data class Visit(val snapshot:Snapshot,val service:Any,val started:Long,val window:Int)
    sealed class Frame { object TuffyTransition:Frame();object Unsafe:Frame();data class Native(val window:Int):Frame() }
    suspend fun observedWindow(live:()->Boolean,read:()->Frame,pause:suspend ()->Unit):Int?{
        var previous:Int?=null
        repeat(18){
            if(!live())return null
            when(val f=read()){
                Frame.Unsafe->return null
                Frame.TuffyTransition->if(previous!=null)return null
                is Frame.Native->{if(f.window<0)return null;if(previous==f.window&&live())return f.window
                    if(previous!=null)return null;previous=f.window}
            };pause()
        };return null
    }
    fun timely(t:Long,mono:Long)=mono>=t&&mono-t<SESSION
    fun room(now:Long,due:Long)=due>now&&due-now>MAX_JOB+GUARD&&TokyoDate.of(now)==TokyoDate.of(due)&&TomorrowClock.nowMinute(now)<TomorrowWindowPolicy.RESCAN_MINUTE
    fun readyForReturn(v:Visit?,current:Snapshot?,svc:Any?,mono:Long,personConfirmed:Boolean):Boolean=
        v!=null&&current==v.snapshot&&svc===v.service&&v.window>=0&&personConfirmed&&timely(v.started,mono)
    fun confirm(v:Visit?,current:Snapshot?,svc:Any?,mono:Long,personConfirmed:Boolean,window:Int):Boolean=
        v!=null&&window==v.window&&readyForReturn(v,current,svc,mono,personConfirmed)
    fun returnedList(expected:Cat?,current:Cat?,selected:Cat?,dayLabel:String?,sameWindow:Boolean)=
        expected!=null&&current==expected&&selected==expected&&dayLabel=="明日"&&sameWindow
    inline fun ordinaryHooks(explicitManual:Boolean,started:Boolean,onStart:()->Unit,onFinish:()->Unit){
        if(!explicitManual){if(started)onStart() else onFinish()}
    }
    // A positive business return + attributable exit; not a proof that the old service still owns the phone.
    fun source(day:String,ds:JSONObject,t:JSONObject,terminalText:String,e:JSONObject,history:JSONArray,creation:Long,now:Long):Source? {
        val run=ds.optString("run");val target=TomorrowReservePolicy.target(day)
        if(!UnifiedSweepFacts.id(run,"TM")||ds.optString("target")!=target||ds.opt("complete")!=false||
           t.optString("day")!=day||t.optString("target")!=target||t.optString("run")!=run||
           t.opt("ran")!=true||t.opt("complete")!=false||t.opt("logFirstCommit")!=true||t.opt("logSaved")!=true||
           creation<=0||TokyoDate.of(creation)!=day||TokyoDate.of(now)!=day||creation>now)return null
        val sourceAt=ds.optLong("at",0);val start=e.optLong("startedAt",0);val end=e.optLong("finishedAt",0)
        if(sourceAt !in 1L..creation||start !in creation..now||end !in start..now||e.optString("runId")!=run||e.optString("date")!=day||
            e.opt("finished")!=false||e.opt("lockAllowed")!=true||e.opt("lockConfirmed")!=true||
            e.opt("scenePreserved")!=true||e.opt("returnedHome")!=false||e.optString("decision")!="run_not_finished")return null
        val line=ds.optString("line");if(line.isBlank()||(0 until history.length()).mapNotNull{history.optJSONObject(it)}.count{
            it.optString("runId")==run&&it.optString("summary")==line&&it.optLong("ts",0) in creation..start}!=1)return null
        val pages=t.optJSONArray("pages")?:return null
        if(pages.length()==0||(0 until pages.length()).any{
            val p=pages.optJSONObject(it);p==null||Cat.entries.none{c->c.name==p.optString("cat")}||
                p.optString("result") !in setOf("DONE","NOTHING_TO_RESERVE","UNLOCK_STUCK","UNLOCK_UNCONFIRMED","LOCKED_VIDEO_USED","PARTIAL","PERIOD_UNREAD")})return null
        val rows=t.optJSONArray("outcomes")?:return null
        if((0 until rows.length()).any{rows.optJSONObject(it)?.optString("result").isNullOrBlank()})return null
        val reserved=ds.opt("reserved");val vids=ds.opt("videos")
        if(reserved !is Int||reserved<0||vids !is Int||vids<0||
           (0 until rows.length()).count{rows.getJSONObject(it).optString("result")=="RESERVED"}!=reserved)return null
        return Source(day,target,run,DayReviewFacts.sha(terminalText+"|"+sourceAt+"|"+end))
    }
    fun reviewIdle(day:String,raw:String?):Boolean{
        if(raw==null)return true
        val j=JSONObject(raw);val old=j.optString("day")
        return UnifiedSweepFacts.day(old)&&(old<day||(old==day&&j.optString("phase") in setOf("FINAL","INVALID")))
    }
}
/** Single checked claim in isolated storage only, after the real idle lease and original native second landing. */
internal class ManualTomorrowClaim(private val p:android.content.SharedPreferences){
    companion object{private val lock=Any()}
    fun available(day:String)=synchronized(lock){!p.contains("day:"+day)}
    fun matches(s:ManualTomorrowPolicy.Source,run:String):Boolean=synchronized(lock){
        val raw=p.getString("day:"+s.day,null)?:return@synchronized false
        val j=JSONObject(raw);j.optString("source")==s.digest&&j.optString("target")==s.target&&j.optString("run")==run&&j.optString("state")=="CLAIMED"
    }
    fun claim(s:ManualTomorrowPolicy.Source,run:String,live:()->Boolean):Boolean=synchronized(lock){
        if(!UnifiedSweepFacts.id(run,"TM")||p.contains("day:"+s.day)||!live())return@synchronized false
        p.edit().putString("day:"+s.day,JSONObject().put("target",s.target).put("source",s.digest).put("run",run).put("state","CLAIMED").toString()).commit()
    }
}
