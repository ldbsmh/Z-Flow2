package io.relimus.zflow.xposed.hook

import android.app.Activity
import android.app.AndroidAppHelper
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.UserHandle
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import io.github.kyuubiran.ezxhelper.core.util.ClassUtil.loadClass
import io.relimus.zflow.R
import io.relimus.zflow.app.ZFlow
import io.relimus.zflow.broadcast.StartFreeformReceiver
import io.relimus.zflow.providers.BlacklistProvider
import io.relimus.zflow.providers.RemoteSettings
import io.relimus.zflow.utils.cast
import io.relimus.zflow.xposed.hook.utils.XLog
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.WeakHashMap

object HookLauncher {

    private const val TAG = "HookLauncher"

    /** 桌面图标长按 → 打开小窗 入口 开关 */
    private const val KEY_POPUP_FREEFORM_ENABLE = "popup_freeform_enable"

    /** 屏蔽桌面图标长按 → 消息气泡（Android 17+）开关 */
    private const val KEY_POPUP_BUBBLE_BLOCK = "popup_bubble_block"

    @Volatile
    private var inited = false
    private var hookGeneration = -1L

    private var userContextRef: WeakReference<Context>? = null

    /**
     * 我们用代理 Factory 造出的长按菜单实例。
     *
     * 绝不能在 reset/重装时清空：旧菜单还开着时，它的 Install 实例点击必须
     * 继续走小窗（或安全无操作），一旦清空就会落回原始 Install.onClick 的
     * 「创建安装快捷方式」语义。弱引用集合，菜单关闭后实例自然回收。
     */
    private val popupProxyInstances: MutableSet<Any> =
        Collections.synchronizedSet(Collections.newSetFromMap(WeakHashMap()))

    // ---- 静态 Factory 的保存/恢复 ----
    // 替换前保存原值，reset/卸载/安装失败时恢复；只在当前字段仍是我们
    // 放入的代理时才恢复，避免覆盖后来第三方写入的值。
    private var factoryOwnerClass: Class<*>? = null
    private var originalInstallFactory: Any? = null
    private var originalBubbleFactory: Any? = null
    private var ourInstallFactory: Any? = null
    private var ourBubbleFactory: Any? = null
    private var factoriesSaved = false

    /**
     * 本代次已成功挂上的方法 Hook（"类名#方法名"）。
     * 同代次重试时跳过已装的，避免重复回调；代次变化时旧 Hook 已被
     * HookRegistry.reset() 撤销，整表清空重装。
     */
    private val installedHookKeys = mutableSetOf<String>()

    @Synchronized
    fun init(classLoader: ClassLoader) {
        if (inited && hookGeneration == HookRegistry.generation) return
        if (hookGeneration != HookRegistry.generation) {
            hookGeneration = HookRegistry.generation
            installedHookKeys.clear()
            hookUnhooks.clear()
            // reset 后旧 Hook 已撤销：先把静态 Factory 恢复成原值，
            // 这样即使本次安装失败，桌面也不会留着指向失效代理的字段。
            // 旧菜单实例保留在 popupProxyInstances 里，重装成功后点击
            // 仍走小窗；安装失败则由 hookPopup 的兜底 onClick 守卫接管。
            restoreOriginalFactories()
        }
        inited = false

        runCatching {
            hookPopup(classLoader)
            inited = true
        }.onFailure {
            // 失败不标记已初始化：同代次再次 dispatch 可重试。
            inited = false
            XLog.e("$TAG init failed", it)
        }
    }

    /**
     * 卸载/reset 时恢复被替换的静态 Factory 原值。
     * 当前 dispatch 流程里 reset 紧跟 init，init 开头已做恢复；
     * 本方法供将来单独卸载路径调用。旧菜单实例不清空（见上）。
     */
    @Synchronized
    fun reset() {
        restoreOriginalFactories()
        inited = false
    }

