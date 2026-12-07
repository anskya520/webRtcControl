package com.hospital.agent.websocket

import android.util.Log
import com.google.gson.Gson
import com.hospital.agent.service.LogCollectorService
import com.hospital.agent.service.ScreenCaptureService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import java.net.InetSocketAddress
import java.nio.ByteBuffer

/**
 * WebSocket管理器
 * 基于Java-WebSocket实现双向实时通信
 * 支持：屏幕帧推送、日志流推送、心跳保活、指令下发
 */
class WebSocketManager {

    companion object {
        private const val TAG = "WebSocketManager"
        private val gson = Gson()
    }

    private var server: AgentWebSocketServer? = null
    private val wsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // 已连接的客户端列表
    private val clients = mutableSetOf<WebSocket>()
    private val clientsLock = Object()

    // 屏幕捕获服务引用（外部注入）
    var screenCaptureService: ScreenCaptureService? = null
    var logCollectorService: LogCollectorService? = null

    // 流状态
    private var isScreenStreaming = false
    private var isLogStreaming = false

    fun start(port: Int) {
        try {
            server = AgentWebSocketServer(port)
            server?.start()
            Log.i(TAG, "WebSocket服务器启动在端口: $port")
        } catch (e: Exception) {
            Log.e(TAG, "WebSocket服务器启动失败", e)
        }
    }

    fun stop() {
        try {
            server?.stop()
            server = null
            wsScope.cancel()
            Log.i(TAG, "WebSocket服务器已停止")
        } catch (e: Exception) {
            Log.e(TAG, "WebSocket服务器停止异常", e)
        }
    }

    /**
     * 广播心跳包
     */
    fun broadcastHeartbeat() {
        val heartbeat = mapOf(
            "type" to "heartbeat",
            "timestamp" to System.currentTimeMillis(),
            "clients" to clients.size
        )
        broadcast(gson.toJson(heartbeat))
    }

    /**
     * 广播JSON消息
     */
    fun broadcast(message: String) {
        synchronized(clientsLock) {
            clients.forEach { client ->
                if (client.isOpen) {
                    client.send(message)
                }
            }
        }
    }

    /**
     * 广播二进制帧（屏幕H.264数据）
     */
    fun broadcastBinary(data: ByteArray) {
        synchronized(clientsLock) {
            clients.forEach { client ->
                if (client.isOpen) {
                    client.send(data)
                }
            }
        }
    }

    // ===== 内部WebSocket服务器实现 =====

    private inner class AgentWebSocketServer(port: Int) : WebSocketServer(InetSocketAddress(port)) {

        override fun onOpen(conn: WebSocket, handshake: ClientHandshake) {
            Log.i(TAG, "WebSocket客户端连接: ${conn.remoteSocketAddress}")
            synchronized(clientsLock) {
                clients.add(conn)
            }
            // 发送欢迎消息
            conn.send(gson.toJson(mapOf(
                "type" to "connected",
                "message" to "Agent WebSocket connected"
            )))
        }

        override fun onClose(conn: WebSocket, code: Int, reason: String, remote: Boolean) {
            Log.i(TAG, "WebSocket客户端断开: ${conn.remoteSocketAddress}, 原因: $reason")
            synchronized(clientsLock) {
                clients.remove(conn)
            }
            // 如果无客户端连接，自动停止流推送
            if (clients.isEmpty()) {
                stopAllStreams()
            }
        }

        override fun onMessage(conn: WebSocket, message: String) {
            try {
                val json = gson.fromJson(message, Map::class.java) as Map<String, Any>
                handleClientMessage(conn, json)
            } catch (e: Exception) {
                Log.e(TAG, "解析WebSocket消息失败", e)
                conn.send(gson.toJson(mapOf("type" to "error", "message" to "Invalid message format")))
            }
        }

        override fun onMessage(conn: WebSocket, message: ByteBuffer) {
            // 处理二进制消息（如有需要）
        }

        override fun onError(conn: WebSocket?, ex: Exception) {
            // conn 可能为 null（例如端口绑定失败时 Java-WebSocket 传 null）
            val connInfo = conn?.remoteSocketAddress?.toString() ?: "null"
            Log.e(TAG, "WebSocket错误: conn=$connInfo, ${ex.message}")
        }

        override fun onStart() {
            Log.i(TAG, "WebSocket服务器开始监听")
        }
    }

