package io.relimus.zflow.ui.floating

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.UserHandle
import android.os.UserManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import io.relimus.zflow.R
import io.relimus.zflow.ui.floating_apps_sort.FloatingAppsSortActivity
import io.relimus.zflow.ui.choose_apps.ChooseAppsActivity
import io.relimus.zflow.room.FreeFormAppsEntity
import io.relimus.zflow.utils.PackageUtils
import io.relimus.zflow.utils.cast
import io.relimus.zflow.service.FreeformRequestHandler

/**
 * @author sunshine
 * @date 2021/3/7
 * 选择应用侧边栏适配器
 */
class ChooseAppFloatingAdapter(
    private val context: Context,
    private val apps: List<FreeFormAppsEntity>?,
    private val callback: ChooseAppFloatingView.ClickListener,
    private val allAppsCallback: ChooseAppFloatingView.ClickListener
) : RecyclerView.Adapter<ChooseAppFloatingAdapter.ViewHolder>() {

    private lateinit var launcherApps: LauncherApps
    private val userHandleMap = HashMap<Int, UserHandle>()

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = itemView.findViewById(R.id.imageView_icon)
        val click: View = itemView.findViewById(R.id.view_click)
        val appName: TextView = itemView.findViewById(R.id.textView_appName)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val userManager = context.getSystemService(Context.USER_SERVICE).cast<UserManager>()
        launcherApps = context.getSystemService(Context.LAUNCHER_APPS_SERVICE).cast()

        userManager.userProfiles.forEach {
            userHandleMap[io.relimus.zflow.systemapi.UserHandle.getUserId(it)] = it
        }

        return ViewHolder(
            LayoutInflater.from(parent.context).inflate(
                R.layout.item_floating,
                parent,
                false
            )
        )
    }

    override fun getItemCount(): Int {
        //2021.07.25更新，新增展示最小化的应用
        return apps?.size?.plus(2)!!
    }

    override fun onViewRecycled(holder: ViewHolder) {
        Glide.with(holder.icon).clear(holder.icon)
        holder.click.setOnClickListener(null)
        holder.click.setOnLongClickListener(null)
        super.onViewRecycled(holder)
    }

    /** 复用行清残留：旧 Glide 请求、click 与 long-click 监听全部先清，再按分支重设。 */
    private fun clearHolder(holder: ViewHolder) {
        Glide.with(holder.icon).clear(holder.icon)
        holder.icon.setImageDrawable(null)
        holder.click.setOnClickListener(null)
        holder.click.setOnLongClickListener(null)
        holder.click.isLongClickable = false
    }

    @SuppressLint("SetTextI18n")
    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        // 每次绑定先清残留：头部/尾部行若不清长按，复用自应用行时会残留
        // 「长按进排序页」；setImageResource 也不会取消在途的 Glide 请求，
        // 旧图标晚到会盖掉头部/尾部图标。
        clearHolder(holder)
        //2021.07.15优化了选择应用界面的样式，增加了应用名称显示，所有应用移动到了最上面，新增编辑应用
        when (position) {
            0 -> {
                holder.icon.setImageResource(R.drawable.ic_all)
                holder.appName.text = context.getString(R.string.all_apps)
                holder.click.isClickable = true
                holder.click.setOnClickListener {
                    allAppsCallback.onClick()
                }
            }

            apps!!.size + 1 -> {
                holder.icon.setImageResource(R.drawable.ic_add)
                holder.appName.text = context.getString(R.string.edit_apps)
                holder.click.isClickable = true
                holder.click.setOnClickListener {
                    context.startActivity(Intent(context, ChooseAppsActivity::class.java).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                    callback.onClick()
                }
            }
            else -> {
                val entity = apps[position - 1]
                val packageName = entity.packageName
                try {
                    // 安全取 handle：缺失时仅当前用户可回退 myUserHandle，
                    // 其它用户拿不到就按不可用展示，绝不拿主用户 handle 冒充后误判。
                    val userHandle = PackageUtils.resolveUserHandle(userHandleMap, entity.userId)
                        ?: throw PackageManager.NameNotFoundException(packageName)
                    val appInfo = launcherApps.getApplicationInfo(packageName, 0, userHandle)
                    // queryIntentActivities 只能解析主用户，工作资料应用必须按用户走 LauncherApps
                    val activityName = launcherApps.getActivityList(packageName, userHandle)
                        .firstOrNull()?.componentName?.className ?: ""
                    Glide.with(context)
                        .load(appInfo.loadIcon(context.packageManager))
                        .placeholder(android.R.drawable.sym_def_app_icon)
                        .error(android.R.drawable.sym_def_app_icon)
                        .transition(DrawableTransitionOptions.withCrossFade())
                        .into(holder.icon)
                    holder.appName.text = getLabel(appInfo, entity.userId)
                    holder.click.isClickable = true
                    holder.click.setOnClickListener {
                        // 直接转发到 system_server 的引擎，不经过应用内 Service 组件。
                        // 走异步入口：create() 内部查 Room，主线程查库会失败并被拒绝。
                        FreeformRequestHandler.launchAsync(
                            context = context,
                            packageName = packageName,
                            activityName = activityName,
                            userId = entity.userId
                        ) { launched ->
                            if (launched) {
                                callback.onClick()
                            } else {
                                Toast.makeText(
                                    context,
                                    context.getString(R.string.freeform_start_failed),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                    //长按进入排序界面
                    holder.click.setOnLongClickListener {
                        // 长按只负责打开排序页并收起悬浮窗，
                        // 原本这里还会 startService 把自己当小窗内容打开（无意义且会失败）。
                        context.startActivity(Intent(context, FloatingAppsSortActivity::class.java).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
                        callback.onClick()
                        true
                    }
                } catch (_: Exception) {
                    // 应用不可用（未安装/用户锁定/拿不到 handle）：清掉图标与
                    // click、long-click 全部监听，避免点击误启动旧应用、
                    // 长按残留进排序页。这里只影响展示，不删除收藏。
                    clearHolder(holder)
                    holder.appName.text = packageName
                    holder.click.isClickable = false
                }
            }
        }

    }

    private fun getLabel(applicationInfo: ApplicationInfo, userId: Int): CharSequence {
        return if (userId == 0) {
            context.packageManager.getApplicationLabel(applicationInfo)
        } else {
            "${context.packageManager.getApplicationLabel(applicationInfo)}-${context.getString(R.string.fenshen)}${userId}"
        }
    }
}