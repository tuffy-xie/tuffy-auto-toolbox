package com.anapocket.auto

/** Strict common native X roles. A same caption, visual cross, web CTA or SDK brand alone is not a role. */
internal object NativeOwnedAdClose {
    enum class Family { MBRIDGE, FYBER }
    private const val PREFIX=StartupPolicy.ANA+":id/"
    private val mbridge=setOf("mbridge_full_iv_close","mbridge_full_rl_close","mbridge_interstitial_iv_close",
        "mbridge_iv_close","mbridge_iv_vastclose","mbridge_order_view_iv_close","mbridge_vec_iv_close","mbridge_windwv_close")
    fun role(id:String?):Family?=when{
        id==PREFIX+"ia_clickable_close_button"->Family.FYBER
        id?.startsWith(PREFIX)==true&&id.removePrefix(PREFIX) in mbridge->Family.MBRIDGE
        else->null
    }
    internal fun <T:Any> unique(nodes:List<T>,id:(T)->String?):Pair<Family,T>? {
        val n=nodes.singleOrNull{role(id(it))!=null}?:return null
        return checkNotNull(role(id(n))) to n
    }
    fun eligible(f:Family,activity:String,owned:Boolean,label:String,clickable:Boolean,realAction:Boolean,
        bounds:Boolean,nesting:Boolean,warning:Boolean):Boolean =
        owned&&!warning&&label.isBlank()&&clickable&&realAction&&bounds&&nesting&&when(f){
            Family.MBRIDGE->AdSdkWindows.contains(activity)&&activity.startsWith("com.mbridge.msdk.")
            Family.FYBER->activity=="com.fyber.inneractive.sdk.activities.InneractiveFullscreenAdActivity"
        }
}
