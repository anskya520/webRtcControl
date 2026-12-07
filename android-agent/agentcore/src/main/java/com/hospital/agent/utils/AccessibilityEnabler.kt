package com.hospital.agent.utils

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.util.Log
import com.hospital.agent.service.RemoteControlService

/**
 * 无障碍服务静默开启工具
 *
 * 依赖 WRITE_SECURE_SETTINGS 权限，该权限在以下条件下自动获得：
 * 1. APK 使用系统签名（platform key）签名
 * 2. 或 APK 安装到 /system/app 或 /system/priv-app 目录
 *
 * 普通安装（pm install / adb install）的 APK 即使有系统签名也可能拿不到此权限，
 * 需要确认安装方式为系统级安装。
 */
object AccessibilityEnabler {

    private const val TAG = "AccessibilityEnabler"

    /**
     * 静默开启无障碍服务
     * @param context 上下文
     * @return true=成功开启或已开启，false=权限不足或失败
     */
    fun enableSilently(context: Context): Boolean {
        return try {
            val componentName = ComponentName(context, RemoteControlService::class.java)
            val flattenString = componentName.flattenToString()

            // 读取当前已启用的无障碍服务列表
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: ""

            // 已经包含本服务，确保总开关也开着即可
            if (enabledServices.contains(flattenString)) {
                Log.i(TAG, "无障碍服务已启用: $flattenString")
                ensureAccessibilityMasterSwitch(context)
                return true
            }

            // 追加本服务到列表（多个服务用冒号分隔）
            val newEnabledServices = if (enabledServices.isEmpty()) {
                flattenString
            } else {
                "$enabledServices:$flattenString"
            }

            // 写入服务列表
            val putServices = Settings.Secure.putString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                newEnabledServices
            )

            // 打开无障碍总开关
            val putMaster = Settings.Secure.putInt(
                context.contentResolver,
                Settings.Secure.ACCESSIBILITY_ENABLED,
                1
            )

            val success = putServices && putMaster
            if (success) {
                Log.i(TAG, "无障碍服务静默开启成功: $flattenString")
            } else {
                Log.w(
                    TAG,
                    "静默开启失败 (putServices=$putServices, putMaster=$putMaster) — " +
                        "缺少 WRITE_SECURE_SETTINGS 权限，请确认 APK 为系统签名且系统级安装"
                )
            }
            success
        } catch (e: SecurityException) {
            Log.w(TAG, "无 WRITE_SECURE_SETTINGS 权限，无法静默开启无障碍服务", e)
            false
        } catch (e: Exception) {
            Log.e(TAG, "静默开启无障碍服务异常", e)
            false
        }
    }

    /**
     * 确保无障碍总开关处于打开状态
     */
    private fun ensureAccessibilityMasterSwitch(context: Context) {
        try {
            val enabled = Settings.Secure.getInt(
                context.contentResolver,
                Settings.Secure.ACCESSIBILITY_ENABLED,
                0
            )
            if (enabled != 1) {
                Settings.Secure.putInt(
                    context.contentResolver,
                    Settings.Secure.ACCESSIBILITY_ENABLED,
                    1
                )
                Log.i(TAG, "无障碍总开关已打开")
            }
        } catch (e: Exception) {
            Log.w(TAG, "设置无障碍总开关失败", e)
        }
    }

    /**
     * 检查本应用的无障碍服务是否已启用
     */
    fun isEnabled(context: Context): Boolean {
        return try {
            val accessibilityEnabled = Settings.Secure.getInt(
                context.contentResolver,
                Settings.Secure.ACCESSIBILITY_ENABLED,
                0
            )
            if (accessibilityEnabled == 1) {
                val services = Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                )
                return services?.contains(context.packageName) == true
            }
            false
        } catch (e: Exception) {
            false
        }
    }
}