    private fun restoreOriginalFactories() {
        val owner = factoryOwnerClass ?: return
        runCatching {
            if (ourInstallFactory != null &&
                XposedHelpers.getStaticObjectField(owner, "INSTALL") === ourInstallFactory
            ) {
                XposedHelpers.setStaticObjectField(owner, "INSTALL", originalInstallFactory)
            }
        }.onFailure { XLog.e("$TAG restore INSTALL factory failed", it) }
        runCatching {
            if (ourBubbleFactory != null &&
                XposedHelpers.getStaticObjectField(owner, "BUBBLE_SHORTCUT") === ourBubbleFactory
            ) {
                XposedHelpers.setStaticObjectField(
                    owner, "BUBBLE_SHORTCUT", originalBubbleFactory
                )
            }
        }.onFailure { XLog.e("$TAG restore BUBBLE_SHORTCUT factory failed", it) }
        ourInstallFactory = null
        ourBubbleFactory = null
    }

    /**
     * 事务式安装：先挂全部方法 Hook，最后才替换静态 Factory。
     * 任一步失败都回滚本次已装的 Hook 并恢复 Factory 原值，不留半成品；
     * 失败向上抛出，由 init 决定不标记 inited 以便重试。
     */
    private fun hookPopup(classLoader: ClassLoader) {
        val systemShortcutClazz =
            loadClass("com.android.launcher3.popup.SystemShortcut", classLoader)
        val installClazz =
            loadClass("com.android.launcher3.popup.SystemShortcut\$Install", classLoader)
        val factoryClazz =
            loadClass("com.android.launcher3.popup.SystemShortcut\$Factory", classLoader)

        // BubbleShortcut 是 Android 17 才加入的嵌套类（消息气泡入口）。
        // 在 Android 13/14 或厂商精简过的 Launcher 里不存在，缺失属正常情况，
        // 不能因为加载不到它就让整个长按菜单 Hook 失效。
        val bubbleClazz = runCatching {
            loadClass("com.android.launcher3.popup.SystemShortcut\$BubbleShortcut", classLoader)
        }.getOrNull()
        // 类在但字段不在（厂商裁剪）同样按缺失处理，不能拖垮整体安装。
        val bubbleFieldPresent = bubbleClazz != null &&
            XposedHelpers.findFieldIfExists(systemShortcutClazz, "BUBBLE_SHORTCUT") != null
        if (bubbleClazz == null || !bubbleFieldPresent) {
            XLog.w("$TAG hookPopup: BubbleShortcut not present, skip bubble entry")
        }

        // 保存原值（只保存一次；若当前字段已是我们的代理，说明上次没恢复干净，
        // 保留最早保存的原值，不能把代理当原值存下来）。
        if (!factoriesSaved || factoryOwnerClass !== systemShortcutClazz) {
            val currentInstall =
                XposedHelpers.getStaticObjectField(systemShortcutClazz, "INSTALL")
            if (currentInstall !== ourInstallFactory) {
                originalInstallFactory = currentInstall
            }
            if (bubbleFieldPresent) {
                val currentBubble = runCatching {
                    XposedHelpers.getStaticObjectField(systemShortcutClazz, "BUBBLE_SHORTCUT")
                }.getOrNull()
                if (currentBubble !== ourBubbleFactory) {
                    originalBubbleFactory = currentBubble
                }
            }
            factoryOwnerClass = systemShortcutClazz
            factoriesSaved = true
        }

        val installedThisAttempt = mutableListOf<String>()
        try {
            // 1) 先挂方法 Hook：Factory 还没换，期间新菜单仍是原生实例，
            //    不在 popupProxyInstances 里，Hook 直接放行，无半成品窗口。
            hookProxyMethod(systemShortcutClazz, "onClick", installedThisAttempt)
            hookProxyMethod(installClazz, "onClick", installedThisAttempt)
            hookProxyMethod(
                systemShortcutClazz, "setIconAndContentDescriptionFor", installedThisAttempt
            )
            hookProxyMethod(installClazz, "setIconAndContentDescriptionFor", installedThisAttempt)
            hookProxyMethod(systemShortcutClazz, "setIconAndLabelFor", installedThisAttempt)
            hookProxyMethod(installClazz, "setIconAndLabelFor", installedThisAttempt)
            if (bubbleClazz != null) {
                hookProxyMethod(bubbleClazz, "onClick", installedThisAttempt)
                hookProxyMethod(
                    bubbleClazz, "setIconAndContentDescriptionFor", installedThisAttempt
                )
                hookProxyMethod(bubbleClazz, "setIconAndLabelFor", installedThisAttempt)
            }

            // 2) 最后替换静态 Factory。气泡类存在却替换失败属于安装失败，
            //    整体回滚等待重试，而不是留一个半装状态标记成功。
            val installProxy =
                createPopupFactory(factoryClazz, installClazz, classLoader, isFreeformEntry = true)
            XposedHelpers.setStaticObjectField(systemShortcutClazz, "INSTALL", installProxy)
            ourInstallFactory = installProxy

            if (bubbleClazz != null && bubbleFieldPresent) {
                val bubbleProxy = createPopupFactory(
                    factoryClazz, bubbleClazz, classLoader, isFreeformEntry = false
                )
                XposedHelpers.setStaticObjectField(
                    systemShortcutClazz, "BUBBLE_SHORTCUT", bubbleProxy
                )
                ourBubbleFactory = bubbleProxy
            }
        } catch (failure: Throwable) {
            // 回滚：恢复 Factory 原值，撤销本次新装的 Hook（此前已装的
            // 同代次 Hook 不动，避免重试时重复挂）。
            restoreOriginalFactories()
            rollbackHooks(installedThisAttempt)
            // 兜底守卫：旧菜单里我们造的 Install 实例若此时被点击，
            // 不能落回原始「安装快捷方式」语义。单独补挂 onClick 守卫，
            // 点击仍走小窗、失败则安全无操作。守卫计入 installedHookKeys，
            // 重试成功时不会重复挂 onClick。
            runCatching {
                val guardInstalled = mutableListOf<String>()
                hookProxyMethod(systemShortcutClazz, "onClick", guardInstalled)
                hookProxyMethod(installClazz, "onClick", guardInstalled)
            }.onFailure {
                XLog.e("$TAG hookPopup fallback onClick guard failed", it)
            }
            throw failure
        }
    }

