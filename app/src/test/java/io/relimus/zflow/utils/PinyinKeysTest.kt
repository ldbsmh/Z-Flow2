package io.relimus.zflow.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class PinyinKeysTest {

    // 模拟拼音库：汉字给拼音，其余原样返回（与 TinyPinyin 行为一致）。
    private val pinyinOf: (Char) -> String? = { c ->
        when (c) {
            '微' -> "WEI"
            '支' -> "ZHI"
            else -> c.toString()
        }
    }

    @Test
    fun sortKeyUsesPinyinUppercase() {
        assertEquals("WEI", PinyinKeys.sortKey("微信", pinyinOf))
        assertEquals("ZHI", PinyinKeys.sortKey("支付宝", pinyinOf))
    }

    @Test
    fun lowercaseLatinLabelIsUppercasedForSidebar() {
        assertEquals("A", PinyinKeys.sortKey("apple", pinyinOf))
        assertEquals("A", PinyinKeys.bucket("apple", pinyinOf))
    }

    @Test
    fun emptyOrNullLabelFallsBackToHash() {
        assertEquals("#", PinyinKeys.sortKey("", pinyinOf))
        assertEquals("#", PinyinKeys.sortKey(null, pinyinOf))
        assertEquals("#", PinyinKeys.bucket("", pinyinOf))
        assertEquals("#", PinyinKeys.bucket(null, pinyinOf))
    }

    @Test
    fun nonLetterAndBrokenPinyinDoNotCrash() {
        assertEquals("#", PinyinKeys.bucket("12306", pinyinOf))
        // 拼音库返回空串/null/抛异常时退回首字符，不越界不崩。
        assertEquals("微", PinyinKeys.sortKey("微信") { "" })
        assertEquals("微", PinyinKeys.sortKey("微信") { null })
        assertEquals("微", PinyinKeys.sortKey("微信") { throw RuntimeException("boom") })
    }

    @Test
    fun mapKeyIsUnifiedStringForm() {
        // 存取必须同键：CharSequence 标签与它的 String 形式得到同一个键。
        val label: CharSequence = StringBuilder("微信")
        assertEquals(PinyinKeys.mapKey("微信"), PinyinKeys.mapKey(label))
        assertEquals("", PinyinKeys.mapKey(null))
    }
}
