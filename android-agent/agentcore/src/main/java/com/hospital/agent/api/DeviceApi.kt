package com.hospital.agent.api

import android.content.Context
import android.os.Build
import android.util.Log
import com.google.gson.Gson
import com.hospital.agent.utils.NetworkUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

/**
 * 设备API
 * 负责向Web服务器注册设备信息、心跳保活
 */
object DeviceApi {

    private const val TAG = "DeviceApi"
    private val gson = Gson()

    /**
     * 向服务器注册设备
     */
    suspend fun register(serverHost: String, serverPort: Int, deviceInfo: Map<String, Any>): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val url = URL("http://$serverHost:$serverPort/api/devices/register")
                val connection = url.openConnection() as HttpURLConnection
                connection.apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    doOutput = true
                    connectTimeout = 10000
                    readTimeout = 10000
                }

                val json = gson.toJson(deviceInfo)
                connection.outputStream.use { os ->
                    os.write(json.toByteArray(Charsets.UTF_8))
                }

                val responseCode = connection.responseCode
                connection.disconnect()
                
                Log.i(TAG, "设备注册响应码: $responseCode")
                responseCode == 200
            } catch (e: Exception) {
                Log.e(TAG, "设备注册失败", e)
                false
            }
        }
    }

    /**
     * 发送心跳包
     */
    suspend fun heartbeat(serverHost: String, serverPort: Int, deviceId: String): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val url = URL("http://$serverHost:$serverPort/api/devices/$deviceId/heartbeat")
                val connection = url.openConnection() as HttpURLConnection
                connection.apply {
                    requestMethod = "POST"
                    connectTimeout = 5000
                    readTimeout = 5000
                }

                val responseCode = connection.responseCode
                connection.disconnect()
                responseCode == 200
            } catch (e: Exception) {
                false
            }
        }
    }

    /**
     * 上报设备状态
     */
    suspend fun reportStatus(
        serverHost: String,
        serverPort: Int,
        deviceId: String,
        status: DeviceStatus
    ): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val url = URL("http://$serverHost:$serverPort/api/devices/$deviceId/status")
                val connection = url.openConnection() as HttpURLConnection
                connection.apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json")
                    doOutput = true
                    connectTimeout = 10000
                    readTimeout = 10000
                }

                val json = gson.toJson(status)
                connection.outputStream.use { os ->
                    os.write(json.toByteArray(Charsets.UTF_8))
                }

                val responseCode = connection.responseCode
                connection.disconnect()
                responseCode == 200
            } catch (e: Exception) {
                false
            }
        }
    }

    data class DeviceStatus(
        val cpuUsage: Float,
        val memoryUsage: Float,
        val batteryLevel: Int,
        val isCharging: Boolean,
        val networkType: String,
        val uptime: Long
    )
}
