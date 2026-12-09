package com.anapocket.auto

import org.json.JSONObject

/** One process serializes refresh and claim. commit() must be an actual durable replacement, not apply(). */
internal class FixedSweepBook(
    private val load:()->String?, private val commit:(String)->Unit, private val nonce:()->String
) {
    data class Alarm(val slot:FixedSweepPlan.Slot,val token:String)
    private data class Record(val at:Long,val gen:String,val token:String,val consumed:Boolean)
    private val tokenPattern=Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    private var floor=0L
    private val used=linkedSetOf<Long>();private val issued=linkedSetOf<String>()
    fun everIssued(at:Long,t:String):Boolean{read();return at.toString()+":"+t in issued}
    private fun read():MutableMap<Long,Record>{
        floor=0L;used.clear();issued.clear()
        val raw=load()?:return linkedMapOf()
        require(raw.length<=32768)
        val envelope=JSONObject(raw);floor=envelope.getLong("floor");require(floor>=0);val obj=envelope.getJSONObject("rows");require(obj.length()<=64)
        envelope.optJSONArray("used")?.let{a->require(a.length()<=512);for(i in 0 until a.length())used.add(a.getLong(i))}
        envelope.optJSONArray("issued")?.let{a->require(a.length()<=128);for(i in 0 until a.length())issued.add(a.getString(i))}
        val out=linkedMapOf<Long,Record>()
        for(k in obj.keys()){val at=k.toLong();val v=obj.getJSONObject(k)
            val token=v.getString("t");require(tokenPattern.matches(token))
            out[at]=Record(at,v.getString("g"),token,v.get("c") as Boolean)}
        return out
    }
    private fun save(rows:Map<Long,Record>){
        require(rows.size<=64)
        val j=JSONObject()
        rows.values.forEach {j.put(it.at.toString(),JSONObject().put("g",it.gen).put("t",it.token).put("c",it.consumed))}
        while(used.size>512)used.remove(used.first());while(issued.size>128)issued.remove(issued.first())
        commit(JSONObject().put("used",org.json.JSONArray(used.toList())).put("issued",org.json.JSONArray(issued.toList())).put("floor",floor).put("rows",j).toString())
    }
    /** Arm only strictly future slots. Keep a previously armed just-due ticket for its actual OS callback. */
    fun refresh(cfg:FixedSweepPlan.Config,now:Long,arm:(Alarm)->Unit,cancel:(Long,String)->Unit,clockCorrected:Boolean=false){
        val old=read();val oldFloor=floor;floor=if(clockCorrected)now else maxOf(floor,now)
        val future=FixedSweepPlan.future(cfg,floor).associateBy{it.at}
        val next=old.filterValues{r->!clockCorrected&&r.gen==cfg.generation&&(r.at in future||
            r.at<=now&&now-r.at<=FixedSweepPlan.LATE_MS)}.toMutableMap()
        for((at,_) in future)if(at !in next)next[at]=Record(at,cfg.generation,nonce().also{require(tokenPattern.matches(it))},at in used)
        next.values.forEach{issued.add(it.at.toString()+":"+it.token)}
        // Revoke old authority before touching the OS. A late callback whose cancel failed cannot pass consume.
        if(clockCorrected||old!=next||floor-oldFloor>=60_000)save(next)
        for((at,r) in old)if(next[at]?.token!=r.token)cancel(at,r.token)
        for((at,slot) in future){val row=next.getValue(at);if(!row.consumed)arm(Alarm(slot,row.token))}
    }
    fun consume(cfg:FixedSweepPlan.Config,at:Long,token:String,now:Long):FixedSweepPlan.Slot?{
        val rows=read();val r=rows[at]?:return null
        if(now<floor||r.gen!=cfg.generation||r.token!=token||r.consumed||at in used)return null
        val slot=FixedSweepPlan.slots(cfg,FixedSweepPlan.date(at)).singleOrNull{it.at==at}?:return null
        if(!FixedSweepPlan.valid(slot,cfg,now))return null
        floor=maxOf(floor,now);used.add(at);rows[at]=r.copy(consumed=true);save(rows);return slot
    }
}
