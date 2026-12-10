package com.anapocket.auto

import android.content.Context
import android.graphics.Rect
import android.os.Build
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Local, bounded evidence. No credentials, no automatic upload and no changes to task ledgers. */
object FaultStore {
    private fun root(c:Context)=File(c.getExternalFilesDir(null)?:c.filesDir,"faults_h14").apply{mkdirs()}
    private fun recentLog(maxBytes:Long=512*1024L):String = runCatching {
        RandomAccessFile(File(Logger.path()),"r").use { r ->
            val n=minOf(r.length(),maxBytes).toInt();r.seek(r.length()-n)
            ByteArray(n).also{r.readFully(it)}.toString(Charsets.UTF_8)
        }
    }.getOrElse{Logger.tail(500)}.let(DiagnosticPrivacy::redact)
    private fun state(c:Context,date:String=TokyoDate.of()):JSONObject {
        return JSONObject().put("date",date).put("deviceTime",TokyoDate.time())
            .put("version",BuildConfig.VERSION_NAME).put("model",Build.MODEL).put("android",Build.VERSION.RELEASE)
            .put("settings",JSONObject(Prefs.loadBlocking(c).toJson()))
            .put("checkinConfig",JSONObject().also{all->CheckinApp.entries.forEach{app->val s=CheckinStore(c,app);val cfg=s.config();all.put(app.name,JSONObject().put("enabled",cfg.enabled).put("hour",cfg.hour).put("minute",cfg.minute).put("generation",cfg.generation).put("dispatch",s.dispatchInfo(date)))}})
            .put("officialObservation",OfficialAdStore.observation(c,date))
            .put("challengeScans",ChallengeScanStore.audit(c,date)).put("maxBoostCompletions",MaxBoostCompletionStore.diagnostics(c,date))
            .put("dailyAttempts",org.json.JSONArray().also{a->DailyAdStore.allAttempts(c,date).forEach{a.put(it.toJson())}})
            .put("accountSafety",AccountSafetyStore.pending(c)).put("challenges",ChallengeStore.rows(c,date)).put("login",LoginBonusStore.read(c,date)).put("routine",RoutineStore.read(c,date))
    }
    /** Makes room per [FaultBudgetPolicy.evict]: today's oldest at the daily cap, then the oldest days by total size. */
    @Synchronized private fun hasCapacity(c:Context):Boolean {
        val base=root(c);val today=TokyoDate.of()
        fun dirs()=base.listFiles()?.filter{it.isDirectory}.orEmpty()
        val entries=dirs().map{d->FaultDir(d.name,TokyoDate.of(d.lastModified()),d.lastModified(),d.walkTopDown().filter{it.isFile}.sumOf{it.length()})}
        val loose=base.listFiles()?.filter{it.isFile}?.sumOf{it.length()}?:0L
        val evict=FaultBudgetPolicy.evict(entries,today,loose)
        if(evict.isNotEmpty()){
            val canonical=base.canonicalFile
            var removed=0;var freed=0L
            for(e in evict){
                val d=File(base,e.name).canonicalFile
                if(d.parentFile!=canonical)continue
                if(d.deleteRecursively()){removed++;freed+=e.bytes}
            }
            Logger.i("FAULT","evidence budget; removed oldest folders=$removed freedKB=${freed/1024} oldest=${evict.first().date} newest=${evict.last().date}")
        }
        val after=dirs()
        return FaultBudgetPolicy.hasRoom(after.map{TokyoDate.of(it.lastModified())},today,base.walkTopDown().filter{it.isFile}.sumOf{it.length()})
    }
    suspend fun capture(svc:AutoAccessibilityService,run:String,module:String,reason:String,attempt:String="", recoveryId:String?=null,
                        stillCurrent:(()->Boolean)?=null):String? {
        if(stillCurrent?.invoke()==false)return null
        val date=ReserveDay.active?.target?:AutoAccessibilityService.activeRoutineDay()?:TokyoDate.of()
        return try {
            if(!hasCapacity(svc)){Logger.w("FAULT","H14 evidence room could not be made; capture skipped");return null}
            val ui=Ui(svc);ui.refreshCache();val pkg=ui.currentPackage();val window=ui.root()?.windowId
            val locked=(svc.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager).isKeyguardLocked
            val dir=File(root(svc),DiagnosticPrivacy.safeName(run+"_"+module+"_"+attempt+"_"+System.currentTimeMillis())).apply{mkdirs()}
            val metadata=(if(recoveryId==null)state(svc,date) else JSONObject().put("date",date).put("deviceTime",TokyoDate.time())
                .put("version",BuildConfig.VERSION_NAME).put("incidentId",recoveryId))
                .put("runId",run).put("module",module).put("attempt",attempt).put("reason",reason)
                .put("foregroundPackage",pkg).put("foregroundActivity",AutoAccessibilityService.foregroundActivity).put("windowId",window)
                .put("installedAt",svc.packageManager.getPackageInfo(svc.packageName,0).lastUpdateTime)
                .put("captureSource","real_accessibility_screen_no_fixture").put("screenshotSaved",false)
            if(stillCurrent?.invoke()!=false&&DiagnosticPrivacy.canCapture(pkg,locked)) {
                val nodes=ui.foregroundNodes().filter{it.isVisibleToUser}.joinToString("\n") { n->
                    val b=Rect();n.getBoundsInScreen(b)
                    "${n.className} id=${n.viewIdResourceName} enabled=${n.isEnabled} clickable=${n.isClickable} bounds=$b actions=${n.actionList.map{it.id}} label="+
                        (if(n.isPassword||n.isEditable)"[PASSWORD_REDACTED]" else DiagnosticPrivacy.redact(ui.label(n).take(500)))
                }
                // An ad that could not be closed is only understood from its picture (AppLovin playables paint their close
                // inside a canvas); those few scenes keep one screenshot without the timed screenshot diagnostics.
                val required=FaultScreenshotPolicy.always(module,reason)||recoveryId!=null
                val reserved=required||ScreenshotDiagnostics.reserve(svc)
                val image=if(reserved&&stillCurrent?.invoke()!=false)ui.captureVisual(includePng=true).png else null
                val charged=required||image==null||ScreenshotDiagnostics.charge(svc,image.size)
                val omitted=FaultScreenshotPolicy.omission(reserved,image?.size,required,charged)
                ui.refreshCache()
                if(stillCurrent?.invoke()!=false&&ui.currentPackage()==pkg&&ui.root()?.windowId==window){
                    File(dir,"nodes.txt").writeText(nodes)
                    if(image!=null&&omitted==null){File(dir,"screen.png").writeBytes(image);metadata.put("screenshotSaved",true)}
                    else metadata.put("screenshotOmitted",omitted)
                }else metadata.put("screenshotOmitted","foreground_changed_during_capture")
            } else metadata.put("screenshotOmitted","unrelated_app_or_locked_screen")
            File(dir,"manifest.json").writeText(DiagnosticPrivacy.redact(metadata.toString(2)))
            File(dir,"recent.log").writeText(recentLog(FaultBudgetPolicy.CAPTURE_LOG_BYTES))
            Logger.i("FAULT","saved run=$run module=$module reason=$reason folder=${dir.name}")
            dir.absolutePath
        } catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){Logger.w("FAULT","capture unavailable: "+e.javaClass.simpleName);null}
    }
    fun recoveryId(originRun:String,module:String,attempt:String)="$originRun/$module/$attempt"

    /** Store the original foreground before recovery, bounded so unavailable evidence cannot hold the task. */
    suspend fun beforeRecovery(svc:AutoAccessibilityService,run:String,module:String,attempt:String,incidentId:String,action:String) {
        val folder=kotlinx.coroutines.withTimeoutOrNull(1800L){capture(svc,run,module,"before_"+action,attempt,incidentId)}
        recoveryEvent(run,incidentId,"before_"+action,folder?.let{"faults_h14/"+File(it).name+"/manifest.json"}?:"evidence_unavailable")
    }
    fun recoveryEvent(run:String,incidentId:String,event:String,detail:String) {
        Logger.i("RECOVERY",JSONObject().put("timeJst",TokyoDate.time()).put("runId",run).put("incidentId",incidentId)
            .put("taskDate",ReserveDay.active?.target?:AutoAccessibilityService.activeRoutineDay()?:TokyoDate.of())
            .put("version",BuildConfig.VERSION_NAME).put("sdk",AutoAccessibilityService.foregroundActivity.take(100))
            .put("event",event).put("detail",detail.take(180)).toString())
    }
    /** Reserved, bounded text-only fallback; no old evidence is removed when the normal fault budget is full. */
    @Synchronized fun maxBoostFailure(c:Context,run:String,reason:String,trace:String):String? {
        return try {
            val f=File(c.filesDir,"max_boost_failures.log")
            val line=DiagnosticPrivacy.redact(JSONObject().put("phoneTime",TokyoDate.time()).put("run",run).put("reason",reason.take(500)).put("trace",trace.take(3000)).put("images",false).toString())+"\n"
            val bytes=line.toByteArray()
            if(!MaxBoostDialogPolicy.minimalFits(f.length(),bytes.size)){Logger.w("MAXBOOST","minimal text budget reached; failure remains in routine/log");return null}
            f.appendBytes(bytes);Logger.w("MAXBOOST","text-only failure preserved reason=$reason");f.absolutePath
        }catch(t:Exception){Logger.w("MAXBOOST","minimal text unavailable: "+t.javaClass.simpleName);null}
    }
    fun export(c:Context):File {
        check(!AutoAccessibilityService.isRunning&&CheckinRuntime.activeApp==null){"请先停止任务，再导出故障包"}
        val out=File(c.getExternalFilesDir(null)?:c.filesDir,"exports").apply{mkdirs()}
        val dst=File(out,"Tuffy_diagnostics_"+System.currentTimeMillis()+".zip")
        val base=root(c).canonicalFile
        ZipOutputStream(dst.outputStream().buffered()).use{z->
            var imageBytes=0L
            fun add(name:String,data:ByteArray){
                if(name.endsWith(".png")){if(!ScreenshotDiagnostics.enabled(c)||imageBytes+data.size>ScreenshotBudget.MAX_BYTES)return;imageBytes+=data.size}
                z.putNextEntry(ZipEntry(name));z.write(data);z.closeEntry()
            }
            add("current_state.json",DiagnosticPrivacy.redact(state(c).toString(2)).toByteArray())
            add("recent.log",recentLog().toByteArray())
            add("sqlite_journal_snapshot.json",DiagnosticPrivacy.redact(ReliableLedger.exportSnapshot(c).toString(2)).toByteArray())
            val memory=File(c.filesDir,"h14_memory.jsonl")
            if(memory.isFile&&memory.length()<=3L*1024*1024)add("h14/memory.jsonl",memory.readBytes())
            val maxFailure=File(c.filesDir,"max_boost_failures.log")
            if(maxFailure.isFile&&maxFailure.length()<=64L*1024)add("h14/max_boost_failures.log",maxFailure.readBytes())
            CheckinDiagnostics.append(c,::add)
            add("README.txt","故障现场来自实际手机。screen.png缺失原因见manifest.json；checkins含各新App最近最多10次记录，附件总量最多64MB。日志已脱敏，不含Telegram设置或密钥。截图可能含广告或会员页面，请确认后手动分享。".toByteArray())
            val legacy=File(c.getExternalFilesDir(null)?:c.filesDir,"faults").canonicalFile
            // File.toPath() is API 26; canonical path prefixes give the same containment check on minSdk 24.
            fun inside(f:File,dir:File)=f.canonicalPath.startsWith(dir.canonicalPath+File.separator)
            for(f in (base.walkTopDown()+legacy.walkTopDown()).filter{it.isFile}){
                if(!inside(f,base)&&!inside(f,legacy))continue
                if(f.extension !in setOf("json","txt","log","png"))continue
                if(f.extension=="png"&&!ScreenshotDiagnostics.enabled(c))continue
                val data=if(f.extension=="png")f.readBytes() else DiagnosticPrivacy.redact(f.readText()).toByteArray()
                add((if(inside(f,base))"faults_h14/"+f.relativeTo(base).invariantSeparatorsPath else "faults/"+f.relativeTo(legacy).invariantSeparatorsPath),data)
            }
        }
        // Never rotate or delete the user's earlier diagnostic exports automatically.
        return dst
    }
}

