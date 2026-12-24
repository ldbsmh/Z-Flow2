package io.relimus.zflow.ui.floating

import android.content.Context
import android.content.Intent
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Surface
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.core.net.toUri
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.airbnb.lottie.LottieAnimationView
import com.github.promeg.pinyinhelper.Pinyin
import io.relimus.zflow.R
import io.relimus.zflow.room.DatabaseRepository
import io.relimus.zflow.room.FreeFormAppsEntity
import io.relimus.zflow.ui.view.WaveSideBarView
import io.relimus.zflow.utils.InstallState
import io.relimus.zflow.utils.PackageUtils
import io.relimus.zflow.utils.PinyinKeys
import io.relimus.zflow.utils.cast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import kotlin.math.max
import kotlin.math.min

/**
 * @date 2022/8/23
 * @author sunshine0523
 */
class ChooseAppFloatingView(
    private val context: Context,
    var showPositionX: Int,
    private val removeCallback: OnWindowRemoveCallback
) {
    private val windowManager: WindowManager = context.getSystemService(Context.WINDOW_SERVICE).cast()
    private val displayManager: DisplayManager = context.getSystemService(Context.DISPLAY_SERVICE).cast()
    private val defaultDisplay: Display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)

    /**
     * 视图级别的协程作用域。
     *
     * 窗口是“显示/隐藏”反复复用的对象，因此这里用 [SupervisorJob] 手工管理：
     * [showFloatingView] 前重建，[release] 时整体取消。不能像以前那样用一个
     * 永不 cancel 的 MainScope —— 窗口移除后仍然挂着已启动的任务，
     * 它们会在 [floatingView] 已被置空的时刻去操作 View。
     */
    private var scope = newScope()

    private fun newScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var released = false

    private val launcherApps: LauncherApps = context.getSystemService(Context.LAUNCHER_APPS_SERVICE).cast()
    private val userManager: UserManager = context.getSystemService(Context.USER_SERVICE).cast()
    private val userHandleMap = HashMap<Int, UserHandle>()

    private val chooseAppFloatingViewModel = ChooseAppFloatingViewModel(context)
    private val repository = DatabaseRepository(context)

    private var allFreeFormApps: ArrayList<FreeFormAppsEntity>? = null

    private var floatingView: View? = null

    /** 显示代次：remove/release 时递增，异步加载回来先核对，避免已关闭的窗口复活。 */
    @Volatile
    private var showGeneration = 0

    /** 异步加载进行中标记，floatingView 置位前重复调用也要幂等。 */
    @Volatile
    private var showInProgress = false
    private var floatingViewLayoutParams = WindowManager.LayoutParams()
    private var allAppsView: View? = null

    //物理屏幕方向，1竖屏，2横屏
    private var screenRotation = context.resources.configuration.orientation

    //所有应用列表
    private var allAppsList = ArrayList<LauncherActivityInfo>()

    //使用拼音排序
    private var appsPinyinMap = HashMap<String, String>()

    init {
        userManager.userProfiles.forEach {
            userHandleMap[io.relimus.zflow.systemapi.UserHandle.getUserId(it)] = it
        }
    }

    fun showFloatingView() {
        if (released) return
        if (floatingView != null || showInProgress) return   // 幂等：重复调用不再叠加窗口
        if (scope.coroutineContext[Job]?.isActive != true) scope = newScope()
        showInProgress = true
        val generation = ++showGeneration

        scope.launch(Dispatchers.IO) {
            allFreeFormApps = chooseAppFloatingViewModel.getAllFreeFormApps().first().cast()
            withContext(Dispatchers.Main) {
                // 加载期间已被 remove/release/旋转关闭：不要复活窗口。
                if (released || generation != showGeneration) {
                    showInProgress = false
                    return@withContext
                }
                showInProgress = false
                floatingView = LayoutInflater.from(context).inflate(
                    R.layout.view_choose_app_floating,
                    FrameLayout(context),
                    false
                )
                floatingViewLayoutParams.apply {
                    width = WindowManager.LayoutParams.MATCH_PARENT
                    height = WindowManager.LayoutParams.MATCH_PARENT
                    type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                    flags = WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    format = PixelFormat.RGBA_8888
                    gravity = Gravity.CENTER_VERTICAL

                    val width = if (defaultDisplay.rotation == Surface.ROTATION_0 || defaultDisplay.rotation == Surface.ROTATION_180) {
                        min(context.resources.displayMetrics.heightPixels, context.resources.displayMetrics.widthPixels)
                    } else {
                        max(context.resources.displayMetrics.heightPixels, context.resources.displayMetrics.widthPixels)
                    }
                    x = width / 2
                    windowAnimations = android.R.style.Animation_Dialog
                }

                setFloatingViewContent(floatingView)

                floatingView?.setOnClickListener {
                    removeWindow()
                }

                try {
                    windowManager.addView(floatingView, floatingViewLayoutParams)
                } catch (_: Exception) {
                    if (Settings.canDrawOverlays(context)) {
                        windowManager.addView(
                            floatingView,
                            floatingViewLayoutParams.apply {
                                type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                            }
                        )
                    } else {
                        try {
                            Toast.makeText(
                                context,
                                context.getString(R.string.request_overlay_permission),
                                Toast.LENGTH_LONG
                            ).show()
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                "package:${context.packageName}".toUri()
                            )
                            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(intent)
                        } catch (_: Exception) {
                            Toast.makeText(
                                context,
                                context.getString(R.string.request_overlay_permission_fail),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
        }
    }

    fun onScreenRotationChanged(newRotation: Int) {
        screenRotation = newRotation
        showGeneration++
        showInProgress = false
        try {
            windowManager.removeViewImmediate(floatingView)
            floatingView = null
        } catch (_: Exception) {
        }
        try {
            windowManager.removeViewImmediate(allAppsView)
            allAppsView = null
        } catch (_: Exception) {
        }
        removeCallback.onChooseAppWindowRemove()
    }

    private fun setFloatingViewContent(floatingView: View?) {
        val container = floatingView?.findViewById<LinearLayout>(
            if (showPositionX == -1) R.id.recycler_view_contain_left else R.id.recycler_view_contain_right
        )
        val recyclerAppsLayout = LayoutInflater.from(context).inflate(
            R.layout.view_choose_app_floting_view_recycler_app,
            container,
            false
        )
        val recyclerView: RecyclerView = recyclerAppsLayout.findViewById(R.id.recycler_view)
        container?.addView(recyclerAppsLayout)

        // 只有确证未安装（NOT_INSTALLED）才清理收藏：用户锁定/暂停、PM 异常、
        // 拿不到目标用户的 handle（跨用户查不到 ≠ 全局未安装）都保守保留，
        // 否则工作资料一锁定就会把收藏永久删掉。
        val noInstallAppsList = ArrayList<FreeFormAppsEntity>()
        allFreeFormApps?.forEach { entity ->
            val state = if (entity.userId == PackageUtils.currentUserId()) {
                // PackageManager 只能查当前用户；收藏属于其它用户时不能走这条路。
                PackageUtils.installState(entity.packageName, context.packageManager)
            } else {
                val userHandle = PackageUtils.resolveUserHandle(userHandleMap, entity.userId)
                if (userHandle == null) {
                    InstallState.UNKNOWN
                } else {
                    PackageUtils.installStateWithUserId(
                        entity.packageName, launcherApps, userHandle, userManager
                    )
                }
            }
            if (PackageUtils.shouldRemoveFavorite(state)) {
                noInstallAppsList.add(entity)
            }
        }
        noInstallAppsList.forEach {
            allFreeFormApps?.remove(it)
        }

        Collections.sort(allFreeFormApps!!, AppsComparable())

        recyclerView.layoutManager = LinearLayoutManager(context)
        recyclerView.adapter = ChooseAppFloatingAdapter(
            context,
            allFreeFormApps,
            object : ClickListener() {
                override fun onClick() {
                    removeWindow()
                }
            },
            object : ClickListener() {
                override fun onClick() {
                    try {
                        windowManager.removeViewImmediate(floatingView)
                        this@ChooseAppFloatingView.floatingView = null
                    } catch (_: Exception) {
                    }
                    showAllAppsView()
                }
            }
        )

        if (noInstallAppsList.isNotEmpty()) {
            // 清理已卸载应用：走 Repository 的挂起方法，本身已切到 IO
            scope.launch {
                chooseAppFloatingViewModel.deleteNotInstall(noInstallAppsList)
            }
        }
    }

    private fun showAllAppsView() {
        if (allAppsView != null) return   // 幂等：重复点击不再叠加窗口
        if (Settings.canDrawOverlays(context)) {
            val bounds = windowManager.currentWindowMetrics.bounds
            val realWidth: Int
            val realHeight: Int
            val overlayWidth: Int
            val overlayHeight: Int

            if (defaultDisplay.rotation == Surface.ROTATION_90 || defaultDisplay.rotation == Surface.ROTATION_270) {
                realWidth = max(bounds.width(), bounds.height())
                realHeight = min(bounds.width(), bounds.height())
                overlayWidth = realWidth / 2
                overlayHeight = realHeight
            } else {
                realWidth = min(bounds.width(), bounds.height())
                realHeight = max(bounds.width(), bounds.height())
                overlayWidth = realWidth / 4 * 3
                overlayHeight = realHeight / 3 * 2
            }

            allAppsView = LayoutInflater.from(context).inflate(
                R.layout.view_all_apps,
                FrameLayout(context),
                false
            )
            val layoutParams = WindowManager.LayoutParams().apply {
                width = overlayWidth
                height = overlayHeight
                type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                format = PixelFormat.RGBA_8888
                gravity = Gravity.CENTER_VERTICAL
            }
            val recyclerView = allAppsView!!.findViewById<RecyclerView>(R.id.recyclerView)
            val lottieAnimationView = allAppsView!!.findViewById<LottieAnimationView>(R.id.lottieView)

            scope.launch(Dispatchers.IO) {
                allAppsList.clear()

                // 一次性取回黑名单，避免每个应用都做一次数据库查询（O(n) -> O(1)）
                val blacklistedUids = repository.getAllBlacklistByFlow().first()
                    .orEmpty()
                    .map { "${it.packageName}|${it.userId}" }
                    .toHashSet()

                userManager.userProfiles.forEach { userHandle ->
                    launcherApps.getActivityList(null, userHandle).forEach { app ->
                        val userId = io.relimus.zflow.systemapi.UserHandle.getUserId(
                            app.user,
                            app.applicationInfo.uid
                        )
                        val key = "${app.applicationInfo.packageName}|$userId"
                        if (key !in blacklistedUids) {
                            allAppsList.add(app)
                        }
                    }
                }

                // 存取统一用 PinyinKeys.mapKey（String），避免键类型不一致查不到值；
                // 先清空，免得上次列表的残留键影响本次排序。
                appsPinyinMap.clear()
                allAppsList.forEach {
                    appsPinyinMap[PinyinKeys.mapKey(it.label)] =
                        PinyinKeys.sortKey(it.label) { c -> Pinyin.toPinyin(c) }
                }
                Collections.sort(allAppsList, PinyinComparable())

                withContext(Dispatchers.Main) {
                    lottieAnimationView.cancelAnimation()
                    lottieAnimationView.animate().alpha(0f).setDuration(300).start()

                    val adapter = AllAppsAdapter(
                        context,
                        allAppsList,
                        object : ClickListener() {
                            override fun onClick() {
                                try {
                                    windowManager.removeViewImmediate(allAppsView)
                                    allAppsView = null
                                } catch (_: Exception) {
                                }

                                removeCallback.onChooseAppWindowRemove()
                            }
                        },
                        // 传入构建期快照，点击时不再查库（主线程禁查 Room）。
                        blacklistedUids
                    )
                    recyclerView.layoutManager = GridLayoutManager(context, 3)
                    recyclerView.adapter = adapter

                    allAppsView!!.findViewById<WaveSideBarView>(R.id.waveSideBarView)
                        .setOnTouchLetterChangeListener {
                            val pos = adapter.getIndex(it)
                            if (pos != -1) {
                                recyclerView.scrollToPosition(pos)
                                val layoutManager = recyclerView.layoutManager.cast<GridLayoutManager>()
                                layoutManager.scrollToPositionWithOffset(pos, 0)
                            }
                        }

                    allAppsView!!.setOnClickListener {
                        try {
                            windowManager.removeViewImmediate(allAppsView)
                            allAppsView = null
                        } catch (_: Exception) {
                        }
                        removeCallback.onChooseAppWindowRemove()
                    }
                }
            }

            windowManager.addView(allAppsView, layoutParams)
        } else {
            try {
                Toast.makeText(
                    context,
                    context.getString(R.string.request_overlay_permission),
                    Toast.LENGTH_LONG
                ).show()
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    "package:${context.packageName}".toUri()
                )
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
            } catch (_: Exception) {
                Toast.makeText(
                    context,
                    context.getString(R.string.request_overlay_permission_fail),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun removeWindow() {
        showGeneration++
        showInProgress = false
        val view = floatingView
        floatingView = null
        // allAppsView 是独立窗口，只置空引用会泄漏一个还挂在屏幕上的窗口。
        val appsView = allAppsView
        allAppsView = null

        if (appsView != null) {
            try {
                windowManager.removeViewImmediate(appsView)
            } catch (_: Exception) {
                // 窗口可能已被系统移除，忽略
            }
        }
        if (view != null) {
            try {
                windowManager.removeViewImmediate(view)
            } catch (_: Exception) {
                // 窗口可能已被系统移除（旋转、权限撤销），忽略
            }
        }

        // 窗口已移除：仍在执行的加载任务应立刻停止，避免继续操作已释放的 View
        scope.coroutineContext[Job]?.cancelChildren()

        removeCallback.onChooseAppWindowRemove()
    }

    /**
     * 彻底释放：由 [io.relimus.zflow.service.FloatingWindowController.detach]
     * 调用。取消所有任务并删除窗口，之后再次调用 [showFloatingView] 无效。
     */
    fun release() {
        released = true
        scope.cancel()
        runCatching { removeWindow() }
    }

    class AppsComparable : Comparator<FreeFormAppsEntity> {
        override fun compare(o1: FreeFormAppsEntity?, o2: FreeFormAppsEntity?): Int {
            return o1!!.sortNum.compareTo(o2!!.sortNum)
        }
    }

    inner class PinyinComparable : Comparator<LauncherActivityInfo> {
        override fun compare(o1: LauncherActivityInfo?, o2: LauncherActivityInfo?): Int {
            // 键与存入时一致（label 的 String 形式）；查不到/空标签退回 "#"，
            // 不再 !! 强解导致排序中途 NPE 崩掉整个列表构建。
            val k1 = appsPinyinMap[PinyinKeys.mapKey(o1?.label)] ?: PinyinKeys.FALLBACK_BUCKET
            val k2 = appsPinyinMap[PinyinKeys.mapKey(o2?.label)] ?: PinyinKeys.FALLBACK_BUCKET
            return k1.compareTo(k2)
        }
    }

    interface OnWindowRemoveCallback {
        fun onChooseAppWindowRemove()
    }

    abstract class ClickListener {
        open fun onClick() {}
    }
}