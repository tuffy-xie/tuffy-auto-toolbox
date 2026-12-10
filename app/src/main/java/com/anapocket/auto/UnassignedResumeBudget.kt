package com.anapocket.auto

import android.content.Context
import java.time.LocalDate
import org.json.JSONObject

/** An anonymous affirmative tap can count against several possible attempts without claiming any of them. */
object UnassignedResumeBudget {
    private const val AREA = "resume_prompt"
    private const val COUNTS = "possible_taps"

    private fun key(row: JSONObject) = row.getString("date") + "|" + row.getString("key") + "|" + ResumeQuota.attempt(row)

    private fun counts(context: Context, day: String) =
        ReliableLedger.read(context, AREA, day, COUNTS) { null }?.let(::JSONObject)

    fun used(context: Context, day: String, row: JSONObject): Int {
        val previous = LocalDate.parse(day).minusDays(1).toString()
        val id = key(row)
        return (counts(context, day)?.optInt(id) ?: 0) + (counts(context, previous)?.optInt(id) ?: 0)
    }

    /** Called under the same lock as requestStop and the gesture. All possible attempts are charged together. */
    internal fun charge(context: Context, day: String, rows: List<JSONObject>, refused: ((ResumeGuardEvidence)->Unit)? = null,
                        stillAllowed: () -> Boolean): Boolean {
        fun decline(e: ResumeGuardEvidence):Boolean {refused?.invoke(e);return false}
        val candidates=rows.distinctBy(::key)
        ownerRefusal(candidates){used(context,day,it)}?.let{return decline(it)}
        val charged=ReliableLedger.mutate(context, AREA, day, COUNTS) { existing ->
            if (!stillAllowed()) return@mutate null
            val next = existing ?: JSONObject()
            for (row in candidates) {
                val id = key(row)
                next.put(id, next.optInt(id) + 1)
            }
            next
        } != null
        if(!charged)return decline(ResumeGuardEvidence(ResumeGuardEvidence.Reason.CHARGE_NOT_RECORDED))
        return true
    }
    // The same read-only decision is reused before an existing shared restart and inside the final charge.
    internal fun existingOwnerRefusal(context:Context,day:String,rows:List<JSONObject>)=
        snapshotRefusal(day,rows){scope->ReliableLedger.readForDisplay(context,AREA,scope,COUNTS)}
    /** A missing append-only day record means no charge that day; an unreadable record is not zero. */
    internal fun snapshotRefusal(day:String,rows:List<JSONObject>,read:(String)->String?):ResumeGuardEvidence? = try {
        val previous=LocalDate.parse(day).minusDays(1).toString()
        val current by lazy {read(day)?.let(::JSONObject)};val prior by lazy {read(previous)?.let(::JSONObject)}
        ownerRefusal(rows.distinctBy(::key)){row->
            val id=key(row);(current?.optInt(id)?:0)+(prior?.optInt(id)?:0)
        }
    } catch(e:kotlinx.coroutines.CancellationException){throw e}
      catch(_:android.database.sqlite.SQLiteException){ResumeGuardEvidence(ResumeGuardEvidence.Reason.BUDGET_UNAVAILABLE)}
      catch(_:org.json.JSONException){ResumeGuardEvidence(ResumeGuardEvidence.Reason.BUDGET_UNAVAILABLE)}
      catch(_:IllegalStateException){ResumeGuardEvidence(ResumeGuardEvidence.Reason.BUDGET_UNAVAILABLE)}
      catch(_:SecurityException){ResumeGuardEvidence(ResumeGuardEvidence.Reason.BUDGET_UNAVAILABLE)}
      catch(_:java.time.format.DateTimeParseException){ResumeGuardEvidence(ResumeGuardEvidence.Reason.BUDGET_UNAVAILABLE)}
    private fun ownerRefusal(owners:List<JSONObject>,usage:(JSONObject)->Int):ResumeGuardEvidence? {
        if(owners.isEmpty())return ResumeGuardEvidence(ResumeGuardEvidence.Reason.NO_POSSIBLE_OWNER)
        for(row in owners){
            if(ResumeQuota.anchor(row)==null)return ResumeGuardEvidence(ResumeGuardEvidence.Reason.OWNER_ANCHOR_MISSING)
            val local=ResumeQuota.counted(row);val anonymous=usage(row)
            if(!ChallengeRecoveryPolicy.mayTapResume(local+anonymous))return ResumeGuardEvidence.rejectedBudget(local,anonymous)
        }
        return null
    }
}

