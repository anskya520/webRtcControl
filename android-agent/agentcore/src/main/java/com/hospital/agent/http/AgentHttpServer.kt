package com.hospital.agent.http

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.hospital.agent.api.ControlApi
import com.hospital.agent.api.DeviceApi
import com.hospital.agent.api.LogApi
import com.hospital.agent.api.ScreenApi
import com.hospital.agent.utils.DeviceInfoCollector
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Response
import fi.iki.elonen.NanoHTTPD.Response.Status
import java.io.ByteArrayInputStream

/**
 * Agent HTTP服务器
 * 基于NanoHTTPD实现轻量级REST API
 *
 * 提供接口：
 * - GET /api/device/info         设备信息
 * - GET /api/device/health       设备健康状态
 * - POST /api/control/tap         模拟点击
 * - POST /api/control/swipe      模拟滑动
 * - POST /api/control/input       文字输入
 * - POST /api/control/key         按键操作
 * - GET /api/logs                 获取日志
 * - POST /api/logs/stream        开始日志流
 * - GET /api/screen/screenshot   屏幕截图
 * - POST /api/screen/start       开始屏幕流
 * - POST /api/screen/stop        停止屏幕流
 */
class AgentHttpServer(
    private val context: Context,
    port: Int
) : NanoHTTPD(port) {

    companion object {
        private const val TAG = "AgentHttpServer"
        private val gson = Gson()
    }

    private val deviceInfoCollector = DeviceInfoCollector(context)
    private val controlApi = ControlApi()
    private val logApi = LogApi(context)
    private val screenApi = ScreenApi()

    override fun serve(session: IHTTPSession): Response {
        val uri = session.uri
        val method = session.method

        return try {
            when {
                // 设备信息
                uri == "/api/device/info" && method == NanoHTTPD.Method.GET ->
                    handleDeviceInfo()
                uri == "/api/device/health" && method == NanoHTTPD.Method.GET ->
                    handleDeviceHealth()

                // 远程控制
                uri == "/api/control/tap" && method == NanoHTTPD.Method.POST ->
                    handleControlTap(session)
                uri == "/api/control/swipe" && method == NanoHTTPD.Method.POST ->
                    handleControlSwipe(session)
                uri == "/api/control/input" && method == NanoHTTPD.Method.POST ->
                    handleControlInput(session)
                uri == "/api/control/key" && method == NanoHTTPD.Method.POST ->
                    handleControlKey(session)

                // 日志
                uri == "/api/logs" && method == NanoHTTPD.Method.GET ->
                    handleGetLogs(session)
                uri == "/api/logs/stream" && method == NanoHTTPD.Method.POST ->
                    handleStartLogStream(session)
                uri == "/api/logs/stream/stop" && method == NanoHTTPD.Method.POST ->
                    handleStopLogStream(session)

                // 屏幕
                uri == "/api/screen/screenshot" && method == NanoHTTPD.Method.GET ->
                    handleScreenshot()
                uri == "/api/screen/start" && method == NanoHTTPD.Method.POST ->
                    handleStartScreenStream(session)
                uri == "/api/screen/stop" && method == NanoHTTPD.Method.POST ->
                    handleStopScreenStream()

                // 静态文件（前端调试页面）
                uri == "/" || uri == "/index.html" ->
                    serveStaticFile("index.html")
                uri.startsWith("/static/") ->
                    serveStaticFile(uri.substring(1))

                // 404
                else -> newFixedLengthResponse(
                    Status.NOT_FOUND,
                    NanoHTTPD.MIME_PLAINTEXT,
                    "Not Found: $uri"
                )
            }
        } catch (e: Exception) {
            Log.e(TAG, "处理请求异常: $uri", e)
            jsonResponse(500, mapOf("error" to (e.message ?: "Unknown error")))
        }
    }

    // ===== 设备信息 =====

    private fun handleDeviceInfo(): Response {
        val info = deviceInfoCollector.collect()
        return jsonResponse(200, info)
    }

    private fun handleDeviceHealth(): Response {
        val health = deviceInfoCollector.getHealthStatus()
        return jsonResponse(200, health)
    }

    // ===== 远程控制 =====

    private fun handleControlTap(session: IHTTPSession): Response {
        val body = parseBody(session)
        val x = (body["x"] as? Number)?.toFloat() ?: return badRequest("Missing x")
        val y = (body["y"] as? Number)?.toFloat() ?: return badRequest("Missing y")
        val duration = (body["duration"] as? Number)?.toLong() ?: 100

        val success = controlApi.tap(x, y, duration)
        return jsonResponse(if (success) 200 else 500, mapOf("success" to success))
    }

    private fun handleControlSwipe(session: IHTTPSession): Response {
        val body = parseBody(session)
        val x1 = (body["x1"] as? Number)?.toFloat() ?: return badRequest("Missing x1")
        val y1 = (body["y1"] as? Number)?.toFloat() ?: return badRequest("Missing y1")
        val x2 = (body["x2"] as? Number)?.toFloat() ?: return badRequest("Missing x2")
        val y2 = (body["y2"] as? Number)?.toFloat() ?: return badRequest("Missing y2")
        val duration = (body["duration"] as? Number)?.toLong() ?: 300

        val success = controlApi.swipe(x1, y1, x2, y2, duration)
        return jsonResponse(if (success) 200 else 500, mapOf("success" to success))
    }

    private fun handleControlInput(session: IHTTPSession): Response {
        val body = parseBody(session)
        val text = body["text"] as? String ?: return badRequest("Missing text")

        val success = controlApi.inputText(text)
        return jsonResponse(if (success) 200 else 500, mapOf("success" to success))
    }

    private fun handleControlKey(session: IHTTPSession): Response {
        val body = parseBody(session)
        val keyCode = (body["keyCode"] as? Number)?.toInt() ?: return badRequest("Missing keyCode")

        val success = controlApi.pressKey(keyCode)
        return jsonResponse(if (success) 200 else 500, mapOf("success" to success))
    }

    // ===== 日志 =====

    private fun handleGetLogs(session: IHTTPSession): Response {
        val params = session.parameters
        val tag = params["tag"]?.firstOrNull()
        val level = params["level"]?.firstOrNull()
        val limit = params["limit"]?.firstOrNull()?.toIntOrNull() ?: 100

        val logs = logApi.getLogs(tag, level, limit)
        return jsonResponse(200, mapOf("logs" to logs))
    }

    private fun handleStartLogStream(session: IHTTPSession): Response {
        val body = parseBody(session)
        val filter = body["filter"] as? String
        logApi.startStream(filter)
        return jsonResponse(200, mapOf("success" to true))
    }

    private fun handleStopLogStream(session: IHTTPSession): Response {
        logApi.stopStream()
        return jsonResponse(200, mapOf("success" to true))
    }

    // ===== 屏幕 =====

    private fun handleScreenshot(): Response {
        val screenshot = screenApi.takeScreenshot()
        return if (screenshot != null) {
            newFixedLengthResponse(
                Status.OK,
                "image/jpeg",
                ByteArrayInputStream(screenshot),
                screenshot.size.toLong()
            )
        } else {
            jsonResponse(500, mapOf("error" to "Screenshot failed"))
        }
    }

    private fun handleStartScreenStream(session: IHTTPSession): Response {
        val body = parseBody(session)
        val quality = body["quality"] as? String ?: "medium"
        val success = screenApi.startStream(quality)
        return jsonResponse(if (success) 200 else 500, mapOf("success" to success))
    }

    private fun handleStopScreenStream(): Response {
        screenApi.stopStream()
        return jsonResponse(200, mapOf("success" to true))
    }

    // ===== 工具方法 =====

    private fun parseBody(session: IHTTPSession): Map<String, Any> {
        val bodyMap = HashMap<String, String>()
        session.parseBody(bodyMap)
        val body = bodyMap["postData"] ?: "{}"
        return gson.fromJson(body, Map::class.java) as Map<String, Any>
    }

    private fun jsonResponse(status: Int, data: Any): Response {
        val json = gson.toJson(data)
        val response = newFixedLengthResponse(
            Status.lookup(status) ?: Status.OK,
            "application/json",
            json
        )
        response.addHeader("Access-Control-Allow-Origin", "*")
        response.addHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        response.addHeader("Access-Control-Allow-Headers", "Content-Type")
        return response
    }

    private fun badRequest(message: String): Response {
        return jsonResponse(400, mapOf("error" to message))
    }

    private fun serveStaticFile(path: String): Response {
        return try {
            // 从assets目录读取静态文件
            val inputStream = context.assets.open(path)
            val mimeType = when {
                path.endsWith(".html") -> "text/html"
                path.endsWith(".js") -> "application/javascript"
                path.endsWith(".css") -> "text/css"
                else -> "application/octet-stream"
            }
            newChunkedResponse(Status.OK, mimeType, inputStream)
        } catch (e: Exception) {
            newFixedLengthResponse(Status.NOT_FOUND, NanoHTTPD.MIME_PLAINTEXT, "File not found")
        }
    }
}
