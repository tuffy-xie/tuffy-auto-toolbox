package com.anapocket.auto

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent

/** Physical system calls shared by the original daily run and fixed slots. This object owns NO authority:
 * no timer, identity, screen gesture, retry, prior receipt, or fallback to a different app. Each caller
 * retains its own authenticated lifecycle, protection and callback. No task is started by resolving an intent. */
internal object OrdinaryAndroidEntry {
    enum class Launch { ORIGINAL_DAILY, VERIFIED_FIXED }

    internal fun <T> prepare(mode:Launch, resolve:()->T?, component:(T)->String?, flags:(T,Launch)->Unit):T? {
        val i=resolve()?:return null
        if(mode==Launch.VERIFIED_FIXED && component(i)!=StartupPolicy.ANA)return null
        flags(i,mode)
        return i
    }
    fun anaIntent(c:Context, mode:Launch):Intent?=prepare(mode,
        {c.packageManager.getLaunchIntentForPackage(StartupPolicy.ANA)}, {it.component?.packageName}){i,m->
        when(m){
            Launch.ORIGINAL_DAILY->i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            Launch.VERIFIED_FIXED->i.flags=Intent.FLAG_ACTIVITY_NEW_TASK
        }
    }
    fun send(c:Context,i:Intent){c.startActivity(i)}
    fun showForOrdinaryWake(a:Activity){a.setShowWhenLocked(true);a.setTurnScreenOn(true)}
    fun askSystemToDismiss(a:Activity, km:KeyguardManager, cb:KeyguardManager.KeyguardDismissCallback){
        km.requestDismissKeyguard(a,cb)
    }
}
