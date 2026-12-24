package io.relimus.zflow.ui.floating_apps_sort

import android.content.pm.LauncherApps
import android.os.Bundle
import android.os.UserHandle
import android.os.UserManager
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.relimus.zflow.R
import io.relimus.zflow.databinding.ActivityFloatingAppsSortBinding
import io.relimus.zflow.room.FreeFormAppsEntity
import io.relimus.zflow.utils.InstallState
import io.relimus.zflow.utils.PackageUtils
import io.relimus.zflow.utils.cast

/**
 * 悬浮窗应用排序。
 *
 * 排序模型：列表里的每一项就是一个 (packageName, userId)，sortNum 是这一项的
 * 位置序号，拖动结束后整体重排并写回。
 *
 * Adapter 与 ItemTouchHelper 只在 onCreate 建一次、attach 一次；
 * LiveData 每次回流只经 [AppsSortRecyclerAdapter.submitList] 更新数据，
 * 不再重建 Adapter/重复 attach（旧实现每次回流都叠加一个 Helper 从不 detach）。
 * 保存传列表副本且检查结果：失败提示并恢复数据库顺序；清理未安装应用
 * 失败也结束进度条并渲染现有列表，不永久停在进度条。
 */
class FloatingAppsSortActivity : AppCompatActivity() {

    private lateinit var viewModel: FloatingAppsSortModel
    private lateinit var binding: ActivityFloatingAppsSortBinding
    private lateinit var adapter: AppsSortRecyclerAdapter

    private var firstInit = true

    /** 数据库最近一次回流的顺序（保存失败时据此恢复界面）。 */
    private var lastDbList: List<FreeFormAppsEntity> = emptyList()

    private var dragging = false

    /** 拖动期间到达的回流先暂存，拖动结束后再决定是否应用。 */
    private var pendingList: List<FreeFormAppsEntity>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFloatingAppsSortBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar?.title = getString(R.string.label_sort_apps)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        viewModel = ViewModelProvider(this)[FloatingAppsSortModel::class.java]

        val launcherApps: LauncherApps = getSystemService(LAUNCHER_APPS_SERVICE).cast()
        val userManager = getSystemService(USER_SERVICE).cast<UserManager>()
        val userHandleMap = HashMap<Int, UserHandle>()
        userManager.userProfiles.forEach {
            userHandleMap[io.relimus.zflow.systemapi.UserHandle.getUserId(it)] = it
        }

        adapter = AppsSortRecyclerAdapter(packageManager)
        binding.recyclerApps.layoutManager = LinearLayoutManager(this)
        binding.recyclerApps.adapter = adapter
        ItemTouchHelper(dragCallback()).attachToRecyclerView(binding.recyclerApps)

        viewModel.saveError.observe(this) { message ->
            if (message != null) {
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                renderList(lastDbList, force = true)
                viewModel.clearSaveError()
            }
        }
        viewModel.cleanupError.observe(this) { message ->
            if (message != null) {
                // 清理失败不会有 LiveData 回流：必须在这里结束进度条并渲染，
                // 否则页面永久停在进度条。
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                hideProgress()
                renderList(lastDbList, force = true)
                viewModel.clearCleanupError()
            }
        }

        viewModel.getAllApps().observe(this) { list ->
            val sorted = sortedBySortNum(list.orEmpty())
            lastDbList = sorted

            if (firstInit) {
                firstInit = false
                val noInstallAppsList = sorted.filter {
                    shouldRemove(it, userHandleMap, launcherApps, userManager)
                }
                if (noInstallAppsList.isNotEmpty()) {
                    // 清理成功后 LiveData 会再次回调，那时再渲染列表；
                    // 清理失败由 cleanupError 观察者结束进度条并渲染。
                    viewModel.deleteNotInstall(noInstallAppsList)
                    return@observe
                }
            }

            hideProgress()
            renderList(sorted)
        }
    }

    /**
     * 是否确证未安装、应删除收藏。只有 NOT_INSTALLED 才删：
     * 拿不到目标用户 handle（绝不拿主用户冒充查询）、用户锁定/暂停
     * （quiet mode）、PM 瞬时异常都按 UNKNOWN 保守保留。
     * 当前用户判断用 [PackageUtils.currentUserId] 而非写死 0：
     * 当前用户非 0 时，userId==0 的收藏走 PM 分支必然查不到而误删。
     */
    private fun shouldRemove(
        entity: FreeFormAppsEntity,
        userHandleMap: Map<Int, UserHandle>,
        launcherApps: LauncherApps,
        userManager: UserManager
    ): Boolean {
        val state = if (entity.userId == PackageUtils.currentUserId()) {
            // PackageManager 只能查当前用户；收藏属于其它用户时不能走这条路。
            PackageUtils.installState(entity.packageName, packageManager)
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
        return PackageUtils.shouldRemoveFavorite(state)
    }

    private fun hideProgress() {
        binding.progress.isIndeterminate = false
        binding.progress.visibility = View.GONE
    }

    /**
     * 把数据库顺序渲染到列表。拖动中先暂存，避免回流打断拖动；
     * 与当前展示顺序相同（多为自己保存后的回流）时跳过，避免无谓重绑。
     */
    private fun renderList(list: List<FreeFormAppsEntity>, force: Boolean = false) {
        if (dragging) {
            pendingList = list
            return
        }
        if (!force && adapter.currentList().map { it.packageName to it.userId } ==
            list.map { it.packageName to it.userId }
        ) {
            return
        }
        adapter.submitList(list)
    }

    private fun dragCallback(): ItemTouchHelper.Callback =
        object : ItemTouchHelper.Callback() {
            override fun getMovementFlags(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder
            ): Int {
                val dragFlags = ItemTouchHelper.UP or ItemTouchHelper.DOWN
                return makeMovementFlags(dragFlags, NO_SWIPE)
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                // 由适配器维护自己的数据源，这里只做位置交换
                return (recyclerView.adapter as? AppsSortRecyclerAdapter)?.moveItem(
                    viewHolder.bindingAdapterPosition,
                    target.bindingAdapterPosition
                ) ?: false
            }

            override fun isLongPressDragEnabled(): Boolean = true

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit

            override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(viewHolder, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) dragging = true
            }

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                dragging = false
                // 拖动结束后一次性写回整份顺序（副本）：
                // Repository 在单个事务内先校验快照、再整份写回新顺序，
                // 保存失败由 saveError 观察者提示并恢复数据库顺序。
                val sortAdapter = recyclerView.adapter as? AppsSortRecyclerAdapter ?: return
                viewModel.saveOrder(sortAdapter.currentList())
                // 拖动期间暂存的回流：仅当成员集合变了（外部增删）才应用，
                // 只是顺序不同多半是保存前的旧顺序，应用它会把界面打回拖动前。
                pendingList?.let { pending ->
                    pendingList = null
                    val pendingKeys = pending.map { it.packageName to it.userId }.toSet()
                    val currentKeys = sortAdapter.currentList()
                        .map { it.packageName to it.userId }.toSet()
                    if (pendingKeys != currentKeys) renderList(pending, force = true)
                }
            }
        }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private companion object {
        const val NO_SWIPE = 0
    }

    class AppsComparable : Comparator<FreeFormAppsEntity> {
        override fun compare(o1: FreeFormAppsEntity?, o2: FreeFormAppsEntity?): Int =
            compareFreeFormApps(o1, o2)
    }
}