    // ===== 消息处理 =====

    private fun handleClientMessage(conn: WebSocket, json: Map<String, Any>) {
        val type = json["type"] as? String ?: return

        when (type) {
            "start_screen" -> handleStartScreen(conn, json)
            "stop_screen" -> handleStopScreen(conn)
            "start_logs" -> handleStartLogs(conn, json)
            "stop_logs" -> handleStopLogs(conn)
            "control_tap" -> handleControlTap(json)
            "control_swipe" -> handleControlSwipe(json)
            "control_input" -> handleControlInput(json)
            "ping" -> conn.send(gson.toJson(mapOf("type" to "pong", "time" to System.currentTimeMillis())))
            else -> {
                Log.w(TAG, "未知消息类型: $type")
                conn.send(gson.toJson(mapOf("type" to "error", "message" to "Unknown type: $type")))
            }
        }
    }

    private fun handleStartScreen(conn: WebSocket, json: Map<String, Any>) {
        if (isScreenStreaming) {
            conn.send(gson.toJson(mapOf("type" to "screen_started", "message" to "Already streaming")))
            return
        }

        isScreenStreaming = true
        val quality = json["quality"] as? String ?: "medium"

        screenCaptureService?.let { service ->
            service.startStream(quality)
            service.addFrameListener { frameData ->
                broadcastBinary(frameData)
            }
        }

        conn.send(gson.toJson(mapOf("type" to "screen_started", "quality" to quality)))
        Log.i(TAG, "开始屏幕流推送, 质量: $quality")
    }

    private fun handleStopScreen(conn: WebSocket) {
        screenCaptureService?.stopStream()
        screenCaptureService?.removeFrameListener { }
        isScreenStreaming = false
        conn.send(gson.toJson(mapOf("type" to "screen_stopped")))
        Log.i(TAG, "停止屏幕流推送")
    }

    private fun handleStartLogs(conn: WebSocket, json: Map<String, Any>) {
        if (isLogStreaming) return
        isLogStreaming = true

        val filter = json["filter"] as? String
        logCollectorService?.let { service ->
            wsScope.launch {
                service.logFlow.collect { logEntry ->
                    val message = gson.toJson(mapOf(
                        "type" to "log_entry",
                        "data" to logEntry
                    ))
                    broadcast(message)
                }
            }
        }

        conn.send(gson.toJson(mapOf("type" to "logs_started")))
    }

    private fun handleStopLogs(conn: WebSocket) {
        isLogStreaming = false
        conn.send(gson.toJson(mapOf("type" to "logs_stopped")))
    }

    private fun handleControlTap(json: Map<String, Any>) {
        val x = (json["x"] as? Number)?.toFloat() ?: return
        val y = (json["y"] as? Number)?.toFloat() ?: return
        val duration = (json["duration"] as? Number)?.toLong() ?: 100

        com.hospital.agent.service.RemoteControlService.getInstance()?.performTap(x, y, duration)
    }

    private fun handleControlSwipe(json: Map<String, Any>) {
        val x1 = (json["x1"] as? Number)?.toFloat() ?: return
        val y1 = (json["y1"] as? Number)?.toFloat() ?: return
        val x2 = (json["x2"] as? Number)?.toFloat() ?: return
        val y2 = (json["y2"] as? Number)?.toFloat() ?: return
        val duration = (json["duration"] as? Number)?.toLong() ?: 300

        com.hospital.agent.service.RemoteControlService.getInstance()?.performSwipe(x1, y1, x2, y2, duration)
    }

    private fun handleControlInput(json: Map<String, Any>) {
        val text = json["text"] as? String ?: return
        com.hospital.agent.service.RemoteControlService.getInstance()?.performInputText(text)
    }

    private fun stopAllStreams() {
        screenCaptureService?.stopStream()
        isScreenStreaming = false
        isLogStreaming = false
    }
}
