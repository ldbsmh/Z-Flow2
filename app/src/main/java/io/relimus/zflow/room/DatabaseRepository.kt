package io.relimus.zflow.room

import android.content.Context
import android.util.Log
import androidx.lifecycle.LiveData
import androidx.core.content.edit
import androidx.room.withTransaction
import io.relimus.zflow.providers.BlacklistProvider
import io.relimus.zflow.providers.NotificationSettingsProvider
import io.relimus.zflow.room.MyDatabase.Companion.getDatabase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 数据访问统一入口。
 *
 * 线程约定：
 * - 所有写方法都是 suspend，内部切到 Dispatchers.IO（Room 已移除
 *   allowMainThreadQueries），由调用方在 viewModelScope / lifecycleScope 中 launch，
 *   跟随其生命周期取消。
 * - 非 suspend 的同步方法（[isBlacklisted]、[getAllNotificationPackageNames] 等）
 *   只允许在 ContentProvider 的 Binder 线程或已经在后台线程的代码中调用，
 *   不得在 UI 主线程调用。
 * - 写操作异常不再静默吞掉：批量写入在一个事务里完成并返回 [WriteReport]；
 *   可预见的重复写入使用 INSERT OR IGNORE 语义，不再抛主键冲突。
 */
class DatabaseRepository(context: Context) {

    private val app: Context = context.applicationContext
    private val database = getDatabase(context)
    private val freeFormAppsDao: FreeFormAppsDao = database.freeFormAppsDao
    private val notificationAppsDao: NotificationAppsDao = database.notificationAppsDao
    private val notificationSyncDao: NotificationSyncDao = database.notificationSyncDao
    private val freeformBlacklistDao: FreeformBlacklistDao = database.freeformBlacklistDao

    /** 写入结果；[error] 为 null 表示成功。 */
    data class WriteReport(val error: Throwable? = null) {
        val isSuccess: Boolean get() = error == null
    }

    // ========== 悬浮窗应用列表 ==========

    /**
     * 新增收藏追加到排序末尾：sortNum 取现有最大值 + 1。
     * 以前走 DAO insert 不写 sortNum（恒为默认值 0），新应用与排第一的
     * 应用并列，位置不可预期。已存在的行保持原序号不挪动。
     * 读最大值与插入在同一事务 + [runWrite] 串行锁内完成，不会并发撞号。
     */
    suspend fun insertFreeForm(packageName: String, userId: Int) =
        runWrite("insertFreeForm") {
            database.withTransaction {
                val existing = freeFormAppsDao.getAllWithUser()
                if (existing.none { it.packageName == packageName && it.userId == userId }) {
                    freeFormAppsDao.insertEntities(
                        listOf(
                            FreeFormAppsEntity(
                                sortNum = nextSortNum(existing.map { it.sortNum }),
                                packageName = packageName,
                                userId = userId
                            )
                        )
                    )
                }
            }
        }

    suspend fun deleteFreeForm(packageName: String, userId: Int) =
        runWrite("deleteFreeForm") { freeFormAppsDao.delete(packageName, userId) }

    /**
     * 整份写回拖拽后的顺序（浮窗排序页）。
     *
     * sortNum 已不是主键（迁移 7->8 后主键是独立自增 id），可以自由更新；
     * 但仍在一个事务里先校验快照未过期、再整份写回 0..n-1，保证顺序一致。
     */
    suspend fun updateFreeFormSort(list: List<FreeFormAppsEntity>) =
        runWrite("updateFreeFormSort") {
            if (list.isEmpty()) return@runWrite
            database.withTransaction {
                // Reject stale/partial snapshots before parking any sort keys.
                val current = freeFormAppsDao.getAllWithUser()
                val requestedKeys = list.map { it.packageName to it.userId }
                val currentKeys = current.map { it.packageName to it.userId }
                require(requestedKeys.size == requestedKeys.toSet().size &&
                    requestedKeys.size == currentKeys.size &&
                    requestedKeys.toSet() == currentKeys.toSet()) {
                    "Freeform list changed; reload before sorting"
                }
                freeFormAppsDao.parkSortKeys()
                list.forEachIndexed { index, entity ->
                    freeFormAppsDao.assignSortNum(entity.packageName, entity.userId, index)
                }
            }
        }

    /** 整体替换悬浮窗列表（事务内先清空再写入）。 */
    suspend fun replaceFreeFormList(list: List<FreeFormAppsEntity>) =
        runWrite("replaceFreeFormList") {
            database.withTransaction {
                freeFormAppsDao.deleteAll()
                // 用 insertEntities 整体落库：insertLists 只写 (packageName, userId)，
                // 会把 sortNum 重置，全选一次就丢掉用户的拖拽顺序
                freeFormAppsDao.insertEntities(list.distinctBy { it.packageName to it.userId })
            }
        }

    suspend fun deleteAllFreeForm() =
        runWrite("deleteAllFreeForm") { freeFormAppsDao.deleteAll() }

