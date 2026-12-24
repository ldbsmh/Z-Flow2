package io.relimus.zflow.ui.floating_apps_sort

import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.UserHandle
import android.os.UserManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.appcompat.widget.AppCompatTextView
import androidx.appcompat.widget.SwitchCompat
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import io.relimus.zflow.R
import io.relimus.zflow.room.FreeFormAppsEntity
import io.relimus.zflow.utils.PackageUtils
import io.relimus.zflow.utils.cast
import kotlinx.coroutines.CancellationException

/**
 * 小窗应用排序列表。
 *
 * Adapter 只建一次，数据经 [submitList] 整体替换（内部拷贝，不持有
 * 外部可变列表的活引用）；[moveItem] 只动内部列表，拖动结束后由
 * Activity 调用 [currentList] 拿到副本一次性落库。
 */
class AppsSortRecyclerAdapter(
    private val pm: PackageManager
) : RecyclerView.Adapter<AppsSortRecyclerAdapter.ViewHolder>() {

    private val items = ArrayList<FreeFormAppsEntity>()

    private var context: Context? = null
    private var launcherApps: LauncherApps? = null

    /** 每次重建列表时刷新：拖动结束后以这里的数据（含新序号）写库。 */
    private val userHandleMap = HashMap<Int, UserHandle>()

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val view: View = itemView.findViewById(R.id.view_app_click)
        val icon: ImageView = itemView.findViewById(R.id.imageView_app_icon)
        val name: AppCompatTextView = itemView.findViewById(R.id.textView_app_name)
        val switch: SwitchCompat = itemView.findViewById(R.id.switch_app)
    }

    /** 整体替换展示数据（拷贝入参，外部列表后续增删不影响这里）。 */
    @android.annotation.SuppressLint("NotifyDataSetChanged")
    fun submitList(newItems: List<FreeFormAppsEntity>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    /** 当前顺序的副本：保存时传副本，拖动/回流改内部列表不会污染已提交的保存。 */
    fun currentList(): List<FreeFormAppsEntity> = ArrayList(items)


    /** 交换两项位置；失败（位置越界）返回 false。 */
    fun moveItem(from: Int, to: Int): Boolean {
        if (from !in items.indices || to !in items.indices) return false
        val moved = items.removeAt(from)
        items.add(to, moved)
        notifyItemMoved(from, to)
        return true
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val ctx = parent.context
        context = ctx
        launcherApps = ctx.getSystemService(Context.LAUNCHER_APPS_SERVICE).cast()
        val userManager = ctx.getSystemService(Context.USER_SERVICE).cast<UserManager>()
        userHandleMap.clear()
        userManager.userProfiles.forEach {
            userHandleMap[io.relimus.zflow.systemapi.UserHandle.getUserId(it)] = it
        }
        return ViewHolder(LayoutInflater.from(ctx).inflate(R.layout.item_app, parent, false))
    }

    override fun getItemCount(): Int = items.size

    override fun onViewRecycled(holder: ViewHolder) {
        Glide.with(holder.icon).clear(holder.icon)
        holder.view.setOnClickListener(null)
        holder.view.setOnLongClickListener(null)
        holder.switch.setOnCheckedChangeListener(null)
        super.onViewRecycled(holder)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val entity = items[position]
        // 每次绑定先清残留：旧 Glide 请求、click/long-click、开关监听。
        // 本列表靠拖动排序、无点击动作，监听清掉后不再重设。
        Glide.with(holder.icon).clear(holder.icon)
        holder.icon.setImageDrawable(null)
        holder.view.setOnClickListener(null)
        holder.view.setOnLongClickListener(null)
        holder.view.isClickable = false
        holder.view.isLongClickable = false
        holder.switch.setOnCheckedChangeListener(null)

        val ctx = context
        // 安全取 handle：拿不到目标用户的 handle 时不拿主用户冒充查询，
        // 直接按不可用展示（不删数据）；更不能直接 return 留着复用行的旧内容。
        val userHandle = PackageUtils.resolveUserHandle(userHandleMap, entity.userId)
        val applicationInfo = if (ctx == null || userHandle == null) {
            null
        } else {
            try {
                launcherApps?.getApplicationInfo(entity.packageName, 0, userHandle)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }

        if (ctx == null || applicationInfo == null) {
            // 应用可能刚被卸载/用户锁定：显示包名并清干净，避免整个列表绑定崩溃
            // 或残留上一个应用的图标与勾选态。
            holder.name.text = entity.packageName
            holder.switch.isChecked = false
            return
        }

        Glide.with(ctx)
            .load(applicationInfo.loadIcon(ctx.packageManager))
            .placeholder(android.R.drawable.sym_def_app_icon)
            .error(android.R.drawable.sym_def_app_icon)
            .transition(DrawableTransitionOptions.withCrossFade())
            .into(holder.icon)

        holder.name.text = if (entity.userId == 0) {
            applicationInfo.loadLabel(ctx.packageManager)
        } else {
            "${applicationInfo.loadLabel(ctx.packageManager)}-分身${entity.userId}"
        }
        holder.switch.isChecked = true
    }
}
