package com.anapocket.auto
import kotlinx.coroutines.CancellationException
internal object FixedPlainAuditIsolation{
    suspend fun optional(overlay:suspend()->Unit,normalSurface:()->Boolean,log:(String)->Unit){
        try{overlay()}catch(e:CancellationException){throw e}catch(e:Exception){
            if(!normalSurface()){log("original_surface_unverified");throw IllegalStateException("fixed_plain_audit_surface_changed",e)}
            log("optional_review_unavailable_original_audit_continues")
        }
    }
}
