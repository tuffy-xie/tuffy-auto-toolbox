package com.anapocket.auto

/** Logical 1006 obligation, separate from whatever Android actually registered. */
internal object TomorrowRecheck {
    data class Hold(val deliveredAt:Long,val checkedAt:Long,val run:String,val process:String)
    data class Admission(val run:String,val day:String,val checkedAt:Long,val expiresAt:Long) {
        fun timeValid(now:Long)=now>=checkedAt&&now<expiresAt&&TokyoDate.of(now)==day
        fun mayBegin(now:Long,currentRun:String,stopped:Boolean)=!stopped&&currentRun==run&&timeValid(now)
    }
    fun admission(hold:Hold):Admission{
        val day=TokyoDate.of(hold.checkedAt)
        val firstIneligible=TomorrowWindowPolicy.STOP_MINUTE-TomorrowWindowPolicy.MIN_ROOM_MINUTES+1L
        val midnight=java.time.LocalDate.parse(day).atStartOfDay(java.time.ZoneId.of("Asia/Tokyo")).toInstant().toEpochMilli()
        return Admission(hold.run,day,hold.checkedAt,midnight+firstIneligible*60_000L)
    }
    data class Plan(val start:Int,val nominalAt:Long,val recheckAt:Long?=null,val hold:Hold?=null,val recoveryAt:Long?=null) {
        val scheduled:Set<Long> get()=setOfNotNull(nominalAt,recheckAt,recoveryAt)
        fun encode()="$start:$nominalAt:${recheckAt?:0L}"+
            (hold?.let{":${it.deliveredAt}:${it.checkedAt}:${it.run}:${it.process}"}.orEmpty())+
            (recoveryAt?.let{"|$it"}.orEmpty())
    }
    enum class Progress { NOT_BEGUN, ACTIVE, BEGUN, UNKNOWN }
    enum class Write { SAVED, FAILED_RESTORED, RESTORE_UNCONFIRMED }

    /** Call under the scheduler lock. Android can expose failed commit values in its process cache. */
    class PlanWriteGuard {
        private class Prior(val raw:String?)
        private var uncertain:Prior?=null
        fun ready(commit:(String?)->Boolean):Boolean{
            val prior=uncertain?:return true
            if(!commit(prior.raw))return false
            uncertain=null
            return true
        }
        fun save(prior:String?,replacement:String?,commit:(String?)->Boolean):Write{
            if(uncertain!=null)return Write.RESTORE_UNCONFIRMED
            if(commit(replacement))return Write.SAVED
            if(commit(prior))return Write.FAILED_RESTORED
            uncertain=Prior(prior)
            return Write.RESTORE_UNCONFIRMED
        }
    }

    interface Port {
        val process:String
        fun ready():Boolean
        fun load():Plan?
        fun save(plan:Plan?):Boolean
        fun arm(previous:Set<Long>,next:Set<Long>)
        fun newHold(deliveredAt:Long,now:Long):Hold
        fun progress(hold:Hold):Progress
        fun note(message:String){}
    }
    fun decode(s:String?):Plan? {
        val segments=s?.split('|')?:return null
        if(segments.size>2)return null
        val raw=segments[0].split(':')
        val recovery=if(segments.size==2)segments[1].toLongOrNull()?.takeIf{it>0L}?:return null else null
        if(raw.size!=3&&raw.size!=7)return null
        val start=raw[0].toIntOrNull()?.takeIf{it in 0..(TomorrowWindowPolicy.STOP_MINUTE-30)}?:return null
        val normal=raw[1].toLongOrNull()?.takeIf{it>0L}?:return null
        val recheck=raw[2].toLongOrNull()?.takeIf{it>=0L}?:return null
        val hold=if(raw.size==3)null else {
            val fired=raw[3].toLongOrNull()?.takeIf{it>0L}?:return null
            val at=raw[4].toLongOrNull()?.takeIf{it>=fired&&sameDay(it,fired)}?:return null
            val run=raw[5].takeIf{it.startsWith("TM")&&it.length in 3..64}?:return null
            val process=raw[6].takeIf{it.isNotBlank()&&it.length<=64}?:return null
            Hold(fired,at,run,process)
        }
        return Plan(start,normal,recheck.takeIf{it>0L},hold,recovery)
    }
    private fun sameDay(a:Long,b:Long)=TokyoDate.of(a)==TokyoDate.of(b)
    private fun liveRetry(at:Long, now:Long, start:Int):Boolean=
        sameDay(at,now)&&TomorrowClock.nowMinute(at)>=start&&
            TomorrowWindowPolicy.hasRoom(TomorrowClock.nowMinute(at))&&
            TomorrowWindowPolicy.hasRoom(TomorrowClock.nowMinute(now))
    private fun current(old:Plan?,now:Long,start:Int):Plan{
        val p=old?.takeIf{it.start==start}?:return Plan(start,TomorrowAlarm.nextAt(now,start))
        val fresh=TomorrowAlarm.nextAt(now,start)
        val normal=p.nominalAt.takeIf{
            TomorrowAlarm.nextAt(it-60_000L,start)==it&&
                ((sameDay(it,now)&&TomorrowWindowPolicy.hasRoom(TomorrowClock.nowMinute(now)))||
                    (it>=now&&sameDay(it,now+86_400_000L)))
        }?:fresh
        val retry=p.recheckAt?.takeIf{liveRetry(it,now,start)}
        val held=p.hold?.takeIf{sameDay(it.checkedAt,now)&&TomorrowWindowPolicy.hasRoom(TomorrowClock.nowMinute(now))}
        return Plan(start,normal,retry,held,p.recoveryAt?.takeIf{liveRetry(it,now,start)})
    }
    private fun times(p:Plan?,hold:Boolean):Set<Long> =
        p?.let{it.scheduled+setOfNotNull(it.hold?.deliveredAt?.takeIf{hold})}.orEmpty()

