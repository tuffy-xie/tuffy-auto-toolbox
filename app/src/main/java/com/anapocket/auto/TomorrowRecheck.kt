package com.anapocket.auto

/** Single 1006 wakeup. The nominal calendar slot and a same-day deferral are separate obligations. */
internal object TomorrowRecheck {
    data class Plan(val start:Int,val nominalAt:Long,val recheckAt:Long?=null) {
        val alarmAt:Long get()=minOf(nominalAt,recheckAt?:nominalAt)
        fun encode()="$start:$nominalAt:${recheckAt?:0L}"
    }
    interface Port {
        fun load():Plan?
        fun save(plan:Plan?):Boolean
        fun arm(previous:Long?, next:Long?)
    }
    fun decode(s:String?):Plan? {
        val raw=s?.split(':')?:return null
        if(raw.size!=3)return null
        val start=raw[0].toIntOrNull()?.takeIf{it in 0..(TomorrowWindowPolicy.STOP_MINUTE-30)}?:return null
        val normal=raw[1].toLongOrNull()?.takeIf{it>0L}?:return null
        val recheck=raw[2].toLongOrNull()?.takeIf{it>=0L}?:return null
        return Plan(start,normal,recheck.takeIf{it>0L})
    }
    private fun sameDay(a:Long,b:Long)=TokyoDate.of(a)==TokyoDate.of(b)
    private fun liveRetry(at:Long, now:Long, start:Int):Boolean=
        sameDay(at,now)&&TomorrowClock.nowMinute(at)>=start&&
            TomorrowWindowPolicy.hasRoom(TomorrowClock.nowMinute(at))&&
            TomorrowWindowPolicy.hasRoom(TomorrowClock.nowMinute(now))
    private fun current(old:Plan?, now:Long,start:Int):Plan {
        val p=old?.takeIf{it.start==start}?:return Plan(start,TomorrowAlarm.nextAt(now,start))
        val fresh=TomorrowAlarm.nextAt(now,start)
        val normal=p.nominalAt.takeIf{
            TomorrowAlarm.nextAt(it-60_000L,start)==it&&
                ((sameDay(it,now)&&TomorrowWindowPolicy.hasRoom(TomorrowClock.nowMinute(now)))||
                    (it>=now&&sameDay(it,now+86_400_000L))) // keep consumed slots retired if the JST wall clock moves back
        }?:fresh
        return Plan(start,normal,p.recheckAt?.takeIf{liveRetry(it,now,start)})
    }
    private fun update(p:Port,old:Plan?,next:Plan?):Boolean{
        if(old!=next&&!p.save(next))return false
        p.arm(old?.alarmAt,next?.alarmAt)
        return true
    }
    fun schedule(p:Port,now:Long,start:Int,enabled:Boolean):Boolean{
        val old=p.load()
        return update(p,old,if(enabled)current(old,now,start) else null)
    }
    /** A stale or early Android delivery cannot authorize a run. Persist the claim before invoking the business gate. */
    fun claim(p:Port,now:Long,start:Int,enabled:Boolean,firedAt:Long?):Plan?{
        val old=p.load()
        val plan=if(enabled)current(old,now,start) else null
        if(plan==null||old!=plan||firedAt!=plan.alarmAt||now<plan.alarmAt||!sameDay(plan.alarmAt,now)){
            if(old!=plan||(plan!=null&&firedAt==plan.alarmAt&&now<plan.alarmAt))update(p,old,plan)
            return null
        }
        val next=plan.copy(
            nominalAt=if(plan.nominalAt<=now)TomorrowAlarm.nextAt(now,start) else plan.nominalAt,
            recheckAt=plan.recheckAt?.takeIf{it>now}
        )
        return next.takeIf{update(p,plan,it)}
    }
    /** Start/refusal/skip call this under the same scheduler lock as schedule and claim. */
    fun finish(p:Port,claimed:Plan,now:Long,deferred:Boolean):Boolean{
        val saved=p.load()
        if(saved!=claimed)return false
        val newAt=(now+TomorrowWindowPolicy.RECHECK_MINUTES*60_000L)
            .takeIf{deferred&&liveRetry(it,now,claimed.start)}
        val next=claimed.copy(recheckAt=if(!deferred)null else listOfNotNull(claimed.recheckAt,newAt).minOrNull())
        return next==claimed||update(p,saved,next)
    }
}

