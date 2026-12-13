package com.anapocket.auto

/** Observed early-close warning pauses playback; Continue resumes this same ad, never a new one. */
object MBridgePlaybackPolicy {
    // 11/21 #19 showed the same countdown in Chinese: "29s后即可获得奖励".
    private val countdowns=listOf(Regex("^(\\d{1,3})s left to be rewarded$"),Regex("^(\\d{1,3})s后即可获得奖励$"))
    fun remaining(labels:List<String>):Int?=labels.mapNotNull{l->
        countdowns.firstNotNullOfOrNull{it.matchEntire(l.trim())}?.groupValues?.get(1)?.toIntOrNull()
    }.maxOrNull()
    fun warning(labels:List<String>)=labels.contains("Confirm to close?")&&
        labels.contains("You will not be rewarded after closing the window")&&labels.contains("Close it")&&labels.contains("Continue")
    fun mustWait(labels:List<String>)=warning(labels)||(remaining(labels)?:0)>0
    fun mayContinue(labels:List<String>,requests:Int)=warning(labels)&&requests in 0..1
    /**
     * 11/21 02:30: the warning's Continue is an android.widget.Button
     * (mbridge_video_common_alertview_cancel_button, 390,916-600,972); a TextView-only match never found it and the
     * dialog stayed up through two retries. Close it (the confirm_button) is never accepted.
     */
    fun continueControl(id:String?,nodeClass:String,label:String,clickable:Boolean)=clickable&&label.trim()=="Continue"&&
        nodeClass in setOf("android.widget.Button","android.widget.TextView")&&
        (id==null||id.substringAfterLast('/')=="mbridge_video_common_alertview_cancel_button")
    internal val warningRoles=linkedMapOf("titleview" to "Confirm to close?",
        "contentview" to "You will not be rewarded after closing the window",
        "confirm_button" to "Close it","cancel_button" to "Continue")
    internal fun potentialNativeWarning(pkg:String?,activity:String,ids:Set<String>,labels:List<String>):Boolean =
        pkg==StartupPolicy.ANA&&(warningRoles.keys.any{"$pkg:id/mbridge_video_common_alertview_"+it in ids}||
            activity==REWARDED_PLAYER&&warningRoles.values.take(2).any{it in labels})
    internal fun exactWarningControl(pkg:String?,activity:String,labels:List<String>,id:String?,nodeClass:String,
        label:String,enabled:Boolean,clickable:Boolean,actionClick:Boolean):Boolean =
        pkg==StartupPolicy.ANA&&activity==REWARDED_PLAYER&&warning(labels)&&
            listOf("Confirm to close?","You will not be rewarded after closing the window","Close it","Continue")
                .all{token->labels.count{it==token}==1}&&
            id=="$pkg:id/mbridge_video_common_alertview_cancel_button"&&nodeClass=="android.widget.Button"&&
            continueControl(id,nodeClass,label,clickable)&&enabled&&actionClick
    fun playableControl(id:String?,nodeClass:String,clickable:Boolean,left:Int,top:Int,width:Int,height:Int,
        screenWidth:Int,screenHeight:Int,density:Float,labels:List<String>):Boolean =
        id in setOf("m-playable-skip","m-playable-close")&&nodeClass=="android.widget.TextView"&&clickable&&
            !mustWait(labels)&&density>0&&width/density in 12f..64f&&height/density in 12f..64f&&
            left>=screenWidth*.6&&top>=0&&top<screenHeight*.2&&left+width<=screenWidth&&top+height<=screenHeight

    internal const val REWARDED_PLAYER="com.mbridge.msdk.reward.player.MBRewardVideoActivity"
    internal const val WEB_CLOSE_ID="close"

    /** Host markers cover a temporarily stale event class, without granting dispatch authority. */
    internal fun ownsBareWebSubtype(pkg:String?,activity:String,ids:Set<String>):Boolean =
        pkg==StartupPolicy.ANA&&WEB_CLOSE_ID in ids&&
            (activity==REWARDED_PLAYER||
                ids.containsAll(setOf("$pkg:id/mbridge_reward_root_container","$pkg:id/mbridge_windwv_content_rl")))

