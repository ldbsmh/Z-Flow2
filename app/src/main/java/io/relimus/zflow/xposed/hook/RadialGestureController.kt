package io.relimus.zflow.xposed.hook

import io.relimus.zflow.gesture.radial.RadialTriggerArea
import android.content.Context
import android.os.SystemClock
import android.view.Display
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.view.WindowManager
import de.robv.android.xposed.XposedHelpers
import io.github.kyuubiran.ezxhelper.core.util.ObjectUtil
import io.relimus.zflow.app.ZFlow
import io.relimus.zflow.broadcast.StartFreeformReceiver
import io.relimus.zflow.gesture.radial.RadialCorner
import io.relimus.zflow.gesture.radial.RadialGestureGate
import io.relimus.zflow.providers.RadialTriggerSettings
import io.relimus.zflow.providers.RemoteSettings
import io.relimus.zflow.utils.cast
import io.relimus.zflow.xposed.hook.utils.InputPilfer
import io.relimus.zflow.xposed.hook.utils.XLog
import io.relimus.zflow.xposed.ui.radial.RadialItem
import io.relimus.zflow.xposed.ui.radial.RadialMenuController
import io.relimus.zflow.xposed.ui.radial.RadialTrace
import io.relimus.zflow.xposed.hook.HookSwipeConstants.DEBUG_TAG
import io.relimus.zflow.xposed.hook.HookSwipeConstants.FLAG_CACHE_TTL_MS
import io.relimus.zflow.xposed.hook.HookSwipeConstants.RADIAL_ARMED_TIMEOUT_MS
import io.relimus.zflow.xposed.hook.HookSwipeConstants.RADIAL_REVEALED_TIMEOUT_MS
import java.lang.ref.WeakReference

/**
 * 底角上滑轮盘的手势控制：按下时判断触发区、移动时决定是否展开、抬手时提交选中项。
 *
 * 从 HookSwipeGesture 里搬出来的轮盘逻辑（原 ~482 行）；与 hook 之间通过 [Host]
 * 共享少量运行态（gate、看门狗、标志缓存）。规则的纯部分在 gesture-core 的
 * RadialGestureGate / RadialGeometry 里。
 */
