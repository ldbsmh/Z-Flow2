package io.relimus.zflow.ui.main

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import io.relimus.zflow.R
import io.relimus.zflow.app.ZFlow
import io.relimus.zflow.databinding.FragmentHomeBinding
import io.relimus.zflow.ui.permission.PermissionActivity
import io.relimus.zflow.service.KeepAliveService
import io.relimus.zflow.utils.ModuleStatus
import io.relimus.zflow.utils.PermissionUtils
import io.relimus.zflow.utils.cast

class HomeFragment : Fragment(), View.OnClickListener {

    private var _binding: FragmentHomeBinding? = null

    private val binding get() = _binding!!

    private lateinit var accessibilityRFAR: ActivityResultLauncher<Intent>
    private lateinit var sp: SharedPreferences
    private var moduleState: ModuleStatus.State = ModuleStatus.State.CHECKING

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root

    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        sp = requireContext().getSharedPreferences(ZFlow.APP_SETTINGS_NAME, Context.MODE_PRIVATE)
        refreshModuleStatus()
        checkAccessibilityPermission()
        renderDeviceInfo()
        accessibilityRFAR = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            checkAccessibilityPermission()
        }

        binding.materialCardViewXposedInfo.setOnClickListener(this)
        binding.materialCardViewAccessibilityInfo.setOnClickListener(this)
        binding.buttonPermission.setOnClickListener(this)
    }

    override fun onResume() {
        super.onResume()

        // 从 LSPosed 启用模块/重启引擎后回来必须复查，旧实现只在
        // onViewCreated 查一次自 hook，状态永远停在首次结果。
        refreshModuleStatus()
        checkAccessibilityPermission()
    }

    private fun checkAccessibilityPermission() {
        // 无障碍只是侧边栏的保活方式：侧边栏关闭时不提示、不索要，
        // 核心功能（通知小窗/长按/上滑）不依赖它。
        if (!sp.getBoolean("show_floating", false)) {
            binding.materialCardViewAccessibilityInfo.visibility = View.GONE
            return
        }
        val enabled = PermissionUtils.isAccessibilitySettingsOn(requireContext())
        val running = KeepAliveService.isServiceRunning
    
        when (sp.getInt("service_type", KeepAliveService.SERVICE_TYPE)) {
            KeepAliveService.SERVICE_TYPE -> {
                when {
                    enabled && running -> {
                        binding.materialCardViewAccessibilityInfo.visibility = View.GONE
                    }
    
                    enabled -> {
                        binding.materialCardViewAccessibilityInfo.visibility = View.VISIBLE
                        binding.infoAccessibilityBg.setBackgroundColor(
                            ContextCompat.getColor(requireContext(), R.color.warn_color)
                        )
                        binding.imageViewAccessibilityService.setImageDrawable(
                            AppCompatResources.getDrawable(requireContext(), R.drawable.ic_error_white)
                        )
                        binding.textViewAccessibilityServiceInfo.text =
                            getString(R.string.accessibility_authorized_not_running)
                    }
    
                    else -> {
                        binding.materialCardViewAccessibilityInfo.visibility = View.VISIBLE
                        binding.infoAccessibilityBg.setBackgroundColor(
                            ContextCompat.getColor(requireContext(), R.color.warn_color)
                        )
                        binding.imageViewAccessibilityService.setImageDrawable(
                            AppCompatResources.getDrawable(requireContext(), R.drawable.ic_error_white)
                        )
                        binding.textViewAccessibilityServiceInfo.text =
                            getString(R.string.accessibility_no_start)
                    }
                }
            }
    
            else -> {
                binding.materialCardViewAccessibilityInfo.visibility = View.GONE
            }
        }
    }
    
    /**
     * 多信号判定（引擎探活为主、自注入为辅，见 ModuleStatus），
     * 异步回调回主线程渲染；视图已销毁时丢弃结果。
     */
    private fun refreshModuleStatus() {
        ModuleStatus.check(requireContext()) { state ->
            if (_binding == null) return@check
            moduleState = state
            renderModuleStatus(state)
        }
    }

    private fun renderModuleStatus(state: ModuleStatus.State) {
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
        binding.infoXposedBg.setBackgroundColor(ContextCompat.getColor(requireContext(), colorRes))
        binding.imageViewXposedService.setImageDrawable(
            AppCompatResources.getDrawable(requireContext(), iconRes)
        )
        binding.textViewXposedServiceInfo.text = getString(textRes)
        if (state == ModuleStatus.State.ENGINE_CONNECTED) {
            binding.textViewXposedServiceInfo.requestFocus()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    override fun onClick(v: View) {
        when(v.id) {
            R.id.materialCardView_xposed_info -> {
                when (moduleState) {
                    ModuleStatus.State.ENGINE_CONNECTED ->
                        Snackbar.make(
                            binding.root,
                            getString(R.string.module_status_engine_connected),
                            Snackbar.LENGTH_SHORT,
                        ).show()
                    ModuleStatus.State.CHECKING ->
                        Snackbar.make(
                            binding.root,
                            getString(R.string.module_status_checking),
                            Snackbar.LENGTH_SHORT,
                        ).show()
                    // 引擎未就绪 / 已激活但引擎未连 / 未检测到激活：
                    // 都指向同一件事——确认 LSPosed 勾选系统框架并重启，
                    // 同时触发一次复查，点击本身也能刷新状态。
                    else -> {
                        refreshModuleStatus()
                        MaterialAlertDialogBuilder(requireContext()).apply {
                            setTitle(getString(R.string.warn))
                            setMessage(getString(R.string.try_to_init_xposed))
                            create().show()
                        }
                    }
                }
            }
            R.id.materialCardView_accessibility_info -> {
                MaterialAlertDialogBuilder(requireContext()).apply {
                    setTitle(getString(R.string.warn))
                    setMessage(getString(R.string.home_accessibility_warn_message))
                    setPositiveButton(getString(R.string.go_to_start_accessibility)) { _, _ ->
                        accessibilityRFAR.launch(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                    setNegativeButton(getString(R.string.go_to_change_service_type)) { _, _ ->
                        (requireActivity().cast<MainActivity>()).changeToSetting()
                    }
                    create().show()
                }
            }

            R.id.button_permission -> {
                startActivity(Intent(requireContext(), PermissionActivity::class.java))
            }
        }
    }

    /** 填充设备信息卡：厂商 / 型号 / Android 版本 / 开发代号 / API 级别 */
    private fun renderDeviceInfo() {
        val codename = Build.VERSION.CODENAME.takeIf { it != "REL" }
            // 正式版 CODENAME 固定为 REL，退回按 API 级别映射已知代号
            ?: mapOf(
                33 to "Tiramisu",
                34 to "UpsideDownCake",
                35 to "VanillaIceCream",
                36 to "Baklava",
            )[Build.VERSION.SDK_INT] ?: "REL"
        binding.deviceRowManufacturer.text =
            getString(R.string.device_label_manufacturer, Build.MANUFACTURER)
        binding.deviceRowModel.text =
            getString(R.string.device_label_model, Build.MODEL)
        binding.deviceRowAndroid.text =
            getString(R.string.device_label_android, Build.VERSION.RELEASE)
        binding.deviceRowCodename.text =
            getString(R.string.device_label_codename, codename)
        binding.deviceRowApi.text =
            getString(R.string.device_label_api, Build.VERSION.SDK_INT)
    }
}
