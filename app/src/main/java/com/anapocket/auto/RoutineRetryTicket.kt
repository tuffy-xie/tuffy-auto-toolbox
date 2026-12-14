package com.anapocket.auto

import android.content.Intent
import android.content.SharedPreferences
import java.util.UUID

/** A single 1005 registration. The day is the suffix of all its persisted keys. */
internal data class RoutineRetryTicket(
    val day: String, val source: String, val due: Long, val generation: String = UUID.randomUUID().toString()
) {
    enum class Delivery { IGNORE, REARM_SAME, READY }

    companion object {
        private fun dueKey(day: String) = "retry1005_due_$day"
        private fun generationKey(day: String) = "retry1005_generation_$day"

        // Unknown disk state after unsuccessful compensation cannot authorize a second
        // delivery in this process. A cold start still depends on the actual disk state.
        private var uncertain: RoutineRetryTicket? = null

        fun capture(i: Intent): RoutineRetryTicket? {
            val day = i.getStringExtra("retryDay") ?: return null
            val source = i.getStringExtra("retrySourceRun") ?: return null
            val generation = i.getStringExtra("retry1005Generation") ?: return null
            return RoutineRetryTicket(day,source,i.getLongExtra("retry1005Due",0L),generation)
        }

        fun read(p: SharedPreferences, day: String): RoutineRetryTicket? = try {
            decode(p,day)
        } catch (_: ClassCastException) {
            null
        }

        private fun decode(p: SharedPreferences, day: String): RoutineRetryTicket? {
            // Unversioned B196 rows have no trustworthy due. Never infer it from a broadcast.
            val source = p.getString("pending_$day",null)?.takeIf { it.isNotBlank() } ?: return null
            val generation = p.getString(generationKey(day),null)?.takeIf { it.isNotBlank() } ?: return null
            val due = p.getLong(dueKey(day),0L)
            if (due <= 0 || TokyoDate.of(due) != day) return null
            return RoutineRetryTicket(day,source,due,generation).takeUnless { it == uncertain }
        }

        fun clear(e: SharedPreferences.Editor, day: String) =
            e.remove("pending_$day").remove(dueKey(day)).remove(generationKey(day))
    }

    fun delivery(current: RoutineRetryTicket?, arrived: Long, now: Long): Delivery = when {
        current != this || TokyoDate.of(arrived) != day || TokyoDate.of(now) != day -> Delivery.IGNORE
        arrived < due || now < due -> Delivery.REARM_SAME
        else -> Delivery.READY
    }

    // All mutations are serialized by RoutineRetry. Android can publish a new memory
    // image even when commit() returns false. Never withdraw a later, different ticket.
    fun save(p: SharedPreferences, edit: SharedPreferences.Editor, replacing: RoutineRetryTicket?): Boolean {
        if (replacing != null && read(p,day) != replacing) return false
        val ok = edit.putString("pending_$day",source).putLong(dueKey(day),due)
            .putString(generationKey(day),generation).commit()
        val visible = read(p,day)
        if (ok) return visible == this
        if (visible != null && (visible == this || visible == replacing)) visible.withdraw(p)
        return false
    }

    private fun retire(edit: SharedPreferences.Editor): Boolean {
        if (edit.commit()) return true
        uncertain = this
        Logger.w("RETRY","ticket cleanup unconfirmed; persistent state unknown")
        return false
    }

    fun withdraw(p: SharedPreferences): Boolean =
        read(p,day) == this && retire(clear(p.edit(),day).putBoolean("nofill_$day",false))

    fun consume(p: SharedPreferences): Boolean {
        if (read(p,day) != this) return false
        val count = "count_$day"
        val noFillCount = "nofill_count_$day"
        val previous = p.getInt(count,0)
        val previousNoFill = p.getInt(noFillCount,0)
        val noFill = p.getBoolean("nofill_$day",false)
        val next = previous + if (noFill || p.getBoolean("maint_$day",false)) 0 else 1
        val nextNoFill = previousNoFill + if (noFill) 1 else 0

        // Keep the generation alone as a receipt, never as a ticket. Only this exact
        // debit may be compensated if Android changed memory before failing on disk.
        val ok = p.edit().remove("pending_$day").remove(dueKey(day))
            .putBoolean("nofill_$day",false).putInt(count,next).putInt(noFillCount,nextNoFill).commit()
        if (ok) return true
        if (read(p,day) == this) withdraw(p)
        else if (p.getString(generationKey(day),null) == generation && !p.contains("pending_$day") &&
            p.getInt(count,0) == next && p.getInt(noFillCount,0) == nextNoFill) {
            retire(clear(p.edit(),day).putInt(count,previous).putInt(noFillCount,previousNoFill))
        }
        return false
    }
}
