package io.relimus.zflow.xposed.hook

import android.content.ComponentName
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.content.Context
import android.view.View
import android.view.ViewGroup
import io.github.kyuubiran.ezxhelper.core.util.ObjectUtil
import io.relimus.zflow.utils.cast
import de.robv.android.xposed.XposedHelpers
import java.lang.ref.WeakReference

/**
 * 上滑落点提示框的展示/收起/定位/形态切换。
 *
 * 从 HookSwipeGesture 里搬出来的 5 个函数（原 ~411 行）；它只依赖 [Host] 暴露的
 * 少量状态与回调，不直接持有手势状态机。View 的挂载与动画仍在这里，状态值在
 * zflow-core 的 HintState。
 */
internal class HintPresenter(
    private val host: Host,
) {

    /** 展示态：竖屏 / 横屏，由展示形态决定选哪套落点几何。 */
    internal enum class GestureDisplayMode {
        NONE,
        PORTRAIT,
        LANDSCAPE
    }

    interface Host {
        var hintView: View?
        var dismissingHintView: View?
        val hintState: io.relimus.zflow.core.HintState
        var dropTargetShowing: Boolean
        var gestureDisplayMode: GestureDisplayMode
        var hintCommittedThisGesture: Boolean
        var radialParentRef: WeakReference<ViewGroup>?

        fun debugLog(message: String)
        fun miniLog(message: String)
        fun reportUnavailable(operation: String, throwable: Throwable)
        fun recoverFromGestureFailure()
        fun identity(value: Any?): String
        fun dp(context: Context, value: Float): Int
        fun getRunningTask(handler: Any): Any?
        fun isInLandscapeAppList(context: Context, packageName: String): Boolean
    }

    internal fun showHint(handler: Any) {
        try {
            showHintInternal(handler)
        } catch (throwable: Throwable) {
            host.recoverFromGestureFailure()

            host.reportUnavailable(
                operation = "showHint",
                throwable = throwable
            )
        }
    }

    private fun showHintInternal(
        handler: Any
    ) {
        val recentsView =
            ObjectUtil.getObjectUntilSuperclass(
                handler,
                "mRecentsView"
            ).cast<View?>()

        if (recentsView == null) {
            host.debugLog(
                "SHOW_HINT_ABORT_NO_RECENTS_VIEW " +
                    "handler=${host.identity(handler)}"
            )
            return
        }

        val parent =
            (recentsView.rootView as? ViewGroup)
                ?: recentsView.parent
                    .cast<ViewGroup?>()

        if (parent == null) {
            host.debugLog(
                "SHOW_HINT_ABORT_NO_PARENT " +
                    "recents=${host.identity(recentsView)}"
            )
            return
        }

        // 落点提示能挂上去，说明这个父容器可用：留给轮盘做兜底。
        host.radialParentRef = java.lang.ref.WeakReference(parent)

        val context =
            recentsView.context

        val task =
            host.getRunningTask(handler)

        val packageName =
            task?.let {
                runCatching {
                    XposedHelpers.callMethod(
                        it,
                        "getTopComponent"
                    ).cast<ComponentName?>()
                        ?.packageName
                }.getOrNull()
            }

        val landscapeListed =
            packageName != null &&
                host.isInLandscapeAppList(
                    context = context,
                    packageName = packageName
                )

        /*
         * 形态不能只看横屏名单：屏幕已经横屏（例如横屏应用不在
         * 名单里、多任务界面已旋转）时若仍走竖屏定位，提示框会按
         * 竖屏宽高摆放，与物理右上角触发区对不上（Bug2）。名单或
         * 实际显示任一为横屏，都走横屏几何；横屏处理器内部再按
         * 父容器尺寸与旋转区分自然/物理坐标系。
         */
        val displayLandscape =
            LandscapeSwipeGestureHandler
                .isDisplayLandscape(context)

        val requiredMode =
            if (landscapeListed || displayLandscape) {
                GestureDisplayMode.LANDSCAPE
            } else {
                GestureDisplayMode.PORTRAIT
            }

        host.debugLog(
            "SHOW_HINT_MODE " +
                "package=$packageName " +
                "landscapeListed=$landscapeListed " +
                "displayLandscape=$displayLandscape " +
                "requiredMode=$requiredMode " +
                "parent=${host.identity(parent)} " +
                "parentSize=${parent.width}x${parent.height}"
        )

        if (
            host.gestureDisplayMode !=
                GestureDisplayMode.NONE &&
            host.gestureDisplayMode !=
                requiredMode
        ) {
            removeHint(
                immediate = true,
                reason = "modeChanged"
            )

            PortraitSwipeGestureHandler.reset()
            LandscapeSwipeGestureHandler.reset()
        }

        val existing =
            host.hintView

        /*
         * 复用条件按宿主分：横屏提示框挂在独立悬浮窗上
         * （HintOverlayWindow，gravity 锚定右上角），与 recents
         * 父容器无关；竖屏仍是父容器子 View，要求同父容器。
         * 横屏旧提示框若是 overlay 失败时的父容器兜底，这里不
         * 复用、走重建，顺带重试 overlay 挂载。
         */
        val existingReusable =
            existing != null &&
                existing.isAttachedToWindow &&
                when (requiredMode) {
                    GestureDisplayMode.LANDSCAPE ->
                        HintOverlayWindow.isHosted(existing)

                    else ->
                        existing.parent === parent
                }

        if (existing != null && existingReusable) {
            activateDisplayMode(
                requiredMode,
                context
            )

            host.gestureDisplayMode =
                requiredMode

            host.dropTargetShowing = true

            existing.post {
                if (
                    existing.isAttachedToWindow &&
                    host.hintView === existing &&
                    host.dropTargetShowing
                ) {
                    positionCurrentHint(
                        existing,
                        parent,
                        requiredMode
                    )
                }
            }

            return
        }

        if (existing != null) {
            existing.animate().cancel()

            detachFromParent(existing)

            if (host.hintView === existing) {
                host.hintView = null
            }
        }

        host.dismissingHintView?.let {
            it.animate().cancel()

            detachFromParent(it)
        }

        host.dismissingHintView = null

        val size =
            host.dp(context, 72f)

        val target =
            MiniWindowDropTargetView(
                context
            ).apply {
                background =
                    GradientDrawable().apply {
                        setColor(Color.WHITE)

                        cornerRadius =
                            host.dp(
                                context,
                                18f
                            ).toFloat()
                    }

                elevation =
                    host.dp(
                        context,
                        8f
                    ).toFloat()

                alpha = 0f
                scaleX = 0.92f
                scaleY = 0.92f
            }

        /*
         * 横屏挂独立悬浮窗、gravity=TOP|RIGHT 系统锚定右上角
         * （Bug2：父容器右上角未经旋转补偿会被合成器转到相邻角，
         * 见 HintOverlayWindow 坐标链说明）。overlay 挂载失败
         * 或竖屏时退回父容器子 View，竖屏行为与以前完全一致。
         */
        val marginRight =
            host.dp(context, 16f)

        val marginTop =
            host.dp(context, 16f)

        val overlayAttached =
            requiredMode == GestureDisplayMode.LANDSCAPE &&
                HintOverlayWindow.attach(
                    view = target,
                    sizePx = size,
                    marginRightPx = marginRight,
                    marginTopPx = marginTop
                )

        if (!overlayAttached) {
            parent.addView(
                target,
                ViewGroup.LayoutParams(
                    size,
                    size
                )
            )
        }

        activateDisplayMode(
            requiredMode,
            context
        )

        host.hintView = target
        host.gestureDisplayMode = requiredMode
        host.dropTargetShowing = true
        host.hintCommittedThisGesture = true

        host.miniLog("hint shown")

        host.debugLog(
            "SHOW_HINT_ADDED " +
                "target=${host.identity(target)} " +
                "parent=${host.identity(parent)} " +
                "overlayAttached=$overlayAttached"
        )

        target.post {
            if (
                !target.isAttachedToWindow ||
                host.hintView !== target ||
                !host.dropTargetShowing
            ) {
                return@post
            }

            positionCurrentHint(
                target,
                parent,
                requiredMode
            )

            target.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(
                    HintPresenterConstants.ANIM_MS
                )
                .start()

            /*
             * 坐标链诊断常开（miniLog / ZFlowMini，每次展示一行）：
             * debugLog 默认关闭，上一轮真机只看到落点不对、拿不到
             * 各来源原值。这一行包含宿主与 LayoutParams、实测屏幕
             * 位置、命中矩形、旋转各来源原值、真实屏幕与父容器
             * 尺寸，足够判定落点在哪一级偏离右上角。
             */
            host.miniLog(
                "hint positioned mode=$requiredMode " +
                    "xy=(${target.x},${target.y}) " +
                    "parentSize=${parent.width}x${parent.height} " +
                    "landscape=" +
                    if (requiredMode == GestureDisplayMode.LANDSCAPE) {
                        LandscapeSwipeGestureHandler.debugState()
                    } else {
                        "-"
                    }
            )

            parent.postOnAnimation {
                if (
                    target.isAttachedToWindow &&
                    host.hintView === target &&
                    host.dropTargetShowing
                ) {
                    positionCurrentHint(
                        target,
                        parent,
                        requiredMode
                    )
                }
            }
        }
    }

    internal fun activateDisplayMode(
        mode: GestureDisplayMode,
        context: Context
    ) {
        when (mode) {
            GestureDisplayMode.PORTRAIT -> {
                LandscapeSwipeGestureHandler.reset()

                if (
                    !PortraitSwipeGestureHandler
                        .isActive()
                ) {
                    PortraitSwipeGestureHandler
                        .activate()
                }
            }

            GestureDisplayMode.LANDSCAPE -> {
                PortraitSwipeGestureHandler.reset()

                if (
                    !LandscapeSwipeGestureHandler
                        .isActive()
                ) {
                    LandscapeSwipeGestureHandler
                        .activate(context)
                }
            }

            GestureDisplayMode.NONE -> Unit
        }
    }

    internal fun positionCurrentHint(
        target: View,
        parent: ViewGroup,
        mode: GestureDisplayMode =
            host.gestureDisplayMode
    ) {
        val marginRight =
            host.dp(target.context, 16f)

        val marginTop =
            host.dp(target.context, 16f)

        when (mode) {
            GestureDisplayMode.PORTRAIT -> {
                PortraitSwipeGestureHandler
                    .positionTopRight(
                        target,
                        parent,
                        marginRight,
                        marginTop
                    )
            }

            GestureDisplayMode.LANDSCAPE -> {
                LandscapeSwipeGestureHandler
                    .positionTopRight(
                        target,
                        parent,
                        marginRight,
                        marginTop
                    )
            }

            GestureDisplayMode.NONE -> Unit
        }
    }

    internal fun removeHint(
        immediate: Boolean = false,
        reason: String = "unspecified"
    ) {
        host.debugLog(
            "REMOVE_HINT " +
                "reason=$reason " +
                "immediate=$immediate"
        )

        val view =
            host.hintView

        host.hintView = null
        host.dropTargetShowing = false
        host.hintState.dismissing()

        if (view == null) {
            if (immediate) {
                host.dismissingHintView?.let {
                    it.animate().cancel()
                    detachFromParent(it)
                }

                host.dismissingHintView = null
            }

            if (host.dismissingHintView == null) host.hintState.idle()
            return
        }

        view.animate().cancel()

        if (
            immediate ||
            !view.isAttachedToWindow
        ) {
            detachFromParent(view)

            if (
                host.dismissingHintView === view
            ) {
                host.dismissingHintView = null
            }

            host.hintState.idle()
            return
        }

        val oldDismissing =
            host.dismissingHintView

        if (
            oldDismissing != null &&
            oldDismissing !== view
        ) {
            oldDismissing.animate().cancel()

            detachFromParent(oldDismissing)
        }

        host.dismissingHintView = view

        view.animate()
            .alpha(0f)
            .scaleX(0.92f)
            .scaleY(0.92f)
            .setDuration(HintPresenterConstants.ANIM_MS)
            .withEndAction {
                detachFromParent(view)

                if (
                    host.dismissingHintView === view
                ) {
                    host.dismissingHintView = null
                }

                host.hintState.idle()
            }
            .start()
    }



}