    /** 本代次每个 Hook 的撤销句柄，安装回滚时按 key 撤销。 */
    private val hookUnhooks = mutableMapOf<String, List<XC_MethodHook.Unhook>>()

    private fun rollbackHooks(keys: List<String>) {
        for (key in keys.asReversed()) {
            hookUnhooks.remove(key)?.forEach { unhook ->
                runCatching { unhook.unhook() }
                    .onFailure { XLog.e("$TAG rollback unhook failed: $key", it) }
            }
            installedHookKeys.remove(key)
        }
    }

    private fun createPopupFactory(
        factoryClazz: Class<*>,
        shortcutClazz: Class<*>,
        classLoader: ClassLoader,
        isFreeformEntry: Boolean
    ): Any {
        return Proxy.newProxyInstance(
            classLoader,
            arrayOf(factoryClazz)
        ) { _, method, args ->
            if (method.name != "getShortcut") return@newProxyInstance null

            val context = getUserContext()

            // 小窗入口：由开关控制
            if (isFreeformEntry) {
                if (!readEnabled(context, KEY_POPUP_FREEFORM_ENABLE, true)) {
                    return@newProxyInstance null
                }
            } else {
                // 消息气泡入口：由“屏蔽气泡”开关控制（默认屏蔽）
                if (readEnabled(context, KEY_POPUP_BUBBLE_BLOCK, true)) {
                    return@newProxyInstance null
                }
            }

            runCatching {
                val itemInfo = args.getOrNull(1) ?: return@runCatching null

                val componentName = XposedHelpers.callMethod(
                    itemInfo,
                    "getTargetComponent"
                ).cast<ComponentName?>()

                val userObj = runCatching {
                    XposedHelpers.getObjectField(itemInfo, "user")
                }.getOrNull()

                val userId = resolveUserId(userObj)
                val blocked = isBlacklisted(context, componentName, userId)

                if (blocked) {
                    return@newProxyInstance null
                }

                // 按参数个数升序逐个尝试构造函数：只挑固定个数的构造器在类型
                // 不符时会失败且不再回退，长按菜单会同时丢掉两个入口
                var created: Any? = null
                for (ctor in shortcutClazz.declaredConstructors.sortedBy { it.parameterTypes.size }) {
                    ctor.isAccessible = true
                    val ctorArgs = Array(ctor.parameterTypes.size) { i -> args.getOrNull(i) }
                    created = runCatching { ctor.newInstance(*ctorArgs) }.getOrNull()
                    if (created != null) break
                }
                created?.also { popupProxyInstances.add(it) }
            }.onFailure {
                XLog.e("$TAG popup proxy instance create failed", it)
            }.getOrNull()
        }
    }