/** Reports only coarse outcomes; holds neither owner identities nor authority to dispatch. */
internal data class ResumeGuardEvidence(val reason:Reason,val local:Bucket?=null,val anonymous:Bucket?=null,val combined:Bucket?=null,val beforeRestart:Boolean=false) {
    enum class Route { STARTUP, SHARED_CHALLENGES }
    enum class Reason {
        NO_LEASE, SAFETY_OR_SCOPE, ACCOUNT_SAFETY, NO_ELIGIBLE_CANDIDATE, NO_POSSIBLE_OWNER, OWNER_ANCHOR_MISSING,
        BUDGET_LIMIT, BUDGET_UNAVAILABLE, BUDGET_INVALID, BUDGET_REFUSED_OTHER, EXISTING_RESTART_UNVERIFIED,
        RESTART_NOT_LIVE_BEFORE_CLEANUP, RESTART_REMOVAL_UNPROVEN, RESTART_NOT_LIVE_AFTER_REMOVAL,
        RESTART_RELAUNCH_REFUSED_AFTER_REMOVAL, RESTART_RELAUNCH_UNPROVEN_AFTER_REMOVAL,
        NATIVE_BUTTON_UNVERIFIED, NATIVE_BUTTON_CHANGED, DISPATCH_GATE_NOT_REACHED, CHARGE_NOT_RECORDED,
        DISPATCH_NOT_CONFIRMED, OFFICIAL_IDENTITY_UNAVAILABLE, OFFICIAL_PANEL_UNPROVEN, BINDING_MISSING,
        IDENTITY_OR_PROGRESS_MISMATCH, RESULT_MISSING, RESULT_NOT_CONFIRMED
    }
    enum class Bucket { ZERO, ONE, TWO, THREE, FOUR, AT_LEAST_LIMIT }
    fun log(route:Route)="resume_guard route="+route.name+" reason="+reason.name+
        (if(local==null)"" else " local="+local.name+" anonymous="+anonymous?.name+" combined="+combined?.name)+
        (if(beforeRestart)" phase=BEFORE_RESTART" else "")
    companion object {
        suspend fun beforeExistingRestart(route:Route?,owners:()->ResumeGuardEvidence?,restart:suspend ()->Boolean):ResumeGuardEvidence? {
            if(route==Route.SHARED_CHALLENGES)owners()?.let{return it}
            return if(restart())null else ResumeGuardEvidence(Reason.EXISTING_RESTART_UNVERIFIED)
        }
        private fun bucket(n:Long)=when(n){
            0L->Bucket.ZERO;1L->Bucket.ONE;2L->Bucket.TWO;3L->Bucket.THREE;4L->Bucket.FOUR
            else->Bucket.AT_LEAST_LIMIT
        }
        fun rejectedBudget(local:Int?,anonymous:Int?):ResumeGuardEvidence {
            if(local==null||anonymous==null)return ResumeGuardEvidence(Reason.BUDGET_UNAVAILABLE)
            if(local<0||anonymous<0)return ResumeGuardEvidence(Reason.BUDGET_INVALID)
            val total=local.toLong()+anonymous.toLong()
            return ResumeGuardEvidence(if(total>=ChallengeRecoveryPolicy.RESUME_TAP_LIMIT)Reason.BUDGET_LIMIT else Reason.BUDGET_REFUSED_OTHER,
                bucket(local.toLong()),bucket(anonymous.toLong()),bucket(total))
        }
    }
}
