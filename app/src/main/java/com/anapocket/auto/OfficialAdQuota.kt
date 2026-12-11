package com.anapocket.auto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** R43 user-approved rule: official account quota is the target. Old attempts are immutable history. */
object OfficialAdQuota {
    fun canReserve(counter:Int?, previousCounter:Int?, sameDate:Boolean, stopped:Boolean, rows:List<AdAttempt>):Boolean =
        sameDate && !stopped && counter!=null && counter in 0 until DAILY_AD_LIMIT &&
        (previousCounter==null || counter>=previousCounter) && rows.size<DAILY_AD_LIMIT &&
        rows.all{it.terminal && it.completed && it.rewardConfirmed && it.state==AdState.REWARD_CONFIRMED}
    fun hasBoundUnattributedPosition(attempt:AdAttempt):Boolean {
        val loadingTimeout=attempt.failureReason in setOf("ad_timeout_95s",AdSignals.NATIVE_LOADING_TIMEOUT) &&
            !attempt.adDepartureObserved && !attempt.rewardConfirmed
        val sharedCounterJump=attempt.failureReason=="counter_jump_ambiguous" && attempt.adDepartureObserved &&
            attempt.officialAfter > attempt.officialBefore+1
        val stableAdvanced=attempt.failureReason==DailyNativePosition.ADVANCED&&attempt.adDepartureObserved&&
            !attempt.rewardConfirmed&&attempt.officialAfter==attempt.officialBefore+1&&
            TokyoDate.of(attempt.startedAt)==attempt.date&&TokyoDate.of(attempt.finishedAt)==attempt.date
        if(!attempt.terminal || attempt.state!=AdState.UNCONFIRMED || attempt.completed ||
            attempt.dispatchPhase!="DISPATCHED" || !(loadingTimeout || sharedCounterJump || stableAdvanced) ||
            attempt.officialBefore !in 0 until DAILY_AD_LIMIT ||
            attempt.startedAt<=0 || attempt.dispatchArmedAt<attempt.startedAt ||
            attempt.dispatchCompletedAt<attempt.dispatchArmedAt || attempt.finishedAt<attempt.dispatchCompletedAt)
            return false
        return exactNativeBinding(attempt,requireController=stableAdvanced)
    }
    internal fun exactNativeBinding(attempt:AdAttempt,requireController:Boolean=false):Boolean=runCatching {
            val binding=JSONObject(attempt.officialBinding)
            binding.getString("source")=="ANA_native_daily_counter_v1" &&
                binding.getString("date")==attempt.date && binding.getString("runId")==attempt.runId &&
                binding.getInt("index")==attempt.index && binding.getLong("startedAt")==attempt.startedAt &&
                binding.getInt("officialBefore")==attempt.officialBefore&&
                (!requireController||binding.getString("controllerRun").isNotBlank()&&binding.getLong("observedAt")==attempt.startedAt)
        }.getOrDefault(false)

    /** ANA has already passed these unresolved positions. No per-attempt receipt is inferred. */
    fun isPastUnresolvedPositions(rows:List<AdAttempt>,reviewed:Set<String>,date:String,observed:Int):Boolean {
        if(observed !in 1..DAILY_AD_LIMIT || rows.any{it.date!=date})return false
        val unresolved=rows.filterNot{OfficialLoadFailurePolicy.resolved(it,reviewed)}
        return unresolved.isNotEmpty() && unresolved.all{
            hasBoundUnattributedPosition(it) && it.officialBefore<observed && it.officialAfter<=observed
        }
    }

    fun canReservePastUnresolvedPositions(rows:List<AdAttempt>,reviewed:Set<String>,date:String,today:String,
                                        previous:Int?,observed:Int,stopped:Boolean):Boolean =
        date==today && !stopped && observed<DAILY_AD_LIMIT && previous!=null && observed>=previous &&
            rows.size<OfficialLoadFailurePolicy.startCap(reviewed.size) &&
            isPastUnresolvedPositions(rows,reviewed,date,observed)

    /** A counter observed between attempts may only be rebased after a native refresh confirms the advance. */
    fun mayRebaseIdlePosition(expected:Int,seen:Int,fresh:Int?) =
        expected in 0 until DAILY_AD_LIMIT && seen>expected && fresh!=null && fresh in seen..DAILY_AD_LIMIT

