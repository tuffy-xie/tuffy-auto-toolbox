package com.anapocket.auto

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** App-private bookkeeping only; no UI, business scheduler, ad or challenge ledger dependencies. */
internal object DayReviewFacts{
    const val INITIAL="day-review-initial"
    const val REQUEST=1007
    const val ACTION="com.anapocket.auto.LOCAL_TM_DAY_REVIEW"
    const val FIRST=15*60_000L
    const val SECOND=30*60_000L
    private val clockChange=java.util.concurrent.atomic.AtomicLong(-1L)
    fun clockMark()=clockChange.get()
    fun sawClockEvent(mono:Long){while(true){val old=clockChange.get();if(old>=mono||clockChange.compareAndSet(old,mono))return}}
    fun sha(value:String):String{
        val chars="0123456789abcdef";val bytes=MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return buildString(bytes.size*2){for(b in bytes){val i=b.toInt() and 255;append(chars[i ushr 4]);append(chars[i and 15])}}
    }
    fun scope(s:AppSettings)=listOf(TomorrowSlot.config(s),s.hour,s.minute).joinToString("/")+
        Cat.entries.joinToString("/"){it.name+":"+s.catOn(it)+":"+s.kmOf(it)}
    data class Origin(val slot:String,val planned:Long,val day:String,val tmEpoch:String,val reviewEpoch:String,val scope:String,val clockMark:Long=DayReviewFacts.clockMark())
    fun origin(id:String?,originalArmed:Boolean,retry:Boolean,planned:Long,s:RetrySettings,now:Long):Origin?{
        val first=TomorrowWindowPolicy.start(s.settings.tomorrowHour,s.settings.tomorrowMinute)
        if(!originalArmed||id.isNullOrBlank()||retry||!s.settings.enabled||!s.settings.mode.tomorrow||
            TokyoDate.of(planned)!=TokyoDate.of(now)||now<planned||TomorrowClock.nowMinute(planned)!=first||
            first>=TomorrowWindowPolicy.RESCAN_MINUTE||TomorrowClock.nowMinute(now)>=TomorrowWindowPolicy.RESCAN_MINUTE)return null
        return Origin(id,planned,TokyoDate.of(now),s.tomorrowEpoch,s.reviewEpoch,sha(scope(s.settings)))
    }
    fun beforeEvening(ms:Long)=TomorrowClock.nowMinute(ms)<TomorrowWindowPolicy.RESCAN_MINUTE
    data class End(val run:String,val day:String,val target:String,val at:Long,val name:String,val fileHash:String,
        val reserveCount:Int,val heldCount:Int,val keys:List<String>,val blockedCategories:Int=0)
    data class Device(val boot:Int,val appVersion:Long,val anaVersion:Long,val safetyEpoch:String)
    enum class Check{ NO_ORIGINAL_BOUND_RECORD, ORIGINAL_RECORD_UNAVAILABLE, ORIGINAL_RECORD_DIFFERENT,
        ORIGINAL_RECORD_CHANGED_UNVERIFIED, ORIGINAL_LOCAL_RECORD_UNCHANGED, TEMP_LOCKED, TEMP_OTHER, NEW_BOUND_LOCAL, INVALID }
    data class Time(val wall:Long,val mono:Long)
    data class Anchor(val key:String,val seal:String,val originalRowHash:String)
    fun anchor(row:JSONObject?,end:End):Anchor?{
        val ad=last(row,end)?:return null
        if(ad.opt("confirmed")!=false||ad.has("officialReceiptIdentity")||ad.has("receiptObservedAt")||
            row?.optInt("boost",-1) !in 0..4)return null
        return Anchor(row!!.getString("key"),seal(row,ad),sha(row.toString()))
    }
    private fun last(r:JSONObject?,e:End):JSONObject?{
        val row=r?:return null
        if(row.optString("reserveRun")!=e.run||row.optString("reserveRunDay")!=e.day||row.optString("date")!=e.target||
            row.optString("reserveSource")!=ReserveDay.SOURCE||row.optString("key") !in e.keys)return null
        val ads=row.optJSONArray("ads")?:return null
        val a=ads.optJSONObject(ads.length()-1)?:return null
        val b=a.optJSONObject("officialBinding")?:return null
        val started=a.optLong("startedAt",-1L);val armed=a.optLong("dispatchArmedAt",-1L);val sent=a.optLong("dispatchCompletedAt",-1L)
        if(!OfficialChallengeBinding.valid(row,a)||b.optString("controllerRun")!=e.run||a.optString("runId").isBlank()||
            a.optInt("index",0)<=0||started<=0||armed !in started..e.at||sent !in armed..e.at||a.optString("dispatchPhase")!="DISPATCHED")return null
        return a
    }
    private fun seal(r:JSONObject,a:JSONObject):String{
        val b=a.getJSONObject("officialBinding")
        return sha(JSONArray(listOf(r.getString("date"),r.getString("key"),r.getString("reserveRun"),a.getString("runId"),
            a.getInt("index"),a.getLong("startedAt"),a.getLong("dispatchArmedAt"),a.getLong("dispatchCompletedAt"),b.getLong("missionId"),b.optLong("participationId",0),
            b.getLong("observedAt"),b.optInt("boostBefore"),b.optInt("offeredBefore",-1),b.optBoolean("initialJoin"),
            b.optLong("anaVersionCode",-1))).toString())
    }
    fun genuinelyNewLocal(row:JSONObject?,e:End,anchor:Anchor,now:Long):Boolean{
        val a=last(row,e)?:return false
        val r=row?:return false
        if(r.optString("key")!=anchor.key||seal(r,a)!=anchor.seal||a.opt("confirmed")!=true||
            a.optString("state")!=AdState.REWARD_CONFIRMED.name)return false
        val receipt=a.optJSONObject("officialReceiptIdentity")?:return false
        val at=receipt.optLong("observedAt");val binding=a.getJSONObject("officialBinding")
        val identity=OfficialChallengeIdentity(receipt.optLong("missionId"),receipt.optLong("participationId"),null)
        return receipt.optString("source")==OfficialChallengeBinding.SOURCE&&identity.participationId!!>0&&
            receipt.optLong("missionId")==binding.optLong("missionId")&&at>e.at&&at<=now&&
            a.optLong("receiptObservedAt") in at..now&&OfficialChallengeBinding.matches(r,a,identity)&&
            // An independently recorded late receipt does not turn a completed card into a reason for further review.
            r.optString("state") !in setOf("BOOST_MAX_CONFIRMED","BOOST_MAX_OBSERVED")&&r.optInt("boost",-1) in 0..4
    }
    /** Read existing local rows only. Absence, supersession, an unrecognized change and equality are NOT interchangeable.
     * Even exact equality describes these saved rows only, never the current ANA account, card or screen. */
    fun localEvidence(e:End,anchors:List<Anchor>,now:Long,read:(String)->JSONObject?):Check{
        if(anchors.isEmpty())return Check.NO_ORIGINAL_BOUND_RECORD
        var unavailable=false;var different=false;var changed=false
        for(a in anchors){
            val row=read(a.key)
            if(row==null){unavailable=true;continue}
            val attempt=last(row,e)
            if(row.optString("key")!=a.key||attempt==null||seal(row,attempt)!=a.seal){different=true;continue}
            if(genuinelyNewLocal(row,e,a,now))return Check.NEW_BOUND_LOCAL
            if(sha(row.toString())!=a.originalRowHash)changed=true
        }
        return when{unavailable->Check.ORIGINAL_RECORD_UNAVAILABLE;different->Check.ORIGINAL_RECORD_DIFFERENT
            changed->Check.ORIGINAL_RECORD_CHANGED_UNVERIFIED;else->Check.ORIGINAL_LOCAL_RECORD_UNCHANGED}
    }
}
/** One independent read-only chain per day. Id includes stage; rejected or duplicate deliveries do not log or act. */
internal class DayReviewChain(private val p:SharedPreferences,private val clock:()->DayReviewFacts.Time,
    private val arm:(String,Int,Long)->Boolean,private val nonce:()->String,private val canContinue:()->Boolean={true}){
    private var uncertain=false
    private fun plan()=p.getString("active",null)?.let{JSONObject(it)}
    private fun write(j:JSONObject,note:String?=null):Boolean{
        uncertain=true
        val ed=p.edit().putString("active",j.toString())
        if(note!=null)ed.putString("summary:"+j.getString("day"),note)
        val ok=ed.commit();if(ok)uncertain=false
        return ok
    }
    private fun facts(j:JSONObject):DayReviewFacts.End{
        val a=j.getJSONArray("anchors")
        return DayReviewFacts.End(j.getString("run"),j.getString("day"),j.getString("target"),j.getLong("ended"),
            j.getString("file"),j.getString("fileHash"),j.getInt("reserved"),j.getInt("held"),
            (0 until a.length()).map{a.getJSONObject(it).getString("key")},j.getInt("blockedCategories"))
    }
    private fun armStage(j:JSONObject,stage:Int,due:Long):Boolean{
        val t=clock()
        if(!canContinue()||TokyoDate.of(due)!=j.getString("day")||!DayReviewFacts.beforeEvening(due)||due<=t.wall)return false
        val id=nonce();j.put("id",id).put("stage",stage).put("due",due).put("dueMono",t.mono+due-t.wall).put("phase","PREPARED")
        if(!write(j)||!canContinue())return false
        if(!arm(id,stage,due))return false
        return write(j.put("phase","ARMED"))
    }
    @Synchronized fun issue(o:DayReviewFacts.Origin,e:DayReviewFacts.End,snap:String,d:DayReviewFacts.Device,anchors:List<DayReviewFacts.Anchor>):Boolean{
        val t=clock()
        if(o.clockMark!=DayReviewFacts.clockMark()||!canContinue()||o.day!=e.day||e.day!=TokyoDate.of(t.wall)||e.target!=TomorrowReservePolicy.target(e.day)||
            e.at<o.planned||e.at>t.wall||e.run.isBlank()||snap.isBlank()||e.fileHash.isBlank()||
            d.boot<0||d.appVersion<=0||d.anaVersion<=0||d.safetyEpoch.isBlank())return false
        val old=plan();if(old!=null&&old.getString("day")>=e.day)return false
        val list=JSONArray();anchors.distinctBy{it.key}.forEach{list.put(JSONObject().put("key",it.key).put("seal",it.seal).put("originalHash",it.originalRowHash))}
        val j=JSONObject().put("day",e.day).put("target",e.target).put("run",e.run).put("ended",e.at).put("file",e.name)
            .put("fileHash",e.fileHash).put("reserved",e.reserveCount).put("held",e.heldCount).put("blockedCategories",e.blockedCategories).put("source",o.slot)
            .put("planned",o.planned).put("cfg",o.scope).put("tmEpoch",o.tmEpoch).put("reviewEpoch",o.reviewEpoch)
            .put("snapshot",snap).put("boot",d.boot).put("app",d.appVersion).put("ana",d.anaVersion).put("safety",d.safetyEpoch)
            .put("anchors",list).put("issuedWall",t.wall).put("issuedMono",t.mono)
        return armStage(j,1,e.at+DayReviewFacts.FIRST)
    }
    @Synchronized fun invalidateAt(eventMono:Long){
        val j=plan()?:return
        if(j.optString("phase") in setOf("ARMED","PREPARED","CLAIMED")&&j.optLong("issuedMono")<=eventMono)write(j.put("phase","INVALID"))
    }
    @Synchronized fun deliver(id:String?,stage:Int,probe:(JSONObject,DayReviewFacts.End,List<DayReviewFacts.Anchor>)->DayReviewFacts.Check):String?{
        if(id.isNullOrBlank()||stage !in 1..2||uncertain||!canContinue())return null
        val j=plan()?:return null
        if(j.optString("id")!=id||j.optInt("stage")!=stage||j.optString("phase")!="ARMED")return null
        val t=clock();val due=j.getLong("due")
        val planned=j.getLong("planned");val ended=j.getLong("ended");val day=j.getString("day")
        val first=ended+DayReviewFacts.FIRST;val checked=j.optLong("firstChecked",-1L)
        if(TokyoDate.of(planned)!=day||TokyoDate.of(ended)!=day||ended<planned||TokyoDate.of(due)!=day||
            !DayReviewFacts.beforeEvening(due)||!DayReviewFacts.beforeEvening(planned)||j.optString("source").isBlank()||
            (stage==1&&due!=first)||(stage==2&&(checked<first||due!=checked+DayReviewFacts.SECOND))||
            DayReviewFacts.clockMark()>=j.getLong("issuedMono")){
            write(j.put("phase","INVALID"));return null
        }
        if(t.wall<due||t.mono<j.getLong("dueMono"))return null
        fun validTime(n:DayReviewFacts.Time)=n.wall>=due&&n.wall-due<DayReviewFacts.SECOND&&
            n.mono>=j.getLong("dueMono")&&n.mono-j.getLong("dueMono")<DayReviewFacts.SECOND&&TokyoDate.of(n.wall)==j.getString("day")&&
            DayReviewFacts.beforeEvening(n.wall)&&kotlin.math.abs((n.wall-j.getLong("issuedWall"))-(n.mono-j.getLong("issuedMono")))<3000L
        if(!validTime(t)){write(j.put("phase","INVALID"));return null}
        if(!write(j.put("phase","CLAIMED"))||!canContinue())return null
        val a=j.getJSONArray("anchors");val list=(0 until a.length()).map{a.getJSONObject(it)}.map{DayReviewFacts.Anchor(it.getString("key"),it.getString("seal"),it.getString("originalHash"))}
        val e=facts(j);val result=probe(j,e,list);val end=clock()
        if(!canContinue()||!validTime(end)||result==DayReviewFacts.Check.INVALID){write(j.put("phase","INVALID"));return null}
        val continued=result in setOf(DayReviewFacts.Check.TEMP_LOCKED,DayReviewFacts.Check.TEMP_OTHER,DayReviewFacts.Check.NEW_BOUND_LOCAL)
        val next=t.wall+DayReviewFacts.SECOND
        if(stage==1&&continued&&TokyoDate.of(next)==e.day&&DayReviewFacts.beforeEvening(next)){
            // Do not extend a past second opportunity; a failed/new PREPARED grant is never another executable delivery.
            if(armStage(j.put("firstChecked",t.wall),2,next))return null
        }
        val message=JSONObject().put("day",e.day).put("target",e.target).put("stage",stage).put("checkedAt",end.wall)
            .put("originalReserved",e.reserveCount).put("originalListedUnresolvedCards",e.heldCount).put("originalBlockedCategories",e.blockedCategories).put("source","LOCAL_SAME_RUN")
            .put("localCheck",result.name).put("secondNotArmed",stage==1&&continued).put("accountVerified",false).put("resumeEligible",false).toString()
        return if(write(j.put("phase","FINAL"),message))message else null
    }
}
