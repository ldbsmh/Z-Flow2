package io.relimus.zflow.ui.permission

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.View
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import io.relimus.zflow.R
import io.relimus.zflow.app.ZFlow
import io.relimus.zflow.databinding.ActivityPermissionBinding
import io.relimus.zflow.ui.splash.SplashActivity
import io.relimus.zflow.utils.ModuleStatus
import io.relimus.zflow.utils.PermissionGate
import io.relimus.zflow.utils.PermissionUtils
import io.relimus.zflow.service.KeepAliveService


class PermissionActivity : AppCompatActivity(), View.OnClickListener {

    private lateinit var binding: ActivityPermissionBinding
    private lateinit var accessibilityRFAR: ActivityResultLauncher<Intent>
    private lateinit var overlayRFAR: ActivityResultLauncher<Intent>

    override fun onCreate(savedInstanceState: Bundle?) {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        super.onCreate(savedInstanceState)
        binding = ActivityPermissionBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        title = getString(R.string.label_permission)

        accessibilityRFAR = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            checkKeepAliveService()
        }
        overlayRFAR = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            checkOverlayPermission()
        }

        binding.content.materialCardViewOverlayInfo.setOnClickListener(this)
        binding.content.materialCardViewXposedInfo.setOnClickListener(this)
        binding.content.materialCardViewAccessibilityInfo.setOnClickListener(this)

        checkPermission()

        binding.fab.setOnClickListener {
            if (ModuleStatus.lastState == ModuleStatus.State.CHECKING) {
                // 引擎探活还没回来时不要误报「缺权限」，等结果或再点一次。
                checkPermission()
                Snackbar
                    .make(binding.root, getString(R.string.module_status_checking), Snackbar.LENGTH_SHORT)
                    .setAnchorView(binding.fab)
                    .show()
            } else if (checkPermission()) {
                startActivity(Intent(this, SplashActivity::class.java))
                finish()
            } else {
                // 侧边栏已打开且无障碍是其保活必需项却未开启时，
                // 给明确提示而不是笼统的「缺权限」。
                val message = if (isAccessibilityRequired() &&
                    !PermissionUtils.isAccessibilitySettingsOn(this)
                ) {
                    R.string.require_accessibility
                } else {
                    R.string.no_permission
                }
                Snackbar
                    .make(binding.root, getString(message), Snackbar.LENGTH_SHORT)
                    .setAnchorView(binding.fab)
                    .show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 从 LSPosed / 系统设置回来后复查全部状态，含引擎探活。
        checkPermission()
    }

    /**
     * 无障碍是否必需：只有侧边栏已打开且保活模式为无障碍时才必需。
     * 侧边栏关闭（首次安装默认）时不索要无障碍，也不卡进主界面的门。
     */
    private fun isAccessibilityRequired(): Boolean {
        val sp = getSharedPreferences(ZFlow.APP_SETTINGS_NAME, MODE_PRIVATE)
        return PermissionGate.accessibilityRequired(
            sidebarEnabled = sp.getBoolean("show_floating", false),
            accessibilityMode = sp.getInt("service_type", KeepAliveService.SERVICE_TYPE) ==
                KeepAliveService.SERVICE_TYPE,
        )
    }

    private fun checkPermission(): Boolean {
        val xposedActive = checkXposedPermission()
        // 放行只在侧边栏需要无障碍保活时才纳入无障碍状态；
        // 侧边栏关闭时无障碍卡隐藏、不提示、不卡门。
        val accessibilityEnabled = checkKeepAliveService()
        val overlayGranted = checkOverlayPermission()

        return PermissionGate.canProceed(
            xposedActive = xposedActive,
            overlayGranted = overlayGranted,
            accessibilityEnabled = accessibilityEnabled,
            accessibilityRequired = isAccessibilityRequired(),
        )
    }

    private fun checkOverlayPermission(): Boolean {
        val result = PermissionUtils.checkOverlayPermission(this)
        if (result) {
            binding.content.infoOverlayBg.setBackgroundColor(getColor(R.color.success_color))
            binding.content.imageViewOverlayService.setImageDrawable(AppCompatResources.getDrawable(this, R.drawable.ic_done))
            binding.content.textViewOverlayServiceInfo.text = getString(R.string.overlay_start)
        } else {
            binding.content.infoOverlayBg.setBackgroundColor(getColor(R.color.warn_color))
            binding.content.imageViewOverlayService.setImageDrawable(AppCompatResources.getDrawable(this, R.drawable.ic_error_white))
            binding.content.textViewOverlayServiceInfo.text = getString(R.string.overlay_no_start)
        }
        return result
    }

    private fun checkKeepAliveService(): Boolean {
        val enabled = PermissionUtils.isAccessibilitySettingsOn(this)
        val running = KeepAliveService.isServiceRunning
        if (!isAccessibilityRequired()) {
            binding.content.materialCardViewAccessibilityInfo.visibility = View.GONE
            return enabled
        }
        binding.content.materialCardViewAccessibilityInfo.visibility = View.VISIBLE
    
        when {
            enabled && running -> {
                binding.content.infoAccessibilityBg.setBackgroundColor(getColor(R.color.success_color))
                binding.content.imageViewAccessibilityService.setImageDrawable(
                    AppCompatResources.getDrawable(this, R.drawable.ic_done)
                )
                binding.content.textViewAccessibilityServiceInfo.text =
                    getString(R.string.accessibility_start)
            }
    
            enabled -> {
                binding.content.infoAccessibilityBg.setBackgroundColor(getColor(R.color.warn_color))
                binding.content.imageViewAccessibilityService.setImageDrawable(
                    AppCompatResources.getDrawable(this, R.drawable.ic_error_white)
                )
                binding.content.textViewAccessibilityServiceInfo.text =
                    getString(R.string.accessibility_authorized_not_running)
            }
    
            else -> {
                binding.content.infoAccessibilityBg.setBackgroundColor(getColor(R.color.warn_color))
                binding.content.imageViewAccessibilityService.setImageDrawable(
                    AppCompatResources.getDrawable(this, R.drawable.ic_error_white)
                )
                binding.content.textViewAccessibilityServiceInfo.text =
                    getString(R.string.accessibility_no_start)
            }
        }
        return enabled
    }
    
    /**
     * 多信号判定（引擎探活为主、自注入为辅，见 ModuleStatus）。
     * 同步返回当前已知结果供放行判定；探活回来后异步刷新卡片，
     * 之后再点 fab 时 lastState 已是最终结果。
     */
    private fun checkXposedPermission(): Boolean {
        ModuleStatus.check(this) { state -> renderModuleStatus(state) }
        return ModuleStatus.isModuleActive(ModuleStatus.lastState)
    }

    private fun renderModuleStatus(state: ModuleStatus.State) {
        if (isDestroyed) return
        val (colorRes, iconRes, textRes) = when (state) {
            ModuleStatus.State.ENGINE_CONNECTED -> Triple(
                R.color.success_color, R.drawable.ic_done,
                R.string.module_status_engine_connected,
            )
            ModuleStatus.State.ENGINE_NOT_READY -> Triple(
                R.color.warn_color, R.drawable.ic_error_white,
                R.string.module_status_engine_not_ready,
            )
            ModuleStatus.State.XPOSED_ACTIVE -> Triple(
                R.color.warn_color, R.drawable.ic_error_white,
                R.string.module_status_xposed_active_engine_offline,
            )
            ModuleStatus.State.CHECKING -> Triple(
                R.color.warn_color, R.drawable.ic_error_white,
                R.string.module_status_checking,
            )
            ModuleStatus.State.INACTIVE -> Triple(
                R.color.warn_color, R.drawable.ic_error_white,
                R.string.xposed_no_start,
            )
        }
        binding.content.xposedInfoBg.setBackgroundColor(getColor(colorRes))
        binding.content.imageViewXposedService.setImageDrawable(
            AppCompatResources.getDrawable(this, iconRes)
        )
        binding.content.textViewServiceXposedInfo.text = getString(textRes)
        if (state == ModuleStatus.State.ENGINE_CONNECTED) {
            binding.content.textViewServiceXposedInfo.requestFocus()
        }
    }

    override fun onClick(v: View) {
        when(v.id) {
            R.id.materialCardView_xposed_info -> {
                MaterialAlertDialogBuilder(this).apply {
                    setTitle(getString(R.string.warn))
                    setMessage(getString(R.string.xposed_permission_intro))
                    setPositiveButton(getString(R.string.done)) {_, _ ->}
                    setCancelable(false)
                    create().show()
                }
            }
            R.id.materialCardView_accessibility_info -> {
                accessibilityRFAR.launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
            R.id.materialCardView_overlay_info -> {
                overlayRFAR.launch(Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    "package:$packageName".toUri()
                ))
            }
        }
    }
}