    fun isComplete(counter:Int?)=counter==DAILY_AD_LIMIT
}

/** Separate journal: do not rewrite or recycle R32-R42 attempt identities to hide unsuccessful starts. */
object OfficialAdStore {
    private fun sp(c:Context)=c.getSharedPreferences("ana_official_ads_v1",Context.MODE_PRIVATE)
    @Synchronized fun attempts(c:Context,date:String,readOnly:Boolean=false):List<AdAttempt> = checkedJournal(c,date,readOnly)
    /** Claude B11 self-review: one read with every integrity check, shared by [attempts] and [attemptsInLedger] (no lock here). */
    private fun checkedJournal(c:Context,date:String,readOnly:Boolean=false):List<AdAttempt>{
        val legacy={sp(c).getString("day_"+date,"[]")}
        val raw=if(readOnly)ReliableLedger.readForDisplay(c,"officialAds",date,"day",legacy)
            else ReliableLedger.read(c,"officialAds",date,"day",legacy)
        val a=JSONArray(raw);val list=(0 until a.length()).map{AdAttempt.fromJson(a.getJSONObject(it))}
        check(list.size<=DAILY_AD_LIMIT+OfficialLoadFailurePolicy.MAX_REVIEWS && list.map{it.index}.distinct().size==list.size && list.all{it.date==date && it.runId.isNotBlank() && it.index>0}){"official_journal_corrupt"}
        check(list.size<=DAILY_AD_LIMIT+reviewKeys(c,date,list).size){"official_verified_replacement_limit"}
        return list
    }
    /**
     * Codex review B10 (lock order): the same daily journal read without this store's monitor, for callers already inside a
     * ReliableLedger transaction (every write of this journal goes through ReliableLedger, so the view is consistent there).
     * [attempts] takes this monitor and then ReliableLedger; calling it inside a ledger transaction reversed that order.
     */
    // Claude B11 self-review: the same integrity checks as [attempts]; a corrupt journal throws (the isolation never commits).
    fun attemptsInLedger(c:Context,date:String,readOnly:Boolean=false):List<AdAttempt> = checkedJournal(c,date,readOnly)
    private fun save(c:Context,date:String,rows:List<AdAttempt>){
        val previous=attempts(c,date)
        check(rows.size>=previous.size&&previous.indices.all{i->val old=previous[i];val next=rows[i]
            old.runId==next.runId&&old.index==next.index&&old.startedAt==next.startedAt&&old.officialBinding==next.officialBinding}){"daily_original_binding_changed"}
        val a=JSONArray();rows.forEach{a.put(it.toJson())};ReliableLedger.put(c,"officialAds",date,"day",a.toString())}
    @Synchronized fun observation(c:Context,date:String):JSONObject?=sp(c).getString("counter_"+date,null)?.let{JSONObject(it)}
    fun counter(c:Context,date:String=TokyoDate.of()):Int?=DayReceiptFacts.observed(observation(c,date))
    private fun recoveryKey(a:AdAttempt)="recovery_"+a.date+"_"+a.runId+"_"+a.index
    @Synchronized fun beginBoundRecovery(c:Context,date:String,a:AdAttempt,departureProof:Boolean):Boolean {
        val rows=attempts(c,date);val last=rows.lastOrNull()?:return false
        val count=sp(c).getInt(recoveryKey(a),0)
        if(last.runId!=a.runId||last.index!=a.index||last.startedAt!=a.startedAt||count>=2||
            !(OfficialAdRecoveryPolicy.mayBind(rows,date,TokyoDate.of(),counter(c,date),departureProof)||
                ReviewedAdRecoveryPolicy.mayBind(rows,date,TokyoDate.of(),counter(c,date),departureProof,reviewKeys(c,date,rows))))return false
        check(sp(c).edit().putInt(recoveryKey(a),count+1).commit());return true
    }
    @Synchronized fun finishBoundRecovery(c:Context,date:String,a:AdAttempt,receipt:AdReceipt,evidence:String):Boolean {
        val rows=attempts(c,date);val last=rows.lastOrNull()?:return false
        if(last.runId==a.runId&&last.index==a.index&&last.startedAt==a.startedAt&&last.completed&&last.rewardConfirmed&&last.state==AdState.REWARD_CONFIRMED)
            return receipt.completed&&receipt.reward&&receipt.after==last.officialAfter
        if(sp(c).getInt(recoveryKey(a),0) !in 1..2||last.runId!=a.runId||last.index!=a.index||last.startedAt!=a.startedAt||
            !(OfficialAdRecoveryPolicy.mayBind(rows,date,TokyoDate.of(),counter(c,date),true)||
                ReviewedAdRecoveryPolicy.mayBind(rows,date,TokyoDate.of(),counter(c,date),true,reviewKeys(c,date,rows)))||!OfficialAdRecoveryPolicy.confirms(last,receipt))return false
        val reviewed=last.copy(state=AdState.REWARD_CONFIRMED,completed=true,rewardConfirmed=true,finishedAt=System.currentTimeMillis(),
            officialAfter=receipt.after,failureReason="bound_late_reward_receipt;previous="+last.failureReason,evidence=last.evidence+";"+evidence)
        save(c,date,rows.dropLast(1)+reviewed);return true
    }
    @Synchronized fun observe(c:Context,date:String,counter:Int,run:String,source:String){
        check(TokyoDate.of()==date && counter in 0..25){"official_counter_wrong_date_or_range"}
        val row=JSONObject().put("date",date).put("watched",counter).put("runId",run).put("checkedAt",System.currentTimeMillis()).put("source",source)
        val prior=runCatching{observation(c,date)}.getOrNull()
        val sameCountRaw=DayReceiptFacts.keepProvenCap(date,prior,row)
        val key=(if(sameCountRaw)"counter_only_observation_" else "counter_")+date
        check(sp(c).edit().putString(key,row.toString()).commit())
    }

