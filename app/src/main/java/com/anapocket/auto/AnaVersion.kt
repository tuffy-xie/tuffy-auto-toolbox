package com.anapocket.auto

import android.content.Context

/**
 * 12/19: ANA updates itself from the store (2.3.9 on 12/17 17:43 stopped the next reservation pass) and nothing in the log
 * said so. One line when the installed ANA differs from the last one seen, at the start of each ANA run. Logging only.
 */
object AnaVersionPolicy {
    fun line(seen: String?, installed: String): String? = if (seen == installed) null else "version $installed was=${seen ?: "unknown"}"
}

object AnaVersion {
    fun note(c: Context) = runCatching {
        val info = c.packageManager.getPackageInfo(StartupPolicy.ANA, 0)
        val installed = info.versionName + "/" + info.longVersionCode
        val sp = c.getSharedPreferences("ana_version_v1", Context.MODE_PRIVATE)
        AnaVersionPolicy.line(sp.getString("seen", null), installed)?.let {
            Logger.i("ANA", it)
            sp.edit().putString("seen", installed).apply()
        }
    }
}
