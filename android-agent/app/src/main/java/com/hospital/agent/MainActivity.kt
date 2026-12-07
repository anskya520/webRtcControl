package com.hospital.agent

import android.app.PendingIntent
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.hospital.agent.AgentManager
import com.hospital.agent.utils.NetworkUtils

/**
 * 主界面Activity
 * 提供设备信息展示、服务启停控制、权限申请
 * 核心功能已迁移至 :agentcore，通过 AgentManager 接入
 */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "MainActivity"
        private const val REQUEST_MEDIA_PROJECTION = 1001
        private const val REQUEST_ACCESSIBILITY = 1002
        private const val REQUEST_OVERLAY = 1003

        // 服务器地址——主项目接入时从自己的配置界面/远程下发传入
        private const val SERVER_HOST = "10.7.0.128"
        private const val SERVER_PORT = 3000
    }

    private lateinit var tvDeviceInfo: TextView
    private lateinit var tvServerStatus: TextView
    private lateinit var btnStartService: Button
    private lateinit var btnStopService: Button
    private lateinit var btnGrantAccessibility: Button
    private lateinit var btnGrantOverlay: Button

    private var mediaProjectionIntent: Intent? = null
    private var mediaProjectionResultCode: Int = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        initViews()
        initAgentManager()
        updateDeviceInfo()
        checkPermissions()
    }

    private fun initViews() {
        tvDeviceInfo = findViewById(R.id.tvDeviceInfo)
        tvServerStatus = findViewById(R.id.tvServerStatus)
        btnStartService = findViewById(R.id.btnStartService)
        btnStopService = findViewById(R.id.btnStopService)
        btnGrantAccessibility = findViewById(R.id.btnGrantAccessibility)
        btnGrantOverlay = findViewById(R.id.btnGrantOverlay)

        btnStartService.setOnClickListener { startMonitorService() }
        btnStopService.setOnClickListener { stopMonitorService() }
        btnGrantAccessibility.setOnClickListener { requestAccessibilityPermission() }
        btnGrantOverlay.setOnClickListener { requestOverlayPermission() }
    }

    /**
     * 初始化Agent核心模块（宿主接入点）
     * 服务器IP、通知栏跳转、通知图标全部从这里传入
     */
    private fun initAgentManager() {
        val pendingIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        AgentManager.init(this, AgentManager.Config(
            serverHost = SERVER_HOST,
            serverPort = SERVER_PORT,
            notificationIntent = pendingIntent,
            // nonTransitiveRClass=true，引用库资源需用库的 R 类
            notificationIconRes = com.hospital.agent.core.R.drawable.sunycare_icon
        ))
    }

    private fun updateDeviceInfo() {
        val ip = NetworkUtils.getLocalIpAddress() ?: "未知"
        val info = buildString {
            appendLine("设备型号: ${android.os.Build.MODEL}")
            appendLine("Android版本: ${android.os.Build.VERSION.RELEASE}")
            appendLine("API级别: ${android.os.Build.VERSION.SDK_INT}")
            appendLine("内网IP: $ip")
            appendLine("设备ID: ${NetworkUtils.getDeviceId(this@MainActivity)}")
        }
        tvDeviceInfo.text = info
    }

    private fun checkPermissions() {
        val accessibilityEnabled = AgentManager.isAccessibilityEnabled()
        btnGrantAccessibility.visibility = if (accessibilityEnabled) {
            Button.GONE
        } else {
            Button.VISIBLE
        }
    }

    private fun startMonitorService() {
        // 无障碍未开启时先重试静默开启（init时已尝试过一次）
        if (!AgentManager.isAccessibilityEnabled()) {
            Toast.makeText(this, "无法静默开启无障碍服务，请手动开启", Toast.LENGTH_LONG).show()
            requestAccessibilityPermission()
            return
        }

        // 屏幕捕获决策——三级策略在 MonitorAgentService.startAllServices 内部处理
        // ① SurfaceControl 静默截图（Android 6-9最优）
        // ② CAPTURE_VIDEO_OUTPUT + DisplayManager 直连（Android 10+最优）
        // ③ MediaProjection 授权弹窗（最后兜底）
        val canSilentCapture = com.hospital.agent.service.ScreenCaptureService.isSilentCaptureSupported()
        val hasCaptureVideoOutput = hasCaptureVideoOutputPermission()

        if (canSilentCapture || hasCaptureVideoOutput) {
            Log.i(TAG, "屏幕捕获策略: silent=$canSilentCapture, captureVideoOutput=$hasCaptureVideoOutput → 跳过MediaProjection弹窗")
            AgentManager.start(this)
            tvServerStatus.text = "服务状态: 运行中"
            tvServerStatus.setTextColor(getColor(android.R.color.holo_green_dark))
            Toast.makeText(this, "监控服务已启动", Toast.LENGTH_SHORT).show()
        } else {
            // 两种静默方式都不可用，走MediaProjection授权流程（弹窗）
            Log.i(TAG, "屏幕捕获策略: 所有静默方式不可用，走MediaProjection授权流程")
            // 启用无障碍服务自动点击授权弹窗（如果无障碍服务已连接）
            val remoteService = com.hospital.agent.service.RemoteControlService.getInstance()
            if (remoteService != null) {
                Log.i(TAG, "已启用MediaProjection弹窗自动点击")
                remoteService.autoApproveMediaProjection = true
            }
            val projectionManager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(
                projectionManager.createScreenCaptureIntent(),
                REQUEST_MEDIA_PROJECTION
            )
        }
    }

    /**
     * 检测是否拥有 CAPTURE_VIDEO_OUTPUT 权限
     * 注意：CAPTURE_VIDEO_OUTPUT 是 @hide 隐藏 API，用字符串字面量引用
     */
    private fun hasCaptureVideoOutputPermission(): Boolean {
        return try {
            val pm = packageManager
            pm.checkPermission(
                "android.permission.CAPTURE_VIDEO_OUTPUT",
                packageName
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        } catch (e: Exception) {
            Log.w(TAG, "检测CAPTURE_VIDEO_OUTPUT权限失败", e)
            false
        }
    }

    private fun stopMonitorService() {
        AgentManager.stop()
        tvServerStatus.text = "服务状态: 已停止"
        tvServerStatus.setTextColor(getColor(android.R.color.holo_red_dark))
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQUEST_MEDIA_PROJECTION -> {
                if (resultCode == RESULT_OK && data != null) {
                    mediaProjectionResultCode = resultCode
                    mediaProjectionIntent = data
                    // 启动核心服务（携带MediaProjection授权，兼容Android 6.0）
                    AgentManager.start(this, resultCode, data)
                    tvServerStatus.text = "服务状态: 运行中"
                    tvServerStatus.setTextColor(getColor(android.R.color.holo_green_dark))
                    Toast.makeText(this, "监控服务已启动", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "需要屏幕录制权限才能远程监控", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun requestAccessibilityPermission() {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        startActivityForResult(intent, REQUEST_ACCESSIBILITY)
    }

    private fun requestOverlayPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:$packageName")
            )
            startActivityForResult(intent, REQUEST_OVERLAY)
        }
    }

    override fun onResume() {
        super.onResume()
        checkPermissions()
        updateDeviceInfo()
    }
}
