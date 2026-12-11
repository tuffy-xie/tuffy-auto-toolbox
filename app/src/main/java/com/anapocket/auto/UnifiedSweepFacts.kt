package com.anapocket.auto

import org.json.JSONArray
import org.json.JSONObject

/** Phase zero: facts about source reports, never instructions, eligibility or a cross-task completion flag. */
internal object UnifiedSweepFacts {
    val stages=setOf("ADS","STARTUP","CHALLENGES")
    private val validDay=Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
    private val uuid=Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
    private val states=setOf("RUNNING","DONE","ALREADY_DONE","LIMIT_REACHED","PARTIALLY_COMPLETED","BLOCKED","STOPPED",
        "DEFERRED","FAILED","UNCONFIRMED","UNCHANGED","DISABLED","DISABLED_BY_USER","REVIEW_ONLY","REWARD_CONFIRMED","NOT_PRESENT")
    fun state(s:String)=s.takeIf{it in states}?:"UNKNOWN"
    fun id(s:String,prefix:String)=s.startsWith(prefix)&&uuid.matches(s.removePrefix(prefix))
    fun day(s:String)=validDay.matches(s)&&try{java.time.LocalDate.parse(s).toString()==s}catch(e:java.time.DateTimeException){false}
    // JSONObject coercion truncates decimal counters and accepts strings. Neither can prove a recorded business integer.
    private fun JSONObject.whole(k:String):Long? = when(val v=opt(k)){
        is Long->v;is Int->v.toLong();is Short->v.toLong();is Byte->v.toLong();else->null
    }
    fun hash(s:String)=DayReviewFacts.sha(s)
    class Lineage {
        private val ad=linkedSetOf<String>();private val ch=linkedMapOf<String,Map<Cat,Int>>()
        fun ad(run:String):String { if(ad.size<16) ad.add(run);return run }
        fun ch(run:String,scope:Map<Cat,Int>):String { if(ch.size<16)ch[run]=scope;return run }
        fun snapshot()=Links(ad.toSet(),ch.toMap())
    }
    data class Links(val ads:Set<String> =emptySet(),val travel:Map<String,Map<Cat,Int>> =emptyMap())
    /** Passed out of a successful production commit, never fabricated from a stage label or an alarm. */
    data class Hint(val date:String,val run:String,val started:Long,val at:Long,val terminal:Boolean,val stage:String,val status:String)
    fun hint(row:JSONObject,terminal:Boolean)=Hint(row.optString("date"),row.optString("runId"),row.optLong("startedAt"),
        row.optLong(if(terminal)"finishedAt" else "updatedAt"),terminal,row.optString("stage"),row.optString("stageState"))
    private fun base(family:String,day:String,target:String,run:String,started:Long?,at:Long,phase:String,stage:String)=
        JSONObject().put("family",family).put("day",day).put("target",target).put("sourceRun",run)
            .also{if(started!=null)it.put("sourceStart",started)}.put("sourceAt",at).put("phase",phase).put("stage",stage)
    fun progress(h:Hint):JSONObject? {
        if(h.terminal||!validRt(h)||h.stage !in stages||h.status=="RUNNING")return null
        return base("TODAY",h.date,h.date,h.run,h.started,h.at,"STAGE_REPORTED",h.stage).put("reported",state(h.status))
    }
    private fun validRt(h:Hint)=day(h.date)&&id(h.run,"RT")&&h.started>0&&h.at>=h.started&&TokyoDate.of(h.started)==h.date
    /** A fallback current RUNNING/reconcile(final=true) row has no matching terminal history and is not evidence. */
    fun terminalRow(history:JSONArray,h:Hint):JSONObject? {
        if(!h.terminal||!validRt(h)||h.stage!=h.status||h.status !in setOf("DONE","PARTIALLY_COMPLETED","BLOCKED","STOPPED"))return null
        return (0 until history.length()).mapNotNull{history.optJSONObject(it)}.singleOrNull{
            it.optString("date")==h.date&&it.optString("runId")==h.run&&it.whole("startedAt")==h.started&&
            it.whole("finishedAt")==h.at&&it.whole("updatedAt")==h.at&&it.optString("state")==h.status&&
            it.optString("stageState")==h.status&&it.optString("stage")==h.stage&&it.optJSONObject("steps")!=null
        }
    }
    private fun inRun(at:Long,h:Hint)=at in h.started..h.at&&TokyoDate.of(at)==h.date
    /** Stage reports, daily quota observation, sign-in receipt and category scan are deliberately separate facts. */
    fun routine(h:Hint,row:JSONObject,links:Links,ad:JSONObject?,cats:Map<Cat,JSONObject?>,origin:String):JSONObject {
        val o=base("TODAY",h.date,h.date,h.run,h.started,h.at,"TERMINAL_REPORTED","RT")
            .put("reported",state(h.status)).put("origin",origin).put("specificAdReceipt","NOT_ESTABLISHED_HERE")
        val st=JSONObject();for(k in stages)st.put(k,state(row.getJSONObject("steps").optJSONObject(k)?.optString("state").orEmpty()))
        o.put("reportedStages",st)
        val counter=ad?.takeIf{it.optString("date")==h.date&&(it.whole("watched")?:-1L) in 0L..25L&&
            it.optString("runId") in links.ads&&inRun(it.whole("checkedAt")?:-1L,h)&&it.optString("source").isNotBlank()}
        if(counter!=null)o.put("displayedTotal",counter.getInt("watched")).put("counterAt",counter.getLong("checkedAt"))
            .put("counterSourceHash",hash(counter.getString("source"))).put("counterRunHash",hash(counter.getString("runId")))
        // No separate P0 access to the transactional login database, possibly corrupt. The checked history file is
        // named for its reviewing run, not necessarily the original login. Neither a stage report nor a quota is a login receipt.
        o.put("loginReceipt","NOT_ESTABLISHED_HERE")
        val scans=JSONArray()
        for((cat,s) in cats){s?:continue
            val child=s.optString("runId");val km=links.travel[child]?.get(cat)?:continue
            if(km<=0||s.optString("date")!=h.date||s.optString("cat")!=cat.name||s.whole("maxKm")!=km.toLong()||
                !inRun(s.whole("at")?:-1L,h)||!ChallengeScanStore.sourceComplete(s))continue
            scans.put(JSONObject().put("category",cat.name).put("scopeKm",km).put("scanState",s.optString("state")).put("at",s.getLong("at")))
        }
        return o.put("attributedScans",scans).put("perCardReceipt","NOT_ESTABLISHED_HERE")
    }
    fun tm(day:String,target:String,run:String,at:Long,text:String,stored:JSONObject?,fileText:String?):JSONObject?{
        if(!UnifiedSweepFacts.day(day)||target!=TomorrowReservePolicy.target(day)||!id(run,"TM")||at<=0||TokyoDate.of(at)!=day||
            stored==null||fileText==null||text.length>196608||text!=fileText)return null
        val f=JSONObject(text)
        if(f.optString("day")!=day||f.optString("target")!=target||f.optString("run")!=run||f.opt("ran")!=true||
            f.opt("logSaved")!=true||f.opt("logFirstCommit")!=true||f.opt("complete") !is Boolean||
            stored.opt("complete")!=f.opt("complete")||stored.optString("run")!=run||stored.optString("target")!=target||
            (stored.whole("at")?:-1L) !in 1L..at||TokyoDate.of(stored.getLong("at"))!=day||
            (stored.whole("reserved")?:-1L) !in 0L..Int.MAX_VALUE.toLong()||(stored.whole("videos")?:-1L) !in 0L..Int.MAX_VALUE.toLong())return null
        val pages=f.optJSONArray("pages")?:return null;val outcomes=f.optJSONArray("outcomes")?:return null
        val states=mapOf("RESERVED" to "newReserved","ALREADY_RESERVED" to "bookingObservedBoostUnverified",
            TomorrowReserveStore.BOOKING_ONLY to "bookingObservedBoostUnverified","ALREADY_HANDLED" to "alreadyHandled",
            "JOIN_UNCLEAR" to "joinUnclear","UNCONFIRMED" to "cardUnknown","PARTIAL" to "cardPartial","UNROUTED" to "cardUnrouted")
        val counts=JSONObject();states.values.forEach{counts.put(it,0)}
        var other=0
        for(i in 0 until outcomes.length()){
            val result=(outcomes.optJSONObject(i)?.opt("result") as? String)?.takeIf{it.isNotBlank()}?:return null
            val k=states[result];if(k==null)other++ else counts.put(k,counts.getInt(k)+1)
        }
        counts.put("reportedOutcomeCount",outcomes.length()).put("otherReportedOutcomes",other)
        if(counts.getInt("newReserved")!=stored.getInt("reserved"))return null
        val cats=JSONObject();val known=setOf("DONE","NOTHING_TO_RESERVE","UNLOCK_STUCK","UNLOCK_UNCONFIRMED","LOCKED_VIDEO_USED",
            "PARTIAL","STOPPED","UNREADABLE","LOCKED_EMPTY","EMPTY_UNCONFIRMED","UNLOCK_NOT_STARTED","SCAN_FAILED","PREPARE_FAILED","PERIOD_UNREAD")
        for(i in 0 until pages.length()){
            val p=pages.optJSONObject(i)?:return null;val c=p.optString("cat")
            if(Cat.entries.none{it.name==c}||cats.has(c))return null
            cats.put(c,p.optString("result").takeIf{it in known}?:"UNCLASSIFIED")
        }
        return base("TOMORROW",day,target,run,null,at,"TERMINAL_REPORTED","TM").put("reported",if(f.getBoolean("complete"))"COMPLETE_REPORTED" else "PARTIAL_REPORTED")
            .put("fileHash",hash(fileText)).put("counts",counts).put("reportedCategories",cats).put("otherCategories","NOT_REPORTED")
    }
}

