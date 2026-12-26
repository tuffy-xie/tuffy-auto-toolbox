package com.anapocket.auto

/**
 * The check-in rules hold distances measured on one phone (720 px wide, 320 dpi, so 2 px per dp). Every other screen is read
 * and tapped through this scale: screenshots and control bounds come in as if taken at 2 px per dp, taps go out in real
 * pixels. The idea is AutoJs' setScreenMetrics (one design screen, scaled at the edge); density is used instead of width so
 * a tablet or a changed display size stays right. At 320 dpi nothing is scaled at all.
 */
class ScreenScale(density:Float) {
    val factor:Double=if(density<=0f||kotlin.math.abs(density/DESIGN_DENSITY-1)<.01)1.0 else density/DESIGN_DENSITY
    val identity get()=factor==1.0
    fun design(real:Int):Int=if(identity)real else Math.round(real/factor).toInt()
    fun real(design:Int):Int=if(identity)design else Math.round(design*factor).toInt()
    fun design(l:CheckinLine):CheckinLine=if(identity)l else l.copy(left=design(l.left),top=design(l.top),right=design(l.right),bottom=design(l.bottom))
    companion object{const val DESIGN_DENSITY=2.0}
}