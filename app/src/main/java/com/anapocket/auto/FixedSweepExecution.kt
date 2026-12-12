package com.anapocket.auto

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityWindowInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Real fixed-slot application entry. No call here can start a full routine, replay a video or claim a reward. */
internal object FixedSweepExecution {
    const val JOB_MS=100_000L
    private fun now()=System.currentTimeMillis()
    private fun mono()=SystemClock.elapsedRealtime()
    fun protected(c:Context,s:AppSettings,n:Long):Boolean{
        if(CheckinRuntime.activeApp!=null||CheckinRuntime.hasPending(c))return true
        // Delayed 1001/WorkManager/reconnect still owns first admission. A dispatched but partial run does NOT hold all day.
        if(Scheduler.dailyEntering)return true
        fun near(h:Int,m:Int,after:Long):Boolean{
            val d=FixedSweepPlan.date(n)
            return listOf(d.minusDays(1),d,d.plusDays(1)).any{
                val a=FixedSweepPlan.at(it,h*60+m);n in a-JOB_MS-10_000 until a+after
            }
        }
        // Leave normal start windows time to fire. Primary remains independent if its alarm came in late.
        if(s.mode.today&&near(s.hour,s.minute,CheckinClock.START_GRACE_MS))return true
        // 1006 must prove the day complete; a pending today never yields merely because the clock is at the reservation anchor.
        return CheckinApp.entries.any{val cfg=CheckinStore(c,it).config();cfg.enabled&&near(cfg.hour,cfg.minute,5*60_000L)}
    }
    fun current(c:Context,slot:FixedSweepPlan.Slot,rail:FixedSweepPlan.Rail,selected:RetrySettings):Boolean {
        val n=now()
        if(FixedSweepPlan.date(n).toString()!=slot.day||rail !in FixedSweepPlan.liveRails(slot,n)||protected(c,selected.settings,n)||
            DailyAggregatePass.protectsNativeInput(c,slot.day))return false
        return Prefs.fixedSweepSelection(c)?.let{FixedSweepScheduler.config(it).generation==slot.generation}==true
    }
    fun receive(c:Context,slot:FixedSweepPlan.Slot,s:RetrySettings,entered:Long){
        val svc=AutoAccessibilityService.instance
        val rails=FixedSweepPlan.liveRails(slot,now()).toMutableList()
        fun event(r:FixedSweepPlan.Rail,result:String){FixedSweepTrace.put(c,slot.at,r.name,if(result=="official_complete")"terminal" else "blocked",result);Logger.i("FIXED_SWEEP","rail=$r due="+slot.at+" day="+slot.day+" result="+result)}
        if(rails.remove(FixedSweepPlan.Rail.TOMORROW))event(FixedSweepPlan.Rail.TOMORROW,"superseded_by_original_1006_no_start")
        if(rails.isEmpty()){Logger.i("FIXED_SWEEP","due="+slot.at+" cutoff_no_start");return}
        if(DailyAggregatePass.protectsNativeInput(c,slot.day)){
            rails.forEach{event(it,"current_daily_watch_unverified_fixed_observation_only_no_input")};return
        }
        if(svc==null||AutoAccessibilityService.isRunning||CheckinRuntime.ownership.owner()!=null||CheckinRuntime.activeApp!=null){
            rails.forEach{event(it,if(svc==null)"service_absent" else "busy_skip")};return
        }
        val original=AnaProcessRecovery.userStoppedRun(c)
        if(original!=null&&RoutineStore.read(c,slot.day)?.optString("runId")==original&&rails.remove(FixedSweepPlan.Rail.TODAY)){
            event(FixedSweepPlan.Rail.TODAY,"original_user_stopped");if(rails.isEmpty())return
        }
        if(protected(c,s.settings,now())||AccountSafetyStore.safeEpoch(c)==null){rails.forEach{event(it,"protected_skip")};return}
        val rev=Prefs.fixedRevision.get()
        var dayProof:DayFirstReservation.Ticket?=null
        if(FixedSweepPlan.Rail.TOMORROW in rails){
            val check=DayFirstReservation.read(c,slot.day,s)
            dayProof=check.ticket
            if(dayProof==null){rails.remove(FixedSweepPlan.Rail.TOMORROW);event(FixedSweepPlan.Rail.TOMORROW,check.reason)}
            if(rails.isEmpty())return
        }
        val facts=rails.mapNotNull{r->
            try {r to if(r==FixedSweepPlan.Rail.TODAY)FixedSweepEvidence.today(c,slot.day,s.settings)
                  else FixedSweepEvidence.tomorrow(c,slot.day,s.settings)}
            catch(e:CancellationException){throw e}catch(e:Exception){event(r,"source_unreadable");null}
        }.toMap()
        val config=FixedSweepScheduler.config(s)
        val phase=FixedSweepPlan.slots(config,FixedSweepPlan.date(slot.at)).filter{it.rails.size>1}.indexOf(slot)
        val verifyFirst=if(phase>=0&&phase%2==0)FixedSweepPlan.Rail.TOMORROW else FixedSweepPlan.Rail.TODAY
        val d=FixedSweepPlan.choose(facts.keys.toList(),facts.mapValues{it.value.state()},false,false,verifyFirst)
        for((r,res) in d.result)if(r!=d.run)event(r,res)
        val winner=d.run?:return
        if(mono()-entered !in 0..5_500||!FixedSweepPlan.valid(slot,FixedSweepScheduler.config(s),now())){
            event(winner,"budget_or_delivery_expired");return
        }
        if(!Prefs.fixedLive(rev)||!current(c,slot,winner,s)||!svc.startFixedSweep(slot,winner,s,facts.getValue(winner),rev,entered,dayProof))event(winner,"admission_refused_no_start")
    }