    internal val WEB_TEMPLATE_IDS=setOf("privacyIcon","btnFeedback","portraitV","portraitVInfoWrap","adLogo")
    internal data class WebEndCardHeader<T:Any>(val info:T,val templateIds:Set<String>,val document:T)
    /** Finds the same embedded provider document and its header, not an arbitrary sibling WebView. */
    internal fun <T:Any> protectedWebScope(close:T,visible:List<T>,pkg:String,parent:(T)->T?,id:(T)->String?,
        klass:(T)->String,sameOwner:(T)->Boolean):WebEndCardHeader<T>? {
        if(id(close)!=WEB_CLOSE_ID||!sameOwner(close)||visible.count{id(it)==WEB_CLOSE_ID}!=1)return null
        val header=parent(close)?:return null
        val hostId="$pkg:id/mbridge_windwv_content_rl"
        val templateId="$pkg:id/mbridge_video_templete_container"
        val rewardId="$pkg:id/mbridge_reward_root_container"
        val web="android.webkit.WebView"
        var cursor:T?=header
        var firstWeb:T?=null
        var innerViews=0
        var host=false
        var template=false
        var sdkRoot=false
        repeat(16){
            val n=cursor?:return@repeat
            if(!sameOwner(n))return null
            when(id(n)){
                hostId->host=true
                templateId->if(host)template=true
                rewardId->if(host&&template)sdkRoot=true
            }
            if(!host&&klass(n)==web){if(firstWeb==null)firstWeb=n;innerViews++}
            cursor=parent(n)
        }
        val document=firstWeb?:return null
        if(!sdkRoot||innerViews!=2)return null
        fun sameDocument(n:T):Boolean {
            var ancestor=parent(n)
            repeat(12){
                val p=ancestor?:return false
                if(!sameOwner(p))return false
                if(klass(p)==web)return p==document
                ancestor=parent(p)
            }
            return false
        }
        val markers=visible.filter{id(it) in WEB_TEMPLATE_IDS&&sameOwner(it)&&sameDocument(it)}
        val markerIds=markers.mapNotNull(id).toSet()
        if(!markerIds.containsAll(WEB_TEMPLATE_IDS))return null
        val info=markers.singleOrNull{id(it)=="privacyIcon"&&parent(it)==header}?:return null
        return WebEndCardHeader(info,markerIds,document)
    }

    internal data class WebControlBox(val left:Int,val top:Int,val width:Int,val height:Int)
    internal enum class StallSurface { DIFFERENT, UNVERIFIED, VERIFIED_WEB_END_CARD }
    internal fun stallSurface(ownsWebSubtype:Boolean,certifiedDocument:Boolean)=when{
        !ownsWebSubtype->StallSurface.DIFFERENT
        certifiedDocument->StallSurface.VERIFIED_WEB_END_CARD
        else->StallSurface.UNVERIFIED
    }
    /** Unlike an opaque legacy playable, a known static end card must not hide a changing banner or countdown. */
    internal fun endCardMovement(old:IntArray,current:IntArray):Boolean =
        old.size!=256||current.size!=256||old.indices.count{i->
            val a=old[i];val b=current[i]
            kotlin.math.abs((a shr 16 and 255)-(b shr 16 and 255))>=18||
                kotlin.math.abs((a shr 8 and 255)-(b shr 8 and 255))>=18||
                kotlin.math.abs((a and 255)-(b and 255))>=18
        }>=2
    /** Identification only: the actual SDK header has equally sized opposite controls on one row. */
    internal fun protectedWebHeader(close:WebControlBox,info:WebControlBox,windowWidth:Int,windowHeight:Int,density:Float,
        sameHeader:Boolean):Boolean {
        if(!sameHeader||windowWidth<=0||windowHeight<=0||density<=0f)return false
        fun size(b:WebControlBox)=b.width/density in 12f..64f&&b.height/density in 12f..64f&&
            b.left>=0&&b.top>=0&&b.left+b.width<=windowWidth&&b.top+b.height<=windowHeight*.2
        return size(close)&&size(info)&&close.left>=windowWidth*.75&&info.left+info.width<=windowWidth*.25&&
            kotlin.math.abs(close.top-info.top)<=4*density&&kotlin.math.abs(close.width-info.width)<=4*density&&
            kotlin.math.abs(close.height-info.height)<=4*density
    }