    /**
     * 读取 Z-Flow 的设置开关。
     *
     * ⚠️ 不能直接 getSharedPreferences：本 Hook 跑在 Launcher 进程（不同 UID），
     * 直接读 "app_settings" 拿到的是 Launcher 自己的空配置，永远返回默认值，
     * 于是「关掉开关」完全不起作用（用户反馈的 bug 根因）。
     *
     * 必须与项目其它跨进程开关一致，通过 exported 的
     * [io.relimus.zflow.providers.NotificationSettingsProvider] 查询。
     */
    private fun readEnabled(
        context: Context,
        key: String,
        default: Boolean
    ): Boolean {
        return RemoteSettings.isFeatureEnabled(context, key, default)
    }


    /** 广播接收端不再用系统权限鉴权，详见 [StartFreeformReceiver] 的类注释。 */

    private fun hookProxyMethod(
        clazz: Class<*>,
        methodName: String,
        installedThisAttempt: MutableList<String>
    ) {
        val key = "${clazz.name}#$methodName"
        if (key in installedHookKeys) return
        // 直接用 XposedBridge 拿到 Unhook 句柄以便安装失败时回滚；
        // 同时登记到 HookRegistry，reset 时统一撤销。
        val unhooks = XposedBridge.hookAllMethods(clazz, methodName, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!popupProxyInstances.contains(param.thisObject)) return
                handlePopupProxyMethod(param)
            }
        })
        unhooks.forEach(HookRegistry::register)
        hookUnhooks[key] = unhooks.toList()
        installedHookKeys.add(key)
        installedThisAttempt.add(key)
    }

    private fun handlePopupProxyMethod(param: XC_MethodHook.MethodHookParam) {
        // 仅处理“小窗打开”入口的实例（Install 的替代）。
        // 消息气泡（BubbleShortcut）即使未屏蔽也不走小窗逻辑，
        // 避免把气泡点击错误地转成打开小窗。
        val thisClass = param.thisObject?.javaClass?.name ?: return
        val isFreeformInstall =
            thisClass.contains("SystemShortcut\$Install")

        when (param.method.name) {
            "onClick" -> {
                if (!isFreeformInstall) return
                // 先消费再处理：我们造的 Install 实例绝不能落回原始
                // onClick 的「安装快捷方式」语义；广播失败也只是安全无操作。
                param.result = null

                runCatching {
                    val thiz = param.thisObject
                    val itemInfo = XposedHelpers.getObjectField(thiz, "mItemInfo")
                    val componentName = XposedHelpers.callMethod(
                        itemInfo,
                        "getTargetComponent"
                    ).cast<ComponentName?>() ?: return@runCatching

                    val userObj = runCatching {
                        XposedHelpers.getObjectField(itemInfo, "user")
                    }.getOrNull()
                    val userId = resolveUserId(userObj)

                    val app = AndroidAppHelper.currentApplication() ?: return@runCatching
                    val intent = StartFreeformReceiver.newIntent(
                        context = app,
                        packageName = componentName.packageName,
                        activityName = componentName.className,
                        userId = userId,
                        miniMode = false,
                        source = StartFreeformReceiver.SOURCE_POPUP
                    )

                    app.sendBroadcast(intent)
                    XLog.d("$TAG popup: broadcast sent pkg=${componentName.packageName} user=$userId")

                    runCatching {
                        XposedHelpers.callMethod(thiz, "dismissTaskMenuView")
                    }

                }.onFailure {
                    XLog.e("$TAG popup onClick failed", it)
                }
            }

            "setIconAndContentDescriptionFor" -> {
                if (!isFreeformInstall) return
                param.result = null

                runCatching {
                    val imageView = param.args[0] as ImageView
                    val context = getUserContext()
                    imageView.setImageDrawable(context.getDrawable(R.drawable.ic_popup_freeform))
                    imageView.contentDescription =
                        context.getString(R.string.popup_open_by_freeform)
                }.onFailure {
                    XLog.e("$TAG setIconAndContentDescriptionFor failed", it)
                }
            }

            "setIconAndLabelFor" -> {
                if (!isFreeformInstall) return
                param.result = null

                runCatching {
                    val iconView = param.args[0] as View
                    val labelView = param.args[1] as TextView
                    val context = getUserContext()
                    val drawable = context.getDrawable(R.drawable.ic_popup_freeform)
                    if (iconView is ImageView) {
                        iconView.setImageDrawable(drawable)
                    } else {
                        iconView.background = drawable
                    }
                    labelView.text = context.getString(R.string.popup_open_by_freeform)
                }.onFailure {
                    XLog.e("$TAG setIconAndLabelFor failed", it)
                }
            }
        }
    }

    private fun getUserContext(): Context {
        return userContextRef?.get() ?: run {
            val activityThreadClass = loadClass("android.app.ActivityThread")
            val currentActivityThread =
                activityThreadClass.getMethod("currentActivityThread").invoke(null)
            val application =
                activityThreadClass.getMethod("getApplication")
                    .invoke(currentActivityThread)
                    .cast<Application>()

            application.createPackageContext(
                ZFlow.PACKAGE_NAME,
                Context.CONTEXT_INCLUDE_CODE or Context.CONTEXT_IGNORE_SECURITY
            ).also {
                userContextRef = WeakReference(it)
            }
        }
    }

    private fun resolveUserId(userObj: Any?): Int {
        if (userObj == null) return 0

        runCatching {
            return XposedHelpers.callMethod(userObj, "getIdentifier") as Int
        }

        runCatching {
            return XposedHelpers.getIntField(userObj, "mHandle")
        }

        if (userObj is UserHandle) {
            runCatching {
                return userObj.hashCode()
            }
        }

        return 0
    }

    private fun isBlacklisted(context: Context, componentName: ComponentName?, userId: Int): Boolean {
        val packageName = componentName?.packageName ?: return false

        return runCatching {
            context.contentResolver.call(
                Uri.parse("content://${BlacklistProvider.AUTHORITY}"),
                BlacklistProvider.METHOD_IS_BLACKLISTED,
                null,
                Bundle().apply {
                    putString(BlacklistProvider.EXTRA_PACKAGE_NAME, packageName)
                    putInt(BlacklistProvider.EXTRA_USER_ID, userId)
                }
            )?.getBoolean(BlacklistProvider.EXTRA_RESULT, false) ?: false
        }.onFailure {
            XLog.e("$TAG isBlacklisted provider failed: pkg=$packageName userId=$userId", it)
        }.getOrDefault(false)
    }
}
