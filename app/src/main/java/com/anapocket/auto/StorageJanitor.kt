package com.anapocket.auto

import android.content.Context
import android.os.SystemClock
import java.io.File
import java.util.zip.ZipFile

/**
 * #28 (12/19, user-approved): the phone keeps its own diagnostic storage bounded, without the computer. By 12/19 it held
 * 1.0 GB of evidence (97,658 files), 4.4 GB of exports (357 zips) and 252 MB of fault folders, none of it ever removed.
 * Kept: evidence and fault folders of the last [EVIDENCE_DAYS] days, the newest [EXPORTS_KEPT] readable exports. The log rotates
 * itself (Logger). Never touched: ledgers, settings, preferences, task records, the logs, anything outside these folders.
 */
object StoragePolicy {
    const val EVIDENCE_DAYS = 14
    const val EXPORTS_KEPT = 30
    const val DAY_MS = 24 * 3600_000L
    /** A file this young may still be written (an export in progress): never removed. */
    const val FRESH_MS = 3600_000L
    /** One pass stays well inside WorkManager's 10-minute limit; whatever is left goes in the next hourly pass. */
    const val PASS_BUDGET_MS = 6 * 60_000L
    fun expired(modified: Long, now: Long) = modified > 0L && now - modified > EVIDENCE_DAYS * DAY_MS
    data class Export(val name: String, val modified: Long, val valid: Boolean)
    /**
     * Exports to remove: everything older than the [EXPORTS_KEPT]th readable one. An unreadable zip never counts towards the
     * kept ones, and one newer than that line is left alone (it might be read later, and it is never the reason to keep less).
     */
    fun exportsToRemove(all: List<Export>, now: Long): List<String> {
        var valid = 0; val out = mutableListOf<String>()
        for (e in all.filter { now - it.modified > FRESH_MS }.sortedByDescending { it.modified }) {
            if (valid >= EXPORTS_KEPT) out.add(e.name) else if (e.valid) valid++
        }
        return out
    }
    /** Once per JST day, only while nothing holds the phone. */
    fun due(lastDone: String?, today: String, busy: Boolean) = !busy && lastDone != today
}

object StorageJanitor {
    private fun sp(c: Context) = c.getSharedPreferences("storage_janitor_v1", Context.MODE_PRIVATE)
    private fun busy() = AutoAccessibilityService.isRunning || CheckinRuntime.activeApp != null

    /** From the hourly worker. A pass cut short (a task started, the time budget) is finished by a later hour. */
    @Synchronized fun daily(c: Context) {
        val today = TokyoDate.of()
        if (!StoragePolicy.due(sp(c).getString("done", null), today, busy())) return
        try {
            val root = c.getExternalFilesDir(null) ?: c.filesDir
            val until = SystemClock.elapsedRealtime() + StoragePolicy.PASS_BUDGET_MS
            fun stop() = busy() || SystemClock.elapsedRealtime() > until
            val now = System.currentTimeMillis()
            val evidence = removeOld(File(root, "evidence"), now, ::stop)
            val faults = removeOld(File(root, "faults_h14"), now, ::stop)
            val legacy = removeOld(File(root, "faults"), now, ::stop)
            val exports = if (stop()) Removed(0, 0L, true) else trimExports(File(root, "exports"), now, ::stop)
            val cut = listOf(evidence, faults, legacy, exports).any { it.cut }
            Logger.i("STORAGE", "evidence removed=${evidence.n} freedMB=${evidence.bytes shr 20} faults removed=${faults.n + legacy.n} freedMB=${(faults.bytes + legacy.bytes) shr 20}" +
                " exports removed=${exports.n} freedMB=${exports.bytes shr 20}" + if (cut) " unfinished" else "")
            if (!cut) sp(c).edit().putString("done", today).apply()
        } catch (e: Exception) { Logger.w("STORAGE", "pass failed: " + e.javaClass.simpleName) }
    }

    private data class Removed(val n: Int, val bytes: Long, val cut: Boolean)

    /** Removes files (and then emptied folders) older than the retention under [dir], never anything outside it. */
    private fun removeOld(dir: File, now: Long, stop: () -> Boolean): Removed {
        if (!dir.isDirectory) return Removed(0, 0L, false)
        val base = dir.canonicalFile
        var n = 0; var bytes = 0L
        // A folder emptied here goes too (its own time just changed with the removal); one found empty only when it is old.
        val emptied = mutableSetOf<File>()
        for (f in base.walkBottomUp()) {
            if (stop()) return Removed(n, bytes, true)
            if (f == base) continue
            if (f.isFile) {
                if (!StoragePolicy.expired(f.lastModified(), now)) continue
                val len = f.length()
                if (f.delete()) { n++; bytes += len; f.parentFile?.let { emptied.add(it) } }
            } else if (f.isDirectory && f.list()?.isEmpty() == true && (f in emptied || StoragePolicy.expired(f.lastModified(), now))) {
                if (f.delete()) f.parentFile?.let { emptied.add(it) }
            }
        }
        return Removed(n, bytes, false)
    }

    private fun trimExports(dir: File, now: Long, stop: () -> Boolean): Removed {
        val files = dir.listFiles { f -> f.isFile && f.name.startsWith("Tuffy_diagnostics_") && f.name.endsWith(".zip") }?.toList() ?: return Removed(0, 0L, false)
        val all = mutableListOf<StoragePolicy.Export>()
        // Newest first: only the files up to the line need reading, the older ones go whatever they hold. A fresh file is
        // neither read nor counted (StoragePolicy.exportsToRemove leaves it out the same way).
        var valid = 0
        for (f in files.sortedByDescending { it.lastModified() }) {
            if (stop()) return Removed(0, 0L, true)
            val modified = f.lastModified()
            val ok = now - modified > StoragePolicy.FRESH_MS && valid < StoragePolicy.EXPORTS_KEPT && readable(f)
            if (ok) valid++
            all.add(StoragePolicy.Export(f.name, modified, ok))
        }
        var n = 0; var bytes = 0L
        for (name in StoragePolicy.exportsToRemove(all, now)) {
            if (stop()) return Removed(n, bytes, true)
            val f = File(dir, name); val len = f.length()
            if (f.parentFile?.canonicalFile == dir.canonicalFile && f.delete()) { n++; bytes += len }
        }
        return Removed(n, bytes, false)
    }

    private fun readable(f: File) = f.length() > 0L && runCatching { ZipFile(f).use { it.size() > 0 } }.getOrDefault(false)
}
