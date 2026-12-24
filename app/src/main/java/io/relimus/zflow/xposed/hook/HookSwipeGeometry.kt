package io.relimus.zflow.xposed.hook

import android.content.Context
import android.view.View
import android.view.ViewGroup

/**
 * HookSwipeGesture 里与手势状态无关的小工具（纯 View / 密度计算），
 * 单独成文件，方便以后把提示框相关的几何与动画继续抽出去。
 */

/** dp → px（与原 HookSwipeGesture.dp 相同的四舍五入方式）。 */
internal fun dp(context: Context, value: Float): Int {
    return (value * context.resources.displayMetrics.density + 0.5f).toInt()
}

/**
 * 把提示框 View 摘下：横屏 overlay 宿主的先从 WindowManager
 * 摘窗（它的 parent 是窗口根、不是 recents 父容器），其余
 * 按父容器子 View 摘。所有摘除路径都走这里，避免悬浮窗泄漏。
 */
internal fun detachFromParent(view: View) {
    if (HintOverlayWindow.detach(view)) return
    (view.parent as? ViewGroup)?.removeView(view)
}

/** 提示框的 View 是否仍挂在窗口上。 */
internal fun isAttached(view: View?): Boolean = view?.isAttachedToWindow == true
