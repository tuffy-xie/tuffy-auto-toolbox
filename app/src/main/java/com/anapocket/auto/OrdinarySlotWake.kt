package com.anapocket.auto

/** An eligible original slot may ask Android for one ordinary wake. This NEVER verifies the recovered application. */
internal object OrdinarySlotWake{
    enum class Why { OK,NO_OWNER,BUSY,SCREEN_ALREADY_ON,CREDENTIAL_OR_SIM,PROFILE_LOCKED }
    data class Facts(val owner:Boolean,val busy:Boolean,val screenOn:Boolean,val credentials:Boolean,val userUnlocked:Boolean,val managed:Boolean)
    fun admit(f:Facts):Why=when{
        !f.owner->Why.NO_OWNER
        f.busy->Why.BUSY
        f.credentials->Why.CREDENTIAL_OR_SIM
        !f.userUnlocked||f.managed->Why.PROFILE_LOCKED
        f.screenOn->Why.SCREEN_ALREADY_ON
        else->Why.OK
    }
}
