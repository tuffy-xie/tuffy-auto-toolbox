package com.anapocket.auto

/** Actual CAR40 failure: bottom HTML close_button_svg overlapped the Unity Privacy button. */
object UnityClosePolicy {
    const val ACTIVITY="com.unity3d.ads.adplayer.FullScreenWebViewDisplay"
    const val MAX_STORE_SKIPS=2
    const val STORE_SKIP_AFTER_MS=30_000L
    fun storeSkipDue(shownAloneMs:Long)=shownAloneMs>=STORE_SKIP_AFTER_MS
    /**
     * 11/14 01:31 CAR 5km join: a Unity playable (Cat Sudoku) showed only a top-left Button 「打开商店」 and bottom Privacy, no
     * close, and every retry timed out. The user observed that pressing 「打开商店」 makes the close appear; the Play sheet it
     * opens is closed by the existing sheet path. Only used when no close was found, at most MAX_STORE_SKIPS per ad.
     */
    fun storeSkip(activity:String?,nodeClass:String,label:String,clickable:Boolean,left:Int,top:Int,width:Int,height:Int,
        screenWidth:Int,screenHeight:Int,skipsSoFar:Int):Boolean =
        activity==ACTIVITY&&skipsSoFar<MAX_STORE_SKIPS&&clickable&&nodeClass=="android.widget.Button"&&
            label.trim() in setOf("打开商店","Open Store","ストアを開く")&&width>0&&height>0&&
            left>=0&&left+width<=screenWidth*.40&&top>=0&&top+height<=screenHeight*.15
    /** Verified Unity playable frame, same right control on Mahjong and Bingo. One advance per attempt. */
    fun rightPlayableStore(activity:String?, nodeClass:String, label:String, clickable:Boolean, frameVerified:Boolean,
                            left:Int, top:Int, width:Int, height:Int, screenWidth:Int, screenHeight:Int,
                            skipsSoFar:Int):Boolean =
        activity==ACTIVITY && skipsSoFar==0 && frameVerified && clickable &&
            nodeClass=="android.widget.Button" && label=="打开商店" && screenWidth>0 && screenHeight>0 &&
            left>=screenWidth*.65 && left+width<=screenWidth && width.toDouble() in (screenWidth*.15)..(screenWidth*.26) &&
            top>=0 && top+height<=screenHeight*.15 && height.toDouble() in (screenHeight*.02)..(screenHeight*.055)

    fun rightPlayableEndCross(width:Int,height:Int,pixels:IntArray):Boolean =
        AdCloseIcon.isWhiteCross(width,height,pixels,lightFloor=190)

    /**
     * 11/17 00:22/00:45/02:31 joins: a Unity video with a top-right Button 「Skip 打开商店」, Privacy and a bottom ProgressBar
     * was still playing at 95 s; the same format ended by itself at ~63 s on other attempts (Play sheet, then end card close).
     * Seeing it only extends observation of the same attempt (300 s absolute cap). The Skip control is never tapped.
     */
    fun skipStoreVideo(activity:String?,labels:List<String>):Boolean = activity==ACTIVITY &&
        labels.any{it.trim()=="Privacy"} && labels.any{l->val t=l.trim()
            t.startsWith("Skip ")&&t.removePrefix("Skip ").trim() in setOf("打开商店","Open Store","ストアを開く")}
    fun privacyOverlay(labels:List<String>) = labels.contains("button:privacy-back") &&
        labels.any{it=="button:privacy-request-data"||it=="button:privacy-report-ad"}
    fun endControl(left:Int,top:Int,width:Int,height:Int,screenWidth:Int,screenHeight:Int,density:Float):Boolean =
        density>0 && width/density in 12f..64f && height/density in 12f..64f &&
            left>=screenWidth*.60 && top>=0 && top<screenHeight*.30 && left+width<=screenWidth && top+height<=screenHeight

    /** Observed Unity HTML end card has an explicit top-left Close button, separate from bottom Privacy. */
    fun labelledEndControl(label:String, nodeClass:String, clickable:Boolean, labels:List<String>,
        left:Int,top:Int,width:Int,height:Int,screenWidth:Int,screenHeight:Int,density:Float):Boolean =
        label=="Close" && nodeClass=="android.widget.Button" && clickable && AdSignals.unityEndCard(labels) &&
            density>0 && width/density in 12f..64f && height/density in 12f..64f &&
            left>=0 && left<screenWidth*.25 && top>=0 && top<screenHeight*.20 &&
            left+width<=screenWidth && top+height<=screenHeight
}
