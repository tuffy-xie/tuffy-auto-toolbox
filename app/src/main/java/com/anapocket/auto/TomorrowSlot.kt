package com.anapocket.auto

import android.content.SharedPreferences
import org.json.JSONObject

/** One AlarmManager identity (1006). The ticket authorizes a wake, never business or ad work.
 * Access serialized by Scheduler. Both storage and the OS can fail; only an acknowledged plan can be delivered. */
internal class TomorrowSlot(
    private val p:SharedPreferences, private val now:()->Long, private val current:()->RetrySettings?,
    private val arm:(Long,String)->Unit, private val cancel:()->Unit,
    private val nonce:()->String={java.util.UUID.randomUUID().toString()}, private val withinBudget:()->Boolean={true},private val dayFirstGrid:Boolean=false
) {
    companion object {
        const val INITIAL="tm-initial"
        const val REQUEST=1006
        val configFence=RetrySelectionFence()
        fun freshBoot(action:String?)=action==android.content.Intent.ACTION_BOOT_COMPLETED
        // On timeout acquiring the scheduling lane, preserve the actual received identity as a denial marker.
        // Distinct key per original id: a stale call can never suppress a newer one. No arm/claim/business.
        fun noteUnadmittedDelivery(p:SharedPreferences,id:String?,time:Long):Boolean{
            if(id==null)return false
            val j=p.getString("plan",null)?.let{JSONObject(it)}?:return false
            if(j.getString("id")!=id||j.getString("phase")!="ARMED"||j.getLong("at")>time)return false
            p.edit().putLong("seen:"+id,time).apply()
            return true // observed in process; asynchronous storage is not a guaranteed durable OS receipt
        }
        fun config(s:AppSettings)=listOf(s.enabled.toString(),s.mode.name,s.tomorrowHour.toString(),s.tomorrowMinute.toString()).joinToString("/")
    }
    private enum class Phase { PREPARED, ARMED, RECEIVED_NO_ADMISSION, CLAIMED, OFF }
    private data class Slot(val id:String,val epoch:String,val cfg:String,val date:String,val created:Long,val at:Long,val retry:Boolean,val phase:Phase){
        fun encoded()=JSONObject().put("id",id).put("epoch",epoch).put("cfg",cfg).put("date",date)
            .put("created",created).put("at",at).put("retry",retry).put("phase",phase.name).toString()
        fun match(s:RetrySettings)=epoch==s.tomorrowEpoch&&cfg==config(s.settings)
    }
    private fun read():Slot?=p.getString("plan",null)?.let{val j=JSONObject(it);Slot(j.getString("id"),j.getString("epoch"),j.getString("cfg"),j.getString("date"),
        j.getLong("created"),j.getLong("at"),j.getBoolean("retry"),Phase.valueOf(j.getString("phase"))).let{
            if(it.phase==Phase.ARMED&&p.contains("seen:"+it.id))it.copy(phase=Phase.RECEIVED_NO_ADMISSION) else it
        }}
    // A false SharedPreferences commit may have changed its in-memory map. Never accept it as an ARMED receipt.
    private var uncertain=false
    private fun write(s:Slot):Boolean{
        uncertain=true
        val edit=p.edit().putString("plan",s.encoded())
        // Only this private slot store is inspected. Clear obsolete denial markers, not newer slot identities.
        for(k in p.all.keys)if(k.startsWith("seen:")&&k!="seen:"+s.id)edit.remove(k)
        if(!edit.commit())return false
        uncertain=false;return true
    }
    private fun eligible(s:RetrySettings)=s.settings.enabled&&s.settings.mode.tomorrow&&(!dayFirstGrid||DayFirstGrid.minutes(start(s)).isNotEmpty())
    private fun cfg(s:RetrySettings)=(if(dayFirstGrid)DayFirstGrid.PREFIX else "")+config(s.settings)
    private fun nextDue(at:Long,s:RetrySettings)=if(dayFirstGrid)DayFirstGrid.next(at,start(s)) else TomorrowAlarm.nextAt(at,start(s))
    private fun start(s:RetrySettings)=TomorrowWindowPolicy.start(s.settings.tomorrowHour,s.settings.tomorrowMinute)
    private fun latest(s:RetrySettings)=withinBudget()&&current()?.let{withinBudget()&&it.tomorrowEpoch==s.tomorrowEpoch&&config(it.settings)==config(s.settings)}==true
    private fun valid(t:Slot,s:RetrySettings,time:Long):Boolean{
        if(t.epoch!=s.tomorrowEpoch||t.cfg!=cfg(s)||!eligible(s)||t.id.isBlank()||t.created<=0L||time<t.created||t.at<=t.created||
           TokyoDate.of(t.at)!=t.date)return false
        if(!t.retry)return t.at==nextDue(t.created,s)&&(!dayFirstGrid||DayFirstGrid.correctIdentity(t.id,TomorrowClock.nowMinute(t.at)==start(s)))
        if(dayFirstGrid)return false
        return TokyoDate.of(t.created)==t.date&&t.at-t.created==TomorrowWindowPolicy.RECHECK_MINUTES*60_000L&&
            TomorrowClock.nowMinute(t.created)>=start(s)&&TomorrowWindowPolicy.hasRoom(TomorrowClock.nowMinute(t.at))
    }
    /** No scheduling, mutation, catch-up or replacement. Called under the existing 1006 lane on IO. */
    internal fun futureManualGuard(s:RetrySettings,time:Long):Long?{
        if(uncertain||!withinBudget())return null
        val r=read()?:return null
        return r.at.takeIf{r.phase==Phase.ARMED&&valid(r,s,time)&&r.at>time&&withinBudget()}
    }
    private fun put(s:RetrySettings,t:Slot):String{
        if(!latest(s))return "stale_configuration"
        if(!write(t.copy(phase=Phase.PREPARED)))return "prepare_unverified"
        if(!latest(s))return "stale_configuration"
        if(!withinBudget()||t.at<=now())return "due_during_prepare_no_dispatch"
        arm(t.at,t.id)
        return if(write(t.copy(phase=Phase.ARMED)))"armed" else "ack_unverified"
    }
    private fun planned(s:RetrySettings,t:Long,at:Long,retry:Boolean)=Slot(if(dayFirstGrid)DayFirstGrid.identity(TomorrowClock.nowMinute(at)==start(s),nonce())else nonce(),s.tomorrowEpoch,cfg(s),TokyoDate.of(at),t,at,retry,Phase.PREPARED)
    /** Ordinary reconnect does not overwrite a shortly overdue, already armed OS wake awaiting delivery.
     * On boot AlarmManager has lost the wake. Never backdate it or create an immediate catch-up. */
    fun refresh(boot:Boolean=false):String{
        val s=current()?:return "settings_unavailable"
        val r=refreshAs(s,boot)
        if(boot&&(r=="due_during_prepare_no_dispatch"||r=="fresh_boot_crossed_before_restore")){
            // A true boot reset the OS slot. Only one fallback, strictly in the future at this new sample.
            // A second crossing, budget/storage failure or changed settings does not spin or dispatch work.
            val next=now()
            return "boot_next_nominal_"+put(s,planned(s,next,nextDue(next,s),false))
        }
        return r
    }
    private fun refreshAs(s:RetrySettings,boot:Boolean):String{
        val time=now();val old=read()
        if(!eligible(s)){
            if(!latest(s))return "stale_configuration"
            val off=planned(s,time,time,false).copy(phase=Phase.OFF)
            if(!write(off))return "off_unverified"
            cancel();return "disabled"
        }
        if(old!=null&&old.phase in setOf(Phase.ARMED,Phase.PREPARED)&&valid(old,s,time)){
            if(old.at>time){
                if(old.phase==Phase.ARMED&&!uncertain){
                    if(!latest(s))return "stale_configuration"
                    if(old.at<=now())return if(boot)"fresh_boot_crossed_before_restore" else "awaiting_already_due_os_delivery"
                    arm(old.at,old.id);return "restored_same_slot"
                }
                return put(s,old)
            }
            if(!boot&&!uncertain&&old.phase==Phase.ARMED&&TokyoDate.of(time)==old.date&&
                TomorrowWindowPolicy.hasRoom(TomorrowClock.nowMinute(time))){
                val fixed=nextDue(time,s)
                // Only an already OVERDUE slot yields. Never replace a future 22:39 ticket with 22:30.
                // At 22:30 itself no future 22:30 can be armed; leave a genuine in-flight delivery alone.
                val protect=TokyoDate.of(fixed)==old.date&&TomorrowClock.nowMinute(fixed)==TomorrowWindowPolicy.RESCAN_MINUTE&&
                    fixed>time&&fixed-time<=TomorrowWindowPolicy.RECHECK_MINUTES*60_000L
                if(!protect&&(!dayFirstGrid||time-old.at<=DayFirstGrid.GRACE))return "awaiting_already_due_os_delivery"
            }
        }
        return put(s,planned(s,time,nextDue(time,s),false))
    }
    /** Legacy untagged delivery is accepted only before any modern ticket and in an actual nominal minute.
     * Standalone stale/early receipts never mutate or displace another ticket. */
    fun delivery(id:String?,gate:(RetrySettings)->TomorrowGateResult,launch:()->Boolean):String=delivery(id,gate,launch,{})
    fun delivery(id:String?,gate:(RetrySettings)->TomorrowGateResult,launch:()->Boolean,origin:(DayReviewFacts.Origin?)->Unit,protectNext:Boolean=false,arrival:(DayFirstGrid.Arrival?)->Unit={}):String{
        val time=now();val old=read()
        if(uncertain)return "untrusted_or_disabled"
        if(old!=null&&(id!=old.id||old.phase!=Phase.ARMED))return "stale_or_early"
        // Unlike an unobserved OS alarm, an exact delivered one-shot has already been consumed.
        if(old!=null&&time>=old.at&& !write(old.copy(phase=Phase.RECEIVED_NO_ADMISSION)))return "receipt_unverified"
        val s=current()?:return "settings_unavailable"
        if(!eligible(s))return "untrusted_or_disabled"
        val t=if(old==null){
            if(dayFirstGrid)return "legacy_untagged_no_dispatch_"+refreshAs(s,false)
            if(id!=null||s.tomorrowEpoch!=INITIAL||TomorrowClock.nowMinute(time) !in TomorrowWindowPolicy.slots(start(s)))return "unbound_legacy"
            planned(s,time,time,false)
        }else{
            if(dayFirstGrid&&old.id==id&&!valid(old,s,time))return "obsolete_original_no_dispatch_"+refreshAs(s,false)
            if(id==null||old.id!=id||old.phase!=Phase.ARMED||!valid(old,s,time))return "stale_or_early"
            if(time<old.at){
                if(!latest(s)||now()>=old.at)return "slot_changed_during_early_check"
                arm(old.at,old.id) // A genuinely early one-shot might already have been consumed. Same id + same time only.
                return "early_restored_same_slot"
            }
            if(TokyoDate.of(time)!=old.date){
                // The consumed wake still owns the exact stored slot; restore only the next ordinary appointment.
                return "old_day_"+put(s,planned(s,time,nextDue(time,s),false))
            }
            old
        }
        val source=if(dayFirstGrid)DayFirstGrid.arrival(t.at,time,start(s)) else null
        if(dayFirstGrid&&source==null)return "late_or_cutoff_no_dispatch_"+refreshAs(s,false)
        arrival(source)
        if(!latest(s)||!write(t.copy(phase=Phase.CLAIMED)))return "claim_unverified"
        if(!latest(s)||TokyoDate.of(now())!=t.date)return "stale_after_claim"
        // Protect the next ordinary 1006 before slow official reads; no new alarm identity or deferred execution time.
        val secured=if(protectNext)put(s,planned(s,time,nextDue(time,s),false)) else null
        if(secured!=null&&secured!="armed")return "future_nominal_"+secured
        var decision=gate(s)
        var started=false
        if(decision===TomorrowGateResult.Start){
            // A durable settings change cannot pass a real start admission, even after a slow business gate read.
            configFence.delivery({},{
                val checked=now()
                if(latest(s)&&checked>=time&&TokyoDate.of(checked)==t.date&&TomorrowClock.nowMinute(checked)>=start(s)&&
                    TomorrowWindowPolicy.hasRoom(TomorrowClock.nowMinute(checked))){
                    // Re-evaluate all business priorities AFTER the potentially slow settings read/fence.
                    val final=gate(s);decision=final
                    val dispatchTime=now()
                    if(final===TomorrowGateResult.Start&&withinBudget()&&dispatchTime>=checked&&TokyoDate.of(dispatchTime)==t.date&&
                       TomorrowWindowPolicy.hasRoom(TomorrowClock.nowMinute(dispatchTime))){
                        origin(DayReviewFacts.origin(id,old?.phase==Phase.ARMED,t.retry,t.at,s,dispatchTime))
                        started=launch()
                    }
                }
            })
        }
        if(!latest(s))return "stale_after_gate"
        val checked=now();val due=checked+TomorrowWindowPolicy.RECHECK_MINUTES*60_000L
        val deferred=decision is TomorrowGateResult.Defer||decision===TomorrowGateResult.Start&&!started
        if(deferred&&!dayFirstGrid&&checked>=time&&TokyoDate.of(checked)==t.date&&TokyoDate.of(due)==t.date&&TomorrowWindowPolicy.hasRoom(TomorrowClock.nowMinute(due)))
            return "recheck_"+put(s,planned(s,checked,due,true))
        return if(secured=="armed")"nominal_armed" else "nominal_"+put(s,planned(s,checked,nextDue(checked,s),false))
    }
}
