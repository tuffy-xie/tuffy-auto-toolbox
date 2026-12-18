package com.anapocket.auto

/**
 * Google's own page com.google.android.gms/.octarine.ui.OctarineActivity, which an ad can bring to the front.
 * Inside ad flows [AdLeftAnaPolicy] brings ANA back; the startup flow still recognises this page by name.
 */
object GoogleAdPageReturnPolicy {
    const val PKG="com.google.android.gms"
    const val ACTIVITY="com.google.android.gms.octarine.ui.OctarineActivity"
    const val MAX_BACKS=2
    fun page(pkg:String?,activity:String?)=pkg==PKG&&activity==ACTIVITY
}
