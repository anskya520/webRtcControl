package com.hospital.agent.api

import android.content.Context
import android.util.Log
import com.hospital.agent.service.LogCollectorService

/**
 * 日志API
 * 封装日志采集服务的查询和流控制
 */
class LogApi(private val context: Context) {

    companion object {
        private const val TAG = "LogApi"
    }

    private val logCollector = LogCollectorService(context)
    private var isStreamRunning = false

    /**
     * 获取日志（支持过滤）
     * @param tagFilter 按标签过滤（包含匹配）
     * @param levelFilter 按级别过滤（V/D/I/W/E/F）
     * @param limit 返回条数上限
     * @return 日志条目列表
     */
    fun getLogs(tagFilter: String? = null, levelFilter: String? = null, limit: Int = 100): List<Map<String, Any>> {
        return logCollector.getLogs(tagFilter, levelFilter, limit).map { entry ->
            mapOf(
                "timestamp" to entry.timestamp,
                "pid" to entry.pid,
                "tid" to entry.tid,
                "level" to entry.level,
                "tag" to entry.tag,
                "message" to entry.message
            )
        }
    }

    /**
     * 开始日志流推送
     * @param filter 日志过滤条件
     */
    fun startStream(filter: String? = null) {
        if (!isStreamRunning) {
            logCollector.startCollector()
            isStreamRunning = true
            Log.i(TAG, "日志流开始, 过滤: $filter")
        }
    }

    /**
     * 停止日志流推送
     */
    fun stopStream() {
        if (isStreamRunning) {
            logCollector.stopCollector()
            isStreamRunning = false
            Log.i(TAG, "日志流停止")
        }
    }

    /**
     * 清空日志缓冲区
     */
    fun clearLogs() {
        logCollector.clearBuffer()
    }

    /**
     * 获取日志级别列表
     */
    fun getLogLevels(): List<String> {
        return logCollector.getLogLevels()
    }
}
