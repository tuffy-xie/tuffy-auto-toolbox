package com.anapocket.auto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Current physical Today MAX only. This is not a card diary or a source of eligibility. */
internal object TodayMaxInput {
    private const val AREA="today_max_physical_v1"
    private const val ID="current_issued_edges"
    data class Key private constructor(val day:String,val category:Cat,val title:String,val meters:Int,
        val mission:Long?,val participant:Long?){
        val complete get()=mission!=null&&participant!=null
        companion object {
            fun of(day:String,category:Cat,title:String,meters:Int,mission:Long?,participant:Long?):Key?=
                Dist.normalize(title).trim().takeIf{it.isNotBlank()&&meters>0&&
                    runCatching{java.time.LocalDate.parse(day)}.getOrNull()?.toString()==day}?.let{
                    Key(day,category,it,meters,mission?.takeIf{m->m>0},participant?.takeIf{p->p>0})
                }
            fun of(card:CurrentOfficialResume.Card)=of(card.day,card.cat,card.title,card.meters,card.mission,card.participant)
        }
        fun overlaps(other:Key):Boolean {
            if(day!=other.day)return false
            if(complete&&other.complete)return mission==other.mission&&participant==other.participant
            if(mission!=null&&other.mission!=null&&mission!=other.mission||
                participant!=null&&other.participant!=null&&participant!=other.participant)return false
            if(mission!=null&&mission==other.mission||participant!=null&&participant==other.participant)return true
            return category==other.category&&title==other.title&&meters==other.meters
        }
    }
    enum class Result { KNOWN_ZERO, HELD_OR_UNCERTAIN, OWN_ENTERED_UNCERTAIN, ACCEPTED }
    internal fun fire(key:Key,live:()->Boolean,acquire:(Key)->Boolean,cancelZero:(Key)->Boolean,emit:()->Boolean):Result {
        if(!live())return Result.KNOWN_ZERO
        if(!acquire(key))return Result.HELD_OR_UNCERTAIN
        if(!live())return if(cancelZero(key))Result.KNOWN_ZERO else Result.HELD_OR_UNCERTAIN
        return try{if(emit())Result.ACCEPTED else Result.OWN_ENTERED_UNCERTAIN}
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(_:RuntimeException){Result.OWN_ENTERED_UNCERTAIN}
    }
    private fun from(day:String,row:JSONObject):Key? {
        val cat=Cat.ofName(row.optString("category"))?:return null
        if(row.optString("day")!=day)return null
        return Key.of(day,cat,row.optString("title"),row.optInt("meters"),row.optLong("mission"),row.optLong("participant"))
    }
    internal fun blocks(current:Key,old:Key,phase:String)=
        current.overlaps(old)&&phase=="EDGE"
    private fun entries(j:JSONObject?)=j?.optJSONArray("edges")?:JSONArray()
    private fun mutate(c:Context,key:Key,block:(JSONArray)->Boolean):Boolean=
        runCatching{ReliableLedger.mutate(c,AREA,key.day,ID){old->
            if(old!=null&&old.optJSONArray("edges")==null)return@mutate null
            val rows=entries(old)
            if(block(rows))JSONObject().put("edges",rows) else null
        }!=null}.getOrElse{if(it is kotlinx.coroutines.CancellationException)throw it else false}
    fun send(c:Context,key:Key,nonce:String,live:()->Boolean,emit:()->Boolean):Result {
        fun current()=nonce.isNotBlank()&&TokyoDate.of()==key.day&&ReserveDay.active==null&&live()
        return fire(key,::current,{
            mutate(c,key){rows->
                if(!current())return@mutate false
                // Only an actual potentially unsettled edge belongs in the authority index.
                for(i in rows.length()-1 downTo 0)if(rows.optJSONObject(i)?.optString("phase")=="ROUTED")rows.remove(i)
                for(i in 0 until rows.length()){
                    val row=rows.optJSONObject(i)?:return@mutate false
                    val old=from(key.day,row)?:return@mutate false
                    if(blocks(key,old,row.optString("phase")))return@mutate false
                }
                rows.put(JSONObject().put("day",key.day).put("category",key.category.name).put("title",key.title)
                    .put("meters",key.meters).put("mission",key.mission?:JSONObject.NULL)
                    .put("participant",key.participant?:JSONObject.NULL).put("phase","EDGE").put("nonce",nonce));true
            }
        },{
            mutate(c,key){rows->
                val i=(0 until rows.length()).singleOrNull{index->rows.optJSONObject(index)?.let{
                    it.optString("phase")=="EDGE"&&it.optString("nonce")==nonce&&from(key.day,it)==key
                }==true}?:return@mutate false
                rows.remove(i);true // exactly zero Android call, current nonce only
            }
        },emit)
    }
    fun routed(c:Context,key:Key,nonce:String,live:()->Boolean):Boolean=mutate(c,key){rows->
        if(!live()||TokyoDate.of()!=key.day||ReserveDay.active!=null)return@mutate false
        val index=(0 until rows.length()).singleOrNull{i->rows.optJSONObject(i)?.let{
            it.optString("phase")=="EDGE"&&it.optString("nonce")==nonce&&from(key.day,it)==key
        }==true}?:return@mutate false
        rows.remove(index);true
    }
}