    /** The Settings cap path has no attempt receipt and cannot write a stale/foreign counter after waiting for this lock. */
    @Synchronized internal fun publishStandaloneCap(c:Context,day:String,run:String,live:()->Boolean,aggregateRoutine:Boolean=false):Boolean {
        if(!UnifiedSweepFacts.id(run,"AD"))return false
        val store=sp(c)
        val key="counter_"+day // This strictly verified official source never uses the raw-observation slot.
        val raw=JSONObject().put("date",day).put("watched",DAILY_AD_LIMIT).put("runId",run)
            .put("checkedAt",System.currentTimeMillis()).put("source",if(aggregateRoutine)
                "native_official_aggregate_daily_cap" else "standalone_fresh_current_day_cap_without_watch")
            .toString()
        return StandaloneAdsOnly.commitProvenCap(
            live={TokyoDate.of()==day&&live()},
            stage={store.edit().putString(key,raw)::commit},
            exactReadback={store.getString(key,null)==raw&&
                if(aggregateRoutine)DayReceiptFacts.counter(day,JSONObject(raw)).complete
                else StandaloneAdsOnly.sameDayFreshCap(day,JSONObject(raw))}
        )
    }

    private fun reviewKeys(c:Context,date:String,rows:List<AdAttempt>):Set<String>{
        val a=JSONArray(sp(c).getString("load_reviews_"+date,"[]"));check(a.length()<=OfficialLoadFailurePolicy.MAX_REVIEWS){"load_review_limit"}
        val keys=(0 until a.length()).map{
            val p=a.getJSONObject(it);val row=rows.singleOrNull{r->OfficialLoadFailurePolicy.key(r)==p.getString("key")}
                ?:error("load_review_binding_missing")
            check(p.getString("date")==date&&p.getInt("counter")==row.officialBefore&&
                OfficialLoadFailurePolicy.reviewSourceMatches(p.getString("source"),row)){"load_review_invalid"}
            p.getString("key")
        };check(keys.distinct().size==keys.size){"duplicate_load_review"};return keys.toSet()
    }
    @Synchronized fun reviewedKeys(c:Context,date:String,readOnly:Boolean=false)=reviewKeys(c,date,attempts(c,date,readOnly))
    fun allResolved(c:Context,date:String,readOnly:Boolean=false):Boolean {val rows=attempts(c,date,readOnly);val keys=reviewKeys(c,date,rows);return rows.all{OfficialLoadFailurePolicy.resolved(it,keys)}}
    fun startCap(c:Context,date:String)=OfficialLoadFailurePolicy.startCap(reviewedKeys(c,date).size)
    fun nativeLoadFailureProof(c:Context,date:String,a:AdAttempt):String?{
        if(!OfficialLoadFailurePolicy.failedLoad(a)||a.date!=date)return null
        val base=java.io.File(c.getExternalFilesDir(null)?:c.filesDir,"faults")
        return (base.listFiles().orEmpty().toList()+java.io.File(c.getExternalFilesDir(null)?:c.filesDir,"faults_h14").listFiles().orEmpty().toList()).filter{it.isDirectory&&it.name.startsWith(a.runId+"_daily_ads_"+a.index+"_")}?.sortedByDescending{it.name}?.firstOrNull{d->
            runCatching{
                val m=JSONObject(java.io.File(d,"manifest.json").readText());val lines=java.io.File(d,"nodes.txt").readLines()
                m.optString("date")==date&&m.optString("runId")==a.runId&&m.optString("attempt")==a.index.toString()&&
                    m.optString("module")=="daily_ads"&&m.optString("reason")=="official_error_dialog"&&
                    OfficialLoadFailurePolicy.nativeAlert(m.optString("foregroundActivity"),lines)
            }.getOrDefault(false)
        }?.name
    }
    @Synchronized fun reviewLoadFailure(c:Context,date:String,run:String,counter:Int):Boolean{
        val rows=attempts(c,date);val a=rows.lastOrNull()?:return false;val keys=reviewKeys(c,date,rows)
        val proof=nativeLoadFailureProof(c,date,a)?:return false
        if(!OfficialLoadFailurePolicy.mayReview(rows,date,TokyoDate.of(),counter,true,System.currentTimeMillis()-a.finishedAt,keys))return false
        val list=JSONArray(sp(c).getString("load_reviews_"+date,"[]"));list.put(JSONObject().put("key",OfficialLoadFailurePolicy.key(a))
            .put("date",date).put("counter",counter).put("source",OfficialLoadFailurePolicy.SOURCE_LOAD_FAILURE)
            .put("nativeFault",proof).put("reviewRunId",run).put("checkedAt",System.currentTimeMillis()))
        check(sp(c).edit().putString("load_reviews_"+date,list.toString()).commit()){"load_review_write_failed"}
        return true
    }
    @Synchronized fun reviewBlankStall(c:Context,date:String,run:String,counter:Int,adClosed:Boolean):Boolean{
        val rows=attempts(c,date);val a=rows.lastOrNull()?:return false;val keys=reviewKeys(c,date,rows)
        val stallVerified=StalledAdRestart.dailyStallReviewed(c,date,a)
        if(!OfficialLoadFailurePolicy.mayReviewBlank(rows,date,TokyoDate.of(),counter,adClosed,hasRecordedReceipt(c,date,a),System.currentTimeMillis()-a.finishedAt,keys,
                stallVerified))return false
        val list=JSONArray(sp(c).getString("load_reviews_"+date,"[]"));list.put(JSONObject().put("key",OfficialLoadFailurePolicy.key(a))
            .put("date",date).put("counter",counter).put("source",OfficialLoadFailurePolicy.blankReviewSource(a,stallVerified))
            .put("reviewRunId",run).put("checkedAt",System.currentTimeMillis()))
        check(sp(c).edit().putString("load_reviews_"+date,list.toString()).commit()){"load_review_write_failed"}
        return true
    }
    /** Uncounted-receipt reviews already written today ([OfficialLoadFailurePolicy.MAX_UNCOUNTED]). */
    @Synchronized fun uncountedReviews(c:Context,date:String):Int {
        val a=JSONArray(sp(c).getString("load_reviews_"+date,"[]"))
        return (0 until a.length()).count{a.getJSONObject(it).optString("source")==OfficialLoadFailurePolicy.SOURCE_RECEIPT_UNCOUNTED}
    }
    /** Writes the review only from two fresh counters at the viewing's own baseline after ANA was restarted for it. */
    @Synchronized fun reviewUncountedReceipt(c:Context,date:String,run:String,first:Int,second:Int,adClosed:Boolean):Boolean{
        val rows=attempts(c,date);val a=rows.lastOrNull()?:return false;val keys=reviewKeys(c,date,rows)
        val relaunched=StalledAdRestart.uncountedRelaunched(c,date,a)
        if(!OfficialLoadFailurePolicy.mayReviewUncounted(rows,date,TokyoDate.of(),hasRecordedReceipt(c,date,a),relaunched,adClosed,
                first,second,System.currentTimeMillis()-a.finishedAt,keys,uncountedReviews(c,date)))return false
        val list=JSONArray(sp(c).getString("load_reviews_"+date,"[]"));list.put(JSONObject().put("key",OfficialLoadFailurePolicy.key(a))
            .put("date",date).put("counter",second).put("firstCounter",first).put("source",OfficialLoadFailurePolicy.SOURCE_RECEIPT_UNCOUNTED)
            .put("anaRestarted",true).put("reviewRunId",run).put("checkedAt",System.currentTimeMillis()))
        check(sp(c).edit().putString("load_reviews_"+date,list.toString()).commit()){"load_review_write_failed"}
        return true
    }
    @Synchronized fun reserve(c:Context,date:String,run:String,before:Int,freshAdvancedCounter:Int?=null):AdAttempt?{
        val rows=attempts(c,date)
        val reviewed=reviewKeys(c,date,rows)
        val saved=counter(c,date)
        val today=TokyoDate.of()
        val stopped=AutoAccessibilityService.stopRequested
        if(!OfficialAdQuota.canReserve(before,saved,today==date,stopped,rows) &&
            !OfficialLoadFailurePolicy.canReserve(before,saved,today==date,stopped,rows,reviewed) &&
            !(freshAdvancedCounter==before &&
                OfficialAdQuota.canReservePastUnresolvedPositions(rows,reviewed,date,today,saved,before,stopped)))return null
        val index=DailyAdStore.attempts(c,date).size+rows.size+1
        val started=System.currentTimeMillis()
        // Daily ads have no mission id: bind the observed native counter and original attempt in the same FULL write.
        val binding=JSONObject().put("source","ANA_native_daily_counter_v1").put("date",date).put("runId",run).put("index",index)
            .put("startedAt",started).put("controllerRun",AutoAccessibilityService.currentRunId?:run).put("officialBefore",before).put("observedAt",started)
        val a=AdAttempt(run,date,index,started,officialBefore=before,startState="OFFICIAL_QUOTA_RESERVED",dispatchPhase="RESERVED",officialBinding=binding.toString())
        save(c,date,rows+a);return a
    }
    @Synchronized fun transition(c:Context,date:String,run:String,index:Int,state:AdState){save(c,date,attempts(c,date).map{if(it.runId==run&&it.index==index&&!it.terminal)it.copy(state=state,adDepartureObserved=it.adDepartureObserved||state==AdState.AD_PLAYING) else it})}
    @Synchronized fun finish(c:Context,date:String,run:String,index:Int,state:AdState,completed:Boolean,reward:Boolean,reason:String,before:Int,after:Int,evidence:String){
        val existing=attempts(c,date).singleOrNull{it.runId==run&&it.index==index}?:error("official_attempt_missing")
        if(existing.completed&&existing.rewardConfirmed&&existing.state==AdState.REWARD_CONFIRMED){
            if(completed&&reward)check(after==existing.officialAfter){"confirmed_counter_changed"}
            return // A post-commit interruption must never downgrade a durable receipt.
        }
        save(c,date,AdDayLogic.finish(attempts(c,date),run,index,state,completed,reward,reason,before,after,evidence))
    }
    /** Read-only check of the original durable receipt. Legacy counter-only UNKNOWN remains unresolved. */
    @Synchronized fun hasRecordedReceipt(c:Context,date:String,a:AdAttempt,readOnly:Boolean=false):Boolean {
        val saved=attempts(c,date,readOnly=readOnly).lastOrNull()?:return false
        if(saved.runId!=a.runId||saved.index!=a.index||saved.startedAt!=a.startedAt||saved.date!=date||
            saved.dispatchPhase!="DISPATCHED"||!saved.adDepartureObserved||saved.officialBinding.isBlank())return false
        return runCatching{
            val b=JSONObject(saved.officialBinding)
            val id=a.runId+":"+a.index+":"+a.startedAt
            val raw=(if(readOnly)ReliableLedger.readForDisplay(c,"dailyReceipt",date,id)
                else ReliableLedger.read(c,"dailyReceipt",date,id){null})?:return false
            val receipt=JSONObject(raw)
            b.getString("source")=="ANA_native_daily_counter_v1"&&b.getString("date")==date&&b.getString("runId")==a.runId&&
                b.getInt("index")==a.index&&b.getLong("startedAt")==a.startedAt&&b.getInt("officialBefore")==saved.officialBefore&&
                receipt.getString("date")==date&&receipt.getString("runId")==a.runId&&receipt.getInt("index")==a.index&&
                receipt.getLong("startedAt")==a.startedAt&&receipt.getInt("before")==saved.officialBefore&&
                saved.dispatchCompletedAt>0&&receipt.getLong("observedAt")>=saved.dispatchCompletedAt&&
                (saved.finishedAt==0L||receipt.getLong("observedAt")<=saved.finishedAt)
        }.getOrDefault(false)
    }
    @Synchronized fun reconcileRecordedReceipt(c:Context,date:String,a:AdAttempt,fresh:Int):Boolean {
        val rows=attempts(c,date);val last=rows.lastOrNull()?:return false
        if(!hasRecordedReceipt(c,date,a)||TokyoDate.of()!=date)return false
        if(last.completed&&last.rewardConfirmed&&last.state==AdState.REWARD_CONFIRMED)return last.officialAfter==fresh
        val keys=reviewKeys(c,date,rows)
        if(!OfficialAdRecoveryPolicy.recordedReceipt(rows.filterNot{OfficialLoadFailurePolicy.reviewable(it)&&OfficialLoadFailurePolicy.key(it) in keys},date,TokyoDate.of(),fresh,true))return false
        val next=last.copy(state=AdState.REWARD_CONFIRMED,completed=true,rewardConfirmed=true,finishedAt=System.currentTimeMillis(),
            officialAfter=fresh,failureReason="",evidence=last.evidence+";original_durable_native_receipt_and_fresh_exact_counter")
        save(c,date,rows.dropLast(1)+next) // Existing FULL transaction; original identity and all other attempts unchanged.
        return true
    }
    /** [OfficialLoadFailurePolicy.lateCountCovers]: the last viewing's own receipt plus the reviewed row's late count. */
    @Synchronized fun reconcileLateCount(c:Context,date:String,a:AdAttempt,fresh:Int):Boolean {
        val rows=attempts(c,date);val last=rows.lastOrNull()?:return false
        if(TokyoDate.of()!=date||!hasRecordedReceipt(c,date,a))return false
        if(last.completed&&last.rewardConfirmed&&last.state==AdState.REWARD_CONFIRMED)return OfficialLoadFailurePolicy.key(last)==OfficialLoadFailurePolicy.key(a)&&last.officialAfter==fresh
        if(!OfficialLoadFailurePolicy.lateCountCovers(rows,last,true,fresh,reviewKeys(c,date,rows))||
            OfficialLoadFailurePolicy.key(last)!=OfficialLoadFailurePolicy.key(a))return false
        val next=last.copy(state=AdState.REWARD_CONFIRMED,completed=true,rewardConfirmed=true,finishedAt=System.currentTimeMillis(),
            officialAfter=fresh,failureReason="",evidence=last.evidence+";own_durable_receipt_and_fresh_plus_two_with_prior_reviewed_uncounted_receipt")
        save(c,date,rows.dropLast(1)+next);return true
    }
    @Synchronized fun recordReceipt(c:Context,date:String,a:AdAttempt,before:Int){
        val last=attempts(c,date).lastOrNull()?:error("receipt_attempt_missing")
        check(TokyoDate.of()==date&&last.runId==a.runId&&last.index==a.index&&last.startedAt==a.startedAt&&last.officialBefore==before){"receipt_attempt_changed"}
        ReliableLedger.put(c,"dailyReceipt",date,a.runId+":"+a.index+":"+a.startedAt,
            JSONObject().put("date",date).put("runId",a.runId).put("index",a.index).put("startedAt",a.startedAt).put("before",before).put("observedAt",System.currentTimeMillis()).toString())
    }
    @Synchronized fun commitReceipt(c:Context,date:String,a:AdAttempt,before:Int,after:Int){
        check(after==before+1&&before==a.officialBefore&&TokyoDate.of()==date){"receipt_counter_not_exact"}
        val proof=ReliableLedger.read(c,"dailyReceipt",date,a.runId+":"+a.index+":"+a.startedAt){null}?:error("receipt_observation_missing")
        check(JSONObject(proof).getInt("before")==before){"receipt_baseline_changed"}
        val last=attempts(c,date).lastOrNull()?:error("receipt_attempt_missing")
        if(last.terminal&&!last.rewardConfirmed){
            check(finishBoundRecovery(c,date,a,AdReceipt(AdState.REWARD_CONFIRMED,true,true,after),"durable_bound_late_receipt_and_exact_counter")){"bound_receipt_commit_rejected"}
        }else finish(c,date,a.runId,a.index,AdState.REWARD_CONFIRMED,true,true,"",before,after,"durable_native_receipt_and_exact_counter")
    }
    @Synchronized fun fence(c:Context,date:String,a:AdAttempt,phase:String){
        val rows=attempts(c,date);val last=rows.lastOrNull()?:error("dispatch_attempt_missing")
        check(last.runId==a.runId&&last.index==a.index&&last.startedAt==a.startedAt&&!last.terminal&&TokyoDate.of()==date){"dispatch_attempt_changed"}
        val now=System.currentTimeMillis()
        val next=when(phase){
            "ARMED"->{check(last.dispatchPhase=="RESERVED"){"daily_dispatch_already_armed"};last.copy(dispatchPhase=phase,dispatchArmedAt=now)}
            "DISPATCHED"->{check(last.dispatchPhase=="ARMED"){"daily_dispatch_phase_invalid"};last.copy(dispatchPhase=phase,dispatchCompletedAt=now)}
            else->error("daily_dispatch_phase_unknown")
        }
        save(c,date,rows.dropLast(1)+next)
    }
    @Synchronized internal fun recordUnattributedAdvance(c:Context,date:String,a:AdAttempt,controller:String,after:Int,
        live:()->Boolean):Boolean{
        if(TokyoDate.of()!=date||!live())return false
        val rows=attempts(c,date);val current=rows.lastOrNull()?:return false
        if(!DailyNativePosition.preservesOriginal(current,date,a,controller,after)||
            counter(c,date)?.let{it>after}==true||!live())return false
        val result=DailyNativePosition.uncreditedPosition(current,System.currentTimeMillis(),after)?:return false
        save(c,date,rows.dropLast(1)+result)
        return true
    }
    /** This requires the same in-memory semantic callback's proof, never restored from a mere ARMED row. */
    @Synchronized internal fun recordNotDispatched(c:Context,date:String,a:AdAttempt,edge:AdDispatchProtocol.SemanticEdge):Boolean {
        if(edge.entered||TokyoDate.of()!=date)return false
        val rows=attempts(c,date);val last=rows.lastOrNull()?:return false
        if(last.date!=date||last.runId!=a.runId||last.index!=a.index||last.startedAt!=a.startedAt||
            last.officialBinding!=a.officialBinding||last.terminal||last.dispatchPhase!="ARMED"||
            last.dispatchArmedAt<last.startedAt||last.dispatchCompletedAt!=0L||last.adDepartureObserved||
            !OfficialAdQuota.exactNativeBinding(last,requireController=true))return false
        val finished=last.copy(dispatchPhase="NOT_DISPATCHED",state=AdState.UNCONFIRMED,finishedAt=System.currentTimeMillis(),
            failureReason=OfficialLoadFailurePolicy.FRESH_GUARD_NO_INPUT)
        save(c,date,rows.dropLast(1)+finished)
        return true
    }
    @Synchronized fun reconcileInterruptedDays(c:Context){(sp(c).all.keys.filter{it.startsWith("day_")}.map{it.removePrefix("day_")}+ReliableLedger.scopes(c,"officialAds")).distinct().forEach{reconcile(c,it)}}
    @Synchronized fun reconcile(c:Context,date:String){val old=attempts(c,date);val fresh=AdDayLogic.reconcileInterrupted(old,System.currentTimeMillis());if(old!=fresh)save(c,date,fresh)}
}
