package com.anapocket.auto

/**
 * H14 R4 (redacted logs): one line per log entry, no personal identifiers. Builds on [DiagnosticPrivacy.redact] (bot tokens,
 * token/password/chat id values) and also masks e-mail addresses, phone numbers, card/IMEI-length digit runs and the values
 * of identifier keys (serial, imei, sim id, account, e-mail, phone). Run ids, task ids, dates and millisecond timestamps
 * (13 digits) are kept: they are what attribution and review need.
 */
object LogRedaction {
    // Real 11/29 and 12/1 logs: longest line 8,831 chars (travel diagnostics), 57 over 8,000. The cap only stops runaway
    // lines; it must not cut the diagnostics people review.
    const val MAX_CHARS=65536
    private val email=Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
    private val idValue=Regex("(?i)\\b((?:serial(?:no|_?number)?|imei|meid|iccid|imsi|sim_?id|account(?:_?id)?|e-?mail|phone(?:_?number)?|tel)\\s*[=:]\\s*\"?)[^\\s\",;]+")
    private val intlPhone=Regex("\\+\\d{1,3}[- ]?\\d{1,4}[- ]?\\d{2,4}[- ]?\\d{3,4}(?!\\d)")
    private val jpPhone=Regex("(?<![\\d-])0\\d{1,4}-\\d{1,4}-\\d{3,4}(?![\\d-])|(?<!\\d)0\\d{9,10}(?!\\d)")
    private val longDigits=Regex("(?<!\\d)\\d{15,19}(?!\\d)")
    fun line(value:String):String {
        val one=DiagnosticPrivacy.redact(value).replace(Regex("[\\r\\n\\t]+")," ")
        // Whole numbers first (an identifier key would otherwise take only "+81" and leave the rest of the number).
        val masked=one.replace(email,"[REDACTED_EMAIL]").replace(intlPhone,"[REDACTED_PHONE]").replace(jpPhone,"[REDACTED_PHONE]")
            .replace(longDigits,"[REDACTED_NUMBER]").replace(idValue,"$1[REDACTED]")
        return if(masked.length>MAX_CHARS)masked.take(MAX_CHARS)+"…" else masked
    }
}