    private fun update(p:Port,old:Plan?,next:Plan?,armHold:Boolean=false,issueRecovery:Boolean=false):Boolean{
        if(old!=next&&!p.save(next))return false
        // A durable failure marker permits only its initial reassertion. Ordinary reconnect must neither
        // issue it again nor cancel an already queued recovery while the same marker remains in force.
        val recovery=if(issueRecovery)null else next?.recoveryAt
        val keepQueued=recovery?.takeIf{old?.recoveryAt==it}
        p.arm(times(old,true)-setOfNotNull(keepQueued),times(next,armHold)-setOfNotNull(recovery))
        return true
    }
    private fun recoverFailedClaim(p:Port,plan:Plan,now:Long,firedAt:Long){
        if(!p.ready()||p.load()!=plan){
            p.note("wakeup claim and original restore not confirmed; no replacement")
            return
        }
        if(plan.recoveryAt!=null){
            p.note("wakeup write still unconfirmed after one reassertion; keep the independent normal slot")
            val attempted=setOf(plan.recoveryAt,firedAt)
            // Do not feed this consumed token back to Android, even if a different normal slot just failed too.
            val untouched=times(plan,false)-attempted
            p.arm(untouched,untouched)
            return
        }
        val next=plan.copy(
            nominalAt=if(firedAt==plan.nominalAt)TomorrowAlarm.nextAt(now,plan.start) else plan.nominalAt,
            recoveryAt=firedAt
        )
        if(update(p,plan,next,issueRecovery=true))p.note("original wakeup identity reassertion requested once")
        else p.note("wakeup reassertion marker write not confirmed; no replacement")
    }
    private fun afterDelivery(plan:Plan,now:Long,hold:Hold):Plan=plan.copy(
        nominalAt=if(plan.nominalAt<=now)TomorrowAlarm.nextAt(now,plan.start) else plan.nominalAt,
        recheckAt=plan.recheckAt?.takeIf{it>now},
        hold=hold,
        recoveryAt=null
    )
    private fun finishPlan(claimed:Plan,now:Long,deferred:Boolean):Plan{
        val checkedAt=checkNotNull(claimed.hold).checkedAt
        val oldRetry=claimed.recheckAt?.takeIf{liveRetry(it,now,claimed.start)}
        val newAt=(now+TomorrowWindowPolicy.RECHECK_MINUTES*60_000L)
            .takeIf{deferred&&sameDay(checkedAt,now)&&liveRetry(it,now,claimed.start)}
        return current(claimed.copy(hold=null,recoveryAt=null,recheckAt=if(!deferred)null else listOfNotNull(oldRetry,newAt).minOrNull()),now,claimed.start)
    }
    fun schedule(p:Port,now:Long,start:Int,enabled:Boolean):Boolean{
        if(!p.ready())return false
        val old=p.load()
        val next=if(enabled)current(old,now,start) else null
        val status=next?.hold?.let(p::progress)
        return when(status){
            Progress.BEGUN->update(p,old,finishPlan(checkNotNull(next),now,false))
            else->update(p,old,next,armHold=status==Progress.NOT_BEGUN)
        }
    }

    /** A physical trigger must match an exact valid due slot or a recoverable handoff of that same slot. */
    fun claim(p:Port,now:Long,start:Int,enabled:Boolean,firedAt:Long?):Plan?{
        if(!p.ready())return null
        val old=p.load()
        val plan=if(enabled)current(old,now,start) else null
        if(plan==null||old!=plan){if(old!=plan)schedule(p,now,start,enabled);return null}
        if(firedAt==null||!sameDay(firedAt,now)||
            (firedAt!=plan.hold?.deliveredAt&&firedAt !in plan.scheduled))return null
        if(now<firedAt){schedule(p,now,start,enabled);return null}
        plan.hold?.let{held->
            when(p.progress(held)){
                Progress.BEGUN->{update(p,plan,finishPlan(plan,now,false));return null}
                Progress.ACTIVE,Progress.UNKNOWN->return null
                Progress.NOT_BEGUN->{
                    // Reclaim the original run in the replacement process. Coalesce any other already-due slot.
                    val adopted=afterDelivery(plan,now,held.copy(checkedAt=maxOf(held.checkedAt,now),process=p.process))
                    return adopted.takeIf{update(p,plan,it)}.also{if(it==null)recoverFailedClaim(p,plan,now,firedAt)}
                }
            }
        }
        val claimed=afterDelivery(plan,now,p.newHold(firedAt,now))
        return claimed.takeIf{update(p,plan,it)}.also{if(it==null)recoverFailedClaim(p,plan,now,firedAt)}
    }

    /** Only a real business begin or an explicit gate/terminal decision retires this exact handoff. */
    fun finish(p:Port,claimed:Plan,now:Long,deferred:Boolean):Boolean{
        if(!p.ready()||claimed.hold==null)return false
        val saved=p.load()
        if(saved!=claimed)return false
        return update(p,saved,finishPlan(claimed,now,deferred))
    }
}