    /** The specific SDK template observed with its own X, never a page CTA or a generic web close. */
    internal fun protectedWebEndCard(activity:String,sameSdkWindow:Boolean,templateIds:Set<String>,labels:List<String>,
        id:String?,nodeClass:String,label:String,enabled:Boolean,clickable:Boolean,actionClick:Boolean,
        attestedHeader:Boolean):Boolean =
        activity==REWARDED_PLAYER&&sameSdkWindow&&attestedHeader&&
            templateIds.containsAll(WEB_TEMPLATE_IDS)&&
            !mustWait(labels)&&labels.none{it.trim() in setOf("Confirm to close?","You will not be rewarded after closing the window","Close it","Continue")}&&
            !AdSignals.error(labels)&&!AdSignals.limit(labels)&&id==WEB_CLOSE_ID&&
            nodeClass=="android.widget.TextView"&&label.isBlank()&&enabled&&clickable&&actionClick

    internal enum class CommonClose { NOT_THIS_TYPE, REFUSED, UNCERTAIN, SENT }

    /** Consumed only at the real synchronous input edge, including an uncertain platform result. */
    internal class EndCardAction {
        var entered=false
            private set
        fun enter(live:()->Boolean):Boolean {
            if(entered||!live())return false
            entered=true
            return true
        }
        fun dispatch(ownsSubtype:Boolean,admitted:()->Boolean,stillExact:()->Boolean,
            semantic:(()->Boolean)->Boolean):CommonClose {
            if(!ownsSubtype)return CommonClose.NOT_THIS_TYPE
            if(entered||!admitted())return CommonClose.REFUSED
            val sent=semantic{enter(stillExact)}
            if(!entered)return CommonClose.REFUSED
            return if(sent)CommonClose.SENT else CommonClose.UNCERTAIN
        }
        // As in First.dispatch, both the SDK and the watch are consumed only after the final UI fence.
        fun dispatchProtected(admitted:()->Boolean,exact:()->Boolean,onEntered:()->Unit,
                              semantic:(()->Boolean,(()->Boolean,()->Boolean)->Boolean)->Boolean):CommonClose =
            dispatch(true,admitted,{true}){enter->
                semantic(exact){allowed,emit->
                    if(!allowed()||!enter())false else {onEntered();emit()}
                }
            }
    }

    /** The native reward end card: only it carries the "猜你喜欢" more-offer row under the store button. */
    fun nativeEndCard(ids:Set<String>)=ids.any{it.endsWith(":id/mbridge_reward_end_card_more_offer_rl")}
    /**
     * 11/23 01:07, 01:26 and 01:44: the native end card's X is an id-less, unlabelled ImageView in the top bar
     * (650,40-700,90), opposite the "!" feedback icon (20,40-70,90). Over a bright blurred backdrop the white-pixel cross
     * test saw the backdrop as part of the icon, so the X was never found and three Boost ads ran to the 300 s cap; the
     * last of them left 汽车 15km at Boost 3. Only the top-right one of these small corner icons is the close, and only
     * on the end card, where no countdown or warning is showing.
     */
    fun endCardCornerClose(ids:Set<String>,id:String?,nodeClass:String,clickable:Boolean,label:String,childCount:Int,
        left:Int,top:Int,width:Int,height:Int,screenWidth:Int,screenHeight:Int,density:Float,labels:List<String>):Boolean =
        nativeEndCard(ids)&&!mustWait(labels)&&id==null&&nodeClass=="android.widget.ImageView"&&clickable&&label.isBlank()&&
            childCount==0&&density>0&&width/density in 16f..48f&&height/density in 16f..48f&&
            width.toFloat()/height in .8f..1.25f&&left>=screenWidth*.75&&left+width<=screenWidth&&top>=0&&top<screenHeight*.1
}
