package io.relimus.zflow.ui.floating_apps_sort

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import io.relimus.zflow.room.DatabaseRepository
import io.relimus.zflow.room.FreeFormAppsEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 悬浮窗应用排序页 ViewModel。
 *
 * 保存与清理未安装应用都经 [writeMutex] 串行执行并检查写入结果：
 * 失败通过 [saveError]/[cleanupError] 上报给界面提示/恢复，
 * 不再静默忽略（旧实现清理失败会让页面永久停在进度条）。
 */
class FloatingAppsSortModel(application: Application) : AndroidViewModel(application) {
    private val repository = DatabaseRepository(application)
    private val writeMutex = Mutex()

    private val _saveError = MutableLiveData<String?>(null)
    /** 排序保存失败提示；界面观察后 Toast 并恢复数据库顺序。 */
    val saveError: LiveData<String?> = _saveError

    private val _cleanupError = MutableLiveData<String?>(null)
    /** 清理未安装应用失败提示；界面观察后结束进度条并渲染现有列表。 */
    val cleanupError: LiveData<String?> = _cleanupError

    fun clearSaveError() {
        _saveError.value = null
    }

    fun clearCleanupError() {
        _cleanupError.value = null
    }

    fun getAllApps(): LiveData<List<FreeFormAppsEntity>?> {
        return repository.getAllFreeForm()
    }

    /**
     * 把拖动后的顺序整份写回（传副本，调用方后续改动不影响本次保存）。
     * [DatabaseRepository.updateFreeFormSort] 在同一事务里完成并校验快照；
     * 失败上报 [saveError]，界面据此恢复原顺序。
     */
    fun saveOrder(list: List<FreeFormAppsEntity>) {
        if (list.isEmpty()) return
        val snapshot = ArrayList(list)
        viewModelScope.launch {
            writeMutex.withLock {
                val report = try {
                    repository.updateFreeFormSort(snapshot)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "saveOrder failed", e)
                    null
                }
                if (report?.isSuccess != true) {
                    Log.w(TAG, "saveOrder rolled back", report?.error)
                    _saveError.value = "保存排序失败，已恢复原顺序"
                }
            }
        }
    }

    /**
     * 清理确证未安装的收藏。成功后 LiveData 回流新列表；
     * 失败上报 [cleanupError]，界面必须结束进度条并渲染现有列表，
     * 不能一直等一个不会再来的回流。
     */
    fun deleteNotInstall(notInstallList: List<FreeFormAppsEntity>) {
        if (notInstallList.isEmpty()) return
        val snapshot = ArrayList(notInstallList)
        viewModelScope.launch {
            writeMutex.withLock {
                val report = try {
                    repository.deleteMore(snapshot)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "deleteNotInstall failed", e)
                    null
                }
                if (report?.isSuccess != true) {
                    Log.w(TAG, "deleteNotInstall failed", report?.error)
                    _cleanupError.value = "清理未安装应用失败"
                }
            }
        }
    }

    private companion object {
        const val TAG = "FloatingAppsSortModel"
    }
}

/**
 * 排序比较（纯逻辑）：先按 sortNum，历史数据 sortNum 并列时再按
 * (packageName, userId) 定序，保证每次渲染顺序稳定、不随回流跳动。
 */
internal fun compareFreeFormApps(o1: FreeFormAppsEntity?, o2: FreeFormAppsEntity?): Int {
    val bySortNum = (o1?.sortNum ?: 0).compareTo(o2?.sortNum ?: 0)
    if (bySortNum != 0) return bySortNum
    val byPackage = (o1?.packageName ?: "").compareTo(o2?.packageName ?: "")
    if (byPackage != 0) return byPackage
    return (o1?.userId ?: 0).compareTo(o2?.userId ?: 0)
}

/** 按 [compareFreeFormApps] 排序的副本，不改入参。 */
internal fun sortedBySortNum(list: List<FreeFormAppsEntity>): List<FreeFormAppsEntity> =
    list.sortedWith { o1, o2 -> compareFreeFormApps(o1, o2) }
