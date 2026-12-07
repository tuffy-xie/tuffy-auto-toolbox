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
    fun charge(context: Context, day: String, rows: List<JSONObject>, stillAllowed: () -> Boolean): Boolean {
        val candidates = rows.distinctBy(::key)
        if (candidates.isEmpty() || candidates.any {
                ResumeQuota.anchor(it) == null || !ChallengeRecoveryPolicy.mayTapResume(ResumeQuota.counted(it) + used(context, day, it))
            }) return false
        return ReliableLedger.mutate(context, AREA, day, COUNTS) { existing ->
            if (!stillAllowed()) return@mutate null
            val next = existing ?: JSONObject()
            for (row in candidates) {
                val id = key(row)
                next.put(id, next.optInt(id) + 1)
            }
            next
        } != null
    }
}