object TaskExit {
    suspend fun finish(svc:AutoAccessibilityService,run:String,finished:Boolean,lockAfter:Boolean=true) {
        val date=AutoAccessibilityService.activeRoutineDay()?:TokyoDate.of()
        val ui=Ui(svc);ui.refreshCache()
        // Codex review B4: an open 未完成/待核実 acquisition row (journal only, no ledger row) is pending as well: the run is
        // never treated as finished for cleanup and the scene is kept.
        fun pending()=AccountSafetyStore.pending(svc)!=null||(TravelSelection.hasSelectedPending(svc,date)||TravelSelection.hasUnresolvedAd(svc,date))||OfficialAdStore.attempts(svc,date).any{it.state in setOf(AdState.AD_OPENING,AdState.AD_PLAYING,AdState.AD_CLOSE_AVAILABLE)}||
            ChallengeScanStore.journalOpenAny(svc,date)
        val n=ui.foregroundNodes().filter{it.isVisibleToUser};val labels=n.map{ui.label(it)}
        val ids=n.mapNotNull{it.viewIdResourceName?.substringAfterLast('/')}.toSet()
        val native=HomeNavigationPolicy.nativeDetail(ui.currentPackage(),labels,ids)||labels.any{it in setOf("ホーム","ためる","参加可能","広告視聴")}
        if(!TaskExitPolicy.allowed(finished,AutoAccessibilityService.stopRequested,pending(),!native&&AdUiClose(svc).isAdSurface(),ui.currentPackage()==StartupPolicy.ANA)){
            fun mayLock()=TaskExitPolicy.lockUnfinished(AutoAccessibilityService.stopReason,AutoAccessibilityService.currentRunId==run,lockAfter)
            // Codex review B5–B6 (4): a kept scene is never recorded as finished; the decision names why it was kept, and the
            // record is written whether or not the screen is then locked (a user stop skips only the lock).
            val kept=JSONObject().put("runId",run).put("date",date).put("startedAt",System.currentTimeMillis()).put("finished",false)
                .put("decision",TaskExitPolicy.keptDecision(finished,AutoAccessibilityService.stopRequested,pending()))
                .put("scenePreserved",true).put("returnedHome",false).put("foregroundAtExit",ui.currentPackage()).put("lockAllowed",mayLock())
            runCatching{Evidence.write(svc,"exit_"+run+".json",kept.toString(2))}
            if(!mayLock())return
            Logger.i("EXIT","run=$run unfinished; scene kept, screen lock only")
            lockScreen(svc,run,kept,{Evidence.write(svc,"exit_"+run+".json",kept.toString(2))},{mayLock()})
            return
        }
        val proof=JSONObject().put("runId",run).put("date",date).put("startedAt",System.currentTimeMillis()).put("lockAfter",lockAfter).put("nextStartLaunchesAna",true)
        fun save(){Evidence.write(svc,"exit_"+run+".json",proof.toString(2))}
        proof.put("cleanup",ManagedAppCleanup.clearOthers(svc,{!AutoAccessibilityService.stopRequested&&AutoAccessibilityService.currentRunId==run&&AccountSafetyStore.pending(svc)==null},{block->val owner=CheckinRuntime.ownership.owner();if(owner?.app=="ANA"&&owner.run==run&&!AutoAccessibilityService.stopRequested)CheckinRuntime.ownership.action(owner,android.os.SystemClock.elapsedRealtime(),false,block) else false}));save()
        var left=false
        // Codex review B6 (4): the cleanup suspends; a stop or an open state that arrived meanwhile keeps the scene (no Home).
        fun mayLeave()=!AutoAccessibilityService.stopRequested&&AutoAccessibilityService.currentRunId==run&&!pending()
        if(!mayLeave()){proof.put("homeSkipped","stop_or_open_state_after_cleanup").put("scenePreserved",true).put("finished",false);save()
            Logger.i("EXIT","run=$run home skipped after cleanup: stop or open state");return}
        repeat(2){if(!left&&mayLeave()){ui.home();delay(800);ui.refreshCache();val p=ui.currentPackage();left=!p.isNullOrBlank()&&p!=StartupPolicy.ANA}}
        proof.put("returnedHome",left).put("foregroundAfterExit",ui.currentPackage()).put("exitedAt",System.currentTimeMillis());save()
        Logger.i("EXIT","run=$run returnedHome=$left")
        if(!left){FaultStore.capture(svc,run,"exit","home_action_not_confirmed");return}
        if(!lockAfter)return
        if(!TaskExitPolicy.canLock(left,AutoAccessibilityService.stopRequested,pending(),AutoAccessibilityService.currentRunId==run)){
            proof.put("lockSkipped","state_changed_before_lock");save();return
        }
        val confirmed=lockScreen(svc,run,proof,{save()}){TaskExitPolicy.canLock(left,AutoAccessibilityService.stopRequested,pending(),AutoAccessibilityService.currentRunId==run)}?:return
        if(!confirmed){FaultStore.capture(svc,run,"exit","task_complete_but_lock_not_confirmed");Notifier.finishIssue(svc,run)}
    }
    /** Locks and waits for a stable screen-off keyguard; null when [mayLock] turned false during verification. */
    private suspend fun lockScreen(svc:AutoAccessibilityService,run:String,proof:JSONObject,save:()->Unit,mayLock:()->Boolean):Boolean? {
        val km=svc.getSystemService(Context.KEYGUARD_SERVICE) as android.app.KeyguardManager
        val pm=svc.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        var confirmed=false;var tries=0
        while(!confirmed&&tries<2){
            if(!mayLock())break
            tries++;proof.put("lockRequestedAt",System.currentTimeMillis()).put("lockAttempts",tries);save()
            val observationId=java.util.UUID.randomUUID().toString().take(8)
            proof.put("ordinaryLockEpisode",observationId)
            val fixedWake=runCatching{FixedSweepWake.before(svc,run,observationId)}.getOrNull()
            if(!mayLock())break
            val accepted=android.os.Build.VERSION.SDK_INT>=28&&svc.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
            proof.put("lockActionAccepted",accepted)
            val stable=LockScreenConfirmation()
            val verifyUntil=android.os.SystemClock.elapsedRealtime()+6500L
            proof.put("requiredStableMillis",2500).put("verificationWindowMillis",6500)
            while(!confirmed&&android.os.SystemClock.elapsedRealtime()<verifyUntil){
                if(!mayLock()){proof.put("lockSkipped","state_changed_during_verification");save();return null}
                delay(250)
                val sample=android.os.SystemClock.elapsedRealtime()
                confirmed=stable.observe(sample,!pm.isInteractive,km.isKeyguardLocked)
                proof.put("ordinaryLockStableMs",stable.stableObservedAt(sample))
            }
            FixedSweepWake.after(fixedWake,accepted,confirmed)
            Logger.i("FIXED_SLEEP","episode="+observationId+" osAccepted="+accepted+" stableMs="+proof.optLong("ordinaryLockStableMs",0)+" sourceEligible="+(fixedWake!=null))
        }
        proof.put("screenOff",!pm.isInteractive).put("keyguardLocked",km.isKeyguardLocked).put("lockConfirmed",confirmed).put("finishedAt",System.currentTimeMillis());save()
        Logger.i("EXIT","run=$run lockConfirmed=$confirmed attempts=$tries screenOff="+!pm.isInteractive+" keyguard="+km.isKeyguardLocked)
        return confirmed
    }
}