internal class RadialGestureController(
    private val host: Host,
) {

    interface Host {
        var radialGate: RadialGestureGate
        var radialOriginInsetX: Float
        var radialOriginInsetY: Float
        var radialPilferedThisGesture: Boolean
        var radialHookTarget: Any?
        var radialRevealAttempted: Boolean
        var lastRadialDownTraceAt: Long
        var radialEmptyToastShown: Boolean
        var radialParentRef: WeakReference<ViewGroup>?
        var radialUsedThisGesture: Boolean
        var radialLaunchedThisGesture: Boolean
        val radialWatchdogHandler: android.os.Handler
        val radialWatchdog: Runnable
        var radialFlagCache: Boolean?
        var radialFlagAt: Long
        var radialFlagRetryAt: Long
        var radialTriggerConfig: RadialTriggerArea.Config
        var radialTriggerRetryAt: Long
        var activeGestureHandler: Any?

        fun debugLog(message: String)
        fun identity(value: Any?): String
        fun resolveLauncherContext(handler: Any?): Context?
    }

    /**
     * 轮盘只在用户显式开启时接管手势。
     *
     * 这里刻意不用「读不到就当关闭」：模块刚更新、Z-Flow 进程还没起来时，
     * 跨进程读开关会失败，那样用户会看到「开关明明是开的，底角上滑却没反应」。
     * 读不到时先按开启处理，同时在后台重试一次把真实值补回来。
     */
    private fun radialEnabled(context: Context?): Boolean {
        if (context == null) return false
        val now = SystemClock.uptimeMillis()
        val cached = host.radialFlagCache
        if (cached != null && now - host.radialFlagAt < FLAG_CACHE_TTL_MS) return cached
        val value = runCatching {
            RemoteSettings.isFeatureEnabledOrNull(context, ZFlow.KEY_RADIAL_GESTURE_ENABLE)
        }.getOrNull()
        if (value != null) {
            host.radialFlagCache = value
            host.radialFlagAt = now
            return value
        }
        // 读不到：有旧值就继续用旧值，没有就乐观放行。
        if (cached != null) return cached
        scheduleFlagRetry(context)
        return true
    }

    /** 后台补读一次开关，避免每条手势都卡在 Binder 上。 */
    private fun scheduleFlagRetry(context: Context) {
        val now = SystemClock.uptimeMillis()
        if (now - host.radialFlagRetryAt < 1500L) return
        host.radialFlagRetryAt = now
        val app = context.applicationContext ?: context
        runCatching {
            Thread({
                val value = runCatching {
                    RemoteSettings.isFeatureEnabledOrNull(app, ZFlow.KEY_RADIAL_GESTURE_ENABLE)
                }.getOrNull()
                if (value != null) {
                    host.radialFlagCache = value
                    host.radialFlagAt = SystemClock.uptimeMillis()
                    RadialTrace.log("flag resolved in background: $value")
                }
            }, "zflow-radial-flag").apply { isDaemon = true }.start()
        }
    }

    /**
     * 触发点配置（哪一侧、离底边多高）。
     *
     * RemoteSettings 已是 stale-while-revalidate 非阻塞读；这里再留一层旧值兜底，
     * 冷启动未预热时用上次配置，3 秒内不重复问。
     */
    private fun triggerConfig(context: Context): RadialTriggerArea.Config {
        val now = SystemClock.uptimeMillis()
        if (now < host.radialTriggerRetryAt) return host.radialTriggerConfig
        val value = runCatching { RemoteSettings.getRadialTrigger(context) }.getOrNull()
        if (value == null) {
            host.radialTriggerRetryAt = now + 3_000L
            RadialTrace.log(
                "trigger config unavailable, keep " +
                    "${host.radialTriggerConfig.centerXPercent},${host.radialTriggerConfig.centerYPercent} " +
                    "${host.radialTriggerConfig.widthPercent}x${host.radialTriggerConfig.heightPercent}"
            )
            return host.radialTriggerConfig
        }
        host.radialTriggerConfig = value
        return value
    }

    private fun displayBounds(context: Context): Pair<Int, Int> {
        return runCatching {
            val metrics = context.getSystemService(WindowManager::class.java)
                ?.currentWindowMetrics?.bounds
            if (metrics != null && metrics.width() > 0 && metrics.height() > 0) {
                metrics.width() to metrics.height()
            } else {
                val dm = context.resources.displayMetrics
                dm.widthPixels to dm.heightPixels
            }
        }.getOrElse {
            val dm = context.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    /**
     * ACTION_DOWN：判断这次按下是否落在**触发区域**里。
     *
     * 触发区是用户在设置页里摆的一块矩形（可镜像到另一侧），命中只说明「这次手势
     * 可能属于轮盘」；真正展开还要等「明显上滑」这个条件，所以单纯点一下不会弹轮盘。
     *
     * 命中之后只记两件事：命中所在的一侧（决定扇形朝哪开），以及圆心位置
     * （触发区中心）—— 展开时沿用同一份坐标，避免轮盘和手指错位。
     * 抢输入（[InputPilfer]）不在这里做，理由见函数末尾。
     */
    internal fun armRadialGesture(
        context: Context?,
        event: MotionEvent,
        hookTarget: Any? = null,
    ) {
        host.radialUsedThisGesture = false
        host.radialLaunchedThisGesture = false
        host.radialRevealAttempted = false
        host.radialPilferedThisGesture = false
        host.radialHookTarget = hookTarget
        host.radialGate.reset()

        // DOWN 本应只有一根手指；多指事件不 arm，避免拿 index 0 的坐标猜触发区。
        if (event.pointerCount > 1) return

        val safeContext = context
        if (safeContext == null) {
            RadialTrace.log("down: no context raw=(${event.rawX.toInt()},${event.rawY.toInt()})")
            return
        }
        val (width, height) = displayBounds(safeContext)
        val trigger = triggerConfig(safeContext)
        val hit = trigger.hit(
            x = event.rawX,
            y = event.rawY,
            widthPx = width.toFloat(),
            heightPx = height.toFloat(),
        )
        val corner = when {
            hit == null -> null
            hit.leftSide -> RadialCorner.BOTTOM_LEFT
            else -> RadialCorner.BOTTOM_RIGHT
        }
        val enabled = radialEnabled(safeContext)

        /*
         * 起手日志只记「离底部 15% 以内」的点，否则桌面上的日常点击会把日志刷满；
         * 一旦命中触发区则无条件记录。屏幕尺寸和指针坐标系不一致时，
         * 这行日志同时给出两者，避免出现「连一条日志都没有」的死角。
         */
        val nowAtDown = SystemClock.uptimeMillis()
        val nearBottom = event.rawY >= height * 0.85f
        val shouldTrace = hit != null || (nearBottom && nowAtDown - host.lastRadialDownTraceAt >= 200L)
        if (shouldTrace) {
            host.lastRadialDownTraceAt = nowAtDown
            RadialTrace.log(
                "down raw=(${event.rawX.toInt()},${event.rawY.toInt()}) " +
                    "screen=${width}x$height " +
                    "area=${
                        trigger.area(width.toFloat(), height.toFloat()).let {
                            "(${it.left.toInt()},${it.top.toInt()})-(${it.right.toInt()},${it.bottom.toInt()})"
                        }
                    } mirror=${trigger.mirror} " +
                    "enabled=$enabled corner=$corner " +
                    "thread=${Thread.currentThread().name} ctx=${safeContext.javaClass.name}"
            )
        }

        if (!enabled) {
            if (hit != null) RadialTrace.log("skip: switch off")
            return
        }

        if (hit == null || corner == null) {
            // 起手点不在触发区：上面那行 down 日志已经带上了坐标与区域尺寸。
            return
        }

        val slop = runCatching {
            ViewConfiguration.get(safeContext).scaledTouchSlop.toFloat() * 2f
        }.getOrDefault(24f).coerceAtLeast(12f)

        /*
         * 这里不再预解析桌面根视图：那是给「挂到桌面视图树」的旧兜底准备的。
         * 现在轮盘只走悬浮窗，根视图只在真要展开时解析一次（当模糊目标）。
         */
        val gate = RadialGestureGate(revealSlopPx = slop)
        gate.arm(corner, event.rawX, event.rawY)
        host.radialGate = gate
        host.radialOriginInsetX = hit.originInsetX
        host.radialOriginInsetY = hit.originInsetY
        RadialTrace.log(
            "armed corner=$corner xy=(${event.rawX.toInt()},${event.rawY.toInt()}) " +
                "screen=${width}x$height slop=${slop.toInt()} " +
                "origin=(${hit.originInsetX.toInt()},${hit.originInsetY.toInt()})"
        )
        // 从这里起事件归我们暂扣，必须有超时兜底：UP 丢失时不能一直扣着。
        armRadialWatchdog()
        // 后台预热轮盘名单：展开发生在随后的 MOVE 回调，只读内存不做 IPC。
        RadialMenuController.prewarm(safeContext)

        /*
         * 注意：这里**不**抢输入。
         *
         * 抢输入（pilfer）会让桌面窗口收到 ACTION_CANCEL，代价是「在触发区里的普通点击」
         * 也不再生效 —— 桌面底部通常是 Dock 图标，把整条带子变成点不动，比轮盘本身
         * 更难忍受。所以等真正确认「这是上滑」之后再抢，见 handleRadialMove。
         */
    }

    /**
     * 取桌面的根视图，**只作为高斯模糊的目标**（轮盘本身挂在独立悬浮窗上）。
     *
     * 展开顺序：缓存 → 桌面 Activity 的 DecorView → 手势 Handler 的视图树。
     * 后两级都是为了「找得到就糊上」，找不到也只是不糊，不影响轮盘显示。
     */
    private fun resolveRadialParent(): ViewGroup? {
        // 1) 已经解析过的根视图（展开时缓存）
        host.radialParentRef?.get()?.takeIf { it.isAttachedToWindow }?.let { return it }
        // 2) 桌面 Activity 的 DecorView：
        //    轮盘在 DOWN 时就把事件拦下，Launcher 不会创建手势 Handler，
        //    因此不能只依赖 host.activeGestureHandler 反查 mRecentsView。
        resolveLauncherDecorView()?.let {
            host.radialParentRef = java.lang.ref.WeakReference(it)
            return it
        }
        // 3) 手势 Handler 的视图树（同一棵 DecorView，仅路径不同）
        val handler = host.activeGestureHandler
        if (handler != null) {
            val resolved = runCatching {
                val recentsView =
                    ObjectUtil.getObjectUntilSuperclass(handler, "mRecentsView") as? View
                val candidate = recentsView?.let {
                    (it.rootView as? ViewGroup) ?: (it.parent as? ViewGroup)
                }
                candidate?.takeIf { it.isAttachedToWindow }
            }.getOrNull()
            if (resolved != null) {
                host.radialParentRef = java.lang.ref.WeakReference(resolved)
                return resolved
            }
        }
        return null
    }

    /**
     * 取桌面 Activity 的根视图。
     *
     * 轮盘需要在 Launcher 自己的窗口里画，但又不能触发 Launcher 的上滑手势，
     * 因此不能依赖 `AbsSwipeUpHandler`（那时还没创建）。这里直接从
     * `ActivityThread.mActivities` 里挑一个已 attach、未 paused 的 Activity，
     * 用它的 DecorView 当父容器 —— 也就是桌面当前所在的那层窗口。
     */
    private fun resolveLauncherDecorView(): ViewGroup? {
        return runCatching {
            val activityThreadClass = Class.forName("android.app.ActivityThread")
            val thread = XposedHelpers.callStaticMethod(activityThreadClass, "currentActivityThread")
                ?: return@runCatching null
            val records = XposedHelpers.getObjectField(thread, "mActivities") as? Map<*, *>
                ?: return@runCatching null

            var fallback: ViewGroup? = null
            for (record in records.values) {
                if (record == null) continue
                val activity = XposedHelpers.getObjectField(record, "activity") as? android.app.Activity
                    ?: continue
                if (activity.isFinishing || activity.isDestroyed) continue
                val decor = activity.window?.decorView as? ViewGroup ?: continue
                if (!decor.isAttachedToWindow) continue
                val paused = runCatching {
                    XposedHelpers.getBooleanField(record, "paused")
                }.getOrDefault(false)
                if (paused) continue
                if (decor.hasWindowFocus()) return@runCatching decor
                if (fallback == null) fallback = decor
            }
            fallback
        }.getOrNull()
    }

    /** @return true 表示事件已被轮盘消费，调用方应立即返回。 */
    internal fun handleRadialMove(context: Context?, event: MotionEvent): Boolean {
        /*
         * 多指 MOVE 的 raw 坐标属于 index 0，主指针一抬就会跳到另一根手指上。
         * 输入层通常已在 POINTER_DOWN/UP 时作废整条序列，这里再兜一层：
         * 取消轮盘（不提交）并把事件放行，绝不拿跳变后的坐标判选中。
         */
        if (event.pointerCount > 1) {
            if (host.radialGate.isActive || RadialMenuController.isShowing) {
                RadialTrace.log("move: multi-pointer pointers=${event.pointerCount}, cancel radial")
                cancelRadialGesture(immediate = true)
            }
            return false
        }
        if (RadialMenuController.isShowing) {
            /*
             * 悬浮窗可能来自上一轮没正常收尾的手势（UP 丢失）。
             * 那种情况下 host.radialGate 已经 idle —— 如果这里继续无条件吞 MOVE，
             * 事件流就永远停在我们手里，Launcher 的输入 consumer 会被判超时。
             * 所以「本次手势有没有 gate」才是能否接管事件的唯一依据。
             */
            if (!host.radialGate.isActive) {
                RadialTrace.log("move: menu showing without gate, dismiss stale menu")
                RadialMenuController.dismiss(immediate = true)
                return false
            }
            armRadialWatchdog()
            RadialMenuController.updatePointer(event.rawX, event.rawY)
            return true
        }
        if (!host.radialGate.isActive) return false
        if (!host.radialGate.shouldReveal(event.rawX, event.rawY)) return false

        val safeContext = context ?: return false
        val firstAttempt = !host.radialRevealAttempted
        if (firstAttempt) {
            host.radialRevealAttempted = true
            RadialTrace.log(
                "reveal try xy=(${event.rawX.toInt()},${event.rawY.toInt()}) " +
                    "down=(${host.radialGate.downX.toInt()},${host.radialGate.downY.toInt()}) " +
                    "handler=${host.identity(host.activeGestureHandler)}"
            )
        }

        /*
         * 桌面根视图只用来做高斯模糊的背景，不参与轮盘挂载：
         * 拿不到就只是不糊桌面，轮盘照常开在自己的悬浮窗里。
         */
        val backdropRoot = resolveRadialParent()
        val (width, height) = displayBounds(safeContext)
        val corner = host.radialGate.corner ?: return false

        /*
         * 先 reveal、成功后再抢输入（pilfer），顺序不能反。
         *
         * pilfer 会让桌面窗口收到 ACTION_CANCEL 且无法撤销；以前先 pilfer 再
         * reveal，reveal 一旦失败（名单为空 / Provider 拒绝 / 悬浮窗挂不上），
         * 桌面手势已经被取消、轮盘又没出来，用户这次上滑彻底落空，
         * 后续 MOVE/UP 放行给一个已经收到 CANCEL 的窗口也救不回来。
         * reveal 是同步跑在本条 MOVE 回调里的，期间不会有别的输入事件插队，
         * 等它成功再 pilfer 不会让桌面多跑一段手势。
         */
        val revealStartedAt = SystemClock.uptimeMillis()
        val shown = runCatching {
            RadialMenuController.reveal(
                safeContext,
                backdropRoot,
                corner,
                width,
                height,
                host.radialOriginInsetX,
                host.radialOriginInsetY,
            )
        }.onFailure {
            XLog.e("$DEBUG_TAG radial reveal failed", it)
            RadialTrace.log("reveal threw ${it.javaClass.simpleName}:${it.message}")
        }.getOrDefault(false)
        /*
         * reveal 是同步跑在主线程的输入回调里的，包含跨进程取名单（可能把
         * Z-Flow 进程拉起来）、解析图标、解码 Bitmap 和 addView。
         * 一旦这里耗时过长，事件会在 InputDispatcher 侧堆积，
         * 同样会走到「system 没有响应」。超过一帧就留痕，方便定位。
         */
        val revealCost = SystemClock.uptimeMillis() - revealStartedAt
        if (revealCost >= 32L) {
            RadialTrace.log("reveal slow: ${revealCost}ms shown=$shown")
        }

        if (!shown) {
            /*
             * 没有收藏应用 / Provider 拒绝 / 悬浮窗挂不上：本次手势不再尝试，
             * 退回原本行为。此时还没 pilfer，桌面手势完好，放行后续事件即可。
             * 看门狗必须 disarm：gate 已 reset，它再触发也只是空转，
             * 但留着它会在下一条手势 arm 之前误清新状态的时序上埋雷。
             * reveal 中途抛异常时窗口可能已经挂上（isShowing），一并摘掉，
             * 不能留一个没有 gate 喂坐标的悬浮窗在屏幕上。
             */
            val reason = RadialMenuController.lastFailureReason
            RadialTrace.log("reveal abort: $reason")
            maybeExplainRadialFailure(safeContext, reason)
            if (RadialMenuController.isShowing) {
                RadialMenuController.dismiss(immediate = true)
            }
            host.radialGate.reset()
            host.radialPilferedThisGesture = false
            disarmRadialWatchdog()
            return false
        }

        /*
         * 轮盘已经出来了，现在把输入从桌面窗口手里抢过来。
         *
         * 放在这里而不是 DOWN：抢输入会让桌面收到 CANCEL，等于把触发区里的
         * 「普通点击」一起废掉（底部是 Dock，会很痛）。等位移已经证明这是上滑、
         * 且轮盘确实展开了，再抢就不会误伤点击，桌面此时最多只是跟着挪了几个像素。
         * pilfer 不可用也不关轮盘：坐标仍由输入 Hook 推入，只是桌面可能同时收到事件。
         */
        if (!host.radialPilferedThisGesture) {
            host.radialPilferedThisGesture = true
            // SparseArray 以 displayId 为下标取 InputResource，取错就找不到 monitor。
            val displayId = runCatching { safeContext.display?.displayId }
                .getOrNull() ?: Display.DEFAULT_DISPLAY
            val pilfered = runCatching { InputPilfer.pilfer(host.radialHookTarget, displayId) }
                .getOrDefault(false)
            RadialTrace.log("pilfer=${if (pilfered) "ok" else "unavailable"} display=$displayId")
        }

        host.radialGate.markRevealed()
        host.radialUsedThisGesture = true
        // 状态切到 REVEALED，看门狗改用更宽松的「展开后」超时。
        armRadialWatchdog()
        RadialMenuController.updatePointer(event.rawX, event.rawY)
        return true
    }

    /** @return true 表示这次手势由轮盘接管，原本的落点提示与启动流程都应跳过。 */
    internal fun handleRadialUp(context: Context?): Boolean {
        if (!host.radialGate.isActive && !RadialMenuController.isShowing) return false
        val revealed = host.radialGate.isRevealed || RadialMenuController.isShowing
        if (host.radialGate.isActive && !revealed) {
            // 热区按下了但没有越过展开阈值：说明方向/位移被 shouldReveal 挡掉。
            RadialTrace.log(
                "up: armed but never revealed " +
                    "down=(${host.radialGate.downX.toInt()},${host.radialGate.downY.toInt()})"
            )
        }
        commitRadialSelection(context)
        return revealed
    }

    /**
     * 轮盘展不开且是「用户没配收藏」时，用一次 Toast 说明原因。
     *
     * 这条路径原本是纯静默的：用户从底角上滑看到没有任何反应，
     * 完全不知道是没配置还是功能坏了。每个进程只提示一次。
     */
    private fun maybeExplainRadialFailure(context: Context, reason: String?) {
        if (reason == null) return
        val message = when {
            reason.startsWith("empty_favorites") ->
                "轮盘里还没有应用：请先在 Z-Flow 里添加「小窗收藏应用」"
            // Provider 失败时不再退到最近任务（会打开用户没配置过的应用），
            // 轮盘干脆不展开；不说一声的话用户只会看到「上滑没反应」。
            reason.startsWith("provider_") ->
                "轮盘名单读取失败，请稍后再试"
            else -> return
        }
        if (host.radialEmptyToastShown) return
        host.radialEmptyToastShown = true
        runCatching {
            android.widget.Toast.makeText(
                context,
                message,
                android.widget.Toast.LENGTH_LONG,
            ).show()
        }.onFailure {
            RadialTrace.log("toast failed ${it.javaClass.simpleName}")
        }
    }

    /**
     * 提交当前选中项。
     *
     * ⚠️ 必须幂等：Android 17 上 ACTION_UP 不一定送达输入 Hook，
     * 因此 [handleGestureEnd] 还要再调一次。真正的去重由 [RadialGestureGate.finish] 完成。
     */
    internal fun commitRadialSelection(context: Context?) {
        val item = RadialMenuController.currentItem()
        val wasShowing = RadialMenuController.isShowing
        RadialMenuController.dismiss()
        // 手势已有终态：退场动画还在跑，看门狗不该在这时把它切成立即移除。
        disarmRadialWatchdog()
        if (!host.radialGate.finish()) return
        if (item == null) {
            if (wasShowing) RadialTrace.log("commit: no selection (cancelled)")
            return
        }
        val safeContext = context ?: host.resolveLauncherContext(host.activeGestureHandler)
        if (safeContext == null) {
            RadialTrace.log("commit: no launcher context pkg=${item.packageName}")
            return
        }
        RadialTrace.log("commit: pkg=${item.packageName} user=${item.userId}")
        launchRadialSelection(safeContext, item)
    }

    private fun launchRadialSelection(context: Context, item: RadialItem) {
        runCatching {
            val intent = StartFreeformReceiver.newIntent(
                context = context,
                packageName = item.packageName,
                userId = item.userId,
                miniMode = false,
                source = StartFreeformReceiver.SOURCE_RADIAL,
            )
            context.sendBroadcast(intent)
            host.radialLaunchedThisGesture = true
            host.debugLog("RADIAL_LAUNCH pkg=${item.packageName} user=${item.userId}")
        }.onFailure {
            XLog.e("$DEBUG_TAG radial launch failed", it)
        }
    }

    /**
     * 取消本轮轮盘（多指 / ACTION_CANCEL）：摘窗、不提交选中项、停看门狗。
     *
     * 与 [clearRadialState] 的区别：不清 radialUsedThisGesture。
     * handleGestureEnd 靠它判断「这条手势归轮盘管过」，从而跳过提示框的
     * 小窗启动路径；取消时把它清掉，已取消的手势反而可能被提示框路径启动。
     * gate 用 finish() 而不是 reset()：终态 DONE 能挡住迟到的 commitRadialSelection
     * 再把选中项启动一次（dismiss 已清空条目，双保险）。
     */
    internal fun cancelRadialGesture(immediate: Boolean = true) {
        RadialMenuController.dismiss(immediate = immediate)
        host.radialGate.finish()
        host.radialPilferedThisGesture = false
        disarmRadialWatchdog()
    }

    /** 清理轮盘运行态（新手势、异常恢复都走这里）。 */
    internal fun clearRadialState() {
        host.radialUsedThisGesture = false
        host.radialLaunchedThisGesture = false
        host.radialRevealAttempted = false
        host.radialPilferedThisGesture = false
        host.radialHookTarget = null
        host.radialGate.reset()
        disarmRadialWatchdog()
        RadialMenuController.dismiss(immediate = true)
    }

    /**
     * 重挂看门狗。活跃手势每来一条事件就顺延一次，
     * 因此只有「事件流真的断了」才会被判超时，用户按住慢慢挑不会被误伤。
     */
    internal fun armRadialWatchdog() {
        val timeout = if (host.radialGate.isRevealed) {
            RADIAL_REVEALED_TIMEOUT_MS
        } else {
            RADIAL_ARMED_TIMEOUT_MS
        }
        runCatching {
            host.radialWatchdogHandler.removeCallbacks(host.radialWatchdog)
            host.radialWatchdogHandler.postDelayed(host.radialWatchdog, timeout)
        }
    }

    internal fun disarmRadialWatchdog() {
        runCatching { host.radialWatchdogHandler.removeCallbacks(host.radialWatchdog) }
    }


}
