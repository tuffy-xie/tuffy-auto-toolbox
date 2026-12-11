package com.anapocket.auto

import com.anapocket.auto.LocalNoticeDelivery.Result.*
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class LocalNoticeDeliveryTest {
    private class Surface(
        var permission:Boolean=true,var appEnabled:Boolean=true,var rejectAfterGate:Boolean=false,
    ) {
        var permissionReads=0;var prepared=0;var emitted=0;var next:()->Unit={}
        fun apply(sdk:Int)=LocalNoticeDelivery.attempt(sdk,{permissionReads++;permission},{appEnabled},
            {prepared++;next();"notification"}){payload->
            assertEquals("notification",payload)
            if(sdk>=33&&!permission)PERMISSION_DENIED
            else {
                emitted++
                if(rejectAfterGate)throw SecurityException("permission changed at OS edge")
                REQUEST_ACCEPTED
            }
        }
    }
    @Test fun android32HonorsAppSettingButDoesNotReadAndroid13Permission() {
        val allowed=Surface(permission=false)
        assertEquals(REQUEST_ACCEPTED,allowed.apply(32))
        assertEquals(1,allowed.emitted);assertEquals(0,allowed.permissionReads)
        val disabled=Surface(permission=false,appEnabled=false)
        assertEquals(APP_DISABLED,disabled.apply(32))
        assertEquals(0,disabled.permissionReads);assertEquals(0,disabled.emitted);assertEquals(0,disabled.prepared)
    }
    @Test fun android13NeedsBothPermissionsAndSettingsForOneSubmissionRequest() {
        val granted=Surface()
        assertEquals(REQUEST_ACCEPTED,granted.apply(33))
        assertEquals(1,granted.permissionReads);assertEquals(1,granted.emitted)
        val denied=Surface(permission=false)
        assertEquals(PERMISSION_DENIED,denied.apply(33))
        assertEquals(0,denied.prepared);assertEquals(0,denied.emitted)
        val disabled=Surface(appEnabled=false)
        assertEquals(APP_DISABLED,disabled.apply(34))
        assertEquals(0,disabled.prepared);assertEquals(0,disabled.emitted)
        val changed=Surface()
        changed.next={changed.appEnabled=false}
        assertEquals(APP_DISABLED,changed.apply(34))
        assertEquals(1,changed.prepared);assertEquals(0,changed.emitted)
    }
    @Test fun revokedBeforeTheActualCallOrRejectedByAndroidNeverConfirmsOrRetries() {
        val before=Surface()
        before.next={before.permission=false}
        assertEquals(PERMISSION_DENIED,before.apply(33))
        assertEquals(1,before.prepared);assertEquals(0,before.emitted)
        val platform=Surface(rejectAfterGate=true)
        assertEquals(SECURITY_REJECTED,platform.apply(34))
        assertEquals(1,platform.prepared);assertEquals(1,platform.emitted)
    }
    @Test fun allTenExistingNoticesUseOneCheckedAndroidEdgeAndKeepOtherChannelsSeparate() {
        val source=listOf(File("src/main/java/com/anapocket/auto/Notifier.kt"),
            File("app/src/main/java/com/anapocket/auto/Notifier.kt")).first{it.isFile}.readText()
        val post=source.substringAfter("private fun postLocal(").substringBefore("private fun base(")
        assertEquals(1,source.split(".notify(").size-1)
        assertEquals(11,source.split("postLocal(").size-1) // declaration plus ten original callers
        assertTrue(post.contains("LocalNoticeDelivery.attempt"))
        val late=post.lastIndexOf("ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)")
        assertTrue(late in 0 until post.indexOf("manager.notify(id,notification)"))
        assertTrue(post.indexOf("LocalNoticeDelivery.Result.REQUEST_ACCEPTED",late)>post.indexOf("manager.notify(id,notification)"))
        for(call in listOf("TelegramNotifier.enqueue(ctx,","DailyDigest.evaluate(ctx)",".cancel(ID_SERVICE)"))
            assertTrue(call,source.contains(call))
        assertFalse(source.contains("requestPermissions("))
        assertFalse(source.contains("@SuppressLint"))
    }
}