    suspend fun deleteMore(freeFormAppsEntityList: List<FreeFormAppsEntity>) =
        runWrite("deleteMore") {
            if (freeFormAppsEntityList.isNotEmpty()) {
                freeFormAppsDao.deleteList(freeFormAppsEntityList)
            }
        }

    fun getAllFreeForm(): LiveData<List<FreeFormAppsEntity>?> = freeFormAppsDao.getAll()

    fun getAllFreeFormAppsByFlow(): Flow<List<FreeFormAppsEntity>?> =
        freeFormAppsDao.getAllByFlow()

    /**
     * 同步读取已选项（`packageName|userId`），必须在后台线程调用。
     * 把「读取失败」与「确实为空」区分开：失败返回 null，不再用 orEmpty()
     * 伪装成空名单——否则 UI 会误以为用户没配置，进而全选覆盖原配置；
     * Provider 侧同理，失败必须回 denied。
     */
    fun getAllFreeFormKeysOrNull(): List<String>? =
        try {
            freeFormAppsDao.getAllWithUser().map { "${it.packageName}|${it.userId}" }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "getAllFreeFormKeys failed", e)
            null
        }

    // ========== 通知接管应用列表 ==========

    suspend fun insertNotification(packageName: String, userId: Int) =
        runWrite("insertNotification") { notificationAppsDao.insert(packageName, userId) }

    suspend fun deleteNotification(packageName: String, userId: Int) =
        runWrite("deleteNotification") { notificationAppsDao.delete(packageName, userId) }

    /** 整体替换通知名单（事务内先清空再写入，只产生一次通知）。 */
    suspend fun replaceNotificationList(list: List<NotificationAppsEntity>) =
        runWrite("replaceNotificationList") {
            database.withTransaction {
                notificationAppsDao.deleteAll()
                notificationAppsDao.insertLists(list)
            }
        }

    suspend fun deleteAllNotification() =
        runWrite("deleteAllNotification") { notificationAppsDao.deleteAll() }

    fun getAllNotification(): LiveData<List<NotificationAppsEntity>?> =
        notificationAppsDao.getAll()

    fun getAllNotificationByFlow(): Flow<List<NotificationAppsEntity>?> =
        notificationAppsDao.getAllByFlow()

    /**
     * 同步读取被勾选“接管通知”的应用包名。
     * 供 ContentProvider（SystemUI 等其它进程）的 Binder 线程查询使用。
     *
     * 失败语义：查询异常返回 null 而不是空列表 —— 空列表意味着“用户没有配置任何
     * 通知接管”，而 null 表示“查不到”。调用方（Provider）必须把 null 转成
     * [WriteReport] 之外的 denied 结果，不能让 SystemUI 把数据库故障当成“没配置”。
     */
    fun getAllNotificationPackageNames(): List<String>? =
        try {
            notificationSyncDao.getAllPackageNames()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "getAllNotificationPackageNames failed", e)
            null
        }

    /** 同步读取通知名单完整实体（含 userId）。失败返回 null，与空名单区分。 */
    fun getAllNotificationEntries(): List<NotificationAppsEntity>? =
        try {
            notificationSyncDao.getAllWithoutLiveData()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "getAllNotificationEntries failed", e)
            null
        }

    /**
     * 已选通知名单的键（`packageName|userId`），保留真实用户 ID。
     *
     * 之前这里先查包名再统一拼 `|0`，会把工作资料（userId=10 等）的勾选错误
     * 归到主用户，也让 UI 的勾选键与数据库主键对不上。
     */
    /** 同上，但读取失败返回 null（与确实为空区分），供 UI 加载路径传播失败状态。 */
    fun getAllNotificationKeysOrNull(): List<String>? =
        getAllNotificationEntries()?.map { "${it.packageName}|${it.userId}" }

    // ========== 黑名单 ==========

    // 版本号推进放在 runWrite 块内：跟随写锁串行、在 IO 线程执行，
    // 且只在 DAO 成功后推进；推进本身失败只记日志，不把已落库的写报成失败。
    suspend fun insertBlacklist(packageName: String, userId: Int) =
        runWrite("insertBlacklist") {
            freeformBlacklistDao.insert(packageName, userId)
            safeBumpVersion(BlacklistProvider.KEY_BLACKLIST_VERSION)
        }

    suspend fun deleteBlacklist(packageName: String, userId: Int) =
        runWrite("deleteBlacklist") {
            freeformBlacklistDao.delete(packageName, userId)
            safeBumpVersion(BlacklistProvider.KEY_BLACKLIST_VERSION)
        }

    /** 整体替换黑名单（事务内先清空再写入）。 */
    suspend fun replaceBlacklist(list: List<FreeformBlacklistEntity>) =
        runWrite("replaceBlacklist") {
            database.withTransaction {
                freeformBlacklistDao.deleteAll()
                freeformBlacklistDao.insertLists(list)
            }
            safeBumpVersion(BlacklistProvider.KEY_BLACKLIST_VERSION)
        }

    suspend fun deleteAllBlacklist() =
        runWrite("deleteAllBlacklist") {
            freeformBlacklistDao.deleteAll()
            safeBumpVersion(BlacklistProvider.KEY_BLACKLIST_VERSION)
        }

    fun getAllBlacklist(): LiveData<List<FreeformBlacklistEntity>?> =
        freeformBlacklistDao.getAll()

    fun getAllBlacklistByFlow(): Flow<List<FreeformBlacklistEntity>?> =
        freeformBlacklistDao.getAllByFlow()

    /** 同步读取黑名单键（`packageName|userId`），必须在后台线程调用。失败返回 null。 */
    fun getAllBlacklistKeys(): List<String>? =
        try {
            freeformBlacklistDao.getAllWithUser().map { "${it.packageName}|${it.userId}" }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "getAllBlacklistKeys failed", e)
            null
        }

    /**
     * 同步查询黑名单，必须在后台线程或 Binder 线程调用。
     *
     * @return true 命中；false 明确未命中；**null 表示查询失败，结论未知**。
     *
     * 之前异常时直接返回 false，等于把“无法确认”当成“肯定不在黑名单”，
     * 于是黑名单应用在小窗入口被放行。现在把未知态显式传给调用方，
     * 由各入口按自己的策略决定放行还是拒绝（见 [isBlacklistedOrBlock]）。
     */
    fun isBlacklisted(packageName: String, userId: Int): Boolean? =
        try {
            freeformBlacklistDao.count(packageName, userId) > 0
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "isBlacklisted failed: pkg=$packageName userId=$userId", e)
            null
        }

    /**
     * 失败策略：**fail-closed**。
     *
     * 小窗/横屏这类会改变窗口管理状态的入口，宁可不响应也不能误放行黑名单应用。
     * 数据库故障是瞬时且罕见的，代价是可接受的；而误开小窗会直接暴露不该出现的界面。
     */
    fun isBlacklistedOrBlock(packageName: String, userId: Int): Boolean =
        isBlacklisted(packageName, userId) != false

    // ========== 名单变更通知（供其它进程的缓存失效）==========

    /**
     * 推进名单版本号。
     * SystemUI / launcher 等进程读取名单时会带版本号做缓存判断，
     * 版本号变化后它们的本地缓存立即失效，不必等 TTL 自然过期。
     * @param key [BlacklistProvider.KEY_BLACKLIST_VERSION] /
     *            [NotificationSettingsProvider.KEY_APP_LIST_VERSION]
     */
    fun bumpVersion(key: String) {
        val sp = app.getSharedPreferences("app_settings", Context.MODE_PRIVATE)
        // Shared across repository instances; apply publishes the value in memory
        // before notifying readers (disk persistence remains asynchronous).
        synchronized(VERSION_LOCK) {
            sp.edit { putLong(key, sp.getLong(key, 0L) + 1) }
        }
        val authority = when (key) {
            BlacklistProvider.KEY_BLACKLIST_VERSION -> BlacklistProvider.AUTHORITY
            NotificationSettingsProvider.KEY_APP_LIST_VERSION -> NotificationSettingsProvider.AUTHORITY
            else -> return
        }
        try {
            app.contentResolver.notifyChange(android.net.Uri.parse("content://$authority"), null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "List invalidation notification failed", e)
        }
    }

    /** 推进版本号的容错版：失败只记日志（名单已落库，缓存靠 TTL 也能最终失效）。 */
    fun safeBumpVersion(key: String) {
        try {
            bumpVersion(key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "bumpVersion failed: $key", e)
        }
    }

    /**
     * 所有写操作经全局串行锁（跨 Repository 实例）依次落库：
     * 快速勾选/取消、全选、排序保存即使来自不同 ViewModel 也不会在
     * IO 并行池里乱序执行，最终状态与操作顺序一致。
     * [CancellationException] 必须重新抛出，不能吞成 WriteReport，
     * 否则结构化并发被破坏、取消后还会继续推进版本号等副作用。
     */
    private suspend fun runWrite(tag: String, block: suspend () -> Unit): WriteReport {
        return withContext(Dispatchers.IO) {
            WRITE_MUTEX.withLock {
                try {
                    block()
                    WriteReport()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "$tag failed", e)
                    WriteReport(e)
                }
            }
        }
    }

    companion object {
        private const val TAG = "DatabaseRepository"
        private val VERSION_LOCK = Any()
        private val WRITE_MUTEX = Mutex()
    }
}

/**
 * 新增收藏的排序号：现有最大值 + 1（追加末尾），空名单从 0 开始。
 * 现有值全为负数（排序事务中途的 park 状态不应持久存在）时钳到 0，
 * 保证新序号不与任何已有项并列、且不为负。
 */
internal fun nextSortNum(existing: Collection<Int>): Int =
    maxOf(0, (existing.maxOrNull() ?: -1) + 1)
