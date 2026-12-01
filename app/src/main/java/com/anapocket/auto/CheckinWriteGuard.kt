package com.anapocket.auto

/**
 * H14 R4 (persistence integrity): what the generic check-in write ([CheckinStore.update]) may do to a stored task row.
 * Pure, so the rules run the same on the JVM and on the device. Every refusal has a reason the store reports explicitly
 * (run log line + persisted rejection list + the day summary); nothing is refused silently.
 *
 * - A row belongs to one task and one business day; a row whose own identity differs is never overwritten.
 * - A dispatch reservation is never cleared by a generic write (that would re-open a sent action for a replay).
 * - SUCCESS always needs evidence.
 * - A dispatched row (START_SUBMITTED / BROWSING_SUBMITTED) is settled to SUCCESS or ALREADY_DONE only with attribution:
 *   by the run that sent it, or by another run that brings its own evidence (an official result/done page it read). The
 *   accepted settlement is written with the run that sent the action and the run that settled it.
 * - Nothing here blocks a first action: a row that was never dispatched (no reservation, or a placeholder such as
 *   "card absent" / "second chance needs official control") keeps every existing path. Reservation itself stays the
 *   existing [CheckinReceiptPolicy.maySubmit] rule.
 */
object CheckinWriteGuard {
    val DISPATCHED_PHASES=setOf("START_SUBMITTED","BROWSING_SUBMITTED")
    data class Row(val taskId:String,val businessDate:String,val state:String,val reserved:Boolean,val phase:String,
                   val entryRunId:String,val submissionRunId:String)
    data class Verdict(val accepted:Boolean,val reason:String,val attribution:String?=null,val dispatchRun:String?=null){
        companion object { fun ok()=Verdict(true,"accepted");fun no(reason:String)=Verdict(false,reason) }
    }
    /** The run that sent the stored action, or null when nothing was sent. */
    fun dispatchRun(row:Row?):String?=row?.takeIf{it.reserved&&it.phase in DISPATCHED_PHASES}?.let{it.submissionRunId.ifBlank{it.entryRunId}.ifBlank{"unknown"}}
    fun check(task:String,date:String,knownTask:Boolean,row:Row?,next:CheckinState,run:String,evidence:String,reserved:Boolean?):Verdict {
        // An unknown task id never creates a row or a completion; an existing row of a retired task can still be recovered.
        if(!knownTask&&(row==null||next in CheckinReceiptPolicy.done))return Verdict.no("unknown_task_id")
        // A completion is attributed to an execution; recovery writes (UNCONFIRMED etc.) are never held back by this.
        if(run.isBlank()&&next in CheckinReceiptPolicy.done)return Verdict.no("execution_id_missing")
        // Blank identity fields are tolerated (rows written before the field existed); a different one never is.
        if(row!=null&&(row.taskId.isNotBlank()&&row.taskId!=task||row.businessDate.isNotBlank()&&row.businessDate!=date))return Verdict.no("row_identity_mismatch")
        if(row!=null&&row.reserved&&reserved==false)return Verdict.no("dispatch_reservation_cannot_be_cleared")
        if(next==CheckinState.SUCCESS&&evidence.isBlank())return Verdict.no("success_without_evidence")
        val sent=dispatchRun(row)
        if(sent!=null&&next in CheckinReceiptPolicy.done){
            if(run==sent)return Verdict(true,"accepted","same_run",sent)
            if(evidence.isBlank())return Verdict.no("cross_run_settlement_without_evidence")
            return Verdict(true,"accepted","cross_run_official_review",sent)
        }
        return Verdict.ok()
    }
}
