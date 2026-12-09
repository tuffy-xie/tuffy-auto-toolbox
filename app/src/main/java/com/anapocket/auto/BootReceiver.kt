package com.anapocket.auto

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val enteredAt=android.os.SystemClock.elapsedRealtime()
        val receipt=goAsync();val app=context.applicationContext;val action=intent?.action
        BootReceiptProtection.start({receipt.finish()},{budget,release,work->
            TomorrowReceiveReceipt.startBounded(enteredAt,budget,release,work)
        },daily={
            try{Logger.init(app);Logger.i("BOOT","action="+action);Scheduler.scheduleDailyBootstrap(app)}
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){Logger.w("BOOT","reschedule_unverified "+e.javaClass.simpleName)}
        },tm={
            Scheduler.scheduleTomorrow(app,afterBoot=TomorrowSlot.freshBoot(action),enteredAt=enteredAt)
        })
    }
}
