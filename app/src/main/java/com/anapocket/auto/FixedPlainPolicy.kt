package com.anapocket.auto

/** An ordinary participant registration, never an ad, coupon, spend, reduced-reward alternative or Boost. */
internal object FixedPlainPolicy{
    data class Before(val date:String,val cardKey:String,val mission:Long,val participation:Long?,val window:Int,
                      val titleMatches:Boolean,val periodMatches:Boolean,val attended:Boolean,val buttonCount:Int,
                      val actionLabel:String,val alternative:Boolean,val offeredSpendOrAd:Boolean)
    fun permits(b:Before)=b.date.isNotBlank()&&b.cardKey.isNotBlank()&&b.mission>0&&b.participation==null&&b.window>=0&&
        b.titleMatches&&b.periodMatches&&!b.attended&&b.buttonCount==1&&b.actionLabel in setOf("参加する","無料で参加する")&&
        !b.alternative&&!b.offeredSpendOrAd
    fun same(a:Before,b:Before)=permits(a)&&a==b
    fun credited(before:Before,mission:Long,participation:Long?,sameCardDay:Boolean,attended:Boolean)=
        permits(before)&&mission==before.mission&&participation!=null&&participation>0&&sameCardDay&&attended
}