internal class MiniWindowDropTargetView(
    context: Context
) : View(context) {

    private val paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color =
                Color.rgb(80, 80, 80)

            style =
                Paint.Style.STROKE

            strokeCap =
                Paint.Cap.ROUND

            strokeJoin =
                Paint.Join.ROUND
        }

    private val rect = RectF()

    init {
        setWillNotDraw(false)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val density =
            resources.displayMetrics.density

        paint.strokeWidth =
            3f * density

        val iconSize =
            26f * density

        val radius =
            2.5f * density

        val centerX =
            width / 2f

        val centerY =
            height / 2f

        rect.set(
            centerX - iconSize * 0.15f,
            centerY - iconSize * 0.65f,
            centerX + iconSize * 0.55f,
            centerY + iconSize * 0.05f
        )

        canvas.drawRoundRect(
            rect,
            radius,
            radius,
            paint
        )

        rect.set(
            centerX - iconSize * 0.55f,
            centerY - iconSize * 0.15f,
            centerX + iconSize * 0.15f,
            centerY + iconSize * 0.55f
        )

        canvas.drawRoundRect(
            rect,
            radius,
            radius,
            paint
        )
    }
}

/** 提示框动画时长：单一来源在 HookSwipeConstants，这里只做别名避免长导入。 */
private object HintPresenterConstants {
    const val ANIM_MS = HookSwipeConstants.HINT_ANIM_DURATION
}
