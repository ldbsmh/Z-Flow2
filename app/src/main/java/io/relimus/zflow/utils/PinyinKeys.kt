package io.relimus.zflow.utils

/**
 * 应用列表拼音排序键的纯逻辑。
 *
 * 旧实现存 Map 时用 `label.toString()` 作键、取时用 `label`（CharSequence），
 * 键类型不一致导致查不到值再 `!!` 直接 NPE；且空标签、拼音库返回空串、
 * 小写拉丁首字母都会让侧边栏字母定位失效。这里统一：
 * - 排序键与字母桶都由同一函数派生，存取都用 label 的 String 形式；
 * - 空标签/转换失败归入 "#" 桶，绝不抛异常；
 * - 统一大写，与侧边栏 A-Z 字母表对齐。
 */
object PinyinKeys {

    const val FALLBACK_BUCKET = "#"

    /**
     * 排序键：标签首字符的拼音（大写）。[pinyinOf] 由调用方注入拼音库实现，
     * 以便本逻辑可单测。转换失败或结果为空时退回首字符本身的大写形式；
     * 标签为空返回 "#"。
     */
    fun sortKey(label: CharSequence?, pinyinOf: (Char) -> String?): String {
        val first = label?.firstOrNull() ?: return FALLBACK_BUCKET
        val pinyin = try {
            pinyinOf(first)?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
        val key = pinyin.ifEmpty { first.toString() }.uppercase()
        return key.ifEmpty { FALLBACK_BUCKET }
    }

    /** 侧边栏字母桶：排序键首字符，A-Z 之外一律 "#"（侧边栏没有对应字母时定位不到，不误跳）。 */
    fun bucket(label: CharSequence?, pinyinOf: (Char) -> String?): String {
        val first = sortKey(label, pinyinOf).firstOrNull() ?: return FALLBACK_BUCKET
        return if (first in 'A'..'Z') first.toString() else FALLBACK_BUCKET
    }

    /** Map 存取统一用的键：标签的 String 形式，null 归一为空串。 */
    fun mapKey(label: CharSequence?): String = label?.toString().orEmpty()
}
