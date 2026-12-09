package com.anapocket.auto

import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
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
            fun frame():VisibleDailyCounter.Frame? {
                if(!live()||AutoAccessibilityService.foregroundActivity!=VisibleDailyCounter.HOME)return null
                val root=ui.root()?:return null
                if(root.windowId<0||root.packageName?.toString()!=StartupPolicy.ANA)return null
                val windows=svc.windows
                val app=windows.singleOrNull{it.id==root.windowId&&it.isActive&&it.isFocused&&it.type==AccessibilityWindowInfo.TYPE_APPLICATION}?:return null
                if(windows.any{it.id!=app.id&&(it.isFocused||it.isActive||it.type==AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY||
                        it.type==AccessibilityWindowInfo.TYPE_INPUT_METHOD||it.type==AccessibilityWindowInfo.TYPE_APPLICATION&&it.layer>=app.layer)})return null
                // Refresh only accessibility metadata of this existing node, not the page/tab or service cache.
                if(!root.refresh()||root.packageName?.toString()!=StartupPolicy.ANA||root.windowId!=app.id)return null
                val labels=mutableListOf<VisibleDailyCounter.Label>();val ids=mutableSetOf<String>()
                var editable=false;var total=0
                fun visit(n:AccessibilityNodeInfo,parent:Int?,depth:Int):Boolean{
                    if(++total>2000||depth>40)return false
                    if(!n.isVisibleToUser)return true
                    if(n.windowId!=app.id||n.packageName?.toString()!=StartupPolicy.ANA)return false
                    val index=labels.size
                    labels+=VisibleDailyCounter.Label(ui.label(n),n.className?.toString().orEmpty(),n.isClickable,parent)
                    n.viewIdResourceName?.let{ids+=it};editable=editable||n.isEditable
                    for(i in 0 until n.childCount){val child=n.getChild(i)?:return false;if(!visit(child,index,depth+1))return false}
                    return true
                }
                if(!visit(root,null,0))return null
                val ls=labels.map{it.text}
                if(editable||AdSignals.receipt(ls)||AdSignals.error(ls)||AccountRiskPolicy.detect(RiskFrame(StartupPolicy.ANA,false,ls,ids,editable))!=null)return null
                val value=VisibleDailyCounter.parse(labels)?:return null
                val end=ui.root()?:return null
                if(end.windowId!=app.id||end.packageName?.toString()!=StartupPolicy.ANA||!live()||
                    AutoAccessibilityService.foregroundActivity!=VisibleDailyCounter.HOME||latest()!=original)return null
                return VisibleDailyCounter.Frame(app.id,value)
            }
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
