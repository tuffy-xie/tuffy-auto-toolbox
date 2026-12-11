package com.anapocket.auto

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.content.ContentValues
import org.json.JSONArray
import org.json.JSONObject

/** Small private rollback journal. FULL synchronous transactions acknowledge durable writes before UI actions. */
/** Synchronous validation reads inside a FULL SQLite transaction must reuse its live connection.
 * Missing results are not a reason to open a second connection. Thread-local state is always restored. */
internal class LedgerTransactionReads<D:Any> {
    private val writer=ThreadLocal<D>()
    fun begin(db:D):D?=writer.get().also{writer.set(db)}
    fun end(prior:D?){if(prior==null)writer.remove() else writer.set(prior)}
    fun <R> read(query:(D)->R,open:((D)->R)->R?):R? {
        val exact=writer.get()
        return if(exact!=null)query(exact) else open(query)
    }
}

object ReliableLedger {
    private const val DB_NAME="tuffy_ledger_v14.db"
    private class Db(c:Context):SQLiteOpenHelper(c.applicationContext,DB_NAME,null,1){
        override fun onConfigure(db:SQLiteDatabase){db.execSQL("PRAGMA synchronous=FULL")}
        override fun onCreate(db:SQLiteDatabase){
            db.execSQL("CREATE TABLE records (area TEXT NOT NULL, scope TEXT NOT NULL, identity TEXT NOT NULL, ordinal INTEGER NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(area,scope,identity))")
            db.execSQL("CREATE TABLE imports (area TEXT NOT NULL, scope TEXT NOT NULL, PRIMARY KEY(area,scope))")
        }
        override fun onUpgrade(db:SQLiteDatabase,old:Int,new:Int){error("unsupported_ledger_schema")}
    }
    @Volatile private var helper:Db?=null
    @Volatile private var failed=false
    private val transactionReads=LedgerTransactionReads<SQLiteDatabase>()
    private fun db(c:Context):SQLiteDatabase {
        check(!failed){"durable_ledger_unavailable_restart_required"}
        return try{(helper?:synchronized(this){helper?:Db(c).also{helper=it}}).writableDatabase}
        catch(t:Exception){failed=true;throw IllegalStateException("durable_ledger_open_failed",t)}
    }
    private inline fun <T> transaction(c:Context,body:(SQLiteDatabase)->T):T {
        val d=db(c)
        try{
            d.beginTransaction()
            val previous=transactionReads.begin(d)
            try{val value=body(d);d.setTransactionSuccessful();return value}
            finally{try{d.endTransaction()}finally{transactionReads.end(previous)}}
        }catch(t:Exception){failed=true;throw IllegalStateException("durable_ledger_commit_failed",t)}
    }
    @Synchronized private fun importChallenges(c:Context,date:String){
        val d=db(c)
        if(challengesImported(d,date))return
        val legacy=legacyChallenges(c,date)
        transaction(c){sql->
            for(i in 0 until legacy.length()){
                val row=legacy.getJSONObject(i)
                val values=ContentValues().apply{put("area","challenge");put("scope",date);put("identity",row.getString("key"));put("ordinal",i);put("payload",row.toString())}
                sql.insertOrThrow("records",null,values)
            }
            sql.execSQL("INSERT INTO imports(area,scope) VALUES('challenge',?)",arrayOf(date))
        }
        // The old preferences are retained byte-for-byte; no deletion or in-place schema rewrite.
    }
    @Synchronized fun challenges(c:Context,date:String):JSONArray {
        importChallenges(c,date)
        return queryChallenges(db(c),date)
    }
    private fun queryChallenges(db:SQLiteDatabase,date:String):JSONArray {
        val out=JSONArray()
        db.rawQuery("SELECT payload FROM records WHERE area='challenge' AND scope=? ORDER BY ordinal",arrayOf(date)).use{cursor->
            while(cursor.moveToNext())out.put(JSONObject(cursor.getString(0)))
        };return out
    }
    private fun challengesImported(db:SQLiteDatabase,date:String)=
        db.rawQuery("SELECT 1 FROM imports WHERE area='challenge' AND scope=?",arrayOf(date)).use{it.moveToFirst()}
    private fun legacyChallenges(c:Context,date:String):JSONArray {
        val rows=JSONArray(c.getSharedPreferences("challenge_boost_v1",0).getString("day_"+date,"[]"))
        val keys=mutableSetOf<String>()
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            check(row.getString("date")==date&&keys.add(row.getString("key"))){"legacy_challenge_identity_corrupt"}
        }
        return rows
    }
    private fun <T> readExisting(c:Context,read:(SQLiteDatabase)->T):T? {
        check(!failed){"durable_ledger_unavailable_restart_required"}
        return transactionReads.read(read){exact->
            val path=c.getDatabasePath(DB_NAME)
            if(!path.exists())null else SQLiteDatabase.openDatabase(path.path,null,SQLiteDatabase.OPEN_READONLY).use(exact)
        }
    }
    @Synchronized fun challengesForDisplay(c:Context,date:String):JSONArray =
        readExisting(c){if(challengesImported(it,date))queryChallenges(it,date) else null}?:legacyChallenges(c,date)
    /** Exact existing record only. Unlike challenge(), never imports legacy rows, opens writable or creates a database. */
    internal fun existingDayReviewRow(c:Context,date:String,key:String):JSONObject?=readExisting(c){db->
        db.rawQuery("SELECT payload FROM records WHERE area='challenge' AND scope=? AND identity=?",arrayOf(date,key)).use{
            if(it.moveToFirst())JSONObject(it.getString(0)) else null
        }
    }
    /** Exact business slot, including the existing unimported shape, without migrating a display/inspection. */
    @Synchronized internal fun challengeSlotForDisplay(c:Context,date:String,key:String):JSONObject? {
        fun retained(raw:String)=runCatching{JSONObject(raw)}.getOrElse{
            // Occupied bytes stay untouched. A corrupt historical payload is not a current effect.
            JSONObject().put("key",key).put("opaqueRetainedSlot",true)
        }
        val stored=readExisting(c){d->challengesImported(d,date) to queryPayload(d,"challenge",date,key)}
        if(stored?.first==true)return stored.second?.let(::retained)
        val direct=stored?.second?.let(::retained)
        if(direct!=null)return direct
        // Old malformed/unavailable display data must not migrate, overwrite or veto the new live slot.
        val legacy=runCatching{JSONArray(c.getSharedPreferences("challenge_boost_v1",0).getString("day_"+date,"[]"))}.getOrNull()
            ?:return null
        return (0 until legacy.length()).mapNotNull{legacy.optJSONObject(it)}.firstOrNull{it.optString("key")==key}
    }
    /** Delete only the just-created nonce-owned reservation while the synchronous caller knows zero actual input. */
    @Synchronized internal fun discardOrdinaryZeroInput(c:Context,date:String,row:JSONObject,nonce:String):Boolean {
        val key=row.optString("key")
        if(nonce.isBlank()||key.isBlank())return false
        return transaction(c){sql->
            val exact=queryPayload(sql,"challenge",date,key)?:return@transaction false
            val stored=JSONObject(exact)
            val ads=stored.optJSONArray("ads")
            val attempt=ads?.optJSONObject(0)
            if(exact!=row.toString()||stored.optString("ordinaryLiveJoinNonce")!=nonce||ads?.length()!=1||
                attempt==null||!attempt.optBoolean("initialJoin")||attempt.optBoolean("confirmed")||
                attempt.has("ordinaryPhysicalJoinEdge")||attempt.optString("dispatchPhase")=="DISPATCHED")return@transaction false
            sql.delete("records","area=? AND scope=? AND identity=? AND payload=?",arrayOf("challenge",date,key,exact))==1
        }
    }
    @Synchronized internal fun archiveRoutedTodayMission(c:Context,day:String,key:String,nonce:String,
        row:String,maxArea:String,max:String,live:()->Boolean):Boolean {
        if(nonce.isBlank()||!key.startsWith("TODAY_LIVE_MISSION:")||!live())return false
        val archive="today_live_slot_closed_v1"
        val archivalId=key+"|"+nonce
        val proof=JSONObject().put("challenge",row).put("maxNavigation",max).toString()
        return transaction(c){sql->
            if(!live()||queryPayload(sql,"challenge",day,key)!=row||queryPayload(sql,maxArea,day,key)!=max)
                return@transaction false
            val older=queryPayload(sql,archive,day,archivalId)
            if(older!=null&&older!=proof)return@transaction false
            if(!live())return@transaction false
            if(older==null)sql.execSQL("INSERT INTO records(area,scope,identity,ordinal,payload) VALUES(?,?,?,0,?)",
                arrayOf(archive,day,archivalId,proof))
            check(sql.delete("records","area=? AND scope=? AND identity=? AND payload=?",
                arrayOf("challenge",day,key,row))==1)
            check(sql.delete("records","area=? AND scope=? AND identity=? AND payload=?",
                arrayOf(maxArea,day,key,max))==1)
            true
        }
    }
    @Synchronized internal fun saveNewChallengeSlot(c:Context,date:String,row:JSONObject,live:()->Boolean):Boolean {
        val key=row.optString("key")
        if(key.isBlank()||row.optString("date")!=date||!live()||challengeSlotForDisplay(c,date,key)!=null||!live())return false
        val nonce=row.optString("ordinaryLiveJoinNonce")
        if(nonce.isBlank())return false
        val exact=row.toString()
        val inserted=transaction(c){sql->
            if(!live()||queryPayload(sql,"challenge",date,key)!=null)return@transaction false
            val next=sql.rawQuery("SELECT COALESCE(MAX(ordinal),-1)+1 FROM records WHERE area='challenge' AND scope=?",arrayOf(date))
                .use{it.moveToFirst();it.getInt(0)}
            sql.execSQL("INSERT INTO records(area,scope,identity,ordinal,payload) VALUES('challenge',?,?,?,?)",arrayOf(date,key,next,exact))
            true
        }
        return inserted&&existingDayReviewRow(c,date,key)?.toString()==exact
    }
    @Synchronized fun challenge(c:Context,date:String,key:String):JSONObject? {
        existingDayReviewRow(c,date,key)?.takeIf{it.optString("ordinaryLiveJoinNonce").isNotBlank()}?.let{return it}
        importChallenges(c,date)
        return db(c).rawQuery("SELECT payload FROM records WHERE area='challenge' AND scope=? AND identity=?",arrayOf(date,key)).use{if(it.moveToFirst())JSONObject(it.getString(0)) else null}
    }
    @Synchronized fun saveChallenge(c:Context,date:String,row:JSONObject){
        check(row.getString("date")==date){"challenge_date_mismatch"}
        val key=row.getString("key")
        val nonce=row.optString("ordinaryLiveJoinNonce")
        val previous=if(nonce.isNotBlank()){
            existingDayReviewRow(c,date,key)?.takeIf{it.optString("ordinaryLiveJoinNonce")==nonce}
                ?:error("current_native_challenge_slot_changed")
        }else {importChallenges(c,date);challenge(c,date,key)}
        if(previous!=null){
            val old=previous.getJSONArray("ads");val next=row.getJSONArray("ads");check(next.length()>=old.length()){"ad_history_truncated"}
            for(i in 0 until old.length()){
                val a=old.getJSONObject(i);val n=next.getJSONObject(i)
                check(a.getString("runId")==n.getString("runId")&&a.getInt("index")==n.getInt("index")&&a.getLong("startedAt")==n.getLong("startedAt")){"ad_identity_replaced"}
                check(!a.optBoolean("confirmed")||n.optBoolean("confirmed")){"confirmed_receipt_regressed"}
                check(OfficialChallengeBinding.unchanged(a,n)){"official_ad_binding_replaced_or_added_late"}
                BoundChallengeDisplayError.preserve(a,n)
            }
        }
        val payload=row.toString()
        transaction(c){sql->
            val ordinal=sql.rawQuery("SELECT ordinal FROM records WHERE area='challenge' AND scope=? AND identity=?",arrayOf(date,key)).use{if(it.moveToFirst())it.getInt(0) else -1}
            if(ordinal>=0)sql.execSQL("UPDATE records SET payload=? WHERE area='challenge' AND scope=? AND identity=?",arrayOf(payload,date,key))
            else {val order=sql.rawQuery("SELECT COALESCE(MAX(ordinal),-1)+1 FROM records WHERE area='challenge' AND scope=?",arrayOf(date)).use{it.moveToFirst();it.getInt(0)}
                sql.execSQL("INSERT INTO records(area,scope,identity,ordinal,payload) VALUES('challenge',?,?,?,?)",arrayOf(date,key,order,payload))}
        }
    }
    /** Serialize review against the latest row; reuse original FULL save/identity guards, never insert an attempt. */
    /** Independently verified native JOIN receipt: not an ad, not a 5/5 Boost, never rewrites an existing business row. */
    @Synchronized internal fun confirmFixedPlain(c:Context,date:String,d:FixedPlainGuard.Debt,participation:Long):Boolean{
        if(TokyoDate.of()!=date||participation<=0)return false
        importChallenges(c,date)
        return transaction(c){sql->
            val j=queryPayload(sql,FixedPlainGuard.AREA,date,"items")?.let{JSONObject(it)}?:return@transaction false
            val r=j.optJSONObject(d.key)?:return@transaction false
            if(r.optLong("mission")!=d.mission||r.optString("run")!=d.run||
                r.optString("state")!="armed_unknown"||d.key!=FixedPlainGuard.key(date,d.card))return@transaction false
            if(queryPayload(sql,"challenge",date,d.card.key)!=null)return@transaction false
            val c0=d.card
            val row=JSONObject().put("date",date).put("key",c0.key).put("cat",c0.cat.name).put("title",c0.title)
                .put("meters",c0.meters).put("runId",d.run).put("ads",JSONArray()).put("joined",true).put("boost",JSONObject.NULL)
                .put("state","PLAIN_JOIN_CONFIRMED").put("nativeJoinSource","official_same_mission_participation_and_attended")
                .put("officialMissionId",d.mission).put("officialParticipationId",participation)
            val n=sql.rawQuery("SELECT COALESCE(MAX(ordinal),-1)+1 FROM records WHERE area='challenge' AND scope=?",arrayOf(date)).use{it.moveToFirst();it.getInt(0)}
            sql.execSQL("INSERT INTO records(area,scope,identity,ordinal,payload) VALUES('challenge',?,?,?,?)",arrayOf(date,c0.key,n,row.toString()))
            r.put("state","native_join_confirmed").put("participation",participation).put("verifiedAt",System.currentTimeMillis())
            if(j.optString("open")==d.key)j.remove("open")
            sql.execSQL("UPDATE records SET payload=? WHERE area=? AND scope=? AND identity=?",arrayOf(j.toString(),FixedPlainGuard.AREA,date,"items"))
            true
        }
    }
    /** Both previously existing private records advance together; this path cannot create a business receipt or ad. */
    @Synchronized internal fun finishPrivateRecoveryPair(c:Context,day:String,incident:String,
        decide:(JSONObject,JSONObject)->Pair<JSONObject,JSONObject>?):Boolean = transaction(c){sql->
        val current=queryPayload(sql,CurrentOfficialResumeStore.AREA,"ANA","current")?.let(::JSONObject)?:return@transaction false
        val fault=queryPayload(sql,TaskRecoveryJournal.AREA,day,incident)?.let(::JSONObject)?:return@transaction false
        val changed=decide(current,fault)?:return@transaction false
        sql.execSQL("UPDATE records SET payload=? WHERE area=? AND scope=? AND identity=?",
            arrayOf(changed.first.toString(),CurrentOfficialResumeStore.AREA,"ANA","current"))
        sql.execSQL("UPDATE records SET payload=? WHERE area=? AND scope=? AND identity=?",
            arrayOf(changed.second.toString(),TaskRecoveryJournal.AREA,day,incident))
        true
    }
    @Synchronized fun updateChallenge(c:Context,date:String,key:String,change:(JSONObject)->JSONObject?):JSONObject? {
        val previous=challenge(c,date,key)?:return null
        val next=change(JSONObject(previous.toString()))?:return null
        check(next.getString("date")==date&&next.getString("key")==key){"challenge_review_identity_changed"}
        if(next.toString()!=previous.toString())saveChallenge(c,date,next)
        return next
    }
    @Synchronized fun read(c:Context,area:String,scope:String,identity:String,legacy:()->String?):String? {
        val value=queryPayload(db(c),area,scope,identity)
        if(value!=null)return value
        val old=legacy()?:return null
        put(c,area,scope,identity,old);return old
    }
    @Synchronized fun readForDisplay(c:Context,area:String,scope:String,identity:String,legacy:()->String?={null}):String? =
        readExisting(c){queryPayload(it,area,scope,identity)}?:legacy()
    private fun queryPayload(db:SQLiteDatabase,area:String,scope:String,identity:String):String? =
        db.rawQuery("SELECT payload FROM records WHERE area=? AND scope=? AND identity=?",arrayOf(area,scope,identity))
            .use{if(it.moveToFirst())it.getString(0) else null}

    /** Compare raw canonical Settings-ads data without legacy fallback or import, and only write this one day slot. */
    @Synchronized internal fun compareStandaloneAdsDay(c:Context,day:String,expected:String?,next:String,live:()->Boolean):Boolean = transaction(c){sql->
        if(!live()||queryPayload(sql,"officialAds",day,"day")!=expected||!live())return@transaction false
        sql.execSQL("INSERT OR REPLACE INTO records(area,scope,identity,ordinal,payload) VALUES(?,?,?,0,?)",
            arrayOf("officialAds",day,"day",next))
        true
    }

    @Synchronized fun put(c:Context,area:String,scope:String,identity:String,payload:String){
        transaction(c){sql->sql.execSQL("INSERT OR REPLACE INTO records(area,scope,identity,ordinal,payload) VALUES(?,?,?,0,?)",arrayOf(area,scope,identity,payload))}
    }
    @Synchronized fun mutate(c:Context,area:String,scope:String,identity:String,change:(JSONObject?)->JSONObject?):JSONObject? = transaction(c){sql->
        val old=sql.rawQuery("SELECT payload FROM records WHERE area=? AND scope=? AND identity=?",arrayOf(area,scope,identity)).use{if(it.moveToFirst())JSONObject(it.getString(0)) else null}
        val next=change(old)
        if(next!=null)sql.execSQL("INSERT OR REPLACE INTO records(area,scope,identity,ordinal,payload) VALUES(?,?,?,0,?)",arrayOf(area,scope,identity,next.toString()))
        next
    }
    @Synchronized fun exportSnapshot(c:Context):JSONObject {
        check(!AutoAccessibilityService.isRunning&&CheckinRuntime.activeApp==null){"export_requires_idle"}
        val sql=db(c)
        val integrity=sql.rawQuery("PRAGMA quick_check",null).use{check(it.moveToFirst());it.getString(0)}
        check(integrity=="ok"){"ledger_snapshot_integrity_failed"}
        val records=JSONArray();val imports=JSONArray()
        sql.rawQuery("SELECT area,scope,identity,ordinal,payload FROM records WHERE area NOT IN (?, ?, ?) ORDER BY area,scope,ordinal,identity",
            arrayOf(TaskRecoveryJournal.AREA,CurrentOfficialResumeStore.AREA,MaxBoostCompletionStore.RETIRED_AREA)).use{cur->
            while(cur.moveToNext())records.put(JSONObject().put("area",cur.getString(0)).put("scope",cur.getString(1))
                .put("identity",cur.getString(2)).put("ordinal",cur.getInt(3)).put("payload",cur.getString(4)))
        }
        sql.rawQuery("SELECT area,scope FROM imports ORDER BY area,scope",null).use{cur->
            while(cur.moveToNext())imports.put(JSONObject().put("area",cur.getString(0)).put("scope",cur.getString(1)))
        }
        val legacy=JSONObject()
        // Read-only copies include retained pre-SQLite business days; no lazy import or history mutation.
        for(name in listOf("challenge_boost_v1","ana_daily_ads","ana_official_ads_v1","ana_login_bonus_v1")){
            val values=JSONObject()
            c.getSharedPreferences(name,Context.MODE_PRIVATE).all.forEach{(key,value)->values.put(key,value)}
            legacy.put(name,values)
        }
        return JSONObject().put("legacyBusinessPreferences",legacy).put("format","tuffy_sqlite_logical_snapshot_v1").put("integrity",integrity)
            .put("records",records).put("imports",imports).put("schemaVersion",1)
    }
    @Synchronized fun scopes(c:Context,area:String):List<String> = db(c).rawQuery("SELECT DISTINCT scope FROM records WHERE area=?",arrayOf(area)).use{cur->buildList{while(cur.moveToNext())add(cur.getString(0))}}
}
