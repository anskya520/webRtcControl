package com.hospital.agent

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.hospital.agent.service.MonitorAgentService
import com.hospital.agent.utils.AccessibilityEnabler

/**
 * Agent核心功能统一入口（宿主App唯一对接点）
 *
 * 用法：
 * ```
 * AgentManager.init(context, AgentManager.Config(
 *     serverHost = "10.7.0.45",
 *     notificationIntent = pendingIntentToMain,
 *     notificationIconRes = R.drawable.ic_stat
 * ))
 * AgentManager.start(context)
 * ```
 */
object AgentManager {

    private const val TAG = "AgentManager"

    /**
     * Agent运行配置
     * @param serverHost 中央服务器IP（入口传入，替代原SharedPreferences硬编码）
     * @param serverPort 中央服务器端口
     * @param notificationIntent 前台服务通知栏点击跳转（由宿主提供，替代原MainActivity依赖）
     * @param notificationIconRes 通知栏小图标资源（由宿主提供）
     * @param httpPort 设备端HTTP服务端口
     * @param wsPort 设备端WebSocket服务端口
     */
    data class Config(
        val serverHost: String,
        val serverPort: Int = 3000,
        val notificationIntent: PendingIntent? = null,
        val notificationIconRes: Int? = null,
        val httpPort: Int = MonitorAgentService.HTTP_SERVER_PORT,
        val wsPort: Int = MonitorAgentService.WEBSOCKET_PORT
    )

    internal lateinit var appContext: Context
        private set

    /** 获取全局ApplicationContext（未init时返回null，供模块内各组件安全获取Context） */
    fun context(): Context? = if (::appContext.isInitialized) appContext else null

    private var config: Config? = null

    /**
     * 初始化（宿主Application.onCreate调用）
     * 同时尝试静默开启无障碍服务（系统签名应用自动获得 WRITE_SECURE_SETTINGS）
     */
    fun init(context: Context, cfg: Config) {
        appContext = context.applicationContext
        config = cfg
        val silentEnabled = AccessibilityEnabler.enableSilently(appContext)
        if (silentEnabled) {
            Log.i(TAG, "无障碍服务已静默开启")
        } else {
            Log.w(TAG, "无障碍服务静默开启失败（签名不匹配或非系统级安装），需手动开启")
        }
    }

    internal fun config(): Config? = config

    /**
     * 启动核心监控服务（幂等，服务内部有 isServicesStarted 防重）
     * @param resultCode MediaProjection授权结果码（无授权传0，内部走三级降级策略）
     * @param data MediaProjection授权Intent
     */
    @JvmOverloads
    fun start(context: Context, resultCode: Int = 0, data: Intent? = null) {
        check(::appContext.isInitialized) { "AgentManager.init() must be called before start()" }
        val intent = Intent(appContext, MonitorAgentService::class.java).apply {
            putExtra("resultCode", resultCode)
            data?.let { putExtra("data", it) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ContextCompat.startForegroundService(appContext, intent)
        } else {
            appContext.startService(intent)
        }
    }

    /** 停止核心监控服务 */
    fun stop() {
        check(::appContext.isInitialized) { "AgentManager.init() must be called before stop()" }
        appContext.stopService(Intent(appContext, MonitorAgentService::class.java))
    }

    /** 无障碍服务是否已启用 */
    fun isAccessibilityEnabled(): Boolean {
        if (!::appContext.isInitialized) return false
        return AccessibilityEnabler.isEnabled(appContext)
    }

    /** 引导用户手动开启无障碍（静默开启失败时宿主可调用） */
    fun openAccessibilitySettings(context: Context) {
        context.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }
}
