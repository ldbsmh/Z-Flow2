package io.relimus.zflow.ui.floating

import android.content.Context
import android.content.pm.LauncherActivityInfo
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import com.github.promeg.pinyinhelper.Pinyin
import io.relimus.zflow.R
import io.relimus.zflow.systemapi.UserHandle
import io.relimus.zflow.service.FreeformRequestHandler
import io.relimus.zflow.utils.PinyinKeys

class AllAppsAdapter(
    private val context: Context,
    private val allAppsList: ArrayList<LauncherActivityInfo>,
    private val callback: ChooseAppFloatingView.ClickListener,
    // 列表构建时一次性取回的黑名单快照（"pkg|userId"）。
    // 点击回调在主线程，不能再去查 Room（MyDatabase 已移除 allowMainThreadQueries）。
    private val blacklistedKeys: Set<String> = emptySet()
) : RecyclerView.Adapter<AllAppsAdapter.ViewHolder>() {


    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: ImageView = itemView.findViewById(R.id.imageView_icon)
        val click: View = itemView.findViewById(R.id.view_click)
        val appName: TextView = itemView.findViewById(R.id.textView_appName)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        return ViewHolder(
            LayoutInflater.from(parent.context).inflate(
                R.layout.item_floating,
                parent,
                false
            )
        )
    }

    override fun getItemCount(): Int = allAppsList.size

    override fun onViewRecycled(holder: ViewHolder) {
        Glide.with(holder.icon).clear(holder.icon)
        holder.click.setOnClickListener(null)
        holder.click.setOnLongClickListener(null)
        super.onViewRecycled(holder)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        // 先清掉复用行残留的监听与旧 Glide 请求，再按本次数据重设；
        // 本列表无长按动作，长按监听每次都清。
        holder.click.setOnClickListener(null)
        holder.click.setOnLongClickListener(null)
        holder.click.isLongClickable = false
        Glide.with(holder.icon).clear(holder.icon)
        holder.icon.setImageDrawable(null)

        val info = allAppsList[position]
        val applicationInfo = info.applicationInfo
        val packageName = applicationInfo.packageName
        val activityName = info.name
        try {
            Glide.with(context)
                .load(applicationInfo.loadIcon(context.packageManager))
                .placeholder(android.R.drawable.sym_def_app_icon)
                .error(android.R.drawable.sym_def_app_icon)
                .transition(DrawableTransitionOptions.withCrossFade())
                .into(holder.icon)
            holder.appName.text = info.label
            holder.click.isClickable = true
            holder.click.setOnClickListener {
                // 用绑定时捕获的 info，不用 position 回查列表（数据变化后 position 可能已指向别的应用）。
                val userId = UserHandle.getUserId(info.user, applicationInfo.uid)

                // 黑名单判定走列表构建时取好的内存快照：
                // 点击回调在主线程，直接查 Room 会抛 "Cannot access database on the main thread"，
                // 旧实现在 catch 里返回 null 后被误判为「已拉黑」，导致侧边栏点任何应用都报黑名单。
                if ("$packageName|$userId" in blacklistedKeys) {
                    Toast.makeText(context, context.getString(R.string.app_blacklisted), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }

                // 交给 NcWindowBackend 直接发 COMMAND 广播给 system_server：
                // 不经过任何应用内 Service 组件，避免组件启动被后台限制拦截。
                // 必须异步：create() 内部要查 Room，主线程查库会抛异常并被 fail-closed 拒绝。
                FreeformRequestHandler.launchAsync(
                    context = context,
                    packageName = packageName,
                    activityName = activityName,
                    userId = userId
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
        } catch (_: Exception) {
            // 图标/信息加载失败（应用刚卸载等）：清干净复用行，
            // 绝不留着上一个应用的图标和点击监听误启动旧应用。
            Glide.with(holder.icon).clear(holder.icon)
            holder.icon.setImageDrawable(null)
            holder.appName.text = info.label?.toString()?.ifEmpty { packageName } ?: packageName
            holder.click.setOnClickListener(null)
            holder.click.setOnLongClickListener(null)
            holder.click.isClickable = false
            holder.click.isLongClickable = false
        }
    }

    fun getIndex(str: String?): Int {
        if (str.isNullOrEmpty()) return -1
        // 与 ChooseAppFloatingView 的拼音排序共用 PinyinKeys：空标签归 "#" 桶、
        // 小写拉丁首字母统一大写、拼音库返回空串也不越界。
        for (i in allAppsList.indices) {
            if (PinyinKeys.bucket(allAppsList[i].label) { c -> Pinyin.toPinyin(c) } == str) {
                return i
            }
        }
        return -1
    }
}