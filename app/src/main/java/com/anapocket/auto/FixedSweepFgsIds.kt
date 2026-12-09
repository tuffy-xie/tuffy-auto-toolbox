package com.anapocket.auto

/** Android stopSelfResult takes the latest delivered id, even for an ignored duplicate/late intent. */
internal class FixedSweepFgsIds{
    enum class Act{PUBLISH,KEEP,IGNORE_AND_STOP}
    var owner:String?=null;private set
    private var latest=0
    fun command(id:Int,run:String,expected:String?,live:Boolean,isStop:Boolean):Act{
        latest=id
        if(isStop||run.isEmpty()||run!=expected||!live)return if(owner==null)Act.IGNORE_AND_STOP else Act.KEEP
        if(owner==run)return Act.KEEP
        owner=run;return Act.PUBLISH
    }
    fun release(run:String):Int?{
        if(owner!=run)return null
        owner=null;return latest
    }
}