    /** Native installer/launcher identity, not merely a package that sometimes hosts Recents. */
    internal fun trustedLauncher(svc:AutoAccessibilityService):Boolean{
        if(!ManualTomorrow.awake(svc))return false
        val home=svc.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?:return false
        val root=svc.rootInActiveWindow?:return false
        val stamp=AutoAccessibilityService.foregroundStamp
        if(stamp.first!=home.name||stamp.second!=home.packageName||stamp.third!=root.windowId||root.packageName?.toString()!=home.packageName)return false
        val wins=svc.windows
        val w=wins.singleOrNull{it.id==root.windowId&&it.isFocused&&it.isActive&&it.type==AccessibilityWindowInfo.TYPE_APPLICATION}?:return false
        return wins.none{it.id!=w.id&&(it.isFocused||it.isActive||it.type==AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY||
            it.type==AccessibilityWindowInfo.TYPE_INPUT_METHOD||it.type==AccessibilityWindowInfo.TYPE_APPLICATION&&it.layer>=w.layer)}
    }
    suspend fun run(svc:AutoAccessibilityService,run:String,slot:FixedSweepPlan.Slot,rail:FixedSweepPlan.Rail,s:RetrySettings,
                    f:FixedSweepEvidence.Facts,alive:()->Boolean,quickOwned:()->Boolean):String{
        val target=if(rail==FixedSweepPlan.Rail.TODAY)slot.day else TomorrowReservePolicy.target(slot.day)
        fun log(result:String)=Logger.i("FIXED_SWEEP","rail=$rail day="+slot.day+" target="+target+" due="+slot.at+" run=$run result="+result)
        fun clearDailyEdge()=alive()&&!DailyAggregatePass.protectsNativeInput(svc,slot.day)
        if(!clearDailyEdge()||!current(svc,slot,rail,s))return "scope_changed_no_input"
        FixedSweepWake.wake(svc,::clearDailyEdge,quickOwned,rail)?.let{return it}
        val modalScope=NativeResumeHandler.Scope(NativeResumeHandler.Entry.OBSERVE_ONLY){alive()&&quickOwned()}
        if(NativeResumeHandler.read(svc,modalScope)!=null){
            log("native_resume_observed_for_next_independently_admitted_owner_no_input")
            return "native_resume_deferred_to_original_routine_no_input"
        }
        // If the original unknown daily ad already shows the official quota, read only. Its total never grants replay.
        if(rail==FixedSweepPlan.Rail.TODAY&&!f.adsDone&&ManualTomorrow.navigationFrame(svc)==null){
            var shown:Int?=null;VisibleCounterDiagnostic.collect(svc,slot.day,run,alive){shown=it}
            if(shown!=null)return "already_visible_daily_counter="+shown+" no_server_or_attempt_receipt no_input"
        }
        if(!CurrentResumeUiConflict.permitIndependent(svc,slot.day))return "native_resume_pending_no_input"
        if(rail==FixedSweepPlan.Rail.TOMORROW&&ManualTomorrow.nativeShape(svc,true)!=null){
            val v=FixedTomorrowAudit.visible(svc,AutomationEngine(svc,s.settings),slot,s.settings,alive)
            if(v!=null)FixedSweepTrace.put(svc,slot.at,rail.name,"note",v.key+":"+v.kind+":false",run)
            return "already_visible_reservation_"+(v?.kind?.name?:"UNKNOWN")+"_no_input_scene_preserved"
        }
        val prior=if(rail==FixedSweepPlan.Rail.TODAY)FixedPlainGuard.outstanding(svc,slot.day,slot.at/(120*60_000)) else null
        val engine=AutomationEngine(svc,s.settings)
        if(prior!=null&&ManualTomorrow.nativeShape(svc,true)!=null){
            if(!FixedPlainGuard.verifyOpen(svc,engine,slot.day,prior,alive))return "plain_original_sheet_unverified_no_input"
            return if(FixedPlainJoin.finishPrior(svc,engine,slot.day,prior,alive))"plain_original_confirmed_list_restored" else "plain_original_join_confirmed_foreground_preserved_not_resumed"
        }
        if(ManualTomorrow.navigationFrame(svc)==null){
            val gate=FixedHomeGate.enter(object:FixedHomeGate.Port{
                override fun current()=alive()&&FixedSweepExecution.current(svc,slot,rail,s)
                override fun quick()=quickOwned()
                override fun edge(result:FixedHomeGate.Result)=FixedHomeProbe.edge(svc,result)
                override fun observe()=FixedHomeProbe.observe(svc)
                override suspend fun pause(){delay(300)}
                override fun open(probe:()->FixedHomeGate.Result?,last:(FixedHomeGate.Result)->Boolean)=ManualTomorrow.launchFixedFromHome(svc,alive,probe,last)
            })
            if(gate!=FixedHomeGate.Why.READY)return "other_or_untrusted_foreground:"+gate.name.lowercase()
            val observed=withTimeoutOrNull(8_000){while(alive()&&ManualTomorrow.landing(svc)==null)delay(250);ManualTomorrow.landing(svc)}
            if(observed==null)return "native_launch_not_verified"
        }
        if(!alive()||!current(svc,slot,rail,s)||ManualTomorrow.navigationFrame(svc)==null)return "native_or_scope_unverified"
        // Only the existing official history read may resolve an explicitly eligible pending sign-in.
        // Never start a new watch, submit a login bonus or mark a travel card complete from its absence.
        if(!FixedSweepTrace.put(svc,slot.at,rail.name,"started",run=run))return "trace_unverified"
        log("NATIVE_SCAN_START")
        val historyConfirmed=if(rail==FixedSweepPlan.Rail.TODAY&&f.historyEligible){
            val ok=StartupFlow(svc).reconcileLoginHistory(run,slot.day,alive)
            log(if(ok)"login_history_receipt_confirmed" else "login_history_unconfirmed")
            ok
        }else false
        if(!alive())return "stopped_after_history"
        val sweepJob=kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]
        if(prior!=null){
            var verified=false
            fun frame()=alive()&&(ManualTomorrow.navigationFrame(svc)!=null||ManualTomorrow.nativeShape(svc,true)!=null)
            engine.manualNative(::frame){engine.auditBoundParticipating(run,setOf(prior.card.key),true){cc->
                if(cc.key==prior.card.key&&alive())verified=FixedPlainGuard.verifyOpen(svc,engine,slot.day,prior,alive)
            }}
            if(verified)return if(alive()&&ManualTomorrow.navigationFrame(svc)!=null)"plain_original_confirmed_list_restored" else "plain_original_join_confirmed_foreground_preserved_not_resumed"
            log("prior_plain_not_proven_no_repeat")
            if(!alive()||ManualTomorrow.navigationFrame(svc)==null)return "original_unverified_scene_preserved"
        }
        var covered=0;var candidates=0
        val ordered=FixedScanCursor.order(svc,rail,f.scan)
        for(cat in ordered){
            if(!alive()||!current(svc,slot,rail,s))return "stopped_or_scope_changed"
            // All input on this engine is guarded, including ones inside list scrolling and tab selection.
            fun frame()=alive()&&ManualTomorrow.navigationFrame(svc)!=null
            if(!frame())return "native_context_lost"
            if(!FixedScanCursor.start(svc,rail,slot,run,cat){frame()&&current(svc,slot,rail,s)})return "category_admission_or_cursor_unverified"
            var ordinary:List<ChallengeCard> = emptyList()
            val counts=engine.manualNative(::frame){
                val ready=if(rail==FixedSweepPlan.Rail.TODAY)
                    engine.prepareFilteredCategory(cat,allowLoginSubmission=false,dayOffset=0,recordLogin=false,manualNative=::frame)
                    else engine.prepareTomorrowCategory(cat,::frame)
                if(!ready||!frame())null
                else if(rail==FixedSweepPlan.Rail.TOMORROW){
                    if(engine.tomorrowLocked()!=false)null
                    else {val cards=engine.scanTomorrowCards(cat)
                        val eligible=cards.filter{TomorrowReservePolicy.list(it,target,s.settings).kind==TomorrowKind.RESERVE}
                        val originalCount=eligible.count{TomorrowReserveStore.of(svc).cardState(target,TomorrowReservePolicy.identity(it))!=null||
                            Cards.fromTitle(it.title)?.let{cc->FixedSweepEvidence.travelRow(svc,target,cc.key)!=null}==true}
                        log("reservation_list category="+cat+" original_record="+originalCount+" apparently_new_detail_unverified="+(eligible.size-originalCount))
                        eligible.size to
                            cards.count{TomorrowReservePolicy.list(it,target,s.settings).kind==TomorrowKind.PERIOD_UNREAD}}
                }else{
                    val col=engine.scanFilteredColumn(cat,s.settings.kmOf(cat)*1000)
                    if(col.unclear.isEmpty())ordinary=col.cards.filter{it.cat==cat&&it.meters!=null&&it.meters in 1..s.settings.kmOf(cat)*1000}
                        .filter{!FixedPlainJoin.held(svc,slot.day,it)&&FixedSweepEvidence.travelRow(svc,slot.day,it.key)==null}.take(6)
                    col.cards.size to col.unclear.size
                }
            }
            if(counts==null){log("category_"+cat.name+"_locked_or_unverified");continue}
            if(!alive())return "interrupted_observation"
            if(ordinary.isNotEmpty()&&f.permitsPlainJoin(rail,slot.day,historyConfirmed,
                live={sweepJob?.isActive==true&&alive()&&AutoAccessibilityService.currentRunId==run&&quickOwned()},
                readLogin={LoginBonusStore.readForDisplay(svc,it)},
                independent={FixedPlainJoin.independentEligible(svc,slot.day)})){
                for(cc in ordinary){
                    if(!alive()||!current(svc,slot,rail,s))return "scope_changed_no_input"
                    val result=FixedPlainJoin.one(svc,engine,slot,cc,alive)
                    if(result!="plain_skip_clean")return result
                }
            }
            ++covered;candidates+=counts.first;log("category_"+cat.name+"_observed candidates="+counts.first+" unclear="+counts.second)
        }
        // This operational result is not an official flag or proof any candidate is still joinable.
        return "inventory_observed categories="+covered+" candidates="+candidates+" no_new_submission"
    }
}
