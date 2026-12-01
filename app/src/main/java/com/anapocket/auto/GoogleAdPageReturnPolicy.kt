package com.anapocket.auto

/**
 * H14 R4f (12/02 00:05 login ad after its Play store sheet was closed; 01:20 travel boost after a Fyber end card):
 * Google's own page com.google.android.gms/.octarine.ui.OctarineActivity came to the front. No step knew it, so each one
 * waited out its own timeout (300 s, 95 s) and the run ended BLOCKED.
 *
 * Within a live ad flow, when that page follows an ad or store surface seen at most 20 s before and has stood for 2 s,
 * one Back is sent; at most two per flow. Nothing else is touched and no reward is inferred from it.
 */
class GoogleAdPageReturnPolicy {
    private var lastAd:Long?=null
    private var pageSince:Long?=null
    var backs=0
        private set
    fun shouldBack(now:Long,adOrStore:Boolean,googlePage:Boolean,live:Boolean):Boolean {
        if(!live){lastAd=null;pageSince=null;return false}
        if(adOrStore){lastAd=now;pageSince=null;return false}
        if(!googlePage){pageSince=null;return false}
        if(backs>=MAX_BACKS)return false
        if(pageSince==null){
            val last=lastAd?:return false
            if(now-last !in 0L..AD_WINDOW_MS)return false
            pageSince=now
        }
        if(now-pageSince!!<DWELL_MS)return false
        // A second page of the same Google flow may follow the first Back; it is measured from this Back.
        backs++;pageSince=null;lastAd=now
        return true
    }
    companion object{
        const val PKG="com.google.android.gms"
        const val ACTIVITY="com.google.android.gms.octarine.ui.OctarineActivity"
        const val MAX_BACKS=2
        const val AD_WINDOW_MS=20_000L
        const val DWELL_MS=2_000L
        fun page(pkg:String?,activity:String?)=pkg==PKG&&activity==ACTIVITY
    }
}
