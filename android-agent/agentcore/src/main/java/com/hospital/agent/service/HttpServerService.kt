package com.hospital.agent.service

import android.content.Context
import android.util.Log
import com.hospital.agent.http.AgentHttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * HTTP服务器服务
 * 内嵌NanoHTTPD，提供REST API和静态文件服务
 */
class HttpServerService(
    private val context: Context,
    private val port: Int
) {

    companion object {
        private const val TAG = "HttpServerService"
    }

    private var server: AgentHttpServer? = null
    private val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun startServer() {
        serverScope.launch {
            try {
                // 先停掉旧实例（防止端口占用）
                server?.let { old ->
                    try { old.stop() } catch (e: Exception) { 
                        Log.w(TAG, "停止旧HTTP服务器异常: ${e.message}") 
                    }
                    server = null
                }

                server = AgentHttpServer(context, port)
                server?.start()
                Log.i(TAG, "HTTP服务器启动在端口: $port")
            } catch (e: Exception) {
                Log.e(TAG, "HTTP服务器启动失败", e)
            }
        }
    }

    fun stopServer() {
        try {
            server?.stop()
            server = null
            Log.i(TAG, "HTTP服务器已停止")
        } catch (e: Exception) {
            Log.e(TAG, "HTTP服务器停止异常", e)
        }
        serverScope.cancel()
    }
}
