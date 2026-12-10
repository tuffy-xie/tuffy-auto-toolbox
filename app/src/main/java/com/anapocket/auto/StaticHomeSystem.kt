package com.anapocket.auto

import android.content.Context
import android.content.pm.PackageManager
import android.os.Looper
import android.os.SystemClock
import android.os.UserManager
import java.io.BufferedInputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Read-only, under the application's existing DUMP permission. No shell, ADB, writes, raw reporting or elevated fallback. */
internal object StaticHomeSystem {
    data class Sample(val proof:StaticHomeAuthority.Match,val since:Long)
    data class Verdict(val sample:Sample?=null,val reason:FixedHomeGate.Why=FixedHomeGate.Why.STATIC_HOME_SOURCE_UNVERIFIED)
    private val pool=Executors.newFixedThreadPool(2){r->Thread(r,"fixed-home-view").apply{isDaemon=true}}
    private val busy=AtomicBoolean(false)
    private class Pipe(val wm:Boolean,val stop:AtomicBoolean,val deadline:Long){
        val proc=AtomicReference<Process?>()
        fun cancel(){proc.get()?.destroyForcibly()}
        fun run():StaticHomeAuthority.Fields?{
            if(stop.get()||SystemClock.elapsedRealtime()>=deadline)return null
            val args=if(wm)arrayOf("/system/bin/dumpsys","-t","1","window") else arrayOf("/system/bin/dumpsys","-t","1","activity","activities")
            val p=ProcessBuilder(*args).redirectErrorStream(true).start()
            proc.set(p)
            try{
                if(stop.get())return null
                val out=StaticHomeAuthority.Fields(wm);val buf=ByteArray(8192)
                // The prefix buffer is cleared per newline. Non-current/historical lines are never retained.
                val prefix=StringBuilder(512);var longLine=false;var bytes=0
                BufferedInputStream(p.inputStream).use{stream->
                    while(!stop.get()&&SystemClock.elapsedRealtime()<deadline){
                        val n=stream.read(buf);if(n<0)break
                        bytes+=n;if(bytes>256*1024)return null
                        for(i in 0 until n){val c=(buf[i].toInt() and 255).toChar()
                            if(c=='\n'){
                                out.line(if(longLine)prefix.toString()+"<truncated>" else prefix.toString())
                                prefix.setLength(0);longLine=false
                            }else if(c!='\r'){if(prefix.length<512)prefix.append(c) else longLine=true}
                        }
                    }
                }
                if(prefix.isNotEmpty()||longLine)return null // partial final line: never accept a truncated dump
                val rem=deadline-SystemClock.elapsedRealtime()
                if(stop.get()||rem<=0||!p.waitFor(rem,TimeUnit.MILLISECONDS)||p.exitValue()!=0)return null
                return out
            }finally{proc.compareAndSet(p,null);p.destroyForcibly()}
        }
    }
    private fun user(c:Context):Boolean{
        if(android.os.Build.VERSION.SDK_INT<31)return false
        val u=(c.getSystemService(Context.USER_SERVICE) as? UserManager)?:return false
        return try{c.checkSelfPermission("android.permission.DUMP")==PackageManager.PERMISSION_GRANTED&&
            StaticHomeAuthority.user(true,u.isSystemUser,u.isUserForeground,u.isUserUnlocked,u.isManagedProfile)
        }catch(e:SecurityException){false}
    }
    fun read(c:Context,pkg:String,cls:String):Verdict{
        fun no(why:FixedHomeGate.Why)=Verdict(null,why)
        if(Looper.myLooper()==Looper.getMainLooper())return no(FixedHomeGate.Why.STATIC_HOME_SOURCE_UNVERIFIED)
        if(!user(c))return no(FixedHomeGate.Why.STATIC_HOME_PERMISSION_OR_PROFILE)
        if(!busy.compareAndSet(false,true))return no(FixedHomeGate.Why.STATIC_HOME_SOURCE_UNVERIFIED)
        val start=SystemClock.elapsedRealtime();val deadline=start+460;val stop=AtomicBoolean(false)
        val w=Pipe(true,stop,deadline);val a=Pipe(false,stop,deadline)
        val wf=pool.submit(Callable{w.run()});val af=pool.submit(Callable{a.run()})
        fun remaining()=(deadline-SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        return try{
            val ws=wf.get(remaining(),TimeUnit.MILLISECONDS)?:return no(if(remaining()==0L)FixedHomeGate.Why.STATIC_HOME_OS_TIMEOUT else FixedHomeGate.Why.STATIC_HOME_WM_INCOMPLETE)
            val asrc=af.get(remaining(),TimeUnit.MILLISECONDS)?:return no(if(remaining()==0L)FixedHomeGate.Why.STATIC_HOME_OS_TIMEOUT else FixedHomeGate.Why.STATIC_HOME_ATM_INCOMPLETE)
            if(!user(c))return no(FixedHomeGate.Why.STATIC_HOME_PERMISSION_OR_PROFILE)
            if(SystemClock.elapsedRealtime()>=deadline)return no(FixedHomeGate.Why.STATIC_HOME_OS_TIMEOUT)
            if(!ws.valid())return no(FixedHomeGate.Why.STATIC_HOME_WM_INCOMPLETE)
            if(!asrc.valid())return no(FixedHomeGate.Why.STATIC_HOME_ATM_INCOMPLETE)
            StaticHomeAuthority.agree(ws,asrc,pkg,cls)?.let{Verdict(Sample(it,start))}?:no(FixedHomeGate.Why.STATIC_HOME_OS_MISMATCH)
        }catch(e:InterruptedException){Thread.currentThread().interrupt();no(FixedHomeGate.Why.STATIC_HOME_SOURCE_UNVERIFIED)}
         catch(e:java.util.concurrent.ExecutionException){no(FixedHomeGate.Why.STATIC_HOME_SOURCE_UNVERIFIED)}catch(e:java.util.concurrent.TimeoutException){no(FixedHomeGate.Why.STATIC_HOME_OS_TIMEOUT)}
        finally{stop.set(true);w.cancel();a.cancel();wf.cancel(true);af.cancel(true);busy.set(false)}
    }
}
