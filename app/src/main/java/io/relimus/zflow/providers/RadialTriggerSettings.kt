package io.relimus.zflow.providers

import android.content.Context
import android.content.SharedPreferences
import io.relimus.zflow.app.ZFlow
import io.relimus.zflow.gesture.radial.RadialTriggerArea

/**
 * 轮盘触发区域。
 *
 * 早期版本是「底角热区 + 高度百分比」：热区在水平方向永远是「贴边 22% 屏宽」，
 * 用户没法把触发位置挪到手指真正舒服的地方，也看不见自己设了什么。
 * 现在改成一块**可摆放的矩形**：中心点（横/纵）+ 宽 + 高，全部按屏幕百分比表示，
 * 再加一个「镜像到另一侧」开关 —— 打开就是左右两个角同时可用。
 *
 * 为什么用百分比而不是 dp：
 * 触发区是「手指够得着的位置」，它跟屏幕尺寸强相关而不是跟密度相关；
 * 百分比在 6.1" 和 6.8" 上都能落在同一个相对位置，dp 会让小屏上的区偏大。
 *
 * 这个文件里的几何全部是纯函数（不碰 Canvas / 屏幕），因此可以直接在 JVM 单测里
 * 覆盖「命中区随设置移动」「镜像区左右对称」「圆心与触发区同步上移」这些行为。
 */
object RadialTriggerSettings {

    const val KEY_CENTER_X = "radial_trigger_area_x"
    const val KEY_CENTER_Y = "radial_trigger_area_y"
    const val KEY_WIDTH = "radial_trigger_area_width"
    const val KEY_HEIGHT = "radial_trigger_area_height"
    const val KEY_MIRROR = "radial_trigger_area_mirror"

    /**
     * 「旧默认值迁移已完成」标记。
     *
     * 迁移必须只做一次：否则用户把滑杆拖到 9（横向滑杆的合法值），
     * 下一次 [read] 又会把他当成老用户迁到 91，表现为滑杆自己弹回去。
     */
    private const val KEY_CENTER_X_MIGRATED = "radial_trigger_area_x_migrated"

    /**
     * 默认落在**右下角**：右手单手握持时拇指的自然落点。
     *
     * 镜像打开后左下角同样可用，所以左手用户不需要改任何设置。
     */
    val DEFAULT_CENTER_X: Int get() = RadialTriggerArea.DEFAULT_CENTER_X

    /**
     * 旧版本的默认值（左下角）。
     *
     * 老用户机器上已经存了 9，仅改 [DEFAULT_CENTER_X] 对他们不生效，
     * 因此 [read] 会把「还停在旧默认值」的配置迁移到新默认值，并写下
     * [KEY_CENTER_X_MIGRATED] 标记 —— 迁移只发生一次，之后 9 就是普通值，
     * 用户手动拖回左边也不会再被搬走。
     */
    val LEGACY_DEFAULT_CENTER_X: Int get() = RadialTriggerArea.LEGACY_DEFAULT_CENTER_X

    val DEFAULT_CENTER_Y: Int get() = RadialTriggerArea.DEFAULT_CENTER_Y
    val DEFAULT_WIDTH: Int get() = RadialTriggerArea.DEFAULT_WIDTH
    val DEFAULT_HEIGHT: Int get() = RadialTriggerArea.DEFAULT_HEIGHT

    val MIN_CENTER_X: Int get() = RadialTriggerArea.MIN_CENTER_X
    val MAX_CENTER_X: Int get() = RadialTriggerArea.MAX_CENTER_X

    /**
     * 纵向位置只允许在下半屏。
     *
     * 扇形是从圆心朝**上**张开的，圆心以上必须留得下三层轮盘（约 330dp）。
     * 允许把触发区摆到屏幕上半部分，等于允许配出一个「按下去什么都没」的区域，
     * 这种「能配但没用」的选项比不给更糟。
     */
    val MIN_CENTER_Y: Int get() = RadialTriggerArea.MIN_CENTER_Y
    val MAX_CENTER_Y: Int get() = RadialTriggerArea.MAX_CENTER_Y

    /** 宽度下限 6%：再窄就只有二十来像素，滑进去的概率太低。 */
    val MIN_WIDTH: Int get() = RadialTriggerArea.MIN_WIDTH
    val MAX_WIDTH: Int get() = RadialTriggerArea.MAX_WIDTH
    val MIN_HEIGHT: Int get() = RadialTriggerArea.MIN_HEIGHT
    val MAX_HEIGHT: Int get() = RadialTriggerArea.MAX_HEIGHT

    /** 默认镜像：开箱即用是「两个底角都能起手」。 */
    val DEFAULT_MIRROR: Boolean get() = RadialTriggerArea.DEFAULT_MIRROR

    // 值类型定义在 gesture-core（io.relimus.zflow.gesture.radial.RadialTriggerArea），
    // 这里只保留 SharedPreferences 读写。类型别名让 app 内原有调用点保持原样。
    typealias Area = RadialTriggerArea.Area
    typealias Hit = RadialTriggerArea.Hit
    typealias Config = RadialTriggerArea.Config

    /** 进程内读取（App 进程用）。被 hook 的进程请走 [RemoteSettings]。 */
    fun read(context: Context): Config {
        val prefs = context.getSharedPreferences(ZFlow.APP_SETTINGS_NAME, Context.MODE_PRIVATE)
        return Config(
            centerXPercent = migrateCenterX(prefs),
            centerYPercent = prefs.getInt(KEY_CENTER_Y, DEFAULT_CENTER_Y),
            widthPercent = prefs.getInt(KEY_WIDTH, DEFAULT_WIDTH),
            heightPercent = prefs.getInt(KEY_HEIGHT, DEFAULT_HEIGHT),
            mirror = prefs.getBoolean(KEY_MIRROR, DEFAULT_MIRROR),
        ).sanitized()
    }

    /**
     * 把「还停在旧默认值」的横向位置搬到新默认值，只做一次。
     *
     * 迁移顺带回写：下次 [read] 直接拿存下来的值，不再走推断，
     * 于是横向滑杆上的 9 从此是一个可以正常使用的值。
     */
    private fun migrateCenterX(prefs: SharedPreferences): Int {
        val stored = prefs.getInt(KEY_CENTER_X, DEFAULT_CENTER_X)
        if (prefs.getBoolean(KEY_CENTER_X_MIGRATED, false)) return stored
        val migrated = if (stored == LEGACY_DEFAULT_CENTER_X) DEFAULT_CENTER_X else stored
        val editor = prefs.edit()
            .putBoolean(KEY_CENTER_X_MIGRATED, true)
            .putInt(KEY_CENTER_X, migrated)
        editor.apply()
        return migrated
    }

    fun write(context: Context, config: Config) {
        val safe = config.sanitized()
        context.getSharedPreferences(ZFlow.APP_SETTINGS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_CENTER_X, safe.centerXPercent)
            // 用户显式写过的值就是「迁移已完成」：跳过旧默认值推断。
            .putBoolean(KEY_CENTER_X_MIGRATED, true)
            .putInt(KEY_CENTER_Y, safe.centerYPercent)
            .putInt(KEY_WIDTH, safe.widthPercent)
            .putInt(KEY_HEIGHT, safe.heightPercent)
            .putBoolean(KEY_MIRROR, safe.mirror)
            .apply()
    }
}
