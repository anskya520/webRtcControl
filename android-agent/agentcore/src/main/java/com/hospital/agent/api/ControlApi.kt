package com.hospital.agent.api

import android.content.Context
import android.util.Log
import com.hospital.agent.service.RemoteControlService

/**
 * 远程控制API
 * 封装AccessibilityService的各种操作
 */
class ControlApi {

    companion object {
        private const val TAG = "ControlApi"
    }

    private val remoteService: RemoteControlService?
        get() = RemoteControlService.getInstance()

    /**
     * 模拟点击（兼容 Android 6.0+）
     * API 24+: 使用 GestureDescription.dispatchGesture
     * API 23:  降级为 MotionEvent 注入 / 节点点击
     * @param x 屏幕X坐标
     * @param y 屏幕Y坐标
     * @param duration 按压时长（毫秒）
     * @return 是否成功
     */
    fun tap(x: Float, y: Float, duration: Long = 100): Boolean {
        val service = remoteService
        if (service == null) {
            Log.e(TAG, "RemoteControlService 未连接，无法执行点击")
            return false
        }
        return service.performTap(x, y, duration)
    }

    /**
     * 模拟滑动（兼容 Android 6.0+）
     * @param x1 起始X坐标
     * @param y1 起始Y坐标
     * @param x2 终点X坐标
     * @param y2 终点Y坐标
     * @param duration 滑动时长（毫秒）
     * @return 是否成功
     */
    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, duration: Long = 300): Boolean {
        val service = remoteService
        if (service == null) {
            Log.e(TAG, "RemoteControlService 未连接，无法执行滑动")
            return false
        }
        return service.performSwipe(x1, y1, x2, y2, duration)
    }

    /**
     * 输入文字
     * @param text 要输入的文字
     * @return 是否成功
     */
    fun inputText(text: String): Boolean {
        return remoteService?.performInputText(text) ?: false
    }

    /**
     * 按键操作
     * @param keyCode KeyEvent.KEYCODE_xxx
     * @return 是否成功
     */
    fun pressKey(keyCode: Int): Boolean {
        return remoteService?.performKeyPress(keyCode) ?: false
    }

    /**
     * 长按操作（兼容 Android 6.0+）
     * @param x 屏幕X坐标
     * @param y 屏幕Y坐标
     * @param duration 长按时长（毫秒）
     * @return 是否成功
     */
    fun longPress(x: Float, y: Float, duration: Long = 500): Boolean {
        val service = remoteService
        if (service == null) {
            Log.e(TAG, "RemoteControlService 未连接，无法执行长按")
            return false
        }
        return service.performLongPress(x, y, duration)
    }

    /**
     * 双指缩放
     * @param centerX 缩放中心X
     * @param centerY 缩放中心Y
     * @param scale 缩放比例 (>1放大, <1缩小)
     * @return 是否成功
     */
    fun pinch(centerX: Float, centerY: Float, scale: Float): Boolean {
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
            remoteService?.performPinch(centerX, centerY, scale) ?: false
        } else {
            false
        }
    }

    /**
     * 获取当前UI树（JSON格式）
     * @return UI树JSON字符串
     */
    fun getUiTree(): String {
        return remoteService?.getCurrentUiTree() ?: "{}"
    }
}
