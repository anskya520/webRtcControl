package com.hospital.agent.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import com.hospital.agent.AgentManager
import com.hospital.agent.utils.NetworkUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * 监控Agent核心服务
 * 负责统筹协调所有子服务：HTTP服务、屏幕捕获、远程控制、日志采集
 * 以前台服务形式运行，确保高优先级不被系统清理
 */
class MonitorAgentService : Service() {

    companion object {
        private const val TAG = "MonitorAgentService"
        private const val CHANNEL_ID = "MonitorAgentChannel"
        private const val NOTIFICATION_ID = 1001
        
        const val HTTP_SERVER_PORT = 7080
        const val WEBSOCKET_PORT = 7081
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var httpServerService: HttpServerService? = null
    private var screenCaptureService: ScreenCaptureService? = null
    private var logCollectorService: LogCollectorService? = null
    private var webSocketManager: com.hospital.agent.websocket.WebSocketManager? = null
    private var serverWSClient: com.hospital.agent.websocket.ServerWebSocketClient? = null

    private var mediaProjectionResultCode: Int = 0
    private var mediaProjectionData: Intent? = null

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "MonitorAgentService 创建")
        createNotificationChannel()
    }

    private var isServicesStarted = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.i(TAG, "MonitorAgentService 启动, flags=$flags, startId=$startId")
        
        // 提取MediaProjection参数（屏幕捕获需要）
        intent?.let {
            mediaProjectionResultCode = it.getIntExtra("resultCode", 0)
            mediaProjectionData = it.getParcelableExtra("data")
        }

        // 启动前台服务（必须，否则Android 8+会限制后台服务）
        startForeground(NOTIFICATION_ID, buildNotification())

        // 防止重复启动：如果服务已经在运行，不再重复创建（避免端口占用 EADDRINUSE）
        if (isServicesStarted) {
            Log.i(TAG, "服务已在运行，跳过重复启动")
            return START_STICKY
        }

        // 提前置位：堵住异步启动完成前的并发窗口（连续两次start的竞态）
        isServicesStarted = true

        // 启动各个子服务
        serviceScope.launch {
            startAllServices()
        }

        // 如果服务被系统杀死，自动重启
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        Log.i(TAG, "MonitorAgentService 销毁")
        stopAllServices()
        serviceScope.cancel()
    }

    private fun startAllServices() {
        try {
            // 1. 启动日志采集服务
            logCollectorService = LogCollectorService(this@MonitorAgentService).apply {
                startCollector()
            }
            Log.i(TAG, "日志采集服务启动成功")

            // 2. 启动屏幕捕获服务——三级降级策略：
            //    ① SurfaceControl 静默截图（Android 6-9最优）
            //    ② DisplayManager 直连 + CAPTURE_VIDEO_OUTPUT（Android 10+最优，绕过MediaProjection弹窗）
            //    ③ MediaProjection 授权流程（需要用户点击授权）
            screenCaptureService = ScreenCaptureService()
            val silentSuccess = screenCaptureService!!.startCaptureSilently(this@MonitorAgentService)
            if (silentSuccess) {
                Log.i(TAG, "屏幕捕获服务启动成功（静默模式 SurfaceControl）")
            } else {
                // 静默截图失败，尝试 DisplayManager 直连（Android 10+ 首选方案）
                val dmSuccess = screenCaptureService!!.startCaptureWithDisplayManager(this@MonitorAgentService)
                if (dmSuccess) {
                    Log.i(TAG, "屏幕捕获服务启动成功（DisplayManager直连模式 CAPTURE_VIDEO_OUTPUT）")
                } else if (mediaProjectionData != null) {
                    // DisplayManager 也失败，降级到 MediaProjection（需要用户已授权）
                    screenCaptureService = ScreenCaptureService().apply {
                        startCapture(this@MonitorAgentService, mediaProjectionResultCode, mediaProjectionData!!)
                    }
                    Log.i(TAG, "屏幕捕获服务启动成功（MediaProjection模式）")
                } else {
                    Log.w(TAG, "屏幕捕获未启动：所有模式均不可用")
                }
            }

            // 3. 启动WebSocket管理器
            webSocketManager = com.hospital.agent.websocket.WebSocketManager().apply {
                screenCaptureService = this@MonitorAgentService.screenCaptureService
                logCollectorService = this@MonitorAgentService.logCollectorService
                start(WEBSOCKET_PORT)
            }
            Log.i(TAG, "WebSocket服务启动成功，端口: $WEBSOCKET_PORT")

            // 4. 启动HTTP服务（最后启动，因为需要其他服务就绪）
            httpServerService = HttpServerService(this, HTTP_SERVER_PORT).apply {
                startServer()
            }
            Log.i(TAG, "HTTP服务启动成功，端口: $HTTP_SERVER_PORT")

            // 5. 向服务器注册设备（如果配置了服务器地址）
            registerToServer()

            // 6. 启动心跳保活
            startHeartbeat()

        } catch (e: Exception) {
            // 启动失败复位标志，允许下次start重试
            isServicesStarted = false
            Log.e(TAG, "启动服务失败", e)
        }
    }

    private fun stopAllServices() {
        isServicesStarted = false
        serverWSClient?.disconnect()
        serverWSClient = null
        httpServerService?.stopServer()
        httpServerService = null
        screenCaptureService?.stopCapture()
        screenCaptureService = null
        logCollectorService?.stopCollector()
        logCollectorService = null
        webSocketManager?.stop()
        webSocketManager = null
    }

    private fun registerToServer() {
        // 服务器地址由宿主通过 AgentManager.init() 的 Config 传入
        val cfg = AgentManager.config()
        if (cfg == null) {
            Log.w(TAG, "AgentManager 未初始化（未调用 init 传入 Config），跳过服务器注册")
            return
        }
        val serverHost = cfg.serverHost
        val serverPort = cfg.serverPort
        serviceScope.launch(Dispatchers.IO) {
                try {
                    val deviceInfo = NetworkUtils.collectDeviceInfo(this@MonitorAgentService)
                    // 发送HTTP注册请求到服务器
                    val registered = com.hospital.agent.api.DeviceApi.register(
                        serverHost, serverPort, deviceInfo
                    )
                    if (registered) {
                        Log.i(TAG, "设备注册成功: $serverHost:$serverPort")

                        // HTTP注册成功后，建立WebSocket连接到服务端（用于实时数据中转）
                        // 必须使用注册时相同的 deviceId，否则后端无法匹配
                        val deviceId = deviceInfo["deviceId"] as String
                        serverWSClient = com.hospital.agent.websocket.ServerWebSocketClient(
                            serverHost, serverPort, deviceId
                        ).apply {
                            screenCaptureService = this@MonitorAgentService.screenCaptureService
                            logCollectorService = this@MonitorAgentService.logCollectorService
                            connect()
                        }
                        Log.i(TAG, "WebSocket客户端连接中: ws://$serverHost:$serverPort/ws?type=agent&deviceId=$deviceId")
                    } else {
                        Log.w(TAG, "设备注册失败: 服务器返回非200")
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "设备注册失败: ${e.message}")
                }
            }
    }

    private fun startHeartbeat() {
        serviceScope.launch(Dispatchers.IO) {
            // 用 isActive 而非 while(true)：serviceScope.cancel() 后循环自然退出，
            // 避免 delay 抛 CancellationException 被 catch 吞掉造成无间隔忙循环
            while (isActive) {
                try {
                    kotlinx.coroutines.delay(30000) // 30秒心跳

                    // 1. 本地WebSocket广播心跳
                    webSocketManager?.broadcastHeartbeat()

                    // 2. 向中央服务器发送HTTP心跳（配置来自 AgentManager.init 传入）
                    val cfg = AgentManager.config()
                    if (cfg != null) {
                        val deviceId = NetworkUtils.getDeviceId(this@MonitorAgentService)
                        val ok = com.hospital.agent.api.DeviceApi.heartbeat(cfg.serverHost, cfg.serverPort, deviceId)
                        if (ok) {
                            Log.d(TAG, "心跳成功: ${cfg.serverHost}:${cfg.serverPort}, deviceId=$deviceId")
                        } else {
                            Log.w(TAG, "心跳失败（设备可能未注册），尝试重新注册: ${cfg.serverHost}:${cfg.serverPort}")
                            // 心跳失败说明服务器可能重启了（内存数据库已清空），需要重新注册
                            registerToServer()
                        }
                    }
                } catch (e: CancellationException) {
                    // 协程被取消：重新抛出，确保循环立即终止（不记日志，避免刷屏）
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "心跳发送失败", e)
                }
            }
        }
    }

    // ===== 通知栏相关 =====

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "监控Agent服务",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "保持远程监控服务在后台运行"
                setShowBadge(false)
            }
            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        // 通知栏跳转意图和图标由宿主通过 AgentManager.Config 提供
        val cfg = AgentManager.config()
        val pendingIntent = cfg?.notificationIntent

        val smallIcon: IconCompat = if (cfg?.notificationIconRes != null) {
            // Android 6.0 (API 23) 不支持 VectorDrawable 作为通知 smallIcon，需要转为 Bitmap
            IconCompat.createWithBitmap(getNotificationIconBitmap(cfg.notificationIconRes))
        } else {
            IconCompat.createWithResource(this, android.R.drawable.sym_def_app_icon)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("医院设备监控Agent")
            .setContentText("服务运行中 - 设备可被远程监控")
            .setSmallIcon(smallIcon)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    /**
     * 将资源图标转为 Bitmap，用于兼容 Android 6.0 通知图标
     */
    private fun getNotificationIconBitmap(iconRes: Int): Bitmap {
        val drawable = ContextCompat.getDrawable(this, iconRes)
            ?: return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val width = if (drawable.intrinsicWidth > 0) drawable.intrinsicWidth else 96
        val height = if (drawable.intrinsicHeight > 0) drawable.intrinsicHeight else 96
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, width, height)
        drawable.draw(canvas)
        return bitmap
    }
}
