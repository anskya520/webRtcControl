package com.hospital.agent.utils

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.Settings
import android.util.Log
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Collections
import java.util.UUID

/**
 * 网络工具类
 * 获取设备IP、MAC、设备ID等网络信息
 */
object NetworkUtils {

    private const val TAG = "NetworkUtils"

    /**
     * 获取设备内网IP地址
     */
    fun getLocalIpAddress(): String? {
        return try {
            val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            for (intf in interfaces) {
                val addrs = Collections.list(intf.inetAddresses)
                for (addr in addrs) {
                    if (!addr.isLoopbackAddress && addr is InetAddress) {
                        val ip = addr.hostAddress
                        if (ip.indexOf(':') < 0) { // IPv4
                            return ip
                        }
                    }
                }
            }
            null
        } catch (e: Exception) {
            Log.e(TAG, "获取IP地址失败", e)
            null
        }
    }

    private var cachedDeviceId: String? = null

    /**
     * 生成/获取设备唯一ID
     * 优先使用 Android ID，回退到 UUID。结果会缓存，确保应用生命周期内稳定。
     */
    fun getDeviceId(context: Context? = null): String {
        cachedDeviceId?.let { return it }
        return Utils.getPhoneIMEI(context);
    }

    /**
     * 采集完整设备信息
     */
    fun collectDeviceInfo(context: Context): Map<String, Any> {
        return mapOf(
            "deviceId" to getDeviceId(context),
            "model" to Build.MODEL,
            "manufacturer" to Build.MANUFACTURER,
            "androidVersion" to Build.VERSION.RELEASE,
            "sdkVersion" to Build.VERSION.SDK_INT,
            "ip" to (getLocalIpAddress() ?: "unknown"),
            "port" to (com.hospital.agent.AgentManager.config()?.httpPort
                ?: com.hospital.agent.service.MonitorAgentService.HTTP_SERVER_PORT),
            "wsPort" to (com.hospital.agent.AgentManager.config()?.wsPort
                ?: com.hospital.agent.service.MonitorAgentService.WEBSOCKET_PORT),
            "capabilities" to listOf("screen", "control", "logs"),
            "macAddress" to getMacAddress(context),
            "serialNumber" to (Build.SERIAL ?: "unknown"),
            "screenWidth" to context.resources.displayMetrics.widthPixels,
            "screenHeight" to context.resources.displayMetrics.heightPixels,
            "screenDensity" to context.resources.displayMetrics.densityDpi,
            "totalMemory" to getTotalMemory(),
            "availableMemory" to getAvailableMemory(context),
            "timestamp" to System.currentTimeMillis()
        )
    }

    /**
     * 获取MAC地址（WiFi）
     */
    private fun getMacAddress(context: Context): String {
        return try {
            val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifiManager.connectionInfo.macAddress ?: "unknown"
        } catch (e: Exception) {
            "unknown"
        }
    }

    /**
     * 获取总内存（MB）
     */
    private fun getTotalMemory(): Long {
        return try {
            val runtime = Runtime.getRuntime()
            runtime.maxMemory() / (1024 * 1024)
        } catch (e: Exception) {
            0L
        }
    }

    /**
     * 获取可用内存（MB）
     */
    private fun getAvailableMemory(context: Context): Long {
        return try {
            val runtime = Runtime.getRuntime()
            runtime.maxMemory() / (1024 * 1024) - (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024)
        } catch (e: Exception) {
            0L
        }
    }
}
