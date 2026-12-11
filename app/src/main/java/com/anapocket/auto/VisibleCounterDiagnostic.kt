package com.anapocket.auto

import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/** Passive preflight only; scheduler and controller do not consume its sidecar or its Unit return. */
internal object VisibleCounterDiagnostic {
    suspend fun collect(svc:AutoAccessibilityService,date:String,run:String,fixedLive:(()->Boolean)?=null,onSeen:(Int)->Unit={}){
        try {
            val owner=CheckinRuntime.ownership.owner()?:return
            fun live()=owner.app=="ANA"&&owner.run==run&&CheckinRuntime.ownership.valid(owner,SystemClock.elapsedRealtime())&&
                AutoAccessibilityService.isRunning&&AutoAccessibilityService.currentRunId==run&&(if(fixedLive==null)AutoAccessibilityService.activeRoutineDay()==date else UnifiedSweepFacts.id(run,"FX")&&fixedLive())&&
                AutoAccessibilityService.isConnected()&&!AutoAccessibilityService.stopRequested&&TokyoDate.of()==date&&
                NativeDailyLaunchRecovery.awakeUnlocked(svc)&&AccountSafetyStore.pending(svc)==null&&CheckinRuntime.activeApp==null
            if(!live()||AutoAccessibilityService.foregroundActivity!=VisibleDailyCounter.HOME)return
            fun latest()=OfficialAdStore.attempts(svc,date,readOnly=true).lastOrNull()
            val original=latest()?.takeIf{VisibleDailyCounter.candidate(it,date)}?:return
            val ui=Ui(svc)
            // Same native pane reader as the active daily runner. This rail still has no navigation, ledger or viewing port.
            fun frame():VisibleDailyCounter.Frame? =
                NativeDailySurface.read(svc,ui,::live)?.takeIf{live()&&latest()==original}
                    ?.let{VisibleDailyCounter.Frame(it.window,it.value)}
            withTimeoutOrNull(4800L){
                VisibleDailyCounter.observe(original.officialBefore,::frame,SystemClock::elapsedRealtime,{delay(1000L)}){r->
                    // This is an observation of displayed text, not evidence of the server's business date.
                    if(live()&&latest()==original){
                        onSeen(r.observed)
                        val at=System.currentTimeMillis()
                        Evidence.write(svc,"visible_daily_counter_"+run+".json",JSONObject().put("type","already_visible_unbound_v1")
                            .put("observedAt",at).put("observedAtJst",TokyoDate.time(at)).put("routineDay",date).put("routineRun",run)
                            .put("originalRun",original.runId).put("index",original.index).put("startedAt",original.startedAt)
                            .put("baseline",original.officialBefore).put("displayed",r.observed).put("relation",r.relation)
                            .put("serverRefreshed",false).put("receiptAttributed",false).toString())
                    }
                }
            }
        }catch(e:CancellationException){throw e}
        catch(e:Exception){Logger.w("ADCOUNTERDIAG","visible_counter_probe_unavailable "+e.javaClass.simpleName)}
    }
}