/** Per-source only. An oldest delayed signal cannot reopen a terminal or evict a fresh run. */
internal class UnifiedSweepLedger(private val read:()->String?,private val save:(String)->Boolean){
    private fun key(j:JSONObject)=listOf("family","day","target","sourceRun").map{j.getString(it)}
    fun record(row:JSONObject):String{
        val raw=read();if(raw!=null&&raw.length>64*1024)return "UNAVAILABLE"
        val data=if(raw==null)JSONArray() else JSONArray(raw)
        if(data.length()>64)return "UNAVAILABLE"
        val all=(0 until data.length()).map{data.getJSONObject(it)}.toMutableList()
        val source=key(row);val records=all.filter{key(it)==source}
        val term=records.firstOrNull{it.optString("phase")!="STAGE_REPORTED"}
        if(term!=null){
            if(row.getString("phase")=="STAGE_REPORTED"||term.optString("phase")=="SOURCE_CONFLICT")return "UNCHANGED"
            if(term.getString("sourceHash")==row.getString("sourceHash"))return "UNCHANGED"
            val conflict=JSONObject().put("family",source[0]).put("day",source[1]).put("target",source[2]).put("sourceRun",source[3])
                .put("sourceAt",maxOf(term.getLong("sourceAt"),row.getLong("sourceAt"))).put("stage",term.optString("stage")).put("phase","SOURCE_CONFLICT")
            all.remove(term);all.add(conflict)
        }else{
            val before=records.filter{it.optString("stage")==row.optString("stage")}
            if(before.any{it.optLong("sourceAt")>=row.getLong("sourceAt")})return "UNCHANGED"
            all.removeAll(before.toSet());all.add(row)
        }
        val newest=all.maxOf{it.getString("day")}
        val keep=all.filter{it.getString("day") in java.time.LocalDate.parse(newest).minusDays(2).toString()..newest}
            .sortedWith(compareBy<JSONObject>{it.getLong("sourceAt")}.thenBy{it.getString("sourceRun")}.thenBy{it.optString("stage")}).takeLast(64).toMutableList()
        var out=JSONArray(keep).toString()
        while(out.toByteArray(Charsets.UTF_8).size>64*1024&&keep.isNotEmpty()){keep.removeAt(0);out=JSONArray(keep).toString()}
        if(out==raw)return "UNCHANGED"
        return if(save(out))"SAVED" else "UNAVAILABLE"
    }
}
