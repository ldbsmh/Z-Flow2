package io.relimus.zflow.ui.choose_apps

import android.app.Application
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.net.Uri
import android.os.Bundle
import android.os.UserManager
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import io.relimus.zflow.providers.LandscapeAppsProvider
import io.relimus.zflow.providers.NotificationSettingsProvider
import io.relimus.zflow.providers.ProviderAccess
import io.relimus.zflow.providers.RadialAppsStore
import io.relimus.zflow.room.DatabaseRepository
import io.relimus.zflow.room.FreeFormAppsEntity
import io.relimus.zflow.room.FreeformBlacklistEntity
import io.relimus.zflow.room.NotificationAppsEntity
import io.relimus.zflow.security.TrustedCallers
import io.relimus.zflow.systemapi.UserHandle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.text.Collator

/**
 * 应用选择页 ViewModel。
 *
 * - 数据库读写全部走 viewModelScope + Dispatchers.IO，不阻塞主线程；
 *   横屏名单的 Provider IPC 同样只在 IO 线程发起（单条增删也不例外）。
 * - 写操作经 [writeMutex] 串行化：快速勾选/取消、全选、取消全选按操作
 *   顺序依次落库，不会在 IO 并行池里乱序，最终状态与界面一致。
 * - 勾选态以内存中的 [SelectionTracker] 为权威：乐观更新立即发布到
 *   [state]，写失败只回滚该次操作并上报 [writeError]；旋转屏幕后按
 *   最新内存态渲染，非 Room 类型（横屏/白名单/轮盘）也不会回退旧快照。
 * - 读取失败传播为 [LoadState.Failed] + [loadError]，绝不用空名单伪装；
 *   加载未成功时一切写操作直接拒绝，避免误导性全选覆盖原配置。
 * - “全选”作用于传入的全部应用（与“取消全选”对称），搜索过滤只影响
 *   列表展示、不影响全选范围；同步勾选态走 [state] 发布完整集合，
 *   过滤子集之外的应用也会正确显示勾选。
 */
class ChooseAppsViewModel(application: Application) : AndroidViewModel(application) {

    sealed class LoadState {
        object Loading : LoadState()
        data class Success(
            val allApps: List<LauncherActivityInfo>,
            /** 已选项，格式 `packageName|userId`；横屏类型 userId 为 -1。 */
            val selected: List<String>
        ) : LoadState()
        data class Failed(val message: String?) : LoadState()
    }

    private val repository = DatabaseRepository(application)

    private val _state = MutableLiveData<LoadState>(LoadState.Loading)
    val state: LiveData<LoadState> = _state

    /** 加载失败原因；成功或重新加载时清除。非 null 时写操作会被拒绝。 */
    private val _loadError = MutableLiveData<String?>(null)
    val loadError: LiveData<String?> = _loadError

    /** 最近一次写失败的提示文案（勾选态已回滚）；UI 可观察后 Toast 并清除。 */
    private val _writeError = MutableLiveData<String?>(null)
    val writeError: LiveData<String?> = _writeError

    fun clearWriteError() {
        _writeError.value = null
    }

    var type = TYPE_FLOATING

    private var allAppsCache: List<LauncherActivityInfo>? = null
    private var loadedApps: List<LauncherActivityInfo>? = null
    private var loadJob: Job? = null

    private val selection = SelectionTracker()
    private val writeMutex = Mutex()

    /** 乐观发布的合并代次：只发布最新一份快照，避免连点时逐份重绑。 */
    private var publishGeneration = 0

    // ========== 已选列表（悬浮窗 / 通知 / 黑名单走 LiveData）==========

    fun getAllApps(): LiveData<List<FreeFormAppsEntity>?> = repository.getAllFreeForm()

    fun getAllNotificationApps(): LiveData<List<NotificationAppsEntity>?> =
        repository.getAllNotification()

    fun getAllBlacklistApps(): LiveData<List<FreeformBlacklistEntity>?> =
        repository.getAllBlacklist()

    // ========== 应用列表加载 ==========

