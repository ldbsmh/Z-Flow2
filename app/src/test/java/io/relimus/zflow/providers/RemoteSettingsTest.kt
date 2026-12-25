package io.relimus.zflow.providers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 通知白名单按 (包名,userId) 区分：勾主 QQ 不接管分身 QQ，反之亦然。 */
class RemoteSettingsTest {

    @Test fun whitelistKeysDistinguishCloneUsers() {
        val keys = setOf("com.tencent.mobileqq|0", "com.example.chat|999")
        assertEquals(true, RemoteSettings.notificationListState(keys, "com.tencent.mobileqq", 0))
        assertEquals(false, RemoteSettings.notificationListState(keys, "com.tencent.mobileqq", 999))
        assertEquals(true, RemoteSettings.notificationListState(keys, "com.example.chat", 999))
        assertEquals(false, RemoteSettings.notificationListState(keys, "com.example.chat", 0))
        assertEquals(false, RemoteSettings.notificationListState(keys, "com.other", 0))
    }

    @Test fun coldCacheStaysNullInsteadOfNotInList() {
        assertNull(RemoteSettings.notificationListState(null, "com.tencent.mobileqq", 0))
        assertEquals(
            false,
            RemoteSettings.notificationListState(emptySet(), "com.tencent.mobileqq", 0),
        )
    }
}
