package com.hospital.agent.service

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import java.io.BufferedReader
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 日志采集服务
 * 通过Runtime.exec("logcat")读取系统日志，支持实时流和批量查询
 * 按tag、级别、时间过滤，推送到WebSocket
 */
class LogCollectorService(private val context: Context) {

    companion object {
        private const val TAG = "LogCollectorService"
        // 采集所有级别日志，回环通过在 sendLogEntry 里不打日志来避免
        private const val LOGCAT_COMMAND = "logcat -v threadtime"
        private const val MAX_LOG_BUFFER = 5000 // 最大缓存日志条数

        // 正则单例：日志密集时每行 new Regex 会造成持续对象分配和 GC 压力，
        // 提到 companion object 只编译一次，Regex 本身线程安全，可并发复用
        private val LOG_PATTERN = Regex("""^(\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}\.\d{3})\s+(\d+)\s+(\d+)\s+([VDIWEF])\s+(.+?)\s*:\s*(.*)$""")
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var logcatProcess: Process? = null
    private var isCollecting = false

    // 日志环形缓冲区
    private val logBuffer = ArrayDeque<LogEntry>(MAX_LOG_BUFFER)
    private val logBufferLock = Object()

    // 实时日志流（SharedFlow供WebSocket订阅）
    private val _logFlow = MutableSharedFlow<LogEntry>(extraBufferCapacity = 100)
    val logFlow: SharedFlow<LogEntry> = _logFlow.asSharedFlow()

    // 日志条目数据类
    data class LogEntry(
        val timestamp: String,
        val pid: Int,
        val tid: Int,
        val level: String,  // V, D, I, W, E, F
        val tag: String,
        val message: String
    ) {
        fun toJson(): String {
            return "{\"timestamp\":\"$timestamp\",\"pid\":$pid,\"tid\":$tid,\"level\":\"$level\",\"tag\":\"$tag\",\"message\":\"${message.replace("\"", "\\\"")}\"}"
        }
    }

    /**
     * 开始日志采集
     */
    fun startCollector() {
        if (isCollecting) return
        isCollecting = true

        serviceScope.launch {
            try {
                Log.i(TAG, "开始日志采集，命令: $LOGCAT_COMMAND")
                logcatProcess = Runtime.getRuntime().exec(LOGCAT_COMMAND)
                val reader = BufferedReader(InputStreamReader(logcatProcess?.inputStream))

                // 检查进程是否成功启动（Android 6.0 上对 logcat 参数更敏感）
                serviceScope.launch {
                    try {
                        logcatProcess?.waitFor()
                        val exitValue = logcatProcess?.exitValue()
                        Log.w(TAG, "logcat 进程已退出，exitValue=$exitValue")
                    } catch (e: Exception) {
                        // 正常中断或等待异常
                    }
                }

                var line: String?
                while (reader.readLine().also { line = it } != null && isCollecting) {
                    line?.let { parseAndEmitLog(it) }
                }
            } catch (e: Exception) {
                Log.e(TAG, "日志采集异常", e)
            } finally {
                try {
                    logcatProcess?.destroy()
                } catch (e: Exception) {
                    Log.e(TAG, "销毁logcat进程失败", e)
                }
            }
        }
    }

    /**
     * 停止日志采集
     */
    fun stopCollector() {
        isCollecting = false
        try {
            logcatProcess?.destroy()
            serviceScope.cancel()
        } catch (e: Exception) {
            Log.e(TAG, "停止日志采集失败", e)
        }
    }

    /**
     * 获取缓存的日志（支持过滤）
     */
    fun getLogs(tagFilter: String? = null, levelFilter: String? = null, limit: Int = 100): List<LogEntry> {
        synchronized(logBufferLock) {
            var logs = logBuffer.toList().asReversed()
            
            tagFilter?.let { tag ->
                logs = logs.filter { it.tag.contains(tag, ignoreCase = true) }
            }
            
            levelFilter?.let { level ->
                val levels = level.uppercase().split(",").map { it.trim() }.toSet()
                logs = logs.filter { it.level in levels }
            }
            
            return logs.take(limit)
        }
    }

    /**
     * 获取支持的日志级别
     */
    fun getLogLevels(): List<String> {
        return listOf("V", "D", "I", "W", "E", "F")
    }

    // ===== 私有方法 =====

    private fun parseAndEmitLog(line: String) {
        try {
            // logcat -v threadtime 格式： MM-DD HH:MM:SS.mmm PID TID L TAG: message
            // 示例：06-26 12:30:45.123 1234 5678 D MyTag: log message here
            val match = LOG_PATTERN.find(line) ?: return

            val groups = match.groupValues
            val entry = LogEntry(
                timestamp = groups[1],
                pid = groups[2].toInt(),
                tid = groups[3].toInt(),
                level = groups[4],
                tag = groups[5].trim(),
                message = groups[6]
            )

            // 存入环形缓冲区
            synchronized(logBufferLock) {
                if (logBuffer.size >= MAX_LOG_BUFFER) {
                    logBuffer.removeFirst()
                }
                logBuffer.addLast(entry)
            }

            // 推送到流
            val emitted = _logFlow.tryEmit(entry)
            if (!emitted) {
                Log.w(TAG, "日志流推送失败(缓冲区已满): $line")
            }

        } catch (e: Exception) {
            // 解析失败的行忽略，不打日志避免递归
        }
    }

    /**
     * 清空日志缓冲区
     */
    fun clearBuffer() {
        synchronized(logBufferLock) {
            logBuffer.clear()
        }
    }
}
