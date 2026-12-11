package com.anapocket.auto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Separate, disposable scan projection. No submission/reward/settings store is written here. */
object ChallengeScanStore {
    private fun sp(c:Context)=c.getSharedPreferences("ana_challenge_scans_v1",0)
    fun read(c:Context,date:String,cat:Cat):JSONObject?=sp(c).getString(date+":"+cat.name,null)?.let{JSONObject(it)}
    fun status(c:Context,date:String,cat:Cat,km:Int):ChallengeScanStatus {
        val r=read(c,date,cat)?:return ChallengeScanStatus.NOT_SCANNED
        if(r.optInt("maxKm")!=km)return ChallengeScanStatus.NOT_SCANNED
        val state=runCatching{ChallengeScanStatus.valueOf(r.getString("state"))}.getOrDefault(ChallengeScanStatus.SCAN_FAILED)
        // Codex review B8 (1): a finished-looking state its run never committed (killed or stopped before) is not finished.
        if(state in FINISHED&&!committed(r))return ChallengeScanStatus.PARTIALLY_COMPLETED
        return if(state==ChallengeScanStatus.SCANNING&&!AutoAccessibilityService.isRunning)ChallengeScanStatus.SCAN_FAILED else state
    }
    private val FINISHED=setOf(ChallengeScanStatus.COMPLETED,ChallengeScanStatus.NO_ELIGIBLE_TASK)
    private val currentMenu=java.util.concurrent.ConcurrentHashMap<TodayMenuProof.Scope,TodayMenuProof.Result>()
    private val lastWholeMenu=java.util.concurrent.ConcurrentHashMap<TodayMenuProof.Scope,String>()
    private fun nativeMenuKey(scope:TodayMenuProof.Scope)="native_today_v1:"+scope.day+":"+scope.category.name+":"+scope.cap
    private fun menuRaw(c:Context,scope:TodayMenuProof.Scope):JSONObject?=runCatching{
        sp(c).getString(nativeMenuKey(scope),null)?.let(::JSONObject)?.takeIf{
            it.optString("day")==scope.day&&it.optString("category")==scope.category.name&&it.optInt("cap")==scope.cap
        }
    }.getOrNull()
    internal fun todayMenu(c:Context,scope:TodayMenuProof.Scope):TodayMenuProof.State =
        currentMenu[scope]?.state?:runCatching{
            TodayMenuProof.State.valueOf(menuRaw(c,scope)?.optString("state").orEmpty())
        }.getOrDefault(TodayMenuProof.State.UNKNOWN)
    internal fun todayMenuFingerprint(c:Context,scope:TodayMenuProof.Scope):String?=
        lastWholeMenu[scope]?:menuRaw(c,scope)?.optString("lastProven")?.takeIf{it.isNotBlank()}
    /** A same-process native proof decides now even if optional cross-consumer projection cannot persist. */
    internal fun rememberTodayMenu(c:Context,witness:TodayMenuProof.Result){
        val scope=witness.scope
        currentMenu.keys.filter{it.day!=scope.day}.forEach{currentMenu.remove(it)}
        lastWholeMenu.keys.filter{it.day!=scope.day}.forEach{lastWholeMenu.remove(it)}
        val prior=todayMenuFingerprint(c,scope)
        witness.fingerprint?.let{lastWholeMenu[scope]=it}
        currentMenu[scope]=witness
        runCatching {
            val raw=JSONObject().put("day",scope.day).put("category",scope.category.name).put("cap",scope.cap)
                .put("state",witness.state.name).put("lastProven",witness.fingerprint?:prior.orEmpty())
            sp(c).edit().putString(nativeMenuKey(scope),raw.toString()).commit()
        }
    }
    internal fun todayMenuComplete(c:Context,date:String,cat:Cat,meters:Int)=
        todayMenu(c,TodayMenuProof.Scope(date,cat,meters))==TodayMenuProof.State.EMPTY
    /** Codex review B8 (1): this row's own run committed it ([commit]). */
    fun committed(row:JSONObject?)=row!=null&&row.optString("committedRun").let{it.isNotBlank()&&it==row.optString("runId")}
    /** Codex review B8 (1): the column's coverage counts only behind its own committed scan row (read by TaskExit). */
    fun coveredKm(c:Context,date:String,cat:Cat,stored:Int):Int =
        if(stored<=0)stored else runCatching{read(c,date,cat)}.getOrNull()?.takeIf{it.optString("date")==date&&committed(it)}?.let{stored}?:0
    fun sourceComplete(row:JSONObject?):Boolean = row!=null&&committed(row)&&
        (if(row.has("scanBasis"))row.optString("scanBasis")=="JOINABLE" else row.optBoolean("bothLists"))&&
        row.optString("state") in setOf("COMPLETED","NO_ELIGIBLE_TASK","PARTIALLY_COMPLETED")
    /**
     * Codex review B4: today's acquisition journal (B3's included) still holds an open 未完成/待核実 row for one of these
     * (column, on, maxMeters) scopes. An unreadable journal counts as open: completion is never inferred from it.
     */
    fun journalOpen(c:Context,date:String,scope:List<Triple<Cat,Boolean,Int>>):Boolean {
        val journal=runCatching{ReliableLedger.readForDisplay(c,"acquisition",date,"last_run")?.let{JSONObject(it)}}.getOrElse{return true}?:return false
        if(journal.optString("date",date)!=date)return false
        return PreviousPendingPolicy.openInScope(journal.optJSONArray("outcomes"),scope).isNotEmpty()
    }
    fun journalOpen(c:Context,date:String,cat:Cat,km:Int)=journalOpen(c,date,listOf(Triple(cat,true,km*1000)))
    /**
     * Codex review B5 (1): the open rows of today's journal in the user's current scope, one line each, for summaries that
     * end early (abort) or are built from the stores (routine summary). An unreadable journal is one explicit line.
     */
    fun journalOpenTitles(c:Context,date:String):List<String> {
        val st=Prefs.loadBlocking(c)
        val journal=runCatching{ReliableLedger.readForDisplay(c,"acquisition",date,"last_run")?.let{JSONObject(it)}}
            .getOrElse{return listOf("接取记录无法读取，状态待核实")}?:return emptyList()
        if(journal.optString("date",date)!=date)return emptyList()
        return PreviousPendingPolicy.openTitles(journal.optJSONArray("outcomes"),Cat.values().map{Triple(it,st.catOn(it),st.kmOf(it)*1000)})
    }
    /** Codex review B5 (4): only a finished all-cards sweep (this build's [record] with sweep FULL) may be reused or complete. */
    // Codex review B7 (4): and only once the same run's coverage decision was committed after it ([commit]); a process killed
    // between the status and the coverage, or a stop in between, leaves an uncommitted row that is never reused.
    fun fullSweep(row:JSONObject?)=row?.optString("sweep")=="FULL"&&row.optString("committedRun").let{it.isNotBlank()&&it==row.optString("runId")}
    /**
     * Codex review B7 (4): the last step of one column's completion: the status row of [run] is marked committed after its
     * coverage was written, unless a stop or a date change came in meanwhile. False leaves it uncommitted (never reused).
     */
    fun commit(c:Context,date:String,cat:Cat,run:String,live:()->Boolean):Boolean =
        // Codex review B8 (1): the last stop/date check and the commit write under the lock requestStop takes (taken before
        // this store's own monitor, never inside it), so a stop can never land between them.
        synchronized(ReliableLedger){synchronized(this){
            val row=read(c,date,cat)?:return false
            if(row.optString("runId")!=run||row.optString("date")!=date||!live())return false
            val before=row.toString()
            row.put("committedRun",run)
            val ok=sp(c).edit().putString(date+":"+cat.name,row.toString()).commit()
            // A failed disk write may still be visible in memory: put the uncommitted row back so nothing reads it committed.
            if(!ok)sp(c).edit().putString(date+":"+cat.name,before).commit()
            ok
        }}
    /** Codex review B8 (1): the column's scan row still belongs to [run] (a later run's state is never cleared by this one). */
    fun owns(c:Context,date:String,cat:Cat,run:String)=runOf(c,date,cat)==run
    /** Codex review B6 (4): the run that wrote this column's current scan state (a debug exit checks it is its own). */
    fun runOf(c:Context,date:String,cat:Cat):String?=runCatching{read(c,date,cat)}.getOrNull()?.takeIf{it.optString("date")==date}?.optString("runId")
    /** Every column the user has on, at its current limit. */
    fun journalOpenAny(c:Context,date:String):Boolean { val st=Prefs.loadBlocking(c)
        return journalOpen(c,date,Cat.values().map{Triple(it,st.catOn(it),st.kmOf(it)*1000)}) }
    fun complete(c:Context,date:String,cat:Cat,km:Int,snapshot:JSONArray?=null):Boolean {
        val r=read(c,date,cat)?:return false
        val rows=snapshot?:ChallengeStore.rows(c,date)
        // R5b review: last evening's reservations are history for the target day; they neither complete nor hold a category.
        val pending=(0 until rows.length()).map{rows.getJSONObject(it)}.any{it.optString("cat")==cat.name&&!ReserveDay.handedOver(it)&&it.optString("state") !in setOf("BOOST_MAX_CONFIRMED","BOOST_MAX_OBSERVED")}||
            journalOpen(c,date,cat,km)
        return ChallengeScanPolicy.reusable(status(c,date,cat,km),r.optInt("maxKm"),km,sourceComplete(r)&&fullSweep(r),pending)
    }
    fun confirmedRows(rows:JSONArray,date:String,cat:Cat,maxMeters:Int):Boolean {
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            if(row.optString("cat")!=cat.name)continue
            if(ReserveDay.handedOver(row))continue
            if(row.optString("date")!=date||row.optInt("meters")<=0)return false
            if(row.optInt("meters")>maxMeters)continue
            if(!row.optBoolean("joined")||row.optInt("boost")!=5||row.optString("state")!="BOOST_MAX_CONFIRMED")return false
            val ads=row.optJSONArray("ads")?:return false
            var confirmed=0
            for(j in 0 until ads.length()){
                val ad=ads.getJSONObject(j)
                // An attempt ANA proved never joined (single approved re-join) is resolved; it is not a receipt (review 12/05).
                if(ad.optBoolean("confirmed"))confirmed++ else if(!ad.optBoolean("officialNoGain")&&!InitialRejoinPolicy.resolved(ad))return false
            }
            if(confirmed!=row.optInt("boost")+1)return false
        }
        return true
    }

    /** Reuse only a complete matching scan. An isolated UNKNOWN stays PARTIALLY_COMPLETED. */
    fun resumeState(c:Context,date:String,cat:Cat,km:Int):String? {
        val scan=read(c,date,cat)?:return null
        if(scan.optString("date")!=date||scan.optString("cat")!=cat.name||scan.optInt("maxKm")!=km||!sourceComplete(scan)||!fullSweep(scan))return null
        if(scan.optString("state")=="PARTIALLY_COMPLETED"&&scan.optString("reason").isNotBlank())return null
        // Codex review B4: an open journal row of this column (B3's NO_ELIGIBLE_TASK days included) needs a fresh sweep.
        if(journalOpen(c,date,cat,km))return null
        val rows=ChallengeStore.rows(c,date);val active=JSONArray();var isolated=false
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            if(row.optString("cat")!=cat.name||row.optInt("meters")>km*1000)continue
            if(row.optString("date")==date&&row.optInt("meters")>0&&PendingInitialJoinStore.isolated(row,date)){
                // Still eligible for its single approved re-join: the category needs a fresh 参加可能 scan, not reuse.
                if(InitialRejoinPolicy.mayRejoin(row,date,true))return null
                isolated=true
            } else active.put(row)
        }
        if(!confirmedRows(active,date,cat,km*1000))return null
        return if(isolated)"PARTIALLY_COMPLETED" else if(complete(c,date,cat,km))"ALREADY_DONE" else null
    }

    @Synchronized fun record(c:Context,date:String,cat:Cat,km:Int,run:String,state:ChallengeScanStatus,both:Boolean=false,eligible:Int=0,reason:String="",basis:String="",sweep:String="") {
        val row=JSONObject().put("date",date).put("cat",cat.name).put("maxKm",km).put("runId",run).put("state",state.name)
            .put("eligible",eligible).put("reason",reason).put("at",System.currentTimeMillis())
        if(sweep.isNotBlank())row.put("sweep",sweep)
        if(basis.isBlank())row.put("bothLists",both) else row.put("scanBasis",basis)
        val a=JSONArray(sp(c).getString("history_"+date,"[]"));a.put(row)
        check(sp(c).edit().putString(date+":"+cat.name,row.toString()).putString("history_"+date,a.toString()).commit()){"scan_state_write_failed"}
        Evidence.write(c,"scan_"+run+"_"+cat.name+"_"+row.getLong("at")+".json",row.toString(2))
        Logger.i("CHSCAN",row.toString())
    }
    fun audit(c:Context,date:String)=JSONArray(sp(c).getString("history_"+date,"[]"))
    // Codex review B9 (lock cycle): never holds this store's monitor while writing ChallengeStore's coverage (commit takes
    // ReliableLedger then this store; ChallengeStore takes ReliableLedger inside its own monitor): each write locks on its own.
    fun reset(c:Context,date:String,run:String) {
        val st=Prefs.loadBlocking(c)
        for(cat in TravelSelectionPolicy.queue(TravelSelectionPolicy.categoryOrder,st)){
            // Codex review B10: the scan row first (a crash after it leaves a positive coverage that counts only behind a
            // committed row, so it reads 0), then the coverage.
            record(c,date,cat,st.kmOf(cat),run,ChallengeScanStatus.NOT_SCANNED,reason="manual_scan_projection_reset_history_retained")
            ChallengeStore.setCoverage(c,date,cat,0)
        }
    }
    fun pendingReviewAllowed(c:Context):Boolean = ChallengeScanEntryPolicy.preservingReview(
        TravelSelection.hasUnresolvedAd(c,TokyoDate.of()),
        AutoAccessibilityService.isRunning||CheckinRuntime.activeApp!=null,
        OfficialAdStore.attempts(c,TokyoDate.of()).any{!it.terminal||it.state==AdState.UNCONFIRMED},
        AutoAccessibilityService.instance?.let{AdUiClose(it).isRecoverableSurface()}!=false,
        AccountSafetyStore.pending(c)!=null)
    fun resetBlock(c:Context):String? {
        if(AutoAccessibilityService.isRunning||CheckinRuntime.activeApp!=null)return "请等待当前任务停止后再扫描"
        val date=TokyoDate.of()
        // A finished daily ad that stayed unconfirmed is history, not an open submission: resetting the travel
        // scan never touches the daily ledger. It blocked every rescan on Nov 8 after one black-screen ad.
        if(TravelSelection.hasUnresolvedAd(c,date)||OfficialAdStore.attempts(c,date).any{!it.terminal})return "当前仍有未确认的广告提交，请先核对原观看"
        val sdk=AutoAccessibilityService.instance?.let{AdUiClose(it).isRecoverableSurface()}==true
        if(sdk)return "当前仍在广告窗口，不能重置扫描"
        if(AccountSafetyStore.pending(c)!=null)return "请先处理账号保护"
        return null
    }
}