    fun loadApps(userManager: UserManager) {
        if (loadJob?.isActive == true) return      // 去重：同一时刻只跑一个加载任务

        val cached = allAppsCache
        if (cached != null && _state.value is LoadState.Success) return

        _loadError.value = null
        _state.value = LoadState.Loading
        loadJob = viewModelScope.launch {
            try {
                val apps = cached ?: withContext(Dispatchers.IO) { queryAllApps(userManager) }
                    .also { allAppsCache = it }
                val selected = withContext(Dispatchers.IO) { querySelected() }
                loadedApps = apps
                selection.reset(selected)
                _loadError.value = null
                _state.value = LoadState.Success(apps, selection.snapshot())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "loadApps failed: type=$type", e)
                _loadError.value = e.message ?: "名单加载失败"
                _state.value = LoadState.Failed(e.message)
            }
        }
    }

    private fun queryAllApps(userManager: UserManager): List<LauncherActivityInfo> {
        val ctx = getApplication<Application>()
        val launcherApps = ctx.getSystemService(LauncherApps::class.java)
        val pm = ctx.packageManager
        val list = ArrayList<LauncherActivityInfo>()
        var failures = 0
        userManager.userProfiles.forEach { user ->
            try {
                list.addAll(launcherApps.getActivityList(null, user))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 单个用户（如锁定的工作资料）查不到不拖垮整页，
                // 但全部失败必须上报，不能伪装成「没有应用」。
                failures++
                Log.w(TAG, "getActivityList failed for a user profile", e)
            }
        }
        if (failures > 0 && failures == userManager.userProfiles.size) {
            throw IllegalStateException("应用列表读取失败")
        }
        // 同一应用可能有多个 launcher 入口，列表按 (包名, 用户) 去重，
        // 否则全选会把同一应用写多遍。
        val deduped = list.distinctBy {
            it.applicationInfo.packageName to UserHandle.getUserId(it.user, it.applicationInfo.uid)
        }
        list.clear()
        list.addAll(deduped)
        list.sortWith { o1, o2 ->
            Collator.getInstance().compare(
                o1.applicationInfo.loadLabel(pm),
                o2.applicationInfo.loadLabel(pm)
            )
        }
        return list
    }

    /**
     * 首屏渲染用的已选包名。
     * 悬浮窗 / 通知 / 黑名单类型同时观察 LiveData 做增量刷新，这里的首屏值只用于
     * 在 LiveData 首次回调之前就正确显示勾选状态。
     * 注意：Room 的 Flow 只能从 “冷启动” 状态收集（不能在 Activity 重建后从
     * STARTED 状态再次订阅），因此这里用只读、无事务的同步查询兜底。
     *
     * 读取失败一律抛异常由 [loadApps] 转成 Failed 状态，绝不 orEmpty()
     * 伪装空名单——那会误导用户以为没配置过，进而全选覆盖原配置。
     * 必须在后台线程调用（横屏分支是 Provider IPC）。
     */
    private fun querySelected(): List<String> = when (type) {
        TYPE_LANDSCAPE -> readLandscapePackages().map { "$it|$LANDSCAPE_USER" }
        TYPE_NOTIFICATION -> repository.getAllNotificationKeysOrNull()
            ?: throw IllegalStateException("通知名单读取失败")
        TYPE_BLACKLIST -> repository.getAllBlacklistKeys()
            ?: throw IllegalStateException("黑名单读取失败")
        TYPE_TRUSTED -> TrustedCallers.read(getApplication()).map { "$it|$TRUSTED_USER" }
        TYPE_RADIAL -> RadialAppsStore.read(getApplication())
        else -> repository.getAllFreeFormKeysOrNull()
            ?: throw IllegalStateException("悬浮窗名单读取失败")
    }

    // ========== 写操作（串行化 + 乐观更新 + 失败回滚）==========

    /**
     * 单条勾选切换（列表点击）。
     * 乐观更新内存勾选态并发布，落库在串行队列里按点击顺序执行；
     * 失败时回滚本次勾选并上报 [writeError]。
     */
    fun toggleApp(packageName: String, userId: Int, checked: Boolean) {
        if (checked) insertApps(packageName, userId) else deleteApps(packageName, userId)
    }

    fun insertApps(packageName: String, userId: Int) {
        if (!ensureLoaded()) return
        val seq = selection.applyToggle(keyFor(packageName, userId), checked = true)
        publishSelectedDeferred()
        enqueueWrite(seq, "保存失败，已恢复勾选状态") {
            when (type) {
                TYPE_NOTIFICATION -> repository.insertNotification(packageName, userId).isSuccess
                    .also { if (it) notifyNotificationAppsChanged() }
                TYPE_BLACKLIST -> repository.insertBlacklist(packageName, userId).isSuccess
                TYPE_LANDSCAPE -> withContext(Dispatchers.IO) {
                    landscapeWrite(
                        LandscapeAppsProvider.METHOD_ADD,
                        Bundle().apply {
                            putString(LandscapeAppsProvider.EXTRA_PACKAGE_NAME, packageName)
                        }
                    )
                }
                TYPE_TRUSTED -> withContext(Dispatchers.IO) {
                    TrustedCallers.add(getApplication(), packageName, userId)
                    true
                }
                TYPE_RADIAL -> withContext(Dispatchers.IO) {
                    // 超上限时 add 返回 false，界面侧已经在点击前拦掉了；
                    // 这里返回 false 触发回滚，兜住并发/重建导致的状态漂移。
                    RadialAppsStore.add(getApplication(), RadialAppsStore.keyOf(packageName, userId))
                }
                else -> repository.insertFreeForm(packageName, userId).isSuccess
            }
        }
    }

    fun deleteApps(packageName: String, userId: Int) {
        if (!ensureLoaded()) return
        val seq = selection.applyToggle(keyFor(packageName, userId), checked = false)
        publishSelectedDeferred()
        enqueueWrite(seq, "保存失败，已恢复勾选状态") {
            when (type) {
                TYPE_NOTIFICATION -> repository.deleteNotification(packageName, userId).isSuccess
                    .also { if (it) notifyNotificationAppsChanged() }
                TYPE_BLACKLIST -> repository.deleteBlacklist(packageName, userId).isSuccess
                TYPE_LANDSCAPE -> withContext(Dispatchers.IO) {
                    landscapeWrite(
                        LandscapeAppsProvider.METHOD_REMOVE,
                        Bundle().apply {
                            putString(LandscapeAppsProvider.EXTRA_PACKAGE_NAME, packageName)
                        }
                    )
                }
                TYPE_TRUSTED -> withContext(Dispatchers.IO) {
                    TrustedCallers.remove(getApplication(), packageName, userId)
                    true
                }
                TYPE_RADIAL -> withContext(Dispatchers.IO) {
                    RadialAppsStore.remove(getApplication(), RadialAppsStore.keyOf(packageName, userId))
                    true
                }
                else -> repository.deleteFreeForm(packageName, userId).isSuccess
            }
        }
    }

    /** 取消全选：清空整份名单（与全选对称，作用于全部而非搜索子集）。 */
    fun deleteAll() {
        if (!ensureLoaded()) return
        val seq = selection.applyReplace(emptyList())
        publishSelectedDeferred()
        enqueueWrite(seq, "取消全选失败，已恢复勾选状态") {
            when (type) {
                TYPE_NOTIFICATION -> repository.deleteAllNotification().isSuccess
                    .also { if (it) notifyNotificationAppsChanged() }
                TYPE_BLACKLIST -> repository.deleteAllBlacklist().isSuccess
                TYPE_LANDSCAPE -> withContext(Dispatchers.IO) {
                    landscapeWrite(LandscapeAppsProvider.METHOD_CLEAR_ALL, null)
                }
                TYPE_TRUSTED -> withContext(Dispatchers.IO) {
                    TrustedCallers.clear(getApplication())
                    true
                }
                TYPE_RADIAL -> withContext(Dispatchers.IO) {
                    RadialAppsStore.clear(getApplication())
                    true
                }
                TYPE_FLOATING -> repository.deleteAllFreeForm().isSuccess
                else -> false
            }
        }
    }

    /**
     * 全选：作用于 [allApps] 全部应用，与取消全选对称——搜索过滤只影响
     * 展示，调用方传完整列表，这里也按完整列表落库并同步勾选态。
     * 先构造目标列表再在一个事务内整体替换，只发一次变更通知。
     * 轮盘最多 [RadialAppsStore.MAX_ITEMS] 格，按列表顺序取前 N 个，
     * 乐观勾选态也只包含这 N 个，不制造「勾满却只存了 N 个」的错觉。
     */
    fun insertAllApps(allApps: List<LauncherActivityInfo>) {
        if (allApps.isEmpty()) return
        if (!ensureLoaded()) return
        val targets = allApps.distinctBy { keyFor(it) }
            .let { if (type == TYPE_RADIAL) it.take(RadialAppsStore.MAX_ITEMS) else it }
        val seq = selection.applyReplace(targets.map { keyFor(it) })
        publishSelectedDeferred()
        enqueueWrite(seq, "全选保存失败，已恢复勾选状态") {
            when (type) {
                TYPE_NOTIFICATION -> repository.replaceNotificationList(
                    targets.map { NotificationAppsEntity(it.applicationInfo.packageName, userIdOf(it)) }
                ).isSuccess.also { if (it) notifyNotificationAppsChanged() }
                TYPE_BLACKLIST -> repository.replaceBlacklist(
                    targets.map { FreeformBlacklistEntity(it.applicationInfo.packageName, userIdOf(it)) }
                ).isSuccess
                TYPE_LANDSCAPE -> withContext(Dispatchers.IO) {
                    // 一次 IPC + 一次 commit + 只推进一次版本号（原实现逐条写，N 次 IPC、
                    // N 次缓存失效，中途失败还会留下半份名单）。
                    landscapeWrite(
                        LandscapeAppsProvider.METHOD_REPLACE_ALL,
                        Bundle().apply {
                            putStringArrayList(
                                LandscapeAppsProvider.EXTRA_PACKAGE_LIST,
                                ArrayList(targets.map { it.applicationInfo.packageName }.distinct())
                            )
                        }
                    )
                }
                TYPE_TRUSTED -> withContext(Dispatchers.IO) {
                    TrustedCallers.replace(
                        getApplication(),
                        targets.map { it.applicationInfo.packageName }.distinct()
                    )
                    true
                }
                TYPE_RADIAL -> withContext(Dispatchers.IO) {
                    RadialAppsStore.write(
                        getApplication(),
                        targets.map { RadialAppsStore.keyOf(it.applicationInfo.packageName, userIdOf(it)) }
                    )
                    true
                }
                else -> repository.replaceFreeFormList(
                    targets.mapIndexed { index, info ->
                        FreeFormAppsEntity(sortNum = index, packageName = info.applicationInfo.packageName, userId = userIdOf(info))
                    }
                ).isSuccess
            }
        }
    }

    /** 加载未成功（Loading/Failed）时拒绝一切写操作，防止覆盖未知状态的原配置。 */
    private fun ensureLoaded(): Boolean {
        if (_state.value is LoadState.Success) return true
        Log.w(TAG, "write rejected before successful load: type=$type state=${_state.value}")
        _writeError.value = "名单尚未加载成功，已取消操作"
        return false
    }

    /**
     * 串行执行一次写操作并结算乐观状态。
     * [block] 返回 false 或抛异常（CancellationException 除外，它必须
     * 继续向上传播）都视为失败：回滚该次勾选、重新发布并上报错误。
     */
    private fun enqueueWrite(seq: Long, failureMessage: String, block: suspend () -> Boolean) {
        viewModelScope.launch {
            writeMutex.withLock {
                val success = try {
                    block()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "write failed: type=$type", e)
                    false
                }
                selection.resolve(seq, success)
                publishSelectedNow()
                if (!success) {
                    Log.w(TAG, "write rolled back: type=$type")
                    _writeError.value = failureMessage
                }
            }
        }
    }

    /**
     * 乐观发布延后一帧到主线程队列：全选时 Activity 在调用本类方法后还会
     * 同步 syncAllChecked(搜索子集)，延后发布的完整集合随后覆盖它，
     * 保证过滤之外的应用勾选态也同步。连点时只发布最新一份。
     */
    private fun publishSelectedDeferred() {
        val generation = ++publishGeneration
        val snapshot = selection.snapshot()
        viewModelScope.launch {
            if (generation == publishGeneration) publishSelected(snapshot)
        }
    }

    private fun publishSelectedNow() {
        publishGeneration++
        publishSelected(selection.snapshot())
    }

    private fun publishSelected(selected: List<String>) {
        val apps = loadedApps ?: return
        _state.value = LoadState.Success(apps, selected)
    }

    private fun keyFor(packageName: String, userId: Int): String = when (type) {
        TYPE_LANDSCAPE -> "$packageName|$LANDSCAPE_USER"
        TYPE_TRUSTED -> "$packageName|$TRUSTED_USER"
        else -> "$packageName|$userId"
    }

    private fun keyFor(info: LauncherActivityInfo): String =
        keyFor(info.applicationInfo.packageName, userIdOf(info))

    private fun userIdOf(info: LauncherActivityInfo): Int =
        UserHandle.getUserId(info.user, info.applicationInfo.uid)

    /**
     * 通知名单变化：推进版本号，让 SystemUI 进程的下一次查询直接失效缓存。
     * 只在写成功后调用；推进失败只记日志，不把已落库的写报成失败。
     * 在 IO 线程执行（SharedPreferences + notifyChange IPC 不上主线程）。
     */
    private suspend fun notifyNotificationAppsChanged() {
        withContext(Dispatchers.IO) {
            repository.safeBumpVersion(NotificationSettingsProvider.KEY_APP_LIST_VERSION)
        }
    }

    // ========== 横屏应用管理（Provider 内部是 SharedPreferences）==========
    // 所有调用都必须在后台线程：contentResolver.call 是同步 Binder IPC。

    private val landscapeUri = Uri.parse("content://${LandscapeAppsProvider.AUTHORITY}")

    /** 读取横屏名单；Provider 无响应/被拒绝/返回异常一律抛错，不伪装空名单。 */
    private fun readLandscapePackages(): List<String> {
        val bundle = landscapeCall(LandscapeAppsProvider.METHOD_GET_ALL, null)
            ?: throw IllegalStateException("横屏名单读取失败：Provider 无响应")
        if (ProviderAccess.isDenied(bundle)) {
            throw IllegalStateException("横屏名单读取被拒绝")
        }
        return bundle.getStringArrayList(LandscapeAppsProvider.EXTRA_PACKAGE_LIST)
            ?: throw IllegalStateException("横屏名单读取失败：返回数据异常")
    }

    /** 横屏写操作是否真的成功：无响应、被拒绝、result 非 true 都算失败。 */
    private fun landscapeWrite(method: String, extras: Bundle?): Boolean {
        val bundle = landscapeCall(method, extras) ?: return false
        return !ProviderAccess.isDenied(bundle) &&
            bundle.getBoolean(LandscapeAppsProvider.EXTRA_RESULT, false)
    }

    private fun landscapeCall(method: String, extras: Bundle?): Bundle? = try {
        getApplication<Application>().contentResolver.call(landscapeUri, method, null, extras)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "landscape provider call failed: $method", e)
        null
    }

    companion object {
        private const val TAG = "ChooseAppsViewModel"

        /** 横屏名单不分用户，统一用 -1 作为键的一部分。 */
        const val LANDSCAPE_USER = -1

        /** 外部调用者白名单同样不分用户（包名本身就是全局的）。 */
        const val TRUSTED_USER = -1

        const val TYPE_FLOATING = 1
        const val TYPE_NOTIFICATION = 2
        const val TYPE_BLACKLIST = 3
        const val TYPE_LANDSCAPE = 4
        const val TYPE_TRUSTED = 5

        /** 轮盘应用：名单存在 SharedPreferences 里，最多 [RadialAppsStore.MAX_ITEMS] 个。 */
        const val TYPE_RADIAL = 6
    }
}
