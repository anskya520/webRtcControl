package com.hospital.agent.api

import android.graphics.Bitmap
import android.util.Log
import com.hospital.agent.service.ScreenCaptureService
import java.io.ByteArrayOutputStream

/**
 * 屏幕API
 * 封装屏幕捕获服务的截图和流控制
 */
class ScreenApi {

    companion object {
        private const val TAG = "ScreenApi"
    }

    private var screenCaptureService: ScreenCaptureService? = null

    /**
     * 设置屏幕捕获服务实例（由外部注入）
     */
    fun setScreenCaptureService(service: ScreenCaptureService) {
        this.screenCaptureService = service
    }

    /**
     * 获取屏幕截图（JPEG格式字节数组）
     * @return JPEG字节数组，失败返回null
     */
    fun takeScreenshot(): ByteArray? {
        return screenCaptureService?.takeScreenshot()
    }

    /**
     * 开始屏幕流推送
     * @param quality 质量等级 low/medium/high
     * @return 是否成功
     */
    fun startStream(quality: String = "medium"): Boolean {
        return screenCaptureService?.startStream(quality) ?: false
    }

    /**
     * 停止屏幕流推送
     */
    fun stopStream() {
        screenCaptureService?.stopStream()
    }

    /**
     * 获取支持的屏幕流质量
     */
    fun getQualityOptions(): List<String> {
        return listOf("low", "medium", "high")
    }
}
