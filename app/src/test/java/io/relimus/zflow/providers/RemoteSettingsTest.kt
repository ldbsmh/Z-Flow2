package io.relimus.zflow.providers

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    /**
     * 预热已热判定：开关与名单两份都非空才停重试；开关关、名单空
     * 都是「热」（用户真实设置），任一冷（null）继续重试。
     */
    @Test fun prewarmWarmRequiresBothCaches() {
        assertTrue(RemoteSettings.notificationWarm(true, setOf("a|0")))
        assertTrue(RemoteSettings.notificationWarm(false, emptySet()))
        assertFalse(RemoteSettings.notificationWarm(null, setOf("a|0")))
        assertFalse(RemoteSettings.notificationWarm(true, null))
        assertFalse(RemoteSettings.notificationWarm(null, null))
    }

    @Test fun coldCacheStaysNullInsteadOfNotInList() {
        assertNull(RemoteSettings.notificationListState(null, "com.tencent.mobileqq", 0))
        assertEquals(
            false,
            RemoteSettings.notificationListState(emptySet(), "com.tencent.mobileqq", 0),
        )
    }
}
