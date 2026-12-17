package com.anapocket.auto

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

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
    fun attemptsInLedger(c:Context,date:String):List<AdAttempt> = checkedJournal(c,date)
    private fun save(c:Context,date:String,rows:List<AdAttempt>){
        val previous=attempts(c,date)
        check(rows.size>=previous.size&&previous.indices.all{i->val old=previous[i];val next=rows[i]
            old.runId==next.runId&&old.index==next.index&&old.startedAt==next.startedAt&&old.officialBinding==next.officialBinding}){"daily_original_binding_changed"}
        val a=JSONArray();rows.forEach{a.put(it.toJson())};ReliableLedger.put(c,"officialAds",date,"day",a.toString())}
    @Synchronized fun observation(c:Context,date:String):JSONObject?=sp(c).getString("counter_"+date,null)?.let{JSONObject(it)}
    fun counter(c:Context,date:String=TokyoDate.of()):Int?=observation(c,date)?.optInt("watched",-1)?.takeIf{it in 0..25}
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
    @Synchronized fun reconcileInterruptedDays(c:Context){(sp(c).all.keys.filter{it.startsWith("day_")}.map{it.removePrefix("day_")}+ReliableLedger.scopes(c,"officialAds")).distinct().forEach{reconcile(c,it)}}
    @Synchronized fun reconcile(c:Context,date:String){val old=attempts(c,date);val fresh=AdDayLogic.reconcileInterrupted(old,System.currentTimeMillis());if(old!=fresh)save(c,date,fresh)}
}
