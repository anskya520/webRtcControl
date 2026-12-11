package com.hospital.agent.websocket

import android.util.Log
import com.google.gson.Gson
import com.hospital.agent.service.LogCollectorService
import com.hospital.agent.service.RemoteControlService
import com.hospital.agent.service.ScreenCaptureService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.java_websocket.client.WebSocketClient
import org.java_websocket.handshake.ServerHandshake
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 服务端WebSocket客户端
 * 作为Agent端连接到Web服务端(ws://server:3000/ws?type=agent&deviceId=xxx)
 * 接收服务端转发的控制指令，推送屏幕帧和日志到服务端
 *
 * 数据流:
 * Web浏览器 --WS--> Web服务端 --WS--> 本类(Agent) --> ScreenCapture/RemoteControl/LogCollector
 *     ^                                              |
 *     +------- 屏幕帧/日志转发 <-----------+
 */
class ServerWebSocketClient(
    private val serverHost: String,
    private val serverPort: Int,
    private val deviceId: String
) {
    companion object {
        private const val TAG = "ServerWSClient"
        private const val RECONNECT_DELAY_MS = 5000L
        private const val MAX_RECONNECT_DELAY_MS = 60000L
        private const val HEARTBEAT_INTERVAL_MS = 30000L
        private val gson = Gson()
    }

    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var client: AgentWSClient? = null
    private val isConnected = AtomicBoolean(false)
    private val shouldConnect = AtomicBoolean(false)
    private val isReconnecting = AtomicBoolean(false)
    private var reconnectAttempts = 0

    // 外部注入的服务引用
    var screenCaptureService: ScreenCaptureService? = null
    var logCollectorService: LogCollectorService? = null

    // 流状态
    private var isScreenStreaming = false
    private var isLogStreaming = false
    private var frameListener: ((ByteArray) -> Unit)? = null
    private var logCollectorJob: kotlinx.coroutines.Job? = null

    // 重连线程
    private var reconnectThread: Thread? = null

    /**
     * 启动WebSocket客户端连接
     */
    fun connect() {
        if (shouldConnect.get()) return
        shouldConnect.set(true)
        doConnect()
    }

    /**
     * 断开连接
     */
    fun disconnect() {
        shouldConnect.set(false)
        isConnected.set(false)
        isReconnecting.set(false)
        reconnectAttempts = 0
        stopAllStreams()
        try {
            client?.close()
        } catch (e: Exception) {
            Log.e(TAG, "关闭WebSocket异常", e)
        }
        reconnectThread?.interrupt()
        scope.cancel()
    }

    private fun doConnect() {
        try {
            // 如果协程作用域已被取消，重新创建，确保重连后心跳和日志流能正常工作
            if (!scope.isActive) {
                scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            }

            val uri = URI("ws://$serverHost:$serverPort/ws?type=agent&deviceId=$deviceId")
            Log.i(TAG, "连接服务端: $uri")

            client = AgentWSClient(uri)
            client?.connect()
        } catch (e: Exception) {
            Log.e(TAG, "连接服务端失败", e)
            scheduleReconnect()
        }
    }

    private fun scheduleReconnect() {
        if (!shouldConnect.get()) return
        // 防止 onClose + onError 重复触发重连
        if (!isReconnecting.compareAndSet(false, true)) return

        val shiftBits = minOf(reconnectAttempts, 4) // 5s→10s→20s→40s→60s(cap)
        val delay = minOf(RECONNECT_DELAY_MS shl shiftBits, MAX_RECONNECT_DELAY_MS)
        reconnectAttempts++
        Log.i(TAG, "${delay / 1000}s 后尝试重新连接服务端 (第${reconnectAttempts}次)...")

        reconnectThread = Thread {
            try {
                Thread.sleep(delay)
                if (shouldConnect.get()) {
                    doConnect()
                }
            } catch (e: InterruptedException) {
                // 正常中断
            } finally {
                isReconnecting.set(false)
            }
        }.also { it.isDaemon = true }
        reconnectThread?.start()
    }

    // ===== WebSocket 客户端实现 =====

    private inner class AgentWSClient(serverUri: URI) : WebSocketClient(serverUri) {

        override fun onOpen(handshakedata: ServerHandshake) {
            Log.i(TAG, "已连接到服务端: ${serverHost}:${serverPort}")
            isConnected.set(true)
            reconnectAttempts = 0 // 连接成功，重置重连计数

            // 启动心跳
            scope.launch {
                while (isConnected.get()) {
                    try {
                        send(gson.toJson(mapOf("type" to "heartbeat")))
                        kotlinx.coroutines.delay(HEARTBEAT_INTERVAL_MS)
                    } catch (e: Exception) {
                        break
                    }
                }
            }
        }

        override fun onMessage(message: String) {
            Log.i(TAG, "收到服务端消息: $message")
            try {
                val json = gson.fromJson(message, Map::class.java) as Map<String, Any>
                handleMessage(json)
            } catch (e: Exception) {
                Log.e(TAG, "解析消息失败: $message", e)
            }
        }

        override fun onClose(code: Int, reason: String?, remote: Boolean) {
            Log.w(TAG, "服务端连接断开: code=$code, reason=$reason")
            isConnected.set(false)
            stopAllStreams()
            if (shouldConnect.get()) {
                scheduleReconnect()
            }
        }

        override fun onError(ex: Exception) {
            Log.e(TAG, "WebSocket错误: ${ex.message}")
            // 兜底：某些异常场景下 onClose 可能不会被调用，这里确保重连能触发
            if (isConnected.compareAndSet(true, false)) {
                stopAllStreams()
            }
            if (shouldConnect.get()) {
                scheduleReconnect()
            }
        }
    }

    // ===== 消息处理 =====

    private fun handleMessage(json: Map<String, Any>) {
        val type = json["type"] as? String ?: return

        when (type) {
            "connected" -> {
                Log.i(TAG, "服务端确认连接")
            }

            "start_screen" -> handleStartScreen(json)
            "stop_screen" -> handleStopScreen()

            "start_logs" -> handleStartLogs(json)
            "stop_logs" -> handleStopLogs()

            "control_tap" -> handleControlTap(json)
            "control_swipe" -> handleControlSwipe(json)
            "control_scroll" -> handleControlScroll(json)
            "control_hswipe" -> handleControlHSwipe(json)
            "control_input" -> handleControlInput(json)
            "control_key" -> handleControlKey(json)

            "ping" -> {
                sendJson(mapOf("type" to "pong", "time" to System.currentTimeMillis()))
            }

            else -> {
                Log.w(TAG, "未知消息类型: $type")
            }
        }
    }

    // ===== 屏幕流 =====

    private fun handleStartScreen(json: Map<String, Any>) {
        if (isScreenStreaming) {
            sendJson(mapOf("type" to "screen_started", "message" to "Already streaming"))
            return
        }

        val quality = json["quality"] as? String ?: "medium"
        isScreenStreaming = true

        screenCaptureService?.let { service ->
            val success = service.startStream(quality)
            if (success) {
                // 添加帧监听器，将帧通过WebSocket发送到服务端
                frameListener = { frameData ->
                    if (isConnected.get()) {
                        try {
                            // 发送二进制帧
                            client?.send(frameData)
                        } catch (e: Exception) {
                            Log.e(TAG, "发送屏幕帧失败", e)
                        }
                    }
                }
                frameListener?.let { service.addFrameListener(it) }
                sendJson(mapOf("type" to "screen_started", "quality" to quality))
                Log.i(TAG, "屏幕流推送已启动, 质量: $quality")
            } else {
                isScreenStreaming = false
                sendJson(mapOf("type" to "error", "message" to "Failed to start screen stream"))
            }
        } ?: run {
            isScreenStreaming = false
            sendJson(mapOf("type" to "error", "message" to "Screen capture service not available"))
            Log.w(TAG, "ScreenCaptureService未初始化")
        }
    }

    private fun handleStopScreen() {
        if (!isScreenStreaming) return
        isScreenStreaming = false

        frameListener?.let { listener ->
            screenCaptureService?.removeFrameListener(listener)
        }
        frameListener = null
        screenCaptureService?.stopStream()
        sendJson(mapOf("type" to "screen_stopped"))
        Log.i(TAG, "屏幕流推送已停止")
    }

    // ===== 日志流 =====

    private fun handleStartLogs(json: Map<String, Any>) {
        Log.i(TAG, "收到 start_logs 请求, 当前日志流状态: isLogStreaming=$isLogStreaming")
        if (isLogStreaming) {
            Log.w(TAG, "日志流已经在推送中，忽略重复请求")
            return
        }
        isLogStreaming = true

        logCollectorService?.let { service ->
            Log.i(TAG, "LogCollectorService 已注入，准备推送日志")
            // 先发送缓冲区中最近的日志，让Web端立即看到历史日志
            val bufferedLogs = service.getLogs(null, null, 50)
            Log.i(TAG, "缓冲日志条数: ${bufferedLogs.size}")
            bufferedLogs.forEach { logEntry ->
                sendLogEntry(logEntry)
            }

            logCollectorJob = scope.launch {
                Log.i(TAG, "开始收集日志流...")
                service.logFlow.collect { logEntry ->
                    if (isConnected.get()) {
                        sendLogEntry(logEntry)
                    }
                }
            }
            sendJson(mapOf("type" to "logs_started", "buffered" to bufferedLogs.size))
            Log.i(TAG, "日志流推送已启动，缓冲日志 ${bufferedLogs.size} 条")
        } ?: run {
            isLogStreaming = false
            Log.e(TAG, "LogCollectorService 未初始化，无法启动日志流")
            sendJson(mapOf("type" to "error", "message" to "Log collector service not available"))
        }
    }

    private fun handleStopLogs() {
        isLogStreaming = false
        logCollectorJob?.cancel()
        logCollectorJob = null
        sendJson(mapOf("type" to "logs_stopped"))
        Log.i(TAG, "日志流推送已停止")
    }

    private fun sendLogEntry(logEntry: com.hospital.agent.service.LogCollectorService.LogEntry) {
        if (isConnected.get()) {
            val payload = mapOf(
                "type" to "log_entry",
                "data" to mapOf(
                    "timestamp" to logEntry.timestamp,
                    "pid" to logEntry.pid,
                    "tid" to logEntry.tid,
                    "level" to logEntry.level,
                    "tag" to logEntry.tag,
                    "message" to logEntry.message
                )
            )
            val jsonStr = gson.toJson(payload)
            sendJson(payload)
        }
    }

    // ===== 远程控制 =====

    private fun handleControlTap(json: Map<String, Any>) {
        val x = (json["x"] as? Number)?.toFloat() ?: return
        val y = (json["y"] as? Number)?.toFloat() ?: return
        val duration = (json["duration"] as? Number)?.toLong() ?: 100

        RemoteControlService.getInstance()?.performTap(x, y, duration)
        Log.d(TAG, "执行点击: ($x, $y)")
    }

    private fun handleControlSwipe(json: Map<String, Any>) {
        val x1 = (json["x1"] as? Number)?.toFloat() ?: return
        val y1 = (json["y1"] as? Number)?.toFloat() ?: return
        val x2 = (json["x2"] as? Number)?.toFloat() ?: return
        val y2 = (json["y2"] as? Number)?.toFloat() ?: return
        val duration = (json["duration"] as? Number)?.toLong() ?: 300

        RemoteControlService.getInstance()?.performSwipe(x1, y1, x2, y2, duration)
        Log.d(TAG, "执行滑动: ($x1,$y1) -> ($x2,$y2)")
    }

    /**
     * 滚动指令（Web端滚动按钮）：direction -1=向上 1=向下
     * 服务端只传方向，坐标按当前屏幕实际尺寸计算：
     * 沿屏幕中线滑动，幅度为屏幕高度的40%，模拟手指滚动列表/滚动条
     */
    private fun handleControlScroll(json: Map<String, Any>) {
        val direction = (json["direction"] as? Number)?.toInt() ?: return
        val scrollDown = direction >= 1

        try {
            val ctx = com.hospital.agent.AgentManager.context() ?: run {
                Log.w(TAG, "滚动失败: AgentManager 未初始化")
                return
            }
            val wm = ctx.getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager
            val metrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            val w = metrics.widthPixels.toFloat()
            val h = metrics.heightPixels.toFloat()

            val startX = w / 2f
            val startY = if (scrollDown) h * 0.6f else h * 0.4f
            val endY = if (scrollDown) h * 0.2f else h * 0.8f

            RemoteControlService.getInstance()?.performSwipe(startX, startY, startX, endY, 300)
            Log.d(TAG, "执行滚动: ${if (scrollDown) "向下" else "向上"} ($startX,$startY) -> ($startX,$endY), 屏幕=${w.toInt()}x${h.toInt()}")
        } catch (e: Exception) {
            Log.e(TAG, "滚动执行失败", e)
        }
    }

    /**
     * 水平滑动指令（Web端左右滑动按钮）：direction -1=向左 1=向右
     * 沿屏幕水平中线滑动，幅度为屏幕宽度的40%，模拟手指翻页/轮播图/ViewPager切换
     */
    private fun handleControlHSwipe(json: Map<String, Any>) {
        val direction = (json["direction"] as? Number)?.toInt() ?: return
        val swipeRight = direction >= 1

        try {
            val ctx = com.hospital.agent.AgentManager.context() ?: run {
                Log.w(TAG, "水平滑动失败: AgentManager 未初始化")
                return
            }
            val wm = ctx.getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager
            val metrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(metrics)
            val w = metrics.widthPixels.toFloat()
            val h = metrics.heightPixels.toFloat()

            val startY = h / 2f
            val startX = if (swipeRight) w * 0.6f else w * 0.4f
            val endX = if (swipeRight) w * 0.2f else w * 0.8f

            RemoteControlService.getInstance()?.performSwipe(startX, startY, endX, startY, 300)
            Log.d(TAG, "执行水平滑动: ${if (swipeRight) "向右" else "向左"} ($startX,$startY) -> ($endX,$startY), 屏幕=${w.toInt()}x${h.toInt()}")
        } catch (e: Exception) {
            Log.e(TAG, "水平滑动执行失败", e)
        }
    }

    private fun handleControlInput(json: Map<String, Any>) {
        val text = json["text"] as? String ?: return
        RemoteControlService.getInstance()?.performInputText(text)
        Log.d(TAG, "执行文字输入: $text")
    }

    private fun handleControlKey(json: Map<String, Any>) {
        val keyCode = (json["keyCode"] as? Number)?.toInt() ?: return
        RemoteControlService.getInstance()?.performKeyPress(keyCode)
        Log.d(TAG, "执行按键: $keyCode")
    }

    // ===== 辅助方法 =====

    private fun sendJson(data: Map<String, Any>) {
        try {
            client?.send(gson.toJson(data))
        } catch (e: Exception) {
            Log.e(TAG, "发送JSON消息失败", e)
        }
    }

    private fun stopAllStreams() {
        if (isScreenStreaming) {
            frameListener?.let { screenCaptureService?.removeFrameListener(it) }
            frameListener = null
            screenCaptureService?.stopStream()
            isScreenStreaming = false
        }
        if (isLogStreaming) {
            logCollectorJob?.cancel()
            logCollectorJob = null
            isLogStreaming = false
        }
    }

    fun isConnectionActive(): Boolean = isConnected.get()
}
