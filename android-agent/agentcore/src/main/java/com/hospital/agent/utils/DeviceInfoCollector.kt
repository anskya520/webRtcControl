package com.hospital.agent.utils

import android.app.ActivityManager
import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.Process
import android.system.Os
import java.io.File
import java.io.RandomAccessFile

/**
 * 设备信息采集器
 * 收集详细的设备硬件和状态信息
 */
class DeviceInfoCollector(private val context: Context) {

    /**
     * 收集完整设备信息
     */
    fun collect(): Map<String, Any> {
        return mapOf(
            "deviceId" to NetworkUtils.getDeviceId(context),
            "basic" to collectBasicInfo(),
            "hardware" to collectHardwareInfo(),
            "software" to collectSoftwareInfo(),
            "network" to collectNetworkInfo(),
            "status" to collectStatusInfo()
        )
    }

    /**
     * 获取设备健康状态
     */
    fun getHealthStatus(): Map<String, Any> {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memoryInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memoryInfo)

        val batteryManager = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val batteryLevel = batteryManager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val isCharging = batteryManager.isCharging

        return mapOf(
            "cpuUsage" to getCpuUsage(),
            "memoryTotal" to memoryInfo.totalMem / (1024 * 1024), // MB
            "memoryAvailable" to memoryInfo.availMem / (1024 * 1024), // MB
            "memoryUsagePercent" to ((memoryInfo.totalMem - memoryInfo.availMem).toFloat() / memoryInfo.totalMem * 100),
            "batteryLevel" to batteryLevel,
            "isCharging" to isCharging,
            "batteryTemperature" to getBatteryTemperature(),
            "uptime" to System.currentTimeMillis() - getBootTime(),
            "timestamp" to System.currentTimeMillis()
        )
    }

    private fun collectBasicInfo(): Map<String, Any> {
        return mapOf(
            "model" to Build.MODEL,
            "manufacturer" to Build.MANUFACTURER,
            "brand" to Build.BRAND,
            "device" to Build.DEVICE,
            "product" to Build.PRODUCT,
            "hardware" to Build.HARDWARE
        )
    }

    private fun collectHardwareInfo(): Map<String, Any> {
        return mapOf(
            "cpuAbi" to Build.SUPPORTED_ABIS.joinToString(", "),
            "cpuCount" to Runtime.getRuntime().availableProcessors(),
            "cpuHardware" to getCpuHardware(),
            "totalMemory" to getTotalMemory(),
            "screenResolution" to getScreenResolution(),
            "screenDensity" to context.resources.displayMetrics.densityDpi
        )
    }

    private fun collectSoftwareInfo(): Map<String, Any> {
        return mapOf(
            "androidVersion" to Build.VERSION.RELEASE,
            "sdkVersion" to Build.VERSION.SDK_INT,
            "securityPatch" to (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Build.VERSION.SECURITY_PATCH else "unknown"),
            "fingerprint" to Build.FINGERPRINT,
            "id" to Build.ID
        )
    }

    private fun collectNetworkInfo(): Map<String, Any> {
        return mapOf(
            "localIp" to (NetworkUtils.getLocalIpAddress() ?: "unknown"),
            "macAddress" to getMacAddress(),
            "httpPort" to (com.hospital.agent.AgentManager.config()?.httpPort
                ?: com.hospital.agent.service.MonitorAgentService.HTTP_SERVER_PORT),
            "wsPort" to (com.hospital.agent.AgentManager.config()?.wsPort
                ?: com.hospital.agent.service.MonitorAgentService.WEBSOCKET_PORT)
        )
    }

    private fun collectStatusInfo(): Map<String, Any> {
        return getHealthStatus()
    }

    private fun getCpuUsage(): Float {
        return try {
            val pid = Process.myPid()
            val statFile = File("/proc/$pid/stat")
            if (!statFile.exists()) return 0f

            val statContent = statFile.readText()
            val parts = statContent.trim().split(" ")
            if (parts.size > 13) {
                val utime = parts[13].toLong()
                val stime = parts[14].toLong()
                val totalTime = utime + stime
                // 简化计算，实际需要时间差采样
                (totalTime % 100).toFloat() // 占位
            } else {
                0f
            }
        } catch (e: Exception) {
            0f
        }
    }

    private fun getCpuHardware(): String {
        return try {
            File("/proc/cpuinfo").readLines()
                .find { it.startsWith("Hardware") }
                ?.substringAfter(":")
                ?.trim() ?: "unknown"
        } catch (e: Exception) {
            "unknown"
        }
    }

    private fun getTotalMemory(): Long {
        return try {
            val runtime = Runtime.getRuntime()
            runtime.maxMemory() / (1024 * 1024) // MB
        } catch (e: Exception) {
            0L
        }
    }

    private fun getScreenResolution(): String {
        val metrics = context.resources.displayMetrics
        return "${metrics.widthPixels}x${metrics.heightPixels}"
    }

    private fun getMacAddress(): String {
        return try {
            NetworkUtils.getLocalIpAddress() ?: "unknown"
            // 实际MAC获取需要WIFI权限
            "unknown"
        } catch (e: Exception) {
            "unknown"
        }
    }

    private fun getBatteryTemperature(): Float {
        return try {
            val batteryTemp = File("/sys/class/power_supply/battery/temp").readText().trim().toFloat() / 10
            batteryTemp
        } catch (e: Exception) {
            0f
        }
    }

    private fun getBootTime(): Long {
        return System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime()
    }
}
