package io.relimus.zflow.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 白名单序列化的纯函数测试：SharedPreferences 里存的是按行拼接的 packageName|userId，
 * 解析必须容忍空串 / 空行 / 重复项 / 首尾空白。
 */
class TrustedCallersTest {

    @Test
    fun parseNullReturnsEmpty() {
        assertTrue(TrustedCallers.parse(null).isEmpty())
    }

    @Test
    fun parseBlankReturnsEmpty() {
        assertTrue(TrustedCallers.parse("").isEmpty())
        assertTrue(TrustedCallers.parse(" \n \n").isEmpty())
    }

    @Test
    fun parseTrimsAndSkipsBlankLines() {
        assertEquals(
            setOf("io.github.lumiagg.gestureevo|0", "com.example.tool|0"),
            TrustedCallers.parse(" io.github.lumiagg.gestureevo \n\ncom.example.tool\n")
        )
    }

    @Test
    fun serializeRoundTripsThroughParse() {
        val entries = listOf("com.example.tool|0", "io.github.lumiagg.gestureevo|10")
        assertEquals(entries.toSet(), TrustedCallers.parse(TrustedCallers.serialize(entries)))
    }

    @Test
    fun serializeDedupesAndDropsBlankEntries() {
        assertEquals(
            "com.example.tool|0\ncom.other|0",
            TrustedCallers.serialize(listOf(" com.example.tool ", "", "com.other", "com.example.tool"))
        )
    }

    @Test
    fun legacyPackageOnlyEntriesMigrateToUserZero() {
        assertEquals(
            setOf("com.example.tool|0", "com.other|10"),
            TrustedCallers.parse("com.example.tool\ncom.other|10")
        )
    }

    @Test
    fun malformedUserIdFallsBackToUserZero() {
        assertEquals(setOf("com.example.tool|0"), TrustedCallers.parse("com.example.tool|abc"))
        assertEquals(setOf("com.example.tool|0"), TrustedCallers.parse("com.example.tool|-1"))
    }
}
