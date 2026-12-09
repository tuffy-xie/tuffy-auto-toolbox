package com.anapocket.auto

import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/** Per-entry monotonic deadline; neither service main nor an AlarmReceiver waits on the global Scheduler monitor for TM. */
internal class TomorrowDispatchLane(private val elapsed:()->Long,private val budgetMs:Long=3000L){
    private val lock=ReentrantLock(true)
    private val ends=ThreadLocal<Long>()
    fun remaining()=((ends.get()?:0L)-elapsed()).coerceIn(0L,budgetMs)
    fun run(onBusy:()->Unit,op:()->String,enteredAt:Long=elapsed()):String{
        val end=minOf(enteredAt+budgetMs,ends.get()?:Long.MAX_VALUE)
        val left=(end-elapsed()).coerceIn(0L,budgetMs)
        if(left==0L||!lock.tryLock(left,TimeUnit.MILLISECONDS)){onBusy();return "admission_wait_expired"}
        val prev=ends.get()
        try{ends.set(minOf(end,prev?:Long.MAX_VALUE))
            if(remaining()<=0L){onBusy();return "admission_wait_expired"}
            return op()
        }finally{if(prev==null)ends.remove() else ends.set(prev);lock.unlock()}
    }
}

/** The watchdog ONLY releases a BroadcastReceiver PendingResult. It never starts or schedules app work.
 * Callers supply the actual onReceive entry time; neither a queued worker nor slow legacy boot work
 * can grant a fresh business budget or keep an already-expired PendingResult open. */
internal class TomorrowReceiveReceipt(private val elapsed:()->Long,private val budgetMs:Long=3000L){
    fun dispatch(enteredAt:Long,finish:()->Unit,timeout:(Long,()->Unit)->(()->Unit),
                 submit:(()->Unit)->Unit,vararg jobs:()->Unit){
        val closed=java.util.concurrent.atomic.AtomicBoolean(false)
        val left=java.util.concurrent.atomic.AtomicInteger(jobs.size)
        fun done(){if(closed.compareAndSet(false,true))finish()}
        val delay=(enteredAt+budgetMs-elapsed()).coerceIn(0L,budgetMs)
        val disarm=timeout(delay,::done)
        try{
            for(job in jobs)submit{
                try{job()}finally{if(left.decrementAndGet()==0){done();disarm()}}
            }
        }catch(e:RuntimeException){done();disarm();throw e}
    }
    companion object{
        private val clock=java.util.concurrent.ScheduledThreadPoolExecutor(1,{r->
            Thread(r,"tm-receipt-finish").apply{isDaemon=true}
        }).apply{removeOnCancelPolicy=true}
        private val scope=kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()+kotlinx.coroutines.Dispatchers.IO)
        fun start(enteredAt:Long,finish:()->Unit,vararg jobs:()->Unit)=startBounded(enteredAt,3000L,finish,*jobs)
        fun startBounded(enteredAt:Long,budgetMs:Long,finish:()->Unit,vararg jobs:()->Unit){
            TomorrowReceiveReceipt(android.os.SystemClock::elapsedRealtime,budgetMs).dispatch(enteredAt,finish,{delay,action->
                val f=clock.schedule({action()},delay,TimeUnit.MILLISECONDS)
                val cancel:()->Unit={f.cancel(false);Unit};cancel
            },{job->scope.launch{job()}},*jobs)
        }
    }
}

/** One physical BootReceiver result, two distinct protections. The higher priority old daily bootstrap
 * can finish after the TM business deadline; neither protection schedules, starts, or repeats business. */
internal object BootReceiptProtection{
    const val TM_MS=3000L
    const val DAILY_PLATFORM_MS=8000L // bounded receiver protection from the original entry, not a business alarm
    fun start(finish:()->Unit,protect:(Long,()->Unit,()->Unit)->Unit,daily:()->Unit,tm:()->Unit){
        val mask=java.util.concurrent.atomic.AtomicInteger(0)
        fun release(bit:Int){
            while(true){
                val old=mask.get();if((old and bit)!=0)return
                val next=old or bit
                if(mask.compareAndSet(old,next)){if(next==3)finish();return}
            }
        }
        // Submit the existing daily bootstrap first: it must not rely on the scheduling/logging of TM.
        protect(DAILY_PLATFORM_MS,{release(1)},daily)
        protect(TM_MS,{release(2)},tm)
    }
}
/** Run the bounded business/receipt decision before preparing the local log. A slow cold logger has
 * no authority to re-enter the decision or renew its original budget. A status line is not proof of fsync. */
internal object TomorrowWakeEvidence{
    fun capture(decide:()->String,detail:()->String,prepareLocal:()->Unit,emit:(String)->Unit){
        val result=decide();val hint=detail()
        val unavailable=try{prepareLocal();false}
            catch(e:java.io.IOException){true}
            catch(e:SecurityException){true}
            catch(e:IllegalStateException){true}
        emit(result+(if(hint.isEmpty())"" else " "+hint)+(if(unavailable)" local_sink_unavailable" else ""))
    }
}
